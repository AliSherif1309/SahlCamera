package com.sahl.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.Bundle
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ln

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var qrHistory: QrHistoryStore
    private lateinit var previewView: PreviewView
    private lateinit var overlayView: GridOverlayView
    private lateinit var focusRingView: FocusRingView
    private lateinit var cameraEngine: CameraEngine
    private val shutterAudio = MediaSaver.ShutterAudio()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val backgroundExecutor: ExecutorService = Executors.newFixedThreadPool(2)

    private lateinit var permissionOverlay: LinearLayout
    private lateinit var viewfinderFrame: FrameLayout
    private lateinit var bottomContainer: LinearLayout
    private lateinit var topBar: LinearLayout
    private lateinit var btnFlash: TextView
    private lateinit var btnTorch: TextView
    private lateinit var btnAspect: TextView
    private lateinit var btnQuality: TextView
    private lateinit var btnTimer: TextView
    private lateinit var btnPro: TextView
    private lateinit var btnCleanExif: TextView
    private lateinit var btnStab: TextView
    private lateinit var btnFps: TextView
    private lateinit var btnQrHistory: TextView
    private lateinit var btnSettings: TextView
    private lateinit var qrBanner: TextView
    private lateinit var aeAfLockPill: TextView
    private lateinit var focusHintPill: TextView
    private var lastQrText: String? = null
    private val hideQrRunnable = Runnable { if (::qrBanner.isInitialized) qrBanner.visibility = View.GONE }
    private val hideFocusHintRunnable = Runnable { if (::focusHintPill.isInitialized) focusHintPill.visibility = View.GONE }

    private lateinit var screenFlashOverlay: View
    private var savedScreenBrightness: Float = -1f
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
    private lateinit var btnPauseResume: TextView
    private lateinit var btnVideoSnapshot: TextView
    private lateinit var btnFlip: TextView

    private data class BurstFrame(val file: File, val rot: Int, val mirror: Boolean, val sharpness: Float, val thumb: Bitmap?)
    private val burstActive = AtomicBoolean(false)
    private val burstSessionSeq = AtomicLong(0L)
    private var currentBurstSession: BurstSession<BurstFrame>? = null
    private var burstRunnable: Runnable? = null
    private var burstStopRunnable: Runnable? = null

    private var isVideoMode = false
    private var isRecording = false
    private var isPaused = false
    private var lastMediaUri: Uri? = null
    private var lastMediaIsVideo = false
    private var pendingPhotoSaves = 0
    private var openGalleryWhenSaved = false
    private var countDownTimer: CountDownTimer? = null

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

    override fun onResume() {
        super.onResume()
        orientationListener.enable()
        overlayView.gridMode = prefs.gridMode
        refreshTopBarLabels()
        if (hasCameraPermission()) {
            if (::cameraEngine.isInitialized && (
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
        restoreScreenFlash()
        stopBurstCapture(showReview = false)
        orientationListener.disable()
        super.onPause()
    }

    override fun onDestroy() {
        burstRunnable?.let { mainHandler.removeCallbacks(it) }
        burstRunnable = null
        burstStopRunnable?.let { mainHandler.removeCallbacks(it) }
        burstStopRunnable = null
        mainHandler.removeCallbacks(hideFocusHintRunnable)
        currentBurstSession?.requestCleanup()
        currentBurstSession = null
        countDownTimer?.cancel()
        shutterAudio.release()
        cameraEngine.release()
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

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val dp = resources.displayMetrics.density
        val accent = Color.parseColor("#0E6B4E")

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        val mainColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            requestApplyInsets()
        }
        root.addView(mainColumn, FrameLayout.LayoutParams(-1, -1))

        screenFlashOverlay = View(this).apply {
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(0xE8FFF4E0.toInt())
                setStroke((14 * dp).toInt(), 0xFFFFE0B2.toInt())
            }
        }

        viewfinderFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        // Viewfinder using SurfaceView (PERFORMANCE) + FIT_CENTER so preview matches saved photo 1:1
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            scaleType = PreviewView.ScaleType.FIT_CENTER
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
            setBackgroundColor(Color.BLACK)
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
        }

        fun topPill(initial: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = initial
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.argb(180, 32, 32, 32))
                cornerRadius = 16 * dp
            }
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (6 * dp).toInt() }
            setOnClickListener { onClick() }
        }

        btnFlash = topPill("") {
            prefs.flashMode = (prefs.flashMode + 1) % 3
            cameraEngine.setFlashMode(prefs.flashMode)
            refreshTopBarLabels()
        }
        btnTorch = topPill("💡") {
            cameraEngine.toggleTorch()
            refreshTopBarLabels()
        }
        btnAspect = topPill("") {
            if (!isVideoMode && !isRecording) {
                prefs.aspectRatio = PhotoAspectRatio.fromId((prefs.aspectRatio.id + 1) % PhotoAspectRatio.entries.size)
                refreshModeTabs()
                refreshTopBarLabels()
                rebindCamera()
            }
        }
        btnQuality = topPill("") {
            if (!isVideoMode) {
                cyclePhotoMode()
            }
        }
        btnTimer = topPill("") {
            if (!isVideoMode) {
                prefs.timerSeconds = when (prefs.timerSeconds) {
                    0 -> 3
                    3 -> 10
                    else -> 0
                }
                refreshTopBarLabels()
            }
        }
        btnPro = topPill(getString(R.string.pro_mode)) {
            if (!isVideoMode && proCaps.hasAnyManual) {
                proState = proState.copy(enabled = !proState.enabled)
                proPanel.visibility = if (proState.enabled) View.VISIBLE else View.GONE
                cameraEngine.applyProState(proState)
                cameraEngine.setHistogramEnabled(proState.enabled && proState.showHistogram)
                histogramView.visibility = if (proState.enabled && proState.showHistogram) View.VISIBLE else View.GONE
                refreshTopBarLabels()
            }
        }
        btnCleanExif = topPill("🛡") {
            prefs.stripMetadata = !prefs.stripMetadata
            refreshTopBarLabels()
            Toast.makeText(
                this,
                if (prefs.stripMetadata) getString(R.string.clean_exif_on) else getString(R.string.setting_strip_metadata),
                Toast.LENGTH_SHORT
            ).show()
        }
        btnStab = topPill("EIS") {
            if (isVideoMode && !isRecording) {
                prefs.videoStabilization = !prefs.videoStabilization
                refreshTopBarLabels()
                rebindCamera()
            }
        }
        btnFps = topPill("30") {
            if (isVideoMode && !isRecording) {
                prefs.videoFps60 = !prefs.videoFps60
                refreshTopBarLabels()
                rebindCamera()
            }
        }
        btnQrHistory = topPill("🕒") {
            showQrHistoryDialog()
        }
        val spacer = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        btnSettings = topPill("⚙") {
            if (!isRecording) startActivity(Intent(this, SettingsActivity::class.java))
        }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        }

        topBar.addView(btnFlash)
        topBar.addView(btnTorch)
        topBar.addView(btnAspect)
        topBar.addView(btnQuality)
        topBar.addView(btnTimer)
        topBar.addView(btnPro)
        topBar.addView(btnCleanExif)
        topBar.addView(btnStab)
        topBar.addView(btnFps)
        topBar.addView(btnQrHistory)
        topBar.addView(spacer)
        topBar.addView(btnSettings)
        val screenW = resources.displayMetrics.widthPixels
        val fourByThreeH = (screenW * 4f / 3f).toInt()
        val topScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            setBackgroundColor(Color.BLACK)
            addView(topBar, FrameLayout.LayoutParams(-2, -2))
        }
        mainColumn.addView(topScroll, LinearLayout.LayoutParams(-1, -2))
        mainColumn.addView(viewfinderFrame, LinearLayout.LayoutParams(-1, fourByThreeH))

        qrBanner = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setPadding((14 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(0xCC0E6B4E.toInt())
                cornerRadius = 20 * dp
            }
            visibility = View.GONE
            setOnClickListener {
                lastQrText?.let { showQrDialog(it) }
            }
        }
        viewfinderFrame.addView(
            qrBanner,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (12 * dp).toInt()
            }
        )

        // Compact AE/AF LOCK pill (tap to unlock)
        aeAfLockPill = TextView(this).apply {
            text = "AE/AF LOCK"
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#D4AF37"))
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(200, 20, 20, 20))
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), Color.parseColor("#D4AF37"))
                cornerRadius = 14 * dp
            }
            visibility = View.GONE
            setOnClickListener {
                cameraEngine.cancelFocusAndMetering()
                focusRingView.hide()
            }
        }
        viewfinderFrame.addView(
            aeAfLockPill,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (12 * dp).toInt()
            }
        )

        // Non-intrusive focus hint pill (e.g. "Manual focus active")
        focusHintPill = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(Color.argb(190, 20, 20, 20))
                cornerRadius = 14 * dp
            }
            visibility = View.GONE
        }
        viewfinderFrame.addView(
            focusHintPill,
            FrameLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (12 * dp).toInt()
            }
        )

        // Histogram overlay (top-end of viewfinder)
        histogramView = HistogramView(this).apply { visibility = View.GONE }
        viewfinderFrame.addView(
            histogramView,
            FrameLayout.LayoutParams((128 * dp).toInt(), (56 * dp).toInt()).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = (12 * dp).toInt()
                marginEnd = (12 * dp).toInt()
            }
        )

        // Recording Timer Badge + Live Mic Level Meter
        recordingBadgeContainer = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(215, 210, 35, 35))
                cornerRadius = 14 * dp
            }
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
        }
        recordingBadge = TextView(this).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        micMeterView = MicMeterView(this)
        recordingBadgeContainer.addView(recordingBadge)
        recordingBadgeContainer.addView(micMeterView, LinearLayout.LayoutParams((28 * dp).toInt(), (14 * dp).toInt()).apply {
            marginStart = (8 * dp).toInt()
        })
        root.addView(recordingBadgeContainer, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (64 * dp).toInt()
        })

        // Burst Count Badge
        burstBadge = TextView(this).apply {
            visibility = View.GONE
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xDD0E6B4E.toInt())
                cornerRadius = 14 * dp
            }
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
        }
        root.addView(burstBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (64 * dp).toInt()
        })

        // Timer Countdown Center Text
        timerCountdownText = TextView(this).apply {
            visibility = View.GONE
            textSize = 72f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setShadowLayer(12f, 0f, 4f, Color.BLACK)
        }
        root.addView(timerCountdownText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        // Exposure Slider (compact horizontal pill above zoom bar)
        exposureContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.argb(120, 0, 0, 0))
                cornerRadius = 16 * dp
            }
            setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
        }
        val sunIcon = TextView(this).apply {
            text = "☀"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(0, 0, (6 * dp).toInt(), 0)
        }
        exposureSeek = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams((130 * dp).toInt(), -2)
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

        // Bottom Controls Container
        bottomContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (20 * dp).toInt())
        }

        // Zoom Pills (built dynamically from cameraInfo.zoomState)
        zoomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        rebuildZoomPills(minZoom, maxZoom, 1f)

        // Pro Manual Control Strip (collapsible)
        proPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.argb(185, 16, 18, 22))
                cornerRadius = 16 * dp
            }
            setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
        }
        proControlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        proSliderRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }
        proSliderLabel = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, 0, (8 * dp).toInt(), 0)
        }
        proSlider = SeekBar(this).apply {
            layoutParams = LinearLayout.LayoutParams((170 * dp).toInt(), -2)
        }
        proSliderRow.addView(proSliderLabel)
        proSliderRow.addView(proSlider)
        proPanel.addView(proControlRow)
        proPanel.addView(proSliderRow)

        val viewfinderControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        viewfinderControls.addView(proPanel, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = (6 * dp).toInt() })
        viewfinderControls.addView(exposureContainer, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = (6 * dp).toInt() })
        viewfinderControls.addView(zoomBar)
        viewfinderFrame.addView(
            viewfinderControls,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = (10 * dp).toInt()
            }
        )

        // Photo / Video Mode Tabs
        val modeTabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (2 * dp).toInt(), 0, (14 * dp).toInt())
        }
        fun modeTab(label: String, video: Boolean): TextView = TextView(this).apply {
            text = label
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setPadding((16 * dp).toInt(), (6 * dp).toInt(), (16 * dp).toInt(), (6 * dp).toInt())
            setOnClickListener {
                if (isRecording || isVideoMode == video) return@setOnClickListener
                if (video && !hasAudioPermission()) {
                    requestNeededPermissions()
                }
                isVideoMode = video
                if (isVideoMode && proState.enabled) {
                    proState = proState.copy(enabled = false)
                    proPanel.visibility = View.GONE
                    histogramView.visibility = View.GONE
                    cameraEngine.setHistogramEnabled(false)
                }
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
                setColor(Color.argb(140, 50, 50, 50))
                setStroke((2 * dp).toInt(), Color.WHITE)
            }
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
            if (!isVideoMode && !isExternalImageIntent && !isExternalVideoIntent && hasCameraPermission() && !proState.captureRaw) {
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
        btnFlip = TextView(this).apply {
            text = "↺"
            textSize = 24f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(140, 50, 50, 50))
            }
            setOnClickListener {
                if (!isRecording) {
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
            }
        }
        btnPauseResume = TextView(this).apply {
            visibility = View.GONE
            text = "⏸"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(180, 50, 50, 50))
            }
            setOnClickListener { cameraEngine.togglePauseRecording(isPaused) }
        }
        btnVideoSnapshot = TextView(this).apply {
            visibility = View.GONE
            text = "📷"
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(180, 50, 50, 50))
            }
            setOnClickListener {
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
            }
        }
        rightSlot.addView(btnFlip, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(), Gravity.CENTER))
        rightSlot.addView(btnPauseResume, FrameLayout.LayoutParams((48 * dp).toInt(), (48 * dp).toInt(), Gravity.CENTER))
        rightSlot.addView(btnVideoSnapshot, FrameLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt(), Gravity.END or Gravity.CENTER_VERTICAL))

        shutterRow.addView(thumbSlot)
        shutterRow.addView(shutterOuter)
        shutterRow.addView(rightSlot)
        bottomContainer.addView(shutterRow, LinearLayout.LayoutParams(-1, -2))

        mainColumn.addView(bottomContainer, LinearLayout.LayoutParams(-1, 0, 1f))

        // Permission Overlay
        permissionOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#111315"))
            setPadding((32 * dp).toInt(), (32 * dp).toInt(), (32 * dp).toInt(), (32 * dp).toInt())
            visibility = View.GONE
        }
        permissionOverlay.addView(TextView(this).apply {
            text = getString(R.string.permission_needed)
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (16 * dp).toInt())
        })
        permissionOverlay.addView(Button(this).apply {
            text = getString(R.string.grant_permission)
            setBackgroundColor(accent)
            setTextColor(Color.WHITE)
            setOnClickListener { requestNeededPermissions() }
        })
        root.addView(permissionOverlay, FrameLayout.LayoutParams(-1, -1))
        root.addView(screenFlashOverlay, FrameLayout.LayoutParams(-1, -1))

        setContentView(root)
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
        btnFlash.text = when {
            isVideoMode && prefs.flashMode == 1 -> "⚡ ${getString(R.string.flash_torch)}"
            prefs.flashMode == 1 -> "⚡ ${getString(R.string.flash_on)}"
            prefs.flashMode == 2 -> "⚡ ${getString(R.string.flash_off)}"
            else -> "⚡ ${getString(R.string.flash_auto)}"
        }
        val isBack = !::cameraEngine.isInitialized || cameraEngine.lensFacing == CameraSelector.LENS_FACING_BACK
        val torchOn = ::cameraEngine.isInitialized && cameraEngine.isTorchOn
        btnTorch.visibility = if (isBack) View.VISIBLE else View.GONE
        btnTorch.background = GradientDrawable().apply {
            setColor(if (torchOn) 0xFF0E6B4E.toInt() else 0x88222222.toInt())
            cornerRadius = resources.displayMetrics.density * 16f
        }
        btnAspect.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        btnAspect.text = prefs.aspectRatio.label
        btnQuality.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        btnTimer.visibility = if (isVideoMode) View.GONE else View.VISIBLE
        btnPro.visibility = if (!isVideoMode && proCaps.hasAnyManual) View.VISIBLE else View.GONE
        btnPro.background = GradientDrawable().apply {
            setColor(if (proState.enabled) 0xFF0E6B4E.toInt() else 0xB4202020.toInt())
            cornerRadius = resources.displayMetrics.density * 16f
        }
        btnCleanExif.background = GradientDrawable().apply {
            setColor(if (prefs.stripMetadata) 0xFF0E6B4E.toInt() else 0xB4202020.toInt())
            cornerRadius = resources.displayMetrics.density * 16f
        }
        btnStab.visibility = if (isVideoMode && ::cameraEngine.isInitialized && cameraEngine.supportsVideoStabilization) View.VISIBLE else View.GONE
        btnStab.background = GradientDrawable().apply {
            setColor(if (prefs.videoStabilization) 0xFF0E6B4E.toInt() else 0xB4202020.toInt())
            cornerRadius = resources.displayMetrics.density * 16f
        }
        btnFps.visibility = if (isVideoMode && ::cameraEngine.isInitialized && cameraEngine.supportsVideo60Fps) View.VISIBLE else View.GONE
        btnFps.text = if (prefs.videoFps60) "60" else "30"
        btnFps.background = GradientDrawable().apply {
            setColor(if (prefs.videoFps60) 0xFF0E6B4E.toInt() else 0xB4202020.toInt())
            cornerRadius = resources.displayMetrics.density * 16f
        }
        btnQrHistory.visibility = if (isVideoMode) View.GONE else View.VISIBLE

        btnQuality.text = when (prefs.photoMode) {
            PhotoQualityMode.FAST -> getString(R.string.mode_fast)
            PhotoQualityMode.QUALITY -> getString(R.string.mode_quality)
            PhotoQualityMode.HDR -> getString(R.string.mode_hdr)
            PhotoQualityMode.NIGHT -> getString(R.string.mode_night)
        }
        btnTimer.text = when (prefs.timerSeconds) {
            3 -> "⏱ ${getString(R.string.timer_3s)}"
            10 -> "⏱ ${getString(R.string.timer_10s)}"
            else -> "⏱ ${getString(R.string.timer_off)}"
        }
    }

    private fun showQrBanner(text: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed || !::qrBanner.isInitialized) return@runOnUiThread
            lastQrText = text
            qrBanner.text = "🔍 ${QrDecoder.parseQrSummary(text)}"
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
                actions.add("🌐 ${getString(R.string.qr_open)}" to {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
                actions.add("🛡️ ${getString(R.string.qr_check_sahl)}" to {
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
                    actions.add("📶 ${getString(R.string.qr_wifi_connect)}" to {
                        connectToWifi(parsed)
                    })
                }
                if (!parsed.wifiPassword.isNullOrEmpty()) {
                    actions.add("🔑 ${getString(R.string.qr_copy_password)}" to {
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Wi-Fi Password", parsed.wifiPassword))
                        Toast.makeText(this, getString(R.string.qr_copied), Toast.LENGTH_SHORT).show()
                    })
                }
                actions.add("⚙ ${getString(R.string.qr_wifi_settings)}" to {
                    try {
                        startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.CONTACT -> {
                actions.add("👤 ${getString(R.string.qr_add_contact)}" to {
                    addContactFromQr(parsed.contact)
                })
            }
            QrDecoder.Companion.QrType.TEL -> {
                actions.add("📞 ${getString(R.string.qr_call)}" to {
                    try {
                        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.MAILTO -> {
                actions.add("✉️ ${getString(R.string.qr_email)}" to {
                    try {
                        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.SMS -> {
                actions.add("💬 ${getString(R.string.qr_sms)}" to {
                    try {
                        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.GEO -> {
                actions.add("📍 ${getString(R.string.qr_maps)}" to {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(parsed.raw)))
                    } catch (_: Exception) {}
                })
            }
            QrDecoder.Companion.QrType.TEXT -> {
                actions.add("🔍 ${getString(R.string.qr_search_web)}" to {
                    try {
                        val q = Uri.encode(parsed.raw)
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$q")))
                    } catch (_: Exception) {}
                })
            }
        }

        actions.add("📋 ${getString(R.string.qr_copy)}" to {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("QR", parsed.raw))
            Toast.makeText(this, getString(R.string.qr_copied), Toast.LENGTH_SHORT).show()
        })
        actions.add("📤 ${getString(R.string.qr_share)}" to {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, parsed.raw)
            }
            startActivity(Intent.createChooser(share, null))
        })
        actions.add("🕒 ${getString(R.string.qr_history)}" to {
            showQrHistoryDialog()
        })

        val dp = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (4 * dp).toInt())
        }
        val contentView = TextView(this).apply {
            this.text = parsed.raw
            textSize = 14f
            setTextIsSelectable(true)
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        container.addView(contentView)

        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.qr_detected))
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        actions.forEachIndexed { idx, (label, action) ->
            val btn = TextView(this).apply {
                this.text = label
                textSize = 15f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(if (idx == 0) 0xFF0E6B4E.toInt() else 0xFF2B2E33.toInt())
                    cornerRadius = 12 * dp
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    topMargin = (8 * dp).toInt()
                }
                setOnClickListener {
                    dialog.dismiss()
                    action.invoke()
                }
            }
            container.addView(btn)
        }

        dialog.show()
    }

    private fun refreshModeTabs() {
        val accent = Color.parseColor("#0E6B4E")
        tabPhoto.setTextColor(if (!isVideoMode) Color.WHITE else Color.argb(150, 255, 255, 255))
        tabVideo.setTextColor(if (isVideoMode) Color.WHITE else Color.argb(150, 255, 255, 255))
        tabPhoto.background = if (!isVideoMode) GradientDrawable().apply { setColor(accent); cornerRadius = 40f } else null
        tabVideo.background = if (isVideoMode) GradientDrawable().apply { setColor(accent); cornerRadius = 40f } else null

        (shutterInner.background as? GradientDrawable)?.setColor(if (isVideoMode) Color.parseColor("#E53935") else Color.WHITE)

        val screenW = resources.displayMetrics.widthPixels
        if (isVideoMode) {
            previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
            viewfinderFrame.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            bottomContainer.layoutParams = LinearLayout.LayoutParams(-1, -2)
        } else {
            when (prefs.aspectRatio) {
                PhotoAspectRatio.RATIO_4_3 -> {
                    previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
                    viewfinderFrame.layoutParams = LinearLayout.LayoutParams(-1, (screenW * 4f / 3f).toInt())
                    bottomContainer.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
                }
                PhotoAspectRatio.RATIO_16_9 -> {
                    previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
                    viewfinderFrame.layoutParams = LinearLayout.LayoutParams(-1, (screenW * 16f / 9f).toInt())
                    bottomContainer.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
                }
                PhotoAspectRatio.RATIO_1_1 -> {
                    previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
                    viewfinderFrame.layoutParams = LinearLayout.LayoutParams(-1, screenW)
                    bottomContainer.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
                }
                PhotoAspectRatio.FULL -> {
                    previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
                    viewfinderFrame.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
                    bottomContainer.layoutParams = LinearLayout.LayoutParams(-1, -2)
                }
            }
        }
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
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(Color.argb(140, 35, 35, 35))
                        cornerRadius = 16 * dp
                    }
                    setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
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
        val accent = Color.parseColor("#0E6B4E")
        val activeBg = Color.argb(220, Color.red(accent), Color.green(accent), Color.blue(accent))
        val idleBg = Color.argb(140, 35, 35, 35)
        val safeZoom = currentZoom.coerceAtLeast(0.01f)
        val activeIdx = zoomPresets.indices.minByOrNull { idx ->
            abs(ln(safeZoom.toDouble()) - ln(zoomPresets[idx].ratio.coerceAtLeast(0.01f).toDouble()))
        } ?: 0
        for (i in zoomPillViews.indices) {
            (zoomPillViews[i].background as? GradientDrawable)?.setColor(if (i == activeIdx) activeBg else idleBg)
        }
    }

    private fun updateRecordingUi(durationSec: Long, audioAmplitude: Double = 0.0) {
        if (isRecording) {
            recordingBadgeContainer.visibility = View.VISIBLE
            val mins = durationSec / 60
            val secs = durationSec % 60
            recordingBadge.text = String.format("%02d:%02d", mins, secs)
            micMeterView.setAmplitude(if (isPaused) 0.0 else audioAmplitude)
            btnFlip.visibility = View.GONE
            btnPauseResume.visibility = View.VISIBLE
            btnPauseResume.text = if (isPaused) "▶" else "⏸"
            btnVideoSnapshot.visibility = if (::cameraEngine.isInitialized && cameraEngine.canTakeVideoSnapshot) View.VISIBLE else View.GONE
            topBar.visibility = View.INVISIBLE
            (shutterInner.background as? GradientDrawable)?.apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f
                setColor(Color.parseColor("#E53935"))
            }
        } else {
            recordingBadgeContainer.visibility = View.GONE
            micMeterView.setAmplitude(0.0)
            btnFlip.visibility = View.VISIBLE
            btnPauseResume.visibility = View.GONE
            btnVideoSnapshot.visibility = View.GONE
            topBar.visibility = View.VISIBLE
            (shutterInner.background as? GradientDrawable)?.apply {
                shape = GradientDrawable.OVAL
                setColor(if (isVideoMode) Color.parseColor("#E53935") else Color.WHITE)
            }
        }
    }

    private fun onShutterPressed() {
        if (!hasCameraPermission()) {
            requestNeededPermissions()
            return
        }
        if (isVideoMode) {
            if (!isRecording) shutterAudio.playVideoStart(prefs.shutterSound)
            else shutterAudio.playVideoStop(prefs.shutterSound)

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
        val isFront = cameraEngine.lensFacing == CameraSelector.LENS_FACING_FRONT
        val needsScreenFlash = isFront && (prefs.flashMode == 1 || (prefs.flashMode == 0 && cameraEngine.isLowLight()))
        if (needsScreenFlash) {
            triggerScreenFlash {
                performPhotoCaptureInternal { restoreScreenFlash() }
            }
        } else {
            performPhotoCaptureInternal {}
        }
    }

    private fun triggerScreenFlash(onReady: () -> Unit) {
        val lp = window.attributes
        if (savedScreenBrightness < 0f) {
            savedScreenBrightness = lp.screenBrightness
        }
        lp.screenBrightness = 1.0f
        window.attributes = lp
        screenFlashOverlay.visibility = View.VISIBLE
        mainHandler.postDelayed(onReady, 220L)
    }

    private fun restoreScreenFlash() {
        if (::screenFlashOverlay.isInitialized) {
            screenFlashOverlay.visibility = View.GONE
        }
        if (savedScreenBrightness >= -1f && window.attributes.screenBrightness == 1.0f) {
            val lp = window.attributes
            lp.screenBrightness = savedScreenBrightness
            window.attributes = lp
            savedScreenBrightness = -1f
        }
    }

    private fun performPhotoCaptureInternal(onDone: () -> Unit) {
        overlayView.triggerShutterBlink()
        shutterAudio.playShutter(prefs.shutterSound)

        val outUri = externalOutputUri
        if (isExternalImageIntent && outUri != null) {
            cameraEngine.takePhotoToUri(
                outputUri = outUri,
                mirrorFront = prefs.mirrorFront,
                onSaved = {
                    onDone()
                    setResult(RESULT_OK)
                    finish()
                },
                onFailed = { msg ->
                    onDone()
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
        val onSaved: (Uri) -> Unit = { uri ->
            onDone()
            if (isExternalImageIntent) {
                setResult(RESULT_OK, Intent().setData(uri))
                finish()
            } else {
                pendingPhotoSaves = (pendingPhotoSaves - 1).coerceAtLeast(0)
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
            onDone()
            if (!isExternalImageIntent) {
                pendingPhotoSaves = (pendingPhotoSaves - 1).coerceAtLeast(0)
                if (pendingPhotoSaves == 0) openGalleryWhenSaved = false
            }
            if (!isDestroyed && !isFinishing) {
                Toast.makeText(this, "${getString(R.string.capture_failed)}: $msg", Toast.LENGTH_SHORT).show()
            }
        }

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

        cameraEngine.takePhoto(
            folder = prefs.saveFolder,
            mirrorFront = prefs.mirrorFront,
            location = loc,
            enhanceHd = shouldEnhanceHd,
            stripMetadata = prefs.stripMetadata,
            cropToSquare = prefs.aspectRatio == PhotoAspectRatio.RATIO_1_1,
            onQuickThumbnail = { bmp -> if (!isDestroyed && !isFinishing) btnThumbnail.setImageBitmap(bmp) },
            onSaved = onSaved,
            onFailed = onFailed
        )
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

    private fun updateThumbnailFromUri(uri: Uri, isVideo: Boolean) {
        lastMediaUri = uri
        lastMediaIsVideo = isVideo
        submitBackground {
            val bmp = MediaSaver.loadThumbnailForUri(this, uri)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (bmp != null) btnThumbnail.setImageBitmap(bmp)
                else refreshThumbnail()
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
        val uri = lastMediaUri ?: return
        val mime = if (lastMediaIsVideo) "video/*" else "image/*"
        val sahlIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            setPackage("com.sahl.gallery")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(sahlIntent)
            return
        } catch (_: Exception) { }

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
        val dp = resources.displayMetrics.density
        if (entries.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.qr_history)
                .setMessage(R.string.qr_history_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.qr_history)
            .setView(ScrollView(this).apply { addView(list) })
            .setNeutralButton(R.string.qr_history_clear) { _, _ ->
                qrHistory.clear()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        for (e in entries) {
            val row = TextView(this).apply {
                text = "${e.type} · ${e.summary}"
                textSize = 14f
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
                background = GradientDrawable().apply {
                    setColor(0x18888888)
                    cornerRadius = 10 * dp
                }
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (6 * dp).toInt() }
                setOnClickListener {
                    dialog.dismiss()
                    showQrDialog(e.raw)
                }
            }
            list.addView(row)
        }
        dialog.show()
    }

    private fun rebuildProControls() {
        if (!::proControlRow.isInitialized) return
        proControlRow.removeAllViews()
        val dp = resources.displayMetrics.density
        fun proChip(label: String, active: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
            background = GradientDrawable().apply {
                setColor(if (active) 0xFF0E6B4E.toInt() else 0xAA2B2E33.toInt())
                cornerRadius = 12 * dp
            }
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

        fun refreshBorders() {
            thumbViews.forEachIndexed { i, box ->
                box.background = GradientDrawable().apply {
                    setStroke((3 * dp).toInt(), if (i == selectedIdx) 0xFF0E6B4E.toInt() else Color.TRANSPARENT)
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
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    setBackgroundColor(0xCC0E6B4E.toInt())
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
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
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
                        if (u != null) lastUri = u
                    }
                } finally {
                    session.requestCleanup()
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (currentBurstSession === session) currentBurstSession = null
                    if (lastUri != null) {
                        updateThumbnailFromUri(lastUri, false)
                        Toast.makeText(this, getString(R.string.saved_photo), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.burst_review_title)
            .setView(rootView)
            .setPositiveButton(R.string.burst_keep_best) { _, _ ->
                saveFrames(listOf(frames[selectedIdx]))
            }
            .setNeutralButton(R.string.burst_keep_all) { _, _ ->
                saveFrames(frames)
            }
            .setNegativeButton(R.string.burst_discard) { _, _ ->
                cleanupThisSession()
            }
            .setOnCancelListener { cleanupThisSession() }
            .show()
    }

    private class FocusRingView(context: android.content.Context) : View(context) {
        private enum class State { HIDDEN, SEARCHING, SUCCESS, FAILED, LOCKED }

        private val dp = resources.displayMetrics.density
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
                    outerPaint.color = Color.parseColor("#10B981")
                    innerPaint.color = Color.argb(220, 255, 255, 255)
                }
                State.FAILED -> {
                    outerPaint.color = Color.parseColor("#F59E0B")
                    innerPaint.color = Color.argb(180, 255, 255, 255)
                }
                State.LOCKED -> {
                    outerPaint.color = Color.parseColor("#D4AF37")
                    innerPaint.color = Color.argb(210, 212, 175, 55)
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
}
