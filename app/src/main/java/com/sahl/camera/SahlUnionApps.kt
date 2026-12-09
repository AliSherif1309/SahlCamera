package com.sahl.camera

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

internal data class UnionEntry(val pkg: String, val label: String, val order: Int)

internal fun orderedUnion(entries: List<UnionEntry>, self: String, locale: Locale): List<UnionEntry> {
    val collator = Collator.getInstance(locale)
    return entries.filter { it.pkg != self }.sortedWith { a, b ->
        a.order.compareTo(b.order).takeIf { it != 0 }
            ?: collator.compare(a.label, b.label).takeIf { it != 0 }
            ?: a.pkg.compareTo(b.pkg)
    }.distinctBy { it.pkg }
}

object SahlUnionApps {
    private const val ACTION = "com.sahl.action.UNION_APP"
    private data class Legacy(val pkg: String, val label: Int, val order: Int)
    private val legacy = listOf(
        Legacy("com.sahl.phone", R.string.union_phone, 10),
        Legacy("com.sahl.contacts", R.string.union_contacts, 20),
        Legacy("com.sahl.messages", R.string.union_messages, 30),
        Legacy("com.sahl.camera", R.string.union_camera, 35),
        Legacy("com.sahl.gallery", R.string.union_gallery, 40),
        Legacy("com.sahl.adhan", R.string.union_adhan, 50),
        Legacy("com.sahl.tasks", R.string.union_tasks, 60),
        Legacy("com.sahl.voice", R.string.union_voice, 70),
        Legacy("com.sahl.tools", R.string.union_tools, 80),
        Legacy("com.sahl.pdf", R.string.union_pdf, 90),
        Legacy("com.sahl.files", R.string.union_files, 100),
        Legacy("com.sahl.home", R.string.union_home, 5),
        Legacy("com.aly.sahlsync", R.string.union_sync, 110),
        Legacy("com.sahl.qibla", R.string.union_qibla, 120),
        Legacy("com.aly.sahlpdf", R.string.union_pdf, 90),
        Legacy("com.aly.trueqibla", R.string.union_qibla, 120)
    )
    private data class Target(val entry: UnionEntry, val icon: Drawable, val intent: Intent)

    @Suppress("DEPRECATION")
    private fun discover(c: Context): List<Target> {
        val pm = c.packageManager
        val targets = linkedMapOf<String, Target>()
        val flags = PackageManager.GET_META_DATA or PackageManager.MATCH_DEFAULT_ONLY
        val query = Intent(ACTION)
        val matches = if (Build.VERSION.SDK_INT >= 33)
            pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(flags.toLong()))
        else pm.queryIntentActivities(query, flags)
        for (match in matches.sortedBy { it.activityInfo.name }) {
            val ai = match.activityInfo
            if (!ai.exported || !ai.enabled || ai.packageName == c.packageName) continue
            val known = legacy.firstOrNull { it.pkg == ai.packageName }
            val metadata = ai.metaData
            val id = metadata?.getInt("com.sahl.union.short_label", 0) ?: 0
            val label = if (id != 0) runCatching {
                val res = pm.getResourcesForApplication(ai.applicationInfo)
                val config = android.content.res.Configuration(res.configuration)
                config.setLocales(c.resources.configuration.locales)
                @Suppress("DEPRECATION")
                android.content.res.Resources(res.assets, res.displayMetrics, config).getString(id)
            }.getOrNull() else null
            val name = label?.takeIf { it.isNotBlank() } ?: known?.let { c.getString(it.label) }
                ?: match.loadLabel(pm).toString()
            val order = metadata?.getInt("com.sahl.union.order", known?.order ?: 1000) ?: known?.order ?: 1000
            val target = Target(UnionEntry(ai.packageName, name, order), match.loadIcon(pm),
                Intent(ACTION).setComponent(ComponentName(ai.packageName, ai.name)))
            if (!targets.containsKey(ai.packageName)) targets[ai.packageName] = target
        }
        for (app in legacy) {
            if (app.pkg == c.packageName || targets.containsKey(app.pkg)) continue
            val intent = pm.getLaunchIntentForPackage(app.pkg) ?: continue
            val icon = runCatching { pm.getApplicationIcon(app.pkg) }.getOrNull() ?: continue
            targets[app.pkg] = Target(UnionEntry(app.pkg, c.getString(app.label), app.order), icon, intent)
        }
        return orderedUnion(targets.values.map { it.entry }, c.packageName, c.resources.configuration.locales[0])
            .mapNotNull { targets[it.pkg] }
    }

    fun strip(c: Context, textColor: Int): View {
        fun px(v: Float) = (v * c.resources.displayMetrics.density).roundToInt()
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(10f), 0, px(4f))
        }
        val targets = discover(c)
        if (targets.isEmpty()) row.addView(TextView(c).apply {
            setText(R.string.union_empty)
            setTextColor(textColor)
            SahlUi.applyFont(this)
        })
        for (target in targets) {
            val item = LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(px(8f), px(4f), px(8f), px(4f))
                isFocusable = true
                contentDescription = target.entry.label
                setOnClickListener {
                    runCatching { c.startActivity(target.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            val tile = FrameLayout(c).apply {
                background = GradientDrawable().apply {
                    setColor(0xFF0E4D3B.toInt())
                    cornerRadius = px(14f).toFloat()
                    setStroke(px(1.5f).coerceAtLeast(1), 0xFFD4A359.toInt())
                }
                addView(ImageView(c).apply {
                    setImageDrawable(target.icon)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, FrameLayout.LayoutParams(px(40f), px(40f), Gravity.CENTER))
            }
            item.addView(tile, LinearLayout.LayoutParams(px(56f), px(56f)))
            item.addView(TextView(c).apply {
                text = target.entry.label
                textSize = 12f
                setTextColor(textColor)
                SahlUi.applyFont(this)
                gravity = Gravity.CENTER
                setPadding(0, px(4f), 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
            row.addView(item, LinearLayout.LayoutParams(-2, -2))
        }
        return HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }
}
