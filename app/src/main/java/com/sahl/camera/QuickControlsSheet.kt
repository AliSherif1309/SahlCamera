package com.sahl.camera

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.concurrent.ExecutorService

/**
 * Translucent flagship Quick Controls Drawer anchored beneath the top bar (or opened via swipe-down).
 * Keeps the viewfinder uncluttered while making every photographic tool 1 tap away.
 */
object QuickControlsDrawer {
    data class State(
        val mode: CameraMode,
        val aspectRatio: PhotoAspectRatio,
        val timerSeconds: Int,
        val gridMode: GridMode,
        val horizonLevel: Boolean,
        val stripMetadata: Boolean,
        val photoLook: PhotoLook,
        val proEnabled: Boolean,
        val supportsPro: Boolean,
        val videoStabilization: Boolean,
        val supportsStab: Boolean,
        val videoFps60: Boolean,
        val supportsFps60: Boolean,
        val muteVideoAudio: Boolean
    )

    interface Callbacks {
        fun onCycleAspect()
        fun onCycleTimer()
        fun onCycleGrid()
        fun onToggleHorizon()
        fun onToggleCleanExif()
        fun onToggleLooksBar()
        fun onTogglePro()
        fun onOpenQrHistory()
        fun onToggleStab()
        fun onToggleFps()
        fun onToggleMute()
    }

    fun buildDrawerContent(
        activity: Activity,
        state: State,
        callbacks: Callbacks,
        onActionTaken: () -> Unit
    ): LinearLayout {
        val dp = activity.resources.displayMetrics.density
        val hudPanel = SahlUi.color(activity, R.color.sahl_hud_panel)
        val hudEmerald = SahlUi.color(activity, R.color.sahl_hud_emerald)
        val hudChipIdle = SahlUi.color(activity, R.color.sahl_hud_chip_idle)
        val gold = SahlUi.color(activity, R.color.sahl_gold)
        val border = SahlUi.color(activity, R.color.sahl_hud_border)
        val isAr = SahlUi.isArabic(activity)

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = SahlUi.roundedDrawable(
                fillColor = hudPanel,
                radiusPx = 22f * dp,
                strokeColor = border,
                strokeWidthPx = (1 * dp).toInt().coerceAtLeast(1)
            )
            setPadding((12 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }

        fun tile(
            @DrawableRes iconRes: Int,
            title: String,
            value: String,
            active: Boolean,
            onClick: () -> Unit
        ): LinearLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = SahlUi.rippleDrawable(
                c = activity,
                fillColor = if (active) hudEmerald else hudChipIdle,
                radiusDp = 16f,
                strokeColor = if (active) gold else border,
                strokeWidthDp = if (active) 1.25f else 0.75f
            )
            setPadding((6 * dp).toInt(), (9 * dp).toInt(), (6 * dp).toInt(), (9 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = (3 * dp).toInt()
                marginEnd = (3 * dp).toInt()
            }
            isClickable = true
            isFocusable = true
            addView(
                SahlUi.iconView(
                    c = activity,
                    iconRes = iconRes,
                    sizeDp = 18f,
                    tintColor = if (active) gold else Color.WHITE
                )
            )
            addView(TextView(activity).apply {
                text = value
                textSize = 11.5f
                maxLines = 1
                gravity = Gravity.CENTER
                setTextColor(if (active) gold else Color.WHITE)
                SahlUi.applyFont(this, bold = true)
                setPadding(0, (4 * dp).toInt(), 0, 0)
            })
            addView(TextView(activity).apply {
                text = title
                textSize = 9.5f
                maxLines = 1
                gravity = Gravity.CENTER
                setTextColor(Color.argb(175, 255, 255, 255))
                SahlUi.applyFont(this)
            })
            setOnClickListener {
                onClick()
                onActionTaken()
            }
        }

        val gridValue = when (state.gridMode) {
            GridMode.OFF -> activity.getString(R.string.grid_off)
            GridMode.THREE_BY_THREE -> activity.getString(R.string.grid_3x3)
            GridMode.GOLDEN_RATIO -> activity.getString(R.string.grid_golden_short)
            GridMode.DIAGONAL -> activity.getString(R.string.grid_diagonal_short)
        }
        val timerValue = when (state.timerSeconds) {
            3 -> activity.getString(R.string.timer_3s)
            5 -> activity.getString(R.string.timer_5s)
            10 -> activity.getString(R.string.timer_10s)
            else -> activity.getString(R.string.timer_off)
        }

        val row1 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val row2 = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, (7 * dp).toInt(), 0, 0)
        }

        if (state.mode == CameraMode.VIDEO) {
            row1.addView(tile(
                R.drawable.ic_grid,
                activity.getString(R.string.quick_grid),
                gridValue,
                state.gridMode != GridMode.OFF,
                callbacks::onCycleGrid
            ))
            row1.addView(tile(
                R.drawable.ic_level,
                activity.getString(R.string.quick_level),
                if (state.horizonLevel) activity.getString(R.string.flash_on) else activity.getString(R.string.flash_off),
                state.horizonLevel,
                callbacks::onToggleHorizon
            ))
            row1.addView(tile(
                R.drawable.ic_mic_off,
                activity.getString(R.string.quick_audio),
                if (state.muteVideoAudio) activity.getString(R.string.audio_muted) else activity.getString(R.string.audio_on),
                state.muteVideoAudio,
                callbacks::onToggleMute
            ))
            if (state.supportsStab) {
                row2.addView(tile(
                    R.drawable.ic_aspect,
                    activity.getString(R.string.quick_eis),
                    if (state.videoStabilization) activity.getString(R.string.flash_on) else activity.getString(R.string.flash_off),
                    state.videoStabilization,
                    callbacks::onToggleStab
                ))
            }
            if (state.supportsFps60) {
                row2.addView(tile(
                    R.drawable.ic_timer,
                    "FPS",
                    if (state.videoFps60) "60" else "30",
                    state.videoFps60,
                    callbacks::onToggleFps
                ))
            }
            row2.addView(tile(
                R.drawable.ic_shield_exif,
                activity.getString(R.string.quick_clean),
                if (state.stripMetadata) activity.getString(R.string.flash_on) else activity.getString(R.string.flash_off),
                state.stripMetadata,
                callbacks::onToggleCleanExif
            ))
        } else {
            row1.addView(tile(
                R.drawable.ic_aspect,
                activity.getString(R.string.quick_ratio),
                state.aspectRatio.label,
                state.aspectRatio != PhotoAspectRatio.RATIO_4_3,
                callbacks::onCycleAspect
            ))
            if (state.mode == CameraMode.PHOTO) {
                row1.addView(tile(
                    R.drawable.ic_timer,
                    activity.getString(R.string.quick_timer),
                    timerValue,
                    state.timerSeconds > 0,
                    callbacks::onCycleTimer
                ))
            }
            row1.addView(tile(
                R.drawable.ic_grid,
                activity.getString(R.string.quick_grid),
                gridValue,
                state.gridMode != GridMode.OFF,
                callbacks::onCycleGrid
            ))
            row1.addView(tile(
                R.drawable.ic_level,
                activity.getString(R.string.quick_level),
                if (state.horizonLevel) activity.getString(R.string.flash_on) else activity.getString(R.string.flash_off),
                state.horizonLevel,
                callbacks::onToggleHorizon
            ))

            if (state.mode == CameraMode.PHOTO) {
                row2.addView(tile(
                    R.drawable.ic_looks,
                    activity.getString(R.string.quick_looks),
                    state.photoLook.label(isAr),
                    state.photoLook != PhotoLook.NATURAL,
                    callbacks::onToggleLooksBar
                ))
            }
            if (state.supportsPro && state.mode != CameraMode.SCAN) {
                row2.addView(tile(
                    R.drawable.ic_pro,
                    activity.getString(R.string.pro_mode),
                    if (state.proEnabled) activity.getString(R.string.flash_on) else activity.getString(R.string.flash_off),
                    state.proEnabled,
                    callbacks::onTogglePro
                ))
            }
            row2.addView(tile(
                R.drawable.ic_shield_exif,
                activity.getString(R.string.quick_clean),
                if (state.stripMetadata) activity.getString(R.string.flash_on) else activity.getString(R.string.flash_off),
                state.stripMetadata,
                callbacks::onToggleCleanExif
            ))
            row2.addView(tile(
                R.drawable.ic_history,
                activity.getString(R.string.quick_scans),
                "QR",
                false,
                callbacks::onOpenQrHistory
            ))
        }

        panel.addView(row1)
        if (row2.childCount > 0) {
            panel.addView(row2)
        }
        return panel
    }
}

/**
 * Full-screen interactive Document Scan Review modal:
 * - Instant switching between Clean Paper, Crisp B&W, and Original finishes
 * - Rotate 90°
 * - Save directly as JPEG photo OR Export directly as A4 PDF (and optionally open in Sahl PDF)
 */
object DocumentReviewSheet {
    fun show(
        activity: Activity,
        rawBitmap: Bitmap,
        initialFinish: DocumentFinish,
        saveFolder: SaveFolder,
        stripMetadata: Boolean,
        executor: ExecutorService,
        onFinishChanged: (DocumentFinish) -> Unit,
        onPhotoSaved: (Uri) -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            rawBitmap.recycle()
            return
        }

        val dp = activity.resources.displayMetrics.density
        val emerald = SahlUi.color(activity, R.color.sahl_emerald)
        val gold = SahlUi.color(activity, R.color.sahl_gold)
        val hudScrim = SahlUi.color(activity, R.color.sahl_hud_scrim)
        val hudBorder = SahlUi.color(activity, R.color.sahl_hud_border)
        val isAr = SahlUi.isArabic(activity)

        var workingSource: Bitmap = rawBitmap
        var renderedBitmap: Bitmap? = null
        var activeFinish: DocumentFinish = initialFinish
        var renderSeq = 0
        var exportInFlight = false

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
        }

        val imageView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        root.addView(imageView, FrameLayout.LayoutParams(-1, -1))

        val spinner = ProgressBar(activity).apply {
            isIndeterminate = true
            visibility = View.VISIBLE
        }
        root.addView(spinner, FrameLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt(), Gravity.CENTER))

        // Top Bar: Close + Title + Rotate
        val topBar = FrameLayout(activity)
        val closeSize = SahlUi.dp(activity, 42f)
        val btnClose = FrameLayout(activity).apply {
            background = SahlUi.rippleDrawable(activity, hudScrim, 21f, hudBorder, 1f)
            contentDescription = SahlUi.tr(activity, "Discard", "إلغاء")
            addView(
                SahlUi.iconView(activity, R.drawable.ic_back, 20f, Color.WHITE),
                FrameLayout.LayoutParams(SahlUi.dp(activity, 20f), SahlUi.dp(activity, 20f), Gravity.CENTER)
            )
            setOnClickListener { dialog.dismiss() }
        }
        val titlePill = TextView(activity).apply {
            text = activity.getString(R.string.doc_review_title)
            textSize = 14f
            setTextColor(gold)
            SahlUi.applyFont(this, bold = true)
            background = SahlUi.roundedDrawable(hudScrim, 16f * dp, gold, (1 * dp).toInt().coerceAtLeast(1))
            setPadding((14 * dp).toInt(), (6 * dp).toInt(), (14 * dp).toInt(), (6 * dp).toInt())
        }
        val btnRotate = FrameLayout(activity).apply {
            background = SahlUi.rippleDrawable(activity, hudScrim, 21f, hudBorder, 1f)
            contentDescription = activity.getString(R.string.doc_rotate)
            addView(
                SahlUi.iconView(activity, R.drawable.ic_rotate, 20f, Color.WHITE),
                FrameLayout.LayoutParams(SahlUi.dp(activity, 20f), SahlUi.dp(activity, 20f), Gravity.CENTER)
            )
        }
        topBar.addView(btnClose, FrameLayout.LayoutParams(closeSize, closeSize, Gravity.START or Gravity.CENTER_VERTICAL))
        topBar.addView(titlePill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        topBar.addView(btnRotate, FrameLayout.LayoutParams(closeSize, closeSize, Gravity.END or Gravity.CENTER_VERTICAL))
        root.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // Bottom Controls: Finish chips + Save Photo / Export PDF buttons
        val bottomBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.argb(215, 10, 14, 13))
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt())
        }

        val finishRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (12 * dp).toInt())
        }
        val finishChips = mutableMapOf<DocumentFinish, TextView>()

        fun styleFinishChips() {
            for ((f, tv) in finishChips) {
                val selected = f == activeFinish
                tv.setTextColor(if (selected) gold else Color.WHITE)
                tv.background = SahlUi.rippleDrawable(
                    c = activity,
                    fillColor = if (selected) emerald else hudScrim,
                    radiusDp = 16f,
                    strokeColor = if (selected) gold else hudBorder,
                    strokeWidthDp = if (selected) 1.25f else 0.75f
                )
            }
        }

        fun renderCurrent() {
            val seq = ++renderSeq
            val src = workingSource
            val finish = activeFinish
            spinner.visibility = View.VISIBLE
            try {
                executor.execute {
                    val out = try {
                        DocumentScanner.renderFinish(src, finish)
                    } catch (_: Exception) {
                        null
                    }
                    activity.runOnUiThread {
                        if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) {
                            return@runOnUiThread
                        }
                        if (seq != renderSeq) {
                            return@runOnUiThread
                        }
                        spinner.visibility = View.GONE
                        if (out != null) {
                            renderedBitmap = out
                            imageView.setImageBitmap(out)
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                spinner.visibility = View.GONE
            }
        }

        for (finish in DocumentFinish.entries) {
            val chip = TextView(activity).apply {
                text = finish.label(isAr)
                textSize = 12.5f
                SahlUi.applyFont(this, bold = true)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    marginStart = (4 * dp).toInt()
                    marginEnd = (4 * dp).toInt()
                }
                setOnClickListener {
                    if (exportInFlight || activeFinish == finish) return@setOnClickListener
                    activeFinish = finish
                    onFinishChanged(finish)
                    styleFinishChips()
                    renderCurrent()
                }
            }
            finishChips[finish] = chip
            finishRow.addView(chip)
        }
        styleFinishChips()

        btnRotate.setOnClickListener {
            if (exportInFlight) return@setOnClickListener
            val src = workingSource
            val m = Matrix().apply { postRotate(90f) }
            try {
                val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false)
                workingSource = rotated
                renderCurrent()
            } catch (_: OutOfMemoryError) { }
        }

        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        lateinit var btnSavePhoto: TextView
        lateinit var btnExportPdf: TextView

        fun setExportBusy(busy: Boolean) {
            exportInFlight = busy
            spinner.visibility = if (busy) View.VISIBLE else View.GONE
            btnSavePhoto.isEnabled = !busy
            btnExportPdf.isEnabled = !busy
            btnRotate.isEnabled = !busy
            btnSavePhoto.alpha = if (busy) 0.6f else 1f
            btnExportPdf.alpha = if (busy) 0.6f else 1f
        }

        btnSavePhoto = SahlUi.pillButton(
            activity,
            activity.getString(R.string.doc_save_photo),
            SahlUi.PillStyle.TONAL
        ) {
            if (exportInFlight) return@pillButton
            val bmp = renderedBitmap ?: workingSource
            setExportBusy(true)
            try {
                executor.execute {
                    val uri = HdEnhancer.saveBitmapToMediaStore(
                        context = activity,
                        bmp = bmp,
                        folder = saveFolder,
                        stripMetadata = stripMetadata
                    )
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        setExportBusy(false)
                        if (uri != null) {
                            onPhotoSaved(uri)
                            Toast.makeText(activity, activity.getString(R.string.saved_photo), Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) dialog.dismiss()
                        } else {
                            Toast.makeText(activity, activity.getString(R.string.capture_failed), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                setExportBusy(false)
            }
        }
        btnExportPdf = SahlUi.pillButton(
            activity,
            activity.getString(R.string.doc_export_pdf),
            SahlUi.PillStyle.PRIMARY
        ) {
            if (exportInFlight) return@pillButton
            val bmp = renderedBitmap ?: workingSource
            setExportBusy(true)
            try {
                executor.execute {
                    val pdfUri = DocumentScanner.exportBitmapAsPdf(activity, bmp)
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        setExportBusy(false)
                        if (pdfUri != null) {
                            Toast.makeText(activity, activity.getString(R.string.doc_pdf_saved), Toast.LENGTH_SHORT).show()
                            openOrOfferPdf(activity, pdfUri)
                            if (dialog.isShowing) dialog.dismiss()
                        } else {
                            Toast.makeText(activity, activity.getString(R.string.doc_pdf_failed), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                setExportBusy(false)
            }
        }
        actionRow.addView(btnSavePhoto, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = (8 * dp).toInt() })
        actionRow.addView(btnExportPdf, LinearLayout.LayoutParams(0, -2, 1f))

        bottomBox.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(finishRow)
        }, LinearLayout.LayoutParams(-2, -2))
        bottomBox.addView(actionRow, LinearLayout.LayoutParams(-1, -2))
        root.addView(bottomBox, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        val baseH = SahlUi.dp(activity, 14f)
        val baseTop = SahlUi.dp(activity, 12f)
        val baseBot = SahlUi.dp(activity, 16f)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val topSafe = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val navSafe = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            topBar.setPadding(baseH + topSafe.left, baseTop + topSafe.top, baseH + topSafe.right, SahlUi.dp(activity, 8f))
            bottomBox.setPadding(baseH + navSafe.left, SahlUi.dp(activity, 12f), baseH + navSafe.right, baseBot + navSafe.bottom)
            insets
        }

        dialog.setOnDismissListener {
            renderSeq++
            imageView.setImageDrawable(null)
            renderedBitmap = null
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            WindowCompat.setDecorFitsSystemWindows(this, false)
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            @Suppress("DEPRECATION")
            statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            navigationBarColor = Color.TRANSPARENT
            WindowInsetsControllerCompat(this, decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }

        dialog.show()
        ViewCompat.requestApplyInsets(root)
        renderCurrent()
    }

    fun openOrOfferPdf(activity: Activity, pdfUri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(pdfUri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // Prefer Sahl PDF if installed
        val sahlPdfPackages = listOf("com.sahl.pdf", "com.aly.sahlpdf")
        for (pkg in sahlPdfPackages) {
            try {
                val pkgIntent = Intent(intent).setPackage(pkg)
                if (pkgIntent.resolveActivity(activity.packageManager) != null) {
                    activity.startActivity(pkgIntent)
                    return
                }
            } catch (_: Exception) { }
        }
        try {
            activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.doc_open_pdf)))
        } catch (_: Exception) { }
    }
}
