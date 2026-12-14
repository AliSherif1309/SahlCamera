package com.sahl.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Bundle
import android.os.CancellationSignal
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.camera.core.CameraSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.ln

class MainActivity : ComponentActivity() {
    private data class HudPill(
        val container: LinearLayout,
        val icon: ImageView?,
        val label: TextView?
    )

    private lateinit var prefs: Prefs
    private lateinit var qrHistory: QrHistoryStore
    private lateinit var previewView: PreviewView
    private lateinit var overlayView: GridOverlayView
    private lateinit var focusRingView: FocusRingView
    private lateinit var cameraEngine: CameraEngine
    private val shutterAudio = MediaSaver.ShutterAudio()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val backgroundExecutor: ExecutorService = Executors.newFixedThreadPool(2)
    private val thumbnailExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val activeThumbnailSignal = AtomicReference<CancellationSignal?>(null)
    private val thumbnailCoalescer = ThumbnailCoalescer<Uri, Bitmap>(
        decodeExecutor = thumbnailExecutor,
        deliverExecutor = { task -> mainHandler.post(task) },
        decoder = { uri, isSuperseded ->
            if (isSuperseded()) return@ThumbnailCoalescer null
            val signal = CancellationSignal()
            activeThumbnailSignal.getAndSet(signal)?.cancel()
            try {
                if (isSuperseded()) {
                    signal.cancel()
                    return@ThumbnailCoalescer null
                }
                MediaSaver.loadThumbnailForUri(this, uri, signal)
            } finally {
                activeThumbnailSignal.compareAndSet(signal, null)
            }
        },
        onDiscard = { bmp -> bmp.recycle() },
        onCancelInFlight = { activeThumbnailSignal.getAndSet(null)?.cancel() }
    )

    private lateinit var rootLayout: FrameLayout
    private lateinit var permissionOverlay: LinearLayout
    private lateinit var viewfinderFrame: FrameLayout
    private lateinit var bottomOverlayContainer: LinearLayout
    private lateinit var viewfinderControls: LinearLayout
    private lateinit var bottomContainer: LinearLayout
    private lateinit var topScroll: HorizontalScrollView
    private lateinit var topBar: LinearLayout
    private var lastTopSafeInset = 0
    private lateinit var btnFlash: HudPill
    private lateinit var btnTorch: HudPill
    private lateinit var btnAspect: HudPill
    private lateinit var btnQuality: HudPill
    private lateinit var btnTimer: HudPill
    private lateinit var btnPro: HudPill
    private lateinit var btnCleanExif: HudPill
    private lateinit var btnStab: HudPill
    private lateinit var btnFps: HudPill
    private lateinit var btnQrHistory: HudPill
    private lateinit var btnSettings: HudPill
    private lateinit var qrBanner: LinearLayout
    private lateinit var qrBannerText: TextView
    private lateinit var aeAfLockPill: LinearLayout
    private lateinit var focusHintPill: TextView
    private var lastQrText: String? = null
    private val hideQrRunnable = Runnable { if (::qrBanner.isInitialized) qrBanner.visibility = View.GONE }
    private val hideFocusHintRunnable = Runnable { if (::focusHintPill.isInitialized) focusHintPill.visibility = View.GONE }

    private lateinit var screenFlashOverlay: View
    private var savedScreenBrightness: Float? = null
    private lateinit var histogramView: HistogramView
    private lateinit var proPanel: LinearLayout
    private lateinit var proControlRow: LinearLayout
    private lateinit var proSliderRow: LinearLayout
    private lateinit var proSliderLabel: TextView
    private lateinit var proSlider: SeekBar
    private var proCaps = ProCapabilities()
    private var proState = ProState()
    private var activeProControl: String = "ISO"

    private lateinit var timerCountdownText: TextView
    private lateinit var recordingBadgeContainer: LinearLayout
    private lateinit var recordingBadge: TextView
    private lateinit var micMeterView: MicMeterView
    private lateinit var burstBadge: TextView
    private lateinit var exposureContainer: LinearLayout
    private lateinit var exposureSeek: SeekBar

    private data class ZoomPreset(val label: String, val ratio: Float)
    private lateinit var zoomBar: LinearLayout
    private var zoomPresets: List<ZoomPreset> = emptyList()
    private val zoomPillViews = mutableListOf<TextView>()

    private lateinit var tabPhoto: TextView
    private lateinit var tabVideo: TextView
    private lateinit var btnThumbnail: ImageView
    private lateinit var btnShutter: View
    private lateinit var shutterInner: View
    private lateinit var btnPauseResume: FrameLayout
    private lateinit var btnPauseResumeIcon: ImageView
    private lateinit var btnVideoSnapshot: FrameLayout
    private lateinit var btnFlip: FrameLayout

    private data class BurstFrame(val file: File, val rot: Int, val mirror: Boolean, val sharpness: Float, val thumb: Bitmap?)
    private val burstActive = AtomicBoolean(false)
    private val burstSessionSeq = AtomicLong(0L)
    private var currentBurstSession: BurstSession<BurstFrame>? = null
    private var burstRunnable: Runnable? = null
    private var burstStopRunnable: Runnable? = null

    private var isVideoMode = false
    private var isRecording = false
    private var isPaused = false
    private var isActivityResumed = false
    private var lastMediaUri: Uri? = null
    private var lastMediaIsVideo = false
    private val sessionItems = mutableListOf<SessionItem>()
    private var pendingPhotoSaves = 0
    private var openGalleryWhenSaved = false
    private var countDownTimer: CountDownTimer? = null
    private var photoCaptureInFlight = false
    private var photoFeedbackPlayed = false
    private var photoCaptureGeneration = 0L
    private var screenFlashReady: Runnable? = null

    private var isExternalImageIntent = false
    private var isExternalVideoIntent = false
    private var externalOutputUri: Uri? = null

    private var minZoom = 1f
    private var maxZoom = 4f
    private var exposureMin = 0
    private var exposureMax = 0

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.CAMERA] == true) {
            permissionOverlay.visibility = View.GONE
            startCamera()
        } else {
            permissionOverlay.visibility = View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateKeepScreenOn(true)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        SahlCore.catchCrashes(this)
        prefs = Prefs(this)
        qrHistory = QrHistoryStore(this)
        shutterAudio.preload()
        UpdatePrompt.checkOnStart(this)

        val action = intent?.action
        isExternalImageIntent = action == MediaStore.ACTION_IMAGE_CAPTURE
        isExternalVideoIntent = action == MediaStore.ACTION_VIDEO_CAPTURE
        if (isExternalVideoIntent || action == MediaStore.INTENT_ACTION_VIDEO_CAMERA) {
            isVideoMode = true
        }
        @Suppress("DEPRECATION")
        externalOutputUri = intent?.getParcelableExtra(MediaStore.EXTRA_OUTPUT)

        buildUi()

        cameraEngine = CameraEngine(this, this, previewView).apply {
            onZoomRangeChanged = { minZ, maxZ, curZ ->
                minZoom = minZ
                maxZoom = maxZ
                rebuildZoomPills(minZ, maxZ, curZ)
            }
            onExposureRangeChanged = { minI, maxI, curI ->
                exposureMin = minI
                exposureMax = maxI
                val span = (maxI - minI).coerceAtLeast(0)
                if (span > 0) {
                    exposureSeek.max = span
                    exposureSeek.progress = (curI - minI).coerceIn(0, span)
                    exposureContainer.visibility = View.VISIBLE
                } else {
                    exposureContainer.visibility = View.GONE
                }
            }
            onExposureIndexChanged = { curI ->
                val span = (exposureMax - exposureMin).coerceAtLeast(0)
                if (span > 0) {
                    exposureSeek.progress = (curI - exposureMin).coerceIn(0, span)
                }
            }
            onAeAfLockChanged = { locked ->
                updateAeAfLockUi(locked)
            }
            onRecordingStateChanged = { rec, paused, sec, amp ->
                isRecording = rec
                isPaused = paused
                updateRecordingUi(sec, amp)
            }
            onExtensionsProbed = {
                refreshTopBarLabels()
                if (!isVideoMode) {
                    val needsHdrRebind = prefs.photoMode == PhotoQualityMode.HDR &&
                        cameraEngine.isHdrSupported &&
                        cameraEngine.activeExtensionMode != ExtensionMode.HDR
                    val needsNightRebind = prefs.photoMode == PhotoQualityMode.NIGHT &&
                        cameraEngine.isNightSupported &&
                        cameraEngine.activeExtensionMode != ExtensionMode.NIGHT
                    if (needsHdrRebind || needsNightRebind) {
                        rebindCamera()
                    }
                }
            }
            onProCapabilitiesChanged = { caps ->
                proCaps = caps
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    refreshTopBarLabels()
                    rebuildProControls()
                }
            }
            onVideoCapabilitiesChanged = { _, _ ->
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    refreshTopBarLabels()
                }
            }
            onHistogramUpdated = { bins ->
                if (::histogramView.isInitialized) histogramView.updateBins(bins)
            }
            onQrDetected = { text ->
                qrHistory.add(QrDecoder.parse(text))
                showQrBanner(text)
            }
            onError = { msg ->
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }

        if (hasCameraPermission()) {
            permissionOverlay.visibility = View.GONE
            startCamera()
        } else {
            permissionOverlay.visibility = View.VISIBLE
            requestNeededPermissions()
        }
    }

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN || !::cameraEngine.isInitialized) return
                val rotation = when (orientation) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                cameraEngine.setTargetRotation(rotation)
            }
        }
    }

    private var lastBoundPhotoMode: PhotoQualityMode? = null
    private var lastBoundVideoResolution: VideoResolution? = null
    private var lastBoundVideoStab: Boolean? = null
    private var lastBoundVideoFps60: Boolean? = null

    private fun isActivelyRecording(): Boolean =
        isRecording || (::cameraEngine.isInitialized && cameraEngine.isRecording())

    private fun updateKeepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if (::previewView.isInitialized) {
            previewView.keepScreenOn = keepOn
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        updateKeepScreenOn(shouldKeepScreenOn(isForeground = true, isRecording = isActivelyRecording()))
        orientationListener.enable()
        overlayView.gridMode = prefs.gridMode
        refreshTopBarLabels()
        if (hasCameraPermission()) {
            if (!isActivelyRecording() && ::cameraEngine.isInitialized && (
                    lastBoundPhotoMode != null && (
                        lastBoundPhotoMode != prefs.photoMode ||
                        lastBoundVideoResolution != prefs.videoResolution ||
                        lastBoundVideoStab != prefs.videoStabilization ||
                        lastBoundVideoFps60 != prefs.videoFps60
                    )
                )
            ) {
                rebindCamera()
            }
            refreshThumbnail()
        }
    }

    override fun onPause() {
        isActivityResumed = false
        cancelPhotoCaptureUi()
        stopBurstCapture(showReview = false)
        orientationListener.disable()
        if (!isActivelyRecording()) {
            updateKeepScreenOn(false)
        }
        super.onPause()
    }

    override fun onDestroy() {
        isActivityResumed = false
        burstRunnable?.let { mainHandler.removeCallbacks(it) }
        burstRunnable = null
        burstStopRunnable?.let { mainHandler.removeCallbacks(it) }
        burstStopRunnable = null
        mainHandler.removeCallbacks(hideFocusHintRunnable)
        currentBurstSession?.requestCleanup()
        currentBurstSession = null
        cancelPhotoCaptureUi()
        shutterAudio.release()
        cameraEngine.release()
        isRecording = false
        updateKeepScreenOn(false)
        thumbnailCoalescer.cancelAll()
        thumbnailExecutor.shutdownNow()
        backgroundExecutor.shutdown()
        super.onDestroy()
    }

    private fun submitBackground(task: () -> Unit) {
        if (backgroundExecutor.isShutdown || isFinishing || isDestroyed) return
        try {
            backgroundExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            // Activity shutting down
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (!hasAudioPermission()) perms.add(Manifest.permission.RECORD_AUDIO)
        permissionLauncher.launch(perms.toTypedArray())
    }

    private fun recordBoundSettings() {
        lastBoundPhotoMode = prefs.photoMode
        lastBoundVideoResolution = prefs.videoResolution
        lastBoundVideoStab = prefs.videoStabilization
        lastBoundVideoFps60 = prefs.videoFps60
    }

    private fun startCamera() {
        recordBoundSettings()
        cameraEngine.start(
            photoMode = prefs.photoMode,
            videoResolution = prefs.videoResolution,
            flashMode = prefs.flashMode,
            videoMode = isVideoMode,
            aspectRatio = prefs.aspectRatio,
            videoStabilization = prefs.videoStabilization,
            videoFps60 = prefs.videoFps60,
            onReady = {
                refreshTopBarLabels()
                refreshThumbnail()
            }
        )
    }

    private fun rebindCamera() {
        cancelPhotoCaptureUi()
        recordBoundSettings()
        cameraEngine.bindUseCases(
            photoMode = prefs.photoMode,
            videoResolution = prefs.videoResolution,
            flashMode = prefs.flashMode,
            aspectRatio = prefs.aspectRatio,
            videoStabilization = prefs.videoStabilization,
            videoFps60 = prefs.videoFps60
        )
    }

    private fun styleHudPill(pill: HudPill, active: Boolean) {
        val emerald = SahlUi.color(this, R.color.sahl_hud_emerald)
        val idle = SahlUi.color(this, R.color.sahl_hud_scrim)
        val gold = SahlUi.color(this, R.color.sahl_gold)
        val border = SahlUi.color(this, R.color.sahl_hud_border)
        pill.container.background = SahlUi.rippleDrawable(
            c = this,
            fillColor = if (active) emerald else idle,
            radiusDp = 18f,
            strokeColor = if (active) gold else border,
            strokeWidthDp = if (active) 1.25f else 0.75f
        )
        pill.icon?.setColorFilter(if (active) gold else Color.WHITE, PorterDuff.Mode.SRC_IN)
        pill.label?.setTextColor(if (active) gold else Color.WHITE)
    }

    private fun hudPill(
        @DrawableRes iconRes: Int? = null,
        initialText: String? = null,
        contentDesc: String,
        marginEndDp: Float = 6f,
        onClick: () -> Unit
    ): HudPill {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val hPad = SahlUi.dp(this@MainActivity, if (initialText != null) 10f else 9f)
            val vPad = SahlUi.dp(this@MainActivity, 6f)
            setPadding(hPad, vPad, hPad, vPad)
            minimumHeight = SahlUi.dp(this@MainActivity, 34f)
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginEnd = SahlUi.dp(this@MainActivity, marginEndDp)
            }
            contentDescription = contentDesc
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val iconView = iconRes?.let { res ->
            SahlUi.iconView(this, res, sizeDp = 17f, tintColor = Color.WHITE, contentDesc = null).apply {
                if (initialText != null) {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = SahlUi.dp(this@MainActivity, 4f)
                }
            }.also { container.addView(it) }
        }
        val labelView = initialText?.let { txt ->
            TextView(this).apply {
                text = txt
                textSize = 12f
                setTextColor(Color.WHITE)
                SahlUi.applyFont(this, bold = true)
            }.also { container.addView(it) }
        }
        return HudPill(container, iconView, labelView).also { styleHudPill(it, active = false) }
    }

    private fun circleIconButton(
        @DrawableRes iconRes: Int,
        sizeDp: Float,
        iconSizeDp: Float,
        contentDesc: String,
        onClick: () -> Unit
    ): Pair<FrameLayout, ImageView> {
        val iv = SahlUi.iconView(this, iconRes, sizeDp = iconSizeDp, tintColor = Color.WHITE, contentDesc = null)
        val btn = FrameLayout(this).apply {
            background = SahlUi.rippleDrawable(
                c = this@MainActivity,
                fillColor = SahlUi.color(this@MainActivity, R.color.sahl_hud_scrim),
                radiusDp = sizeDp / 2f,
                strokeColor = SahlUi.color(this@MainActivity, R.color.sahl_hud_border),
                strokeWidthDp = 1f
            )
            contentDescription = contentDesc
            isClickable = true
            isFocusable = true
            addView(iv, FrameLayout.LayoutParams(SahlUi.dp(this@MainActivity, iconSizeDp), SahlUi.dp(this@MainActivity, iconSizeDp), Gravity.CENTER))
            setOnClickListener { onClick() }
        }
        return btn to iv
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val dp = resources.displayMetrics.density
        val gold = SahlUi.color(this, R.color.sahl_gold)
        val hudEmerald = SahlUi.color(this, R.color.sahl_hud_emerald)
        val hudPanel = SahlUi.color(this, R.color.sahl_hud_panel)
        val hudScrim = SahlUi.color(this, R.color.sahl_hud_scrim)
        val hudBorder = SahlUi.color(this, R.color.sahl_hud_border)
        val danger = SahlUi.color(this, R.color.sahl_danger)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        rootLayout = root

        screenFlashOverlay = View(this).apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(SahlUi.color(this@MainActivity, R.color.sahl_screen_flash_fill))
                setStroke((14 * dp).toInt(), SahlUi.color(this@MainActivity, R.color.sahl_screen_flash_stroke))
            }
        }

        val initialScreenW = resources.displayMetrics.widthPixels
        val initialFourByThreeH = (initialScreenW * 4f / 3f).toInt()
        viewfinderFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        root.addView(
            viewfinderFrame,
            FrameLayout.LayoutParams(-1, initialFourByThreeH, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        )

        // Viewfinder using SurfaceView (PERFORMANCE) + FIT_CENTER so preview matches saved photo 1:1
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FIT_CENTER
            keepScreenOn = true
        }
        viewfinderFrame.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        overlayView = GridOverlayView(this).apply {
            gridMode = prefs.gridMode
        }
        viewfinderFrame.addView(overlayView, FrameLayout.LayoutParams(-1, -1))

        focusRingView = FocusRingView(this)
        viewfinderFrame.addView(focusRingView, FrameLayout.LayoutParams(-1, -1))

        // Pinch-to-zoom + Tap-to-focus + Long-press AE/AF lock + Double-tap flip
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (cameraEngine.getCurrentZoom() * detector.scaleFactor).coerceIn(minZoom, maxZoom)
                cameraEngine.setZoomRatio(next)
                updateZoomPills(next)
                return true
            }
        })
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (cameraEngine.isManualFocusActive()) {
                    showFocusHint("Manual focus active")
                    return true
                }
                focusRingView.showSearching(e.x, e.y)
                cameraEngine.tapToFocus(e.x, e.y) { focused ->
                    if (!isFinishing && !isDestroyed) {
                        focusRingView.showResult(e.x, e.y, focused)
                    }
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (scaleDetector.isInProgress) return
                if (cameraEngine.isManualFocusActive()) {
                    showFocusHint("Manual focus active")
                    return
                }
                previewView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                focusRingView.showLocked(e.x, e.y)
                cameraEngine.lockFocusAndMetering(e.x, e.y) { _ ->
                    if (!isFinishing && !isDestroyed && !cameraEngine.isAeAfLocked) {
                        focusRingView.hide()
                    }
                }
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isRecording) {
                    cancelPhotoCaptureUi()
                    cameraEngine.flipCamera(
                        prefs.photoMode,
                        prefs.videoResolution,
                        prefs.flashMode,
                        prefs.aspectRatio,
                        prefs.videoStabilization,
                        prefs.videoFps60
                    )
                    refreshTopBarLabels()
                }
                return true
            }
        })
        previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
            true
        }

        // Top Bar (horizontally scrollable if needed on narrow screens)
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
        }

        btnFlash = hudPill(
            iconRes = R.drawable.ic_flash_auto,
            initialText = getString(R.string.flash_auto),
            contentDesc = getString(R.string.flash_auto)
        ) {
            prefs.flashMode = (prefs.flashMode + 1) % 3
            cameraEngine.setFlashMode(prefs.flashMode)
            refreshTopBarLabels()
        }
        btnTorch = hudPill(
            iconRes = R.drawable.ic_torch,
            contentDesc = getString(R.string.flash_torch)
        ) {
            cameraEngine.toggleTorch()
            refreshTopBarLabels()
        }
        btnAspect = hudPill(
            iconRes = R.drawable.ic_aspect,
            initialText = prefs.aspectRatio.label,
            contentDesc = SahlUi.tr(this, "Aspect ratio", "نسبة الأبعاد")
        ) {
            if (!isVideoMode && !isRecording) {
                prefs.aspectRatio = PhotoAspectRatio.fromId((prefs.aspectRatio.id + 1) % PhotoAspectRatio.entries.size)
                refreshModeTabs()
                refreshTopBarLabels()
                rebindCamera()
            }
        }
        btnQuality = hudPill(
            initialText = getString(R.string.mode_quality),
            contentDesc = getString(R.string.setting_capture_mode)
        ) {
            if (!isVideoMode) {
                cyclePhotoMode()
            }
        }
        btnTimer = hudPill(
            iconRes = R.drawable.ic_timer,
            initialText = getString(R.string.timer_off),
            contentDesc = SahlUi.tr(this, "Timer", "المؤقت")
        ) {
            if (!isVideoMode) {
                prefs.timerSeconds = when (prefs.timerSeconds) {
                    0 -> 3
                    3 -> 10
                    else -> 0
                }
                refreshTopBarLabels()
            }
        }
        btnPro = hudPill(
            iconRes = R.drawable.ic_pro,
            initialText = getString(R.string.pro_mode),
            contentDesc = getString(R.string.pro_mode)
        ) {
            if (!isVideoMode && proCaps.hasAnyManual) {
                proState = proState.copy(enabled = !proState.enabled)
                proPanel.visibility = if (proState.enabled) View.VISIBLE else View.GONE
                cameraEngine.applyProState(proState)
                cameraEngine.setHistogramEnabled(proState.enabled && proState.showHistogram)
                histogramView.visibility = if (proState.enabled && proState.showHistogram) View.VISIBLE else View.GONE
                refreshTopBarLabels()
            }
        }
        btnCleanExif = hudPill(
            iconRes = R.drawable.ic_shield_exif,
            contentDesc = getString(R.string.setting_strip_metadata)
        ) {
            prefs.stripMetadata = !prefs.stripMetadata
            refreshTopBarLabels()
            Toast.makeText(
                this,
                if (prefs.stripMetadata) getString(R.string.clean_exif_on) else getString(R.string.setting_strip_metadata),
                Toast.LENGTH_SHORT
            ).show()
        }
        btnStab = hudPill(
            initialText = "EIS",
            contentDesc = getString(R.string.setting_video_stab)
        ) {
            if (isVideoMode && !isRecording) {
                prefs.videoStabilization = !prefs.videoStabilization
                refreshTopBarLabels()
                rebindCamera()
            }
        }
        btnFps = hudPill(
            initialText = "30",
            contentDesc = getString(R.string.setting_video_fps60)
        ) {
            if (isVideoMode && !isRecording) {
                prefs.videoFps60 = !prefs.videoFps60
                refreshTopBarLabels()
                rebindCamera()
            }
        }
        btnQrHistory = hudPill(
            iconRes = R.drawable.ic_history,
            contentDesc = getString(R.string.qr_history)
        ) {
            showQrHistoryDialog()
        }
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        btnSettings = hudPill(
            iconRes = R.drawable.ic_settings,
            contentDesc = getString(R.string.settings_title),
            marginEndDp = 0f
        ) {
            if (!isRecording) startActivity(Intent(this, SettingsActivity::class.java))
        }

        topBar.addView(btnFlash.container)
        topBar.addView(btnTorch.container)
        topBar.addView(btnAspect.container)
        topBar.addView(btnQuality.container)
        topBar.addView(btnTimer.container)
        topBar.addView(btnPro.container)
        topBar.addView(btnCleanExif.container)
        topBar.addView(btnStab.container)
        topBar.addView(btnFps.container)
        topBar.addView(btnQrHistory.container)
        topBar.addView(spacer)
        topBar.addView(btnSettings.container)

        topScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            isClickable = true
            setBackgroundColor(SOLID_BAR_COLOR)
            addView(topBar, FrameLayout.LayoutParams(-2, -2))
        }

        qrBannerText = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            SahlUi.applyFont(this, bold = true)
            maxLines = 1
        }
        qrBanner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            background = SahlUi.rippleDrawable(
                c = this@MainActivity,
                fillColor = hudEmerald,
                radiusDp = 20f,
                strokeColor = gold,
                strokeWidthDp = 1.25f
            )
            addView(
                SahlUi.iconView(
                    c = this@MainActivity,
                    iconRes = R.drawable.ic_qr,
                    sizeDp = 17f,
                    tintColor = gold,
                    contentDesc = getString(R.string.qr_detected)
                ).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = SahlUi.dp(this@MainActivity, 7f)
                }
            )
            addView(qrBannerText)
            visibility = View.GONE
            setOnClickListener {
                lastQrText?.let { showQrDialog(it) }
            }
        }
        root.addView(
            qrBanner,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (12 * dp).toInt()
            }
        )

        // Compact AE/AF LOCK pill (tap to unlock)
        aeAfLockPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            background = SahlUi.rippleDrawable(
                c = this@MainActivity,
                fillColor = hudPanel,
                radiusDp = 14f,
                strokeColor = gold,
                strokeWidthDp = 1.5f
            )
            contentDescription = "AE/AF Lock"
            addView(
                SahlUi.iconView(
                    c = this@MainActivity,
                    iconRes = R.drawable.ic_lock,
                    sizeDp = 14f,
                    tintColor = gold,
                    contentDesc = null
                ).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = SahlUi.dp(this@MainActivity, 5f)
                }
            )
            addView(TextView(this@MainActivity).apply {
                text = "AE/AF LOCK"
                textSize = 11.5f
                setTextColor(gold)
                SahlUi.applyFont(this, bold = true)
            })
            visibility = View.GONE
            setOnClickListener {
                cameraEngine.cancelFocusAndMetering()
                focusRingView.hide()
            }
        }
        root.addView(
            aeAfLockPill,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (12 * dp).toInt()
            }
        )

        // Non-intrusive focus hint pill (e.g. "Manual focus active")
        focusHintPill = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            SahlUi.applyFont(this, bold = true)
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            background = SahlUi.roundedDrawable(hudPanel, 14 * dp, hudBorder, (1 * dp).toInt().coerceAtLeast(1))
            visibility = View.GONE
        }
        root.addView(
            focusHintPill,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (12 * dp).toInt()
            }
        )

        // Histogram overlay (top-end of viewfinder)
        histogramView = HistogramView(this).apply { visibility = View.GONE }
        root.addView(
            histogramView,
            FrameLayout.LayoutParams((128 * dp).toInt(), (56 * dp).toInt()).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = (12 * dp).toInt()
                marginEnd = (12 * dp).toInt()
            }
        )

        // Permanent top bar overlay pinned to Gravity.TOP
        root.addView(topScroll, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Recording Timer Badge + Live Mic Level Meter (topMargin set dynamically via WindowInsets)
        recordingBadgeContainer = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SahlUi.roundedDrawable(danger, 14 * dp)
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
        }
        recordingBadge = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.WHITE)
            SahlUi.applyFont(this, bold = true)
        }
        micMeterView = MicMeterView(this)
        recordingBadgeContainer.addView(recordingBadge)
        recordingBadgeContainer.addView(micMeterView, LinearLayout.LayoutParams((28 * dp).toInt(), (14 * dp).toInt()).apply {
            marginStart = (8 * dp).toInt()
        })
        root.addView(recordingBadgeContainer, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        // Burst Count Badge (topMargin set dynamically via WindowInsets)
        burstBadge = TextView(this).apply {
            visibility = View.GONE
            textSize = 14f
            setTextColor(Color.WHITE)
            SahlUi.applyFont(this, bold = true)
            background = SahlUi.roundedDrawable(hudEmerald, 14 * dp, gold, (1.25f * dp).toInt().coerceAtLeast(1))
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
        }
        root.addView(burstBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        // Timer Countdown Center Text
        timerCountdownText = TextView(this).apply {
            visibility = View.GONE
            textSize = 72f
            setTextColor(Color.WHITE)
            SahlUi.applyFont(this, bold = true)
            setShadowLayer(12f, 0f, 4f, Color.BLACK)
        }
        root.addView(timerCountdownText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        // Exposure Slider (compact horizontal pill above zoom bar)
        exposureContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = SahlUi.roundedDrawable(hudPanel, 18 * dp, hudBorder, (1 * dp).toInt().coerceAtLeast(1))
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        }
        val sunIcon = SahlUi.iconView(
            c = this,
            iconRes = R.drawable.ic_sun,
            sizeDp = 16f,
            tintColor = gold,
            contentDesc = SahlUi.tr(this, "Exposure", "التعريض")
        ).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = SahlUi.dp(this@MainActivity, 4f)
        }
        exposureSeek = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams((142 * dp).toInt(), -2)
            SahlUi.styleSeekBar(this, goldAccent = true)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        cameraEngine.userAdjustedExposure = true
                        cameraEngine.setExposureIndex(exposureMin + progress)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        exposureContainer.addView(sunIcon)
        exposureContainer.addView(exposureSeek)

        // Bottom Controls Container / Dock (always pinned at bottom; nav bar inset applied dynamically)
        val bottomBasePadH = (16 * dp).toInt()
        val bottomBasePadTop = (8 * dp).toInt()
        val bottomBasePadBot = (20 * dp).toInt()
        bottomContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setBackgroundColor(SOLID_BAR_COLOR)
            setPadding(bottomBasePadH, bottomBasePadTop, bottomBasePadH, bottomBasePadBot)
        }

        // Zoom Pills (built dynamically from cameraInfo.zoomState)
        zoomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
        }
        rebuildZoomPills(minZoom, maxZoom, 1f)

        // Pro Manual Control Strip (collapsible)
        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            background = SahlUi.roundedDrawable(hudPanel, 18 * dp, hudBorder, (1 * dp).toInt().coerceAtLeast(1))
            setPadding((10 * dp).toInt(), (7 * dp).toInt(), (10 * dp).toInt(), (7 * dp).toInt())
        }
        proControlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        proSliderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, (5 * dp).toInt(), 0, 0)
        }
        proSliderLabel = TextView(this).apply {
            textSize = 11.5f
            setTextColor(gold)
            SahlUi.applyFont(this, bold = true)
            setPadding(0, 0, (6 * dp).toInt(), 0)
        }
        proSlider = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams((176 * dp).toInt(), -2)
            SahlUi.styleSeekBar(this, goldAccent = true)
        }
        proSliderRow.addView(proSliderLabel)
        proSliderRow.addView(proSlider)
        proPanel.addView(proControlRow)
        proPanel.addView(proSliderRow)

        viewfinderControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        viewfinderControls.addView(proPanel, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = (6 * dp).toInt() })
        viewfinderControls.addView(exposureContainer, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = (6 * dp).toInt() })
        viewfinderControls.addView(zoomBar)

        // Photo / Video Mode Tabs
        val modeTabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (2 * dp).toInt(), 0, (14 * dp).toInt())
        }
        fun modeTab(label: String, video: Boolean): TextView = TextView(this).apply {
            text = label
            textSize = 14f
            SahlUi.applyFont(this, bold = true)
            setPadding((18 * dp).toInt(), (6 * dp).toInt(), (18 * dp).toInt(), (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = (4 * dp).toInt()
                marginEnd = (4 * dp).toInt()
            }
            setOnClickListener {
                if (isRecording || isVideoMode == video) return@setOnClickListener
                if (video && !hasAudioPermission()) {
                    requestNeededPermissions()
                }
                cancelPhotoCaptureUi()
                isVideoMode = video
                if (isVideoMode) {
                    restoreScreenFlash()
                    focusRingView.hide()
                    if (proState.enabled) {
                        proState = proState.copy(enabled = false)
                        proPanel.visibility = View.GONE
                        histogramView.visibility = View.GONE
                        cameraEngine.setHistogramEnabled(false)
                        cameraEngine.applyProState(proState)
                    }
                }
                recordBoundSettings()
                cameraEngine.start(
                    photoMode = prefs.photoMode,
                    videoResolution = prefs.videoResolution,
                    flashMode = prefs.flashMode,
                    videoMode = isVideoMode,
                    aspectRatio = prefs.aspectRatio,
                    videoStabilization = prefs.videoStabilization,
                    videoFps60 = prefs.videoFps60
                ) {
                    refreshTopBarLabels()
                }
                refreshModeTabs()
            }
        }
        tabPhoto = modeTab(getString(R.string.photo), false)
        tabVideo = modeTab(getString(R.string.video), true)
        if (!isExternalImageIntent && !isExternalVideoIntent) {
            modeTabs.addView(tabPhoto)
            modeTabs.addView(tabVideo)
            bottomContainer.addView(modeTabs)
        }

        // Shutter Row: [Thumbnail]  [Shutter]  [Flip / Pause]
        val shutterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        btnThumbnail = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(hudScrim)
                setStroke((2 * dp).toInt(), gold)
            }
            contentDescription = SahlUi.tr(this@MainActivity, "Open gallery", "فتح المعرض")
            clipToOutline = true
            visibility = if (isExternalImageIntent || isExternalVideoIntent) View.INVISIBLE else View.VISIBLE
            setOnClickListener { openLastMedia() }
        }
        val thumbSlot = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(btnThumbnail, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(), Gravity.CENTER))
        }

        val shutterOuter = FrameLayout(this).apply {
            val size = (78 * dp).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke((4 * dp).toInt(), Color.WHITE)
            }
            contentDescription = getString(R.string.photo)
        }
        shutterInner = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
        }
        shutterOuter.addView(shutterInner, FrameLayout.LayoutParams((62 * dp).toInt(), (62 * dp).toInt(), Gravity.CENTER))
        btnShutter = shutterOuter
        btnShutter.setOnClickListener { onShutterPressed() }
        btnShutter.setOnLongClickListener {
            if (!photoCaptureInFlight && countDownTimer == null && !isVideoMode && !isExternalImageIntent && !isExternalVideoIntent && hasCameraPermission() && !proState.captureRaw) {
                startBurstCapture()
                true
            } else {
                false
            }
        }
        btnShutter.setOnTouchListener { _, event ->
            if (burstActive.get() && (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL)) {
                stopBurstCapture(showReview = true)
                true
            } else {
                false
            }
        }

        val rightSlot = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        btnFlip = circleIconButton(
            iconRes = R.drawable.ic_flip_camera,
            sizeDp = 48f,
            iconSizeDp = 24f,
            contentDesc = SahlUi.tr(this, "Switch camera", "تبديل الكاميرا")
        ) {
            if (!isRecording) {
                cancelPhotoCaptureUi()
                cameraEngine.flipCamera(
                    prefs.photoMode,
                    prefs.videoResolution,
                    prefs.flashMode,
                    prefs.aspectRatio,
                    prefs.videoStabilization,
                    prefs.videoFps60
                )
                refreshTopBarLabels()
            }
        }.first

        val pausePair = circleIconButton(
            iconRes = R.drawable.ic_pause,
            sizeDp = 48f,
            iconSizeDp = 22f,
            contentDesc = SahlUi.tr(this, "Pause recording", "إيقاف التسجيل مؤقتًا")
        ) {
            cameraEngine.togglePauseRecording(isPaused)
        }
        btnPauseResume = pausePair.first.apply { visibility = View.GONE }
        btnPauseResumeIcon = pausePair.second

        btnVideoSnapshot = circleIconButton(
            iconRes = R.drawable.ic_camera_snapshot,
            sizeDp = 44f,
            iconSizeDp = 20f,
            contentDesc = SahlUi.tr(this, "Take photo snapshot", "التقاط صورة أثناء الفيديو")
        ) {
            val loc = if (prefs.saveLocation) getLastKnownLocation() else null
            overlayView.triggerShutterBlink()
            shutterAudio.playShutter(prefs.shutterSound)
            cameraEngine.takeVideoSnapshot(
                folder = prefs.saveFolder,
                mirrorFront = prefs.mirrorFront,
                location = loc,
                stripMetadata = prefs.stripMetadata,
                onSaved = { uri ->
                    updateThumbnailFromUri(uri, false)
                    Toast.makeText(this@MainActivity, getString(R.string.saved_photo), Toast.LENGTH_SHORT).show()
                },
                onFailed = { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            )
        }.first.apply { visibility = View.GONE }

        rightSlot.addView(btnFlip, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(), Gravity.CENTER))
        rightSlot.addView(btnPauseResume, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(), Gravity.CENTER))
        rightSlot.addView(btnVideoSnapshot, FrameLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt(), Gravity.END or Gravity.CENTER_VERTICAL))

        shutterRow.addView(thumbSlot)
        shutterRow.addView(shutterOuter)
        shutterRow.addView(rightSlot)
        bottomContainer.addView(shutterRow, LinearLayout.LayoutParams(-1, -2))

        // Permanent bottom overlay: zoom/EV/Pro controls anchored directly above pinned bottomDock
        bottomOverlayContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = false
        }
        bottomOverlayContainer.addView(
            viewfinderControls,
            LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = (10 * dp).toInt()
            }
        )
        bottomOverlayContainer.addView(bottomContainer, LinearLayout.LayoutParams(-1, -2))
        root.addView(bottomOverlayContainer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        // Permission Overlay
        val permPad = (32 * dp).toInt()
        permissionOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            setBackgroundColor(SahlUi.color(this@MainActivity, R.color.sahl_surface))
            setPadding(permPad, permPad, permPad, permPad)
            visibility = View.GONE
        }
        permissionOverlay.addView(TextView(this).apply {
            text = getString(R.string.permission_needed)
            textSize = 16f
            setTextColor(SahlUi.color(this@MainActivity, R.color.sahl_text_primary))
            SahlUi.applyFont(this)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (18 * dp).toInt())
        })
        permissionOverlay.addView(
            SahlUi.pillButton(this, getString(R.string.grant_permission), SahlUi.PillStyle.PRIMARY) {
                requestNeededPermissions()
            }
        )
        root.addView(permissionOverlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(screenFlashOverlay, FrameLayout.LayoutParams(-1, -1))

        val relayoutListener = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if ((r - l) != (oldR - oldL) || (b - t) != (oldB - oldT)) {
                updateViewfinderLayout()
            }
        }
        root.addOnLayoutChangeListener(relayoutListener)
        topScroll.addOnLayoutChangeListener(relayoutListener)
        bottomContainer.addOnLayoutChangeListener(relayoutListener)

        // Cutout-safe top insets + navigation bar bottom insets
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val topSafe = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navSafe = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            lastTopSafeInset = topSafe.top
            val sideLeft = maxOf(topSafe.left, navSafe.left)
            val sideRight = maxOf(topSafe.right, navSafe.right)

            topScroll.setPadding(sideLeft, topSafe.top, sideRight, 0)
            viewfinderControls.setPadding(sideLeft, 0, sideRight, 0)
            bottomContainer.setPadding(
                bottomBasePadH + sideLeft,
                bottomBasePadTop,
                bottomBasePadH + sideRight,
                bottomBasePadBot + navSafe.bottom
            )
            permissionOverlay.setPadding(
                permPad + sideLeft,
                permPad + topSafe.top,
                permPad + sideRight,
                permPad + navSafe.bottom
            )

            updateViewfinderLayout()
            insets
        }

        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        refreshTopBarLabels()
        refreshModeTabs()
    }

    private fun cyclePhotoMode() {
        val available = mutableListOf(PhotoQualityMode.QUALITY)
        if (cameraEngine.isHdrSupported) available.add(PhotoQualityMode.HDR)
        if (cameraEngine.isNightSupported) available.add(PhotoQualityMode.NIGHT)
        available.add(PhotoQualityMode.FAST)
        val idx = available.indexOf(prefs.photoMode)
        val next = available[(idx + 1) % available.size]
        prefs.photoMode = next
        rebindCamera()
        refreshTopBarLabels()
    }

    private fun refreshTopBarLabels() {
        val flashIconRes: Int
        val flashLabel: String
        val flashActive: Boolean
        when {
            prefs.flashMode == 1 -> {
                flashIconRes = R.drawable.ic_flash_on
                flashLabel = getString(R.string.flash_on)
                flashActive = true
            }
            prefs.flashMode == 2 -> {
                flashIconRes = R.drawable.ic_flash_off
                flashLabel = getString(R.string.flash_off)
                flashActive = false
            }
            else -> {
                flashIconRes = R.drawable.ic_flash_auto
                flashLabel = getString(R.string.flash_auto)
                flashActive = false
            }
        }
        btnFlash.container.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        btnFlash.icon?.setImageResource(flashIconRes)
        btnFlash.label?.text = flashLabel
        btnFlash.container.contentDescription = flashLabel
        styleHudPill(btnFlash, active = flashActive)

        val isBack = !::cameraEngine.isInitialized || cameraEngine.lensFacing == CameraSelector.LENS_FACING_BACK
        val torchOn = ::cameraEngine.isInitialized && cameraEngine.isTorchOn
        btnTorch.container.visibility = if (isBack) View.VISIBLE else View.GONE
        styleHudPill(btnTorch, active = torchOn)

        btnAspect.container.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        btnAspect.label?.text = prefs.aspectRatio.label
        styleHudPill(btnAspect, active = false)

        btnQuality.container.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        btnQuality.label?.text = when (prefs.photoMode) {
            PhotoQualityMode.FAST -> getString(R.string.mode_fast)
            PhotoQualityMode.QUALITY -> getString(R.string.mode_quality)
            PhotoQualityMode.HDR -> getString(R.string.mode_hdr)
            PhotoQualityMode.NIGHT -> getString(R.string.mode_night)
        }
        styleHudPill(btnQuality, active = prefs.photoMode == PhotoQualityMode.HDR || prefs.photoMode == PhotoQualityMode.NIGHT)

        btnTimer.container.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        val timerLabel = when (prefs.timerSeconds) {
            3 -> getString(R.string.timer_3s)
            10 -> getString(R.string.timer_10s)
            else -> getString(R.string.timer_off)
        }
        btnTimer.label?.text = timerLabel
        btnTimer.container.contentDescription = timerLabel
        styleHudPill(btnTimer, active = prefs.timerSeconds > 0)

        btnPro.container.visibility = if (!isVideoMode && proCaps.hasAnyManual) View.VISIBLE else View.GONE
        styleHudPill(btnPro, active = proState.enabled)

        styleHudPill(btnCleanExif, active = prefs.stripMetadata)

        btnStab.container.visibility = if (isVideoMode && ::cameraEngine.isInitialized && cameraEngine.supportsVideoStabilization) View.VISIBLE else View.GONE
        styleHudPill(btnStab, active = prefs.videoStabilization)

        btnFps.container.visibility = if (isVideoMode && ::cameraEngine.isInitialized && cameraEngine.supportsVideo60Fps) View.VISIBLE else View.GONE
        btnFps.label?.text = if (prefs.videoFps60) "60" else "30"
        styleHudPill(btnFps, active = prefs.videoFps60)

        btnQrHistory.container.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        styleHudPill(btnQrHistory, active = false)
        styleHudPill(btnSettings, active = false)
    }

    private fun showQrBanner(text: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed || !::qrBanner.isInitialized) return@runOnUiThread
            lastQrText = text
            qrBannerText.text = QrDecoder.parseQrSummary(text)
            qrBanner.visibility = View.VISIBLE
            qrBanner.removeCallbacks(hideQrRunnable)
            qrBanner.postDelayed(hideQrRunnable, 4000L)
        }
    }

    private fun updateAeAfLockUi(locked: Boolean) {
        if (isFinishing || isDestroyed) return
        if (::aeAfLockPill.isInitialized) {
            aeAfLockPill.visibility = if (locked) View.VISIBLE else View.GONE
        }
        if (!locked && ::focusRingView.isInitialized) {
            focusRingView.hideIfLocked()
        }
    }

    private fun showFocusHint(message: String) {
        if (isFinishing || isDestroyed || !::focusHintPill.isInitialized) return
        focusHintPill.text = message
        focusHintPill.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideFocusHintRunnable)
        mainHandler.postDelayed(hideFocusHintRunnable, 1500L)
    }

    private fun showQrDialog(text: String) {
        val parsed = QrDecoder.parse(text)
        val actions = mutableListOf<Pair<String, () -> Unit>>()

        when (parsed.type) {
            QrDecoder.Companion.QrType.URL -> {
                actions.add(getString(R.string.qr_open) to {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
                actions.add(getString(R.string.qr_check_sahl) to {
                    try {
                        val intent = Intent().apply {
                            setClassName("com.sahl.tools", "com.sahl.tools.LinkActivity")
                            putExtra(Intent.EXTRA_TEXT, parsed.raw)
                        }
                        startActivity(intent)
                    } catch (_: Exception) {
                        Toast.makeText(this, "Sahl Tools not installed", Toast.LENGTH_SHORT).show()
                    }
                })
            }
            QrDecoder.Companion.QrType.WIFI -> {
                if (!parsed.wifiSsid.isNullOrBlank()) {
                    actions.add(getString(R.string.qr_wifi_connect) to {
                        connectToWifi(parsed)
                    })
                }
                if (!parsed.wifiPassword.isNullOrEmpty()) {
                    actions.add(getString(R.string.qr_copy_password) to {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Wi-Fi Password", parsed.wifiPassword))
                        Toast.makeText(this, getString(R.string.qr_copied), Toast.LENGTH_SHORT).show()
                    })
                }
                actions.add(getString(R.string.qr_wifi_settings) to {
                    try {
                        startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.CONTACT -> {
                actions.add(getString(R.string.qr_add_contact) to {
                    addContactFromQr(parsed.contact)
                })
            }
            QrDecoder.Companion.QrType.TEL -> {
                actions.add(getString(R.string.qr_call) to {
                    try {
                        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.MAILTO -> {
                actions.add(getString(R.string.qr_email) to {
                    try {
                        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.SMS -> {
                actions.add(getString(R.string.qr_sms) to {
                    try {
                        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.GEO -> {
                actions.add(getString(R.string.qr_maps) to {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.TEXT -> {
                actions.add(getString(R.string.qr_search_web) to {
                    try {
                        val q = Uri.encode(parsed.raw)
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
                    } catch (_: Exception) {}
                })
            }
        }

        actions.add(getString(R.string.qr_copy) to {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("QR", parsed.raw))
            Toast.makeText(this, getString(R.string.qr_copied), Toast.LENGTH_SHORT).show()
        })
        actions.add(getString(R.string.qr_share) to {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, parsed.raw)
            }
            startActivity(Intent.createChooser(share, null))
        })
        actions.add(getString(R.string.qr_history) to {
            showQrHistoryDialog()
        })

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val contentView = TextView(this).apply {
            this.text = parsed.raw
            textSize = 14f
            setTextColor(SahlUi.color(this@MainActivity, R.color.sahl_text_secondary))
            SahlUi.applyFont(this)
            setTextIsSelectable(true)
            setPadding(0, 0, 0, SahlUi.dp(this@MainActivity, 12f))
        }
        container.addView(contentView)

        lateinit var dialog: android.app.Dialog
        actions.forEachIndexed { idx, (label, action) ->
            val style = if (idx == 0) SahlUi.PillStyle.PRIMARY else SahlUi.PillStyle.TONAL
            val btn = SahlUi.pillButton(this, label, style) {
                dialog.dismiss()
                action.invoke()
            }
            container.addView(
                btn,
                LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = SahlUi.dp(this@MainActivity, 8f)
                }
            )
        }

        dialog = SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.qr_detected),
            customView = container,
            negativeText = getString(android.R.string.cancel)
        )
    }

    private fun refreshModeTabs() {
        val emerald = SahlUi.color(this, R.color.sahl_hud_emerald)
        val gold = SahlUi.color(this, R.color.sahl_gold)
        val strokePx = SahlUi.dp(this, 1.25f).coerceAtLeast(1)
        val radiusPx = SahlUi.dpF(this, 20f)

        tabPhoto.setTextColor(if (!isVideoMode) gold else Color.argb(165, 255, 255, 255))
        tabVideo.setTextColor(if (isVideoMode) gold else Color.argb(165, 255, 255, 255))
        tabPhoto.background = if (!isVideoMode) SahlUi.roundedDrawable(emerald, radiusPx, gold, strokePx) else null
        tabVideo.background = if (isVideoMode) SahlUi.roundedDrawable(emerald, radiusPx, gold, strokePx) else null

        val danger = SahlUi.color(this, R.color.sahl_danger)
        (shutterInner.background as? GradientDrawable)?.setColor(if (isVideoMode) danger else Color.WHITE)

        previewView.scaleType = if (isVideoMode || prefs.aspectRatio != PhotoAspectRatio.RATIO_4_3) {
            PreviewView.ScaleType.FILL_CENTER
        } else {
            PreviewView.ScaleType.FIT_CENTER
        }
        updateViewfinderLayout()
    }

    private fun updateViewfinderLayout() {
        if (!::rootLayout.isInitialized || !::viewfinderFrame.isInitialized) return
        val rootW = rootLayout.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val rootH = rootLayout.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val topH = if (::topScroll.isInitialized) topScroll.height else 0
        val bottomH = if (::bottomContainer.isInitialized) bottomContainer.height else 0

        val spec = computePreviewLayout(
            rootWidth = rootW,
            rootHeight = rootH,
            topBarHeight = topH,
            bottomDockHeight = bottomH,
            isVideoMode = isVideoMode,
            aspectRatio = prefs.aspectRatio
        )

        val desiredHeight = if (isVideoMode || prefs.aspectRatio == PhotoAspectRatio.FULL) {
            FrameLayout.LayoutParams.MATCH_PARENT
        } else {
            spec.heightPx
        }
        val vfLp = (viewfinderFrame.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, desiredHeight)
        val desiredGravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        if (
            vfLp.width != FrameLayout.LayoutParams.MATCH_PARENT ||
            vfLp.height != desiredHeight ||
            vfLp.topMargin != spec.topMarginPx ||
            vfLp.gravity != desiredGravity
        ) {
            vfLp.width = FrameLayout.LayoutParams.MATCH_PARENT
            vfLp.height = desiredHeight
            vfLp.topMargin = spec.topMarginPx
            vfLp.gravity = desiredGravity
            viewfinderFrame.layoutParams = vfLp
        }

        if (::topScroll.isInitialized) {
            topScroll.setBackgroundColor(barBackgroundColor(spec.overlapsTopBar))
        }
        if (::bottomContainer.isInitialized) {
            bottomContainer.setBackgroundColor(barBackgroundColor(spec.overlapsBottomDock))
        }

        val topOverlayMargin = maxOf(topH, spec.topMarginPx) + SahlUi.dp(this, 12f)
        fun updateTopMargin(view: View, margin: Int) {
            val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
            if (lp.topMargin != margin) {
                lp.topMargin = margin
                view.layoutParams = lp
            }
        }
        if (::qrBanner.isInitialized) updateTopMargin(qrBanner, topOverlayMargin)
        if (::aeAfLockPill.isInitialized) updateTopMargin(aeAfLockPill, topOverlayMargin)
        if (::focusHintPill.isInitialized) updateTopMargin(focusHintPill, topOverlayMargin)
        if (::histogramView.isInitialized) updateTopMargin(histogramView, topOverlayMargin)

        val badgeTop = maxOf(lastTopSafeInset + SahlUi.dp(this, 56f), topH + SahlUi.dp(this, 8f))
        if (::recordingBadgeContainer.isInitialized) updateTopMargin(recordingBadgeContainer, badgeTop)
        if (::burstBadge.isInitialized) updateTopMargin(burstBadge, badgeTop)
    }

    private fun buildZoomPresets(minZ: Float, maxZ: Float): List<ZoomPreset> {
        val list = mutableListOf<ZoomPreset>()
        if (minZ < 0.85f) list.add(ZoomPreset("0.6×", minZ))
        list.add(ZoomPreset("1×", 1f.coerceIn(minZ, maxZ)))
        if (maxZ >= 2f) list.add(ZoomPreset("2×", 2f))
        if (maxZ >= 3f) list.add(ZoomPreset("3×", 3f))
        if (maxZ >= 5f) list.add(ZoomPreset("5×", 5f))
        return list
    }

    private fun rebuildZoomPills(minZ: Float, maxZ: Float, currentZoom: Float) {
        if (!::zoomBar.isInitialized) return
        val nextPresets = buildZoomPresets(minZ, maxZ)
        if (nextPresets != zoomPresets) {
            zoomPresets = nextPresets
            zoomBar.removeAllViews()
            zoomPillViews.clear()
            val dp = resources.displayMetrics.density
            for (preset in zoomPresets) {
                val pill = TextView(this).apply {
                    text = preset.label
                    textSize = 12f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding((11 * dp).toInt(), (5 * dp).toInt(), (11 * dp).toInt(), (5 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                        marginStart = (4 * dp).toInt()
                        marginEnd = (4 * dp).toInt()
                    }
                    setOnClickListener {
                        val z = preset.ratio.coerceIn(minZoom, maxZoom)
                        cameraEngine.setZoomRatio(z)
                        updateZoomPills(z)
                    }
                }
                zoomPillViews.add(pill)
                zoomBar.addView(pill)
            }
        }
        updateZoomPills(currentZoom)
    }

    private fun updateZoomPills(currentZoom: Float) {
        if (zoomPresets.isEmpty() || zoomPillViews.size != zoomPresets.size) return
        val activeBg = SahlUi.color(this, R.color.sahl_hud_emerald)
        val idleBg = SahlUi.color(this, R.color.sahl_hud_scrim)
        val gold = SahlUi.color(this, R.color.sahl_gold)
        val border = SahlUi.color(this, R.color.sahl_hud_border)
        val radiusPx = SahlUi.dpF(this, 16f)
        val activeStroke = SahlUi.dp(this, 1.25f).coerceAtLeast(1)
        val idleStroke = SahlUi.dp(this, 0.75f).coerceAtLeast(1)

        val safeZoom = currentZoom.coerceAtLeast(0.01f)
        val activeIdx = zoomPresets.indices.minByOrNull { idx ->
            abs(ln(safeZoom.toDouble()) - ln(zoomPresets[idx].ratio.coerceAtLeast(0.01f).toDouble()))
        } ?: 0
        for (i in zoomPillViews.indices) {
            val active = i == activeIdx
            zoomPillViews[i].background = SahlUi.roundedDrawable(
                fillColor = if (active) activeBg else idleBg,
                radiusPx = radiusPx,
                strokeColor = if (active) gold else border,
                strokeWidthPx = if (active) activeStroke else idleStroke
            )
            zoomPillViews[i].setTextColor(if (active) gold else Color.WHITE)
        }
    }

    private fun updateRecordingUi(durationSec: Long, audioAmplitude: Double = 0.0) {
        val danger = SahlUi.color(this, R.color.sahl_danger)
        if (isRecording) {
            restoreScreenFlash()
            updateKeepScreenOn(true)
            recordingBadgeContainer.visibility = View.VISIBLE
            val mins = durationSec / 60
            val secs = durationSec % 60
            recordingBadge.text = String.format("%02d:%02d", mins, secs)
            micMeterView.setAmplitude(if (isPaused) 0.0 else audioAmplitude)
            btnFlip.visibility = View.GONE
            btnPauseResume.visibility = View.VISIBLE
            btnPauseResumeIcon.setImageResource(if (isPaused) R.drawable.ic_play else R.drawable.ic_pause)
            btnPauseResume.contentDescription = if (isPaused) {
                SahlUi.tr(this, "Resume recording", "استئناف التسجيل")
            } else {
                SahlUi.tr(this, "Pause recording", "إيقاف التسجيل مؤقتًا")
            }
            btnVideoSnapshot.visibility = if (::cameraEngine.isInitialized && cameraEngine.canTakeVideoSnapshot) View.VISIBLE else View.GONE
            topScroll.visibility = View.INVISIBLE
            topBar.visibility = View.INVISIBLE
            (shutterInner.background as? GradientDrawable)?.apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f
                setColor(danger)
            }
        } else {
            updateKeepScreenOn(shouldKeepScreenOn(isForeground = isActivityResumed, isRecording = false))
            recordingBadgeContainer.visibility = View.GONE
            micMeterView.setAmplitude(0.0)
            btnFlip.visibility = View.VISIBLE
            btnPauseResume.visibility = View.GONE
            btnVideoSnapshot.visibility = View.GONE
            topScroll.visibility = View.VISIBLE
            topBar.visibility = View.VISIBLE
            (shutterInner.background as? GradientDrawable)?.apply {
                shape = GradientDrawable.OVAL
                setColor(if (isVideoMode) danger else Color.WHITE)
            }
        }
    }

    private fun onShutterPressed() {
        if (!isActivityResumed || isFinishing || isDestroyed) return
        if (!hasCameraPermission()) {
            requestNeededPermissions()
            return
        }
        if (isVideoMode) {
            if (!isRecording) {
                restoreScreenFlash()
                updateKeepScreenOn(true)
                shutterAudio.playVideoStart(prefs.shutterSound)
            } else {
                shutterAudio.playVideoStop(prefs.shutterSound)
            }

            val videoOutUri = if (isExternalVideoIntent) externalOutputUri else null
            cameraEngine.startOrStopRecording(
                folder = prefs.saveFolder,
                withAudio = hasAudioPermission(),
                externalOutputUri = videoOutUri,
                onVideoSaved = { uri ->
                    if (isExternalVideoIntent) {
                        setResult(RESULT_OK, Intent().setData(videoOutUri ?: uri))
                        finish()
                    } else {
                        updateThumbnailFromUri(uri, true)
                    }
                },
                onFailed = { msg ->
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            )
            return
        }

        if (photoCaptureInFlight || cameraEngine.isCaptureInFlight() || countDownTimer != null || burstActive.get()) return
        val delaySec = prefs.timerSeconds
        if (delaySec > 0 && countDownTimer == null) {
            timerCountdownText.visibility = View.VISIBLE
            countDownTimer = object : CountDownTimer(delaySec * 1000L, 1000L) {
                override fun onTick(millisUntilFinished: Long) {
                    timerCountdownText.text = ((millisUntilFinished / 1000L) + 1L).toString()
                }

                override fun onFinish() {
                    countDownTimer = null
                    timerCountdownText.visibility = View.GONE
                    executePhotoCapture()
                }
            }.start()
        } else {
            executePhotoCapture()
        }
    }

    private fun executePhotoCapture() {
        if (photoCaptureInFlight || cameraEngine.isCaptureInFlight() || !isActivityResumed || isDestroyed || isFinishing || isVideoMode) return
        val generation = ++photoCaptureGeneration
        photoCaptureInFlight = true
        photoFeedbackPlayed = false
        btnShutter.isEnabled = false
        shutterInner.alpha = 0.72f
        btnShutter.contentDescription = SahlUi.tr(this, "Capturing — hold steady", "جارٍ الالتقاط — ثبّت الهاتف")
        try {
            val isFront = cameraEngine.lensFacing == CameraSelector.LENS_FACING_FRONT
            val needsScreenFlash = isFront && (prefs.flashMode == 1 || (prefs.flashMode == 0 && cameraEngine.isLowLight()))
            if (needsScreenFlash) {
                triggerScreenFlash { dispatchPhotoCapture(generation) }
            } else {
                dispatchPhotoCapture(generation)
            }
        } catch (e: Exception) {
            failPhotoDispatch(generation, e)
        }
    }

    private fun isCurrentPhoto(generation: Long): Boolean =
        generation == photoCaptureGeneration && photoCaptureInFlight &&
            isActivityResumed && !isDestroyed && !isFinishing

    private fun dispatchPhotoCapture(generation: Long) {
        if (!isCurrentPhoto(generation)) return
        try {
            performPhotoCaptureInternal(generation)
        } catch (e: Exception) {
            failPhotoDispatch(generation, e)
        }
    }

    private fun failPhotoDispatch(generation: Long, error: Exception) {
        if (!isCurrentPhoto(generation)) return
        finishPhotoCapture(generation)
        Toast.makeText(this, "${getString(R.string.capture_failed)}: ${error.message.orEmpty()}", Toast.LENGTH_SHORT).show()
    }

    private fun triggerScreenFlash(onReady: () -> Unit) {
        val lp = window.attributes
        if (savedScreenBrightness == null) savedScreenBrightness = lp.screenBrightness
        lp.screenBrightness = 1.0f
        window.attributes = lp
        screenFlashOverlay.visibility = View.VISIBLE
        val ready = Runnable {
            screenFlashReady = null
            onReady()
        }
        screenFlashReady = ready
        mainHandler.postDelayed(ready, 220L)
    }

    private fun restoreScreenFlash() {
        screenFlashReady?.let { mainHandler.removeCallbacks(it) }
        screenFlashReady = null
        if (::screenFlashOverlay.isInitialized) screenFlashOverlay.visibility = View.GONE
        savedScreenBrightness?.let { brightness ->
            savedScreenBrightness = null
            val lp = window.attributes
            lp.screenBrightness = brightness
            window.attributes = lp
        }
    }

    private fun photoExposureStarted(generation: Long) {
        if (!isCurrentPhoto(generation) || photoFeedbackPlayed) return
        photoFeedbackPlayed = true
        overlayView.triggerShutterBlink()
        shutterAudio.playShutter(prefs.shutterSound)
        btnShutter.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun finishPhotoCapture(generation: Long) {
        if (generation != photoCaptureGeneration) return
        photoCaptureInFlight = false
        restoreScreenFlash()
        if (isDestroyed || isFinishing || !::btnShutter.isInitialized) return
        btnShutter.isEnabled = true
        shutterInner.alpha = 1f
        btnShutter.contentDescription = getString(if (isVideoMode) R.string.video else R.string.photo)
    }

    private fun cancelPhotoCaptureUi() {
        countDownTimer?.cancel()
        countDownTimer = null
        if (::timerCountdownText.isInitialized) timerCountdownText.visibility = View.GONE
        finishPhotoCapture(++photoCaptureGeneration)
    }

    private fun performPhotoCaptureInternal(generation: Long) {
        if (!isCurrentPhoto(generation)) return

        val outUri = externalOutputUri
        if (isExternalImageIntent && outUri != null) {
            cameraEngine.takePhotoToUri(
                outputUri = outUri,
                mirrorFront = prefs.mirrorFront,
                onCaptureStarted = { photoExposureStarted(generation) },
                onSaved = {
                    if (!isCurrentPhoto(generation)) return@takePhotoToUri
                    finishPhotoCapture(generation)
                    setResult(RESULT_OK)
                    finish()
                },
                onFailed = { msg ->
                    if (!isCurrentPhoto(generation)) return@takePhotoToUri
                    finishPhotoCapture(generation)
                    Toast.makeText(this, "${getString(R.string.capture_failed)}: $msg", Toast.LENGTH_SHORT).show()
                }
            )
            return
        }

        val shouldEnhanceHd = prefs.photoMode == PhotoQualityMode.QUALITY
        val loc = if (prefs.saveLocation && !prefs.stripMetadata) getLastKnownLocation() else null
        if (!isExternalImageIntent) {
            pendingPhotoSaves++
            openGalleryWhenSaved = false
        }
        val onSaved: (Uri) -> Unit = saved@{ uri ->
            finishPhotoCapture(generation)
            if (isExternalImageIntent) {
                if (generation != photoCaptureGeneration || !isActivityResumed || isFinishing || isDestroyed) return@saved
                setResult(RESULT_OK, Intent().setData(uri))
                finish()
            } else {
                pendingPhotoSaves = (pendingPhotoSaves - 1).coerceAtLeast(0)
                if (isDestroyed || isFinishing) return@saved
                recordSessionItem(uri, isVideo = false)
                lastMediaUri = uri
                lastMediaIsVideo = false
                if (!shouldEnhanceHd && prefs.aspectRatio != PhotoAspectRatio.RATIO_1_1) {
                    updateThumbnailFromUri(uri, false)
                } else if (proState.enabled && proState.captureRaw) {
                    updateThumbnailFromUri(uri, false)
                }
                if (openGalleryWhenSaved && pendingPhotoSaves == 0) {
                    openGalleryWhenSaved = false
                    openLastMedia()
                }
            }
        }
        val onFailed: (String) -> Unit = { msg ->
            finishPhotoCapture(generation)
            if (!isExternalImageIntent) {
                pendingPhotoSaves = (pendingPhotoSaves - 1).coerceAtLeast(0)
                if (pendingPhotoSaves == 0) openGalleryWhenSaved = false
            }
            if (!isDestroyed && !isFinishing) {
                Toast.makeText(this, "${getString(R.string.capture_failed)}: $msg", Toast.LENGTH_SHORT).show()
            }
        }

        try {
        if (proState.enabled && proState.captureRaw && proCaps.supportsRaw) {
            cameraEngine.takeRawPhoto(
                photoMode = prefs.photoMode,
                videoResolution = prefs.videoResolution,
                flashMode = prefs.flashMode,
                aspectRatio = prefs.aspectRatio,
                folder = prefs.saveFolder,
                location = loc,
                stripMetadata = prefs.stripMetadata,
                proState = proState,
                onSaved = onSaved,
                onFailed = onFailed
            )
            return
        }

        val started = cameraEngine.takePhoto(
            folder = prefs.saveFolder,
            mirrorFront = prefs.mirrorFront,
            location = loc,
            enhanceHd = shouldEnhanceHd,
            stripMetadata = prefs.stripMetadata,
            cropToSquare = prefs.aspectRatio == PhotoAspectRatio.RATIO_1_1,
            onCaptureStarted = { photoExposureStarted(generation) },
            onCaptureComplete = { if (!isExternalImageIntent) finishPhotoCapture(generation) },
            onQuickThumbnail = { bmp ->
                if (generation == photoCaptureGeneration && !isDestroyed && !isFinishing) {
                    btnThumbnail.setImageBitmap(bmp)
                }
            },
            onSaved = onSaved,
            onFailed = onFailed
        )
        if (!started) {
            if (!isExternalImageIntent) {
                pendingPhotoSaves = (pendingPhotoSaves - 1).coerceAtLeast(0)
                if (pendingPhotoSaves == 0) openGalleryWhenSaved = false
            }
            finishPhotoCapture(generation)
        }
        } catch (e: Exception) {
            onFailed(e.message.orEmpty())
        }
    }

    @SuppressLint("MissingPermission")
    private fun getLastKnownLocation(): Location? {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) return null
        val lm = getSystemService(LocationManager::class.java) ?: return null
        return lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
    }

    private fun recordSessionItem(uri: Uri, isVideo: Boolean) {
        sessionItems.removeAll { it.uri == uri }
        sessionItems.add(0, SessionItem(uri, isVideo))
        while (sessionItems.size > 50) {
            sessionItems.removeAt(sessionItems.lastIndex)
        }
    }

    private fun updateThumbnailFromUri(uri: Uri, isVideo: Boolean) {
        recordSessionItem(uri, isVideo)
        lastMediaUri = uri
        lastMediaIsVideo = isVideo
        if (isFinishing || isDestroyed) return
        thumbnailCoalescer.submit(uri) { bmp ->
            if (isFinishing || isDestroyed) {
                bmp?.recycle()
                return@submit
            }
            if (bmp != null) {
                btnThumbnail.setImageBitmap(bmp)
            } else {
                refreshThumbnail()
            }
        }
    }

    private fun refreshThumbnail() {
        submitBackground {
            val latest = MediaSaver.loadLatestMedia(this, prefs.saveFolder)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (latest != null) {
                    lastMediaUri = latest.uri
                    lastMediaIsVideo = latest.isVideo
                    btnThumbnail.setImageBitmap(latest.thumbnail)
                }
            }
        }
    }

    private fun openLastMedia() {
        if (pendingPhotoSaves > 0) {
            openGalleryWhenSaved = true
            return
        }
        val latestSession = sessionItems.firstOrNull()
        val uri = latestSession?.uri ?: lastMediaUri ?: return
        val isVideo = latestSession?.isVideo ?: lastMediaIsVideo
        val mime = if (isVideo) "video/*" else "image/*"

        if (CameraHealthCheck.isGalleryInstalled(this)) {
            val sessionUris = if (sessionItems.isNotEmpty()) {
                sessionItems.map { it.uri }
            } else {
                listOf(uri)
            }
            val sahlIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                setPackage(CameraHealthCheck.SAHL_GALLERY_PACKAGE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putParcelableArrayListExtra("com.sahl.extra.SESSION_URIS", ArrayList(sessionUris))
                putExtra("com.sahl.extra.CAMERA_ROLL", true)
                if (sessionUris.isNotEmpty()) {
                    val clip = ClipData.newUri(contentResolver, "session_media", sessionUris[0])
                    for (i in 1 until sessionUris.size) {
                        clip.addItem(ClipData.Item(sessionUris[i]))
                    }
                    clipData = clip
                }
            }
            try {
                startActivity(sahlIntent)
                return
            } catch (_: Exception) { }
        }

        if (sessionItems.isNotEmpty()) {
            SessionPreview.show(this, sessionItems, backgroundExecutor) {
                val head = sessionItems.firstOrNull()
                if (head != null) {
                    lastMediaUri = head.uri
                    lastMediaIsVideo = head.isVideo
                    submitBackground {
                        val bmp = MediaSaver.loadThumbnailForUri(this, head.uri)
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            if (bmp != null) btnThumbnail.setImageBitmap(bmp)
                            else refreshThumbnail()
                        }
                    }
                } else {
                    lastMediaUri = null
                    lastMediaIsVideo = false
                    btnThumbnail.setImageDrawable(null)
                    refreshThumbnail()
                }
            }
            return
        }

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(viewIntent)
        } catch (_: Exception) {
            Toast.makeText(this, getString(R.string.no_gallery_app), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            onShutterPressed()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun addContactFromQr(contact: QrDecoder.Companion.QrContact?) {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            type = ContactsContract.Contacts.CONTENT_TYPE
            contact?.name?.let { putExtra(ContactsContract.Intents.Insert.NAME, it) }
            contact?.phone?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
            contact?.email?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
            contact?.org?.let { putExtra(ContactsContract.Intents.Insert.COMPANY, it) }
            contact?.address?.let { putExtra(ContactsContract.Intents.Insert.POSTAL, it) }
            contact?.note?.let { putExtra(ContactsContract.Intents.Insert.NOTES, it) }
        }
        val sahlIntent = Intent(intent).setPackage("com.sahl.contacts")
        try {
            startActivity(sahlIntent)
        } catch (_: Exception) {
            try {
                startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(this, "No contacts app found", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun connectToWifi(parsed: QrDecoder.Companion.QrParsed) {
        val ssid = parsed.wifiSsid
        if (!ssid.isNullOrBlank()) {
            try {
                val builder = WifiNetworkSuggestion.Builder().setSsid(ssid)
                val pass = parsed.wifiPassword
                val sec = parsed.wifiSecurity?.uppercase() ?: ""
                if (!pass.isNullOrEmpty() && sec != "NOPASS") {
                    if (sec.contains("WPA3") || sec.contains("SAE")) {
                        builder.setWpa3Passphrase(pass)
                    } else {
                        builder.setWpa2Passphrase(pass)
                    }
                }
                if (parsed.wifiHidden) {
                    builder.setIsHiddenSsid(true)
                }
                val bundle = Bundle().apply {
                    putParcelableArrayList(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(builder.build()))
                }
                val addIntent = Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putExtras(bundle)
                startActivity(addIntent)
                return
            } catch (_: Exception) { }
        }
        try {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        } catch (_: Exception) { }
    }

    private fun showQrHistoryDialog() {
        val entries = qrHistory.getAll()
        if (entries.isEmpty()) {
            SahlUi.sahlAlertDialog(
                c = this,
                title = getString(R.string.qr_history),
                message = getString(R.string.qr_history_empty),
                positiveText = getString(android.R.string.ok)
            )
            return
        }
        val surfaceElevated = SahlUi.color(this, R.color.sahl_surface_elevated)
        val outline = SahlUi.color(this, R.color.sahl_outline)
        val textPrimary = SahlUi.color(this, R.color.sahl_text_primary)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        lateinit var dialog: android.app.Dialog
        for (e in entries) {
            val row = TextView(this).apply {
                text = "${e.type} · ${e.summary}"
                textSize = 14f
                setTextColor(textPrimary)
                SahlUi.applyFont(this)
                setPadding(
                    SahlUi.dp(this@MainActivity, 12f),
                    SahlUi.dp(this@MainActivity, 11f),
                    SahlUi.dp(this@MainActivity, 12f),
                    SahlUi.dp(this@MainActivity, 11f)
                )
                background = SahlUi.rippleDrawable(
                    c = this@MainActivity,
                    fillColor = surfaceElevated,
                    radiusDp = 12f,
                    strokeColor = outline,
                    strokeWidthDp = 0.75f
                )
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = SahlUi.dp(this@MainActivity, 6f)
                }
                setOnClickListener {
                    dialog.dismiss()
                    showQrDialog(e.raw)
                }
            }
            list.addView(row)
        }
        dialog = SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.qr_history),
            customView = list,
            neutralText = getString(R.string.qr_history_clear),
            onNeutral = { qrHistory.clear() },
            negativeText = getString(android.R.string.cancel)
        )
    }

    private fun rebuildProControls() {
        if (!::proControlRow.isInitialized) return
        proControlRow.removeAllViews()
        val dp = resources.displayMetrics.density
        val activeBg = SahlUi.color(this, R.color.sahl_hud_emerald)
        val idleBg = SahlUi.color(this, R.color.sahl_hud_chip_idle)
        val gold = SahlUi.color(this, R.color.sahl_gold)
        val border = SahlUi.color(this, R.color.sahl_hud_border)

        fun proChip(label: String, active: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 11.5f
            SahlUi.applyFont(this, bold = true)
            setTextColor(if (active) gold else Color.WHITE)
            setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
            background = SahlUi.rippleDrawable(
                c = this@MainActivity,
                fillColor = if (active) activeBg else idleBg,
                radiusDp = 12f,
                strokeColor = if (active) gold else border,
                strokeWidthDp = if (active) 1.25f else 0.75f
            )
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (5 * dp).toInt() }
            setOnClickListener { onClick() }
        }

        if (proCaps.supportsIso) {
            proControlRow.addView(proChip(proState.iso?.let { "ISO $it" } ?: "ISO", activeProControl == "ISO" && proSliderRow.visibility == View.VISIBLE) {
                showProSlider("ISO")
            })
        }
        if (proCaps.supportsShutter) {
            proControlRow.addView(proChip(proState.shutterNs?.let { ProMath.formatShutterNs(it) } ?: "S", activeProControl == "S" && proSliderRow.visibility == View.VISIBLE) {
                showProSlider("S")
            })
        }
        if (proCaps.supportsManualFocus) {
            proControlRow.addView(proChip(if (proState.focusDistance != null) "MF" else "AF", activeProControl == "MF" && proSliderRow.visibility == View.VISIBLE) {
                showProSlider("MF")
            })
        }
        if (proCaps.supportsWhiteBalance) {
            proControlRow.addView(proChip("WB:${proState.wbPreset.label}", proState.wbPreset != WbPreset.AUTO) {
                val presets = WbPreset.entries
                val next = presets[(presets.indexOf(proState.wbPreset) + 1) % presets.size]
                proState = proState.copy(wbPreset = next)
                cameraEngine.applyProState(proState)
                if (next == WbPreset.KELVIN) showProSlider("WB") else proSliderRow.visibility = View.GONE
                rebuildProControls()
            })
        }
        proControlRow.addView(proChip(getString(R.string.pro_hist), proState.showHistogram) {
            val next = !proState.showHistogram
            proState = proState.copy(showHistogram = next)
            cameraEngine.setHistogramEnabled(proState.enabled && next)
            histogramView.visibility = if (proState.enabled && next) View.VISIBLE else View.GONE
            rebuildProControls()
        })
        if (proCaps.supportsRaw) {
            proControlRow.addView(proChip(getString(R.string.pro_raw), proState.captureRaw) {
                proState = proState.copy(captureRaw = !proState.captureRaw)
                rebuildProControls()
            })
        }
        proControlRow.addView(proChip(getString(R.string.pro_auto), false) {
            proState = ProState(enabled = true, showHistogram = proState.showHistogram)
            proSliderRow.visibility = View.GONE
            cameraEngine.applyProState(proState)
            rebuildProControls()
        })
    }

    private fun showProSlider(mode: String) {
        if (proSliderRow.visibility == View.VISIBLE && activeProControl == mode) {
            proSliderRow.visibility = View.GONE
            rebuildProControls()
            return
        }
        activeProControl = mode
        proSliderRow.visibility = View.VISIBLE
        proSlider.setOnSeekBarChangeListener(null)

        when (mode) {
            "ISO" -> {
                val range = proCaps.isoRange ?: return
                proSlider.max = 100
                val cur = proState.iso ?: range.lower
                val prog = ((cur - range.lower).toFloat() / (range.upper - range.lower).coerceAtLeast(1) * 100f).toInt().coerceIn(0, 100)
                proSlider.progress = prog
                proSliderLabel.text = "ISO ${proState.iso ?: "Auto"}"
                proSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val v = range.lower + ((range.upper - range.lower) * p / 100f).toInt()
                        proState = proState.copy(iso = v)
                        proSliderLabel.text = "ISO $v"
                        cameraEngine.applyProState(proState)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) { rebuildProControls() }
                })
            }
            "S" -> {
                val range = proCaps.shutterRangeNs ?: return
                val minNs = range.lower.coerceAtLeast(100_000L)
                val maxNs = range.upper.coerceAtMost(2_000_000_000L)
                proSlider.max = 100
                proSlider.progress = 50
                proSliderLabel.text = proState.shutterNs?.let { ProMath.formatShutterNs(it) } ?: "Auto"
                proSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val ratio = p / 100.0
                        val ns = (minNs * Math.pow((maxNs.toDouble() / minNs.toDouble()), ratio)).toLong()
                        proState = proState.copy(shutterNs = ns)
                        proSliderLabel.text = ProMath.formatShutterNs(ns)
                        cameraEngine.applyProState(proState)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) { rebuildProControls() }
                })
            }
            "MF" -> {
                val maxD = proCaps.minFocusDistance
                proSlider.max = 100
                val cur = proState.focusDistance ?: 0f
                proSlider.progress = ((cur / maxD.coerceAtLeast(0.01f)) * 100f).toInt().coerceIn(0, 100)
                proSliderLabel.text = "MF ${String.format(java.util.Locale.US, "%.1f", cur)}"
                proSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val dist = maxD * (p / 100f)
                        proState = proState.copy(focusDistance = dist)
                        proSliderLabel.text = "MF ${String.format(java.util.Locale.US, "%.1f", dist)}"
                        cameraEngine.applyProState(proState)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) { rebuildProControls() }
                })
            }
            "WB" -> {
                proSlider.max = 80
                proSlider.progress = ((proState.wbKelvin - 2000) / 100).coerceIn(0, 80)
                proSliderLabel.text = "${proState.wbKelvin}K"
                proSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val k = 2000 + p * 100
                        proState = proState.copy(wbKelvin = k)
                        proSliderLabel.text = "${k}K"
                        cameraEngine.applyProState(proState)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) { rebuildProControls() }
                })
            }
        }
        rebuildProControls()
    }

    private fun startBurstCapture() {
        if (burstActive.getAndSet(true)) return
        burstStopRunnable?.let { mainHandler.removeCallbacks(it) }
        burstStopRunnable = null
        currentBurstSession?.requestCleanup()

        val session = BurstSession.create<BurstFrame>(cacheDir, burstSessionSeq.incrementAndGet())
        currentBurstSession = session
        burstBadge.visibility = View.VISIBLE
        burstBadge.text = getString(R.string.burst_count, 0)

        val tick = object : Runnable {
            override fun run() {
                if (!burstActive.get() || currentBurstSession !== session || session.currentCount() >= session.maxFrames) {
                    if (session.currentCount() >= session.maxFrames) stopBurstCapture(showReview = true)
                    return
                }
                if (session.tryBeginFrame()) {
                    cameraEngine.takeBurstFrame(
                        onFrame = { bytes, rot, mirror ->
                            try {
                                val written = session.writeFrame(bytes) ?: return@takeBurstFrame
                                val mirrorUsed = mirror && prefs.mirrorFront
                                val thumb = HdEnhancer.decodeQuickThumbnail(bytes, rot, mirrorUsed)
                                val sharp = if (thumb != null) {
                                    val px = IntArray(thumb.width * thumb.height)
                                    thumb.getPixels(px, 0, thumb.width, 0, 0, thumb.width, thumb.height)
                                    ProMath.computeSharpness(px, thumb.width, thumb.height)
                                } else 0f
                                if (!session.addFrameIfOpen(BurstFrame(written.file, rot, mirrorUsed, sharp, thumb))) {
                                    return@takeBurstFrame
                                }
                                runOnUiThread {
                                    if (isFinishing || isDestroyed) return@runOnUiThread
                                    if (currentBurstSession === session && burstActive.get()) {
                                        shutterAudio.playShutter(prefs.shutterSound)
                                        burstBadge.text = getString(R.string.burst_count, written.index)
                                    }
                                }
                            } finally {
                                session.finishFrame()
                            }
                        },
                        onError = {
                            session.finishFrame()
                        }
                    )
                }
                mainHandler.postDelayed(this, 140L)
            }
        }
        burstRunnable = tick
        mainHandler.post(tick)
    }

    private fun stopBurstCapture(showReview: Boolean) {
        val wasActive = burstActive.getAndSet(false)
        burstRunnable?.let { mainHandler.removeCallbacks(it) }
        burstRunnable = null
        burstBadge.visibility = View.GONE

        if (!showReview) {
            burstStopRunnable?.let { mainHandler.removeCallbacks(it) }
            burstStopRunnable = null
            currentBurstSession?.requestCleanup()
            currentBurstSession = null
            return
        }
        if (!wasActive) return

        val session = currentBurstSession ?: return
        burstStopRunnable?.let { mainHandler.removeCallbacks(it) }
        val stopTask = Runnable {
            burstStopRunnable = null
            if (currentBurstSession !== session) return@Runnable
            val snapshot = session.closeAndSnapshot()
            if (snapshot.isNotEmpty() && !isFinishing && !isDestroyed) {
                showBurstReviewDialog(session, snapshot)
            } else {
                session.requestCleanup()
                if (currentBurstSession === session) currentBurstSession = null
            }
        }
        burstStopRunnable = stopTask
        mainHandler.postDelayed(stopTask, 250L)
    }

    private fun showBurstReviewDialog(session: BurstSession<BurstFrame>, frames: List<BurstFrame>) {
        val bestIdx = frames.indices.maxByOrNull { frames[it].sharpness } ?: 0
        var selectedIdx = bestIdx
        val dp = resources.displayMetrics.density
        val previewImg = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(-1, (220 * dp).toInt()).apply { bottomMargin = (10 * dp).toInt() }
            frames[bestIdx].thumb?.let { setImageBitmap(it) }
        }
        val strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val thumbViews = mutableListOf<FrameLayout>()

        val gold = SahlUi.color(this, R.color.sahl_gold)
        val hudEmerald = SahlUi.color(this, R.color.sahl_hud_emerald)

        fun refreshBorders() {
            thumbViews.forEachIndexed { i, box ->
                box.background = GradientDrawable().apply {
                    setStroke((3 * dp).toInt(), if (i == selectedIdx) gold else Color.TRANSPARENT)
                    cornerRadius = 8 * dp
                }
            }
        }

        frames.forEachIndexed { idx, frame ->
            val box = FrameLayout(this).apply {
                setPadding((3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt(), (3 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams((68 * dp).toInt(), (68 * dp).toInt()).apply { marginEnd = (6 * dp).toInt() }
                setOnClickListener {
                    selectedIdx = idx
                    frame.thumb?.let { previewImg.setImageBitmap(it) }
                    refreshBorders()
                }
            }
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                frame.thumb?.let { setImageBitmap(it) }
            }
            box.addView(iv, FrameLayout.LayoutParams(-1, -1))
            if (idx == bestIdx) {
                val badge = TextView(this).apply {
                    text = getString(R.string.burst_best_badge)
                    textSize = 9.5f
                    SahlUi.applyFont(this, bold = true)
                    setTextColor(Color.WHITE)
                    setBackgroundColor(hudEmerald)
                    setPadding((4 * dp).toInt(), (1 * dp).toInt(), (4 * dp).toInt(), (1 * dp).toInt())
                }
                box.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
            }
            thumbViews.add(box)
            strip.addView(box)
        }
        refreshBorders()

        val rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(previewImg)
            addView(HorizontalScrollView(this@MainActivity).apply { addView(strip) })
        }

        val loc = if (prefs.saveLocation && !prefs.stripMetadata) getLastKnownLocation() else null
        fun cleanupThisSession() {
            session.requestCleanup()
            if (currentBurstSession === session) currentBurstSession = null
        }

        fun saveFrames(toSave: List<BurstFrame>) {
            submitBackground {
                val savedUris = mutableListOf<Uri>()
                var lastUri: Uri? = null
                try {
                    for (f in toSave) {
                        val bytes = try { f.file.readBytes() } catch (_: Exception) { continue }
                        val u = HdEnhancer.enhanceAndSave(
                            context = this,
                            jpegBytes = bytes,
                            rotationDegrees = f.rot,
                            mirrorHorizontal = f.mirror,
                            folder = prefs.saveFolder,
                            location = loc,
                            stripMetadata = prefs.stripMetadata,
                            cropToSquare = prefs.aspectRatio == PhotoAspectRatio.RATIO_1_1,
                            applyEnhancement = prefs.photoMode == PhotoQualityMode.QUALITY
                        )
                        if (u != null) {
                            savedUris.add(u)
                            lastUri = u
                        }
                    }
                } finally {
                    session.requestCleanup()
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (currentBurstSession === session) currentBurstSession = null
                    for (u in savedUris) {
                        recordSessionItem(u, isVideo = false)
                    }
                    if (lastUri != null) {
                        updateThumbnailFromUri(lastUri, false)
                        Toast.makeText(this, getString(R.string.saved_photo), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        SahlUi.sahlAlertDialog(
            c = this,
            title = getString(R.string.burst_review_title),
            customView = rootView,
            positiveText = getString(R.string.burst_keep_best),
            onPositive = { saveFrames(listOf(frames[selectedIdx])) },
            neutralText = getString(R.string.burst_keep_all),
            onNeutral = { saveFrames(frames) },
            negativeText = getString(R.string.burst_discard),
            onNegative = { cleanupThisSession() },
            onCancel = { cleanupThisSession() }
        )
    }

    private class FocusRingView(context: android.content.Context) : View(context) {
        private enum class State { HIDDEN, SEARCHING, SUCCESS, FAILED, LOCKED }

        private val dp = resources.displayMetrics.density
        private val successColor = SahlUi.color(context, R.color.sahl_focus_success)
        private val failedColor = SahlUi.color(context, R.color.sahl_focus_failed)
        private val lockedColor = SahlUi.color(context, R.color.sahl_gold)
        private var state = State.HIDDEN
        private var cx = -1f
        private var cy = -1f

        private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * dp
        }
        private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * dp
        }
        private val hideRunnable = Runnable {
            if (state != State.LOCKED) {
                state = State.HIDDEN
                invalidate()
            }
        }

        fun showSearching(x: Float, y: Float) {
            removeCallbacks(hideRunnable)
            cx = x
            cy = y
            state = State.SEARCHING
            invalidate()
        }

        fun showResult(x: Float, y: Float, focused: Boolean) {
            removeCallbacks(hideRunnable)
            cx = x
            cy = y
            state = if (focused) State.SUCCESS else State.FAILED
            invalidate()
            postDelayed(hideRunnable, if (focused) 1000L else 900L)
        }

        fun showLocked(x: Float, y: Float) {
            removeCallbacks(hideRunnable)
            cx = x
            cy = y
            state = State.LOCKED
            invalidate()
        }

        fun hideIfLocked() {
            if (state == State.LOCKED) {
                hide()
            }
        }

        fun hide() {
            removeCallbacks(hideRunnable)
            state = State.HIDDEN
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (state == State.HIDDEN || cx < 0f || cy < 0f) return
            val radius = when (state) {
                State.SEARCHING -> 34f * dp
                State.SUCCESS -> 28f * dp
                State.FAILED -> 30f * dp
                State.LOCKED -> 30f * dp
                State.HIDDEN -> return
            }
            when (state) {
                State.SEARCHING -> {
                    outerPaint.color = Color.argb(235, 255, 255, 255)
                    innerPaint.color = Color.argb(140, 255, 255, 255)
                }
                State.SUCCESS -> {
                    outerPaint.color = successColor
                    innerPaint.color = Color.argb(220, 255, 255, 255)
                }
                State.FAILED -> {
                    outerPaint.color = failedColor
                    innerPaint.color = Color.argb(180, 255, 255, 255)
                }
                State.LOCKED -> {
                    outerPaint.color = lockedColor
                    innerPaint.color = Color.argb(210, Color.red(lockedColor), Color.green(lockedColor), Color.blue(lockedColor))
                }
                State.HIDDEN -> return
            }
            canvas.drawCircle(cx, cy, radius, outerPaint)
            canvas.drawCircle(cx, cy, radius - 3.5f * dp, innerPaint)
            if (state == State.LOCKED) {
                val tick = 5f * dp
                canvas.drawLine(cx - radius, cy, cx - radius + tick, cy, outerPaint)
                canvas.drawLine(cx + radius - tick, cy, cx + radius, cy, outerPaint)
                canvas.drawLine(cx, cy - radius, cx, cy - radius + tick, outerPaint)
                canvas.drawLine(cx, cy + radius - tick, cx, cy + radius, outerPaint)
            }
        }
    }

    private class MicMeterView(context: android.content.Context) : View(context) {
        private var level = 0f
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        fun setAmplitude(amplitude: Double) {
            val norm = (amplitude / 12000.0).toFloat().coerceIn(0f, 1f)
            level = level * 0.4f + norm * 0.6f
            postInvalidateOnAnimation()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val bars = 5
            val gap = w * 0.1f
            val barW = (w - gap * (bars - 1)) / bars
            val multipliers = floatArrayOf(0.55f, 0.85f, 1.0f, 0.75f, 0.5f)
            for (i in 0 until bars) {
                val barH = (h * (0.22f + level * 0.78f * multipliers[i])).coerceIn(h * 0.2f, h)
                val left = i * (barW + gap)
                val top = (h - barH) / 2f
                canvas.drawRoundRect(left, top, left + barW, top + barH, barW / 2f, barW / 2f, barPaint)
            }
        }
    }

    companion object {
        val SOLID_BAR_COLOR: Int = 0xFF000000.toInt()
        val OVERLAY_BAR_SCRIM_COLOR: Int = 0x88000000.toInt()

        data class PreviewLayoutSpec(
            val widthPx: Int,
            val heightPx: Int,
            val topMarginPx: Int,
            val overlapsTopBar: Boolean,
            val overlapsBottomDock: Boolean
        )

        fun barBackgroundColor(overlapsPreview: Boolean): Int =
            if (overlapsPreview) OVERLAY_BAR_SCRIM_COLOR else SOLID_BAR_COLOR

        fun computePreviewLayout(
            rootWidth: Int,
            rootHeight: Int,
            topBarHeight: Int,
            bottomDockHeight: Int,
            isVideoMode: Boolean,
            aspectRatio: PhotoAspectRatio
        ): PreviewLayoutSpec {
            if (rootWidth <= 0 || rootHeight <= 0) {
                return PreviewLayoutSpec(
                    widthPx = rootWidth.coerceAtLeast(0),
                    heightPx = rootHeight.coerceAtLeast(0),
                    topMarginPx = 0,
                    overlapsTopBar = true,
                    overlapsBottomDock = true
                )
            }
            if (isVideoMode || aspectRatio == PhotoAspectRatio.FULL) {
                return PreviewLayoutSpec(
                    widthPx = rootWidth,
                    heightPx = rootHeight,
                    topMarginPx = 0,
                    overlapsTopBar = true,
                    overlapsBottomDock = true
                )
            }
            val rawTargetH = when (aspectRatio) {
                PhotoAspectRatio.RATIO_4_3 -> (rootWidth * 4f / 3f).toInt()
                PhotoAspectRatio.RATIO_16_9 -> (rootWidth * 16f / 9f).toInt()
                PhotoAspectRatio.RATIO_1_1 -> rootWidth
                PhotoAspectRatio.FULL -> rootHeight
            }
            val heightPx = rawTargetH.coerceIn(1, rootHeight)
            val availTop = topBarHeight.coerceIn(0, rootHeight)
            val availBottom = (rootHeight - bottomDockHeight).coerceIn(availTop, rootHeight)
            val availH = (availBottom - availTop).coerceAtLeast(0)
            val topMarginPx = if (heightPx <= availH) {
                availTop + (availH - heightPx) / 2
            } else {
                minOf(availTop, rootHeight - heightPx).coerceAtLeast(0)
            }
            val previewBottom = topMarginPx + heightPx
            return PreviewLayoutSpec(
                widthPx = rootWidth,
                heightPx = heightPx,
                topMarginPx = topMarginPx,
                overlapsTopBar = topMarginPx < availTop,
                overlapsBottomDock = previewBottom > availBottom
            )
        }

        fun shouldKeepScreenOn(isForeground: Boolean, isRecording: Boolean): Boolean =
            isForeground || isRecording
    }
}
