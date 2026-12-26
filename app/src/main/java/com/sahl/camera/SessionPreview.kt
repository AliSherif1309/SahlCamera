package com.sahl.camera

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.util.LruCache
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.exifinterface.media.ExifInterface
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class SessionItem(val uri: Uri, val isVideo: Boolean)

/**
 * Lightweight full-screen modal session viewer used as fallback when Sahl Gallery is not installed.
 * Decodes images asynchronously with EXIF orientation and screen-capped downsampling.
 */
object SessionPreview {

    @SuppressLint("ClickableViewAccessibility")
    fun show(
        activity: Activity,
        sessionItems: MutableList<SessionItem>,
        executor: ExecutorService,
        onSessionChanged: () -> Unit = {}
    ) {
        if (sessionItems.isEmpty() || activity.isFinishing || activity.isDestroyed) return

        val emerald = SahlUi.color(activity, R.color.sahl_emerald)
        val gold = SahlUi.color(activity, R.color.sahl_gold)
        val hudScrim = SahlUi.color(activity, R.color.sahl_hud_scrim)
        val hudBorder = SahlUi.color(activity, R.color.sahl_hud_border)
        val danger = SahlUi.color(activity, R.color.sahl_danger)

        val dm = activity.resources.displayMetrics
        val maxDecodeW = dm.widthPixels.coerceAtLeast(720)
        val maxDecodeH = dm.heightPixels.coerceAtLeast(1280)

        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheSizeKb = minOf(16 * 1024, (maxMemKb / 16).coerceAtLeast(4 * 1024))
        val cache = object : LruCache<String, Bitmap>(cacheSizeKb) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                (value.allocationByteCount / 1024).coerceAtLeast(1)
        }

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        var currentIndex = 0
        val loadGen = AtomicLong(0L)

        val root = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
        }

        val imageView = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
        }
        var currentScale = 1f
        var panX = 0f
        var panY = 0f
        fun resetZoom() {
            currentScale = 1f
            panX = 0f
            panY = 0f
            imageView.scaleX = 1f
            imageView.scaleY = 1f
            imageView.translationX = 0f
            imageView.translationY = 0f
        }
        fun applyZoomTransform() {
            val maxPanX = (imageView.width * (currentScale - 1f)) * 0.5f
            val maxPanY = (imageView.height * (currentScale - 1f)) * 0.5f
            panX = panX.coerceIn(-maxPanX, maxPanX)
            panY = panY.coerceIn(-maxPanY, maxPanY)
            imageView.scaleX = currentScale
            imageView.scaleY = currentScale
            imageView.translationX = panX
            imageView.translationY = panY
        }
        root.addView(
            imageView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val loadingSpinner = ProgressBar(activity).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        root.addView(
            loadingSpinner,
            FrameLayout.LayoutParams(
                SahlUi.dp(activity, 40f),
                SahlUi.dp(activity, 40f),
                Gravity.CENTER
            )
        )

        val playPill = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SahlUi.rippleDrawable(
                c = activity,
                fillColor = emerald,
                radiusDp = 28f,
                strokeColor = gold,
                strokeWidthDp = 1.5f
            )
            setPadding(
                SahlUi.dp(activity, 20f),
                SahlUi.dp(activity, 12f),
                SahlUi.dp(activity, 22f),
                SahlUi.dp(activity, 12f)
            )
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            addView(
                SahlUi.iconView(
                    activity,
                    R.drawable.ic_play,
                    sizeDp = 22f,
                    tintColor = Color.WHITE,
                    contentDesc = null
                ).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = SahlUi.dp(activity, 8f)
                }
            )
            addView(TextView(activity).apply {
                text = SahlUi.tr(activity, "Play", "تشغيل")
                textSize = 15f
                isSingleLine = true
                maxLines = 1
                setTextColor(Color.WHITE)
                SahlUi.applyFont(this, bold = true)
            })
        }
        root.addView(
            playPill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        // Subtle prev / next tap controls
        fun navArrowButton(isPrev: Boolean, onClick: () -> Unit): FrameLayout {
            val sz = SahlUi.dp(activity, 42f)
            return FrameLayout(activity).apply {
                background = SahlUi.rippleDrawable(
                    c = activity,
                    fillColor = hudScrim,
                    radiusDp = 21f,
                    strokeColor = hudBorder,
                    strokeWidthDp = 1f
                )
                isClickable = true
                isFocusable = true
                contentDescription = if (isPrev) {
                    SahlUi.tr(activity, "Previous", "السابق")
                } else {
                    SahlUi.tr(activity, "Next", "التالي")
                }
                addView(
                    SahlUi.iconView(
                        activity,
                        R.drawable.ic_chevron_right,
                        sizeDp = 22f,
                        tintColor = Color.WHITE
                    ).apply {
                        if (isPrev) rotation = 180f
                    },
                    FrameLayout.LayoutParams(
                        SahlUi.dp(activity, 22f),
                        SahlUi.dp(activity, 22f),
                        Gravity.CENTER
                    )
                )
                setOnClickListener { onClick() }
                layoutParams = FrameLayout.LayoutParams(
                    sz,
                    sz,
                    (if (isPrev) Gravity.LEFT else Gravity.RIGHT) or Gravity.CENTER_VERTICAL
                ).apply {
                    val m = SahlUi.dp(activity, 12f)
                    if (isPrev) leftMargin = m else rightMargin = m
                }
            }
        }

        // Top bar: close button + centered "1 / N" counter pill
        val topBar = FrameLayout(activity)
        val closeSize = SahlUi.dp(activity, 42f)
        val btnClose = FrameLayout(activity).apply {
            background = SahlUi.rippleDrawable(
                c = activity,
                fillColor = hudScrim,
                radiusDp = 21f,
                strokeColor = hudBorder,
                strokeWidthDp = 1f
            )
            isClickable = true
            isFocusable = true
            contentDescription = SahlUi.tr(activity, "Close", "إغلاق")
            addView(
                SahlUi.iconView(activity, R.drawable.ic_back, sizeDp = 20f, tintColor = Color.WHITE),
                FrameLayout.LayoutParams(
                    SahlUi.dp(activity, 20f),
                    SahlUi.dp(activity, 20f),
                    Gravity.CENTER
                )
            )
            setOnClickListener { dialog.dismiss() }
        }
        topBar.addView(
            btnClose,
            FrameLayout.LayoutParams(closeSize, closeSize, Gravity.START or Gravity.CENTER_VERTICAL)
        )

        val counterPill = TextView(activity).apply {
            textSize = 13.5f
            isSingleLine = true
            maxLines = 1
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            SahlUi.applyFont(this, bold = true)
            background = SahlUi.roundedDrawable(
                fillColor = hudScrim,
                radiusPx = SahlUi.dpF(activity, 16f),
                strokeColor = gold,
                strokeWidthPx = SahlUi.dp(activity, 1f).coerceAtLeast(1)
            )
            setPadding(
                SahlUi.dp(activity, 14f),
                SahlUi.dp(activity, 6f),
                SahlUi.dp(activity, 14f),
                SahlUi.dp(activity, 6f)
            )
        }
        topBar.addView(
            counterPill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        val btnInfo = FrameLayout(activity).apply {
            background = SahlUi.rippleDrawable(
                c = activity,
                fillColor = hudScrim,
                radiusDp = 21f,
                strokeColor = hudBorder,
                strokeWidthDp = 1f
            )
            isClickable = true
            isFocusable = true
            contentDescription = activity.getString(R.string.preview_info)
            addView(
                SahlUi.iconView(activity, R.drawable.ic_info, sizeDp = 20f, tintColor = gold),
                FrameLayout.LayoutParams(
                    SahlUi.dp(activity, 20f),
                    SahlUi.dp(activity, 20f),
                    Gravity.CENTER
                )
            )
        }
        topBar.addView(
            btnInfo,
            FrameLayout.LayoutParams(closeSize, closeSize, Gravity.END or Gravity.CENTER_VERTICAL)
        )

        root.addView(
            topBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        )

        // Compact bottom bar: Share, Open Externally, Delete
        val bottomBar = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SahlUi.roundedDrawable(
                fillColor = hudScrim,
                radiusPx = SahlUi.dpF(activity, 24f),
                strokeColor = hudBorder,
                strokeWidthPx = SahlUi.dp(activity, 1f).coerceAtLeast(1)
            )
            setPadding(
                SahlUi.dp(activity, 10f),
                SahlUi.dp(activity, 8f),
                SahlUi.dp(activity, 10f),
                SahlUi.dp(activity, 8f)
            )
        }

        fun bottomActionChip(label: String, fill: Int, stroke: Int?, onClick: () -> Unit): TextView =
            TextView(activity).apply {
                text = label
                textSize = 13f
                isSingleLine = true
                maxLines = 1
                ellipsize = null
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                SahlUi.applyFont(this, bold = true)
                background = SahlUi.rippleDrawable(
                    c = activity,
                    fillColor = fill,
                    radiusDp = 18f,
                    strokeColor = stroke,
                    strokeWidthDp = 1f
                )
                setPadding(
                    SahlUi.dp(activity, 14f),
                    SahlUi.dp(activity, 9f),
                    SahlUi.dp(activity, 14f),
                    SahlUi.dp(activity, 9f)
                )
                isClickable = true
                isFocusable = true
                setOnClickListener { onClick() }
            }

        lateinit var btnPrev: FrameLayout
        lateinit var btnNext: FrameLayout
        lateinit var btnPdfChip: TextView

        fun showExifInspector(item: SessionItem) {
            if (item.isVideo) return
            try {
                executor.execute {
                    val info = readExifSummary(activity, item.uri)
                    activity.runOnUiThread {
                        if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        val box = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                        }
                        val badgeColor = if (info.hasGps) {
                            SahlUi.color(activity, R.color.sahl_focus_failed)
                        } else {
                            SahlUi.color(activity, R.color.sahl_emerald)
                        }
                        box.addView(TextView(activity).apply {
                            text = if (info.hasGps) {
                                activity.getString(R.string.exif_gps_badge)
                            } else {
                                activity.getString(R.string.exif_clean_badge)
                            }
                            textSize = 12.5f
                            setTextColor(Color.WHITE)
                            SahlUi.applyFont(this, bold = true)
                            background = SahlUi.roundedDrawable(badgeColor, SahlUi.dpF(activity, 12f))
                            setPadding(
                                SahlUi.dp(activity, 12f),
                                SahlUi.dp(activity, 7f),
                                SahlUi.dp(activity, 12f),
                                SahlUi.dp(activity, 7f)
                            )
                            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                                bottomMargin = SahlUi.dp(activity, 10f)
                            }
                        })
                        val textPrimary = SahlUi.color(activity, R.color.sahl_text_primary)
                        val textSecondary = SahlUi.color(activity, R.color.sahl_text_secondary)
                        for ((k, v) in info.rows) {
                            val row = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                setPadding(0, SahlUi.dp(activity, 4f), 0, SahlUi.dp(activity, 4f))
                            }
                            row.addView(TextView(activity).apply {
                                text = k
                                textSize = 13f
                                setTextColor(textSecondary)
                                SahlUi.applyFont(this)
                                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                            })
                            row.addView(TextView(activity).apply {
                                text = v
                                textSize = 13f
                                setTextColor(textPrimary)
                                SahlUi.applyFont(this, bold = true)
                            })
                            box.addView(row)
                        }
                        SahlUi.sahlAlertDialog(
                            c = activity,
                            title = activity.getString(R.string.exif_title),
                            customView = box,
                            positiveText = activity.getString(android.R.string.ok)
                        )
                    }
                }
            } catch (_: RejectedExecutionException) { }
        }

        btnInfo.setOnClickListener {
            sessionItems.getOrNull(currentIndex)?.let { showExifInspector(it) }
        }

        var pdfExportInFlight = false
        fun exportCurrentAsPdf(item: SessionItem) {
            if (item.isVideo || pdfExportInFlight) return
            pdfExportInFlight = true
            btnPdfChip.isEnabled = false
            loadingSpinner.visibility = View.VISIBLE
            try {
                executor.execute {
                    val pdfUri = DocumentScanner.exportImageUriAsPdf(activity, item.uri)
                    activity.runOnUiThread {
                        pdfExportInFlight = false
                        if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        btnPdfChip.isEnabled = true
                        loadingSpinner.visibility = View.GONE
                        if (pdfUri != null) {
                            Toast.makeText(activity, activity.getString(R.string.doc_pdf_saved), Toast.LENGTH_SHORT).show()
                            DocumentReviewSheet.openOrOfferPdf(activity, pdfUri)
                        } else {
                            Toast.makeText(activity, activity.getString(R.string.doc_pdf_failed), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                pdfExportInFlight = false
                btnPdfChip.isEnabled = true
                loadingSpinner.visibility = View.GONE
            }
        }

        fun openExternally(item: SessionItem) {
            val mime = if (item.isVideo) "video/*" else "image/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(item.uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                activity.startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(
                    activity,
                    activity.getString(R.string.no_gallery_app),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        fun shareItem(item: SessionItem) {
            val mime = if (item.isVideo) "video/*" else "image/*"
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                activity.startActivity(
                    Intent.createChooser(sendIntent, SahlUi.tr(activity, "Share", "مشاركة"))
                )
            } catch (_: Exception) { }
        }

        fun renderCurrent() {
            if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return
            if (sessionItems.isEmpty()) {
                dialog.dismiss()
                return
            }
            currentIndex = currentIndex.coerceIn(0, sessionItems.lastIndex)
            val item = sessionItems[currentIndex]
            resetZoom()

            counterPill.text = "${currentIndex + 1} / ${sessionItems.size}"
            playPill.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            btnInfo.visibility = if (item.isVideo) View.GONE else View.VISIBLE
            btnPdfChip.visibility = if (item.isVideo) View.GONE else View.VISIBLE
            playPill.setOnClickListener { openExternally(item) }

            val showArrows = sessionItems.size > 1
            btnPrev.visibility = if (showArrows) View.VISIBLE else View.GONE
            btnNext.visibility = if (showArrows) View.VISIBLE else View.GONE
            btnPrev.isEnabled = currentIndex > 0
            btnPrev.alpha = if (currentIndex > 0) 0.92f else 0.28f
            btnNext.isEnabled = currentIndex < sessionItems.lastIndex
            btnNext.alpha = if (currentIndex < sessionItems.lastIndex) 0.92f else 0.28f

            val cacheKey = item.uri.toString()
            val cached = cache.get(cacheKey)
            if (cached != null && !cached.isRecycled) {
                loadGen.incrementAndGet()
                loadingSpinner.visibility = View.GONE
                imageView.setImageBitmap(cached)
                return
            }

            val gen = loadGen.incrementAndGet()
            imageView.setImageDrawable(null)
            loadingSpinner.visibility = View.VISIBLE

            try {
                executor.execute {
                    val bmp = if (item.isVideo) {
                        loadVideoThumb(activity, item.uri, maxDecodeW, maxDecodeH)
                    } else {
                        decodeOrientedImage(activity, item.uri, maxDecodeW, maxDecodeH)
                    }
                    if (bmp != null) {
                        cache.put(cacheKey, bmp)
                    }
                    activity.runOnUiThread {
                        if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        if (loadGen.get() != gen) return@runOnUiThread
                        loadingSpinner.visibility = View.GONE
                        if (bmp != null && !bmp.isRecycled) {
                            imageView.setImageBitmap(bmp)
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                loadingSpinner.visibility = View.GONE
            }
        }

        fun stepBy(delta: Int) {
            val next = currentIndex + delta
            if (next in 0..sessionItems.lastIndex) {
                currentIndex = next
                renderCurrent()
            }
        }

        btnPrev = navArrowButton(isPrev = true) { stepBy(-1) }
        btnNext = navArrowButton(isPrev = false) { stepBy(1) }
        root.addView(btnPrev)
        root.addView(btnNext)

        fun confirmDeleteCurrent() {
            if (sessionItems.isEmpty()) return
            val item = sessionItems[currentIndex.coerceIn(0, sessionItems.lastIndex)]
            SahlUi.sahlAlertDialog(
                c = activity,
                title = SahlUi.tr(activity, "Delete item?", "حذف العنصر؟"),
                message = SahlUi.tr(
                    activity,
                    "This will permanently delete it from your device.",
                    "سيتم حذفه نهائياً من جهازك."
                ),
                positiveText = SahlUi.tr(activity, "Delete", "حذف"),
                onPositive = {
                    try {
                        executor.execute {
                            val deleted = try {
                                activity.contentResolver.delete(item.uri, null, null) > 0
                            } catch (_: Exception) {
                                false
                            }
                            activity.runOnUiThread {
                                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                                if (deleted) {
                                    cache.remove(item.uri.toString())
                                    val removedIdx = sessionItems.indexOfFirst { it.uri == item.uri }
                                    if (removedIdx >= 0) {
                                        sessionItems.removeAt(removedIdx)
                                    }
                                    onSessionChanged()
                                    if (sessionItems.isEmpty()) {
                                        dialog.dismiss()
                                    } else {
                                        currentIndex = currentIndex.coerceIn(0, sessionItems.lastIndex)
                                        renderCurrent()
                                    }
                                } else {
                                    Toast.makeText(
                                        activity,
                                        SahlUi.tr(activity, "Could not delete item", "تعذر حذف العنصر"),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    } catch (_: RejectedExecutionException) { }
                },
                negativeText = SahlUi.tr(activity, "Cancel", "إلغاء")
            )
        }

        bottomBar.addView(
            bottomActionChip(
                label = SahlUi.tr(activity, "Share", "مشاركة"),
                fill = emerald,
                stroke = gold
            ) {
                sessionItems.getOrNull(currentIndex)?.let { shareItem(it) }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = SahlUi.dp(activity, 8f)
            }
        )

        btnPdfChip = bottomActionChip(
            label = activity.getString(R.string.preview_pdf),
            fill = Color.argb(65, 255, 255, 255),
            stroke = gold
        ) {
            sessionItems.getOrNull(currentIndex)?.let { exportCurrentAsPdf(it) }
        }
        bottomBar.addView(
            btnPdfChip,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = SahlUi.dp(activity, 8f)
            }
        )

        bottomBar.addView(
            bottomActionChip(
                label = SahlUi.tr(activity, "Open", "فتح"),
                fill = Color.argb(65, 255, 255, 255),
                stroke = hudBorder
            ) {
                sessionItems.getOrNull(currentIndex)?.let { openExternally(it) }
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = SahlUi.dp(activity, 8f)
            }
        )

        bottomBar.addView(
            bottomActionChip(
                label = SahlUi.tr(activity, "Delete", "حذف"),
                fill = Color.argb(190, Color.red(danger), Color.green(danger), Color.blue(danger)),
                stroke = null
            ) {
                confirmDeleteCurrent()
            },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val bottomContainer = FrameLayout(activity).apply {
            addView(
                bottomBar,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL
                )
            )
        }
        root.addView(
            bottomContainer,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // Pinch-to-zoom, pan, double-tap zoom, and horizontal swipe gesture detector
        val minSwipePx = SahlUi.dpF(activity, 40f)
        val scaleDetector = ScaleGestureDetector(
            activity,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val item = sessionItems.getOrNull(currentIndex)
                    if (item?.isVideo == true) return false
                    currentScale = (currentScale * detector.scaleFactor).coerceIn(1f, 4f)
                    if (currentScale <= 1.01f) resetZoom() else applyZoomTransform()
                    return true
                }
            }
        )
        val gestureDetector = GestureDetector(
            activity,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    val item = sessionItems.getOrNull(currentIndex)
                    if (item?.isVideo == true) return false
                    if (currentScale > 1.15f) {
                        resetZoom()
                    } else {
                        currentScale = 2.5f
                        panX = 0f
                        panY = 0f
                        applyZoomTransform()
                    }
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (currentScale > 1.05f) {
                        panX -= distanceX
                        panY -= distanceY
                        applyZoomTransform()
                        return true
                    }
                    return false
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (currentScale > 1.05f || e1 == null) return false
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (abs(dx) > abs(dy) && abs(dx) > minSwipePx && abs(velocityX) > 250f) {
                        if (dx < 0) stepBy(1) else stepBy(-1)
                        return true
                    }
                    return false
                }
            }
        )
        imageView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
            true
        }

        // Edge-to-edge WindowInsets for statusBars() & navigationBars()
        val baseHPad = SahlUi.dp(activity, 16f)
        val baseTopPad = SahlUi.dp(activity, 12f)
        val baseBottomPad = SahlUi.dp(activity, 18f)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            topBar.setPadding(
                baseHPad + maxOf(status.left, nav.left),
                baseTopPad + status.top,
                baseHPad + maxOf(status.right, nav.right),
                SahlUi.dp(activity, 8f)
            )
            bottomContainer.setPadding(
                baseHPad + nav.left,
                SahlUi.dp(activity, 8f),
                baseHPad + nav.right,
                baseBottomPad + nav.bottom
            )
            insets
        }

        dialog.setOnDismissListener {
            loadGen.incrementAndGet()
            cache.evictAll()
        }

        dialog.setContentView(root)
        dialog.window?.apply {
            WindowCompat.setDecorFitsSystemWindows(this, false)
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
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

    private data class ExifSummary(val hasGps: Boolean, val rows: List<Pair<String, String>>)

    private fun readExifSummary(activity: Activity, uri: Uri): ExifSummary {
        val rows = mutableListOf<Pair<String, String>>()
        var hasGps = false
        val cr = activity.contentResolver

        try {
            cr.openAssetFileDescriptor(uri, "r")?.use { afd ->
                val bytes = afd.length
                if (bytes > 0) {
                    val mb = bytes.toDouble() / (1024.0 * 1024.0)
                    rows += SahlUi.tr(activity, "File size", "حجم الملف") to
                        String.format(java.util.Locale.US, "%.2f MB", mb)
                }
            }
        } catch (_: Exception) { }

        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val mp = (bounds.outWidth.toLong() * bounds.outHeight.toLong()) / 1_000_000.0
                rows += SahlUi.tr(activity, "Resolution", "الدقة") to
                    String.format(java.util.Locale.US, "%d × %d (%.1f MP)", bounds.outWidth, bounds.outHeight, mp)
            }
        } catch (_: Exception) { }

        try {
            cr.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                hasGps = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) != null &&
                    exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE) != null
                exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let {
                    rows += SahlUi.tr(activity, "Captured", "تاريخ الالتقاط") to it
                }
                val model = listOfNotNull(
                    exif.getAttribute(ExifInterface.TAG_MAKE)?.trim(),
                    exif.getAttribute(ExifInterface.TAG_MODEL)?.trim()
                ).distinct().joinToString(" ")
                if (model.isNotBlank()) {
                    rows += SahlUi.tr(activity, "Camera", "الكاميرا") to model
                }
                val iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                val fNum = exif.getAttribute(ExifInterface.TAG_F_NUMBER)
                val exp = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                val exposureParts = mutableListOf<String>()
                if (!fNum.isNullOrBlank()) exposureParts += "f/$fNum"
                if (exp > 0.0) exposureParts += ProMath.formatShutterNs((exp * 1_000_000_000.0).toLong())
                if (!iso.isNullOrBlank()) exposureParts += "ISO $iso"
                if (exposureParts.isNotEmpty()) {
                    rows += SahlUi.tr(activity, "Exposure", "التعريض") to exposureParts.joinToString(" · ")
                }
            }
        } catch (_: Exception) { }

        return ExifSummary(hasGps = hasGps, rows = rows)
    }

    private fun loadVideoThumb(activity: Activity, uri: Uri, maxW: Int, maxH: Int): Bitmap? = try {
        val targetW = maxW.coerceAtMost(1080)
        val targetH = maxH.coerceAtMost(1080)
        activity.contentResolver.loadThumbnail(uri, Size(targetW, targetH), null)
    } catch (_: Exception) {
        null
    }

    private fun decodeOrientedImage(activity: Activity, uri: Uri, maxW: Int, maxH: Int): Bitmap? {
        val resolver = activity.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
        } catch (_: Exception) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while ((bounds.outWidth / (sampleSize * 2)) >= maxW &&
            (bounds.outHeight / (sampleSize * 2)) >= maxH
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = try {
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } ?: return null

        val orientation = try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return decoded
        }

        return try {
            val rotated = Bitmap.createBitmap(
                decoded,
                0,
                0,
                decoded.width,
                decoded.height,
                matrix,
                true
            )
            if (rotated !== decoded) decoded.recycle()
            rotated
        } catch (_: OutOfMemoryError) {
            decoded
        } catch (_: Exception) {
            decoded
        }
    }
}
