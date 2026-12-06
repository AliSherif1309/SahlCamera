package com.sahl.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class SettingsActivity : ComponentActivity() {
    private lateinit var prefs: Prefs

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
                },
                iconRes = R.drawable.ic_grid
            ) { tvVal ->
                val items = listOf(
                    getString(R.string.grid_off),
                    getString(R.string.grid_3x3),
                    getString(R.string.grid_golden)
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
        content.addView(cardPrivacy)

        // Section 4: Sahl Suite & Updates
        content.addView(SahlUi.sectionTitle(this, SahlUi.tr(this, "Sahl Suite & Updates", "تطبيقات سهل والتحديثات")))
        val cardSuite = SahlUi.card(this)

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
        cardSuite.addView(SahlUi.divider(this))
        cardSuite.addView(SahlUnionApps.strip(this, textSecondary))
        content.addView(cardSuite)

        root.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }
}
