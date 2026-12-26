package com.sahl.camera

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON backup & restore helpers for Sahl Camera settings (`sahl_camera_prefs`).
 * Zero storage permissions required (used via Android SAF).
 */
object CameraBackup {
    const val PREFS_NAME = "sahl_camera_prefs"
    const val SCHEMA_VERSION = 1
    const val APP_ID = "com.sahl.camera"
    const val DEFAULT_BACKUP_FILENAME = "sahl-camera-backup.json"

    private const val TYPE_BOOLEAN = "boolean"
    private const val TYPE_INT = "int"
    private const val TYPE_LONG = "long"
    private const val TYPE_FLOAT = "float"
    private const val TYPE_STRING = "string"
    private const val TYPE_STRING_SET = "string_set"

    private val EXCLUDED_EXACT_KEYS = setOf(
        "lastupdatecheck",
        "last_update_check",
        "notifiedcode",
        "notified_code",
        "entries",
        "qr_history",
        "qr_scan_history",
        "last_qr_scan",
        "last_media_uri",
        "tree_uri",
        "saf_uri",
        "save_tree_uri",
        "last_capture_uri"
    )

    private val EXCLUDED_CONTAINS = listOf(
        "update_check",
        "updatecheck",
        "qr_history",
        "qrhistory",
        "notified_code",
        "notifiedcode",
        "cached_",
        "temp_"
    )

    sealed class ParseResult {
        data class Success(
            val entries: Map<String, Any>,
            val schemaVersion: Int,
            val exportedAtMs: Long
        ) : ParseResult()

        data class Error(val reason: String) : ParseResult()
    }

    sealed class ImportResult {
        data class Success(val restoredCount: Int) : ImportResult()
        data class Error(val reason: String) : ImportResult()
    }

    fun isExcludedKey(key: String): Boolean {
        if (key.isBlank()) return true
        val lower = key.lowercase()
        if (lower in EXCLUDED_EXACT_KEYS) return true
        if (lower.endsWith("_uri") || lower.endsWith("_uris") || key.endsWith("Uri") || key.endsWith("Uris")) {
            return true
        }
        return EXCLUDED_CONTAINS.any { lower.contains(it) }
    }

    fun exportMapToJson(
        entries: Map<String, *>,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val prefsObj = JSONObject()
        for ((key, rawValue) in entries.entries.sortedBy { it.key }) {
            if (isExcludedKey(key) || rawValue == null) continue
            val encoded = encodeTypedValue(rawValue) ?: continue
            prefsObj.put(key, encoded)
        }
        return JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("appId", APP_ID)
            put("exportedAtMs", exportedAtMs)
            put("prefs", prefsObj)
        }.toString(2)
    }

    private fun encodeTypedValue(value: Any): JSONObject? = when (value) {
        is Boolean -> JSONObject().apply {
            put("type", TYPE_BOOLEAN)
            put("value", value)
        }
        is Int -> JSONObject().apply {
            put("type", TYPE_INT)
            put("value", value)
        }
        is Long -> JSONObject().apply {
            put("type", TYPE_LONG)
            put("value", value)
        }
        is Float -> if (value.isFinite()) {
            JSONObject().apply {
                put("type", TYPE_FLOAT)
                put("value", value.toDouble())
            }
        } else {
            null
        }
        is String -> JSONObject().apply {
            put("type", TYPE_STRING)
            put("value", value)
        }
        is Set<*> -> {
            val strings = value.filterIsInstance<String>().sorted()
            if (strings.size != value.size) {
                null
            } else {
                val arr = JSONArray()
                for (item in strings) arr.put(item)
                JSONObject().apply {
                    put("type", TYPE_STRING_SET)
                    put("value", arr)
                }
            }
        }
        else -> null
    }

    fun parseBackupJson(json: String): ParseResult {
        if (json.isBlank()) {
            return ParseResult.Error("Backup file is empty")
        }
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return ParseResult.Error("Malformed JSON backup")
        }

        val appId = root.opt("appId") as? String
        if (appId != APP_ID) {
            return ParseResult.Error("Invalid appId: expected $APP_ID")
        }

        val rawVersion = root.opt("schemaVersion")
        val schemaVersion = when (rawVersion) {
            is Int -> rawVersion
            is Long -> if (rawVersion in Int.MIN_VALUE..Int.MAX_VALUE) rawVersion.toInt() else -1
            is Number -> {
                val d = rawVersion.toDouble()
                if (d.isFinite() && d == d.toInt().toDouble()) d.toInt() else -1
            }
            else -> -1
        }
        if (schemaVersion != SCHEMA_VERSION) {
            return ParseResult.Error("Unsupported schemaVersion: $rawVersion")
        }

        val prefsObj = root.opt("prefs") as? JSONObject
            ?: return ParseResult.Error("Missing prefs object")

        val restored = LinkedHashMap<String, Any>()
        val keys = prefsObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (isExcludedKey(key)) continue
            val item = prefsObj.opt(key) as? JSONObject
                ?: return ParseResult.Error("Invalid entry format for key: $key")
            val type = item.opt("type") as? String
                ?: return ParseResult.Error("Missing type for key: $key")
            if (!item.has("value") || item.isNull("value")) {
                return ParseResult.Error("Missing value for key: $key")
            }
            val rawVal = item.get("value")
            val decoded = decodeTypedValue(type, rawVal)
                ?: return ParseResult.Error("Invalid value for key $key (expected $type)")
            restored[key] = decoded
        }

        if (restored.isEmpty()) {
            return ParseResult.Error("Backup contains no restorable settings")
        }

        val exportedAtMs = when (val ts = root.opt("exportedAtMs")) {
            is Number -> ts.toLong()
            else -> 0L
        }
        return ParseResult.Success(restored, schemaVersion, exportedAtMs)
    }

    private fun decodeTypedValue(type: String, rawVal: Any): Any? {
        return when (type) {
            TYPE_BOOLEAN -> rawVal as? Boolean
            TYPE_INT -> when (rawVal) {
                is Int -> rawVal
                is Long -> if (rawVal in Int.MIN_VALUE..Int.MAX_VALUE) rawVal.toInt() else null
                is Number -> {
                    val d = rawVal.toDouble()
                    if (d.isFinite() && d == d.toInt().toDouble()) d.toInt() else null
                }
                else -> null
            }
            TYPE_LONG -> when (rawVal) {
                is Long -> rawVal
                is Int -> rawVal.toLong()
                is Number -> {
                    val d = rawVal.toDouble()
                    if (d.isFinite() && d == d.toLong().toDouble()) d.toLong() else null
                }
                else -> null
            }
            TYPE_FLOAT -> if (rawVal is Number) {
                val f = rawVal.toFloat()
                if (f.isFinite()) f else null
            } else {
                null
            }
            TYPE_STRING -> rawVal as? String
            TYPE_STRING_SET -> if (rawVal is JSONArray) {
                val out = LinkedHashSet<String>(rawVal.length())
                for (i in 0 until rawVal.length()) {
                    val elem = rawVal.opt(i) as? String ?: return null
                    out.add(elem)
                }
                out
            } else {
                null
            }
            else -> null
        }
    }

    /**
     * Pure JVM-testable import helper: validates the JSON before mutating [target].
     * Preserves any excluded keys already in [target] and replaces non-excluded keys atomically.
     */
    fun applyBackupToMap(json: String, target: MutableMap<String, Any>): ImportResult {
        val parsed = when (val res = parseBackupJson(json)) {
            is ParseResult.Error -> return ImportResult.Error(res.reason)
            is ParseResult.Success -> res
        }
        val toRemove = target.keys.filterNot { isExcludedKey(it) }
        for (k in toRemove) target.remove(k)
        for ((k, v) in parsed.entries) {
            target[k] = if (v is Set<*>) LinkedHashSet(v.filterIsInstance<String>()) else v
        }
        return ImportResult.Success(parsed.entries.size)
    }

    fun snapshotPrefs(context: Context): Map<String, Any> {
        val p = Prefs(context)
        val map = LinkedHashMap<String, Any>().apply {
            put("photo_mode", p.photoMode.id)
            put("video_res", p.videoResolution.id)
            put("grid_mode", p.gridMode.id)
            put("mirror_front", p.mirrorFront)
            put("shutter_sound", p.shutterSound)
            put("save_location", p.saveLocation)
            put("save_folder", p.saveFolder.id)
            put("flash_mode", p.flashMode)
            put("timer_seconds", p.timerSeconds)
            put("aspect_ratio", p.aspectRatio.id)
            put("video_stabilization", p.videoStabilization)
            put("video_fps_60", p.videoFps60)
            put("strip_metadata", p.stripMetadata)
            put("horizon_level", p.horizonLevel)
            put("photo_look", p.photoLook.id)
            put("volume_key_action", p.volumeKeyAction.id)
            put("document_finish", p.documentFinish.id)
            put("interval_seconds", p.intervalSeconds)
            put("interval_count", p.intervalCount)
            put("mute_video_audio", p.muteVideoAudio)
        }
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        for ((k, v) in sp.all) {
            if (v != null && !isExcludedKey(k)) {
                map[k] = v
            }
        }
        return map
    }

    fun exportToJson(
        context: Context,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String = exportMapToJson(snapshotPrefs(context), exportedAtMs)

    fun applyParsedToPrefs(sp: SharedPreferences, entries: Map<String, Any>): Int {
        val editor = sp.edit()
        for (existingKey in sp.all.keys) {
            if (!isExcludedKey(existingKey)) {
                editor.remove(existingKey)
            }
        }
        for ((key, value) in entries) {
            if (isExcludedKey(key)) continue
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> editor.putStringSet(key, LinkedHashSet(value.filterIsInstance<String>()))
            }
        }
        editor.commit()
        return entries.size
    }

    fun importFromJson(context: Context, json: String): ImportResult {
        val parsed = when (val res = parseBackupJson(json)) {
            is ParseResult.Error -> return ImportResult.Error(res.reason)
            is ParseResult.Success -> res
        }
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val count = applyParsedToPrefs(sp, parsed.entries)
        return ImportResult.Success(count)
    }
}

/**
 * Setup, Permissions & Hardware Health Check helpers for Sahl Camera.
 */
object CameraHealthCheck {
    const val SAHL_GALLERY_PACKAGE = "com.sahl.gallery"

    enum class Status { READY, NEEDS_SETUP, NEUTRAL }

    data class ExtensionProbeResult(
        val hdrSupported: Boolean,
        val nightSupported: Boolean,
        val failed: Boolean = false
    )

    data class Item(
        val id: String,
        val title: String,
        val detail: String,
        val status: Status,
        val badgeText: String,
        val fixAction: (() -> Unit)? = null
    )

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun mediaReadPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasMediaReadAccess(context: Context): Boolean =
        mediaReadPermissions().all { hasPermission(context, it) }

    fun hasLocationAccess(context: Context): Boolean =
        hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun isBatteryOptimizationIgnored(context: Context): Boolean = try {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    } catch (_: Exception) {
        false
    }

    fun isGalleryInstalled(context: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                SAHL_GALLERY_PACKAGE,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(SAHL_GALLERY_PACKAGE, 0)
        }
        true
    } catch (_: Exception) {
        false
    }

    fun isPermissionDeclared(context: Context, permission: String): Boolean = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        }
        info.requestedPermissions?.contains(permission) == true
    } catch (_: Exception) {
        false
    }

    fun openAppDetailsSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) { }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val intents = mutableListOf<Intent>()
        if (isPermissionDeclared(context, Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)) {
            intents += Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }
        intents += Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        intents += Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        }
        val pm = context.packageManager
        for (intent in intents) {
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                if (intent.resolveActivity(pm) != null) {
                    context.startActivity(intent)
                    return
                }
            } catch (_: Exception) { }
        }
        for (intent in intents) {
            try {
                context.startActivity(intent)
                return
            } catch (_: Exception) { }
        }
    }

    fun needsSetupCount(context: Context): Int {
        val prefs = Prefs(context)
        var count = 0
        if (!hasPermission(context, Manifest.permission.CAMERA)) count++
        if (!hasPermission(context, Manifest.permission.RECORD_AUDIO)) count++
        if (prefs.saveLocation && !hasLocationAccess(context)) count++
        if (!isBatteryOptimizationIgnored(context)) count++
        return count
    }

    fun summaryText(context: Context): String {
        val pending = needsSetupCount(context)
        return if (pending == 0) {
            SahlUi.tr(context, "Ready", "جاهز")
        } else {
            SahlUi.tr(context, "$pending needs setup", "$pending يحتاج إعداد")
        }
    }

    fun probeCameraExtensionsAsync(
        context: Context,
        onResult: (ExtensionProbeResult) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(context)
        try {
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                try {
                    val provider = providerFuture.get()
                    val extFuture = ExtensionsManager.getInstanceAsync(context, provider)
                    extFuture.addListener({
                        try {
                            val ext = extFuture.get()
                            val hdr = try {
                                ext.isExtensionAvailable(CameraSelector.DEFAULT_BACK_CAMERA, ExtensionMode.HDR)
                            } catch (_: Exception) {
                                false
                            }
                            val night = try {
                                ext.isExtensionAvailable(CameraSelector.DEFAULT_BACK_CAMERA, ExtensionMode.NIGHT)
                            } catch (_: Exception) {
                                false
                            }
                            onResult(ExtensionProbeResult(hdrSupported = hdr, nightSupported = night))
                        } catch (_: Exception) {
                            onResult(ExtensionProbeResult(hdrSupported = false, nightSupported = false, failed = true))
                        }
                    }, executor)
                } catch (_: Exception) {
                    onResult(ExtensionProbeResult(hdrSupported = false, nightSupported = false, failed = true))
                }
            }, executor)
        } catch (_: Exception) {
            onResult(ExtensionProbeResult(hdrSupported = false, nightSupported = false, failed = true))
        }
    }
}

/**
 * Styled bottom-sheet dialog showing Setup, Permissions & Hardware Health status.
 * Refreshes cleanly on `onResume` with zero background polling.
 */
class CameraHealthSheet(
    private val activity: ComponentActivity,
    private val requestPermissions: (Array<String>) -> Unit,
    private val onDismissed: () -> Unit
) {
    private var dialog: Dialog? = null
    private var itemsContainer: LinearLayout? = null
    private var extensionProbe: CameraHealthCheck.ExtensionProbeResult? = null
    private var probeStarted = false

    fun show() {
        if (dialog?.isShowing == true) {
            refresh()
            return
        }

        val c = activity
        val surfaceCard = SahlUi.color(c, R.color.sahl_surface_card)
        val outline = SahlUi.color(c, R.color.sahl_outline)
        val textPrimary = SahlUi.color(c, R.color.sahl_text_primary)
        val textSecondary = SahlUi.color(c, R.color.sahl_text_secondary)

        val d = Dialog(c)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val baseBottomPad = SahlUi.dp(c, 18f)
        val sheet = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val r = SahlUi.dpF(c, 24f)
            background = GradientDrawable().apply {
                setColor(surfaceCard)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(SahlUi.dp(c, 1f).coerceAtLeast(1), outline)
            }
            setPadding(0, SahlUi.dp(c, 12f), 0, 0)
        }

        // Drag handle
        sheet.addView(
            View(c).apply {
                background = SahlUi.roundedDrawable(outline, SahlUi.dpF(c, 2.5f))
            },
            LinearLayout.LayoutParams(SahlUi.dp(c, 38f), SahlUi.dp(c, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = SahlUi.dp(c, 10f)
            }
        )

        val contentBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(SahlUi.dp(c, 20f), SahlUi.dp(c, 4f), SahlUi.dp(c, 20f), baseBottomPad)
        }

        // Header
        contentBox.addView(TextView(c).apply {
            text = SahlUi.tr(c, "Setup & Permissions", "الإعداد والأذونات")
            textSize = 18.5f
            setTextColor(textPrimary)
            SahlUi.applyFont(this, bold = true)
        })
        contentBox.addView(TextView(c).apply {
            text = SahlUi.tr(
                c,
                "Check camera permissions, battery rules, and hardware extensions.",
                "تحقق من أذونات الكاميرا وإعدادات البطارية وملحقات العتاد."
            )
            textSize = 13f
            setTextColor(textSecondary)
            SahlUi.applyFont(this)
            setPadding(0, SahlUi.dp(c, 2f), 0, SahlUi.dp(c, 12f))
        })

        val listBox = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
        }
        itemsContainer = listBox
        contentBox.addView(
            listBox,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = SahlUi.dp(c, 14f)
            }
        )

        val doneBtn = SahlUi.pillButton(
            c = c,
            label = SahlUi.tr(c, "Done", "تم"),
            style = SahlUi.PillStyle.PRIMARY
        ) { d.dismiss() }
        contentBox.addView(
            doneBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val scroll = ScrollView(c).apply {
            isVerticalScrollBarEnabled = true
            isFillViewport = false
            clipToPadding = false
            addView(
                contentBox,
                android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }

        ViewCompat.setOnApplyWindowInsetsListener(scroll) { _, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            contentBox.setPadding(
                SahlUi.dp(c, 20f) + nav.left,
                SahlUi.dp(c, 4f),
                SahlUi.dp(c, 20f) + nav.right,
                baseBottomPad + nav.bottom
            )
            insets
        }

        sheet.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        d.setOnDismissListener {
            dialog = null
            itemsContainer = null
            onDismissed()
        }
        d.setContentView(sheet)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.55f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }

        dialog = d
        renderItems()
        d.show()
        ViewCompat.requestApplyInsets(scroll)
        startExtensionProbeIfNeeded()
    }

    fun refresh() {
        if (dialog?.isShowing != true || activity.isFinishing || activity.isDestroyed) return
        renderItems()
        startExtensionProbeIfNeeded()
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    private fun startExtensionProbeIfNeeded() {
        if (probeStarted || extensionProbe != null) return
        probeStarted = true
        CameraHealthCheck.probeCameraExtensionsAsync(activity) { result ->
            extensionProbe = result
            if (dialog?.isShowing == true && !activity.isFinishing && !activity.isDestroyed) {
                renderItems()
            }
        }
    }

    private fun requestOrOpenSettings(perms: Array<String>) {
        val declarable = perms.filter { CameraHealthCheck.isPermissionDeclared(activity, it) }
        if (declarable.isEmpty()) {
            CameraHealthCheck.openAppDetailsSettings(activity)
            return
        }
        requestPermissions(declarable.toTypedArray())
    }

    private fun buildItems(): List<CameraHealthCheck.Item> {
        val c = activity
        val prefs = Prefs(c)
        val readyLabel = SahlUi.tr(c, "Ready", "جاهز")
        val setupLabel = SahlUi.tr(c, "Setup", "إعداد")
        val infoLabel = SahlUi.tr(c, "Info", "معلومات")

        val items = ArrayList<CameraHealthCheck.Item>(7)

        // 1. Camera Access
        val cameraOk = CameraHealthCheck.hasPermission(c, Manifest.permission.CAMERA)
        items += CameraHealthCheck.Item(
            id = "camera",
            title = SahlUi.tr(c, "Camera Access", "الوصول إلى الكاميرا"),
            detail = SahlUi.tr(
                c,
                if (cameraOk) "Camera permission granted" else "Required to capture photos and video",
                if (cameraOk) "تم منح إذن الكاميرا" else "مطلوب لالتقاط الصور وتسجيل الفيديو"
            ),
            status = if (cameraOk) CameraHealthCheck.Status.READY else CameraHealthCheck.Status.NEEDS_SETUP,
            badgeText = if (cameraOk) readyLabel else setupLabel,
            fixAction = if (cameraOk) null else { { requestOrOpenSettings(arrayOf(Manifest.permission.CAMERA)) } }
        )

        // 2. Microphone (Video Audio)
        val micOk = CameraHealthCheck.hasPermission(c, Manifest.permission.RECORD_AUDIO)
        items += CameraHealthCheck.Item(
            id = "mic",
            title = SahlUi.tr(c, "Microphone (Video Audio)", "الميكروفون (صوت الفيديو)"),
            detail = SahlUi.tr(
                c,
                if (micOk) "Audio recording ready for videos" else "Needed to record sound with videos",
                if (micOk) "تسجيل الصوت جاهز للفيديو" else "مطلوب لتسجيل الصوت مع الفيديو"
            ),
            status = if (micOk) CameraHealthCheck.Status.READY else CameraHealthCheck.Status.NEEDS_SETUP,
            badgeText = if (micOk) readyLabel else setupLabel,
            fixAction = if (micOk) null else { { requestOrOpenSettings(arrayOf(Manifest.permission.RECORD_AUDIO)) } }
        )

        // 3. Privacy Storage (Scoped)
        items += CameraHealthCheck.Item(
            id = "media",
            title = SahlUi.tr(c, "Privacy Storage (Scoped)", "التخزين الخاص (Scoped)"),
            detail = SahlUi.tr(
                c,
                "Saves & previews shots without full gallery access",
                "يحفظ ويعاين اللقطات دون الحاجة للوصول الكامل للمعرض"
            ),
            status = CameraHealthCheck.Status.READY,
            badgeText = readyLabel,
            fixAction = null
        )

        // 4. Location Tagging (GPS)
        val gpsEnabled = prefs.saveLocation
        val gpsOk = CameraHealthCheck.hasLocationAccess(c)
        items += if (!gpsEnabled) {
            CameraHealthCheck.Item(
                id = "gps",
                title = SahlUi.tr(c, "Location Tagging (GPS)", "وسم الموقع (GPS)"),
                detail = SahlUi.tr(c, "Optional / Off in settings", "اختياري / متوقف في الإعدادات"),
                status = CameraHealthCheck.Status.NEUTRAL,
                badgeText = infoLabel,
                fixAction = null
            )
        } else if (gpsOk) {
            CameraHealthCheck.Item(
                id = "gps",
                title = SahlUi.tr(c, "Location Tagging (GPS)", "وسم الموقع (GPS)"),
                detail = SahlUi.tr(c, "Location access ready for photo geotags", "إذن الموقع جاهز لوسم الصور"),
                status = CameraHealthCheck.Status.READY,
                badgeText = readyLabel,
                fixAction = null
            )
        } else {
            CameraHealthCheck.Item(
                id = "gps",
                title = SahlUi.tr(c, "Location Tagging (GPS)", "وسم الموقع (GPS)"),
                detail = SahlUi.tr(
                    c,
                    "GPS tagging is enabled but location permission is missing",
                    "وسم الموقع مفعّل لكن إذن الموقع غير ممنوح"
                ),
                status = CameraHealthCheck.Status.NEEDS_SETUP,
                badgeText = setupLabel,
                fixAction = {
                    requestOrOpenSettings(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            )
        }

        // 5. Battery Optimization Exemption
        val batteryOk = CameraHealthCheck.isBatteryOptimizationIgnored(c)
        items += CameraHealthCheck.Item(
            id = "battery",
            title = SahlUi.tr(c, "Battery Optimization Exemption", "استثناء تحسين البطارية"),
            detail = SahlUi.tr(
                c,
                if (batteryOk) "Unrestricted for HD, Burst & RAW saves" else "Prevents system throttling during HD/Burst/RAW saves",
                if (batteryOk) "غير مقيد لحفظ صور HD وBurst وRAW" else "يمنع تقييد النظام أثناء حفظ صور HD وBurst وRAW"
            ),
            status = if (batteryOk) CameraHealthCheck.Status.READY else CameraHealthCheck.Status.NEEDS_SETUP,
            badgeText = if (batteryOk) readyLabel else setupLabel,
            fixAction = if (batteryOk) null else { { CameraHealthCheck.openBatteryOptimizationSettings(c) } }
        )

        // 6. Sahl Gallery Link (informational only)
        val galleryInstalled = CameraHealthCheck.isGalleryInstalled(c)
        items += CameraHealthCheck.Item(
            id = "gallery",
            title = SahlUi.tr(c, "Sahl Gallery Link", "الربط مع معرض سهل"),
            detail = SahlUi.tr(
                c,
                if (galleryInstalled) "Installed • Thumbnail preview & MEDIA_SAVED sync active" else "Not installed • Using system gallery",
                if (galleryInstalled) "مثبّت • المعاينة ومزامنة MEDIA_SAVED نشطة" else "غير مثبّت • يتم استخدام معرض النظام"
            ),
            status = if (galleryInstalled) CameraHealthCheck.Status.READY else CameraHealthCheck.Status.NEUTRAL,
            badgeText = if (galleryInstalled) readyLabel else infoLabel,
            fixAction = null
        )

        // 7. CameraX Vendor Extensions (HDR / Night)
        val probe = extensionProbe
        items += if (probe == null) {
            CameraHealthCheck.Item(
                id = "extensions",
                title = SahlUi.tr(c, "CameraX Vendor Extensions (HDR / Night)", "ملحقات CameraX (HDR / ليلي)"),
                detail = SahlUi.tr(c, "Checking back camera support…", "جارٍ فحص دعم الكاميرا الخلفية…"),
                status = CameraHealthCheck.Status.NEUTRAL,
                badgeText = infoLabel,
                fixAction = null
            )
        } else {
            val hdrStr = if (probe.hdrSupported) {
                SahlUi.tr(c, "Supported", "مدعوم")
            } else {
                SahlUi.tr(c, "OEM restricted", "مقيد من المصنّع")
            }
            val nightStr = if (probe.nightSupported) {
                SahlUi.tr(c, "Supported", "مدعوم")
            } else {
                SahlUi.tr(c, "OEM restricted", "مقيد من المصنّع")
            }
            val detail = SahlUi.tr(
                c,
                "HDR: $hdrStr • Night: $nightStr",
                "HDR: $hdrStr • الليلي: $nightStr"
            )
            val bothSupported = probe.hdrSupported && probe.nightSupported
            CameraHealthCheck.Item(
                id = "extensions",
                title = SahlUi.tr(c, "CameraX Vendor Extensions (HDR / Night)", "ملحقات CameraX (HDR / ليلي)"),
                detail = detail,
                status = if (bothSupported) CameraHealthCheck.Status.READY else CameraHealthCheck.Status.NEUTRAL,
                badgeText = if (bothSupported) readyLabel else infoLabel,
                fixAction = null
            )
        }

        return items
    }

    private fun renderItems() {
        val container = itemsContainer ?: return
        val c = activity
        container.removeAllViews()

        val textPrimary = SahlUi.color(c, R.color.sahl_text_primary)
        val textSecondary = SahlUi.color(c, R.color.sahl_text_secondary)
        val emeraldContainer = SahlUi.color(c, R.color.sahl_emerald_container)
        val successColor = SahlUi.color(c, R.color.sahl_focus_success)
        val amberBg = SahlUi.color(c, R.color.sahl_gold_soft)
        val amberText = SahlUi.color(c, R.color.sahl_focus_failed)
        val neutralBg = SahlUi.color(c, R.color.sahl_surface_variant)

        val items = buildItems()
        items.forEachIndexed { index, item ->
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(SahlUi.dp(c, 2f), SahlUi.dp(c, 11f), SahlUi.dp(c, 2f), SahlUi.dp(c, 11f))
            }

            val textCol = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = SahlUi.dp(c, 10f)
                }
            }
            textCol.addView(TextView(c).apply {
                text = item.title
                textSize = 14.5f
                setTextColor(textPrimary)
                SahlUi.applyFont(this, bold = true)
            })
            textCol.addView(TextView(c).apply {
                text = item.detail
                textSize = 12.5f
                setTextColor(textSecondary)
                SahlUi.applyFont(this)
                setPadding(0, SahlUi.dp(c, 2f), 0, 0)
            })
            row.addView(textCol)

            val rightCol = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val (badgeFill, badgeFg) = when (item.status) {
                CameraHealthCheck.Status.READY -> emeraldContainer to successColor
                CameraHealthCheck.Status.NEEDS_SETUP -> amberBg to amberText
                CameraHealthCheck.Status.NEUTRAL -> neutralBg to textSecondary
            }
            val badge = TextView(c).apply {
                text = item.badgeText
                textSize = 11.5f
                isSingleLine = true
                maxLines = 1
                ellipsize = null
                gravity = Gravity.CENTER
                setTextColor(badgeFg)
                SahlUi.applyFont(this, bold = true)
                background = SahlUi.roundedDrawable(badgeFill, SahlUi.dpF(c, 10f))
                setPadding(SahlUi.dp(c, 9f), SahlUi.dp(c, 4f), SahlUi.dp(c, 9f), SahlUi.dp(c, 4f))
            }
            rightCol.addView(
                badge,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )

            val fix = item.fixAction
            if (fix != null) {
                val fixBtn = SahlUi.pillButton(
                    c = c,
                    label = SahlUi.tr(c, "Fix", "إصلاح"),
                    style = SahlUi.PillStyle.TONAL
                ) { fix() }.apply {
                    textSize = 12.5f
                    isSingleLine = true
                    maxLines = 1
                    ellipsize = null
                    minHeight = SahlUi.dp(c, 32f)
                    setPadding(SahlUi.dp(c, 12f), SahlUi.dp(c, 5f), SahlUi.dp(c, 12f), SahlUi.dp(c, 5f))
                }
                rightCol.addView(
                    fixBtn,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = SahlUi.dp(c, 6f)
                    }
                )
            }

            row.addView(rightCol)
            container.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            if (index < items.lastIndex) {
                container.addView(SahlUi.divider(c))
            }
        }
    }
}
