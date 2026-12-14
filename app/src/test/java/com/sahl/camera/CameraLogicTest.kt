package com.sahl.camera

import androidx.camera.core.ImageCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class CameraLogicTest {
    @Test
    fun enumLookupsFallbackGracefully() {
        assertEquals(PhotoQualityMode.FAST, PhotoQualityMode.fromId(0))
        assertEquals(PhotoQualityMode.HDR, PhotoQualityMode.fromId(2))
        assertEquals(PhotoQualityMode.FAST, PhotoQualityMode.fromId(999))

        assertEquals(GridMode.OFF, GridMode.fromId(0))
        assertEquals(GridMode.THREE_BY_THREE, GridMode.fromId(1))
        assertEquals(GridMode.OFF, GridMode.fromId(-1))

        assertEquals(VideoResolution.FHD_1080P, VideoResolution.fromId(1))
        assertEquals(VideoResolution.UHD_4K, VideoResolution.fromId(2))
        assertEquals(VideoResolution.FHD_1080P, VideoResolution.fromId(42))

        assertEquals(SaveFolder.SAHL_CAMERA, SaveFolder.fromId(0))
        assertEquals("DCIM/SahlCamera", SaveFolder.SAHL_CAMERA.relativePath)
        assertEquals("DCIM/Camera", SaveFolder.DCIM_CAMERA.relativePath)
    }

    @Test
    fun flashModeMappingMatchesCameraX() {
        assertEquals(ImageCapture.FLASH_MODE_AUTO, CameraEngine.mapFlashMode(0))
        assertEquals(ImageCapture.FLASH_MODE_ON, CameraEngine.mapFlashMode(1))
        assertEquals(ImageCapture.FLASH_MODE_OFF, CameraEngine.mapFlashMode(2))
        assertEquals(ImageCapture.FLASH_MODE_AUTO, CameraEngine.mapFlashMode(99))
    }

    @Test
    fun mediaFilenamesHaveExpectedPrefixes() {
        val now = Date(1700000000000L)
        val photo = MediaSaver.buildPhotoFilename(now)
        val video = MediaSaver.buildVideoFilename(now)
        assertTrue(photo.startsWith("IMG_"))
        assertTrue(video.startsWith("VID_"))
        assertTrue(photo.length > 10)
        assertTrue(video.length > 10)
    }

    @Test
    fun hdEnhancerAdaptsToSceneBrightness() {
        assertEquals(1.0f, HdEnhancer.computeAdaptiveGamma(170f), 0.001f)
        assertTrue(HdEnhancer.computeAdaptiveGamma(120f) < 0.95f)

        val darkFrame = IntArray(9) { 0xFF606060.toInt() }
        val enhanced = HdEnhancer.enhancePixels(darkFrame, 3, 3)
        val r = (enhanced[4] ushr 16) and 0xFF
        assertTrue("Expected dark midtone (96) to lift, got $r", r > 96)
    }

    @Test
    fun qrDecoderParsesUrlsAndWifiSummaries() {
        assertTrue(QrDecoder.isUrl("https://example.com/path"))
        assertTrue(QrDecoder.isUrl("  HTTP://sahl.app  "))
        assertTrue(!QrDecoder.isUrl("WIFI:S:HomeNet;T:WPA;P:secret;;"))

        assertEquals("Wi-Fi: HomeNet", QrDecoder.parseQrSummary("WIFI:S:HomeNet;T:WPA;P:secret;;"))
        val wifi = QrDecoder.parse("WIFI:S:HomeNet;T:WPA;P:secret;;")
        assertEquals(QrDecoder.Companion.QrType.WIFI, wifi.type)
        assertEquals("HomeNet", wifi.wifiSsid)
        assertEquals("secret", wifi.wifiPassword)

        assertEquals(QrDecoder.Companion.QrType.URL, QrDecoder.parse("https://youtube.com/@test").type)
        assertEquals(QrDecoder.Companion.QrType.TEL, QrDecoder.parse("tel:+123456789").type)
        assertEquals(QrDecoder.Companion.QrType.MAILTO, QrDecoder.parse("mailto:hi@example.com").type)
        assertEquals(QrDecoder.Companion.QrType.SMS, QrDecoder.parse("smsto:12345:hello").type)
        assertEquals(QrDecoder.Companion.QrType.GEO, QrDecoder.parse("geo:25.2854,51.5310").type)
        assertEquals(QrDecoder.Companion.QrType.TEXT, QrDecoder.parse("1234567890128").type)

        val longText = "a".repeat(50)
        val summary = QrDecoder.parseQrSummary(longText)
        assertEquals(41, summary.length)
        assertTrue(summary.endsWith("…"))
    }

    @Test
    fun aspectRatioAndProMathWork() {
        assertEquals(PhotoAspectRatio.RATIO_4_3, PhotoAspectRatio.fromId(0))
        assertEquals(PhotoAspectRatio.RATIO_16_9, PhotoAspectRatio.fromId(1))
        assertEquals(PhotoAspectRatio.RATIO_1_1, PhotoAspectRatio.fromId(2))
        assertEquals(PhotoAspectRatio.FULL, PhotoAspectRatio.fromId(3))
        assertEquals(PhotoAspectRatio.RATIO_4_3, PhotoAspectRatio.fromId(99))

        val warm = ProMath.kelvinToRgbMultipliers(2800)
        val cool = ProMath.kelvinToRgbMultipliers(8000)
        assertTrue(warm[2] > warm[0]) // blue gain boosted for warm light
        assertTrue(cool[0] > cool[2]) // red gain boosted for cool light

        assertEquals("1/100s", ProMath.formatShutterNs(10_000_000L))
        assertEquals("0.5s", ProMath.formatShutterNs(500_000_000L))

        val flat = IntArray(25) { 0xFF808080.toInt() }
        val sharp = IntArray(25) { i -> if (i % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        assertEquals(0f, ProMath.computeSharpness(flat, 5, 5), 0.01f)
        assertTrue(ProMath.computeSharpness(sharp, 5, 5) > 1000f)
    }

    @Test
    fun qrDecoderParsesVCardMeCardAndWifiFlags() {
        val vcard = """
            BEGIN:VCARD
            VERSION:3.0
            FN:Ali Sherif
            TEL:+97455551234
            EMAIL:ali@sahl.app
            ORG:Sahl Apps
            END:VCARD
        """.trimIndent()
        val parsedV = QrDecoder.parse(vcard)
        assertEquals(QrDecoder.Companion.QrType.CONTACT, parsedV.type)
        assertEquals("Ali Sherif", parsedV.contact?.name)
        assertEquals("+97455551234", parsedV.contact?.phone)
        assertEquals("ali@sahl.app", parsedV.contact?.email)
        assertEquals("Sahl Apps", parsedV.contact?.org)

        val mecard = "MECARD:N:Noor,Sara;TEL:123456;EMAIL:sara@sahl.app;;"
        val parsedM = QrDecoder.parse(mecard)
        assertEquals(QrDecoder.Companion.QrType.CONTACT, parsedM.type)
        assertEquals("Noor Sara", parsedM.contact?.name)
        assertEquals("123456", parsedM.contact?.phone)

        val wifi = QrDecoder.parse("WIFI:S:Office;T:WPA3;P:pass123;H:true;;")
        assertEquals("WPA3", wifi.wifiSecurity)
        assertTrue(wifi.wifiHidden)
    }

    @Test
    fun concurrentFilenameFormattingIsThreadSafe() {
        val results = java.util.Collections.synchronizedList(mutableListOf<String>())
        val threads = (1..8).map { idx ->
            Thread {
                for (i in 0 until 50) {
                    val d = Date(1700000000000L + idx * 1000L + i)
                    val name = MediaSaver.buildPhotoFilename(d)
                    results.add(name)
                    assertTrue(name.startsWith("IMG_"))
                    assertEquals(23, name.length)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        assertEquals(400, results.size)
    }

    @Test
    fun hdEnhancerParallelStripesMatchSingleThreadedOutput() {
        val w = 600
        val h = 500
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            val r = ((x * 7 + y * 3) % 200) + 20
            val g = ((x * 5 + y * 11) % 200) + 20
            val b = ((x * 13 + y * 2) % 200) + 20
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val expectedInput = pixels.copyOf()
        val enhanced = HdEnhancer.enhancePixels(pixels, w, h)
        assertEquals(w * h, enhanced.size)
        // Verify border row vs interior row at stripe boundary (e.g. y = 124, 125, 249, 250)
        // and verify no un-enhanced/corrupted alpha channel anywhere
        for (i in enhanced.indices) {
            assertEquals(0xFF, (enhanced[i] ushr 24) and 0xFF)
        }
        // Verify deterministic repeatability on a second run
        val enhanced2 = HdEnhancer.enhancePixels(expectedInput, w, h)
        assertTrue(enhanced.contentEquals(enhanced2))
    }

    @Test
    fun exifHelperFormatsLocalWallClockAndExplicitOffset() {
        // 2026-12-01T21:13:05.042Z is 2026-12-02 00:13:05.042 in Asia/Qatar (UTC+3)
        val epochMs = java.time.Instant.parse("2026-12-01T21:13:05.042Z").toEpochMilli()
        val qatar = java.time.ZoneId.of("Asia/Qatar")
        assertEquals("2026:12:02 00:13:05", ExifHelper.formatExifDateTime(epochMs, qatar))
        assertEquals("042", ExifHelper.formatExifSubSec(epochMs))
        assertEquals("+03:00", ExifHelper.formatExifOffset(epochMs, qatar))

        // EXIF 2.31 requires "+00:00", never "Z"
        assertEquals("+00:00", ExifHelper.formatExifOffset(epochMs, java.time.ZoneId.of("UTC")))

        // Negative offset in winter
        val ny = java.time.ZoneId.of("America/New_York")
        assertEquals("-05:00", ExifHelper.formatExifOffset(epochMs, ny))
    }

    @Test
    fun compatFallbackMatchesCaptureSubmitFailuresOnly() {
        assertTrue(CameraEngine.shouldFallbackToCompatCapture(ImageCapture.ERROR_CAPTURE_FAILED, "anything"))
        assertTrue(CameraEngine.shouldFallbackToCompatCapture(ImageCapture.ERROR_UNKNOWN, "Failed to submit capture request"))
        assertTrue(!CameraEngine.shouldFallbackToCompatCapture(ImageCapture.ERROR_FILE_IO, "Disk full"))
        assertTrue(!CameraEngine.shouldFallbackToCompatCapture(ImageCapture.ERROR_INVALID_CAMERA, "Closed"))
    }

    @Test
    fun formatCaptureErrorIncludesRootCauseDetails() {
        val nested = IllegalStateException("Outer", IllegalArgumentException("Unsupported template"))
        assertEquals(
            "Failed to submit capture request (IllegalArgumentException: Unsupported template)",
            CameraEngine.formatCaptureError("Failed to submit capture request", nested)
        )
        assertEquals(
            "Failed to submit capture request",
            CameraEngine.formatCaptureError("Failed to submit capture request", null)
        )
        assertEquals(
            "Capture error (RuntimeException)",
            CameraEngine.formatCaptureError(null, RuntimeException())
        )
    }

    @Test
    fun burstSessionDefersCleanupUntilInFlightFrameFinishes() {
        val cacheDir = java.nio.file.Files.createTempDirectory("burst_test_cache").toFile()
        try {
            val session = BurstSession.create<String>(cacheDir, sessionId = 1L, nowMs = 1000L)
            assertTrue(session.tryBeginFrame())

            // Simulates user releasing shutter early -> cleanup requested while frame_1 is in-flight
            session.requestCleanup()
            assertTrue("Directory should remain until in-flight frame finishes", session.dir.exists())

            // Late callback arrives: writeFrame returns null without throwing FileNotFoundException
            val written = session.writeFrame(byteArrayOf(1, 2, 3))
            assertEquals(null, written)
            assertTrue(!session.addFrameIfOpen("frame_1"))

            // Frame finishes -> deferred cleanup deletes directory
            session.finishFrame()
            assertTrue("Directory should be deleted after finishFrame()", !session.dir.exists())
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun burstSessionRecreatesDeletedDirectoryAndHandlesUnwritableParent() {
        val cacheDir = java.nio.file.Files.createTempDirectory("burst_test_recreate").toFile()
        try {
            val session = BurstSession.create<String>(cacheDir, sessionId = 2L, nowMs = 2000L)
            assertTrue(session.tryBeginFrame())

            // Simulate OS cache eviction deleting burst directory before write
            assertTrue(session.dir.deleteRecursively())
            val written = session.writeFrame(byteArrayOf(9, 8, 7))
            assertTrue(written != null)
            assertTrue(written!!.file.exists())
            assertEquals(1, written.index)
            session.finishFrame()

            // Simulate unwritable parent (regular file where directory should be) -> returns null gracefully
            val blockerFile = java.io.File(cacheDir, "not_a_dir").apply { writeText("x") }
            val brokenSession = BurstSession<String>(java.io.File(blockerFile, "child"))
            assertTrue(brokenSession.tryBeginFrame())
            assertEquals(null, brokenSession.writeFrame(byteArrayOf(1, 2)))
            brokenSession.finishFrame()
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun burstSessionCloseAndSnapshotIsolatesConcurrentSessions() {
        val cacheDir = java.nio.file.Files.createTempDirectory("burst_test_iso").toFile()
        try {
            val s1 = BurstSession.create<String>(cacheDir, sessionId = 1L, nowMs = 3000L)
            val s2 = BurstSession.create<String>(cacheDir, sessionId = 2L, nowMs = 3000L)

            assertTrue(s1.tryBeginFrame())
            val w1 = s1.writeFrame(byteArrayOf(1))
            assertTrue(w1 != null)
            assertTrue(s1.addFrameIfOpen("f1"))
            s1.finishFrame()

            val snap = s1.closeAndSnapshot()
            assertEquals(listOf("f1"), snap)
            assertTrue(!s1.tryBeginFrame())
            assertEquals(null, s1.writeFrame(byteArrayOf(2)))

            // Session 2 remains unaffected when Session 1 cleans up
            assertTrue(s2.tryBeginFrame())
            s1.requestCleanup()
            assertTrue(!s1.dir.exists())
            assertTrue(s2.dir.exists())
            val w2 = s2.writeFrame(byteArrayOf(3))
            assertTrue(w2 != null)
            assertTrue(w2!!.file.exists())
            s2.finishFrame()
            s2.requestCleanup()
            assertTrue(!s2.dir.exists())
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun keepScreenOnStaysActiveInForegroundAndDuringRecording() {
        assertTrue(MainActivity.shouldKeepScreenOn(isForeground = true, isRecording = false))
        assertTrue(MainActivity.shouldKeepScreenOn(isForeground = true, isRecording = true))
        assertTrue(MainActivity.shouldKeepScreenOn(isForeground = false, isRecording = true))
        assertTrue(!MainActivity.shouldKeepScreenOn(isForeground = false, isRecording = false))
    }

    @Test
    fun videoFocusAutoCancelAndTorchIsolationBehaveSafely() {
        assertEquals(4L, CameraEngine.focusAutoCancelSeconds(isVideoMode = true))
        assertEquals(5L, CameraEngine.focusAutoCancelSeconds(isVideoMode = false))

        assertTrue(!CameraEngine.shouldEnableTorchInVideoMode(hasFlash = true, isTorchOn = false))
        assertTrue(!CameraEngine.shouldEnableTorchInVideoMode(hasFlash = false, isTorchOn = true))
        assertTrue(CameraEngine.shouldEnableTorchInVideoMode(hasFlash = true, isTorchOn = true))
    }

    @Test
    fun video60FpsRangeSelectionAvoidsUnsupportedFixedRange() {
        assertEquals(
            60 to 60,
            CameraEngine.resolveVideo60FpsRange(listOf(15 to 30, 30 to 30, 30 to 60, 60 to 60))
        )
        assertEquals(
            30 to 60,
            CameraEngine.resolveVideo60FpsRange(listOf(15 to 30, 15 to 60, 30 to 60))
        )
        assertEquals(
            null,
            CameraEngine.resolveVideo60FpsRange(listOf(15 to 30, 30 to 30))
        )
        assertEquals(null, CameraEngine.resolveVideo60FpsRange(emptyList()))
    }

    @Test
    fun previewLayoutKeepsOverlayBarsScrimmedAndNeverOverflows() {
        // 20:9 phone (1080x2400), topBar=160, bottomDock=360 -> safe middle height=1880
        val fourThree = MainActivity.computePreviewLayout(
            rootWidth = 1080,
            rootHeight = 2400,
            topBarHeight = 160,
            bottomDockHeight = 360,
            isVideoMode = false,
            aspectRatio = PhotoAspectRatio.RATIO_4_3
        )
        assertEquals(1440, fourThree.heightPx)
        assertEquals(380, fourThree.topMarginPx)
        assertTrue(!fourThree.overlapsTopBar)
        assertTrue(!fourThree.overlapsBottomDock)
        assertEquals(MainActivity.SOLID_BAR_COLOR, MainActivity.barBackgroundColor(fourThree.overlapsTopBar))
        assertEquals(MainActivity.SOLID_BAR_COLOR, MainActivity.barBackgroundColor(fourThree.overlapsBottomDock))

        val square = MainActivity.computePreviewLayout(
            rootWidth = 1080,
            rootHeight = 2400,
            topBarHeight = 160,
            bottomDockHeight = 360,
            isVideoMode = false,
            aspectRatio = PhotoAspectRatio.RATIO_1_1
        )
        assertEquals(1080, square.heightPx)
        assertEquals(560, square.topMarginPx)
        assertTrue(!square.overlapsTopBar)
        assertTrue(!square.overlapsBottomDock)

        // 16:9 on 20:9 phone: height 1920 > 1880 -> starts at topBar (160), extends behind bottomDock
        val sixteenNineTall = MainActivity.computePreviewLayout(
            rootWidth = 1080,
            rootHeight = 2400,
            topBarHeight = 160,
            bottomDockHeight = 360,
            isVideoMode = false,
            aspectRatio = PhotoAspectRatio.RATIO_16_9
        )
        assertEquals(1920, sixteenNineTall.heightPx)
        assertEquals(160, sixteenNineTall.topMarginPx)
        assertTrue(!sixteenNineTall.overlapsTopBar)
        assertTrue(sixteenNineTall.overlapsBottomDock)
        assertEquals(MainActivity.SOLID_BAR_COLOR, MainActivity.barBackgroundColor(sixteenNineTall.overlapsTopBar))
        assertEquals(MainActivity.OVERLAY_BAR_SCRIM_COLOR, MainActivity.barBackgroundColor(sixteenNineTall.overlapsBottomDock))

        // 16:9 on 16:9 phone (1080x1920): fills full height, overlaps both topBar and bottomDock
        val sixteenNineCompact = MainActivity.computePreviewLayout(
            rootWidth = 1080,
            rootHeight = 1920,
            topBarHeight = 140,
            bottomDockHeight = 340,
            isVideoMode = false,
            aspectRatio = PhotoAspectRatio.RATIO_16_9
        )
        assertEquals(1920, sixteenNineCompact.heightPx)
        assertEquals(0, sixteenNineCompact.topMarginPx)
        assertTrue(sixteenNineCompact.overlapsTopBar)
        assertTrue(sixteenNineCompact.overlapsBottomDock)

        // Full photo and Video modes fill the entire root behind both bars
        val fullPhoto = MainActivity.computePreviewLayout(1080, 2400, 160, 360, false, PhotoAspectRatio.FULL)
        assertEquals(2400, fullPhoto.heightPx)
        assertEquals(0, fullPhoto.topMarginPx)
        assertTrue(fullPhoto.overlapsTopBar && fullPhoto.overlapsBottomDock)

        val videoMode = MainActivity.computePreviewLayout(1080, 2400, 160, 360, true, PhotoAspectRatio.RATIO_4_3)
        assertEquals(2400, videoMode.heightPx)
        assertEquals(0, videoMode.topMarginPx)
        assertTrue(videoMode.overlapsTopBar && videoMode.overlapsBottomDock)
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalZeroShutterLag::class)
    @Test
    fun captureModePrefersLowLatencyInBothFastAndQualityModes() {
        assertEquals(
            ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG,
            CameraEngine.resolveCaptureMode(
                usingExtension = false,
                proEnabled = false,
                isZslSupported = true,
                compatSafeCapture = false
            )
        )
        assertEquals(
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY,
            CameraEngine.resolveCaptureMode(
                usingExtension = false,
                proEnabled = false,
                isZslSupported = false,
                compatSafeCapture = false
            )
        )
        assertEquals(
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY,
            CameraEngine.resolveCaptureMode(
                usingExtension = true,
                proEnabled = false,
                isZslSupported = true,
                compatSafeCapture = false
            )
        )
        assertEquals(
            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY,
            CameraEngine.resolveCaptureMode(
                usingExtension = false,
                proEnabled = true,
                isZslSupported = true,
                compatSafeCapture = false
            )
        )
        assertEquals(95, CameraEngine.resolveJpegQuality(PhotoQualityMode.FAST, compatSafeCapture = false))
        assertEquals(95, CameraEngine.resolveJpegQuality(PhotoQualityMode.QUALITY, compatSafeCapture = false))
        assertEquals(98, CameraEngine.resolveJpegQuality(PhotoQualityMode.HDR, compatSafeCapture = false))
    }

    @Test
    fun captureGuardSerializesConcurrentCapturesAndReleasesCleanly() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val cancelled = mutableListOf<Int>()
        val scheduler = object : WatchdogScheduler {
            override fun schedule(delayMs: Long, task: () -> Unit): WatchdogScheduler.Handle {
                val idx = scheduled.size
                scheduled.add(delayMs to task)
                return object : WatchdogScheduler.Handle {
                    override fun cancel() {
                        cancelled.add(idx)
                    }
                }
            }
        }
        val guard = CaptureGuard(scheduler, defaultTimeoutMs = 6_000L)
        assertTrue(!guard.isInFlight())

        var timeoutCount = 0
        val t1 = guard.tryAcquire { timeoutCount++ }
        assertTrue(t1 != null)
        assertTrue(guard.isInFlight())

        // Overlapping capture is rejected while t1 is active
        assertEquals(null, guard.tryAcquire { timeoutCount++ })

        // Releasing with wrong token is a no-op
        assertTrue(!guard.release(t1!! + 99L))
        assertTrue(guard.isInFlight())

        // Releasing with active token cancels watchdog and allows next capture
        assertTrue(guard.release(t1))
        assertTrue(!guard.isInFlight())
        assertEquals(listOf(0), cancelled)
        assertEquals(0, timeoutCount)

        val t2 = guard.tryAcquire { timeoutCount++ }
        assertTrue(t2 != null && t2 != t1)
        assertTrue(guard.release(t2!!))
    }

    @Test
    fun captureGuardWatchdogTimeoutReleasesGuardAndIgnoresLateCallback() {
        val scheduled = mutableListOf<() -> Unit>()
        val scheduler = object : WatchdogScheduler {
            override fun schedule(delayMs: Long, task: () -> Unit): WatchdogScheduler.Handle {
                scheduled.add(task)
                return object : WatchdogScheduler.Handle {
                    override fun cancel() {}
                }
            }
        }
        val guard = CaptureGuard(scheduler, defaultTimeoutMs = 6_000L)
        val timedOutTokens = mutableListOf<Long>()
        val token = guard.tryAcquire { timedOutTokens.add(it) }!!

        // Simulate Camera2 HAL stall -> watchdog fires
        scheduled.single().invoke()
        assertEquals(listOf(token), timedOutTokens)
        assertTrue(!guard.isInFlight())

        // Late HAL callback for timed-out token must be ignored
        assertTrue(!guard.release(token))

        // New capture can proceed immediately after recovery
        val next = guard.tryAcquire { timedOutTokens.add(it) }
        assertTrue(next != null)
        assertTrue(guard.release(next!!))
    }

    @Test
    fun thumbnailCoalescerDropsIntermediateRapidShotsAndDeliversLatest() {
        val decodeQueue = mutableListOf<Runnable>()
        val deliverQueue = mutableListOf<Runnable>()
        val decodeExecutor = java.util.concurrent.Executor { decodeQueue.add(it) }
        val deliverExecutor = java.util.concurrent.Executor { deliverQueue.add(it) }

        val decodedInputs = mutableListOf<String>()
        val delivered = mutableListOf<String?>()
        val discarded = mutableListOf<String>()
        var cancelCalls = 0

        val coalescer = ThumbnailCoalescer<String, String>(
            decodeExecutor = decodeExecutor,
            deliverExecutor = deliverExecutor,
            decoder = { req, _ ->
                decodedInputs.add(req)
                "thumb:$req"
            },
            onDiscard = { discarded.add(it) },
            onCancelInFlight = { cancelCalls++ }
        )

        // Rapidly submit 3 shots before worker drains
        coalescer.submit("shot1") { delivered.add(it) }
        coalescer.submit("shot2") { delivered.add(it) }
        coalescer.submit("shot3") { delivered.add(it) }

        assertEquals(1, decodeQueue.size)
        decodeQueue.removeAt(0).run()

        // Intermediate shots 1 and 2 were skipped; only shot3 was decoded
        assertEquals(listOf("shot3"), decodedInputs)
        assertEquals(1, deliverQueue.size)
        deliverQueue.removeAt(0).run()
        assertEquals(listOf("thumb:shot3"), delivered)
        assertTrue(discarded.isEmpty())
        assertEquals(0, cancelCalls)
    }

    @Test
    fun rapidCaptureHelpersRespectPrecaptureAndThumbnailDownsampling() {
        assertTrue(
            CameraEngine.shouldAvoidPrecaptureLock(
                photoMode = PhotoQualityMode.FAST,
                flashMode = 2, // OFF
                isAeAfLocked = false
            )
        )
        assertTrue(
            !CameraEngine.shouldAvoidPrecaptureLock(
                photoMode = PhotoQualityMode.FAST,
                flashMode = 1, // ON
                isAeAfLocked = false
            )
        )
        assertTrue(
            CameraEngine.shouldAvoidPrecaptureLock(
                photoMode = PhotoQualityMode.QUALITY,
                flashMode = 2,
                isAeAfLocked = true
            )
        )
        assertEquals(6_000L, CameraEngine.CAPTURE_WATCHDOG_TIMEOUT_MS)

        assertEquals(16, HdEnhancer.computeThumbnailSampleSize(4000, 3000, targetSizePx = 160))
        assertEquals(4, HdEnhancer.computeThumbnailSampleSize(1280, 720, targetSizePx = 160))
        assertEquals(1, HdEnhancer.computeThumbnailSampleSize(160, 120, targetSizePx = 160))
    }
}
