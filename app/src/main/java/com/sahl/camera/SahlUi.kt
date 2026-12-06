package com.sahl.camera

import android.animation.ObjectAnimator
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

object SahlUi {
    enum class PillStyle { PRIMARY, TONAL, OUTLINED }

    @Volatile
    private var cachedRegular: Typeface? = null

    @Volatile
    private var cachedBold: Typeface? = null

    @Volatile
    private var fontResolved = false

    fun color(c: Context, @ColorRes resId: Int): Int = ContextCompat.getColor(c, resId)

    fun dp(c: Context, v: Float): Int = (v * c.resources.displayMetrics.density).toInt()

    fun dpF(c: Context, v: Float): Float = v * c.resources.displayMetrics.density

    fun isArabic(c: Context): Boolean = c.resources.configuration.locales[0].language == "ar"

    fun tr(c: Context, en: String, ar: String): String = if (isArabic(c)) ar else en

    /**
     * Applies Sahl's bundled Thmanyah typeface if present in res/font/, falling back
     * cleanly to sans-serif if font resources are absent or fail to load.
     */
    fun applyFont(tv: TextView, bold: Boolean = false) {
        val ctx = tv.context
        if (!fontResolved) {
            synchronized(this) {
                if (!fontResolved) {
                    val base = loadThmanyah(ctx) ?: Typeface.SANS_SERIF
                    cachedRegular = Typeface.create(base, Typeface.NORMAL)
                    cachedBold = Typeface.create(base, Typeface.BOLD)
                    fontResolved = true
                }
            }
        }
        tv.typeface = if (bold) cachedBold else cachedRegular
    }

    private fun loadThmanyah(c: Context): Typeface? {
        return try {
            val id = c.resources.getIdentifier("thmanyah", "font", c.packageName)
            if (id != 0) ResourcesCompat.getFont(c, id) else null
        } catch (_: Exception) {
            null
        }
    }

    fun roundedDrawable(
        fillColor: Int,
        radiusPx: Float,
        strokeColor: Int? = null,
        strokeWidthPx: Int = 0
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = radiusPx
        if (strokeColor != null && strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }

    fun rippleDrawable(
        c: Context,
        fillColor: Int,
        radiusDp: Float,
        strokeColor: Int? = null,
        strokeWidthDp: Float = 1f,
        rippleColor: Int = Color.argb(45, 255, 255, 255)
    ): RippleDrawable {
        val radiusPx = dpF(c, radiusDp)
        val content = roundedDrawable(
            fillColor = fillColor,
            radiusPx = radiusPx,
            strokeColor = strokeColor,
            strokeWidthPx = if (strokeColor != null) dp(c, strokeWidthDp).coerceAtLeast(1) else 0
        )
        val mask = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = radiusPx
        }
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun iconView(
        c: Context,
        @DrawableRes iconRes: Int,
        sizeDp: Float = 20f,
        tintColor: Int = Color.WHITE,
        contentDesc: String? = null
    ): ImageView = ImageView(c).apply {
        setImageResource(iconRes)
        setColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = contentDesc
        val sz = dp(c, sizeDp)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
    }

    fun pillButton(
        c: Context,
        label: String,
        style: PillStyle = PillStyle.PRIMARY,
        onClick: () -> Unit
    ): TextView {
        val emerald = color(c, R.color.sahl_emerald)
        val onEmerald = color(c, R.color.sahl_on_emerald)
        val emeraldContainer = color(c, R.color.sahl_emerald_container)
        val onEmeraldContainer = color(c, R.color.sahl_on_emerald_container)
        val textPrimary = color(c, R.color.sahl_text_primary)
        val outline = color(c, R.color.sahl_outline)

        val fill: Int
        val fg: Int
        val stroke: Int?
        val ripple: Int
        when (style) {
            PillStyle.PRIMARY -> {
                fill = emerald
                fg = onEmerald
                stroke = null
                ripple = Color.argb(60, 255, 255, 255)
            }
            PillStyle.TONAL -> {
                fill = emeraldContainer
                fg = onEmeraldContainer
                stroke = null
                ripple = Color.argb(40, Color.red(emerald), Color.green(emerald), Color.blue(emerald))
            }
            PillStyle.OUTLINED -> {
                fill = Color.TRANSPARENT
                fg = textPrimary
                stroke = outline
                ripple = Color.argb(35, Color.red(emerald), Color.green(emerald), Color.blue(emerald))
            }
        }

        return TextView(c).apply {
            text = label
            textSize = 14.5f
            gravity = Gravity.CENTER
            setTextColor(fg)
            applyFont(this, bold = true)
            background = rippleDrawable(
                c = c,
                fillColor = fill,
                radiusDp = 22f,
                strokeColor = stroke,
                strokeWidthDp = 1.25f,
                rippleColor = ripple
            )
            minHeight = dp(c, 42f)
            setPadding(dp(c, 18f), dp(c, 10f), dp(c, 18f), dp(c, 10f))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    fun sectionTitle(c: Context, title: String): TextView = TextView(c).apply {
        text = title
        textSize = 12.5f
        letterSpacing = 0.04f
        setTextColor(color(c, R.color.sahl_gold_text))
        applyFont(this, bold = true)
        setPadding(dp(c, 6f), dp(c, 6f), dp(c, 6f), dp(c, 8f))
    }

    fun card(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedDrawable(
            fillColor = color(c, R.color.sahl_surface_card),
            radiusPx = dpF(c, 20f),
            strokeColor = color(c, R.color.sahl_outline),
            strokeWidthPx = dp(c, 1f).coerceAtLeast(1)
        )
        setPadding(dp(c, 16f), dp(c, 4f), dp(c, 16f), dp(c, 4f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(c, 16f)
        }
    }

    fun divider(c: Context): View = View(c).apply {
        setBackgroundColor(color(c, R.color.sahl_divider))
        layoutParams = LinearLayout.LayoutParams(-1, dp(c, 1f).coerceAtLeast(1))
    }

    class SahlToggleView(context: Context) : FrameLayout(context) {
        private val trackWidth = dp(context, 48f)
        private val trackHeight = dp(context, 28f)
        private val thumbSize = dp(context, 22f)
        private val inset = dp(context, 3f)

        private val trackBg = GradientDrawable().apply {
            cornerRadius = trackHeight / 2f
        }
        private val thumbBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
        }
        private val thumbView = View(context).apply {
            background = thumbBg
        }

        private var checked = false
        private var listener: ((Boolean) -> Unit)? = null

        var isChecked: Boolean
            get() = checked
            set(value) {
                setChecked(value, animate = false)
            }

        init {
            background = trackBg
            layoutParams = LinearLayout.LayoutParams(trackWidth, trackHeight)
            addView(
                thumbView,
                LayoutParams(thumbSize, thumbSize, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                    marginStart = inset
                }
            )
            applyVisuals(animate = false)
        }

        fun setOnCheckedChangeListener(onChanged: (Boolean) -> Unit) {
            listener = onChanged
        }

        fun toggle() {
            setChecked(!checked, animate = true)
            listener?.invoke(checked)
        }

        fun setChecked(value: Boolean, animate: Boolean) {
            if (checked == value && animate) return
            checked = value
            applyVisuals(animate)
        }

        private fun applyVisuals(animate: Boolean) {
            val emerald = color(context, R.color.sahl_emerald)
            val gold = color(context, R.color.sahl_gold)
            val offTrack = color(context, R.color.sahl_switch_track_off)
            val offThumb = color(context, R.color.sahl_switch_thumb_off)

            if (checked) {
                trackBg.setColor(emerald)
                trackBg.setStroke(dp(context, 1.25f).coerceAtLeast(1), gold)
                thumbBg.setColor(Color.WHITE)
                thumbBg.setStroke(dp(context, 1f).coerceAtLeast(1), gold)
            } else {
                trackBg.setColor(offTrack)
                trackBg.setStroke(0, Color.TRANSPARENT)
                thumbBg.setColor(offThumb)
                thumbBg.setStroke(0, Color.TRANSPARENT)
            }

            val travel = (trackWidth - thumbSize - inset * 2).toFloat()
            val isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
            val targetX = if (checked) (if (isRtl) -travel else travel) else 0f
            if (animate) {
                ObjectAnimator.ofFloat(thumbView, View.TRANSLATION_X, targetX).apply {
                    duration = 160L
                    interpolator = DecelerateInterpolator()
                    start()
                }
            } else {
                thumbView.translationX = targetX
            }
        }
    }

    fun toggleRow(
        c: Context,
        label: String,
        initial: Boolean,
        subtitle: String? = null,
        @DrawableRes iconRes: Int? = null,
        onChanged: (Boolean) -> Unit
    ): LinearLayout {
        val textPrimary = color(c, R.color.sahl_text_primary)
        val textSecondary = color(c, R.color.sahl_text_secondary)
        val emerald = color(c, R.color.sahl_emerald)

        val toggle = SahlToggleView(c).apply {
            isChecked = initial
            setOnCheckedChangeListener(onChanged)
        }

        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleDrawable(
                c = c,
                fillColor = Color.TRANSPARENT,
                radiusDp = 12f,
                rippleColor = Color.argb(28, Color.red(emerald), Color.green(emerald), Color.blue(emerald))
            )
            setPadding(dp(c, 4f), dp(c, 13f), dp(c, 4f), dp(c, 13f))
            isClickable = true
            isFocusable = true
            setOnClickListener { toggle.toggle() }
        }

        if (iconRes != null) {
            row.addView(
                iconView(c, iconRes, sizeDp = 20f, tintColor = emerald, contentDesc = null).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(c, 12f)
                }
            )
        }

        val textCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(c, 12f)
            }
        }
        textCol.addView(TextView(c).apply {
            text = label
            textSize = 15f
            setTextColor(textPrimary)
            applyFont(this)
        })
        if (!subtitle.isNullOrBlank()) {
            textCol.addView(TextView(c).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(textSecondary)
                applyFont(this)
                setPadding(0, dp(c, 2f), 0, 0)
            })
        }

        row.addView(textCol)
        row.addView(toggle)
        return row
    }

    fun choiceRow(
        c: Context,
        label: String,
        initialValue: String,
        @DrawableRes iconRes: Int? = null,
        onClick: (TextView) -> Unit
    ): LinearLayout {
        val textPrimary = color(c, R.color.sahl_text_primary)
        val textSecondary = color(c, R.color.sahl_text_secondary)
        val emerald = color(c, R.color.sahl_emerald)

        val tvValue = TextView(c).apply {
            text = initialValue
            textSize = 13f
            setTextColor(emerald)
            applyFont(this, bold = true)
            setPadding(0, dp(c, 2f), 0, 0)
        }

        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rippleDrawable(
                c = c,
                fillColor = Color.TRANSPARENT,
                radiusDp = 12f,
                rippleColor = Color.argb(28, Color.red(emerald), Color.green(emerald), Color.blue(emerald))
            )
            setPadding(dp(c, 4f), dp(c, 13f), dp(c, 4f), dp(c, 13f))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick(tvValue) }
        }

        if (iconRes != null) {
            row.addView(
                iconView(c, iconRes, sizeDp = 20f, tintColor = emerald, contentDesc = null).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(c, 12f)
                }
            )
        }

        val textCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginEnd = dp(c, 8f)
            }
            addView(TextView(c).apply {
                text = label
                textSize = 15f
                setTextColor(textPrimary)
                applyFont(this)
            })
            addView(tvValue)
        }

        row.addView(textCol)
        row.addView(iconView(c, R.drawable.ic_chevron_right, sizeDp = 20f, tintColor = textSecondary, contentDesc = null))
        return row
    }

    fun showBottomSheetPicker(
        c: Context,
        title: String,
        items: List<String>,
        selectedIndex: Int,
        onSelected: (Int) -> Unit
    ): Dialog {
        val dialog = Dialog(c)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val surfaceCard = color(c, R.color.sahl_surface_card)
        val outline = color(c, R.color.sahl_outline)
        val emerald = color(c, R.color.sahl_emerald)
        val emeraldContainer = color(c, R.color.sahl_emerald_container)
        val onEmeraldContainer = color(c, R.color.sahl_on_emerald_container)
        val gold = color(c, R.color.sahl_gold)
        val textPrimary = color(c, R.color.sahl_text_primary)

        val baseBottomPad = dp(c, 20f)
        val sheet = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            val r = dpF(c, 24f)
            background = GradientDrawable().apply {
                setColor(surfaceCard)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(dp(c, 1f).coerceAtLeast(1), outline)
            }
            setPadding(dp(c, 20f), dp(c, 12f), dp(c, 20f), baseBottomPad)
        }

        ViewCompat.setOnApplyWindowInsetsListener(sheet) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(dp(c, 20f) + nav.left, dp(c, 12f), dp(c, 20f) + nav.right, baseBottomPad + nav.bottom)
            insets
        }

        // Drag handle
        sheet.addView(
            View(c).apply {
                background = roundedDrawable(outline, dpF(c, 2.5f))
            },
            LinearLayout.LayoutParams(dp(c, 38f), dp(c, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(c, 14f)
            }
        )

        // Sheet title
        sheet.addView(TextView(c).apply {
            text = title
            textSize = 18f
            setTextColor(textPrimary)
            applyFont(this, bold = true)
            setPadding(dp(c, 4f), 0, dp(c, 4f), dp(c, 12f))
        })

        items.forEachIndexed { index, item ->
            val selected = index == selectedIndex
            val row = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rippleDrawable(
                    c = c,
                    fillColor = if (selected) emeraldContainer else Color.TRANSPARENT,
                    radiusDp = 14f,
                    strokeColor = if (selected) gold else null,
                    strokeWidthDp = 1f,
                    rippleColor = Color.argb(35, Color.red(emerald), Color.green(emerald), Color.blue(emerald))
                )
                setPadding(dp(c, 14f), dp(c, 13f), dp(c, 14f), dp(c, 13f))
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(c, 6f)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    onSelected(index)
                }
            }
            row.addView(
                TextView(c).apply {
                    text = item
                    textSize = 15f
                    setTextColor(if (selected) onEmeraldContainer else textPrimary)
                    applyFont(this, bold = selected)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                }
            )
            if (selected) {
                row.addView(iconView(c, R.drawable.ic_check, sizeDp = 20f, tintColor = emerald, contentDesc = null))
            }
            sheet.addView(row)
        }

        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.55f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.show()
        ViewCompat.requestApplyInsets(sheet)
        return dialog
    }

    fun sahlAlertDialog(
        c: Context,
        title: String,
        message: String? = null,
        customView: View? = null,
        positiveText: String? = null,
        onPositive: (() -> Unit)? = null,
        neutralText: String? = null,
        onNeutral: (() -> Unit)? = null,
        negativeText: String? = null,
        onNegative: (() -> Unit)? = null,
        onCancel: (() -> Unit)? = null
    ): Dialog {
        val dialog = Dialog(c)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val surfaceCard = color(c, R.color.sahl_surface_card)
        val outline = color(c, R.color.sahl_outline)
        val textPrimary = color(c, R.color.sahl_text_primary)
        val textSecondary = color(c, R.color.sahl_text_secondary)

        val root = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedDrawable(
                fillColor = surfaceCard,
                radiusPx = dpF(c, 24f),
                strokeColor = outline,
                strokeWidthPx = dp(c, 1f).coerceAtLeast(1)
            )
            setPadding(dp(c, 20f), dp(c, 20f), dp(c, 20f), dp(c, 16f))
        }

        root.addView(TextView(c).apply {
            text = title
            textSize = 18.5f
            setTextColor(textPrimary)
            applyFont(this, bold = true)
            setPadding(0, 0, 0, dp(c, if (message != null || customView != null) 10f else 14f))
        })

        if (!message.isNullOrBlank()) {
            root.addView(TextView(c).apply {
                text = message
                textSize = 14.5f
                setTextColor(textSecondary)
                applyFont(this)
                setPadding(0, 0, 0, dp(c, 14f))
            })
        }

        if (customView != null) {
            val scrollWrap = ScrollView(c).apply {
                isVerticalScrollBarEnabled = true
                addView(customView)
            }
            root.addView(
                scrollWrap,
                LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(c, 14f)
                }
            )
        }

        val hasButtons = positiveText != null || neutralText != null || negativeText != null
        if (hasButtons) {
            val btnRow = LinearLayout(c).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
            }
            if (neutralText != null) {
                btnRow.addView(
                    pillButton(c, neutralText, PillStyle.TONAL) {
                        dialog.dismiss()
                        onNeutral?.invoke()
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(c, 8f) }
                )
            }
            if (negativeText != null) {
                btnRow.addView(
                    pillButton(c, negativeText, PillStyle.OUTLINED) {
                        dialog.dismiss()
                        onNegative?.invoke()
                    },
                    LinearLayout.LayoutParams(-2, -2).apply { marginEnd = if (positiveText != null) dp(c, 8f) else 0 }
                )
            }
            if (positiveText != null) {
                btnRow.addView(
                    pillButton(c, positiveText, PillStyle.PRIMARY) {
                        dialog.dismiss()
                        onPositive?.invoke()
                    },
                    LinearLayout.LayoutParams(-2, -2)
                )
            }
            root.addView(btnRow, LinearLayout.LayoutParams(-1, -2))
        }

        if (onCancel != null) {
            dialog.setOnCancelListener { onCancel() }
        }

        val outerWrap = FrameLayout(c).apply {
            setPadding(dp(c, 20f), dp(c, 20f), dp(c, 20f), dp(c, 20f))
            addView(root, FrameLayout.LayoutParams(-1, -2))
        }
        dialog.setContentView(outerWrap)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val maxW = dp(c, 420f).coerceAtMost(c.resources.displayMetrics.widthPixels)
            setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.6f)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
        dialog.show()
        return dialog
    }

    /**
     * Styles a SeekBar with a crisp emerald/gold track and circular thumb.
     */
    fun styleSeekBar(seekBar: SeekBar, goldAccent: Boolean = false) {
        val c = seekBar.context
        val trackH = dp(c, 4f).coerceAtLeast(3)
        val thumbSz = dp(c, 18f)
        val emerald = color(c, R.color.sahl_emerald)
        val gold = color(c, R.color.sahl_gold)
        val activeColor = if (goldAccent) gold else emerald
        val trackBgColor = Color.argb(95, 255, 255, 255)

        val bgTrack = GradientDrawable().apply {
            setColor(trackBgColor)
            cornerRadius = trackH / 2f
            setSize(-1, trackH)
        }
        val activeTrack = GradientDrawable().apply {
            setColor(activeColor)
            cornerRadius = trackH / 2f
            setSize(-1, trackH)
        }
        val clipProgress = ClipDrawable(activeTrack, Gravity.START, ClipDrawable.HORIZONTAL)
        val progressLayer = LayerDrawable(arrayOf<Drawable>(bgTrack, clipProgress)).apply {
            setId(0, android.R.id.background)
            setId(1, android.R.id.progress)
        }

        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(dp(c, 2.5f).coerceAtLeast(2), gold)
            setSize(thumbSz, thumbSz)
        }

        seekBar.progressDrawable = progressLayer
        seekBar.thumb = thumb
        seekBar.splitTrack = false
        seekBar.setPadding(dp(c, 10f), dp(c, 6f), dp(c, 10f), dp(c, 6f))
    }
}
