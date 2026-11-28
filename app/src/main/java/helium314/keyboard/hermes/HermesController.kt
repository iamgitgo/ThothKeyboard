// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
 */
object HermesController {
    private const val MAX_CHARS = 6000

    private val main = Handler(Looper.getMainLooper())
    private var anchor: WeakReference<View>? = null
    private var popup: PopupWindow? = null
    private var status: TextView? = null
    private var modeButtons: List<TextView> = emptyList()
    private var undoButton: TextView? = null
    private var busy = false
    private var scrollRef: HorizontalScrollView? = null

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
        popup?.dismiss(); popup = null
    }

    fun onAiKey(ime: LatinIME, connection: RichInputConnection) {
        if (popup != null) { dismiss(); return }
        val view = anchor?.get() ?: return
        if (isBlocked(ime)) { showPopup(view, ime, connection, "AI is off in password / e-mail fields", false); return }
        showPopup(view, ime, connection, "Pick a mode \u2014 tap sends this text to Hermes", true)
    }

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()

    private fun chip(v: View, text: String, accent: Boolean = false): TextView = TextView(v.context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(v, 12), dp(v, 6), dp(v, 12), dp(v, 6))
        background = GradientDrawable().apply {
            cornerRadius = dp(v, 16).toFloat()
            setColor(if (accent) 0xFF1565C0.toInt() else 0xFF455A64.toInt())
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(v, 3), 0, dp(v, 3), 0)
        layoutParams = lp
    }

    private fun showPopup(view: View, ime: LatinIME, connection: RichInputConnection, msg: String, enabled: Boolean) {
        val row = LinearLayout(view.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(view, 6), dp(view, 4), dp(view, 6), dp(view, 4))
        }
        val scroll = HorizontalScrollView(view.context).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF263238.toInt())
            addView(row)
        }
        val st = TextView(view.context).apply {
            text = msg; setTextColor(0xFFCFD8DC.toInt()); textSize = 13f
            setPadding(dp(view, 8), 0, dp(view, 8), 0)
        }
        status = st
        scrollRef = scroll
        val buttons = mutableListOf<TextView>()
        if (enabled) {
            HermesMode.entries.filter { !it.more }.forEach { m ->
                val b = chip(view, m.label, accent = m == HermesSettings.defaultMode(view.context))
                b.setOnClickListener { run(view, ime, connection, m) }
                row.addView(b); buttons += b
            }
            val moreBtn = chip(view, "More \u25B8")
            val extras = HermesMode.entries.filter { it.more }.map { m ->
                chip(view, m.label).also { b ->
                    b.visibility = View.GONE
                    b.setOnClickListener { run(view, ime, connection, m) }
                    buttons += b
                }
            }
            moreBtn.setOnClickListener {
                extras.forEach { it.visibility = View.VISIBLE }; moreBtn.visibility = View.GONE
                scroll.post { scroll.fullScroll(View.FOCUS_RIGHT) }
            }
            row.addView(moreBtn); extras.forEach { row.addView(it) }
            val u = chip(view, "Undo")
            u.visibility = if (undoOriginal != null) View.VISIBLE else View.GONE
            u.setOnClickListener { undo(ime, connection) }
            undoButton = u
            row.addView(u)
        }
        modeButtons = buttons
        row.addView(st)
        val close = chip(view, "\u2715")
        close.setOnClickListener { dismiss() }
        row.addView(close)

        val loc = IntArray(2); view.getLocationInWindow(loc)
        val pw = PopupWindow(scroll, view.width, view.height.coerceAtLeast(dp(view, 44)), false)
        pw.isOutsideTouchable = false
        pw.isClippingEnabled = false
        // Keyboard window is always bottom-aligned: place exactly over the toolbar/suggestion strip.
        val root = view.rootView
        pw.showAtLocation(root, Gravity.NO_GRAVITY, loc[0], loc[1])
        popup = pw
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
        status?.text = text
        // status sits at the end of the strip: scroll it into view and toast it so it is never missed
        scrollRef?.post { scrollRef?.fullScroll(View.FOCUS_RIGHT) }
        if (!b && text.isNotEmpty()) anchor?.get()?.let { android.widget.Toast.makeText(it.context, text, android.widget.Toast.LENGTH_SHORT).show() }
        modeButtons.forEach { it.isEnabled = !b; it.alpha = if (b) 0.4f else 1f }
    }

    private fun run(view: View, ime: LatinIME, connection: RichInputConnection, mode: HermesMode) {
        if (busy) return
        if (isBlocked(ime)) { setBusy(false, "AI is off in password / e-mail fields"); return }
        val read = readText(ime, connection)
        if (read == null) { setBusy(false, "Nothing to rewrite \u2014 type something first"); return }
        val (text, wasSelection, _) = read
        if (text.length > MAX_CHARS) { setBusy(false, "Too long (max $MAX_CHARS chars) \u2014 select a part"); return }
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx)
        val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in KeyboardHermes app"); return }
        setBusy(true, "Asking Hermes\u2026")
        Thread {
            val result = try { Result.success(HermesClient.rewrite(endpoint, token, text, mode)) }
            catch (e: HermesException) { Result.failure(e) }
            main.post { onResult(ime, connection, text, wasSelection, result) }
        }.start()
    }

    private fun onResult(ime: LatinIME, connection: RichInputConnection, sent: String, wasSelection: Boolean, result: Result<String>) {
        if (popup == null) { busy = false; return } // user closed it / switched field: drop silently
        val out = result.getOrNull()
        if (out == null) { setBusy(false, result.exceptionOrNull()?.message ?: "Failed"); return }
        // make sure the field still holds what we sent
        val now = readText(ime, connection)
        if (now == null || now.first != sent) { setBusy(false, "Text changed meanwhile \u2014 nothing replaced"); return }
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return }
        ic.beginBatchEdit()
        if (!wasSelection) ic.deleteSurroundingText(now.third.first, now.third.second)
        ic.commitText(out, 1)
        ic.endBatchEdit()
        undoOriginal = sent; undoResult = out
        undoButton?.visibility = View.VISIBLE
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
        ic.commitText(orig, 1)
        ic.endBatchEdit()
        undoOriginal = null; undoResult = null
        undoButton?.visibility = View.GONE
        setBusy(false, "Restored original")
    }
}
