package com.sahl.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Range
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class CameraEngine(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewView: PreviewView
) {
    private val mainExecutor: Executor = ContextCompat.getMainExecutor(context)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private val saveExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sahl-cam-save").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private data class BindConfig(
        val photoMode: PhotoQualityMode,
        val videoResolution: VideoResolution,
        val flashMode: Int,
        val aspectRatio: PhotoAspectRatio,
        val videoStabilization: Boolean,
        val videoFps60: Boolean
    )

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var qrDecoder: QrDecoder? = null
    private var lastBindConfig: BindConfig? = null
    @Volatile
    private var compatSafeCapture: Boolean = false

    @Volatile
    var lastMeanLuma: Float = 128f
        private set
    private var histogramEnabled: Boolean = false
    private var peakingEnabled: Boolean = false
    private var zebrasEnabled: Boolean = false
    private var telemetryEnabled: Boolean = false
    private var lastTelemetryDispatchMs: Long = 0L
    private var currentProState: ProState = ProState()
    var proCapabilities: ProCapabilities = ProCapabilities()
        private set
    var canTakeVideoSnapshot: Boolean = false
        private set
    var supportsVideoStabilization: Boolean = false
        private set
    var supportsVideo60Fps: Boolean = false
        private set

    var lensFacing: Int = CameraSelector.LENS_FACING_BACK
        private set
    var isVideoMode: Boolean = false
        private set
    var isTorchOn: Boolean = false
        private set
    var isHdrSupported: Boolean = false
        private set
    var isNightSupported: Boolean = false
        private set
    var isAutoExtSupported: Boolean = false
        private set
    var activeExtensionMode: Int? = null
        private set
    var isAeAfLocked: Boolean = false
        private set
    var currentRotation: Int = Surface.ROTATION_0
        private set

    private val focusRequestSeq = AtomicLong(0L)
    private val captureGuard = CaptureGuard(HandlerWatchdogScheduler(mainHandler), CAPTURE_WATCHDOG_TIMEOUT_MS)
    private val quickThumbSeq = AtomicLong(0L)
    private val pendingSaves = java.util.concurrent.atomic.AtomicInteger(0)
    private var observedZoomState: LiveData<ZoomState>? = null
    private val zoomObserver = Observer<ZoomState> { zoom ->
        onZoomRangeChanged?.invoke(zoom.minZoomRatio, zoom.maxZoomRatio, zoom.zoomRatio)
    }

    fun isCaptureInFlight(): Boolean = captureGuard.isInFlight()

    fun setTargetRotation(rotation: Int) {
        currentRotation = rotation
        imageCapture?.targetRotation = rotation
        videoCapture?.targetRotation = rotation
    }

    fun toggleTorch(): Boolean {
        if (lensFacing != CameraSelector.LENS_FACING_BACK) {
            isTorchOn = false
            return false
        }
        isTorchOn = !isTorchOn
        camera?.cameraControl?.enableTorch(isTorchOn)
        return isTorchOn
    }

    var onZoomRangeChanged: ((minZoom: Float, maxZoom: Float, currentZoom: Float) -> Unit)? = null
    var onExposureRangeChanged: ((minIndex: Int, maxIndex: Int, currentIndex: Int) -> Unit)? = null
    var onExposureIndexChanged: ((currentIndex: Int) -> Unit)? = null
    var onAeAfLockChanged: ((locked: Boolean) -> Unit)? = null
    var onRecordingStateChanged: ((isRecording: Boolean, isPaused: Boolean, durationSec: Long, audioAmplitude: Double) -> Unit)? = null
    var onExtensionsProbed: (() -> Unit)? = null
    var onProCapabilitiesChanged: ((ProCapabilities) -> Unit)? = null
    var onVideoCapabilitiesChanged: ((supportsStab: Boolean, supports60Fps: Boolean) -> Unit)? = null
    var onHistogramUpdated: ((IntArray) -> Unit)? = null
    var onVisionOverlayUpdated: ((VisionOverlayData) -> Unit)? = null
    var onTelemetryUpdated: ((LiveTelemetry) -> Unit)? = null
    var onSceneLumaUpdated: ((Float) -> Unit)? = null
    var onQrDetected: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    fun isLowLight(): Boolean = lastMeanLuma < 75f

    fun setHistogramEnabled(enabled: Boolean) {
        histogramEnabled = enabled
        qrDecoder?.computeHistogram = enabled
    }

    fun setPeakingEnabled(enabled: Boolean) {
        peakingEnabled = enabled
        qrDecoder?.computePeaking = enabled
    }

    fun setZebrasEnabled(enabled: Boolean) {
        zebrasEnabled = enabled
        qrDecoder?.computeZebras = enabled
    }

    fun setTelemetryEnabled(enabled: Boolean) {
        telemetryEnabled = enabled
    }

    fun getExposureStepEv(): Float {
        val exp = camera?.cameraInfo?.exposureState ?: return 0.33f
        return try {
            exp.exposureCompensationStep.toFloat()
        } catch (_: Exception) {
            0.33f
        }
    }

    fun start(
        photoMode: PhotoQualityMode,
        videoResolution: VideoResolution,
        flashMode: Int,
        videoMode: Boolean,
        aspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3,
        videoStabilization: Boolean = true,
        videoFps60: Boolean = false,
        onReady: () -> Unit = {}
    ) {
        isVideoMode = videoMode
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                bindUseCases(
                    provider = provider,
                    photoMode = photoMode,
                    videoResolution = videoResolution,
                    flashMode = flashMode,
                    aspectRatio = aspectRatio,
                    videoStabilization = videoStabilization,
                    videoFps60 = videoFps60
                )
                onReady()

                // Probe vendor extensions asynchronously without blocking first frame
                if (extensionsManager == null) {
                    val extFuture = ExtensionsManager.getInstanceAsync(context, provider)
                    extFuture.addListener({
                        try {
                            extensionsManager = extFuture.get()
                            refreshExtensionSupport()
                            onExtensionsProbed?.invoke()
                        } catch (_: Exception) { }
                    }, mainExecutor)
                } else {
                    refreshExtensionSupport()
                    onExtensionsProbed?.invoke()
                }
            } catch (e: Exception) {
                onError?.invoke(e.message ?: "Camera init failed")
            }
        }, mainExecutor)
    }

    private fun refreshExtensionSupport() {
        val ext = extensionsManager ?: return
        val baseSelector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        isHdrSupported = try { ext.isExtensionAvailable(baseSelector, ExtensionMode.HDR) } catch (_: Exception) { false }
        isNightSupported = try { ext.isExtensionAvailable(baseSelector, ExtensionMode.NIGHT) } catch (_: Exception) { false }
        isAutoExtSupported = try { ext.isExtensionAvailable(baseSelector, ExtensionMode.AUTO) } catch (_: Exception) { false }
    }

    fun resolveEffectiveSelector(photoMode: PhotoQualityMode): CameraSelector =
        resolveEffectiveSelectorWithFlag(photoMode).first

    private fun resolveEffectiveSelectorWithFlag(photoMode: PhotoQualityMode): Pair<CameraSelector, Int?> {
        val base = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        if (isVideoMode || compatSafeCapture) return base to null
        val ext = extensionsManager ?: return base to null
        val mode = when (photoMode) {
            PhotoQualityMode.HDR -> ExtensionMode.HDR
            PhotoQualityMode.NIGHT -> ExtensionMode.NIGHT
            PhotoQualityMode.QUALITY -> return base to null
            PhotoQualityMode.FAST -> return base to null
        }
        return try {
            if (ext.isExtensionAvailable(base, mode)) {
                ext.getExtensionEnabledCameraSelector(base, mode) to mode
            } else {
                base to null
            }
        } catch (_: Exception) {
            base to null
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun bindUseCases(
        provider: ProcessCameraProvider? = cameraProvider,
        photoMode: PhotoQualityMode,
        videoResolution: VideoResolution,
        flashMode: Int,
        aspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3,
        videoStabilization: Boolean = true,
        videoFps60: Boolean = false,
        resetCaptureGuard: Boolean = true
    ) {
        val activeProvider = provider ?: return
        if (resetCaptureGuard) {
            captureGuard.forceReset()
        }
        qrDecoder?.paused = false
        lastBindConfig = BindConfig(
            photoMode = photoMode,
            videoResolution = videoResolution,
            flashMode = flashMode,
            aspectRatio = aspectRatio,
            videoStabilization = videoStabilization,
            videoFps60 = videoFps60
        )
        observedZoomState?.removeObserver(zoomObserver)
        observedZoomState = null
        focusRequestSeq.incrementAndGet()
        if (isAeAfLocked) {
            isAeAfLocked = false
            onAeAfLockChanged?.invoke(false)
        }
        userAdjustedExposure = false
        val (selector, resolvedExtensionMode) = resolveEffectiveSelectorWithFlag(photoMode)
        activeExtensionMode = resolvedExtensionMode
        val usingExtension = resolvedExtensionMode != null
        val rotation = previewView.display?.rotation ?: Surface.ROTATION_0

        val aspectStrategy = if (isVideoMode || aspectRatio == PhotoAspectRatio.RATIO_16_9 || aspectRatio == PhotoAspectRatio.FULL) {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        }

        val previewResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(aspectStrategy)
            .build()

        val targetInfo = activeProvider.availableCameraInfos.firstOrNull { selector.filter(listOf(it)).isNotEmpty() }
        val chars = targetInfo?.let {
            try { Camera2CameraInfo.from(it) } catch (_: Exception) { null }
        }
        val supportsFaceDetect = chars?.getCameraCharacteristic(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
            ?.contains(CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_SIMPLE) == true
        val supportsOis = chars?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON) == true

        // Query Pro & Video capabilities
        val isoRange = chars?.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val shutterRange = chars?.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val minFocus = chars?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val availCaps = chars?.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val supportsManualSensor = availCaps?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        val awbModes = chars?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
        val supportsWb = awbModes != null && awbModes.size > 1
        val supportsRaw = RawCaptureHelper.findRawCameraId(context, lensFacing) != null
        proCapabilities = ProCapabilities(
            supportsIso = supportsManualSensor && isoRange != null,
            isoRange = isoRange,
            supportsShutter = supportsManualSensor && shutterRange != null,
            shutterRangeNs = shutterRange,
            supportsManualFocus = minFocus > 0f,
            minFocusDistance = minFocus,
            supportsWhiteBalance = supportsWb,
            supportsRaw = supportsRaw
        )
        onProCapabilitiesChanged?.invoke(proCapabilities)

        val videoStabModes = chars?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        val supportsEis = videoStabModes?.contains(CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
        val afModes = chars?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val supportsContinuousVideoAf = afModes?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO) == true
        val supportsContinuousPictureAf = afModes?.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
        val fpsRanges = chars?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        val selected60FpsPair = resolveVideo60FpsRange(fpsRanges?.map { it.lower to it.upper }.orEmpty())
        supportsVideoStabilization = supportsEis || supportsOis
        supportsVideo60Fps = selected60FpsPair != null
        onVideoCapabilitiesChanged?.invoke(supportsVideoStabilization, supportsVideo60Fps)

        val useVideoEis = isVideoMode && videoStabilization && supportsEis

        val previewBuilder = Preview.Builder()
            .setResolutionSelector(previewResolutionSelector)
            .setTargetRotation(rotation)

        if (!usingExtension && !compatSafeCapture) {
            Camera2Interop.Extender(previewBuilder).apply {
                setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        if (!telemetryEnabled) return
                        val now = System.currentTimeMillis()
                        if (now - lastTelemetryDispatchMs < 250L) return
                        lastTelemetryDispatchMs = now
                        val iso = result.get(TotalCaptureResult.SENSOR_SENSITIVITY)
                        val expNs = result.get(TotalCaptureResult.SENSOR_EXPOSURE_TIME)
                        val aperture = result.get(TotalCaptureResult.LENS_APERTURE)
                        if (iso != null || expNs != null || aperture != null) {
                            val telemetry = LiveTelemetry(iso = iso, shutterNs = expNs, aperture = aperture)
                            mainExecutor.execute { onTelemetryUpdated?.invoke(telemetry) }
                        }
                    }
                })
                if (supportsFaceDetect) {
                    setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE)
                }
                if (isVideoMode) {
                    if (supportsContinuousVideoAf) {
                        setCaptureRequestOption(
                            CaptureRequest.CONTROL_AF_MODE,
                            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                        )
                    }
                    if (useVideoEis) {
                        setCaptureRequestOption(
                            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                        )
                    } else if (videoStabilization && supportsOis) {
                        setCaptureRequestOption(
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                        )
                    }
                } else {
                    if (!currentProState.enabled && supportsContinuousPictureAf) {
                        setCaptureRequestOption(
                            CaptureRequest.CONTROL_AF_MODE,
                            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                        )
                    }
                    if (supportsOis) {
                        setCaptureRequestOption(
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                        )
                    }
                }
            }
        }

        val preview = previewBuilder.build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        camera?.cameraControl?.cancelFocusAndMetering()
        activeProvider.unbindAll()

        if (isVideoMode) {
            val quality = when (videoResolution) {
                VideoResolution.HD_720P -> Quality.HD
                VideoResolution.FHD_1080P -> Quality.FHD
                VideoResolution.UHD_4K -> Quality.UHD
            }
            val selectorQuality = QualitySelector.fromOrderedList(
                listOf(quality, Quality.FHD, Quality.HD)
            )
            val recorder = Recorder.Builder()
                .setQualitySelector(selectorQuality)
                .build()
            val vcBuilder = VideoCapture.Builder(recorder)
                .setTargetRotation(currentRotation)
            if (useVideoEis && !compatSafeCapture) {
                Camera2Interop.Extender(vcBuilder).setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
            }
            if (videoFps60 && selected60FpsPair != null) {
                vcBuilder.setTargetFrameRate(Range(selected60FpsPair.first, selected60FpsPair.second))
            }
            val vc = vcBuilder.build()
            videoCapture = vc

            val snapIc = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .setTargetRotation(currentRotation)
                .build()

            camera = try {
                val cam = activeProvider.bindToLifecycle(lifecycleOwner, selector, preview, vc, snapIc)
                imageCapture = snapIc
                canTakeVideoSnapshot = true
                cam
            } catch (_: Exception) {
                imageCapture = null
                canTakeVideoSnapshot = false
                activeProvider.bindToLifecycle(lifecycleOwner, selector, preview, vc)
            }
        } else {
            canTakeVideoSnapshot = false
            val captureMode = if (compatSafeCapture) {
                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            } else {
                selectCaptureMode(activeProvider, selector, usingExtension)
            }
            val photoAspectStrategy = if (aspectRatio == PhotoAspectRatio.RATIO_16_9 || aspectRatio == PhotoAspectRatio.FULL) {
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            } else {
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            }
            val photoResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(photoAspectStrategy)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()

            val hasFlash = targetInfo?.hasFlashUnit() ?: (lensFacing == CameraSelector.LENS_FACING_BACK)
            val effectiveFlash = if (hasFlash) mapFlashMode(flashMode) else ImageCapture.FLASH_MODE_OFF

            val icBuilder = ImageCapture.Builder()
                .setCaptureMode(captureMode)
                .setResolutionSelector(photoResolutionSelector)
                .setFlashMode(effectiveFlash)
                .setTargetRotation(currentRotation)
                .setJpegQuality(resolveJpegQuality(photoMode, compatSafeCapture))

            if (photoMode == PhotoQualityMode.QUALITY && !usingExtension && !compatSafeCapture) {
                Camera2Interop.Extender(icBuilder).apply {
                    val antibandingModes = chars?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_ANTIBANDING_MODES)
                    if (antibandingModes?.contains(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO) == true) {
                        setCaptureRequestOption(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CaptureRequest.CONTROL_AE_ANTIBANDING_MODE_AUTO)
                    }
                    if (supportsFaceDetect) {
                        setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE)
                    }
                    if (supportsOis) {
                        setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
                    }
                }
            }

            val ic = icBuilder.build()
            imageCapture = ic
            videoCapture = null

            val canBindAnalysis = if (resolvedExtensionMode != null) {
                val baseSelector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                try {
                    extensionsManager?.isImageAnalysisSupported(baseSelector, resolvedExtensionMode) == true
                } catch (_: Exception) {
                    false
                }
            } else {
                true
            }

            camera = if (canBindAnalysis) {
                val decoder = QrDecoder(
                    onQrDetected = { text -> mainExecutor.execute { onQrDetected?.invoke(text) } },
                    onFrameMetrics = { meanLuma, hist ->
                        lastMeanLuma = meanLuma
                        mainExecutor.execute {
                            onSceneLumaUpdated?.invoke(meanLuma)
                            if (hist != null) onHistogramUpdated?.invoke(hist)
                        }
                    },
                    onVisionOverlay = { overlay ->
                        mainExecutor.execute { onVisionOverlayUpdated?.invoke(overlay) }
                    }
                ).apply {
                    computeHistogram = histogramEnabled
                    computePeaking = peakingEnabled
                    computeZebras = zebrasEnabled
                    isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT
                }
                qrDecoder = decoder

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { ia ->
                        ia.setAnalyzer(analysisExecutor, decoder)
                    }

                try {
                    activeProvider.bindToLifecycle(lifecycleOwner, selector, preview, ic, analysis)
                } catch (_: Exception) {
                    activeProvider.bindToLifecycle(lifecycleOwner, selector, preview, ic)
                }
            } else {
                qrDecoder = null
                activeProvider.bindToLifecycle(lifecycleOwner, selector, preview, ic)
            }
        }

        if (lensFacing != CameraSelector.LENS_FACING_BACK) {
            isTorchOn = false
        }
        val camHasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        if (camHasFlash) {
            val enableTorch = if (isVideoMode) {
                shouldEnableTorchInVideoMode(camHasFlash, isTorchOn)
            } else {
                isTorchOn
            }
            camera?.cameraControl?.enableTorch(enableTorch)
        } else {
            isTorchOn = false
        }
        if (isVideoMode) {
            if (currentProState.enabled) {
                currentProState = currentProState.copy(enabled = false)
            }
            camera?.let { cam ->
                try {
                    Camera2CameraControl.from(cam.cameraControl).clearCaptureRequestOptions()
                } catch (_: Exception) { }
                cam.cameraControl.cancelFocusAndMetering()
            }
            resetExposureCompensation()
        } else if (currentProState.enabled) {
            applyProState(currentProState)
        }

        val info: CameraInfo? = camera?.cameraInfo
        if (info != null) {
            observedZoomState = info.zoomState
            info.zoomState.observe(lifecycleOwner, zoomObserver)
            val zoom = info.zoomState.value
            if (zoom != null) {
                onZoomRangeChanged?.invoke(zoom.minZoomRatio, zoom.maxZoomRatio, zoom.zoomRatio)
            }
            val exp = info.exposureState
            if (exp.isExposureCompensationSupported) {
                val range = exp.exposureCompensationRange
                val initialIndex = if (isVideoMode) 0.coerceIn(range.lower, range.upper) else exp.exposureCompensationIndex
                onExposureRangeChanged?.invoke(range.lower, range.upper, initialIndex)
            } else {
                onExposureRangeChanged?.invoke(0, 0, 0)
            }
        }
        refreshExtensionSupport()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun applyProState(state: ProState) {
        currentProState = state
        val cam = camera ?: return
        val ctrl = try { Camera2CameraControl.from(cam.cameraControl) } catch (_: Exception) { return }
        if (!state.enabled) {
            ctrl.clearCaptureRequestOptions()
            return
        }
        val builder = CaptureRequestOptions.Builder()
        if ((state.iso != null || state.shutterNs != null) && (proCapabilities.supportsIso || proCapabilities.supportsShutter)) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            state.iso?.let { builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, it) }
            state.shutterNs?.let { builder.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
        } else {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        }

        if (state.focusDistance != null && proCapabilities.supportsManualFocus) {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            builder.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, state.focusDistance)
        } else {
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        if (proCapabilities.supportsWhiteBalance) {
            if (state.wbPreset == WbPreset.KELVIN) {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                builder.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                builder.setCaptureRequestOption(CaptureRequest.COLOR_CORRECTION_GAINS, ProMath.kelvinToRggb(state.wbKelvin))
            } else {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, state.wbPreset.awbMode)
            }
        }
        ctrl.setCaptureRequestOptions(builder.build())
    }

    var userAdjustedExposure: Boolean = false

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalZeroShutterLag::class)
    private fun selectCaptureMode(
        provider: ProcessCameraProvider,
        selector: CameraSelector,
        usingExtension: Boolean
    ): Int {
        val isZslSupported = try {
            val info = provider.availableCameraInfos.firstOrNull { selector.filter(listOf(it)).isNotEmpty() }
            info?.isZslSupported == true
        } catch (_: Exception) {
            false
        }
        return resolveCaptureMode(
            usingExtension = usingExtension,
            proEnabled = currentProState.enabled,
            isZslSupported = isZslSupported,
            compatSafeCapture = compatSafeCapture
        )
    }

    fun flipCamera(
        photoMode: PhotoQualityMode,
        videoResolution: VideoResolution,
        flashMode: Int,
        aspectRatio: PhotoAspectRatio = PhotoAspectRatio.RATIO_4_3,
        videoStabilization: Boolean = true,
        videoFps60: Boolean = false
    ) {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        bindUseCases(
            photoMode = photoMode,
            videoResolution = videoResolution,
            flashMode = flashMode,
            aspectRatio = aspectRatio,
            videoStabilization = videoStabilization,
            videoFps60 = videoFps60
        )
    }

    fun setFlashMode(flashMode: Int) {
        val hasFlash = camera?.cameraInfo?.hasFlashUnit() ?: (lensFacing == CameraSelector.LENS_FACING_BACK)
        if (isVideoMode) {
            // Photo flash mode (ON/AUTO) must never trigger a flash burst or unintended torch toggle in Video mode.
            imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
            if (hasFlash) {
                camera?.cameraControl?.enableTorch(shouldEnableTorchInVideoMode(hasFlash, isTorchOn))
            }
        } else {
            imageCapture?.flashMode = if (hasFlash) mapFlashMode(flashMode) else ImageCapture.FLASH_MODE_OFF
        }
    }

    fun setZoomRatio(ratio: Float) {
        val zoom = camera?.cameraInfo?.zoomState?.value ?: return
        val clamped = ratio.coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(clamped)
    }

    fun getCurrentZoom(): Float = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f

    fun isManualFocusActive(): Boolean =
        !isVideoMode && currentProState.enabled && currentProState.focusDistance != null && proCapabilities.supportsManualFocus

    fun setExposureIndex(index: Int) {
        val exp = camera?.cameraInfo?.exposureState ?: return
        if (!exp.isExposureCompensationSupported) return
        val clamped = index.coerceIn(exp.exposureCompensationRange.lower, exp.exposureCompensationRange.upper)
        camera?.cameraControl?.setExposureCompensationIndex(clamped)
    }

    fun resetExposureCompensation() {
        userAdjustedExposure = false
        val exp = camera?.cameraInfo?.exposureState ?: return
        if (!exp.isExposureCompensationSupported) return
        val clamped = 0.coerceIn(exp.exposureCompensationRange.lower, exp.exposureCompensationRange.upper)
        camera?.cameraControl?.setExposureCompensationIndex(clamped)
        onExposureIndexChanged?.invoke(clamped)
    }

    fun tapToFocus(x: Float, y: Float, onResult: (Boolean) -> Unit = {}): Boolean {
        if (isManualFocusActive()) return false
        if (isAeAfLocked) {
            isAeAfLocked = false
            onAeAfLockChanged?.invoke(false)
        }
        resetExposureCompensation()
        val factory = previewView.meteringPointFactory
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(focusAutoCancelSeconds(isVideoMode), TimeUnit.SECONDS)
            .build()
        val seq = focusRequestSeq.incrementAndGet()
        val future = camera?.cameraControl?.startFocusAndMetering(action)
        if (future == null) {
            onResult(false)
            return true
        }
        future.addListener({
            if (focusRequestSeq.get() != seq) return@addListener
            val focused = try {
                future.get().isFocusSuccessful
            } catch (_: CancellationException) {
                return@addListener
            } catch (_: Exception) {
                false
            }
            onResult(focused)
        }, mainExecutor)
        return true
    }

    fun lockFocusAndMetering(x: Float, y: Float, onResult: (Boolean) -> Unit = {}): Boolean {
        if (isManualFocusActive()) return false
        val factory = previewView.meteringPointFactory
        val point = factory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .disableAutoCancel()
            .build()
        val seq = focusRequestSeq.incrementAndGet()
        isAeAfLocked = true
        onAeAfLockChanged?.invoke(true)
        val future = camera?.cameraControl?.startFocusAndMetering(action)
        if (future == null) {
            isAeAfLocked = false
            onAeAfLockChanged?.invoke(false)
            onResult(false)
            return true
        }
        future.addListener({
            if (focusRequestSeq.get() != seq) return@addListener
            try {
                val result = future.get()
                onResult(result.isFocusSuccessful)
            } catch (_: CancellationException) {
                // Superseded by a newer focus/cancel request
            } catch (_: Exception) {
                if (focusRequestSeq.get() == seq) {
                    isAeAfLocked = false
                    onAeAfLockChanged?.invoke(false)
                    onResult(false)
                }
            }
        }, mainExecutor)
        return true
    }

    fun cancelFocusAndMetering() {
        focusRequestSeq.incrementAndGet()
        camera?.cameraControl?.cancelFocusAndMetering()
        if (isAeAfLocked) {
            isAeAfLocked = false
            onAeAfLockChanged?.invoke(false)
        }
        resetExposureCompensation()
    }

    private fun rebindForRecovery() {
        val cfg = lastBindConfig ?: return
        val provider = cameraProvider ?: return
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        try {
            bindUseCases(
                provider = provider,
                photoMode = cfg.photoMode,
                videoResolution = cfg.videoResolution,
                flashMode = cfg.flashMode,
                aspectRatio = cfg.aspectRatio,
                videoStabilization = cfg.videoStabilization,
                videoFps60 = cfg.videoFps60,
                resetCaptureGuard = false
            )
        } catch (_: Exception) { }
    }

    private fun handleWatchdogTimeout(onFailed: (String) -> Unit) {
        qrDecoder?.paused = false
        mainExecutor.execute {
            rebindForRecovery()
            onFailed("Capture timeout — camera reset")
        }
    }

    private fun retryInCompatMode(
        resetCaptureGuard: Boolean = true,
        onFailed: (String) -> Unit,
        retryBlock: () -> Unit
    ): Boolean {
        val cfg = lastBindConfig ?: return false
        if (compatSafeCapture) return false
        compatSafeCapture = true
        mainExecutor.execute {
            try {
                if (!lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    onFailed("Capture cancelled")
                    return@execute
                }
                bindUseCases(
                    provider = cameraProvider,
                    photoMode = cfg.photoMode,
                    videoResolution = cfg.videoResolution,
                    flashMode = cfg.flashMode,
                    aspectRatio = cfg.aspectRatio,
                    videoStabilization = cfg.videoStabilization,
                    videoFps60 = cfg.videoFps60,
                    resetCaptureGuard = resetCaptureGuard
                )
                val retryCapture = imageCapture
                mainHandler.postDelayed({
                    if (imageCapture !== retryCapture || !lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                        onFailed("Capture cancelled")
                    } else {
                        try { retryBlock() } catch (e: Exception) { onFailed(formatCaptureError(e.message, e.cause)) }
                    }
                }, 250L)
            } catch (e: Exception) {
                onFailed(formatCaptureError(e.message, e.cause))
            }
        }
        return true
    }

    fun takePhoto(
        folder: SaveFolder,
        mirrorFront: Boolean,
        location: Location?,
        enhanceHd: Boolean = true,
        stripMetadata: Boolean = false,
        cropToSquare: Boolean = false,
        photoLook: PhotoLook = PhotoLook.NATURAL,
        onQuickThumbnail: (android.graphics.Bitmap) -> Unit = {},
        onCaptureStarted: () -> Unit = {},
        onCaptureComplete: () -> Unit = {},
        onSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ): Boolean {
        return takePhotoInternal(
            folder = folder,
            mirrorFront = mirrorFront,
            location = location,
            enhanceHd = enhanceHd,
            stripMetadata = stripMetadata,
            cropToSquare = cropToSquare,
            photoLook = photoLook,
            attempt = 0,
            captureToken = 0L,
            onQuickThumbnail = onQuickThumbnail,
            onCaptureStarted = onCaptureStarted,
            onCaptureComplete = onCaptureComplete,
            onSaved = onSaved,
            onFailed = onFailed
        )
    }

    fun captureBytesForScan(
        mirrorFront: Boolean,
        onCaptureStarted: () -> Unit = {},
        onCaptured: (jpegBytes: ByteArray, rotationDegrees: Int, mirrorHorizontal: Boolean) -> Unit,
        onFailed: (String) -> Unit
    ): Boolean {
        val ic = imageCapture ?: run {
            onFailed("Camera not ready")
            return false
        }
        val token = captureGuard.tryAcquire(CAPTURE_WATCHDOG_TIMEOUT_MS) {
            handleWatchdogTimeout(onFailed)
        } ?: return false
        val mirror = (lensFacing == CameraSelector.LENS_FACING_FRONT) && mirrorFront
        qrDecoder?.paused = true
        try {
            ic.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureStarted() { mainExecutor.execute { onCaptureStarted.invoke() } }

                    override fun onCaptureSuccess(image: ImageProxy) {
                        val (bytes, rot) = try {
                            HdEnhancer.extractBytesAndClose(image)
                        } catch (e: Exception) {
                            if (captureGuard.release(token)) {
                                qrDecoder?.paused = false
                                mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                            }
                            return
                        }
                        val released = captureGuard.release(token)
                        qrDecoder?.paused = false
                        if (!released) return
                        mainExecutor.execute { onCaptured(bytes, rot, mirror) }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        if (captureGuard.release(token)) {
                            qrDecoder?.paused = false
                            mainExecutor.execute { onFailed(formatCaptureError(exception.message, exception.cause)) }
                        }
                    }
                }
            )
        } catch (e: Exception) {
            if (captureGuard.release(token)) {
                qrDecoder?.paused = false
                mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
            }
        }
        return true
    }

    private fun takePhotoInternal(
        folder: SaveFolder,
        mirrorFront: Boolean,
        location: Location?,
        enhanceHd: Boolean,
        stripMetadata: Boolean,
        cropToSquare: Boolean,
        photoLook: PhotoLook,
        attempt: Int,
        captureToken: Long,
        onQuickThumbnail: (android.graphics.Bitmap) -> Unit,
        onCaptureStarted: () -> Unit = {},
        onCaptureComplete: () -> Unit = {},
        onSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ): Boolean {
        val ic = imageCapture ?: run {
            if (attempt > 0 && captureToken != 0L) {
                captureGuard.release(captureToken)
                qrDecoder?.paused = false
            }
            onFailed("Camera not ready")
            return false
        }
        val token = if (attempt == 0) {
            if (pendingSaves.get() >= MAX_PENDING_SAVES) return false
            captureGuard.tryAcquire(CAPTURE_WATCHDOG_TIMEOUT_MS) {
                handleWatchdogTimeout(onFailed)
            } ?: return false
        } else {
            captureToken
        }

        val effectiveLocation = if (stripMetadata) null else location
        val mirror = (lensFacing == CameraSelector.LENS_FACING_FRONT) && mirrorFront
        val effectiveEnhanceHd = enhanceHd &&
            activeExtensionMode != ExtensionMode.HDR &&
            activeExtensionMode != ExtensionMode.NIGHT
        qrDecoder?.paused = true

        if (effectiveEnhanceHd || cropToSquare || photoLook != PhotoLook.NATURAL) {
            try {
                ic.takePicture(
                    captureExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureStarted() { mainExecutor.execute { onCaptureStarted.invoke() } }

                        override fun onCaptureSuccess(image: ImageProxy) {
                            val (bytes, rot) = try {
                                HdEnhancer.extractBytesAndClose(image)
                            } catch (e: Exception) {
                                if (captureGuard.release(token)) {
                                    qrDecoder?.paused = false
                                    mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                                }
                                return
                            }
                            val released = captureGuard.release(token)
                            qrDecoder?.paused = false
                            if (!released) return
                            val thumbSeq = quickThumbSeq.incrementAndGet()
                            mainExecutor.execute { onCaptureComplete.invoke() }
                            pendingSaves.incrementAndGet()
                            try {
                                saveExecutor.execute {
                                    try {
                                        try {
                                            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE)
                                        } catch (_: Throwable) { }
                                        if (quickThumbSeq.get() == thumbSeq) {
                                            HdEnhancer.decodeQuickThumbnail(bytes, rot, mirror, photoLook = photoLook)?.let { quick ->
                                                if (quickThumbSeq.get() == thumbSeq) {
                                                    mainExecutor.execute {
                                                        if (quickThumbSeq.get() == thumbSeq) {
                                                            onQuickThumbnail(quick)
                                                        } else {
                                                            quick.recycle()
                                                        }
                                                    }
                                                } else {
                                                    quick.recycle()
                                                }
                                            }
                                        }
                                        val uri = HdEnhancer.enhanceAndSave(
                                            context = context,
                                            jpegBytes = bytes,
                                            rotationDegrees = rot,
                                            mirrorHorizontal = mirror,
                                            folder = folder,
                                            location = effectiveLocation,
                                            stripMetadata = stripMetadata,
                                            cropToSquare = cropToSquare,
                                            applyEnhancement = effectiveEnhanceHd,
                                            photoLook = photoLook
                                        )
                                        mainExecutor.execute {
                                            if (uri != null) onSaved(uri) else onFailed("Save failed")
                                        }
                                    } catch (e: Exception) {
                                        mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                                    } finally {
                                        pendingSaves.decrementAndGet()
                                    }
                                }
                            } catch (e: Exception) {
                                pendingSaves.decrementAndGet()
                                mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            if (attempt == 0 && shouldFallbackToCompatCapture(exception.imageCaptureError, exception.message)) {
                                val renewed = captureGuard.renewWatchdog(token, CAPTURE_WATCHDOG_TIMEOUT_MS) {
                                    handleWatchdogTimeout(onFailed)
                                }
                                if (renewed) {
                                    val scheduled = retryInCompatMode(
                                        resetCaptureGuard = false,
                                        onFailed = { msg ->
                                            if (captureGuard.release(token)) {
                                                qrDecoder?.paused = false
                                                onFailed(msg)
                                            }
                                        }
                                    ) {
                                        takePhotoInternal(
                                            folder = folder,
                                            mirrorFront = mirrorFront,
                                            location = location,
                                            enhanceHd = enhanceHd,
                                            stripMetadata = stripMetadata,
                                            cropToSquare = cropToSquare,
                                            photoLook = photoLook,
                                            attempt = 1,
                                            captureToken = token,
                                            onQuickThumbnail = onQuickThumbnail,
                                            onCaptureStarted = onCaptureStarted,
                                            onCaptureComplete = onCaptureComplete,
                                            onSaved = onSaved,
                                            onFailed = onFailed
                                        )
                                    }
                                    if (scheduled) return
                                }
                            }
                            if (captureGuard.release(token)) {
                                qrDecoder?.paused = false
                                mainExecutor.execute {
                                    onFailed(formatCaptureError(exception.message, exception.cause))
                                }
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                if (captureGuard.release(token)) {
                    qrDecoder?.paused = false
                    mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                }
            }
            return true
        }

        val captureTimeMs = System.currentTimeMillis()
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = mirror
            if (effectiveLocation != null) this.location = effectiveLocation
        }
        val outputOptions = MediaSaver.createImageOutputOptions(context, folder, metadata, captureTimeMs)
        try {
            ic.takePicture(
                outputOptions,
                captureExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onCaptureStarted() { mainExecutor.execute { onCaptureStarted.invoke() } }

                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        val released = captureGuard.release(token)
                        qrDecoder?.paused = false
                        if (!released) return
                        mainExecutor.execute { onCaptureComplete.invoke() }
                        val uri = outputFileResults.savedUri
                        if (uri != null) {
                            pendingSaves.incrementAndGet()
                            try {
                                saveExecutor.execute {
                                    try {
                                        try {
                                            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LESS_FAVORABLE)
                                        } catch (_: Throwable) { }
                                        if (stripMetadata) {
                                            ExifHelper.stripExifFromUri(context, uri)
                                        } else {
                                            ExifHelper.stampCaptureTimeOnUri(context, uri, captureTimeMs)
                                        }
                                        MediaSaver.notifyGallery(context, uri, isVideo = false)
                                        mainExecutor.execute { onSaved(uri) }
                                    } catch (e: Exception) {
                                        mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                                    } finally {
                                        pendingSaves.decrementAndGet()
                                    }
                                }
                            } catch (e: Exception) {
                                pendingSaves.decrementAndGet()
                                mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
                            }
                        } else {
                            mainExecutor.execute { onFailed("Empty URI") }
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        if (attempt == 0 && shouldFallbackToCompatCapture(exception.imageCaptureError, exception.message)) {
                            val renewed = captureGuard.renewWatchdog(token, CAPTURE_WATCHDOG_TIMEOUT_MS) {
                                handleWatchdogTimeout(onFailed)
                            }
                            if (renewed) {
                                val scheduled = retryInCompatMode(
                                    resetCaptureGuard = false,
                                    onFailed = { msg ->
                                        if (captureGuard.release(token)) {
                                            qrDecoder?.paused = false
                                            onFailed(msg)
                                        }
                                    }
                                ) {
                                    takePhotoInternal(
                                        folder = folder,
                                        mirrorFront = mirrorFront,
                                        location = location,
                                        enhanceHd = enhanceHd,
                                        stripMetadata = stripMetadata,
                                        cropToSquare = cropToSquare,
                                        photoLook = photoLook,
                                        attempt = 1,
                                        captureToken = token,
                                        onQuickThumbnail = onQuickThumbnail,
                                        onCaptureStarted = onCaptureStarted,
                                        onCaptureComplete = onCaptureComplete,
                                        onSaved = onSaved,
                                        onFailed = onFailed
                                    )
                                }
                                if (scheduled) return
                            }
                        }
                        if (captureGuard.release(token)) {
                            qrDecoder?.paused = false
                            mainExecutor.execute {
                                onFailed(formatCaptureError(exception.message, exception.cause))
                            }
                        }
                    }
                }
            )
        } catch (e: Exception) {
            if (captureGuard.release(token)) {
                qrDecoder?.paused = false
                mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
            }
        }
        return true
    }

    fun takeBurstFrame(
        onFrame: (jpegBytes: ByteArray, rotationDegrees: Int, mirrorHorizontal: Boolean) -> Unit,
        onError: (String) -> Unit
    ) {
        val ic = imageCapture ?: run {
            onError("Camera not ready")
            return
        }
        val mirror = (lensFacing == CameraSelector.LENS_FACING_FRONT)
        try {
            ic.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val (bytes, rot) = try {
                            HdEnhancer.extractBytesAndClose(image)
                        } catch (e: Exception) {
                            onError(e.message ?: "Burst error")
                            return
                        }
                        try {
                            saveExecutor.execute {
                                onFrame(bytes, rot, mirror)
                            }
                        } catch (e: Exception) {
                            onError(e.message ?: "Burst error")
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        onError(exception.message ?: "Burst error")
                    }
                }
            )
        } catch (e: Exception) {
            onError(e.message ?: "Burst error")
        }
    }

    fun takeRawPhoto(
        photoMode: PhotoQualityMode,
        videoResolution: VideoResolution,
        flashMode: Int,
        aspectRatio: PhotoAspectRatio,
        folder: SaveFolder,
        location: Location?,
        stripMetadata: Boolean,
        proState: ProState,
        onSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ) {
        val provider = cameraProvider ?: run { onFailed("Camera not ready"); return }
        if (captureExecutor.isShutdown) {
            onFailed("Camera released")
            return
        }
        provider.unbindAll()
        try {
            captureExecutor.execute {
                val uri = RawCaptureHelper.captureDng(
                    context = context,
                    lensFacing = lensFacing,
                    rotationDegrees = when (currentRotation) {
                        Surface.ROTATION_90 -> 90
                        Surface.ROTATION_180 -> 180
                        Surface.ROTATION_270 -> 270
                        else -> 0
                    },
                    folder = folder,
                    location = location,
                    stripMetadata = stripMetadata,
                    proState = proState
                )
                mainExecutor.execute {
                    bindUseCases(
                        provider = provider,
                        photoMode = photoMode,
                        videoResolution = videoResolution,
                        flashMode = flashMode,
                        aspectRatio = aspectRatio
                    )
                    if (uri != null) onSaved(uri) else onFailed("RAW capture failed")
                }
            }
        } catch (_: RejectedExecutionException) {
            onFailed("Camera released")
        }
    }

    fun takeVideoSnapshot(
        folder: SaveFolder,
        mirrorFront: Boolean,
        location: Location?,
        stripMetadata: Boolean,
        onSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ) {
        takePhoto(
            folder = folder,
            mirrorFront = mirrorFront,
            location = location,
            enhanceHd = false,
            stripMetadata = stripMetadata,
            cropToSquare = false,
            onSaved = onSaved,
            onFailed = onFailed
        )
    }

    fun takePhotoToUri(
        outputUri: Uri,
        mirrorFront: Boolean,
        onCaptureStarted: () -> Unit = {},
        onSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ): Boolean {
        return takePhotoToUriInternal(
            outputUri = outputUri,
            mirrorFront = mirrorFront,
            attempt = 0,
            captureToken = 0L,
            onCaptureStarted = onCaptureStarted,
            onSaved = onSaved,
            onFailed = onFailed
        )
    }

    private fun takePhotoToUriInternal(
        outputUri: Uri,
        mirrorFront: Boolean,
        attempt: Int,
        captureToken: Long,
        onCaptureStarted: () -> Unit = {},
        onSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ): Boolean {
        val ic = imageCapture ?: run {
            if (attempt > 0 && captureToken != 0L) {
                captureGuard.release(captureToken)
                qrDecoder?.paused = false
            }
            onFailed("Camera not ready")
            return false
        }
        val token = if (attempt == 0) {
            captureGuard.tryAcquire(CAPTURE_WATCHDOG_TIMEOUT_MS) {
                handleWatchdogTimeout(onFailed)
            } ?: return false
        } else {
            captureToken
        }
        val os = try {
            context.contentResolver.openOutputStream(outputUri)
        } catch (e: Exception) {
            if (captureGuard.release(token)) {
                onFailed(e.message ?: "Cannot open output URI")
            }
            return true
        }
        if (os == null) {
            if (captureGuard.release(token)) {
                onFailed("Cannot open output stream")
            }
            return true
        }
        val metadata = ImageCapture.Metadata().apply {
            isReversedHorizontal = (lensFacing == CameraSelector.LENS_FACING_FRONT) && mirrorFront
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(os).setMetadata(metadata).build()
        qrDecoder?.paused = true
        try {
            ic.takePicture(
                outputOptions,
                captureExecutor,
                object : ImageCapture.OnImageSavedCallback {
                    override fun onCaptureStarted() { mainExecutor.execute { onCaptureStarted.invoke() } }

                    override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                        try { os.close() } catch (_: Exception) { }
                        if (captureGuard.release(token)) {
                            qrDecoder?.paused = false
                            mainExecutor.execute { onSaved(outputUri) }
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        try { os.close() } catch (_: Exception) { }
                        if (attempt == 0 && shouldFallbackToCompatCapture(exception.imageCaptureError, exception.message)) {
                            val renewed = captureGuard.renewWatchdog(token, CAPTURE_WATCHDOG_TIMEOUT_MS) {
                                handleWatchdogTimeout(onFailed)
                            }
                            if (renewed) {
                                val scheduled = retryInCompatMode(
                                    resetCaptureGuard = false,
                                    onFailed = { msg ->
                                        if (captureGuard.release(token)) {
                                            qrDecoder?.paused = false
                                            onFailed(msg)
                                        }
                                    }
                                ) {
                                    takePhotoToUriInternal(
                                        outputUri = outputUri,
                                        mirrorFront = mirrorFront,
                                        attempt = 1,
                                        captureToken = token,
                                        onCaptureStarted = onCaptureStarted,
                                        onSaved = onSaved,
                                        onFailed = onFailed
                                    )
                                }
                                if (scheduled) return
                            }
                        }
                        if (captureGuard.release(token)) {
                            qrDecoder?.paused = false
                            mainExecutor.execute {
                                onFailed(formatCaptureError(exception.message, exception.cause))
                            }
                        }
                    }
                }
            )
        } catch (e: Exception) {
            try { os.close() } catch (_: Exception) { }
            if (captureGuard.release(token)) {
                qrDecoder?.paused = false
                mainExecutor.execute { onFailed(formatCaptureError(e.message, e.cause)) }
            }
        }
        return true
    }

    private fun prepareVideoRecordingStart() {
        // Never unbind/rebind on record press; only clear stale AE/AF locks and unintended flash/EV state.
        if (isAeAfLocked) {
            focusRequestSeq.incrementAndGet()
            camera?.cameraControl?.cancelFocusAndMetering()
            isAeAfLocked = false
            onAeAfLockChanged?.invoke(false)
        }
        val exp = camera?.cameraInfo?.exposureState
        if (!userAdjustedExposure && exp != null && exp.isExposureCompensationSupported && exp.exposureCompensationIndex != 0) {
            val zero = 0.coerceIn(exp.exposureCompensationRange.lower, exp.exposureCompensationRange.upper)
            camera?.cameraControl?.setExposureCompensationIndex(zero)
            onExposureIndexChanged?.invoke(zero)
        }
        imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
        val camHasFlash = camera?.cameraInfo?.hasFlashUnit() == true
        if (camHasFlash && shouldEnableTorchInVideoMode(camHasFlash, isTorchOn)) {
            camera?.cameraControl?.enableTorch(true)
        }
    }

    @SuppressLint("MissingPermission")
    fun startOrStopRecording(
        folder: SaveFolder,
        withAudio: Boolean,
        externalOutputUri: Uri? = null,
        onVideoSaved: (Uri) -> Unit,
        onFailed: (String) -> Unit
    ) {
        val current = activeRecording
        if (current != null) {
            current.stop()
            activeRecording = null
            return
        }
        val vc = videoCapture ?: return
        prepareVideoRecordingStart()
        var externalPfd: android.os.ParcelFileDescriptor? = null
        var pending = if (externalOutputUri != null) {
            externalPfd = try {
                context.contentResolver.openFileDescriptor(externalOutputUri, "w")
            } catch (e: Exception) {
                onFailed(e.message ?: "Cannot open output URI")
                return
            }
            if (externalPfd == null) {
                onFailed("Cannot open output URI")
                return
            }
            val fdOptions = FileDescriptorOutputOptions.Builder(externalPfd).build()
            vc.output.prepareRecording(context, fdOptions)
        } else {
            val outputOptions = MediaSaver.createVideoOutputOptions(context, folder)
            vc.output.prepareRecording(context, outputOptions)
        }
        if (withAudio) {
            pending = pending.withAudioEnabled()
        }
        try {
            activeRecording = pending.start(mainExecutor) { event ->
                val amp = event.recordingStats.audioStats.audioAmplitude
                when (event) {
                    is VideoRecordEvent.Start -> onRecordingStateChanged?.invoke(true, false, 0L, amp)
                    is VideoRecordEvent.Pause -> onRecordingStateChanged?.invoke(true, true, TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos), amp)
                    is VideoRecordEvent.Resume -> onRecordingStateChanged?.invoke(true, false, TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos), amp)
                    is VideoRecordEvent.Status -> onRecordingStateChanged?.invoke(true, false, TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos), amp)
                    is VideoRecordEvent.Finalize -> {
                        activeRecording = null
                        try { externalPfd?.close() } catch (_: Exception) { }
                        externalPfd = null
                        onRecordingStateChanged?.invoke(false, false, 0L, 0.0)
                        if (event.hasError()) {
                            onFailed("Video error: ${event.error}")
                        } else {
                            val savedUri = externalOutputUri ?: event.outputResults.outputUri
                            if (externalOutputUri == null) {
                                MediaSaver.notifyGallery(context, savedUri, isVideo = true)
                            }
                            onVideoSaved(savedUri)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            try { externalPfd?.close() } catch (_: Exception) { }
            onFailed(e.message ?: "Recording failed")
        }
    }

    fun togglePauseRecording(currentlyPaused: Boolean) {
        if (currentlyPaused) activeRecording?.resume() else activeRecording?.pause()
    }

    fun isRecording(): Boolean = activeRecording != null

    fun release() {
        captureGuard.forceReset()
        qrDecoder?.paused = false
        mainHandler.removeCallbacksAndMessages(null)
        observedZoomState?.removeObserver(zoomObserver)
        observedZoomState = null
        focusRequestSeq.incrementAndGet()
        isAeAfLocked = false
        activeRecording?.stop()
        activeRecording = null
        cameraProvider?.unbindAll()
        analysisExecutor.shutdownNow()
        captureExecutor.shutdownNow()
        saveExecutor.shutdown()
    }

    companion object {
        const val FAST_JPEG_QUALITY = 95
        const val MAX_PENDING_SAVES = 3
        const val CAPTURE_WATCHDOG_TIMEOUT_MS = CaptureGuard.DEFAULT_WATCHDOG_TIMEOUT_MS

        fun shouldAvoidPrecaptureLock(
            photoMode: PhotoQualityMode,
            flashMode: Int,
            isAeAfLocked: Boolean
        ): Boolean = isAeAfLocked || (photoMode == PhotoQualityMode.FAST && mapFlashMode(flashMode) == ImageCapture.FLASH_MODE_OFF)

        @androidx.annotation.OptIn(androidx.camera.core.ExperimentalZeroShutterLag::class)
        fun resolveCaptureMode(
            usingExtension: Boolean,
            proEnabled: Boolean,
            isZslSupported: Boolean,
            compatSafeCapture: Boolean
        ): Int {
            return ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
        }

        fun resolveJpegQuality(photoMode: PhotoQualityMode, compatSafeCapture: Boolean): Int =
            when {
                compatSafeCapture -> FAST_JPEG_QUALITY
                photoMode == PhotoQualityMode.FAST || photoMode == PhotoQualityMode.QUALITY -> FAST_JPEG_QUALITY
                else -> 98
            }

        fun mapFlashMode(flashMode: Int): Int = when (flashMode) {
            1 -> ImageCapture.FLASH_MODE_ON
            2 -> ImageCapture.FLASH_MODE_OFF
            else -> ImageCapture.FLASH_MODE_AUTO
        }

        fun focusAutoCancelSeconds(isVideoMode: Boolean): Long =
            if (isVideoMode) 4L else 5L

        fun shouldEnableTorchInVideoMode(hasFlash: Boolean, isTorchOn: Boolean): Boolean =
            hasFlash && isTorchOn

        fun resolveVideo60FpsRange(availableRanges: List<Pair<Int, Int>>): Pair<Int, Int>? {
            if (availableRanges.isEmpty()) return null
            availableRanges.firstOrNull { it.first == 60 && it.second == 60 }?.let { return it }
            return availableRanges
                .filter { it.second == 60 && it.first > 0 }
                .maxByOrNull { it.first }
        }

        fun shouldFallbackToCompatCapture(errorCode: Int, message: String?): Boolean {
            if (errorCode == ImageCapture.ERROR_CAPTURE_FAILED) return true
            return message?.contains("Failed to submit capture request", ignoreCase = true) == true
        }

        fun formatCaptureError(message: String?, cause: Throwable?): String {
            val base = message?.takeIf { it.isNotBlank() } ?: "Capture error"
            var root = cause
            while (root?.cause != null && root.cause !== root) {
                root = root.cause
            }
            if (root == null) return base
            val rootName = root.javaClass.simpleName
            val rootMsg = root.message?.takeIf { it.isNotBlank() }
            return when {
                rootMsg == null -> "$base ($rootName)"
                base.contains(rootMsg, ignoreCase = true) -> "$base ($rootName)"
                else -> "$base ($rootName: $rootMsg)"
            }
        }
    }
}
