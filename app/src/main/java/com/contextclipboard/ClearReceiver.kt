package com.contextclipboard

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build

/** Lets the app ignore clipboard changes that it made itself (so no popup loop). */
object Ignore {
    @Volatile
    var until = 0L

    fun mark(ms: Long = 2500L) {
        until = System.currentTimeMillis() + ms
    }

    fun active() = System.currentTimeMillis() < until
}

class ClearReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Ignore.mark()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        try {
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip()
            else cm.setPrimaryClip(ClipData.newPlainText("", ""))
        } catch (_: Exception) {
        }
    }
}
