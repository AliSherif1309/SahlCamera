package com.sahl.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class CameraUpgradesTest {

    @Test
    fun photoLooksMatricesAndPixelGradingWorkAccurately() {
        assertEquals(PhotoLook.NATURAL, PhotoLook.fromId(0))
        assertEquals(PhotoLook.NOIR_BW, PhotoLook.fromId(4))
        assertEquals(PhotoLook.NATURAL, PhotoLook.fromId(999))

        // Natural leaves pixels untouched
        val sample = intArrayOf(
            0xFFCC6633.toInt(),
            0xFF208040.toInt(),
            0xFF3366CC.toInt()
        )
        val naturalCopy = sample.copyOf()
        PhotoLook.applyLookInPlace(naturalCopy, PhotoLook.NATURAL)
        assertTrue(sample.contentEquals(naturalCopy))

        // Noir B&W produces grayscale pixels (R == G == B) with valid full alpha
        val noirCopy = sample.copyOf()
        PhotoLook.applyLookInPlace(noirCopy, PhotoLook.NOIR_BW)
        for (px in noirCopy) {
            val a = (px ushr 24) and 0xFF
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            assertEquals(0xFF, a)
            assertEquals(r, g)
            assertEquals(g, b)
        }

        // Warm Gold shifts neutral gray warmer (R > B)
        val gray = intArrayOf(0xFF808080.toInt())
        PhotoLook.applyLookInPlace(gray, PhotoLook.WARM_GOLD)
        val r = (gray[0] ushr 16) and 0xFF
        val b = gray[0] and 0xFF
        assertTrue("Expected Warm Gold R ($r) > B ($b)", r > b)

        // Matte Soft lifts pure black above 0
        val black = intArrayOf(0xFF000000.toInt())
        PhotoLook.applyLookInPlace(black, PhotoLook.MATTE_SOFT)
        val liftedR = (black[0] ushr 16) and 0xFF
        assertTrue("Expected Matte Soft to lift black, got $liftedR", liftedR >= 10)
    }

    @Test
    fun documentScannerNormalizesShadowedPaperAndPreservesInk() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Left half shadowed paper (120,120,115), right half bright paper (225,225,220)
            val isInk = (x in 12..18 && y in 20..40) || (x in 44..50 && y in 20..40)
            if (isInk) {
                0xFF181818.toInt()
            } else if (x < 32) {
                0xFF787873.toInt()
            } else {
                0xFFE1E1DC.toInt()
            }
        }

        val bw = pixels.copyOf()
        DocumentScanner.enhanceDocumentPixels(bw, w, h, DocumentFinish.CRISP_BW)
        // Shadowed paper pixel becomes bright white
        val shadowedPaper = bw[5 * w + 5] and 0xFF
        assertTrue("Expected shadowed paper to normalize near white, got $shadowedPaper", shadowedPaper >= 230)
        // Ink pixel remains dark
        val inkPixel = bw[30 * w + 15] and 0xFF
        assertTrue("Expected ink to remain dark, got $inkPixel", inkPixel <= 60)

        // Clean Paper color also brightens shadowed paper
        val clean = pixels.copyOf()
        DocumentScanner.enhanceDocumentPixels(clean, w, h, DocumentFinish.CLEAN_COLOR)
        val cleanShadowPaper = (clean[5 * w + 5] ushr 16) and 0xFF
        assertTrue("Expected Clean Paper to lift shadow, got $cleanShadowPaper", cleanShadowPaper >= 220)

        // Original is a no-op
        val orig = pixels.copyOf()
        DocumentScanner.enhanceDocumentPixels(orig, w, h, DocumentFinish.ORIGINAL)
        assertTrue(pixels.contentEquals(orig))

        // PDF filename format
        val pdfName = DocumentScanner.buildPdfFilename(Date(1700000000000L))
        assertTrue(pdfName.startsWith("DOC_"))
        assertTrue(pdfName.endsWith(".pdf"))
    }

    @Test
    fun horizonLevelMathDetectsPortraitLandscapeAndOverheadFlatLay() {
        // Upright portrait perfectly level
        val upright = LevelMath.computeReading(0f, 9.81f, 0f)
        assertFalse(upright.isOverhead)
        assertTrue(upright.isLevel)
        assertEquals(0f, upright.rollDeg, 0.1f)

        // Tilted 10 degrees in portrait
        val tilted = LevelMath.computeReading(1.70f, 9.66f, 0f)
        assertFalse(tilted.isOverhead)
        assertFalse(tilted.isLevel)
        assertTrue("Expected ~10 deg tilt, got ${tilted.rollDeg}", tilted.rollDeg in 8.5f..11.5f)

        // Landscape perfectly level (gravity along +X)
        val landscape = LevelMath.computeReading(9.81f, 0f, 0f)
        assertFalse(landscape.isOverhead)
        assertTrue(landscape.isLevel)

        // Overhead flat-lay pointing straight down
        val flatDown = LevelMath.computeReading(0f, 0f, 9.81f)
        assertTrue(flatDown.isOverhead)
        assertTrue(flatDown.isOverheadLevel)
        assertTrue(flatDown.isLevel)

        // Overhead tilted off flat
        val tiltedDown = LevelMath.computeReading(2.5f, 0f, 9.48f)
        assertTrue(tiltedDown.isOverhead)
        assertFalse(tiltedDown.isOverheadLevel)
    }

    @Test
    fun zoomRulerMathMapsLogarithmicallyAndFormatsCleanly() {
        val stops = ZoomRulerMath.buildStops(0.6f, 8f)
        assertEquals(listOf("0.6×", "1×", "2×", "3×", "5×"), stops.map { it.label })

        val midZoom = ZoomRulerMath.fractionToZoom(0.5f, 1f, 4f)
        assertEquals(2f, midZoom, 0.01f)
        assertEquals(0.5f, ZoomRulerMath.zoomToFraction(2f, 1f, 4f), 0.01f)

        assertEquals("1×", ZoomRulerMath.formatZoomLabel(1.0f))
        assertEquals("2.4×", ZoomRulerMath.formatZoomLabel(2.4f))
        assertEquals("10×", ZoomRulerMath.formatZoomLabel(10.0f))
        assertEquals(2, ZoomRulerMath.nearestStopIndex(2.1f, stops))
    }

    @Test
    fun proShutterSliderRoundTripsAndTelemetryFormats() {
        val minNs = 100_000L
        val maxNs = 2_000_000_000L
        val targetNs = 10_000_000L // 1/100s
        val progress = ProMath.shutterNsToSliderProgress(targetNs, minNs, maxNs, 100)
        val roundTripped = ProMath.sliderProgressToShutterNs(progress, minNs, maxNs, 100)
        // Within ~15% given 100 discrete steps over 4.3 orders of magnitude
        assertTrue("Round trip $roundTripped too far from $targetNs", roundTripped in 8_000_000L..12_500_000L)

        val telemetry = LiveTelemetry(iso = 200, shutterNs = 10_000_000L, aperture = 1.8f)
        assertEquals("ISO 200  ·  1/100s  ·  f/1.8", telemetry.formatCompact())
    }

    @Test
    fun visionOverlayDetectsEdgesForPeakingAndOverexposureForZebras() {
        val w = 72
        val h = 96
        val yBuf = ByteArray(w * h)
        // Left half dark (20), right half clipped bright (252) -> sharp vertical edge + blown highlight half
        for (y in 0 until h) {
            for (x in 0 until w) {
                yBuf[y * w + x] = if (x >= w / 2) 252.toByte() else 20.toByte()
            }
        }
        val overlay = QrDecoder.computeVisionMaps(
            yBuf = yBuf,
            rowStride = w,
            width = w,
            height = h,
            remaining = yBuf.size,
            rotationDegrees = 0,
            mirrorHorizontal = false,
            enablePeaking = true,
            enableZebras = true,
            gridW = 18,
            gridH = 24
        )
        assertNotNull(overlay.peakingMask)
        assertNotNull(overlay.zebraMask)
        val peakHits = overlay.peakingMask!!.count { it.toInt() != 0 }
        val zebraHits = overlay.zebraMask!!.count { it.toInt() != 0 }
        assertTrue("Expected edge peaking hits, got $peakHits", peakHits > 10)
        assertTrue("Expected blown-highlight zebra hits, got $zebraHits", zebraHits > 100)
    }

    @Test
    fun newEnumsFallbackGracefully() {
        assertEquals(GridMode.DIAGONAL, GridMode.fromId(3))
        assertEquals(CameraMode.SCAN, CameraMode.fromId(0))
        assertEquals(CameraMode.INTERVAL, CameraMode.fromId(3))
        assertEquals(CameraMode.PHOTO, CameraMode.fromId(99))
        assertEquals(VolumeKeyAction.ZOOM, VolumeKeyAction.fromId(1))
        assertEquals(VolumeKeyAction.SHUTTER, VolumeKeyAction.fromId(-5))
        assertEquals(DocumentFinish.CRISP_BW, DocumentFinish.fromId(1))
        assertEquals(DocumentFinish.CLEAN_COLOR, DocumentFinish.fromId(99))
    }
}
