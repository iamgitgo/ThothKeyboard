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
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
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

    // Thoth E: WRITE / TRANS / EXPLAIN = the grouped writing helpers under More; TONE = the formal-to-casual slider
    private enum class Page { MAIN, MORE, TOOLS, SNIPPETS, BLANKS, SEND, SHORTCUTS, MAC, CLIPS, OVERFLOW, WRITE, TRANS, EXPLAIN, TONE }

    /** Where the tone slider's Back chip returns to (the main strip when Tone is pinned, else the Write page). */
    private var toneBack = Page.WRITE
    private var toneStep = ThothWrite.Tone.DEFAULT

    /** v2b: the page the icon strip opened (AI -> MAIN, Tools -> TOOLS, ...). Back on that page closes the row. */
    private var home = Page.MAIN
    private var profile = AppProfile.DEFAULT
    private var armed: String? = null            // shortcut waiting for its confirming second tap
    private var macClips: List<String> = emptyList() // fetched on tap, memory only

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

    // v2: in-flight request (cancellable), result waiting in the preview bar, preview/undo bar window (memory only, never logged)
    // Thoth S: [back] = English back-translation under a Spanish preview; [copied] = "Translate copied text" (read-only: no Replace)
    // Thoth E: [apply] = how the first button writes (Replace / Insert at cursor / replace dictated tail); [pinyin] = optional Chinese check line
    private class Pending(val sent: String, val out: String, val wasSelection: Boolean, val fromClipboard: Boolean, val mode: ModeRef,
                          val back: String? = null, val copied: Boolean = false,
                          val apply: ThothWrite.Apply = ThothWrite.Apply.REPLACE, val pinyin: String? = null)
    private var call: HermesCall? = null
    private var pending: Pending? = null
    private var barPopup: PopupWindow? = null
    private var busyShown = false
    private var redraw: (() -> Unit)? = null
    private const val UNDO_BAR_MS = 10_000L

    // undo state (memory only)
    private var undoOriginal: String? = null
    private var undoResult: String? = null

    fun setAnchor(v: View) { anchor = WeakReference(v); ThothPrivacy.attach(v.context) }

    /** Kill switch preflight for every tap that would use the network: shows the offline message and returns true. */
    private fun offlineBlock(): Boolean {
        if (!ThothPrivacy.isOffline()) return false
        setBusy(false, ThothPrivacy.OFFLINE_MESSAGE)
        return true
    }
    fun anchorView(): View? = anchor?.get()

    /** True while one of our rows (Tools / Snippets / Send / ...) is open; used by the Back gesture handler. */
    val isOpen get() = popup != null

    /** called when the user switches to another text field / the keyboard is hidden */
    fun onFieldChanged() {
        ThothVoice.cancel() // v2c: dictation never carries over to another field
        dismiss()
        undoOriginal = null; undoResult = null
        macClips = emptyList(); armed = null
    }

    fun isBlocked(ime: LatinIME): Boolean =
        ime.currentInputEditorInfo?.let { HermesClient.isBlockedInputType(it.inputType) } ?: true

    fun dismiss() {
        main.removeCallbacksAndMessages(null)
        call?.cancel(); call = null; busy = false; busyShown = false; redraw = null
        dismissBar(); pending = null
        popup?.dismiss(); popup = null; row = null
    }

    private fun dismissBar() { barPopup?.dismiss(); barPopup = null }

    fun onAiKey(ime: LatinIME, connection: RichInputConnection) = open(ime, connection, Page.MAIN)

    /** v2b icon strip: Tools / Snippets / Send / ... overflow open their row over the strip (AI and Emoji have their own paths). */
    fun onStripKey(ime: LatinIME, connection: RichInputConnection, code: Int) {
        val start = when (code) {
            KeyCode.HERMES_TOOLS -> Page.TOOLS
            KeyCode.HERMES_SNIPPETS -> Page.SNIPPETS
            KeyCode.HERMES_SEND -> Page.SEND
            KeyCode.HERMES_MENU -> Page.OVERFLOW
            else -> return
        }
        open(ime, connection, start)
    }

    /** Opens the row at [start]; tapping the same icon again closes it, another icon switches. */
    private fun open(ime: LatinIME, connection: RichInputConnection, start: Page) {
        if (popup != null) { val same = home == start; dismiss(); if (same) return }
        val view = anchor?.get() ?: return
        page = start; home = start
        armed = null
        profile = AppProfile.forPackage(ime.currentInputEditorInfo?.packageName)
        if (isBlocked(ime)) { statusText = HermesErrors.BLOCKED; showPopup(view, ime, connection, false); return }
        if (ThothPrivacy.isOffline() && (start == Page.MAIN || start == Page.SEND)) { // kill switch: AI + Send rows are network only
            statusText = ThothPrivacy.OFFLINE_MESSAGE; showPopup(view, ime, connection, false); return
        }
        statusText = when {
            start != Page.MAIN -> ""
            profile == AppProfile.DEFAULT -> "Pick a mode \u2014 tap sends this text to Hermes"
            else -> "${profile.label} profile \u2014 tap sends this text to Hermes"
        }
        showPopup(view, ime, connection, true)
        // Thoth S: per-app Spanish mode. The tap on the AI key IS the user's tap: it opens the ES preview at once.
        // Only the package name decides this; nothing on screen is read and nothing is sent without Replace/Copy.
        if (start == Page.MAIN && HermesSettings.spanishModeOn(view.context, ime.currentInputEditorInfo?.packageName))
            run(view, ime, connection, ModeRef.Builtin(HermesMode.TRANSLATE_ES))
    }

    /** Where a Back chip goes from [p]; null = close the row. */
    private fun backTarget(p: Page): Page? = when (p) {
        Page.MORE -> Page.MAIN
        Page.WRITE, Page.TRANS, Page.EXPLAIN -> Page.MORE
        Page.TONE -> toneBack
        Page.SNIPPETS -> if (home == Page.SNIPPETS) null else Page.TOOLS
        Page.SHORTCUTS -> if (home == Page.OVERFLOW) Page.OVERFLOW else Page.SEND
        Page.CLIPS -> Page.OVERFLOW
        else -> null
    }

    /** Runs a normal keyboard code (Settings, Clipboard) from a chip, after closing our row. */
    private fun sendCode(ime: LatinIME, code: Int) {
        dismiss()
        ime.onCodeInput(code, helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE,
            helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE, false)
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
            addView(r)
            clipToPadding = false
            setPadding(0, 0, dp(view, 56), 0) // room for the pinned close button
        }
        // v2b: the close button stays pinned at the right end (the icon strip, and with it the AI toggle, is covered while the row is open)
        val close = chip(view, "\u2715").apply {
            contentDescription = "Close"
            setOnClickListener { dismiss() }
            elevation = dp(view, 4).toFloat()
            layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL; setMargins(dp(view, 3), 0, dp(view, 8), 0)
            }
        }
        val frame = android.widget.FrameLayout(view.context).apply {
            setBackgroundColor(0xFF263238.toInt())
            addView(scroll, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(close)
        }
        row = r
        scrollRef = scroll
        render(view, ime, connection, enabled)

        val loc = IntArray(2); view.getLocationInWindow(loc)
        val pw = PopupWindow(frame, view.width, view.height.coerceAtLeast(dp(view, 44)), false)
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
        redraw = { render(view, ime, connection, enabled) }
        if (busy && call != null) { // v2: spinner + Cancel while a rewrite is running
            busyShown = true
            r.addView(android.widget.ProgressBar(view.context).apply {
                isIndeterminate = true
                layoutParams = LinearLayout.LayoutParams(dp(view, 26), dp(view, 26)).apply { setMargins(dp(view, 8), 0, dp(view, 8), 0) }
            })
            val st = TextView(view.context).apply { text = statusText; setTextColor(0xFFCFD8DC.toInt()); textSize = 14f; setPadding(0, 0, dp(view, 10), 0) }
            status = st; r.addView(st)
            r.addView(chip(view, "Cancel").apply {
                (background as GradientDrawable).setColor(0xFFC62828.toInt())
                setOnClickListener { cancelRequest() }
            })
            modeButtons = emptyList()
            return
        }
        busyShown = false
        val buttons = mutableListOf<TextView>()
        fun add(label: String, accent: Boolean = false, tool: Boolean = false, onTap: () -> Unit) {
            val b = chip(view, label, accent, tool)
            b.setOnClickListener { onTap() }
            r.addView(b); buttons += b
        }
        fun go(p: Page) { page = p; armed = null; render(view, ime, connection, enabled); scrollRef?.scrollTo(0, 0) }
        fun modes(list: List<ModeRef>) = list.forEach { m ->
            add(m.label, accent = m.builtin != null && m.builtin == HermesSettings.defaultMode(view.context)) { run(view, ime, connection, m) }
        }
        if (enabled) when (page) {
            Page.MAIN -> {
                // v2b: AI row = pinned modes first, More after. Tools / Send / Mac / per-app extras live in the icon strip + ... menu.
                modes(HermesPins.mainRefs(HermesSettings.pinnedRefs(view.context), profile))
                // Thoth S: ES = translate what is typed into friendly business Spanish (preview + English back-translation)
                add("ES", accent = spanishOn(view, ime)) { run(view, ime, connection, ModeRef.Builtin(HermesMode.TRANSLATE_ES)) }
                add("More \u25B8") { go(Page.MORE) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.OVERFLOW -> {
                add("Ask Isha \u2728", accent = true) { openVoice(view) } // v2c: sparkle name, never confused with the dictation mic
                add("Translate copied", tool = true) { translateCopied(view, ime, connection) }
                add(spanishToggleLabel(view, ime), accent = spanishOn(view, ime)) { toggleSpanish(view, ime, connection) }
                add(cleanToggleLabel(view), accent = HermesSettings.dictateClean(view.context)) { toggleClean(view, ime, connection) }
                add("Mac clips", tool = true) { fetchMacClips(view, ime, connection) }
                add("Send to Mac", tool = true) { sendToMac(view, ime, connection) }
                add("Clipboard", tool = true) { sendCode(ime, KeyCode.CLIPBOARD) }
                add("Settings", tool = true) { sendCode(ime, KeyCode.SETTINGS) }
                add("Shortcuts \u25B8", tool = true) { go(Page.SHORTCUTS) }
                profile.quick.forEach { t -> add(t.label, tool = true) { sendTo(view, ime, connection, t) } }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.MORE -> {
                add("\u25C2 Back") { go(backTarget(Page.MORE) ?: Page.MAIN) }
                // Thoth E: the writing helpers live in three groups, right after Back so they are seen first; the older flat modes follow
                ModeGroup.entries.forEach { g -> add("${g.title} \u25B8", tool = true) { go(groupPage(g)) } }
                add("Translate copied", tool = true) { translateCopied(view, ime, connection) }
                add(spanishToggleLabel(view, ime), accent = spanishOn(view, ime)) { toggleSpanish(view, ime, connection) }
                add(cleanToggleLabel(view), accent = HermesSettings.dictateClean(view.context)) { toggleClean(view, ime, connection) }
                modes(HermesPins.moreFlatRefs(HermesPins.mainRefs(HermesSettings.pinnedRefs(view.context), profile), HermesSettings.customModes(view.context)))
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.WRITE, Page.TRANS, Page.EXPLAIN -> {
                add("\u25C2 Back") { go(Page.MORE) }
                modes(HermesPins.groupRefs(pageGroup(page)))
                if (page == Page.TRANS) add(pinyinToggleLabel(view), accent = HermesSettings.showPinyin(view.context)) { togglePinyin(view, ime, connection) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.TONE -> {
                add("\u25C2 Back") { go(toneBack) }
                // Apply sits right after Back so it is always on screen (the slider row is wider than the phone)
                add("Apply", accent = true) { HermesSettings.setToneStep(view.context, toneStep); run(view, ime, connection, ModeRef.Builtin(ThothWrite.Tone.modeFor(toneStep)), fromSlider = true) }
                val tl = TextView(view.context).apply {
                    text = ThothWrite.Tone.label(toneStep); setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER; minWidth = dp(view, 92); setSingleLine()
                }
                val sb = android.widget.SeekBar(view.context).apply {
                    max = ThothWrite.Tone.STEPS - 1; progress = toneStep
                    contentDescription = "Tone: formal to casual"
                    setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                            toneStep = ThothWrite.Tone.stepFromProgress(p); tl.text = ThothWrite.Tone.label(toneStep)
                        }
                        override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                        override fun onStopTrackingTouch(s: android.widget.SeekBar?) { HermesSettings.setToneStep(view.context, toneStep) }
                    })
                    layoutParams = LinearLayout.LayoutParams(dp(view, 150), ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                r.addView(TextView(view.context).apply { text = "Formal"; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f })
                r.addView(sb)
                r.addView(TextView(view.context).apply { text = "Casual"; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f })
                r.addView(tl)
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.TOOLS -> {
                add("\u2715 Close") { dismiss() }
                add("Snippets", tool = true) { go(Page.SNIPPETS) }
                add("Date", tool = true) { insertPlain(ime, connection, HermesTools.dateStamp()) }
                add("Time", tool = true) { insertPlain(ime, connection, HermesTools.timeStamp()) }
                add("Date+time", tool = true) { insertPlain(ime, connection, HermesTools.dateTimeStamp()) }
                add("= Calc", tool = true) { calcOrConvert(view, ime, connection) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.SNIPPETS -> {
                add("\u25C2 Back") { backTarget(Page.SNIPPETS)?.let { go(it) } ?: dismiss() }
                val snippets = HermesSnippets.list(view.context)
                if (snippets.isEmpty()) statusText = "No snippets \u2014 add them in the Thoth Keyboard app"
                snippets.forEach { s -> add(s.name, tool = true) { insertSnippet(view, ime, connection, s, enabled) } }
            }
            Page.SEND -> {
                add("\u2715 Close") { dismiss() }
                HermesMac.Target.entries.forEach { t -> add(t.label, tool = true) { sendTo(view, ime, connection, t) } }
                add("Ask Isha \u2728", tool = true) { openVoice(view) } // opens the Isha assistant app; NOT dictation (that is the mic icon)
                add("Shortcuts \u25B8", tool = true) { go(Page.SHORTCUTS) }
            }
            Page.SHORTCUTS -> {
                add("\u25C2 Back") { go(backTarget(Page.SHORTCUTS) ?: Page.SEND) }
                HermesMac.Shortcut.entries.forEach { s ->
                    val isArmed = armed == s.wire
                    add(if (isArmed) "Tap again: ${s.label}" else s.label, accent = isArmed, tool = !isArmed) { shortcut(view, ime, connection, s) }
                }
            }
            Page.MAC -> {
                add("\u25C2 Back") { go(Page.OVERFLOW) }
                add("Send to Mac", tool = true) { sendToMac(view, ime, connection) }
                add("Mac clips \u25B8", tool = true) { fetchMacClips(view, ime, connection) }
            }
            Page.CLIPS -> {
                add("\u25C2 Back") { go(backTarget(Page.CLIPS) ?: Page.OVERFLOW) }
                if (macClips.isEmpty()) statusText = "Mac clipboard is empty"
                macClips.forEach { c ->
                    val shown = c.replace(Regex("\\s+"), " ").trim().let { if (it.length > 24) it.take(24) + "\u2026" else it }
                    add(shown, tool = true) { insertPlain(ime, connection, c) }
                }
            }
            Page.BLANKS -> {
                add("Next blank \u25B8", accent = true) { nextBlank(view, ime, connection, enabled) }
                add("Done") { go(home) }
            }
        }
        modeButtons = buttons
        val st = TextView(view.context).apply {
            text = statusText; setTextColor(0xFFCFD8DC.toInt()); textSize = 13f
            setPadding(dp(view, 8), 0, dp(view, 8), 0)
        }
        status = st
        r.addView(st)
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
        if (busyShown && !b) { call = null; redraw?.invoke() }
        status?.text = text
        // v2: keep the strip at the left so the pinned modes never scroll away; the toast below carries the message
        scrollRef?.post { scrollRef?.scrollTo(0, 0) }
        if (!b && text.isNotEmpty()) anchor?.get()?.let { android.widget.Toast.makeText(it.context, text, android.widget.Toast.LENGTH_SHORT).show() }
        modeButtons.forEach { it.isEnabled = !b; it.alpha = if (b) 0.4f else 1f }
    }

    private fun clipboardText(ctx: Context): String? =
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()?.takeIf { it.isNotBlank() }

    // ---------------- Thoth E: writing-helper pages and mic option ----------------

    private fun groupPage(g: ModeGroup) = when (g) { ModeGroup.WRITE -> Page.WRITE; ModeGroup.TRANSLATE -> Page.TRANS; ModeGroup.EXPLAIN -> Page.EXPLAIN }
    private fun pageGroup(p: Page) = when (p) { Page.TRANS -> ModeGroup.TRANSLATE; Page.EXPLAIN -> ModeGroup.EXPLAIN; else -> ModeGroup.WRITE }

    private fun cleanToggleLabel(view: View) = if (HermesSettings.dictateClean(view.context)) "Clean dictation: ON" else "Clean dictation: OFF"
    private fun pinyinToggleLabel(view: View) = if (HermesSettings.showPinyin(view.context)) "Pinyin: ON" else "Pinyin: OFF"

    /** Mic option: after the mic stops, the dictated text is offered cleaned in the preview bar. Changes a setting only; sends nothing. */
    private fun toggleClean(view: View, ime: LatinIME, connection: RichInputConnection) {
        val on = !HermesSettings.dictateClean(view.context)
        HermesSettings.setDictateClean(view.context, on)
        redraw?.invoke() ?: render(view, ime, connection, true)
        setBusy(false, if (on) "Clean dictation ON \u2014 after the mic stops, a cleaned version waits in the preview bar" else "Clean dictation OFF")
    }

    private fun togglePinyin(view: View, ime: LatinIME, connection: RichInputConnection) {
        val on = !HermesSettings.showPinyin(view.context)
        HermesSettings.setShowPinyin(view.context, on)
        redraw?.invoke() ?: render(view, ime, connection, true)
        setBusy(false, if (on) "Pinyin line ON for Chinese previews" else "Pinyin line OFF")
    }

    // ---------------- Thoth S: Spanish helpers ----------------

    private fun pkgOf(ime: LatinIME) = ime.currentInputEditorInfo?.packageName
    private fun spanishOn(view: View, ime: LatinIME) = HermesSettings.spanishModeOn(view.context, pkgOf(ime))
    private fun spanishToggleLabel(view: View, ime: LatinIME) = if (spanishOn(view, ime)) "Spanish here: ON" else "Spanish here: OFF"

    /** Flips Spanish mode for the current app (package name only). Changes what the AI key does next time; sends nothing. */
    private fun toggleSpanish(view: View, ime: LatinIME, connection: RichInputConnection) {
        val pkg = pkgOf(ime)
        if (pkg == null) { setBusy(false, "Can't tell which app this is"); return }
        val on = HermesSettings.toggleSpanishMode(view.context, pkg)
        statusText = if (on) "Spanish mode ON here \u2014 the AI key now opens the ES preview" else "Spanish mode OFF here"
        redraw?.invoke() ?: render(view, ime, connection, true)
        setBusy(false, statusText)
    }

    /** "Translate copied text": reads the phone clipboard ONLY because the user tapped this chip; result is read-only (Copy / Reply draft). */
    private fun translateCopied(view: View, ime: LatinIME, connection: RichInputConnection) =
        run(view, ime, connection, ModeRef.Builtin(HermesMode.TRANSLATE_EN), copiedOnly = true)

    /** Reply draft for a copied message: a reply in the message's language + English back-translation, shown read-only (Copy). Never sent. */
    private fun replyDraftFromCopied(view: View, ime: LatinIME, connection: RichInputConnection, message: String) {
        if (busy) return
        if (offlineBlock()) return
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx); val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return }
        val c = HermesCall(); call = c
        setBusy(true, "Writing a reply\u2026")
        render(view, ime, connection, true)
        Thread {
            val res = try {
                val reply = HermesClient.rewrite(endpoint, token, message, HermesMode.REPLY, c)
                val back = try { HermesClient.rewrite(endpoint, token, reply, HermesMode.TRANSLATE_EN, c) } catch (e: HermesException) {
                    if (c.cancelled || e.message == ThothPrivacy.OFFLINE_MESSAGE) throw e else null
                }
                Result.success(reply to back)
            } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (c !== call || c.cancelled) return@post
                if (popup == null) { busy = false; return@post }
                val r = res.getOrNull()
                if (r == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed"); return@post }
                if (ThothRoman.containsDevanagari(r.first)) { setBusy(false, "The AI answered in Devanagari \u2014 not shown. Try again."); return@post }
                pending = Pending(message, r.first, false, false, ModeRef.Builtin(HermesMode.REPLY), r.second, true)
                setBusy(false, "Reply draft ready \u2014 see the bar above")
                showPreview(view, ime, connection)
            }
        }.start()
    }

    /** Thoth E: text + how to apply the result for a writing helper (selection / clipboard / field rules in [ThothWrite.pickSource]). */
    private class HelperRead(val text: String, val wasSelection: Boolean, val fromClipboard: Boolean, val apply: ThothWrite.Apply)

    private fun readHelper(view: View, ime: LatinIME, connection: RichInputConnection, b: HermesMode): HelperRead? {
        connection.finishComposingText()
        if (b == HermesMode.CONTINUE) { // the words before the cursor; the continuation is inserted at the cursor
            val before = connection.getTextBeforeCursor(MAX_CHARS, 0)?.toString().orEmpty()
            val ctx = ThothWrite.cutContext(before) ?: return null
            return HelperRead(ctx, false, false, ThothWrite.Apply.INSERT)
        }
        val sel = connection.getSelectedText(0)?.toString()
        val fieldText = if (sel.isNullOrEmpty()) {
            (connection.getTextBeforeCursor(MAX_CHARS, 0)?.toString() ?: "") + (connection.getTextAfterCursor(MAX_CHARS, 0)?.toString() ?: "")
        } else null
        // the clipboard is read only for the message-reading helpers and only because the user tapped one of them
        val clip = if (sel.isNullOrEmpty() && ThothWrite.clipboardFirst(b)) clipboardText(view.context) else null
        val src = ThothWrite.pickSource(b, sel, clip, fieldText) ?: return null
        return HelperRead(src.text, src.kind == ThothWrite.SourceKind.SELECTION, src.kind == ThothWrite.SourceKind.CLIPBOARD, ThothWrite.applyFor(b, src.kind))
    }

    private fun run(view: View, ime: LatinIME, connection: RichInputConnection, mode: ModeRef, copiedOnly: Boolean = false, fromSlider: Boolean = false) {
        if (busy) return
        if (mode.builtin == HermesMode.TONE && !fromSlider) { // the Tone chip opens the slider; nothing is sent until Apply
            toneBack = if (page == Page.MAIN) Page.MAIN else Page.WRITE
            toneStep = HermesSettings.toneStep(view.context)
            page = Page.TONE; armed = null
            render(view, ime, connection, true); scrollRef?.scrollTo(0, 0)
            return
        }
        if (offlineBlock()) return
        if (isBlocked(ime)) { setBusy(false, HermesErrors.BLOCKED); return }
        val helper = mode.builtin?.takeIf { ThothWrite.isHelper(it) }
        var apply = ThothWrite.Apply.REPLACE
        var read = if (copiedOnly || helper != null) null else readText(ime, connection)
        var fromClipboard = false
        if (helper != null) {
            val h = readHelper(view, ime, connection, helper)
            if (h == null) { setBusy(false, ThothWrite.emptyMessage(helper)); return }
            if (h.text.length > ThothWrite.maxInput(helper)) { setBusy(false, ThothWrite.tooLongMessage(helper)); return }
            read = Triple(h.text, h.wasSelection, 0 to 0); apply = h.apply
            // INSERT (clipboard / Continue) never deletes anything, so it is not the old "empty field" clipboard path
        } else if (copiedOnly) {
            clipboardText(view.context)?.take(MAX_CHARS)?.let { read = Triple(it, false, 0 to 0); fromClipboard = true }
            if (read == null) { setBusy(false, "Copy the message first, then tap Translate copied"); return }
        } else if (read == null && mode.builtin == HermesMode.REPLY) {
            // empty field: Reply uses the copied message (only because the user tapped Reply)
            clipboardText(view.context)?.take(MAX_CHARS)?.let { read = Triple(it, false, 0 to 0); fromClipboard = true }
        }
        val r = read
        if (r == null) {
            setBusy(false, if (mode.builtin == HermesMode.REPLY) "Copy the message first (or paste it here)" else HermesErrors.EMPTY)
            return
        }
        val (text, wasSelection, _) = r
        if (text.length > MAX_CHARS) { setBusy(false, "Too long (max $MAX_CHARS chars) \u2014 select a part"); return }
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx)
        val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return }
        dismissBar(); pending = null
        val c = HermesCall(); call = c
        setBusy(true, "Asking Hermes\u2026")
        render(view, ime, connection, true) // spinner + Cancel
        val showPinyin = HermesSettings.showPinyin(ctx)
        Thread {
            var back: String? = null
            var pinyin: String? = null
            val result = try {
                val b = mode.builtin
                if (b == HermesMode.TRANSLATE_ES) { // ES: Spanish + an English back-translation line so Amit can check the meaning
                    val t = ThothTranslate.translate(endpoint, token, text, b, c); back = t.back; Result.success(t.text)
                } else if (b == HermesMode.TRANSLATE_ZH) { // Chinese: + English check line, + pinyin only if the setting is on
                    val z = ThothWrite.translateZh(endpoint, token, text, c, showPinyin); back = z.back; pinyin = z.pinyin; Result.success(z.text)
                } else Result.success(HermesClient.rewrite(endpoint, token, text, mode, c))
            } catch (e: HermesException) { Result.failure(e) }
            main.post { if (c === call && !c.cancelled) onResult(view, ime, connection, text, wasSelection, fromClipboard, mode, result, back, copiedOnly, apply, pinyin) }
        }.start()
    }

    /** Cancel button: the socket is aborted; the field was never touched. */
    private fun cancelRequest() {
        call?.cancel(); call = null
        setBusy(false, HermesErrors.CANCELLED)
    }

    private fun onResult(view: View, ime: LatinIME, connection: RichInputConnection, sent: String, wasSelection: Boolean,
                         fromClipboard: Boolean, mode: ModeRef, result: Result<String>, back: String? = null, copiedOnly: Boolean = false,
                         apply: ThothWrite.Apply = ThothWrite.Apply.REPLACE, pinyin: String? = null) {
        if (popup == null) { busy = false; return } // user closed it / switched field: drop silently
        var out = result.getOrNull()
        if (out == null) { setBusy(false, result.exceptionOrNull()?.message ?: "Failed"); return }
        // Amit 11-29: no Devanagari ever. If the model answered in Devanagari for roman input, convert on device or refuse.
        if (ThothRoman.containsDevanagari(out) && !ThothRoman.containsDevanagari(sent)) {
            out = ThothRoman.toRoman(out).text
            if (out == null) { setBusy(false, "The AI answered in Devanagari \u2014 not inserted. Try again."); return }
        }
        // Thoth S: translations ALWAYS go through the preview (never replaced without it), whatever the preview setting says
        if (copiedOnly || ThothWrite.alwaysPreview(mode.builtin) || HermesSettings.previewBeforeReplace(view.context)) {
            // v2: hold the result in memory and show it above the keys; the field is untouched until Replace
            pending = Pending(sent, out, wasSelection, fromClipboard, mode, back, copiedOnly, apply, pinyin)
            setBusy(false, "Result ready \u2014 see the bar above")
            showPreview(view, ime, connection)
            return
        }
        busy = false; call = null
        if (applyResult(ime, connection, sent, wasSelection, fromClipboard, out)) {
            render(view, ime, connection, true) // shows the Undo chip
            setBusy(false, "Done \u2014 Undo available")
        }
    }

    /** Writes [out] into the field if it still holds [sent], and arms Undo. Returns true when written (else shows why). */
    private fun applyResult(ime: LatinIME, connection: RichInputConnection, sent: String, wasSelection: Boolean,
                            fromClipboard: Boolean, out: String): Boolean {
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return false }
        if (fromClipboard) {
            // field was empty: just insert the reply
            if (readText(ime, connection) != null) { setBusy(false, "Text changed meanwhile \u2014 nothing inserted"); return false }
            ic.commitText(out, 1)
            undoOriginal = ""; undoResult = out
        } else {
            // make sure the field still holds what we sent
            val now = readText(ime, connection)
            if (now == null || now.first != sent) { setBusy(false, "Text changed meanwhile \u2014 nothing replaced"); return false }
            ic.beginBatchEdit()
            if (!wasSelection) ic.deleteSurroundingText(now.third.first, now.third.second)
            ic.commitText(out, 1)
            ic.endBatchEdit()
            undoOriginal = sent; undoResult = out
        }
        return true
    }

    /**
     * Thoth E INSERT: adds [out] at the cursor and deletes nothing. Continue ([checkTail]) first confirms the cursor still sits
     * right after the text it was written from; the helpers that read the clipboard insert wherever the cursor is now.
     */
    private fun insertResult(ime: LatinIME, checkTail: Boolean, sent: String, out: String): Boolean {
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return false }
        if (checkTail && ic.getTextBeforeCursor(sent.length, 0)?.toString() != sent) { setBusy(false, "Text changed meanwhile \u2014 nothing inserted"); return false }
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        val typed = if (checkTail) ThothWrite.joinContinuation(before, out) else out
        if (typed.isEmpty()) { setBusy(false, "Nothing to insert"); return false }
        ic.commitText(typed, 1)
        undoOriginal = ""; undoResult = typed
        return true
    }

    /** Thoth E TAIL: replaces the dictated text that still sits right before the cursor with its cleaned version. */
    private fun replaceDictated(ime: LatinIME, dictated: String, out: String): Boolean {
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return false }
        if (ic.getTextBeforeCursor(dictated.length, 0)?.toString() != dictated) { setBusy(false, "Text changed meanwhile \u2014 nothing replaced"); return false }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(dictated.length, 0)
        ic.commitText(out, 1)
        ic.endBatchEdit()
        undoOriginal = dictated; undoResult = out
        return true
    }

    // ---------------- Thoth E: dictate, then auto-clean (option on the mic) ----------------

    /**
     * Called by [ThothVoice] when a dictation session ended normally. Only if the "Clean dictation" option is on: the typed text is sent
     * (one /v1/rewrite call, same gates as every AI call) and the cleaned version waits in the preview bar. The field is untouched until Replace.
     */
    fun onDictationFinished(ime: LatinIME, connection: RichInputConnection, typed: String) {
        val view = anchor?.get() ?: return
        if (!ThothWrite.cleanAfterDictation(true, HermesSettings.dictateClean(view.context), typed)) return
        val text = ThothWrite.cleanTarget(typed) ?: return
        if (isBlocked(ime) || busy) return
        if (ThothPrivacy.isOffline()) { android.widget.Toast.makeText(view.context, ThothPrivacy.OFFLINE_MESSAGE, android.widget.Toast.LENGTH_SHORT).show(); return }
        startClean(view, ime, connection, text)
    }

    private fun startClean(view: View, ime: LatinIME, connection: RichInputConnection, text: String) {
        if (busy) return
        if (offlineBlock()) return
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx); val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return }
        dismissBar(); pending = null
        val c = HermesCall(); call = c; busy = true
        android.widget.Toast.makeText(view.context, "Cleaning dictation\u2026", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val res = try { Result.success(HermesClient.rewrite(endpoint, token, text, ModeRef.Builtin(HermesMode.DICTATE_CLEAN), c)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (c !== call || c.cancelled) return@post
                busy = false; call = null
                var out = res.getOrNull()
                if (out == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed"); return@post }
                if (ThothRoman.containsDevanagari(out) && !ThothRoman.containsDevanagari(text)) { // never Devanagari
                    out = ThothRoman.toRoman(out).text
                    if (out == null) { setBusy(false, "The AI answered in Devanagari \u2014 not shown. Try again."); return@post }
                }
                pending = Pending(text, out, false, false, ModeRef.Builtin(HermesMode.DICTATE_CLEAN), apply = ThothWrite.Apply.TAIL)
                showPreview(view, ime, connection)
            }
        }.start()
    }

    // ---------------- v2: preview bar (Replace / Copy / Try again / Dismiss) and the Undo bar after Replace ----------------

    /** Shows [content] in a bar just above the suggestion strip, i.e. above the keys. Replaces any earlier bar. */
    private fun showBar(view: View, content: View) {
        dismissBar()
        val frame = LinearLayout(view.context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF1C2B33.toInt())
            setPadding(dp(view, 10), dp(view, 8), dp(view, 10), dp(view, 8))
            addView(content)
        }
        frame.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val pw = PopupWindow(frame, view.width, frame.measuredHeight, false)
        pw.isClippingEnabled = false
        pw.showAtLocation(view.rootView, Gravity.NO_GRAVITY, loc[0], loc[1] - frame.measuredHeight)
        barPopup = pw
    }

    private fun barButtons(view: View, vararg b: Pair<String, () -> Unit>): LinearLayout = LinearLayout(view.context).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(view, 8), 0, 0)
        b.forEachIndexed { i, (label, tap) ->
            addView(chip(view, label, accent = i == 0).apply {
                setOnClickListener { tap() }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(view, 3), 0, dp(view, 3), 0) }
            })
        }
    }

    private fun showPreview(view: View, ime: LatinIME, connection: RichInputConnection) {
        val p = pending ?: return
        val col = LinearLayout(view.context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(view.context).apply {
            text = p.out; setTextColor(Color.WHITE); textSize = 15f
            maxLines = if (ThothWrite.isHelper(p.mode.builtin)) 6 else 5; ellipsize = android.text.TextUtils.TruncateAt.END
        })
        ThothTranslate.backLine(p.back)?.let { line -> // small English check line under the Spanish / Chinese text
            col.addView(TextView(view.context).apply {
                text = line; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f
                maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(view, 4), 0, 0)
            })
        }
        ThothWrite.pinyinLine(p.pinyin)?.let { line -> // Chinese only, and only when the Pinyin setting is on
            col.addView(TextView(view.context).apply {
                text = line; setTextColor(0xFF90A4AE.toInt()); textSize = 12f
                maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(view, 2), 0, 0)
            })
        }
        if (p.copied) { // Translate copied text: read-only, never touches the field; Reply draft only because Amit taps it
            col.addView(barButtons(view,
                "Copy" to { copyPending(view) },
                *(if (p.mode.builtin == HermesMode.REPLY) emptyArray() else arrayOf<Pair<String, () -> Unit>>(
                    "Reply draft" to { val msg = p.sent; dismissBar(); pending = null; replyDraftFromCopied(view, ime, connection, msg) })),
                "Dismiss" to { dismissBar(); pending = null; setBusy(false, "Dismissed") }
            ))
        } else col.addView(barButtons(view,
            ThothWrite.applyLabel(p.apply) to { replacePending(view, ime, connection) },
            "Copy" to { copyPending(view) },
            "Try again" to {
                val m = p.mode; dismissBar(); pending = null
                // dictation clean-up retries on the same dictated text, not on whatever the field holds now
                if (p.apply == ThothWrite.Apply.TAIL) startClean(view, ime, connection, p.sent)
                else run(view, ime, connection, m, fromSlider = m.builtin == HermesMode.TONE)
            },
            "Dismiss" to { dismissBar(); pending = null; setBusy(false, "Dismissed \u2014 text untouched") }
        ))
        showBar(view, col)
    }

    private fun copyPending(view: View) {
        val p = pending ?: return
        (view.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("Thoth", p.out))
        setBusy(false, "Copied")
    }

    private fun replacePending(view: View, ime: LatinIME, connection: RichInputConnection) {
        val p = pending ?: return
        dismissBar()
        val ok = when (p.apply) {
            ThothWrite.Apply.REPLACE -> applyResult(ime, connection, p.sent, p.wasSelection, p.fromClipboard, p.out)
            ThothWrite.Apply.INSERT -> insertResult(ime, p.mode.builtin == HermesMode.CONTINUE, p.sent, p.out)
            ThothWrite.Apply.TAIL -> replaceDictated(ime, p.sent, p.out)
        }
        if (!ok) { pending = null; return }
        pending = null
        render(view, ime, connection, true) // Undo chip on the strip as well
        setBusy(false, "Replaced \u2014 Undo available")
        showUndoBar(view, ime, connection)
    }

    /** Clear Undo bar after Replace: stays at least 10 s (the strip's Undo chip stays until the field changes). */
    private fun showUndoBar(view: View, ime: LatinIME, connection: RichInputConnection) {
        val col = LinearLayout(view.context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(view.context).apply { text = "Replaced \u2713"; setTextColor(Color.WHITE); textSize = 15f })
        col.addView(barButtons(view,
            "Undo \u21B6" to { undo(ime, connection); dismissBar() },
            "Keep" to { dismissBar() }
        ))
        showBar(view, col)
        main.postDelayed({ dismissBar() }, UNDO_BAR_MS)
    }

    private fun undo(ime: LatinIME, connection: RichInputConnection) {
        val orig = undoOriginal ?: return
        val res = undoResult ?: return
        connection.finishComposingText()
        val ic = ime.currentInputConnection
        // ask the app itself (not RichInputConnection's cache, which our direct commitText does not update)
        val tail = ic?.getTextBeforeCursor(res.length, 0)?.toString()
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
            page = if (home == Page.SNIPPETS) Page.SNIPPETS else Page.TOOLS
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
            page = home; render(view, ime, connection, enabled)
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
            if (offlineBlock()) return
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

    // ---------------- Phase 3-4: send / capture / voice / shortcuts / Mac clipboard (every one on explicit tap) ----------------

    /** Text to act on: selection, else whole field, else the phone clipboard (only because the user tapped). */
    private fun textForSend(view: View, ime: LatinIME, connection: RichInputConnection): String? =
        readText(ime, connection)?.first?.take(MAX_CHARS) ?: clipboardText(view.context)?.take(MAX_CHARS)

    /** Runs [work] off the main thread with the endpoint+token; shows [okText] (or the server's message). */
    private fun netTask(view: View, busyText: String, work: (String, String) -> String) {
        if (busy) return
        if (offlineBlock()) return
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx)
        val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return }
        setBusy(true, busyText)
        Thread {
            val res = try { Result.success(work(endpoint, token)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (popup == null) { busy = false; return@post }
                busy = false
                setBusy(false, res.getOrNull() ?: (res.exceptionOrNull()?.message ?: "Failed"))
            }
        }.start()
    }

    private fun sendTo(view: View, ime: LatinIME, connection: RichInputConnection, target: HermesMac.Target) {
        if (isBlocked(ime)) { setBusy(false, "Off in password / e-mail fields"); return }
        val text = textForSend(view, ime, connection)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to send \u2014 type or select text first"); return }
        netTask(view, "Sending\u2026") { ep, tk -> HermesMac.send(ep, tk, target, text) }
    }

    private fun sendToMac(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (isBlocked(ime)) { setBusy(false, "Off in password / e-mail fields"); return }
        val text = textForSend(view, ime, connection)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to send \u2014 type, select or copy text first"); return }
        netTask(view, "Sending to Mac\u2026") { ep, tk -> HermesMac.sendToMac(ep, tk, text) }
    }

    private fun fetchMacClips(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (busy) return
        if (offlineBlock()) return
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx); val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return }
        setBusy(true, "Getting Mac clips\u2026")
        Thread {
            val res = try { Result.success(HermesMac.macClips(endpoint, token)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (popup == null) { busy = false; return@post }
                busy = false
                val list = res.getOrNull()
                if (list == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed"); return@post }
                macClips = list
                page = Page.CLIPS
                statusText = if (list.isEmpty()) "Mac clipboard is empty" else "Tap a clip to insert it"
                render(view, ime, connection, true)
                scrollRef?.scrollTo(0, 0)
            }
        }.start()
    }

    /** Casting etc.: first tap arms the chip ("Tap again: ..."), the second tap fires. Never fires on a single tap. */
    private fun shortcut(view: View, ime: LatinIME, connection: RichInputConnection, s: HermesMac.Shortcut) {
        if (busy) return
        if (armed != s.wire) {
            armed = s.wire
            statusText = "Tap again to confirm"
            render(view, ime, connection, true)
            return
        }
        armed = null
        render(view, ime, connection, true)
        netTask(view, "Working\u2026") { ep, tk -> HermesMac.action(ep, tk, s) }
    }

    /** Voice key: opens Isha (the voice assistant app) \u2014 nothing is recorded by the keyboard itself. */
    private fun openVoice(view: View) {
        val ctx = view.context
        val intent = ctx.packageManager.getLaunchIntentForPackage("com.iamgitgo.isha")
        if (intent == null) { setBusy(false, "Isha app is not installed"); return }
        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(intent); dismiss() } catch (_: Exception) { setBusy(false, "Could not open Isha") }
    }
}
