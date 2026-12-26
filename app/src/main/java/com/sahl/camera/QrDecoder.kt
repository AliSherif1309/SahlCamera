package com.sahl.camera

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

class QrDecoder(
    private val onQrDetected: (String) -> Unit,
    private val onFrameMetrics: ((meanLuma: Float, histogram: IntArray?) -> Unit)? = null,
    private val onVisionOverlay: ((VisionOverlayData) -> Unit)? = null
) : ImageAnalysis.Analyzer {

    @Volatile
    var computeHistogram: Boolean = false

    @Volatile
    var computePeaking: Boolean = false

    @Volatile
    var computeZebras: Boolean = false

    @Volatile
    var isFrontCamera: Boolean = false

    @Volatile
    var paused: Boolean = false

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.AZTEC,
                    BarcodeFormat.DATA_MATRIX,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.CODE_128
                )
            )
        )
    }

    private var lastScanMs = 0L
    private var yBuffer = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        val wantVision = computePeaking || computeZebras
        val minInterval = if (wantVision) 110L else 300L
        if (paused || now - lastScanMs < minInterval) {
            image.close()
            return
        }
        lastScanMs = now

        val rowStride: Int
        val w: Int
        val h: Int
        val rotation: Int
        val remaining: Int
        try {
            val plane = image.planes[0]
            val buf = plane.buffer
            rowStride = plane.rowStride
            w = image.width
            h = image.height
            rotation = image.imageInfo.rotationDegrees
            val needed = rowStride * h
            if (yBuffer.size < needed) {
                yBuffer = ByteArray(needed)
            }
            remaining = buf.remaining().coerceAtMost(needed)
            buf.get(yBuffer, 0, remaining)
        } catch (_: Exception) {
            return
        } finally {
            image.close()
        }

        try {
            if (onFrameMetrics != null && remaining > 0) {
                val wantHist = computeHistogram
                val hist = if (wantHist) IntArray(64) else null
                var sum = 0L
                var count = 0
                val stepY = (h / 48).coerceAtLeast(1)
                val stepX = (w / 64).coerceAtLeast(1)
                var py = 0
                while (py < h) {
                    val rowOff = py * rowStride
                    var px = 0
                    while (px < w && rowOff + px < remaining) {
                        val yVal = yBuffer[rowOff + px].toInt() and 0xFF
                        sum += yVal
                        count++
                        if (hist != null) hist[(yVal ushr 2).coerceIn(0, 63)]++
                        px += stepX
                    }
                    py += stepY
                }
                val mean = if (count > 0) sum.toFloat() / count else 128f
                onFrameMetrics.invoke(mean, hist)
            }

            if (wantVision && onVisionOverlay != null && remaining > 0 && w >= 8 && h >= 8) {
                val overlay = computeVisionMaps(
                    yBuf = yBuffer,
                    rowStride = rowStride,
                    width = w,
                    height = h,
                    remaining = remaining,
                    rotationDegrees = rotation,
                    mirrorHorizontal = isFrontCamera,
                    enablePeaking = computePeaking,
                    enableZebras = computeZebras
                )
                onVisionOverlay.invoke(overlay)
            }

            val source = PlanarYUVLuminanceSource(
                yBuffer, rowStride, h, 0, 0, w, h, false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = reader.decodeWithState(bitmap)
            val text = result?.text?.trim()
            if (!text.isNullOrEmpty()) {
                onQrDetected(text)
            }
        } catch (_: Exception) {
            // NotFoundException on frames without QR codes is expected
        } finally {
            reader.reset()
        }
    }

    companion object {
        const val ZEBRA_LUMA_THRESHOLD = 246
        const val PEAKING_GRADIENT_THRESHOLD = 72

        /**
         * Pure JVM-testable Focus Peaking + Overexposure Zebra detector on a YUV luminance plane.
         * Downsamples onto a portrait-oriented 40x54 grid (rotated according to [rotationDegrees]).
         */
        fun computeVisionMaps(
            yBuf: ByteArray,
            rowStride: Int,
            width: Int,
            height: Int,
            remaining: Int,
            rotationDegrees: Int,
            mirrorHorizontal: Boolean,
            enablePeaking: Boolean,
            enableZebras: Boolean,
            gridW: Int = 36,
            gridH: Int = 48
        ): VisionOverlayData {
            val cellCount = gridW * gridH
            val lumaGrid = IntArray(cellCount)
            val zebraMask = if (enableZebras) ByteArray(cellCount) else null

            for (gy in 0 until gridH) {
                val vy = (gy + 0.5f) / gridH.toFloat()
                for (gx in 0 until gridW) {
                    val vxRaw = (gx + 0.5f) / gridW.toFloat()
                    val vx = if (mirrorHorizontal) 1f - vxRaw else vxRaw
                    // Map portrait viewfinder (vx, vy) back into sensor coordinates (sx, sy)
                    val sxFrac: Float
                    val syFrac: Float
                    when ((rotationDegrees % 360 + 360) % 360) {
                        90 -> {
                            sxFrac = vy
                            syFrac = 1f - vx
                        }
                        180 -> {
                            sxFrac = 1f - vx
                            syFrac = 1f - vy
                        }
                        270 -> {
                            sxFrac = 1f - vy
                            syFrac = vx
                        }
                        else -> {
                            sxFrac = vx
                            syFrac = vy
                        }
                    }
                    val px = (sxFrac * width).toInt().coerceIn(0, width - 1)
                    val py = (syFrac * height).toInt().coerceIn(0, height - 1)
                    val off = py * rowStride + px
                    val lum = if (off in 0 until remaining) (yBuf[off].toInt() and 0xFF) else 0
                    val idx = gy * gridW + gx
                    lumaGrid[idx] = lum
                    if (zebraMask != null && lum >= ZEBRA_LUMA_THRESHOLD) {
                        zebraMask[idx] = 1
                    }
                }
            }

            val peakingMask = if (enablePeaking) {
                val mask = ByteArray(cellCount)
                for (gy in 1 until gridH - 1) {
                    val row = gy * gridW
                    for (gx in 1 until gridW - 1) {
                        val c = row + gx
                        val gxGrad = kotlin.math.abs(lumaGrid[c + 1] - lumaGrid[c - 1])
                        val gyGrad = kotlin.math.abs(lumaGrid[c + gridW] - lumaGrid[c - gridW])
                        if (gxGrad + gyGrad >= PEAKING_GRADIENT_THRESHOLD) {
                            mask[c] = 1
                        }
                    }
                }
                mask
            } else {
                null
            }

            return VisionOverlayData(
                gridW = gridW,
                gridH = gridH,
                peakingMask = peakingMask,
                zebraMask = zebraMask
            )
        }
        enum class QrType { URL, WIFI, TEL, MAILTO, SMS, GEO, CONTACT, TEXT }

        data class QrContact(
            val name: String? = null,
            val phone: String? = null,
            val email: String? = null,
            val org: String? = null,
            val address: String? = null,
            val note: String? = null
        )

        data class QrParsed(
            val type: QrType,
            val raw: String,
            val summary: String,
            val wifiSsid: String? = null,
            val wifiPassword: String? = null,
            val wifiSecurity: String? = null,
            val wifiHidden: Boolean = false,
            val contact: QrContact? = null
        )

        fun isUrl(raw: String): Boolean {
            val t = raw.trim().lowercase()
            return t.startsWith("http://") || t.startsWith("https://")
        }

        fun parseQrSummary(raw: String): String = parse(raw).summary

        fun parse(raw: String): QrParsed {
            val trimmed = raw.trim()
            val lower = trimmed.lowercase()
            return when {
                lower.startsWith("http://") || lower.startsWith("https://") -> {
                    val short = if (trimmed.length > 42) trimmed.take(40) + "…" else trimmed
                    QrParsed(QrType.URL, trimmed, short)
                }
                lower.startsWith("wifi:") -> {
                    val ssid = Regex("S:([^;]+)").find(trimmed)?.groupValues?.getOrNull(1)
                    val pass = Regex("P:([^;]+)").find(trimmed)?.groupValues?.getOrNull(1)
                    val sec = Regex("T:([^;]+)").find(trimmed)?.groupValues?.getOrNull(1)
                    val hidden = Regex("H:([^;]+)").find(trimmed)?.groupValues?.getOrNull(1)
                        ?.equals("true", ignoreCase = true) == true
                    val summary = if (!ssid.isNullOrBlank()) "Wi-Fi: $ssid" else "Wi-Fi"
                    QrParsed(
                        QrType.WIFI,
                        trimmed,
                        summary,
                        wifiSsid = ssid,
                        wifiPassword = pass,
                        wifiSecurity = sec,
                        wifiHidden = hidden
                    )
                }
                lower.startsWith("begin:vcard") -> {
                    val contact = parseVCard(trimmed)
                    val label = contact.name ?: contact.phone ?: contact.email ?: "Contact"
                    QrParsed(QrType.CONTACT, trimmed, "Contact: $label", contact = contact)
                }
                lower.startsWith("mecard:") -> {
                    val contact = parseMeCard(trimmed)
                    val label = contact.name ?: contact.phone ?: contact.email ?: "Contact"
                    QrParsed(QrType.CONTACT, trimmed, "Contact: $label", contact = contact)
                }
                lower.startsWith("tel:") -> {
                    QrParsed(QrType.TEL, trimmed, trimmed.removePrefix("tel:").removePrefix("TEL:"))
                }
                lower.startsWith("mailto:") -> {
                    QrParsed(QrType.MAILTO, trimmed, trimmed.substringAfter(":").substringBefore("?"))
                }
                lower.startsWith("smsto:") || lower.startsWith("sms:") -> {
                    QrParsed(QrType.SMS, trimmed, trimmed.substringAfter(":").substringBefore(":"))
                }
                lower.startsWith("geo:") -> {
                    QrParsed(QrType.GEO, trimmed, trimmed.substringAfter(":").substringBefore("?"))
                }
                else -> {
                    val short = if (trimmed.length > 42) trimmed.take(40) + "…" else trimmed
                    QrParsed(QrType.TEXT, trimmed, short)
                }
            }
        }

        private fun parseVCard(raw: String): QrContact {
            var fn: String? = null
            var n: String? = null
            var tel: String? = null
            var email: String? = null
            var org: String? = null
            var adr: String? = null
            var note: String? = null
            val lines = raw.replace("\r\n", "\n").replace("\r", "\n").split('\n')
            for (line in lines) {
                val colonIdx = line.indexOf(':')
                if (colonIdx <= 0) continue
                val key = line.substring(0, colonIdx).uppercase().substringBefore(';')
                val value = line.substring(colonIdx + 1).trim()
                if (value.isEmpty()) continue
                when (key) {
                    "FN" -> if (fn == null) fn = value
                    "N" -> if (n == null) {
                        val parts = value.split(';').map { it.trim() }.filter { it.isNotEmpty() }
                        n = if (parts.size >= 2) "${parts[1]} ${parts[0]}" else parts.firstOrNull()
                    }
                    "TEL" -> if (tel == null) tel = value
                    "EMAIL" -> if (email == null) email = value
                    "ORG" -> if (org == null) org = value.replace(';', ' ').trim()
                    "ADR" -> if (adr == null) adr = value.split(';').filter { it.isNotBlank() }.joinToString(", ")
                    "NOTE" -> if (note == null) note = value
                }
            }
            return QrContact(name = fn ?: n, phone = tel, email = email, org = org, address = adr, note = note)
        }

        private fun parseMeCard(raw: String): QrContact {
            val body = raw.substringAfter(':', "")
            var name: String? = null
            var tel: String? = null
            var email: String? = null
            var org: String? = null
            var adr: String? = null
            var note: String? = null
            for (part in body.split(';')) {
                val idx = part.indexOf(':')
                if (idx <= 0) continue
                val key = part.substring(0, idx).uppercase()
                val value = part.substring(idx + 1).trim()
                if (value.isEmpty()) continue
                when (key) {
                    "N" -> if (name == null) name = value.replace(',', ' ').trim()
                    "TEL" -> if (tel == null) tel = value
                    "EMAIL" -> if (email == null) email = value
                    "ORG" -> if (org == null) org = value
                    "ADR" -> if (adr == null) adr = value
                    "NOTE" -> if (note == null) note = value
                }
            }
            return QrContact(name = name, phone = tel, email = email, org = org, address = adr, note = note)
        }
    }
}
