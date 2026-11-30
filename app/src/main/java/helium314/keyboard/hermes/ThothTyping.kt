// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.edit
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.database.ClipboardDao
import java.lang.ref.WeakReference
import java.util.Calendar

/**
 * Thoth G: on/off switches + stored lists for the "Typing" settings page, and the Android glue for
 * smart-date chips and clipboard auto-clear. Everything stays on the phone; nothing typed is logged or sent.
 */
object ThothTyping {
    private const val PREFS = "hermes_typing"

    enum class Opt(val key: String, val title: String, val help: String) {
        FOLDERS("folders", "Snippet folders", "Folder chips (Suppliers, Brand, Personal) above your snippets."),
        SHORTCUTS("shortcuts", "Text shortcuts", "Type a short key then ; or space and it expands (list below). Never in password fields."),
        SMART_DATES("smart_dates", "Smart dates", "Type tomorrow, next Friday, in 3 days, kal, parso: a chip inserts the real date."),
        SPACE_SLIDE("space_slide", "Slide on space bar moves the cursor", "Long-press on space still switches English / Hinglish."),
        SELECTION_ROW("selection_row", "Selection helper row", "Word / Line / All, Cut, Copy, Paste appear when text is selected (and under ... > Edit)."),
        UNDO_REDO("undo_redo", "Undo and redo keys", "In the helper row and the ... menu."),
        CLIP_AUTOCLEAR("clip_autoclear", "Auto-clear sensitive clips after 60 s", "Copies flagged sensitive by Android or made in a password manager vanish from clipboard history after 60 s (pinned stay)."),
    }

    @Volatile private var ctx: Context? = null
    fun init(c: Context) { if (ctx == null) ctx = c.applicationContext; ThothClip.resumeSweeps(c.applicationContext) }
    private fun prefs(c: Context? = ctx) = c?.applicationContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(o: Opt): Boolean = prefs()?.getBoolean(o.key, true) ?: false
    fun isOn(c: Context, o: Opt): Boolean = prefs(c)?.getBoolean(o.key, true) ?: true
    fun set(c: Context, o: Opt, v: Boolean) { prefs(c)?.edit { putBoolean(o.key, v) } }

    // ---- shortcuts list ----
    fun shortcutsRaw(c: Context): String = prefs(c)?.getString("shortcuts_raw", ThothShortcuts.DEFAULT) ?: ThothShortcuts.DEFAULT
    fun setShortcutsRaw(c: Context, raw: String) { prefs(c)?.edit { putString("shortcuts_raw", raw) }; cachedRaw = null }

    @Volatile private var cachedRaw: String? = null
    @Volatile private var cachedMap: Map<String, String> = emptyMap()
    fun shortcutMap(): Map<String, String> {
        val c = ctx ?: return emptyMap()
        val raw = shortcutsRaw(c)
        if (raw != cachedRaw) { cachedMap = ThothShortcuts.parse(raw); cachedRaw = raw }
        return cachedMap
    }

    // ---- date format for smart dates / {date} ----
    fun dateFormat(c: Context): String = prefs(c)?.getString("date_format", ThothSmartDates.DEFAULT_FORMAT)?.takeIf { it.isNotBlank() } ?: ThothSmartDates.DEFAULT_FORMAT
    fun setDateFormat(c: Context, f: String) { prefs(c)?.edit { putString("date_format", f.trim()) } }

    /** Called by InputLogic when ';' or space ends a word. Returns the text to put in place of [word], or null. */
    @JvmStatic fun shortcutFor(word: String, inputType: Int): String? {
        if (!on(Opt.SHORTCUTS)) return null
        val exp = ThothShortcuts.lookup(shortcutMap(), word, HermesClient.isBlockedInputType(inputType)) ?: return null
        val now = Calendar.getInstance(); val c = ctx
        return ThothSnippetText.resolve(exp, ThothSmartDates.format(now, if (c != null) dateFormat(c) else ThothSmartDates.DEFAULT_FORMAT),
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(now.time))
    }

    @JvmStatic fun wordBefore(before: CharSequence?): String = if (before == null) "" else ThothShortcuts.wordBefore(before)
    @JvmStatic fun isShortcutTrigger(codePoint: Int) = ThothShortcuts.isTrigger(codePoint) && on(Opt.SHORTCUTS)
    @JvmStatic fun spaceSlideOn() = on(Opt.SPACE_SLIDE)
}

/** Chip over the suggestion strip that turns "tomorrow" / "next Friday" / "in 3 days" / "kal" into the real date. */
object ThothDateChips {
    private val main = Handler(Looper.getMainLooper())
    private var popup: PopupWindow? = null
    private var shownKey = ""

    /** Called after every selection / text change (debounced). Cheap: one getTextBeforeCursor and a few regexes. */
    @JvmStatic fun schedule(ime: LatinIME, connection: RichInputConnection) {
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ refresh(ime, connection) }, 90)
    }

    @JvmStatic fun hide() { main.removeCallbacksAndMessages(null); popup?.dismiss(); popup = null; shownKey = "" }

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()

    private fun refresh(ime: LatinIME, connection: RichInputConnection) {
        val view = HermesController.anchorView()
        if (view == null || !ThothTyping.on(ThothTyping.Opt.SMART_DATES) || !ime.isInputViewShown || HermesController.isBlocked(ime)
            || HermesController.isOpen || connection.hasSelection()) { hide(); return }
        val before = connection.getTextBeforeCursor(48, 0)
        val today = Calendar.getInstance()
        val hits = if (before == null) emptyList() else ThothSmartDates.find(before, today)
        if (hits.isEmpty()) { hide(); return }
        val fmt = ThothTyping.dateFormat(view.context)
        val key = hits.joinToString("|") { it.phrase + "=" + it.date.timeInMillis }
        if (key == shownKey && popup?.isShowing == true) return
        hide()
        val row = LinearLayout(view.context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(view, 6), dp(view, 4), dp(view, 6), dp(view, 4))
        }
        hits.forEach { h ->
            row.addView(TextView(view.context).apply {
                text = "\uD83D\uDCC5 " + ThothSmartDates.label(h, hits, fmt, today)
                setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setSingleLine()
                contentDescription = "Insert date " + ThothSmartDates.format(h.date, fmt)
                setPadding(dp(view, 12), dp(view, 6), dp(view, 12), dp(view, 6))
                background = GradientDrawable().apply { cornerRadius = dp(view, 16).toFloat(); setColor(0xFF1565C0.toInt()) }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(view, 3), 0, dp(view, 3), 0) }
                setOnClickListener { insert(ime, connection, h, fmt) }
            })
        }
        val frame = LinearLayout(view.context).apply { setBackgroundColor(0xE6263238.toInt()); addView(row) }
        frame.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val pw = PopupWindow(frame, ViewGroup.LayoutParams.WRAP_CONTENT, frame.measuredHeight, false)
        pw.isClippingEnabled = false
        pw.showAtLocation(view.rootView, Gravity.NO_GRAVITY, loc[0] + dp(view, 8), loc[1] - frame.measuredHeight)
        popup = pw; shownKey = key
    }

    private fun insert(ime: LatinIME, connection: RichInputConnection, h: ThothSmartDates.Hit, fmt: String) {
        val ic = ime.currentInputConnection ?: return
        connection.finishComposingText()
        val tail = ic.getTextBeforeCursor(h.phrase.length, 0)?.toString()
        if (tail == null || !tail.equals(h.phrase, ignoreCase = true)) { hide(); return } // cursor moved: do nothing
        val text = ThothSmartDates.format(h.date, fmt) + (if (h.phrase.endsWith(" ")) " " else "")
        ic.beginBatchEdit()
        ic.deleteSurroundingText(h.phrase.length, 0)
        ic.commitText(text, 1)
        ic.endBatchEdit()
        hide()
    }
}

/** Clipboard glue: sensitive clips expire after 60 s unless pinned. Only ids are remembered, never clip text. */
object ThothClip {
    private val tracker = ThothClipRules.Tracker()
    private val main = Handler(Looper.getMainLooper())
    private var appCtx: Context? = null
    private var imeRef: WeakReference<LatinIME>? = null

    private fun prefs(c: Context) = c.getSharedPreferences("hermes_typing", Context.MODE_PRIVATE)

    fun resumeSweeps(c: Context) {
        if (appCtx == null) { appCtx = c; tracker.load(prefs(c).getString("clip_expiry", "") ?: "") }
        sweep(c)
    }

    /** Call after a text clip was stored. [osFlag] = IS_SENSITIVE extra of the copied clip. */
    @JvmStatic fun onTextClip(ime: LatinIME, text: String, osFlag: Boolean?) {
        val c = ime.applicationContext
        if (appCtx == null) resumeSweeps(c)
        if (!ThothTyping.isOn(c, ThothTyping.Opt.CLIP_AUTOCLEAR)) return
        // copied while the keyboard sits in a password field (e.g. a revealed password) counts as sensitive too
        val passwordField = ime.currentInputEditorInfo?.let { helium314.keyboard.latin.utils.InputTypeUtils.isPasswordInputType(it.inputType) } ?: false
        if (!ThothClipRules.isSensitive(osFlag, ime.currentInputEditorInfo?.packageName, passwordField)) return
        val dao = ClipboardDao.getInstance(c) ?: return
        val id = dao.getAll().firstOrNull { it.text == text }?.id ?: return
        imeRef = WeakReference(ime)
        tracker.mark(id, System.currentTimeMillis())
        prefs(c).edit { putString("clip_expiry", tracker.encode()) }
        main.postDelayed({ sweep(c) }, ThothClipRules.SENSITIVE_TTL_MS + 250)
    }

    /** Wipes due items (unpinned only). Safe to call any time. */
    @JvmStatic fun sweep(c: Context) {
        val dao = ClipboardDao.getInstance(c) ?: return
        val all = dao.getAll()
        val due = tracker.sweep(System.currentTimeMillis(), { id -> all.firstOrNull { it.id == id }?.isPinned == true }, { id -> all.any { it.id == id } })
        due.forEach { id ->
            val text = all.firstOrNull { it.id == id }?.text
            dao.removeUnpinnedById(id)
            // also drop the live system clip if it still holds the same secret
            try {
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                val cur = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(c)?.toString()
                if (text != null && cur == text) ClipboardManagerCompat.clearPrimaryClip(cm)
            } catch (_: Exception) {}
        }
        prefs(c).edit { putString("clip_expiry", tracker.encode()) }
        tracker.nextDueAt()?.let { at -> main.postDelayed({ sweep(c) }, (at - System.currentTimeMillis()).coerceIn(500, ThothClipRules.SENSITIVE_TTL_MS) + 250) }
    }

    /** Manual clear: unpinned only (pins stay), or everything. */
    fun clearAll(c: Context, includePinned: Boolean) {
        val dao = ClipboardDao.getInstance(c) ?: return
        if (includePinned) dao.clear() else dao.clearNonPinned()
        try { ClipboardManagerCompat.clearPrimaryClip(c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager) } catch (_: Exception) {}
        tracker.load(""); prefs(c).edit { putString("clip_expiry", "") }
    }
}
