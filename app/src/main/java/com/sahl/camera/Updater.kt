package com.sahl.camera

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sahl updates:
 *  - checks GitHub Releases when requested and once a day in the background,
 *  - shows "New version available" with the first line of the release notes,
 *  - "Update now" opens the APK link in the browser; tap the download to install.
 */
object Updater {
    private const val REPO = "AliSherif1309/SahlCamera"
    data class Release(val code: Int, val name: String, val apkUrl: String, val notes: String)

    private fun ar(c: Context) = c.resources.configuration.locales[0].language == "ar"
    fun tr(c: Context, en: String, arText: String) = if (ar(c)) arText else en

    /** Blocking — call off the main thread. Returns a release only if it is newer. */
    fun fetchNewer(): Release? = try {
        val con = (URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        val j = JSONObject(con.inputStream.bufferedReader().readText())
        val tag = j.getString("tag_name")
        val code = tag.substringAfterLast('.').toIntOrNull() ?: 0
        val assets = j.getJSONArray("assets")
        var url = ""
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name").endsWith(".apk")) url = a.getString("browser_download_url")
        }
        if (code > BuildConfig.VERSION_CODE && url.isNotEmpty())
            Release(code, tag, url, j.optString("body").lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "")
        else null
    } catch (_: Exception) { null }

    fun downloadAndInstall(ctx: Context, r: Release) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.apkUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun availableText(c: Context, r: Release) = tr(c, "New version available: ${r.name}", "إصدار جديد متاح: ${r.name}")
    fun upToDateText(c: Context) = tr(c, "You have the latest version (v${BuildConfig.VERSION_NAME})", "لديك آخر إصدار (v${BuildConfig.VERSION_NAME})")
    fun checkingText(c: Context) = tr(c, "Checking…", "جارٍ التحقق…")
    fun checkText(c: Context) = tr(c, "Check for updates", "التحقق من التحديثات")
    fun updateNowText(c: Context) = tr(c, "Update now", "حدّث الآن")

    fun scheduleDaily(c: Context) {
        val i = Intent(c, UpdateCheckReceiver::class.java)
        if (PendingIntent.getBroadcast(c, 4502, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE) != null) return
        val pi = PendingIntent.getBroadcast(c, 4502, i, PendingIntent.FLAG_IMMUTABLE)
        c.getSystemService(AlarmManager::class.java).setInexactRepeating(
            AlarmManager.RTC,
            System.currentTimeMillis() + AlarmManager.INTERVAL_HOUR * 3,
            AlarmManager.INTERVAL_DAY,
            pi
        )
    }

    fun dailyCheck(ctx: Context) {
        val p = ctx.getSharedPreferences("sahl_updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("lastUpdateCheck", 0) < 20 * 3600_000L) return
        p.edit().putLong("lastUpdateCheck", now).apply()
        val r = fetchNewer() ?: return
        if (p.getInt("notifiedCode", 0) == r.code) return
        p.edit().putInt("notifiedCode", r.code).apply()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("updates", checkText(ctx), NotificationManager.IMPORTANCE_DEFAULT))
        val launch = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
        val open = PendingIntent.getActivity(ctx, 5, launch, PendingIntent.FLAG_IMMUTABLE)
        try {
            nm.notify(
                501,
                SahlNotif.apply(ctx, Notification.Builder(ctx, "updates"))
                    .setContentTitle(availableText(ctx, r))
                    .setContentText(r.notes.ifBlank { updateNowText(ctx) })
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) { }
    }
}

class UpdateCheckReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val done = goAsync()
        Thread { try { Updater.dailyCheck(c.applicationContext) } finally { done.finish() } }.start()
    }
}

object UpdatePrompt {
    private var checked = false

    fun checkOnStart(a: android.app.Activity) {
        Updater.scheduleDaily(a)
        if (checked) return
        checked = true
        Thread {
            Updater.fetchNewer()?.let { r ->
                a.runOnUiThread { if (!a.isFinishing && !a.isDestroyed) offer(a, r) }
            }
        }.start()
    }

    private fun offer(a: android.app.Activity, r: Updater.Release) {
        SahlUi.sahlAlertDialog(
            c = a,
            title = Updater.availableText(a, r),
            message = r.notes.ifBlank {
                Updater.tr(a, "A new version of Sahl Camera is ready.", "إصدار جديد من كاميرا سهل جاهز.")
            },
            positiveText = Updater.updateNowText(a),
            onPositive = {
                Updater.downloadAndInstall(a, r)
                android.widget.Toast.makeText(
                    a,
                    Updater.tr(
                        a,
                        "Downloading in your browser — tap the download when it finishes to install",
                        "جارٍ التنزيل في المتصفح — اضغط على الملف بعد انتهاء التنزيل لتثبيته"
                    ),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            },
            negativeText = Updater.tr(a, "Later", "لاحقًا")
        )
    }
}
