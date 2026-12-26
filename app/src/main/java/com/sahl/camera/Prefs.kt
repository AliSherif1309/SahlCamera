package com.sahl.camera

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

enum class PhotoQualityMode(val id: Int) {
    FAST(0),
    QUALITY(1),
    HDR(2),
    NIGHT(3);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: FAST
    }
}

enum class GridMode(val id: Int) {
    OFF(0),
    THREE_BY_THREE(1),
    GOLDEN_RATIO(2),
    DIAGONAL(3);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: OFF
    }
}

enum class CameraMode(val id: Int) {
    SCAN(0),
    PHOTO(1),
    VIDEO(2),
    INTERVAL(3);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: PHOTO
    }
}

enum class VolumeKeyAction(val id: Int) {
    SHUTTER(0),
    ZOOM(1),
    OFF(2);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: SHUTTER
    }
}

enum class VideoResolution(val id: Int) {
    HD_720P(0),
    FHD_1080P(1),
    UHD_4K(2);

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: FHD_1080P
    }
}

enum class SaveFolder(val id: Int, val relativePath: String) {
    SAHL_CAMERA(0, "DCIM/SahlCamera"),
    DCIM_CAMERA(1, "DCIM/Camera");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: SAHL_CAMERA
    }
}

enum class PhotoAspectRatio(val id: Int, val label: String) {
    RATIO_4_3(0, "4:3"),
    RATIO_16_9(1, "16:9"),
    RATIO_1_1(2, "1:1"),
    FULL(3, "Full");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: RATIO_4_3
    }
}

class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("sahl_camera_prefs", Context.MODE_PRIVATE)

    var photoMode: PhotoQualityMode
        get() = PhotoQualityMode.fromId(sp.getInt("photo_mode", PhotoQualityMode.FAST.id))
        set(v) = sp.edit().putInt("photo_mode", v.id).apply()

    var videoResolution: VideoResolution
        get() = VideoResolution.fromId(sp.getInt("video_res", VideoResolution.FHD_1080P.id))
        set(v) = sp.edit().putInt("video_res", v.id).apply()

    var gridMode: GridMode
        get() = GridMode.fromId(sp.getInt("grid_mode", GridMode.OFF.id))
        set(v) = sp.edit().putInt("grid_mode", v.id).apply()

    var mirrorFront: Boolean
        get() = sp.getBoolean("mirror_front", true)
        set(v) = sp.edit().putBoolean("mirror_front", v).apply()

    var shutterSound: Boolean
        get() = sp.getBoolean("shutter_sound", true)
        set(v) = sp.edit().putBoolean("shutter_sound", v).apply()

    var saveLocation: Boolean
        get() = sp.getBoolean("save_location", false)
        set(v) = sp.edit().putBoolean("save_location", v).apply()

    var saveFolder: SaveFolder
        get() = SaveFolder.fromId(sp.getInt("save_folder", SaveFolder.SAHL_CAMERA.id))
        set(v) = sp.edit().putInt("save_folder", v.id).apply()

    var flashMode: Int
        get() = sp.getInt("flash_mode", 2) // 0 = Auto, 1 = On, 2 = Off
        set(v) = sp.edit().putInt("flash_mode", v).apply()

    var timerSeconds: Int
        get() = sp.getInt("timer_seconds", 0) // 0, 3, 10
        set(v) = sp.edit().putInt("timer_seconds", v).apply()

    var aspectRatio: PhotoAspectRatio
        get() = PhotoAspectRatio.fromId(sp.getInt("aspect_ratio", PhotoAspectRatio.RATIO_4_3.id))
        set(v) = sp.edit().putInt("aspect_ratio", v.id).apply()

    var videoStabilization: Boolean
        get() = sp.getBoolean("video_stabilization", true)
        set(v) = sp.edit().putBoolean("video_stabilization", v).apply()

    var videoFps60: Boolean
        get() = sp.getBoolean("video_fps_60", false)
        set(v) = sp.edit().putBoolean("video_fps_60", v).apply()

    var stripMetadata: Boolean
        get() = sp.getBoolean("strip_metadata", false)
        set(v) = sp.edit().putBoolean("strip_metadata", v).apply()

    var horizonLevel: Boolean
        get() = sp.getBoolean("horizon_level", true)
        set(v) = sp.edit().putBoolean("horizon_level", v).apply()

    var photoLook: PhotoLook
        get() = PhotoLook.fromId(sp.getInt("photo_look", PhotoLook.NATURAL.id))
        set(v) = sp.edit().putInt("photo_look", v.id).apply()

    var volumeKeyAction: VolumeKeyAction
        get() = VolumeKeyAction.fromId(sp.getInt("volume_key_action", VolumeKeyAction.SHUTTER.id))
        set(v) = sp.edit().putInt("volume_key_action", v.id).apply()

    var documentFinish: DocumentFinish
        get() = DocumentFinish.fromId(sp.getInt("document_finish", DocumentFinish.CLEAN_COLOR.id))
        set(v) = sp.edit().putInt("document_finish", v.id).apply()

    var intervalSeconds: Int
        get() = sp.getInt("interval_seconds", 3)
        set(v) = sp.edit().putInt("interval_seconds", v).apply()

    var intervalCount: Int
        get() = sp.getInt("interval_count", 10) // 0 = unlimited
        set(v) = sp.edit().putInt("interval_count", v).apply()

    var muteVideoAudio: Boolean
        get() = sp.getBoolean("mute_video_audio", false)
        set(v) = sp.edit().putBoolean("mute_video_audio", v).apply()
}

data class QrHistoryEntry(
    val raw: String,
    val type: String,
    val summary: String,
    val timestampMs: Long
)

class QrHistoryStore(context: Context) {
    private val sp = context.getSharedPreferences("sahl_camera_qr_history", Context.MODE_PRIVATE)

    fun add(parsed: QrDecoder.Companion.QrParsed) {
        val current = getAll().filterNot { it.raw == parsed.raw }.toMutableList()
        current.add(0, QrHistoryEntry(parsed.raw, parsed.type.name, parsed.summary, System.currentTimeMillis()))
        val trimmed = current.take(30)
        val arr = JSONArray()
        for (e in trimmed) {
            arr.put(JSONObject().apply {
                put("raw", e.raw)
                put("type", e.type)
                put("summary", e.summary)
                put("ts", e.timestampMs)
            })
        }
        sp.edit().putString("entries", arr.toString()).apply()
    }

    fun getAll(): List<QrHistoryEntry> {
        val rawJson = sp.getString("entries", null) ?: return emptyList()
        return try {
            val arr = JSONArray(rawJson)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        QrHistoryEntry(
                            raw = o.getString("raw"),
                            type = o.optString("type", "TEXT"),
                            summary = o.optString("summary", o.getString("raw")),
                            timestampMs = o.optLong("ts", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clear() {
        sp.edit().remove("entries").apply()
    }
}
