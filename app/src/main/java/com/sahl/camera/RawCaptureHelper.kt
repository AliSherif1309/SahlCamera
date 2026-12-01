package com.sahl.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.location.Location
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object RawCaptureHelper {

    fun findRawCameraId(context: Context, lensFacing: Int): Pair<String, Size>? {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val targetFacing = if (lensFacing == androidx.camera.core.CameraSelector.LENS_FACING_FRONT) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        for (id in cm.cameraIdList) {
            val chars = cm.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) != targetFacing) continue
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: continue
            if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) continue
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: continue
            val sizes = map.getOutputSizes(ImageFormat.RAW_SENSOR) ?: continue
            val best = sizes.maxByOrNull { it.width.toLong() * it.height.toLong() } ?: continue
            return id to best
        }
        return null
    }

    @SuppressLint("MissingPermission")
    fun captureDng(
        context: Context,
        lensFacing: Int,
        rotationDegrees: Int,
        folder: SaveFolder,
        location: Location?,
        stripMetadata: Boolean,
        proState: ProState
    ): Uri? {
        val (cameraId, rawSize) = findRawCameraId(context, lensFacing) ?: return null
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val chars = cm.getCameraCharacteristics(cameraId)

        val thread = HandlerThread("sahl-raw").apply { start() }
        val handler = Handler(thread.looper)
        val reader = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var rawImage: Image? = null
        var captureResult: TotalCaptureResult? = null
        val latch = CountDownLatch(2)

        reader.setOnImageAvailableListener({ r ->
            if (rawImage == null) {
                rawImage = r.acquireNextImage()
                latch.countDown()
            } else {
                r.acquireNextImage()?.close()
            }
        }, handler)

        return try {
            val openLatch = CountDownLatch(1)
            cm.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    openLatch.countDown()
                }
                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    openLatch.countDown()
                }
                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    openLatch.countDown()
                }
            }, handler)

            if (!openLatch.await(4, TimeUnit.SECONDS)) return null
            val cam = cameraDevice ?: return null

            val sessionLatch = CountDownLatch(1)
            @Suppress("DEPRECATION")
            cam.createCaptureSession(listOf(reader.surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    sessionLatch.countDown()
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    sessionLatch.countDown()
                }
            }, handler)

            if (!sessionLatch.await(4, TimeUnit.SECONDS)) return null
            val session = captureSession ?: return null

            val req = cam.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                if (proState.enabled) {
                    if (proState.iso != null || proState.shutterNs != null) {
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        proState.iso?.let { set(CaptureRequest.SENSOR_SENSITIVITY, it) }
                        proState.shutterNs?.let { set(CaptureRequest.SENSOR_EXPOSURE_TIME, it) }
                    }
                    proState.focusDistance?.let {
                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
                    }
                }
            }.build()

            session.capture(req, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    captureResult = result
                    latch.countDown()
                }
            }, handler)

            if (!latch.await(6, TimeUnit.SECONDS)) return null
            val img = rawImage ?: return null
            val res = captureResult ?: return null

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "${MediaSaver.buildPhotoFilename()}.dng")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/x-adobe-dng")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, folder.relativePath)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val cr = context.contentResolver
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                cr.openOutputStream(uri)?.use { os ->
                    DngCreator(chars, res).use { dng ->
                        val exifOrient = when (rotationDegrees) {
                            90 -> android.media.ExifInterface.ORIENTATION_ROTATE_90
                            180 -> android.media.ExifInterface.ORIENTATION_ROTATE_180
                            270 -> android.media.ExifInterface.ORIENTATION_ROTATE_270
                            else -> android.media.ExifInterface.ORIENTATION_NORMAL
                        }
                        dng.setOrientation(exifOrient)
                        if (!stripMetadata && location != null) {
                            dng.setLocation(location)
                        }
                        dng.writeImage(os, img)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                }
                MediaSaver.notifyGallery(context, uri, isVideo = false)
                uri
            } catch (_: Exception) {
                try { cr.delete(uri, null, null) } catch (_: Exception) { }
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try { rawImage?.close() } catch (_: Exception) { }
            try { captureSession?.close() } catch (_: Exception) { }
            try { cameraDevice?.close() } catch (_: Exception) { }
            try { reader.close() } catch (_: Exception) { }
            thread.quitSafely()
        }
    }
}
