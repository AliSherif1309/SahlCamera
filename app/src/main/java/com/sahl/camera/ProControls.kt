package com.sahl.camera

import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.RggbChannelVector
import android.util.Range
import kotlin.math.ln
import kotlin.math.pow

enum class WbPreset(val label: String, val awbMode: Int) {
    AUTO("Auto", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    DAYLIGHT("Daylight", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("Cloudy", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    TUNGSTEN("Tungsten", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("Fluorescent", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT),
    SHADE("Shade", CameraMetadata.CONTROL_AWB_MODE_SHADE),
    KELVIN("Kelvin", CameraMetadata.CONTROL_AWB_MODE_OFF)
}

data class ProCapabilities(
    val supportsIso: Boolean = false,
    val isoRange: Range<Int>? = null,
    val supportsShutter: Boolean = false,
    val shutterRangeNs: Range<Long>? = null,
    val supportsManualFocus: Boolean = false,
    val minFocusDistance: Float = 0f,
    val supportsWhiteBalance: Boolean = false,
    val supportsRaw: Boolean = false
) {
    val hasAnyManual: Boolean
        get() = supportsIso || supportsShutter || supportsManualFocus || supportsWhiteBalance || supportsRaw
}

data class ProState(
    val enabled: Boolean = false,
    val iso: Int? = null,
    val shutterNs: Long? = null,
    val focusDistance: Float? = null,
    val wbPreset: WbPreset = WbPreset.AUTO,
    val wbKelvin: Int = 5500,
    val showHistogram: Boolean = false,
    val showPeaking: Boolean = false,
    val showZebras: Boolean = false,
    val captureRaw: Boolean = false
)

data class LiveTelemetry(
    val iso: Int? = null,
    val shutterNs: Long? = null,
    val aperture: Float? = null
) {
    fun formatCompact(): String {
        val parts = mutableListOf<String>()
        iso?.let { parts.add("ISO $it") }
        shutterNs?.let { if (it > 0L) parts.add(ProMath.formatShutterNs(it)) }
        aperture?.let { if (it > 0f) parts.add(String.format(java.util.Locale.US, "f/%.1f", it)) }
        return parts.joinToString("  ·  ")
    }
}

object ProMath {
    /**
     * Converts color temperature in Kelvin (2000K..10000K) to normalized RGB gains [R, G, B]
     * suitable for Camera2 COLOR_CORRECTION_GAINS.
     */
    fun kelvinToRgbMultipliers(kelvin: Int): FloatArray {
        val temp = (kelvin.coerceIn(2000, 10000)) / 100.0
        val r: Double
        val g: Double
        val b: Double
        if (temp <= 66.0) {
            r = 255.0
            g = (99.4708025861 * ln(temp) - 161.1195681661).coerceIn(0.0, 255.0)
            b = if (temp <= 19.0) 0.0 else (138.5177312231 * ln(temp - 10.0) - 305.0447927307).coerceIn(0.0, 255.0)
        } else {
            r = (329.698727446 * (temp - 60.0).pow(-0.1332047592)).coerceIn(0.0, 255.0)
            g = (288.1221695283 * (temp - 60.0).pow(-0.0755148492)).coerceIn(0.0, 255.0)
            b = 255.0
        }
        val rGain = (255.0 / r.coerceAtLeast(1.0)).toFloat().coerceIn(0.5f, 4.0f)
        val gGain = (255.0 / g.coerceAtLeast(1.0)).toFloat().coerceIn(0.5f, 4.0f)
        val bGain = (255.0 / b.coerceAtLeast(1.0)).toFloat().coerceIn(0.5f, 4.0f)
        val minGain = minOf(rGain, gGain, bGain)
        return floatArrayOf(rGain / minGain, gGain / minGain, bGain / minGain)
    }

    fun kelvinToRggb(kelvin: Int): RggbChannelVector {
        val rgb = kelvinToRgbMultipliers(kelvin)
        return RggbChannelVector(rgb[0], rgb[1], rgb[1], rgb[2])
    }

    fun formatShutterNs(ns: Long): String {
        if (ns <= 0L) return "Auto"
        val sec = ns / 1_000_000_000.0
        return if (sec >= 0.4) {
            String.format(java.util.Locale.US, "%.1fs", sec)
        } else {
            val denom = (1_000_000_000.0 / ns).toInt().coerceAtLeast(1)
            "1/${denom}s"
        }
    }

    fun shutterNsToSliderProgress(shutterNs: Long, minNs: Long, maxNs: Long, maxProgress: Int = 100): Int {
        val lo = minNs.coerceAtLeast(1L).toDouble()
        val hi = maxNs.coerceAtLeast(lo.toLong() + 1L).toDouble()
        val cur = shutterNs.toDouble().coerceIn(lo, hi)
        val frac = ln(cur / lo) / ln(hi / lo)
        return (frac * maxProgress).toInt().coerceIn(0, maxProgress)
    }

    fun sliderProgressToShutterNs(progress: Int, minNs: Long, maxNs: Long, maxProgress: Int = 100): Long {
        val lo = minNs.coerceAtLeast(1L).toDouble()
        val hi = maxNs.coerceAtLeast(lo.toLong() + 1L).toDouble()
        val ratio = progress.coerceIn(0, maxProgress).toDouble() / maxProgress.coerceAtLeast(1).toDouble()
        return (lo * (hi / lo).pow(ratio)).toLong().coerceIn(lo.toLong(), hi.toLong())
    }

    /**
     * Computes Laplacian-based sharpness score for ARGB pixels (higher = sharper).
     */
    fun computeSharpness(pixels: IntArray, width: Int, height: Int): Float {
        if (width < 3 || height < 3 || pixels.size < width * height) return 0f
        var sumSq = 0.0
        var count = 0
        val step = if (width * height > 40_000) 2 else 1
        var y = 1
        while (y < height - 1) {
            val row = y * width
            var x = 1
            while (x < width - 1) {
                val i = row + x
                val c = luma(pixels[i])
                val up = luma(pixels[i - width])
                val dn = luma(pixels[i + width])
                val lf = luma(pixels[i - 1])
                val rt = luma(pixels[i + 1])
                val lap = 4 * c - up - dn - lf - rt
                sumSq += lap * lap.toDouble()
                count++
                x += step
            }
            y += step
        }
        return if (count > 0) (sumSq / count).toFloat() else 0f
    }

    private fun luma(c: Int): Int {
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        return (77 * r + 150 * g + 29 * b) ushr 8
    }
}
