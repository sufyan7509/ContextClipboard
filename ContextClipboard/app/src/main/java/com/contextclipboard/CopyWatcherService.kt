package com.contextclipboard

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Android hides clipboard changes from background apps, so we watch for the signs of a copy:
 * tapping a "Copy" button, or the "Copied" toast / clipboard chip that Android and apps show.
 * Then we open the popup (which reads the clipboard while it has focus).
 */
class CopyWatcherService : AccessibilityService() {

    private val copyWords = listOf(
        "copy", "copiar", "copier", "kopieren", "copia", "kopyala", "salin", "nakili",
        "\u06A9\u0627\u067E\u06CC", "\u06A9\u067E\u06CC", "\u0646\u0633\u062E", "\u0915\u0949\u092A\u0940"
    )
    private val toastWords = copyWords + listOf("copied", "clipboard")

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e == null) return
        if (e.packageName?.toString() == packageName) return

        val sb = StringBuilder()
        e.text?.forEach { sb.append(it).append(' ') }
        e.contentDescription?.let { sb.append(it) }
        val s = sb.toString().trim().lowercase()
        if (s.isEmpty()) return

        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                if (s.length <= 24 && copyWords.any { s.contains(it) }) PopupTrigger.fire(this, 350)
            }
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val cls = e.className?.toString() ?: ""
                val pkg = e.packageName?.toString() ?: ""
                val isToastLike = cls.contains("Toast", true) || pkg == "com.android.systemui"
                if (isToastLike && s.length <= 40 && toastWords.any { s.contains(it) }) {
                    PopupTrigger.fire(this, 350)
                }
            }
        }
    }

    override fun onInterrupt() {}
}
