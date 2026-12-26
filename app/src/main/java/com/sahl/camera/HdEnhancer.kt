package com.sahl.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.location.Location
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.math.pow

/**
 * Fast, single-frame HD image enhancer:
 *  1. Measures scene luminance so bright scenes stay untouched (no blown highlights)
 *     while darker indoor scenes get an adaptive shadow/midtone lift.
 *  2. Applies a gentle S-curve + subtle 3x3 clarity/sharpening pass for crisp detail.
 */
object HdEnhancer {
    private val workerCount = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    private val enhancePool = Executors.newFixedThreadPool(workerCount)

    fun extractBytesAndClose(image: ImageProxy): Pair<ByteArray, Int> {
        return try {
            val buffer: ByteBuffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            val rotation = image.imageInfo.rotationDegrees
            bytes to rotation
        } finally {
            image.close()
        }
    }

    /**
     * Returns 1.0f for bright scenes (meanLuma >= 155) and smoothly lifts
     * darker indoor scenes down to gamma 0.84f.
     */
    fun computeAdaptiveGamma(meanLuma: Float): Float {
        if (meanLuma >= 155f) return 1.0f
        val t = ((155f - meanLuma) / 65f).coerceIn(0f, 1f)
        return 1.0f - t * 0.16f // 1.00 -> 0.84
    }

    /**
     * Builds a highlight-safe 256-entry tone LUT:
     *  - Lifts shadows/midtones with adaptive gamma and subtle S-curve contrast.
     *  - Smoothly tapers lift/contrast out above 0.65 so highlights are not pushed upward.
     *  - Applies a gentle C1 soft-knee roll-off above 0.82 so bright lights and signs
     *    retain gradation instead of clipping to flat white.
     */
    fun buildToneLut(gamma: Float): IntArray {
        val highlightStart = 0.65f
        val knee = 0.82f
        val maxVal = 248
        return IntArray(256) { v ->
            val x = v / 255f
            val rawLifted = if (gamma < 0.999f) x.toDouble().pow(gamma.toDouble()).toFloat() else x
            val hiT = ((x - highlightStart) / (1f - highlightStart)).coerceIn(0f, 1f)
            val hiMask = hiT * hiT * (3f - 2f * hiT)
            val lifted = rawLifted * (1f - hiMask) + x * hiMask
            // Subtle S-curve contrast (15% blend, tapered out in highlights)
            val sCurve = lifted * lifted * (3f - 2f * lifted)
            val sWeight = 0.15f * (1f - hiMask)
            val contrasted = lifted * (1f - sWeight) + sCurve * sWeight
            val rolled = if (contrasted > knee) {
                val u = ((contrasted - knee) / (1f - knee)).coerceIn(0f, 1f)
                knee + (1f - knee) * (u * (1f - 0.15f * u))
            } else {
                contrasted
            }
            (rolled * 255f).toInt().coerceIn(0, maxVal)
        }
    }

    fun enhancePixels(pixels: IntArray, width: Int, height: Int): IntArray {
        val count = width * height
        if (count == 0) return pixels

        // 1. Sample luminance to adaptively choose tone lift
        var lumaSum = 0L
        var sampleCount = 0
        val step = (count / 20_000).coerceAtLeast(1)
        var idx = 0
        while (idx < count) {
            val c = pixels[idx]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            lumaSum += (77 * r + 150 * g + 29 * b) ushr 8
            sampleCount++
            idx += step
        }
        val meanLuma = if (sampleCount > 0) lumaSum.toFloat() / sampleCount else 155f
        val gamma = computeAdaptiveGamma(meanLuma)

        // 2. Build highlight-safe tone LUT with gentle highlight roll-off
        val toneLut = buildToneLut(gamma)

        // Apply tone curve in-place first (parallelized for large frames)
        if (count >= 250_000 && height >= workerCount) {
            val latch = CountDownLatch(workerCount)
            val rowsPerWorker = (height + workerCount - 1) / workerCount
            for (w in 0 until workerCount) {
                val startY = w * rowsPerWorker
                val endY = minOf(startY + rowsPerWorker, height)
                if (startY >= endY) {
                    latch.countDown()
                    continue
                }
                enhancePool.execute {
                    try {
                        val startIdx = startY * width
                        val endIdx = endY * width
                        for (i in startIdx until endIdx) {
                            val c = pixels[i]
                            val r = toneLut[(c ushr 16) and 0xFF]
                            val g = toneLut[(c ushr 8) and 0xFF]
                            val b = toneLut[c and 0xFF]
                            pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } else {
            for (i in 0 until count) {
                val c = pixels[i]
                val r = toneLut[(c ushr 16) and 0xFF]
                val g = toneLut[(c ushr 8) and 0xFF]
                val b = toneLut[c and 0xFF]
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        // 3. Subtle 3x3 unsharp-mask clarity on interior pixels (amount = 0.22), in-place with rolling row buffers
        if (width < 3 || height < 3) return pixels
        fun sharpenStripe(startY: Int, endY: Int, initPrev: IntArray, afterLast: IntArray) {
            var prevRow = initPrev
            var currRow = pixels.copyOfRange(startY * width, (startY + 1) * width)
            for (y in startY until endY) {
                val rowOffset = y * width
                for (x in 1 until width - 1) {
                    val c = currRow[x]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF

                    val up = prevRow[x]
                    val dn = if (y == endY - 1) afterLast[x] else pixels[(y + 1) * width + x]
                    val lf = currRow[x - 1]
                    val rt = currRow[x + 1]

                    val avgR = (((up ushr 16) and 0xFF) + ((dn ushr 16) and 0xFF) + ((lf ushr 16) and 0xFF) + ((rt ushr 16) and 0xFF)) ushr 2
                    val avgG = (((up ushr 8) and 0xFF) + ((dn ushr 8) and 0xFF) + ((lf ushr 8) and 0xFF) + ((rt ushr 8) and 0xFF)) ushr 2
                    val avgB = ((up and 0xFF) + (dn and 0xFF) + (lf and 0xFF) + (rt and 0xFF)) ushr 2

                    val nr = (r + ((r - avgR) * 22 / 100)).coerceIn(0, 255)
                    val ng = (g + ((g - avgG) * 22 / 100)).coerceIn(0, 255)
                    val nb = (b + ((b - avgB) * 22 / 100)).coerceIn(0, 255)
                    pixels[rowOffset + x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
                if (y + 1 < endY) {
                    val tmp = prevRow
                    prevRow = currRow
                    currRow = tmp
                    System.arraycopy(pixels, (y + 1) * width, currRow, 0, width)
                }
            }
        }

        val interiorRows = height - 2
        val numStripes = if (count >= 250_000) minOf(workerCount, interiorRows).coerceAtLeast(1) else 1
        if (numStripes == 1) {
            sharpenStripe(
                1,
                height - 1,
                pixels.copyOfRange(0, width),
                pixels.copyOfRange((height - 1) * width, height * width)
            )
        } else {
            val rowsPerStripe = (interiorRows + numStripes - 1) / numStripes
            val starts = IntArray(numStripes)
            val ends = IntArray(numStripes)
            val prevSnapshots = arrayOfNulls<IntArray>(numStripes)
            val afterSnapshots = arrayOfNulls<IntArray>(numStripes)
            var actualStripes = 0
            for (s in 0 until numStripes) {
                val startY = 1 + s * rowsPerStripe
                val endY = minOf(startY + rowsPerStripe, height - 1)
                if (startY < endY) {
                    starts[actualStripes] = startY
                    ends[actualStripes] = endY
                    prevSnapshots[actualStripes] = pixels.copyOfRange((startY - 1) * width, startY * width)
                    afterSnapshots[actualStripes] = pixels.copyOfRange(endY * width, (endY + 1) * width)
                    actualStripes++
                }
            }
            val latch = CountDownLatch(actualStripes)
            for (s in 0 until actualStripes) {
                val startY = starts[s]
                val endY = ends[s]
                val initPrev = prevSnapshots[s]!!
                val afterLast = afterSnapshots[s]!!
                enhancePool.execute {
                    try {
                        sharpenStripe(startY, endY, initPrev, afterLast)
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        }
        return pixels
    }

    fun computeThumbnailSampleSize(width: Int, height: Int, targetSizePx: Int = 160): Int {
        if (width <= 0 || height <= 0 || targetSizePx <= 0) return 1
        var sample = 1
        val minDim = minOf(width, height)
        while ((minDim / (sample * 2)) >= targetSizePx) {
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    fun decodeQuickThumbnail(
        jpegBytes: ByteArray,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        targetSizePx: Int = 160,
        photoLook: PhotoLook = PhotoLook.NATURAL
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        val sample = computeThumbnailSampleSize(bounds.outWidth, bounds.outHeight, targetSizePx)
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = photoLook != PhotoLook.NATURAL
        }
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return null
        val oriented = if (rotationDegrees == 0 && !mirrorHorizontal) {
            decoded
        } else {
            val m = Matrix()
            if (rotationDegrees != 0) m.postRotate(rotationDegrees.toFloat())
            if (mirrorHorizontal) m.postScale(-1f, 1f)
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
        if (photoLook == PhotoLook.NATURAL) return oriented
        val w = oriented.width
        val h = oriented.height
        val px = IntArray(w * h)
        oriented.getPixels(px, 0, w, 0, 0, w, h)
        PhotoLook.applyLookInPlace(px, photoLook)
        return if (oriented.isMutable) {
            oriented.setPixels(px, 0, w, 0, 0, w, h)
            oriented
        } else {
            oriented.recycle()
            Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        }
    }

    fun enhanceAndSave(
        context: Context,
        jpegBytes: ByteArray,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        folder: SaveFolder,
        location: Location? = null,
        stripMetadata: Boolean = false,
        cropToSquare: Boolean = false,
        applyEnhancement: Boolean = true,
        photoLook: PhotoLook = PhotoLook.NATURAL
    ): Uri? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        val total = bounds.outWidth.toLong() * bounds.outHeight.toLong()
        var sample = 1
        while (total / (sample * sample) > 16_000_000L) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = true
        }
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return null

        val cropped = if (cropToSquare && decoded.width != decoded.height) {
            val side = minOf(decoded.width, decoded.height)
            val left = (decoded.width - side) / 2
            val top = (decoded.height - side) / 2
            Bitmap.createBitmap(decoded, left, top, side, side).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val squared = if (rotationDegrees != 0 || mirrorHorizontal) {
            val m = Matrix()
            if (rotationDegrees != 0) m.postRotate(rotationDegrees.toFloat())
            if (mirrorHorizontal) m.postScale(-1f, 1f)
            val filter = (rotationDegrees % 90 != 0)
            Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, m, filter).also {
                if (it !== cropped) cropped.recycle()
            }
        } else {
            cropped
        }

        val needsPixels = applyEnhancement || photoLook != PhotoLook.NATURAL
        val outBmp = if (needsPixels) {
            val w = squared.width
            val h = squared.height
            val pixels = IntArray(w * h)
            squared.getPixels(pixels, 0, w, 0, 0, w, h)
            if (applyEnhancement) {
                enhancePixels(pixels, w, h)
            }
            if (photoLook != PhotoLook.NATURAL) {
                applyLookParallel(pixels, photoLook)
            }
            if (squared.isMutable) {
                squared.setPixels(pixels, 0, w, 0, 0, w, h)
                squared
            } else {
                squared.recycle()
                Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            }
        } else {
            squared
        }

        return saveBitmapToMediaStore(
            context,
            outBmp,
            folder,
            sourceJpegBytes = jpegBytes,
            location = location,
            stripMetadata = stripMetadata
        ).also {
            outBmp.recycle()
        }
    }

    private fun applyLookParallel(pixels: IntArray, look: PhotoLook) {
        val count = pixels.size
        if (count < 250_000) {
            PhotoLook.applyLookInPlace(pixels, look, 0, count)
            return
        }
        val chunk = (count + workerCount - 1) / workerCount
        val latch = CountDownLatch(workerCount)
        for (w in 0 until workerCount) {
            val start = w * chunk
            val end = minOf(start + chunk, count)
            if (start >= end) {
                latch.countDown()
                continue
            }
            enhancePool.execute {
                try {
                    PhotoLook.applyLookInPlace(pixels, look, start, end)
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
    }

    fun saveBitmapToMediaStore(
        context: Context,
        bmp: Bitmap,
        folder: SaveFolder,
        sourceJpegBytes: ByteArray? = null,
        location: Location? = null,
        stripMetadata: Boolean = false
    ): Uri? {
        val captureTimeMs = System.currentTimeMillis()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, MediaSaver.buildPhotoFilename(java.util.Date(captureTimeMs)))
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, captureTimeMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, folder.relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val cr = context.contentResolver
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            cr.openOutputStream(uri)?.use { os ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, os)
            }
            if (sourceJpegBytes != null) {
                ExifHelper.copyExifToUri(
                    context,
                    sourceJpegBytes,
                    uri,
                    location,
                    stripMetadata,
                    captureTimeMs = captureTimeMs
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                    put(MediaStore.Images.Media.DATE_TAKEN, captureTimeMs)
                }
                cr.update(uri, done, null, null)
            }
            MediaSaver.notifyGallery(context, uri, isVideo = false)
            uri
        } catch (_: Exception) {
            try { cr.delete(uri, null, null) } catch (_: Exception) { }
            null
        }
    }
}
