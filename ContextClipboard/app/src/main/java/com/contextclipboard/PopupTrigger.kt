package com.contextclipboard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * One place that opens the popup.
 * Android only lets background apps open screens when they have a visible window, so we first
 * show a tiny invisible overlay window, then open the popup. If Android still blocks it, a
 * heads-up notification is shown instead.
 */
object PopupTrigger {
    private var last = 0L
    private val handler = Handler(Looper.getMainLooper())

    fun fire(ctx: Context, delayMs: Long = 0L) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (Ignore.active() || now - last < 1200) return
        last = now

        val removeOverlay = showAnchorOverlay(app)

        handler.postDelayed({
            val i = Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("from_service", true)
            try {
                app.startActivity(i)
            } catch (_: Exception) {
            }
            handler.postDelayed({ if (!MainActivity.shown) notifyFallback(app) }, 900)
            handler.postDelayed({ removeOverlay?.invoke() }, 2500)
        }, if (delayMs < 250L) 250L else delayMs)
    }

    private fun showAnchorOverlay(ctx: Context): (() -> Unit)? {
        if (!Settings.canDrawOverlays(ctx)) return null
        return try {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val v = View(ctx)
            v.setBackgroundColor(Color.argb(2, 0, 0, 0))
            @Suppress("DEPRECATION")
            val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE
            val lp = WindowManager.LayoutParams(
                2, 2, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.START
            wm.addView(v, lp)
            val remove: () -> Unit = {
                try {
                    wm.removeView(v)
                } catch (_: Exception) {
                }
            }
            remove
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun notifyFallback(ctx: Context) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = "cc_popup"
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(
                    NotificationChannel(ch, "Copy popup", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val pi = PendingIntent.getActivity(
                ctx, 2,
                Intent(ctx, MainActivity::class.java).putExtra("from_service", true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch)
            else Notification.Builder(ctx).setPriority(Notification.PRIORITY_HIGH)
            b.setContentTitle("Copied. Tap for smart actions")
                .setSmallIcon(android.R.drawable.ic_menu_edit)
                .setContentIntent(pi)
                .setAutoCancel(true)
            if (Build.VERSION.SDK_INT >= 26) b.setTimeoutAfter(8000)
            nm.notify(2, b.build())
        } catch (_: Exception) {
        }
    }
}
