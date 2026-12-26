package com.sahl.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

enum class DocumentFinish(val id: Int, val labelEn: String, val labelAr: String) {
    CLEAN_COLOR(0, "Clean Paper", "ورق نقي"),
    CRISP_BW(1, "Crisp B&W", "أبيض وأسود"),
    ORIGINAL(2, "Original", "الأصل");

    fun label(isArabic: Boolean): String = if (isArabic) labelAr else labelEn

    companion object {
        fun fromId(id: Int): DocumentFinish = entries.firstOrNull { it.id == id } ?: CLEAN_COLOR
    }
}

/**
 * On-device Document Scanner & PDF Export engine.
 * Performs fast local illumination normalization (removes uneven shadows and yellowing from paper),
 * ink-preserving contrast enhancement, and native Android [PdfDocument] export via MediaStore.
 */
object DocumentScanner {
    private val pdfDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.US)
        .withZone(ZoneId.systemDefault())

    fun buildPdfFilename(now: Date = Date()): String =
        "DOC_${pdfDateFormatter.format(now.toInstant())}.pdf"

    /**
     * Pure JVM-testable document illumination & contrast enhancement on ARGB pixels.
     *
     * How it works:
     *  1. Estimates a coarse local background illumination map on a 16x16 grid using upper-percentile
     *     (near-white paper) luminance in each cell, smoothly interpolated across the page.
     *  2. Divides each pixel by its local paper-white estimate so shadows disappear while text ink
     *     stays dark and legible.
     *  3. Applies a clean paper finish ([DocumentFinish.CLEAN_COLOR] preserves ink & highlight colors
     *     while whitening paper; [DocumentFinish.CRISP_BW] produces crisp archival B&W).
     */
    fun enhanceDocumentPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        finish: DocumentFinish
    ): IntArray {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return pixels
        if (finish == DocumentFinish.ORIGINAL) return pixels

        val gridCols = 16
        val gridRows = 16
        val bgR = FloatArray(gridCols * gridRows)
        val bgG = FloatArray(gridCols * gridRows)
        val bgB = FloatArray(gridCols * gridRows)

        val cellW = (width.toFloat() / gridCols).coerceAtLeast(1f)
        val cellH = (height.toFloat() / gridRows).coerceAtLeast(1f)

        // 1. Estimate local paper background color (85th-95th percentile bright pixels per cell)
        for (gy in 0 until gridRows) {
            val y0 = (gy * cellH).toInt().coerceIn(0, height - 1)
            val y1 = (((gy + 1) * cellH).toInt()).coerceIn(y0 + 1, height)
            val stepY = ((y1 - y0) / 8).coerceAtLeast(1)
            for (gx in 0 until gridCols) {
                val x0 = (gx * cellW).toInt().coerceIn(0, width - 1)
                val x1 = (((gx + 1) * cellW).toInt()).coerceIn(x0 + 1, width)
                val stepX = ((x1 - x0) / 8).coerceAtLeast(1)

                var maxLuma = 0
                var topR = 0L; var topG = 0L; var topB = 0L; var topCount = 0

                // Pass A: find local bright peak
                var y = y0
                while (y < y1) {
                    val row = y * width
                    var x = x0
                    while (x < x1) {
                        val c = pixels[row + x]
                        val r = (c ushr 16) and 0xFF
                        val g = (c ushr 8) and 0xFF
                        val b = c and 0xFF
                        val luma = (77 * r + 150 * g + 29 * b) ushr 8
                        if (luma > maxLuma) maxLuma = luma
                        x += stepX
                    }
                    y += stepY
                }

                // Pass B: average pixels within 12% of local bright peak (represents paper surface)
                val thresh = (maxLuma * 88 / 100).coerceAtLeast(48)
                y = y0
                while (y < y1) {
                    val row = y * width
                    var x = x0
                    while (x < x1) {
                        val c = pixels[row + x]
                        val r = (c ushr 16) and 0xFF
                        val g = (c ushr 8) and 0xFF
                        val b = c and 0xFF
                        val luma = (77 * r + 150 * g + 29 * b) ushr 8
                        if (luma >= thresh) {
                            topR += r; topG += g; topB += b; topCount++
                        }
                        x += stepX
                    }
                    y += stepY
                }

                val idx = gy * gridCols + gx
                if (topCount > 0) {
                    bgR[idx] = (topR.toFloat() / topCount).coerceIn(72f, 255f)
                    bgG[idx] = (topG.toFloat() / topCount).coerceIn(72f, 255f)
                    bgB[idx] = (topB.toFloat() / topCount).coerceIn(72f, 255f)
                } else {
                    bgR[idx] = 200f; bgG[idx] = 200f; bgB[idx] = 200f
                }
            }
        }

        // Smooth the coarse illumination grid (3x3 box pass) so cell boundaries never create halos
        val sR = smoothGrid(bgR, gridCols, gridRows)
        val sG = smoothGrid(bgG, gridCols, gridRows)
        val sB = smoothGrid(bgB, gridCols, gridRows)

        // 2. Bilinearly divide out local illumination & apply crisp document tone curve
        val invW = (gridCols - 1).toFloat() / (width - 1).coerceAtLeast(1)
        val invH = (gridRows - 1).toFloat() / (height - 1).coerceAtLeast(1)

        for (y in 0 until height) {
            val fy = (y * invH).coerceIn(0f, (gridRows - 1).toFloat())
            val gy0 = fy.toInt().coerceAtMost(gridRows - 2)
            val gy1 = gy0 + 1
            val ty = fy - gy0
            val ity = 1f - ty
            val rowOff = y * width

            for (x in 0 until width) {
                val fx = (x * invW).coerceIn(0f, (gridCols - 1).toFloat())
                val gx0 = fx.toInt().coerceAtMost(gridCols - 2)
                val gx1 = gx0 + 1
                val tx = fx - gx0
                val itx = 1f - tx

                val i00 = gy0 * gridCols + gx0
                val i10 = gy0 * gridCols + gx1
                val i01 = gy1 * gridCols + gx0
                val i11 = gy1 * gridCols + gx1

                val w00 = itx * ity; val w10 = tx * ity
                val w01 = itx * ty; val w11 = tx * ty

                val localR = sR[i00] * w00 + sR[i10] * w10 + sR[i01] * w01 + sR[i11] * w11
                val localG = sG[i00] * w00 + sG[i10] * w10 + sG[i01] * w01 + sG[i11] * w11
                val localB = sB[i00] * w00 + sB[i10] * w10 + sB[i01] * w01 + sB[i11] * w11

                val c = pixels[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF

                // Normalize relative to local paper white (target paper white = 250)
                val nr = (r * 250f / localR).coerceIn(0f, 255f)
                val ng = (g * 250f / localG).coerceIn(0f, 255f)
                val nb = (b * 250f / localB).coerceIn(0f, 255f)

                if (finish == DocumentFinish.CRISP_BW) {
                    val luma = 0.299f * nr + 0.587f * ng + 0.114f * nb
                    // S-shaped crisp archival ink/paper curve: pushes >=218 to pure white, <=110 deeper black
                    val v = when {
                        luma >= 216f -> 255
                        luma <= 70f -> (luma * 0.45f).toInt().coerceIn(0, 255)
                        else -> {
                            val t = (luma - 70f) / (216f - 70f)
                            val curved = t * t * (3f - 2f * t)
                            (31f + curved * 224f).toInt().coerceIn(0, 255)
                        }
                    }
                    pixels[rowOff + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                } else {
                    // Clean Paper Color: whiten near-white paper softly while keeping colorful ink/stamps vivid
                    val fr = cleanPaperChannel(nr)
                    val fg = cleanPaperChannel(ng)
                    val fb = cleanPaperChannel(nb)
                    pixels[rowOff + x] = (0xFF shl 24) or (fr shl 16) or (fg shl 8) or fb
                }
            }
        }
        return pixels
    }

    private fun cleanPaperChannel(v: Float): Int {
        if (v >= 228f) return 255
        if (v <= 55f) return (v * 0.80f).toInt().coerceIn(0, 255)
        // Mild S-curve contrast while keeping color fidelity
        val t = ((v - 55f) / (228f - 55f)).coerceIn(0f, 1f)
        val s = t * t * (3f - 2f * t)
        val blended = t * 0.45f + s * 0.55f
        return (44f + blended * 211f).toInt().coerceIn(0, 255)
    }

    private fun smoothGrid(grid: FloatArray, cols: Int, rows: Int): FloatArray {
        val out = FloatArray(grid.size)
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                var sum = 0f
                var cnt = 0
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until rows) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until cols) continue
                        val weight = if (dx == 0 && dy == 0) 4f else 1f
                        sum += grid[ny * cols + nx] * weight
                        cnt += weight.toInt()
                    }
                }
                out[y * cols + x] = sum / cnt.coerceAtLeast(1)
            }
        }
        return out
    }

    /**
     * Decodes a captured JPEG into a display/processing-ready mutable Bitmap with EXIF rotation applied.
     */
    fun decodeForScan(
        jpegBytes: ByteArray,
        rotationDegrees: Int,
        mirrorHorizontal: Boolean,
        maxDimension: Int = 2200
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDimension) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = true
        }
        val decoded = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return null
        if (rotationDegrees == 0 && !mirrorHorizontal) return decoded
        val m = Matrix()
        if (rotationDegrees != 0) m.postRotate(rotationDegrees.toFloat())
        if (mirrorHorizontal) m.postScale(-1f, 1f)
        return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, false).also {
            if (it !== decoded) decoded.recycle()
        }
    }

    /**
     * Applies [finish] to [source] and returns a new enhanced Bitmap without mutating [source].
     */
    fun renderFinish(source: Bitmap, finish: DocumentFinish): Bitmap {
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        enhanceDocumentPixels(pixels, w, h, finish)
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    /**
     * Exports a Bitmap as a crisp single-page A4-proportioned PDF into `Documents/SahlCamera/`
     * via MediaStore (zero storage permissions needed on Android 11+).
     */
    fun exportBitmapAsPdf(context: Context, bitmap: Bitmap): Uri? {
        val now = Date()
        val filename = buildPdfFilename(now)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOCUMENTS}/SahlCamera")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val cr = context.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Files.getContentUri("external")
        }
        val uri = cr.insert(collection, values) ?: return null

        val pdf = PdfDocument()
        return try {
            // Fit bitmap cleanly onto A4 page (150 DPI equivalent: 1240 x 1754) matching orientation
            val landscape = bitmap.width > bitmap.height
            val pageW = if (landscape) 1754 else 1240
            val pageH = if (landscape) 1240 else 1754
            val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, 1).create()
            val page = pdf.startPage(pageInfo)

            val margin = 36
            val availW = (pageW - margin * 2).toFloat()
            val availH = (pageH - margin * 2).toFloat()
            val scale = minOf(availW / bitmap.width.toFloat(), availH / bitmap.height.toFloat())
            val drawW = (bitmap.width * scale).toInt()
            val drawH = (bitmap.height * scale).toInt()
            val left = (pageW - drawW) / 2
            val top = (pageH - drawH) / 2

            page.canvas.drawColor(android.graphics.Color.WHITE)
            page.canvas.drawBitmap(
                bitmap,
                null,
                Rect(left, top, left + drawW, top + drawH),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            )
            pdf.finishPage(page)

            cr.openOutputStream(uri)?.use { os ->
                pdf.writeTo(os)
            } ?: throw IllegalStateException("Could not open PDF output stream")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
            uri
        } catch (_: Exception) {
            try { cr.delete(uri, null, null) } catch (_: Exception) { }
            null
        } finally {
            pdf.close()
        }
    }

    /**
     * Convenience helper to export an already-saved image [Uri] directly as a PDF.
     */
    fun exportImageUriAsPdf(context: Context, imageUri: Uri): Uri? {
        val resolver = context.contentResolver
        val bytes = try {
            resolver.openInputStream(imageUri)?.use { it.readBytes() }
        } catch (_: Exception) {
            null
        } ?: return null
        val rotation = try {
            val exif = androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(bytes))
            when (exif.getAttributeInt(
                androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
            )) {
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) {
            0
        }
        val bmp = decodeForScan(bytes, rotation, mirrorHorizontal = false, maxDimension = 2048) ?: return null
        return try {
            exportBitmapAsPdf(context, bmp)
        } finally {
            bmp.recycle()
        }
    }
}
