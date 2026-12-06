package com.sahl.camera

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraToolsHubTest {

    @Test
    fun roundTripPreservesAllPreferenceTypesAndCameraKeys() {
        val original = linkedMapOf<String, Any>(
            "photo_mode" to PhotoQualityMode.HDR.id,
            "video_res" to VideoResolution.UHD_4K.id,
            "grid_mode" to GridMode.GOLDEN_RATIO.id,
            "mirror_front" to false,
            "shutter_sound" to true,
            "save_location" to true,
            "save_folder" to SaveFolder.DCIM_CAMERA.id,
            "flash_mode" to 1,
            "timer_seconds" to 10,
            "aspect_ratio" to PhotoAspectRatio.RATIO_16_9.id,
            "video_stabilization" to true,
            "video_fps_60" to true,
            "strip_metadata" to true,
            "custom_long" to 9_876_543_210L,
            "custom_float" to 1.75f,
            "custom_string" to "DCIM/SahlCamera",
            "custom_set" to linkedSetOf("hdr", "night", "raw")
        )

        val json = CameraBackup.exportMapToJson(original, exportedAtMs = 1_735_000_000_000L)
        val root = JSONObject(json)
        assertEquals(CameraBackup.SCHEMA_VERSION, root.getInt("schemaVersion"))
        assertEquals(CameraBackup.APP_ID, root.getString("appId"))
        assertEquals(1_735_000_000_000L, root.getLong("exportedAtMs"))

        val target = mutableMapOf<String, Any>(
            "photo_mode" to PhotoQualityMode.FAST.id,
            "stale_key" to "should_be_replaced"
        )
        val result = CameraBackup.applyBackupToMap(json, target)
        assertTrue(result is CameraBackup.ImportResult.Success)
        assertEquals(original.size, (result as CameraBackup.ImportResult.Success).restoredCount)

        assertFalse(target.containsKey("stale_key"))
        assertEquals(original.size, target.size)

        // Verify exact types as well as values
        assertTrue(target["mirror_front"] is Boolean)
        assertEquals(false, target["mirror_front"])

        assertTrue(target["photo_mode"] is Int)
        assertEquals(PhotoQualityMode.HDR.id, target["photo_mode"])

        assertTrue(target["custom_long"] is Long)
        assertEquals(9_876_543_210L, target["custom_long"])

        assertTrue(target["custom_float"] is Float)
        assertEquals(1.75f, target["custom_float"] as Float, 0.0001f)

        assertTrue(target["custom_string"] is String)
        assertEquals("DCIM/SahlCamera", target["custom_string"])

        assertTrue(target["custom_set"] is Set<*>)
        assertEquals(setOf("hdr", "night", "raw"), target["custom_set"])
    }

    @Test
    fun excludesVolatileAndDeviceBoundKeysOnExportAndImport() {
        val source = mapOf(
            "photo_mode" to 1,
            "strip_metadata" to true,
            "lastUpdateCheck" to 1_700_000_000_000L,
            "notifiedCode" to 42,
            "entries" to "[{\"raw\":\"https://example.com\"}]",
            "qr_history" to "cached",
            "save_tree_uri" to "content://com.android.externalstorage.documents/tree/primary",
            "lastCaptureUri" to "content://media/external/images/media/10",
            "cached_extensions" to "hdr",
            "temp_burst_id" to 7
        )

        val json = CameraBackup.exportMapToJson(source)
        val prefsObj = JSONObject(json).getJSONObject("prefs")
        assertEquals(2, prefsObj.length())
        assertTrue(prefsObj.has("photo_mode"))
        assertTrue(prefsObj.has("strip_metadata"))
        assertFalse(prefsObj.has("lastUpdateCheck"))
        assertFalse(prefsObj.has("notifiedCode"))
        assertFalse(prefsObj.has("entries"))
        assertFalse(prefsObj.has("qr_history"))
        assertFalse(prefsObj.has("save_tree_uri"))
        assertFalse(prefsObj.has("lastCaptureUri"))
        assertFalse(prefsObj.has("cached_extensions"))
        assertFalse(prefsObj.has("temp_burst_id"))

        // Even if a hand-crafted backup injects volatile keys, import skips them and preserves existing volatile keys
        val crafted = """
            {
              "schemaVersion": 1,
              "appId": "com.sahl.camera",
              "prefs": {
                "photo_mode": { "type": "int", "value": 2 },
                "lastUpdateCheck": { "type": "long", "value": 999 },
                "tree_uri": { "type": "string", "value": "content://foreign/tree" },
                "qr_history": { "type": "string", "value": "evil" }
              }
            }
        """.trimIndent()

        val target = mutableMapOf<String, Any>(
            "photo_mode" to 0,
            "lastUpdateCheck" to 12345L,
            "tree_uri" to "content://local/tree"
        )
        val result = CameraBackup.applyBackupToMap(crafted, target)
        assertTrue(result is CameraBackup.ImportResult.Success)
        assertEquals(1, (result as CameraBackup.ImportResult.Success).restoredCount)
        assertEquals(2, target["photo_mode"])
        assertEquals(12345L, target["lastUpdateCheck"])
        assertEquals("content://local/tree", target["tree_uri"])
        assertFalse(target.containsKey("qr_history"))
    }

    @Test
    fun rejectsMalformedJsonWithoutMutatingExistingPreferences() {
        val existing = mutableMapOf<String, Any>("photo_mode" to 1, "mirror_front" to true)
        val snapshot = existing.toMap()

        val result = CameraBackup.applyBackupToMap("{not valid json!!!", existing)
        assertTrue(result is CameraBackup.ImportResult.Error)
        assertEquals(snapshot, existing)
    }

    @Test
    fun rejectsWrongAppIdWithoutMutatingExistingPreferences() {
        val existing = mutableMapOf<String, Any>("photo_mode" to 1, "shutter_sound" to false)
        val snapshot = existing.toMap()

        val wrongAppJson = """
            {
              "schemaVersion": 1,
              "appId": "com.sahl.gallery",
              "prefs": {
                "photo_mode": { "type": "int", "value": 3 }
              }
            }
        """.trimIndent()

        val result = CameraBackup.applyBackupToMap(wrongAppJson, existing)
        assertTrue(result is CameraBackup.ImportResult.Error)
        assertEquals(snapshot, existing)
    }

    @Test
    fun rejectsUnsupportedSchemaVersionWithoutMutatingExistingPreferences() {
        val existing = mutableMapOf<String, Any>("photo_mode" to 1, "video_fps_60" to false)
        val snapshot = existing.toMap()

        val futureVersion = """
            {
              "schemaVersion": 2,
              "appId": "com.sahl.camera",
              "prefs": {
                "photo_mode": { "type": "int", "value": 3 }
              }
            }
        """.trimIndent()

        val stringVersion = """
            {
              "schemaVersion": "1",
              "appId": "com.sahl.camera",
              "prefs": {
                "photo_mode": { "type": "int", "value": 3 }
              }
            }
        """.trimIndent()

        assertTrue(CameraBackup.applyBackupToMap(futureVersion, existing) is CameraBackup.ImportResult.Error)
        assertEquals(snapshot, existing)

        assertTrue(CameraBackup.applyBackupToMap(stringVersion, existing) is CameraBackup.ImportResult.Error)
        assertEquals(snapshot, existing)
    }

    @Test
    fun rejectsEmptyAndInvalidPayloadsWithoutMutatingExistingPreferences() {
        val existing = mutableMapOf<String, Any>("photo_mode" to 1, "strip_metadata" to true)
        val snapshot = existing.toMap()

        val badPayloads = listOf(
            "",
            "   \n\t  ",
            "{}",
            """{"schemaVersion":1,"appId":"com.sahl.camera","prefs":{}}""",
            """{"schemaVersion":1,"appId":"com.sahl.camera","prefs":{"lastUpdateCheck":{"type":"long","value":10}}}""",
            """{"schemaVersion":1,"appId":"com.sahl.camera","prefs":{"photo_mode":{"type":"int","value":"not_an_int"}}}""",
            """{"schemaVersion":1,"appId":"com.sahl.camera","prefs":{"photo_mode":{"type":"unknown","value":1}}}""",
            """{"schemaVersion":1,"appId":"com.sahl.camera","prefs":{"tags":{"type":"string_set","value":[1,2,3]}}}"""
        )

        for (payload in badPayloads) {
            val result = CameraBackup.applyBackupToMap(payload, existing)
            assertTrue("Expected error for payload: $payload", result is CameraBackup.ImportResult.Error)
            assertEquals("Existing prefs must remain untouched for payload: $payload", snapshot, existing)
        }
    }
}
