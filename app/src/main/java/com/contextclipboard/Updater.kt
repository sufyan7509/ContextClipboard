package com.contextclipboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Checks the latest GitHub release, downloads the APK and hands it to Android's installer. */
object Updater {
    const val REPO = "sufyan7509/ContextClipboard"
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var running = false

    @Suppress("DEPRECATION")
    fun currentVersion(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: currentVersion(ctx).toString()

    private fun say(quiet: Boolean, report: (String) -> Unit, msg: String) {
        if (!quiet) main.post { report(msg) }
    }

    /** quiet = background check: only tell the user when an update is really being installed. */
    fun check(ctx: Context, quiet: Boolean, report: (String) -> Unit) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        Thread {
            try {
                val conn = URL("https://api.github.com/repos/$REPO/releases/latest")
                    .openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                if (conn.responseCode != 200) {
                    say(quiet, report, "Update check failed (code ${conn.responseCode})")
                    return@Thread
                }
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val latest = json.getString("tag_name").filter { it.isDigit() }.toLongOrNull() ?: 0L
                val cur = currentVersion(app)
                val latestName = json.optString("name").substringAfterLast(' ').ifBlank { latest.toString() }
                if (latest <= cur) {
                    say(quiet, report, "You have the latest version (v${currentName(app)})")
                    return@Thread
                }
                var url: String? = null
                val assets = json.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) {
                        url = a.getString("browser_download_url")
                        break
                    }
                }
                if (url == null) {
                    say(quiet, report, "New release has no APK file")
                    return@Thread
                }
                main.post { report("Downloading update v$latestName...") }
                val file = File(app.cacheDir, "update.apk")
                download(url, file)
                main.post { report("Installing update v$latestName...") }
                install(app, file)
            } catch (e: Exception) {
                say(quiet, report, "Update check failed: ${e.message}")
            } finally {
                running = false
            }
        }.start()
    }

    private fun download(url: String, file: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 60000
        conn.instanceFollowRedirects = true
        conn.inputStream.use { input -> file.outputStream().use { out -> input.copyTo(out) } }
    }

    private fun install(ctx: Context, file: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) {
            // Lets Android 12+ update silently when this app installed the previous version
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            file.inputStream().use { input ->
                s.openWrite("update", 0, file.length()).use { out ->
                    input.copyTo(out)
                    s.fsync(out)
                }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pending = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java), flags)
            s.commit(pending.intentSender)
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = confirmIntent(intent) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    ctx.startActivity(confirm)
                } catch (_: Exception) {
                }
                notifyReady(ctx, confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Toast.makeText(
                ctx,
                "Update failed: $msg\nIf it says conflict, uninstall the old app once and install the new one.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @Suppress("DEPRECATION")
    private fun confirmIntent(i: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        else i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)

    @Suppress("DEPRECATION")
    private fun notifyReady(ctx: Context, confirm: Intent) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = "cc_update"
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(ch, "App updates", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val pi = PendingIntent.getActivity(
                ctx, 3, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch)
            else Notification.Builder(ctx).setPriority(Notification.PRIORITY_HIGH)
            b.setContentTitle("Context Clipboard update ready")
                .setContentText("Tap to install the new version")
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentIntent(pi)
                .setAutoCancel(true)
            nm.notify(3, b.build())
        } catch (_: Exception) {
        }
    }
}
