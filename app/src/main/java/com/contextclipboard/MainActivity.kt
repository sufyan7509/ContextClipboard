package com.contextclipboard

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

enum class Kind { OTP, TRACKING, PHONE, USERNAME, LOCATION, COORDS, EMAIL, URL, DATE, HASHTAG }

data class Found(val kind: Kind, val value: String, val extra: String = "")

class Chip(val label: String, val run: () -> Unit)

class MainActivity : Activity() {

    companion object {
        @Volatile
        var shown = false

        const val COMPANY = "Aethrix Labs"
        const val DEV_NAME = "Sufyan Rajput"
        const val DEV_EMAIL = "sufyanrana7509@gmail.com"
        const val DEV_PHONE = "03406738611"
    }

    private var incoming: String? = null
    private var fromService = false
    private var lastScheduledOtp: String? = null
    private var lastShown: String? = null
    private var mode = 0 // 0 = clipboard actions, 1 = setup
    private var closing = false
    private var cardView: View? = null
    private var scrimView: View? = null
    private var updateBar: ProgressBar? = null

    private val C_BG = Color.parseColor("#15151F")
    private val C_ITEM = Color.parseColor("#232334")
    private val C_TEXT = Color.WHITE
    private val C_SUB = Color.parseColor("#9A9AB4")
    private val C_PURPLE = Color.parseColor("#7C6CFF")
    private val C_GREEN = Color.parseColor("#25D366")
    private val C_GREEN_BG = Color.parseColor("#17432F")
    private val C_ORANGE = Color.parseColor("#FF9F43")
    private val C_RED = Color.parseColor("#FF6B6B")
    private val C_BLUE = Color.parseColor("#4DA3FF")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updater.cleanup(applicationContext)
        readIntent(intent)
        incoming?.let { render(it) }
    }

    override fun onStart() {
        super.onStart()
        shown = true
    }

    override fun onStop() {
        super.onStop()
        shown = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
        closing = false
        val t = incoming
        if (t != null) render(t) else if (hasWindowFocus()) render(readClipboard())
    }

    private fun readIntent(i: Intent?) {
        fromService = i?.getBooleanExtra("from_service", false) == true
        incoming = when (i?.action) {
            Intent.ACTION_PROCESS_TEXT -> i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }
    }

    // Android only lets the focused app read the clipboard, so read it once focus arrives.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || closing) return
        if (mode == 1) {
            renderSetup()
            return
        }
        if (mode == 2) return
        if (incoming != null) return
        val prefs = getSharedPreferences("cc", Context.MODE_PRIVATE)
        if (!fromService && cardView == null) maybeAutoUpdate()
        if (!fromService && cardView == null && !prefs.getBoolean("setup_seen", false)) {
            prefs.edit().putBoolean("setup_seen", true).apply()
            mode = 1
            renderSetup()
            return
        }
        val t = readClipboard()
        if (fromService || cardView == null || t != lastShown) render(t)
    }

    override fun finish() {
        val card = cardView
        if (closing || card == null) {
            super.finish()
            return
        }
        closing = true
        card.animate().translationY(card.height.toFloat() + dp(40)).setDuration(170)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { super.finish() }.start()
        scrimView?.animate()?.alpha(0f)?.setDuration(170)?.start()
    }

    private fun readClipboard(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = cm.primaryClip
        if (clip == null || clip.itemCount == 0) return ""
        return clip.getItemAt(0).coerceToText(this)?.toString()?.trim() ?: ""
    }

    // ---------- Detection (finds things INSIDE longer text) ----------

    private val urlRe = Regex("(?i)\\b(?:https?://|www\\.)[^\\s<>\"]+")
    private val emailRe = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val otpOnly = Regex("^\\d{4,8}$")
    private val otpInText = Regex("(?i)\\b(otp|code|passcode|verification|pin)\\b.{0,60}?\\b(\\d{4,8})\\b")
    private val phoneRe = Regex("(?<!\\d)\\+?\\d[\\d\\s().-]{5,16}\\d(?!\\d)")
    private val trackKw = Regex(
        "(?i)\\b(?:tracking|track|consignment|awb|cn)\\b\\s*(?:no\\.?|number|id|#)?\\s*[:#-]?\\s*([A-Za-z0-9]{8,24})\\b"
    )
    private val trackWhole = listOf(
        Regex("^1Z[0-9A-Z]{16}$"),
        Regex("^\\d{12}$|^\\d{15}$"),
        Regex("^\\d{20,22}$"),
        Regex("^[A-Z]{2}\\d{9}[A-Z]{2}$")
    )
    private val locRe = Regex(
        "(?im)(?:\\b(?:location|address)\\b|\uD83D\uDCCD|\u0644\u0648\u06A9\u06CC\u0634\u0646|\u067E\u062A\u06C1|\u0645\u0642\u0627\u0645)\\s*[:\\-]?\\s*([^\\n#]{2,80})"
    )
    private val userRe = Regex("(?<![\\w.@/])@([A-Za-z0-9._]{2,30})")
    private val tagRe = Regex("(?<![\\w&])#([\\p{L}\\p{N}_]{2,40})")
    private val coordRe = Regex("(?<![\\d.])(-?\\d{1,2}\\.\\d{3,}),\\s*(-?\\d{1,3}\\.\\d{3,})(?!\\d)")
    private val dateNumRe = Regex("\\b(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4}|\\d{2})\\b")
    private val dateNameRe = Regex(
        "(?i)\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?,?\\s+(\\d{4})\\b"
    )
    private val timeAmPm = Regex("(?i)\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)\\b")
    private val time24 = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)\\b")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val addressRe = Regex(
        "(?i)\\b(street|st|road|rd|avenue|ave|lane|ln|drive|dr|blvd|boulevard|nagar|colony|sector|block|marg|apartment|apt|flat)\\b"
    )

    private fun normalizeDigits(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            sb.append(
                when (c) {
                    in '\u06F0'..'\u06F9' -> '0' + (c - '\u06F0')
                    in '\u0660'..'\u0669' -> '0' + (c - '\u0660')
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    private fun extractOtp(s: String): String? {
        val t = s.trim()
        if (otpOnly.matches(t)) return t
        if (t.length <= 300) otpInText.find(t)?.let { return it.groupValues[2] }
        return null
    }

    private fun findDate(text: String): Found? {
        var day: Int
        var mon: Int
        var year: Int
        val matchText: String
        val n = dateNumRe.find(text)
        val nm = dateNameRe.find(text)
        if (n != null) {
            day = n.groupValues[1].toInt()
            mon = n.groupValues[2].toInt()
            year = n.groupValues[3].toInt()
            if (year < 100) year += 2000
            if (mon > 12 && day <= 12) {
                val t = day
                day = mon
                mon = t
            }
            matchText = n.value
        } else if (nm != null) {
            day = nm.groupValues[1].toInt()
            mon = months.indexOf(nm.groupValues[2].lowercase()) + 1
            year = nm.groupValues[3].toInt()
            matchText = nm.value
        } else return null
        if (day !in 1..31 || mon !in 1..12 || year !in 2000..2100) return null

        val after = text.replace(matchText, " ")
        var hour = -1
        var min = 0
        timeAmPm.find(after)?.let { m ->
            var h = m.groupValues[1].toInt() % 12
            if (m.groupValues[3].lowercase() == "pm") h += 12
            hour = h
            min = m.groupValues[2].ifEmpty { "0" }.toInt()
        }
        if (hour < 0) time24.find(after)?.let { m ->
            hour = m.groupValues[1].toInt()
            min = m.groupValues[2].toInt()
        }
        val cal = Calendar.getInstance()
        cal.clear()
        cal.set(year, mon - 1, day, if (hour < 0) 0 else hour, min)
        val fmt = SimpleDateFormat(
            if (hour < 0) "EEE d MMM yyyy" else "EEE d MMM yyyy, h:mm a", Locale.getDefault()
        )
        return Found(Kind.DATE, fmt.format(cal.time), "${cal.timeInMillis}|${hour < 0}")
    }

    private fun extract(raw: String): List<Found> {
        val text = normalizeDigits(raw)
        val whole = text.trim()
        val compact = whole.replace(" ", "").replace("-", "").uppercase()
        val out = ArrayList<Found>()

        val urls = urlRe.findAll(text).map { it.value.trimEnd('.', ',', ')', ';', '!') }
            .distinct().take(3).toList()
        var rest = urlRe.replace(text, " ")
        val emails = emailRe.findAll(rest).map { it.value }.distinct().take(3).toList()
        rest = emailRe.replace(rest, " ")

        // coordinates and dates are removed first so they are not mistaken for phone numbers
        val coords = coordRe.findAll(rest).map { "${it.groupValues[1]},${it.groupValues[2]}" }
            .distinct().take(1).toList()
        rest = coordRe.replace(rest, " ")
        val dateFound = findDate(rest)
        rest = dateNumRe.replace(rest, " ")
        rest = dateNameRe.replace(rest, " ")

        val otp = extractOtp(rest)

        var tracking: String? = null
        if (otp == null) {
            val genericTrack = Regex("^[A-Z0-9]{10,24}$").matches(compact) &&
                    compact.any { it.isLetter() } && compact.any { it.isDigit() }
            if (trackWhole.any { it.matches(compact) } || genericTrack) {
                tracking = compact
            } else {
                val m = trackKw.find(rest)?.groupValues?.get(1)
                if (m != null && m.any { it.isDigit() }) tracking = m.uppercase()
            }
        }

        val phones = ArrayList<String>()
        for (m in phoneRe.findAll(rest)) {
            val v = m.value.trim()
            val d = v.count { it.isDigit() }
            if (d !in 7..15) continue
            if (!(v.startsWith("+") || v.startsWith("0") || d >= 10)) continue
            val digits = v.filter { it.isDigit() || it == '+' }
            if (tracking != null && digits == tracking && d != 12) continue
            if (digits !in phones) phones.add(digits)
            if (phones.size >= 4) break
        }

        val locs = locRe.findAll(rest).map { it.groupValues[1].trim().trimEnd('.', ',') }
            .filter { it.length >= 2 }.distinct().take(2).toList()

        val users = userRe.findAll(rest).map { it.groupValues[1].trimEnd('.') }
            .filter { it.length >= 2 }.distinct().take(2).toList()
        val skipTags = setOf("location", "address", "loc")
        val tags = tagRe.findAll(rest).map { it.groupValues[1] }
            .filter { t -> t.lowercase() !in skipTags && !t.all { c -> c.isDigit() } }
            .distinct().take(2).toList()

        otp?.let { out.add(Found(Kind.OTP, it)) }
        tracking?.let { out.add(Found(Kind.TRACKING, it)) }
        phones.forEach { out.add(Found(Kind.PHONE, it)) }
        users.forEach { out.add(Found(Kind.USERNAME, it)) }
        locs.forEach { out.add(Found(Kind.LOCATION, it)) }
        coords.forEach { out.add(Found(Kind.COORDS, it)) }
        emails.forEach { out.add(Found(Kind.EMAIL, it)) }
        urls.forEach { out.add(Found(Kind.URL, it)) }
        dateFound?.let { out.add(it) }
        tags.forEach { out.add(Found(Kind.HASHTAG, it)) }

        if (out.isEmpty() && whole.length in 12..200 && whole.any { it.isDigit() } &&
            (addressRe.containsMatchIn(whole) || whole.count { it == ',' } >= 2)
        ) out.add(Found(Kind.LOCATION, whole))

        return out
    }

    private fun cleanUrl(raw: String): String {
        val withScheme = if (raw.startsWith("http")) raw else "https://$raw"
        val uri = Uri.parse(withScheme)
        val junk = setOf("fbclid", "gclid", "igshid", "mc_cid", "mc_eid", "ref", "ref_src", "si", "spm", "yclid", "msclkid")
        val b = uri.buildUpon().clearQuery()
        for (name in uri.queryParameterNames) {
            if (name.startsWith("utm_") || name in junk) continue
            uri.getQueryParameters(name).forEach { b.appendQueryParameter(name, it) }
        }
        return b.build().toString()
    }

    private fun e164(n: String): String {
        if (n.startsWith("+")) return n
        val iso = try {
            val tm = getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
            tm.networkCountryIso.ifEmpty { tm.simCountryIso }
        } catch (e: Exception) {
            ""
        }
        val country = iso.ifEmpty { Locale.getDefault().country }.uppercase()
        return PhoneNumberUtils.formatNumberToE164(n, country) ?: n
    }

    // ---------- UI building blocks ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun ripple(bg: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), bg, null)

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun actionCard(
        icon: String, tint: Int, title: String, sub: String?,
        bgColor: Int = C_ITEM, onClick: () -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = ripple(rounded(bgColor, 18))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val ic = tv(icon, 20f, C_TEXT).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((tint and 0x00FFFFFF) or 0x44000000)
            }
        }
        row.addView(ic, LinearLayout.LayoutParams(dp(44), dp(44)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(title, 15f, C_TEXT, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (sub != null) col.addView(tv(sub, 12f, C_SUB).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12)
        })
        row.addView(tv("\u203A", 24f, C_SUB))
        return row
    }

    private fun chipRow(chips: List<Chip>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chips.forEachIndexed { idx, c ->
            val t = tv(c.label, 13f, C_TEXT, true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(13), dp(8), dp(13))
                background = ripple(rounded(C_ITEM, 14))
                isClickable = true
                setOnClickListener { c.run() }
            }
            row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < chips.size - 1) rightMargin = dp(8)
            })
        }
        return row
    }

    private fun iconBtn(sym: String, onClick: () -> Unit): View =
        tv(sym, 18f, C_SUB).apply {
            gravity = Gravity.CENTER
            background = ripple(rounded(Color.TRANSPARENT, 20))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun showFrame(
        title: String, subtitle: String, preview: String?, gear: Boolean,
        populate: (LinearLayout) -> Unit
    ) {
        closing = false
        val root = FrameLayout(this)
        val scrim = View(this).apply {
            setBackgroundColor(Color.parseColor("#99000000"))
            alpha = 0f
        }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.setOnClickListener { finish() }

        val r = dp(28).toFloat()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(28))
            background = GradientDrawable().apply {
                setColor(C_BG)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
            isClickable = true
        }
        card.addView(View(this).apply { background = rounded(Color.parseColor("#44FFFFFF"), 2) },
            LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            })

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = ImageView(this).apply { setImageResource(R.drawable.ic_logo) }
        header.addView(logo, LinearLayout.LayoutParams(dp(44), dp(44)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(tv(title, 18f, C_TEXT, true))
        titles.addView(tv(subtitle, 12f, C_SUB))
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12)
        })
        if (gear) header.addView(iconBtn("\u2699") { mode = 1; renderSetup() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        header.addView(iconBtn("\u2715") { finish() }, LinearLayout.LayoutParams(dp(40), dp(40)))
        card.addView(header)

        if (preview != null) {
            card.addView(tv(preview, 13f, Color.parseColor("#D6D6E8")).apply {
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = rounded(Color.parseColor("#1D1D2C"), 14)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14)
            })
        }

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(list)
        }
        card.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        populate(list)

        root.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        cardView = card
        scrimView = scrim

        // Limit the list height so the sheet never covers the whole screen
        scroll.post {
            val maxH = (resources.displayMetrics.heightPixels * 0.5).toInt()
            if (list.height > maxH) {
                val lp = scroll.layoutParams
                lp.height = maxH
                scroll.layoutParams = lp
            }
        }

        // Animations: scrim fade, sheet slide-up, logo pop, staggered items
        card.translationY = resources.displayMetrics.heightPixels * 0.5f
        logo.scaleX = 0.5f
        logo.scaleY = 0.5f
        for (i in 0 until list.childCount) {
            val v = list.getChildAt(i)
            v.alpha = 0f
            v.translationY = dp(20).toFloat()
        }
        root.post {
            scrim.animate().alpha(1f).setDuration(250).start()
            card.animate().translationY(0f).setDuration(360)
                .setInterpolator(DecelerateInterpolator(2f)).start()
            logo.animate().scaleX(1f).scaleY(1f).setStartDelay(220).setDuration(420)
                .setInterpolator(OvershootInterpolator(2.2f)).start()
            for (i in 0 until list.childCount) {
                list.getChildAt(i).animate().alpha(1f).translationY(0f)
                    .setStartDelay(160L + 55L * i).setDuration(300)
                    .setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }

    // ---------- Screens ----------

    private fun render(text: String) {
        if (text.isBlank() && fromService) {
            fromService = false
            finish()
            return
        }
        fromService = false
        mode = 0
        lastShown = text

        val found = extract(text)
        val subtitle = when {
            text.isBlank() -> "Nothing copied yet"
            found.isEmpty() -> "Copied text"
            found.size == 1 -> "1 smart action found"
            else -> "${found.size} smart actions found"
        }
        showFrame("Smart Clipboard", subtitle, text.takeIf { it.isNotBlank() }?.take(220), true) { list ->
            fun add(v: View, gap: Int = 10) {
                list.addView(v, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(gap) })
            }

            fun label(t: String) = add(tv(t, 11f, C_SUB, true), 16)

            if (text.isBlank()) {
                add(actionCard("\uD83D\uDCCB", C_PURPLE, "Clipboard is empty", "Copy something, then tap here") {
                    mode = 0
                    render(readClipboard())
                })
            }

            for (f in found) {
                when (f.kind) {
                    Kind.OTP -> {
                        scheduleErase(f.value)
                        label("ONE-TIME CODE")
                        add(actionCard("\uD83D\uDD10", C_PURPLE, f.value, "Tap to copy code only. Clipboard erases in 60 sec") {
                            copy(f.value, "Code copied")
                            scheduleErase(f.value, true)
                        })
                        add(actionCard("\uD83E\uDDF9", C_RED, "Erase clipboard now", null) {
                            eraseNow()
                            toast("Clipboard erased")
                            finish()
                        })
                    }
                    Kind.TRACKING -> {
                        label("PACKAGE")
                        add(actionCard("\uD83D\uDCE6", C_ORANGE, "Track package", f.value) {
                            open("https://t.17track.net/en#nums=${f.value}")
                        })
                    }
                    Kind.PHONE -> {
                        val n = f.value
                        label("PHONE  \u00B7  $n")
                        add(actionCard("\uD83D\uDCAC", C_GREEN, "Message on WhatsApp", "Opens the chat directly", C_GREEN_BG) {
                            openWhatsApp(n)
                        })
                        add(actionCard("\uD83D\uDCF1", C_GREEN, "Ask: still available?", askMessage(), C_GREEN_BG) {
                            openWhatsApp(n, askMessage())
                        }, 8)
                        add(chipRow(listOf(
                            Chip("\uD83D\uDCDE Call") { open("tel:$n", Intent.ACTION_DIAL) },
                            Chip("\u2709 SMS") { open("smsto:$n") },
                            Chip("\uD83D\uDC64 Save") { saveContact(phone = n) }
                        )), 8)
                    }
                    Kind.USERNAME -> {
                        val u = f.value
                        label("USERNAME  \u00B7  @$u")
                        add(chipRow(listOf(
                            Chip("Instagram") { open("https://www.instagram.com/$u") },
                            Chip("TikTok") { open("https://www.tiktok.com/@$u") },
                            Chip("X") { open("https://x.com/$u") }
                        )), 8)
                        add(chipRow(listOf(
                            Chip("Facebook") { open("https://www.facebook.com/$u") },
                            Chip("YouTube") { open("https://www.youtube.com/@$u") },
                            Chip("Telegram") { open("https://t.me/$u") }
                        )), 8)
                        add(chipRow(listOf(
                            Chip("Snapchat") { open("https://www.snapchat.com/add/$u") },
                            Chip("GitHub") { open("https://github.com/$u") },
                            Chip("Copy @$u") { copy("@$u", "Copied") }
                        )), 8)
                    }
                    Kind.HASHTAG -> {
                        val t = Uri.encode(f.value)
                        label("HASHTAG  \u00B7  #${f.value}")
                        add(chipRow(listOf(
                            Chip("Instagram") { open("https://www.instagram.com/explore/tags/$t/") },
                            Chip("TikTok") { open("https://www.tiktok.com/tag/$t") },
                            Chip("X") { open("https://x.com/hashtag/$t") }
                        )), 8)
                    }
                    Kind.DATE -> {
                        label("DATE")
                        add(actionCard("\uD83D\uDCC5", C_ORANGE, "Add to calendar", f.value) {
                            addToCalendar(f, text)
                        })
                    }
                    Kind.COORDS -> {
                        label("COORDINATES")
                        add(actionCard("\uD83E\uDDED", C_RED, "Open in Maps", f.value.replace(",", ", ")) {
                            open("geo:${f.value}?q=${f.value}")
                        })
                    }
                    Kind.LOCATION -> {
                        label("LOCATION")
                        add(actionCard("\uD83D\uDCCD", C_RED, "Open in Maps", f.value) {
                            open("geo:0,0?q=" + Uri.encode(f.value))
                        })
                    }
                    Kind.EMAIL -> {
                        label("EMAIL")
                        add(actionCard("\u2709", C_BLUE, "Write email", f.value) { open("mailto:${f.value}") })
                        add(chipRow(listOf(Chip("\uD83D\uDC64 Save contact") { saveContact(email = f.value) })), 8)
                    }
                    Kind.URL -> {
                        val u = if (f.value.startsWith("http")) f.value else "https://${f.value}"
                        val cleaned = cleanUrl(f.value)
                        label("LINK")
                        add(actionCard("\uD83C\uDF10", C_BLUE, "Open link", f.value) { open(u) })
                        if (cleaned != u) {
                            add(actionCard("\u2728", C_PURPLE, "Copy cleaned link", "Removes tracking junk") {
                                copy(cleaned, "Cleaned link copied")
                            }, 8)
                        }
                    }
                }
            }

            if (text.isNotBlank()) {
                label("MORE")
                add(chipRow(listOf(
                    Chip("\uD83D\uDD0D Search") {
                        startSafe(Intent(Intent.ACTION_WEB_SEARCH).putExtra("query", text.take(200)))
                    },
                    Chip("\uD83C\uDF10 Translate") {
                        open("https://translate.google.com/?sl=auto&tl=en&op=translate&text=" + Uri.encode(text.take(1000)))
                    },
                    Chip("\u2197 Share") {
                        startSafe(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null
                        ))
                    }
                )), 8)
            }
        }
    }

    private fun toastApp(m: String) = Toast.makeText(applicationContext, m, Toast.LENGTH_LONG).show()

    private fun canInstallApks(): Boolean =
        Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()

    // Quietly checks for a new version when the app is opened (at most every 6 hours)
    private fun maybeAutoUpdate() {
        val prefs = getSharedPreferences("cc", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last_upd", 0L) < 6L * 60L * 60L * 1000L) return
        if (!canInstallApks()) return
        prefs.edit().putLong("last_upd", now).apply()
        Updater.check(this, true) { toastApp(it) }
    }

    private fun checkUpdateNow() {
        if (!canInstallApks()) {
            toast("Allow \"Install unknown apps\" for Context Clipboard, then tap again")
            tryStart(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        toast("Checking for updates...")
        Updater.check(this, false, { pct ->
            updateBar?.let { b ->
                if (b.isAttachedToWindow) {
                    b.visibility = View.VISIBLE
                    b.progress = pct
                }
            }
        }) { toastApp(it) }
    }

    private fun a11yEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val cn = ComponentName(this, CopyWatcherService::class.java)
        val full = cn.flattenToString()
        val short = cn.flattenToShortString()
        return enabled.split(':').any { it.equals(full, true) || it.equals(short, true) }
    }

    private fun tryStart(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Exception) {
            toast("Could not open settings")
        }
    }

    private fun renderSetup() {
        lastShown = null
        val prefs = getSharedPreferences("cc", Context.MODE_PRIVATE)
        val overlayOn = Settings.canDrawOverlays(this)
        val a11yOn = a11yEnabled()
        val bgOn = prefs.getBoolean("auto", false)

        showFrame("Auto popup setup", "Do these steps once", null, false) { list ->
            fun add(v: View, gap: Int = 10) {
                list.addView(v, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(gap) })
            }

            add(actionCard(if (overlayOn) "\u2713" else "1", if (overlayOn) C_GREEN else C_PURPLE,
                "Display over other apps",
                if (overlayOn) "Allowed" else "Tap, then allow for Context Clipboard") {
                tryStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }, 14)

            add(actionCard(if (a11yOn) "\u2713" else "2", if (a11yOn) C_GREEN else C_PURPLE,
                "Turn on copy detection",
                if (a11yOn) "On. A popup opens when you tap Copy" else "Tap, open Installed apps, turn on Context Clipboard") {
                tryStart(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            })

            add(actionCard(if (bgOn) "\u2713" else "3", if (bgOn) C_GREEN else C_PURPLE,
                "Keep running in background",
                if (bgOn) "Running. Tap to stop" else "Tap to start, and allow notifications and no battery limit") {
                if (bgOn) {
                    prefs.edit().putBoolean("auto", false).apply()
                    ClipService.stop(this)
                } else {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                    prefs.edit().putBoolean("auto", true).apply()
                    ClipService.start(this)
                    try {
                        startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                        )
                    } catch (_: Exception) {
                    }
                }
                renderSetup()
            })

            add(tv("UPDATES", 11f, C_SUB, true), 18)
            Updater.savedUpdate(this)?.let { sv ->
                add(actionCard("\uD83D\uDCE6", C_GREEN, "Update v${sv.name} is ready",
                    "Tap to install. The file stays saved until you install it", C_GREEN_BG) {
                    Updater.installSaved(this) { toastApp(it) }
                }, 8)
            }
            add(actionCard("\u2B07", C_GREEN, "Check for updates",
                "You have v" + Updater.currentName(this) + ". New versions install automatically") {
                checkUpdateNow()
            }, 8)
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                visibility = View.GONE
                progressTintList = ColorStateList.valueOf(C_GREEN)
            }
            updateBar = bar
            add(bar, 10)

            add(tv("OLX / AVAILABILITY MESSAGE", 11f, C_SUB, true), 18)
            add(actionCard("\u270F", C_BLUE, "Edit message", askMessage()) { editAskMessage() }, 8)

            add(tv("STUCK ON STEP 2?", 11f, C_SUB, true), 18)
            add(actionCard("\u2139", C_ORANGE, "Open app info",
                "If the switch is greyed out: tap the 3 dots, then Allow restricted settings") {
                tryStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }, 8)

            add(tv("ABOUT", 11f, C_SUB, true), 18)
            add(actionCard("\uD83D\uDC68\u200D\uD83D\uDCBB", C_PURPLE, "About developer",
                "$COMPANY  \u00B7  $DEV_NAME") {
                renderAbout()
            }, 8)

            add(actionCard("\uD83D\uDE80", C_PURPLE, "Done", "Back to your clipboard", C_PURPLE) {
                mode = 0
                render(readClipboard())
            }, 16)
        }
    }

    private fun renderAbout() {
        lastShown = null
        mode = 2
        showFrame(COMPANY, "Context Clipboard v" + Updater.currentName(this), null, false) { list ->
            fun add(v: View, gap: Int = 10) {
                list.addView(v, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(gap) })
            }

            add(tv("Software that works for you", 13f, C_SUB), 8)

            add(tv("DEVELOPER", 11f, C_SUB, true), 16)
            add(actionCard("\uD83D\uDC68\u200D\uD83D\uDCBB", C_PURPLE, DEV_NAME,
                "Founder and developer at $COMPANY") { }, 8)

            add(tv("CONTACT", 11f, C_SUB, true), 16)
            add(actionCard("\uD83D\uDCAC", C_GREEN, "WhatsApp", "0340 6738611", C_GREEN_BG) {
                openWhatsApp(DEV_PHONE, "Hello $DEV_NAME, I am using Context Clipboard.")
            }, 8)
            add(actionCard("\u2709", C_BLUE, "Email", DEV_EMAIL) {
                startSafe(Intent(Intent.ACTION_SENDTO,
                    Uri.parse("mailto:$DEV_EMAIL?subject=" + Uri.encode("Context Clipboard"))))
            }, 8)
            add(chipRow(listOf(
                Chip("Copy email") { copy(DEV_EMAIL, "Email copied") },
                Chip("Copy number") { copy(DEV_PHONE, "Number copied") }
            )), 8)

            add(actionCard("\u2190", C_PURPLE, "Back", null, C_PURPLE) {
                mode = 1
                renderSetup()
            }, 16)
            add(tv("\u00A9 2026 $COMPANY. All rights reserved.", 11f, C_SUB), 16)
        }
    }

    // ---------- Actions ----------

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun copy(text: String, msg: String) {
        Ignore.mark()
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("text", text))
        toast(msg)
    }

    private fun open(uri: String, action: String = Intent.ACTION_VIEW) {
        startSafe(Intent(action, Uri.parse(uri)))
    }

    private fun askMessage(): String {
        val m = getSharedPreferences("cc", Context.MODE_PRIVATE).getString("ask_msg", null)
        return if (m.isNullOrBlank()) "Hello, is this phone still available?" else m
    }

    private fun editAskMessage() {
        val prefs = getSharedPreferences("cc", Context.MODE_PRIVATE)
        val input = EditText(this)
        input.setText(askMessage())
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle("Message to send")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("ask_msg", input.text.toString().trim()).apply()
                renderSetup()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Opens the WhatsApp chat with this number directly (no contact needed).
    private fun openWhatsApp(number: String, text: String? = null) {
        val digits = e164(number).filter { it.isDigit() }
        val uri = Uri.parse(
            "https://api.whatsapp.com/send?phone=$digits" +
                    if (text != null) "&text=" + Uri.encode(text) else ""
        )
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b", null)) {
            try {
                val i = Intent(Intent.ACTION_VIEW, uri)
                if (pkg != null) i.setPackage(pkg)
                startActivity(i)
                finish()
                return
            } catch (_: Exception) {
            }
        }
        toast("WhatsApp not found")
    }

    private fun addToCalendar(f: Found, text: String) {
        val parts = f.extra.split("|")
        val begin = parts[0].toLongOrNull() ?: return
        val allDay = parts.getOrNull(1) == "true"
        val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + 3_600_000L)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, allDay)
            .putExtra(CalendarContract.Events.TITLE, text.take(60))
            .putExtra(CalendarContract.Events.DESCRIPTION, text.take(500))
        startSafe(i)
    }

    private fun startSafe(i: Intent) {
        try {
            startActivity(i)
            finish()
        } catch (e: Exception) {
            toast("No app found for this action")
        }
    }

    private fun saveContact(phone: String? = null, email: String? = null) {
        val i = Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
        phone?.let { i.putExtra(ContactsContract.Intents.Insert.PHONE, it) }
        email?.let { i.putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
        startSafe(i)
    }

    private fun erasePendingIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this, 1, Intent(this, ClearReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun scheduleErase(code: String, force: Boolean = false) {
        if (!force && lastScheduledOtp == code) return
        lastScheduledOtp = code
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setAndAllowWhileIdle(
            AlarmManager.RTC_WAKEUP,
            System.currentTimeMillis() + 60_000L,
            erasePendingIntent()
        )
    }

    private fun eraseNow() {
        Ignore.mark()
        sendBroadcast(Intent(this, ClearReceiver::class.java))
    }
}
