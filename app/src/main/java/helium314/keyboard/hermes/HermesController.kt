// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.ExtractedTextRequest
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputConnection
import java.lang.ref.WeakReference

/**
 * The AI toolbar key: shows a strip of modes over the toolbar. Nothing is ever sent unless the user taps a mode.
 * Text is held in memory only for the duration of one request / undo. Nothing is logged.
 * Strip pages: MAIN (4 modes) -> More (tones, Reply, Telegram) / Tools (Snippets, Date, Time, Calc) -> Snippets -> Blanks.
 */
object HermesController {
    private const val MAX_CHARS = 6000

    private enum class Page { MAIN, MORE, TOOLS, SNIPPETS, BLANKS }

    private val main = Handler(Looper.getMainLooper())
    private var anchor: WeakReference<View>? = null
    private var popup: PopupWindow? = null
    private var row: LinearLayout? = null
    private var status: TextView? = null
    private var modeButtons: List<TextView> = emptyList()
    private var busy = false
    private var scrollRef: HorizontalScrollView? = null
    private var page = Page.MAIN
    private var statusText = ""

    // undo state (memory only)
    private var undoOriginal: String? = null
    private var undoResult: String? = null

    fun setAnchor(v: View) { anchor = WeakReference(v) }

    /** called when the user switches to another text field / the keyboard is hidden */
    fun onFieldChanged() {
        dismiss()
        undoOriginal = null; undoResult = null
    }

    fun isBlocked(ime: LatinIME): Boolean =
        ime.currentInputEditorInfo?.let { HermesClient.isBlockedInputType(it.inputType) } ?: true

    fun dismiss() {
        main.removeCallbacksAndMessages(null)
        popup?.dismiss(); popup = null; row = null
    }

    fun onAiKey(ime: LatinIME, connection: RichInputConnection) {
        if (popup != null) { dismiss(); return }
        val view = anchor?.get() ?: return
        page = Page.MAIN
        if (isBlocked(ime)) { statusText = "AI is off in password / e-mail fields"; showPopup(view, ime, connection, false); return }
        statusText = "Pick a mode \u2014 tap sends this text to Hermes"
        showPopup(view, ime, connection, true)
    }

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()

    private fun chip(v: View, text: String, accent: Boolean = false, tool: Boolean = false): TextView = TextView(v.context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(v, 12), dp(v, 6), dp(v, 12), dp(v, 6))
        background = GradientDrawable().apply {
            cornerRadius = dp(v, 16).toFloat()
            setColor(if (accent) 0xFF1565C0.toInt() else if (tool) 0xFF2E7D32.toInt() else 0xFF455A64.toInt())
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(v, 3), 0, dp(v, 3), 0)
        layoutParams = lp
    }

    private fun showPopup(view: View, ime: LatinIME, connection: RichInputConnection, enabled: Boolean) {
        val r = LinearLayout(view.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(view, 6), dp(view, 4), dp(view, 6), dp(view, 4))
        }
        val scroll = HorizontalScrollView(view.context).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF263238.toInt())
            addView(r)
        }
        row = r
        scrollRef = scroll
        render(view, ime, connection, enabled)

        val loc = IntArray(2); view.getLocationInWindow(loc)
        val pw = PopupWindow(scroll, view.width, view.height.coerceAtLeast(dp(view, 44)), false)
        pw.isOutsideTouchable = false
        pw.isClippingEnabled = false
        // Keyboard window is always bottom-aligned: place exactly over the toolbar/suggestion strip.
        pw.showAtLocation(view.rootView, Gravity.NO_GRAVITY, loc[0], loc[1])
        popup = pw
    }

    /** (Re)builds the strip contents for the current [page]. */
    private fun render(view: View, ime: LatinIME, connection: RichInputConnection, enabled: Boolean) {
        val r = row ?: return
        r.removeAllViews()
        val buttons = mutableListOf<TextView>()
        fun add(label: String, accent: Boolean = false, tool: Boolean = false, onTap: () -> Unit) {
            val b = chip(view, label, accent, tool)
            b.setOnClickListener { onTap() }
            r.addView(b); buttons += b
        }
        fun go(p: Page) { page = p; render(view, ime, connection, enabled); scrollRef?.scrollTo(0, 0) }
        fun modes(list: List<HermesMode>) = list.forEach { m ->
            add(m.label, accent = m == HermesSettings.defaultMode(view.context)) { run(view, ime, connection, m) }
        }
        if (enabled) when (page) {
            Page.MAIN -> {
                modes(HermesMode.entries.filter { !it.more })
                add("More \u25B8") { go(Page.MORE) }
                add("Tools \u25B8", tool = true) { go(Page.TOOLS) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.MORE -> {
                add("\u25C2 Back") { go(Page.MAIN) }
                modes(HermesMode.entries.filter { it.more })
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.TOOLS -> {
                add("\u25C2 Back") { go(Page.MAIN) }
                add("Snippets", tool = true) { go(Page.SNIPPETS) }
                add("Date", tool = true) { insertPlain(ime, connection, HermesTools.dateStamp()) }
                add("Time", tool = true) { insertPlain(ime, connection, HermesTools.timeStamp()) }
                add("Date+time", tool = true) { insertPlain(ime, connection, HermesTools.dateTimeStamp()) }
                add("= Calc", tool = true) { calcOrConvert(view, ime, connection) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.SNIPPETS -> {
                add("\u25C2 Back") { go(Page.TOOLS) }
                val snippets = HermesSnippets.list(view.context)
                if (snippets.isEmpty()) statusText = "No snippets \u2014 add them in the Thoth Keyboard app"
                snippets.forEach { s -> add(s.name, tool = true) { insertSnippet(view, ime, connection, s, enabled) } }
            }
            Page.BLANKS -> {
                add("Next blank \u25B8", accent = true) { nextBlank(view, ime, connection, enabled) }
                add("Done") { go(Page.MAIN) }
            }
        }
        modeButtons = buttons
        val st = TextView(view.context).apply {
            text = statusText; setTextColor(0xFFCFD8DC.toInt()); textSize = 13f
            setPadding(dp(view, 8), 0, dp(view, 8), 0)
        }
        status = st
        r.addView(st)
        val close = chip(view, "\u2715")
        close.setOnClickListener { dismiss() }
        r.addView(close)
    }

    private fun readText(ime: LatinIME, connection: RichInputConnection): Triple<String, Boolean, Pair<Int, Int>>? {
        connection.finishComposingText()
        val sel = connection.getSelectedText(0)?.toString()
        if (!sel.isNullOrEmpty()) return Triple(sel, true, 0 to 0)
        val before = connection.getTextBeforeCursor(MAX_CHARS, 0)?.toString() ?: ""
        val after = connection.getTextAfterCursor(MAX_CHARS, 0)?.toString() ?: ""
        if (before.isEmpty() && after.isEmpty()) return null
        return Triple(before + after, false, before.length to after.length)
    }

    private fun setBusy(b: Boolean, text: String) {
        busy = b
        statusText = text
        status?.text = text
        // status sits at the end of the strip: scroll it into view and toast it so it is never missed
        scrollRef?.post { scrollRef?.fullScroll(View.FOCUS_RIGHT) }
        if (!b && text.isNotEmpty()) anchor?.get()?.let { android.widget.Toast.makeText(it.context, text, android.widget.Toast.LENGTH_SHORT).show() }
        modeButtons.forEach { it.isEnabled = !b; it.alpha = if (b) 0.4f else 1f }
    }

    private fun clipboardText(ctx: Context): String? =
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.takeIf { it.isNotBlank() }

    private fun run(view: View, ime: LatinIME, connection: RichInputConnection, mode: HermesMode) {
        if (busy) return
        if (isBlocked(ime)) { setBusy(false, "AI is off in password / e-mail fields"); return }
        var read = readText(ime, connection)
        var fromClipboard = false
        if (read == null && mode == HermesMode.REPLY) {
            // empty field: Reply uses the copied message (only because the user tapped Reply)
            clipboardText(view.context)?.take(MAX_CHARS)?.let { read = Triple(it, false, 0 to 0); fromClipboard = true }
        }
        val r = read
        if (r == null) {
            setBusy(false, if (mode == HermesMode.REPLY) "Copy the message first (or paste it here)" else "Nothing to rewrite \u2014 type something first")
            return
        }
        val (text, wasSelection, _) = r
        if (text.length > MAX_CHARS) { setBusy(false, "Too long (max $MAX_CHARS chars) \u2014 select a part"); return }
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx)
        val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return }
        setBusy(true, "Asking Hermes\u2026")
        Thread {
            val result = try { Result.success(HermesClient.rewrite(endpoint, token, text, mode)) }
            catch (e: HermesException) { Result.failure(e) }
            main.post { onResult(view, ime, connection, text, wasSelection, fromClipboard, result) }
        }.start()
    }

    private fun onResult(view: View, ime: LatinIME, connection: RichInputConnection, sent: String, wasSelection: Boolean,
                         fromClipboard: Boolean, result: Result<String>) {
        if (popup == null) { busy = false; return } // user closed it / switched field: drop silently
        val out = result.getOrNull()
        if (out == null) { setBusy(false, result.exceptionOrNull()?.message ?: "Failed"); return }
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return }
        if (fromClipboard) {
            // field was empty: just insert the reply
            if (readText(ime, connection) != null) { setBusy(false, "Text changed meanwhile \u2014 nothing inserted"); return }
            ic.commitText(out, 1)
            undoOriginal = ""; undoResult = out
        } else {
            // make sure the field still holds what we sent
            val now = readText(ime, connection)
            if (now == null || now.first != sent) { setBusy(false, "Text changed meanwhile \u2014 nothing replaced"); return }
            ic.beginBatchEdit()
            if (!wasSelection) ic.deleteSurroundingText(now.third.first, now.third.second)
            ic.commitText(out, 1)
            ic.endBatchEdit()
            undoOriginal = sent; undoResult = out
        }
        busy = false
        render(view, ime, connection, true) // shows the Undo chip
        setBusy(false, "Done \u2014 Undo available")
    }

    private fun undo(ime: LatinIME, connection: RichInputConnection) {
        val orig = undoOriginal ?: return
        val res = undoResult ?: return
        connection.finishComposingText()
        val tail = connection.getTextBeforeCursor(res.length, 0)?.toString()
        val ic = ime.currentInputConnection
        if (ic == null || tail != res) { setBusy(false, "Can't undo (cursor moved)"); return }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(res.length, 0)
        if (orig.isNotEmpty()) ic.commitText(orig, 1)
        ic.endBatchEdit()
        undoOriginal = null; undoResult = null
        anchor?.get()?.let { render(it, ime, connection, true) }
        setBusy(false, "Restored original")
    }

    // ---------------- Phase 2: local tools (no AI; only currency rates touch the network) ----------------

    private fun insertPlain(ime: LatinIME, connection: RichInputConnection, text: String) {
        val ic = ime.currentInputConnection ?: return
        connection.finishComposingText()
        ic.commitText(text, 1)
        undoOriginal = ""; undoResult = text
        anchor?.get()?.let { render(it, ime, connection, true) }
        setBusy(false, "Inserted")
    }

    private fun insertSnippet(view: View, ime: LatinIME, connection: RichInputConnection, s: HermesSnippets.Snippet, enabled: Boolean) {
        val ic = ime.currentInputConnection ?: return
        connection.finishComposingText()
        ic.commitText(s.body, 1)
        undoOriginal = ""; undoResult = s.body
        if (HermesSnippets.hasBlanks(s.body)) {
            page = Page.BLANKS
            statusText = "Type the answer, then tap Next blank"
            render(view, ime, connection, enabled)
            // select the first blank of the text just inserted
            val ex = ic.getExtractedText(ExtractedTextRequest(), 0)
            if (ex?.text != null) {
                val start = (ex.startOffset + ex.selectionStart - s.body.length).coerceAtLeast(0)
                HermesSnippets.nextBlank(ex.text.toString(), (start - ex.startOffset).coerceAtLeast(0))
                    ?.let { ic.setSelection(it.first + ex.startOffset, it.last + 1 + ex.startOffset) }
            }
        } else {
            page = Page.TOOLS
            render(view, ime, connection, enabled)
            setBusy(false, "Inserted \u201C${s.name}\u201D")
        }
    }

    /** Selects the next {blank} after the cursor so the next typing replaces it. */
    private fun nextBlank(view: View, ime: LatinIME, connection: RichInputConnection, enabled: Boolean) {
        val ic = ime.currentInputConnection ?: return
        connection.finishComposingText()
        val ex = ic.getExtractedText(ExtractedTextRequest(), 0)
        val text = ex?.text?.toString()
        if (text == null) { setBusy(false, "This field can't tap through blanks"); return }
        val from = maxOf(ex.selectionStart, ex.selectionEnd)
        val hit = HermesSnippets.nextBlank(text, from)
        if (hit == null) {
            page = Page.MAIN; render(view, ime, connection, enabled)
            setBusy(false, "All blanks filled")
        } else {
            ic.setSelection(hit.first + ex.startOffset, hit.last + 1 + ex.startOffset)
            setBusy(false, "")
        }
    }

    /** "12*5+3" -> "63"; "100 usd to inr" -> "8,300.00 INR" (rates fetched from the Hermes route). */
    private fun calcOrConvert(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (busy) return
        connection.finishComposingText()
        val before = connection.getTextBeforeCursor(200, 0)?.toString() ?: ""
        HermesTools.findCurrency(before)?.let { (matched, parts) ->
            val ctx = view.context.applicationContext
            val endpoint = HermesSettings.endpoint(ctx); val token = HermesSettings.token(ctx) ?: ""
            setBusy(true, "Getting rates\u2026")
            Thread {
                val res = try { Result.success(HermesTools.convert(endpoint, token, parts.first, parts.second, parts.third)) }
                catch (e: HermesException) { Result.failure(e) }
                main.post {
                    if (popup == null) { busy = false; return@post }
                    val v = res.getOrNull()
                    if (v == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed"); return@post }
                    val tail = connection.getTextBeforeCursor(matched.length, 0)?.toString()
                    if (tail != matched) { setBusy(false, "Text changed meanwhile"); return@post }
                    val out = String.format(java.util.Locale.US, "%,.2f %s", v, parts.third)
                    replaceTail(ime, matched, out)
                    busy = false
                    anchor?.get()?.let { render(it, ime, connection, true) }
                    setBusy(false, "Converted \u2014 Undo available")
                }
            }.start()
            return
        }
        val c = HermesTools.findCalc(before)
        if (c == null) { setBusy(false, "Type e.g. 12*5+3 or 100 usd to inr, then tap Calc"); return }
        replaceTail(ime, c.first, HermesTools.fmt(c.second))
        anchor?.get()?.let { render(it, ime, connection, true) }
        setBusy(false, "Calculated \u2014 Undo available")
    }

    private fun replaceTail(ime: LatinIME, matched: String, out: String) {
        val ic = ime.currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(matched.length, 0)
        ic.commitText(out, 1)
        ic.endBatchEdit()
        undoOriginal = matched; undoResult = out
    }
}
