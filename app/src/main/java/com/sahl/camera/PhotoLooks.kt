package com.sahl.camera

import android.graphics.ColorMatrix

/**
 * Curated, studio-calibrated color profiles ("Sahl Film Looks").
 * Each look provides a 4x5 [ColorMatrix] used both for GPU-accelerated live viewfinder
 * preview and single-pass pixel baking during capture so preview and saved photo match.
 */
enum class PhotoLook(
    val id: Int,
    val labelEn: String,
    val labelAr: String,
    val swatchColor: Int
) {
    NATURAL(0, "Natural", "طبيعي", 0xFF94A3B8.toInt()),
    VIVID(1, "Vivid", "حيوي", 0xFF10B981.toInt()),
    WARM_GOLD(2, "Gold", "ذهبي", 0xFFD4AF37.toInt()),
    EMERALD_FILM(3, "Emerald", "زمردي", 0xFF0B5D4B.toInt()),
    NOIR_BW(4, "Noir", "أبيض وأسود", 0xFF475569.toInt()),
    MATTE_SOFT(5, "Matte", "ناعم", 0xFFA89F91.toInt()),
    CRISP_DOC(6, "Crisp", "واضح", 0xFFE2E8F0.toInt());

    fun label(isArabic: Boolean): String = if (isArabic) labelAr else labelEn

    companion object {
        fun fromId(id: Int): PhotoLook = entries.firstOrNull { it.id == id } ?: NATURAL

        /**
         * Returns a 20-float 4x5 ColorMatrix array (row-major: R, G, B, A rows).
         * Pure JVM-safe (does not instantiate Android [ColorMatrix]) so it can be unit-tested
         * and executed directly in pixel loops.
         */
        fun matrixValues(look: PhotoLook): FloatArray = when (look) {
            NATURAL -> floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
            VIVID -> {
                // +22% saturation + gentle 1.06 contrast punch
                val sat = saturationMatrix(1.22f)
                multiply(contrastMatrix(1.06f, -5f), sat)
            }
            WARM_GOLD -> {
                // Golden-hour warmth: gentle warm shift in R/G, subtle golden highlights, slight saturation boost
                val sat = saturationMatrix(1.10f)
                val warm = floatArrayOf(
                    1.08f, 0.02f, 0f, 0f, 6f,
                    0f, 1.02f, 0f, 0f, 2f,
                    0f, 0f, 0.90f, 0f, -6f,
                    0f, 0f, 0f, 1f, 0f
                )
                multiply(warm, sat)
            }
            EMERALD_FILM -> {
                // Cinematic emerald-shadow film look: cool-teal shadows, balanced warm skin midtones
                val sat = saturationMatrix(0.96f)
                val tint = floatArrayOf(
                    0.98f, 0.01f, 0f, 0f, -4f,
                    0.01f, 1.05f, 0.01f, 0f, 4f,
                    0f, 0.02f, 1.02f, 0f, 2f,
                    0f, 0f, 0f, 1f, 0f
                )
                multiply(contrastMatrix(1.08f, -4f), multiply(tint, sat))
            }
            NOIR_BW -> {
                // Rich silver-gelatin monochrome with deep blacks and crisp midtone separation
                val lumR = 0.30f
                val lumG = 0.59f
                val lumB = 0.11f
                val bw = floatArrayOf(
                    lumR, lumG, lumB, 0f, 0f,
                    lumR, lumG, lumB, 0f, 0f,
                    lumR, lumG, lumB, 0f, 0f,
                    0f, 0f, 0f, 1f, 0f
                )
                multiply(contrastMatrix(1.24f, -24f), bw)
            }
            MATTE_SOFT -> {
                // Editorial lifted-black film matte
                val sat = saturationMatrix(0.86f)
                val matte = floatArrayOf(
                    0.92f, 0.02f, 0f, 0f, 16f,
                    0f, 0.92f, 0.01f, 0f, 15f,
                    0f, 0.01f, 0.90f, 0f, 18f,
                    0f, 0f, 0f, 1f, 0f
                )
                multiply(matte, sat)
            }
            CRISP_DOC -> {
                // High-clarity document/whiteboard contrast with subtle desaturation
                val sat = saturationMatrix(0.75f)
                multiply(contrastMatrix(1.28f, -22f), sat)
            }
        }

        fun toColorMatrix(look: PhotoLook): ColorMatrix = ColorMatrix(matrixValues(look))

        /**
         * Applies a [PhotoLook] in-place to an ARGB pixel buffer using fixed-point integer math
         * for speed on large full-resolution captures.
         */
        fun applyLookInPlace(pixels: IntArray, look: PhotoLook, startIdx: Int = 0, endIdx: Int = pixels.size) {
            if (look == NATURAL) return
            val m = matrixValues(look)
            // Fixed-point 10-bit fractional scale (1024)
            val m0 = (m[0] * 1024f).toInt(); val m1 = (m[1] * 1024f).toInt(); val m2 = (m[2] * 1024f).toInt(); val m4 = (m[4] * 1024f).toInt()
            val m5 = (m[5] * 1024f).toInt(); val m6 = (m[6] * 1024f).toInt(); val m7 = (m[7] * 1024f).toInt(); val m9 = (m[9] * 1024f).toInt()
            val m10 = (m[10] * 1024f).toInt(); val m11 = (m[11] * 1024f).toInt(); val m12 = (m[12] * 1024f).toInt(); val m14 = (m[14] * 1024f).toInt()

            val from = startIdx.coerceAtLeast(0)
            val to = endIdx.coerceAtMost(pixels.size)
            for (i in from until to) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF

                val nr = ((m0 * r + m1 * g + m2 * b + m4) shr 10).coerceIn(0, 255)
                val ng = ((m5 * r + m6 * g + m7 * b + m9) shr 10).coerceIn(0, 255)
                val nb = ((m10 * r + m11 * g + m12 * b + m14) shr 10).coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }

        private fun saturationMatrix(s: Float): FloatArray {
            val inv = 1f - s
            val r = 0.213f * inv
            val g = 0.715f * inv
            val b = 0.072f * inv
            return floatArrayOf(
                r + s, g, b, 0f, 0f,
                r, g + s, b, 0f, 0f,
                r, g, b + s, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        }

        private fun contrastMatrix(scale: Float, extraBias: Float = 0f): FloatArray {
            val t = (-0.5f * scale + 0.5f) * 255f + extraBias
            return floatArrayOf(
                scale, 0f, 0f, 0f, t,
                0f, scale, 0f, 0f, t,
                0f, 0f, scale, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        }

        private fun multiply(a: FloatArray, b: FloatArray): FloatArray {
            val out = FloatArray(20)
            for (row in 0 until 4) {
                val r = row * 5
                for (col in 0 until 4) {
                    out[r + col] =
                        a[r] * b[col] +
                        a[r + 1] * b[5 + col] +
                        a[r + 2] * b[10 + col] +
                        a[r + 3] * b[15 + col]
                }
                out[r + 4] =
                    a[r] * b[4] +
                    a[r + 1] * b[9] +
                    a[r + 2] * b[14] +
                    a[r + 3] * b[19] +
                    a[r + 4]
            }
            return out
        }
    }
}
