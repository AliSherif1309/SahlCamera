package com.sahl.camera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class SettingsActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private var healthSheet: CameraHealthSheet? = null
    private var healthSummaryView: TextView? = null

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data ?: return@registerForActivityResult
        exportSettingsToUri(uri)
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.data ?: return@registerForActivityResult
        importSettingsFromUri(uri)
    }

    private val healthPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val denied = results.filterValues { !it }.keys
        if (denied.isNotEmpty() && denied.none { shouldShowRequestPermissionRationale(it) }) {
            CameraHealthCheck.openAppDetailsSettings(this)
        }
        healthSummaryView?.text = CameraHealthCheck.summaryText(this)
        healthSheet?.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        SahlCore.catchCrashes(this)
        prefs = Prefs(this)

        val bg = SahlUi.color(this, R.color.sahl_surface)
        val textPrimary = SahlUi.color(this, R.color.sahl_text_primary)
        val textSecondary = SahlUi.color(this, R.color.sahl_text_secondary)
        val emerald = SahlUi.color(this, R.color.sahl_emerald)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }

        // Top bar
        val headerPadH = SahlUi.dp(this, 12f)
        val headerPadV = SahlUi.dp(this, 12f)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(headerPadH, headerPadV, headerPadH, headerPadV)
        }
        val backBtn = FrameLayout(this).apply {
            val sz = SahlUi.dp(this@SettingsActivity, 42f)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                marginEnd = SahlUi.dp(this@SettingsActivity, 8f)
            }
            background = SahlUi.rippleDrawable(
                c = this@SettingsActivity,
                fillColor = Color.TRANSPARENT,
                radiusDp = 21f,
                rippleColor = Color.argb(35, Color.red(emerald), Color.green(emerald), Color.blue(emerald))
            )
            contentDescription = SahlUi.tr(this@SettingsActivity, "Back", "رجوع")
            isClickable = true
            isFocusable = true
            addView(
                SahlUi.iconView(
                    c = this@SettingsActivity,
                    iconRes = R.drawable.ic_back,
                    sizeDp = 22f,
                    tintColor = textPrimary,
                    contentDesc = null
                ),
                FrameLayout.LayoutParams(SahlUi.dp(this@SettingsActivity, 22f), SahlUi.dp(this@SettingsActivity, 22f), Gravity.CENTER)
            )
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = getString(R.string.settings_title)
            textSize = 20f
            setTextColor(textPrimary)
            SahlUi.applyFont(this, bold = true)
        }
        header.addView(backBtn)
        header.addView(title)
        root.addView(header)

        val contentPadH = SahlUi.dp(this, 16f)
        val contentPadTop = SahlUi.dp(this, 4f)
        val contentPadBottom = SahlUi.dp(this, 24f)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(contentPadH, contentPadTop, contentPadH, contentPadBottom)
        }

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val topBars = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            header.setPadding(
                headerPadH + topBars.left,
                headerPadV + topBars.top,
                headerPadH + topBars.right,
                headerPadV
            )
            content.setPadding(
                contentPadH + maxOf(topBars.left, navBars.left),
                contentPadTop,
                contentPadH + maxOf(topBars.right, navBars.right),
                contentPadBottom + navBars.bottom
            )
            insets
        }

        // Section 1: Capture & Quality
        content.addView(SahlUi.sectionTitle(this, SahlUi.tr(this, "Capture & Quality", "الالتقاط والجودة")))
        val cardCapture = SahlUi.card(this)
        cardCapture.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_capture_mode),
                initialValue = if (prefs.photoMode == PhotoQualityMode.FAST) {
                    getString(R.string.setting_capture_fast)
                } else {
                    getString(R.string.setting_capture_quality)
                },
                iconRes = R.drawable.ic_pro
            ) { tvVal ->
                val items = listOf(
                    getString(R.string.setting_capture_fast),
                    getString(R.string.setting_capture_quality)
                )
                val selected = if (prefs.photoMode == PhotoQualityMode.FAST) 0 else 1
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_capture_mode),
                    items = items,
                    selectedIndex = selected
                ) { which ->
                    prefs.photoMode = if (which == 0) PhotoQualityMode.FAST else PhotoQualityMode.QUALITY
                    tvVal.text = items[which]
                }
            }
        )
        cardCapture.addView(SahlUi.divider(this))
        cardCapture.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_grid),
                initialValue = when (prefs.gridMode) {
                    GridMode.OFF -> getString(R.string.grid_off)
                    GridMode.THREE_BY_THREE -> getString(R.string.grid_3x3)
                    GridMode.GOLDEN_RATIO -> getString(R.string.grid_golden)
                    GridMode.DIAGONAL -> getString(R.string.grid_diagonal)
                },
                iconRes = R.drawable.ic_grid
            ) { tvVal ->
                val items = listOf(
                    getString(R.string.grid_off),
                    getString(R.string.grid_3x3),
                    getString(R.string.grid_golden),
                    getString(R.string.grid_diagonal)
                )
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_grid),
                    items = items,
                    selectedIndex = prefs.gridMode.id
                ) { which ->
                    prefs.gridMode = GridMode.fromId(which)
                    tvVal.text = items[which]
                }
            }
        )
        cardCapture.addView(SahlUi.divider(this))
        cardCapture.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_horizon_level),
                initial = prefs.horizonLevel,
                iconRes = R.drawable.ic_level
            ) { prefs.horizonLevel = it }
        )
        cardCapture.addView(SahlUi.divider(this))
        val isAr = SahlUi.isArabic(this)
        cardCapture.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_photo_look),
                initialValue = prefs.photoLook.label(isAr),
                iconRes = R.drawable.ic_looks
            ) { tvVal ->
                val items = PhotoLook.entries.map { it.label(isAr) }
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_photo_look),
                    items = items,
                    selectedIndex = prefs.photoLook.id
                ) { which ->
                    prefs.photoLook = PhotoLook.fromId(which)
                    tvVal.text = items[which]
                }
            }
        )
        cardCapture.addView(SahlUi.divider(this))
        cardCapture.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_doc_finish),
                initialValue = prefs.documentFinish.label(isAr),
                iconRes = R.drawable.ic_aspect
            ) { tvVal ->
                val items = DocumentFinish.entries.map { it.label(isAr) }
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_doc_finish),
                    items = items,
                    selectedIndex = prefs.documentFinish.id
                ) { which ->
                    prefs.documentFinish = DocumentFinish.fromId(which)
                    tvVal.text = items[which]
                }
            }
        )
        cardCapture.addView(SahlUi.divider(this))
        cardCapture.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_volume_key),
                initialValue = when (prefs.volumeKeyAction) {
                    VolumeKeyAction.SHUTTER -> getString(R.string.volume_action_shutter)
                    VolumeKeyAction.ZOOM -> getString(R.string.volume_action_zoom)
                    VolumeKeyAction.OFF -> getString(R.string.volume_action_off)
                }
            ) { tvVal ->
                val items = listOf(
                    getString(R.string.volume_action_shutter),
                    getString(R.string.volume_action_zoom),
                    getString(R.string.volume_action_off)
                )
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_volume_key),
                    items = items,
                    selectedIndex = prefs.volumeKeyAction.id
                ) { which ->
                    prefs.volumeKeyAction = VolumeKeyAction.fromId(which)
                    tvVal.text = items[which]
                }
            }
        )
        cardCapture.addView(SahlUi.divider(this))
        cardCapture.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_mirror_front),
                initial = prefs.mirrorFront,
                iconRes = R.drawable.ic_flip_camera
            ) { prefs.mirrorFront = it }
        )
        cardCapture.addView(SahlUi.divider(this))
        cardCapture.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_shutter_sound),
                initial = prefs.shutterSound
            ) { prefs.shutterSound = it }
        )
        content.addView(cardCapture)

        // Section 2: Video & Stabilization
        content.addView(SahlUi.sectionTitle(this, SahlUi.tr(this, "Video & Stabilization", "الفيديو والتثبيت")))
        val cardVideo = SahlUi.card(this)
        cardVideo.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_video_quality),
                initialValue = when (prefs.videoResolution) {
                    VideoResolution.HD_720P -> getString(R.string.video_720p)
                    VideoResolution.FHD_1080P -> getString(R.string.video_1080p)
                    VideoResolution.UHD_4K -> getString(R.string.video_4k)
                },
                iconRes = R.drawable.ic_aspect
            ) { tvVal ->
                val items = listOf(
                    getString(R.string.video_720p),
                    getString(R.string.video_1080p),
                    getString(R.string.video_4k)
                )
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_video_quality),
                    items = items,
                    selectedIndex = prefs.videoResolution.id
                ) { which ->
                    prefs.videoResolution = VideoResolution.fromId(which)
                    tvVal.text = items[which]
                }
            }
        )
        cardVideo.addView(SahlUi.divider(this))
        cardVideo.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_video_stab),
                initial = prefs.videoStabilization
            ) { prefs.videoStabilization = it }
        )
        cardVideo.addView(SahlUi.divider(this))
        cardVideo.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_video_fps60),
                initial = prefs.videoFps60
            ) { prefs.videoFps60 = it }
        )
        content.addView(cardVideo)

        // Section 3: Privacy & Storage
        content.addView(SahlUi.sectionTitle(this, SahlUi.tr(this, "Privacy & Storage", "الخصوصية والتخزين")))
        val cardPrivacy = SahlUi.card(this)
        cardPrivacy.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_strip_metadata),
                initial = prefs.stripMetadata,
                iconRes = R.drawable.ic_shield_exif
            ) { prefs.stripMetadata = it }
        )
        cardPrivacy.addView(SahlUi.divider(this))
        cardPrivacy.addView(
            SahlUi.toggleRow(
                c = this,
                label = getString(R.string.setting_save_location),
                initial = prefs.saveLocation
            ) { checked ->
                if (checked && ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 201)
                }
                prefs.saveLocation = checked
                healthSummaryView?.text = CameraHealthCheck.summaryText(this)
            }
        )
        cardPrivacy.addView(SahlUi.divider(this))
        cardPrivacy.addView(
            SahlUi.choiceRow(
                c = this,
                label = getString(R.string.setting_save_folder),
                initialValue = if (prefs.saveFolder == SaveFolder.SAHL_CAMERA) {
                    getString(R.string.folder_sahl)
                } else {
                    getString(R.string.folder_camera)
                }
            ) { tvVal ->
                val items = listOf(
                    getString(R.string.folder_sahl),
                    getString(R.string.folder_camera)
                )
                SahlUi.showBottomSheetPicker(
                    c = this,
                    title = getString(R.string.setting_save_folder),
                    items = items,
                    selectedIndex = prefs.saveFolder.id
                ) { which ->
                    prefs.saveFolder = SaveFolder.fromId(which)
                    tvVal.text = items[which]
                }
            }
        )
        cardPrivacy.addView(SahlUi.divider(this))
        cardPrivacy.addView(
            SahlUi.choiceRow(
                c = this,
                label = SahlUi.tr(this, "Export Settings (JSON)", "تصدير الإعدادات (JSON)"),
                initialValue = CameraBackup.DEFAULT_BACKUP_FILENAME,
                iconRes = R.drawable.ic_download
            ) { launchExportDocument() }
        )
        cardPrivacy.addView(SahlUi.divider(this))
        cardPrivacy.addView(
            SahlUi.choiceRow(
                c = this,
                label = SahlUi.tr(this, "Import Settings (JSON)", "استيراد الإعدادات (JSON)"),
                initialValue = SahlUi.tr(this, "Restore from backup file", "الاستعادة من ملف نسخة احتياطية"),
                iconRes = R.drawable.ic_history
            ) { launchImportDocument() }
        )
        content.addView(cardPrivacy)

        // Section 4: Sahl Suite & Updates
        content.addView(SahlUi.sectionTitle(this, SahlUi.tr(this, "Sahl Suite & Updates", "تطبيقات سهل والتحديثات")))
        val cardSuite = SahlUi.card(this)

        val setupRow = SahlUi.choiceRow(
            c = this,
            label = SahlUi.tr(this, "Setup & Permissions", "الإعداد والأذونات"),
            initialValue = CameraHealthCheck.summaryText(this),
            iconRes = R.drawable.ic_settings
        ) { tvVal ->
            healthSummaryView = tvVal
            openHealthSheet()
        }
        // Keep reference to value TextView for onResume refresh
        val setupTextCol = setupRow.getChildAt(1) as? LinearLayout
        healthSummaryView = setupTextCol?.getChildAt(1) as? TextView
        cardSuite.addView(setupRow)
        cardSuite.addView(SahlUi.divider(this))

        val updateHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(SahlUi.dp(this@SettingsActivity, 4f), SahlUi.dp(this@SettingsActivity, 12f), SahlUi.dp(this@SettingsActivity, 4f), SahlUi.dp(this@SettingsActivity, 12f))
        }
        val updateInfo = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = SahlUi.dp(this@SettingsActivity, 12f)
            }
        }
        val updateTitle = TextView(this).apply {
            text = getString(R.string.setting_updates)
            textSize = 15f
            setTextColor(textPrimary)
            SahlUi.applyFont(this, bold = true)
        }
        val updateSub = TextView(this).apply {
            text = getString(R.string.version_label, BuildConfig.VERSION_NAME)
            textSize = 13f
            setTextColor(textSecondary)
            SahlUi.applyFont(this)
            setPadding(0, SahlUi.dp(this@SettingsActivity, 2f), 0, 0)
        }
        updateInfo.addView(updateTitle)
        updateInfo.addView(updateSub)

        val checkBtn = SahlUi.pillButton(
            c = this,
            label = Updater.checkText(this),
            style = SahlUi.PillStyle.TONAL
        ) {
            updateSub.text = Updater.checkingText(this)
            Thread {
                val rel = Updater.fetchNewer()
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (rel != null) {
                        updateSub.text = Updater.availableText(this, rel)
                        SahlUi.sahlAlertDialog(
                            c = this,
                            title = Updater.availableText(this, rel),
                            message = rel.notes.ifBlank { Updater.updateNowText(this) },
                            positiveText = Updater.updateNowText(this),
                            onPositive = { Updater.downloadAndInstall(this, rel) },
                            negativeText = getString(android.R.string.cancel)
                        )
                    } else {
                        updateSub.text = Updater.upToDateText(this)
                        Toast.makeText(this, Updater.upToDateText(this), Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }
        updateHeader.addView(updateInfo)
        updateHeader.addView(checkBtn)
        cardSuite.addView(updateHeader)
        content.addView(cardSuite)
        content.addView(SahlUi.sectionTitle(this, getString(R.string.union_title)))
        content.addView(SahlUi.card(this).apply {
            addView(SahlUnionApps.strip(this@SettingsActivity, textSecondary))
        })

        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    override fun onResume() {
        super.onResume()
        healthSummaryView?.text = CameraHealthCheck.summaryText(this)
        healthSheet?.refresh()
    }

    override fun onDestroy() {
        healthSheet?.dismiss()
        healthSheet = null
        super.onDestroy()
    }

    private fun openHealthSheet() {
        val sheet = healthSheet ?: CameraHealthSheet(
            activity = this,
            requestPermissions = { perms -> healthPermissionLauncher.launch(perms) },
            onDismissed = {
                healthSheet = null
                healthSummaryView?.text = CameraHealthCheck.summaryText(this)
            }
        ).also { healthSheet = it }
        sheet.show()
    }

    private fun launchExportDocument() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, CameraBackup.DEFAULT_BACKUP_FILENAME)
        }
        try {
            exportBackupLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                SahlUi.tr(this, "No document picker available", "لا يتوفر منتقي ملفات"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun launchImportDocument() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "*/*"))
        }
        try {
            importBackupLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                SahlUi.tr(this, "No document picker available", "لا يتوفر منتقي ملفات"),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun exportSettingsToUri(uri: Uri) {
        val appCtx = applicationContext
        Thread {
            val ok = try {
                val payload = CameraBackup.exportToJson(appCtx)
                val out = try {
                    appCtx.contentResolver.openOutputStream(uri, "wt")
                } catch (_: Exception) {
                    null
                } ?: appCtx.contentResolver.openOutputStream(uri)
                if (out != null) {
                    out.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                    true
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                val msg = if (ok) {
                    SahlUi.tr(this, "Settings exported", "تم تصدير الإعدادات")
                } else {
                    SahlUi.tr(this, "Could not export settings", "تعذر تصدير الإعدادات")
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    private fun importSettingsFromUri(uri: Uri) {
        val appCtx = applicationContext
        Thread {
            val rawJson = try {
                appCtx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            } catch (_: Exception) {
                null
            }
            val parsed = if (rawJson == null) {
                CameraBackup.ParseResult.Error("Could not read backup file")
            } else {
                CameraBackup.parseBackupJson(rawJson)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (parsed) {
                    is CameraBackup.ParseResult.Error -> {
                        Toast.makeText(
                            this,
                            SahlUi.tr(
                                this,
                                "Invalid backup file: ${parsed.reason}",
                                "ملف النسخة الاحتياطية غير صالح"
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    is CameraBackup.ParseResult.Success -> {
                        val count = parsed.entries.size
                        SahlUi.sahlAlertDialog(
                            c = this,
                            title = SahlUi.tr(this, "Import Settings", "استيراد الإعدادات"),
                            message = SahlUi.tr(
                                this,
                                "Restore $count camera settings from this backup? Existing settings will be replaced.",
                                "استعادة $count من إعدادات الكاميرا من هذه النسخة الاحتياطية؟ سيتم استبدال الإعدادات الحالية."
                            ),
                            positiveText = SahlUi.tr(this, "Import", "استيراد"),
                            onPositive = { applyImportedEntries(parsed.entries) },
                            negativeText = getString(android.R.string.cancel)
                        )
                    }
                }
            }
        }.start()
    }

    private fun applyImportedEntries(entries: Map<String, Any>) {
        val appCtx = applicationContext
        Thread {
            val restoredCount = try {
                val sp = appCtx.getSharedPreferences(CameraBackup.PREFS_NAME, MODE_PRIVATE)
                CameraBackup.applyParsedToPrefs(sp, entries)
            } catch (_: Exception) {
                -1
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (restoredCount > 0) {
                    Toast.makeText(
                        this,
                        SahlUi.tr(
                            this,
                            "Restored $restoredCount settings",
                            "تمت استعادة $restoredCount من الإعدادات"
                        ),
                        Toast.LENGTH_SHORT
                    ).show()
                    recreate()
                } else {
                    Toast.makeText(
                        this,
                        SahlUi.tr(this, "Could not restore settings", "تعذر استعادة الإعدادات"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }.start()
    }
}
