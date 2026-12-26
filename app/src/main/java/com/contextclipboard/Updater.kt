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
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks the latest GitHub release, downloads the APK (with a progress notification and bar),
 * keeps the file saved until it is installed, and hands it to Android's installer.
 */
object Updater {
    const val REPO = "sufyan7509/ContextClipboard"
    private val main = Handler(Looper.getMainLooper())
    private val apkName = Regex("update-(\\d+)\\.apk(\\.part)?")

    @Volatile
    private var running = false

    class Saved(val code: Long, val name: String, val file: File)

    @Suppress("DEPRECATION")
    fun currentVersion(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: currentVersion(ctx).toString()

    private fun updatesDir(ctx: Context): File = File(ctx.filesDir, "updates").also { it.mkdirs() }

    /** A fully downloaded update that is newer than the installed app, if one is waiting. */
    fun savedUpdate(ctx: Context): Saved? {
        val cur = currentVersion(ctx)
        val prefs = ctx.getSharedPreferences("cc", Context.MODE_PRIVATE)
        var best: Saved? = null
        updatesDir(ctx).listFiles()?.forEach { f ->
            val m = apkName.matchEntire(f.name) ?: return@forEach
            if (m.groupValues[2].isNotEmpty()) return@forEach // still downloading
            val code = m.groupValues[1].toLong()
            if (code > cur && (best == null || code > best!!.code)) {
                best = Saved(code, prefs.getString("upd_name_$code", null) ?: code.toString(), f)
            }
        }
        return best
    }

    /** Deletes saved update files once that version (or a newer one) is installed. */
    fun cleanup(ctx: Context) {
        val cur = currentVersion(ctx)
        updatesDir(ctx).listFiles()?.forEach { f ->
            val m = apkName.matchEntire(f.name) ?: return@forEach
            if (m.groupValues[1].toLong() <= cur) f.delete()
        }
    }

    private fun say(quiet: Boolean, report: (String) -> Unit, msg: String) {
        if (!quiet) main.post { report(msg) }
    }

    /**
     * quiet = background check: only tell the user when an update is really being installed.
     * progress gets 0..100 while downloading (on the main thread).
     */
    fun check(ctx: Context, quiet: Boolean, progress: ((Int) -> Unit)? = null, report: (String) -> Unit) {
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
                val file = File(updatesDir(app), "update-$latest.apk")
                if (!file.exists()) {
                    main.post { report("Downloading update v$latestName...") }
                    download(app, url, file, latestName, progress)
                    app.getSharedPreferences("cc", Context.MODE_PRIVATE)
                        .edit().putString("upd_name_$latest", latestName).apply()
                }
                main.post { report("Installing update v$latestName...") }
                install(app, file)
            } catch (e: Exception) {
                say(quiet, report, "Update failed: ${e.message}")
            } finally {
                running = false
            }
        }.start()
    }

    /** Installs an update that was already downloaded and saved. */
    fun installSaved(ctx: Context, report: (String) -> Unit) {
        val s = savedUpdate(ctx)
        if (s == null) {
            report("No saved update found")
            return
        }
        val app = ctx.applicationContext
        Thread {
            try {
                main.post { report("Installing update v${s.name}...") }
                install(app, s.file)
            } catch (e: Exception) {
                main.post { report("Install failed: ${e.message}") }
            }
        }.start()
    }

    // ---------- download with progress ----------

    private fun channel(nm: NotificationManager, id: String, name: String, importance: Int) {
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(id, name, importance))
    }

    @Suppress("DEPRECATION")
    private fun progressNotification(ctx: Context, title: String, pct: Int) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = "cc_download"
            channel(nm, ch, "Update download", NotificationManager.IMPORTANCE_LOW)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch) else Notification.Builder(ctx)
            b.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Downloading update v$title")
                .setContentText(if (pct >= 0) "$pct%" else "Please wait...")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, if (pct >= 0) pct else 0, pct < 0)
            nm.notify(4, b.build())
        } catch (_: Exception) {
        }
    }

    private fun clearProgressNotification(ctx: Context) {
        try {
            (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(4)
        } catch (_: Exception) {
        }
    }

    private fun download(ctx: Context, url: String, dest: File, title: String, progress: ((Int) -> Unit)?) {
        val part = File(dest.parentFile, dest.name + ".part")
        try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            val total = conn.contentLengthLong
            if (total <= 0) progressNotification(ctx, title, -1)
            var done = 0L
            var lastPct = -1
            var lastTime = 0L
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            val now = System.currentTimeMillis()
                            if ((pct != lastPct && now - lastTime > 250) || pct == 100) {
                                lastPct = pct
                                lastTime = now
                                progressNotification(ctx, title, pct)
                                main.post { progress?.invoke(pct) }
                            }
                        }
                    }
                }
            }
            if (!part.renameTo(dest)) throw IOException("Could not save the update file")
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            clearProgressNotification(ctx)
        }
    }

    // ---------- install ----------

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
                "Update failed: $msg\nThe saved file is kept. If it says conflict, uninstall the old app once and install the new one.",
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
