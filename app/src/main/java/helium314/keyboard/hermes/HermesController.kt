// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ClipboardManager
import helium314.keyboard.hermes.AppRowProfiles.Btn as B // App rows: short name for the button enum in runAppRow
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
    // Thoth F: VAULT = Hermes + Obsidian page (Capture, Remind, Project note, Find note, Dates, Photo to text, Voice note)
    private enum class Page { MAIN, MORE, TOOLS, SNIPPETS, BLANKS, SEND, SHORTCUTS, MAC, CLIPS, OVERFLOW, WRITE, TRANS, EXPLAIN, TONE, VAULT, CAPTURE, PROJECTS, DATES, VNOTE, EDIT, COPIED,
        HOLD, SAVESNIP, TXTSHORT, SYMBOLS, CONFIRM, IDEABAR, OBSIDIAN, TEMPLATES, HEIGHT, MYAPPS } // MYAPPS (M1) = the 'My apps' sheet: pick a destination for the selected/copied text, then the CONFIRM row; HEIGHT (12-16) = the key-height bar: - % + Reset Done; OBSIDIAN / TEMPLATES = Idea System Phase 4 (Obsidian helper row, templates panel); IDEABAR = Idea System Phase 3 (chips; the list panel is ThothIdeaPanel); hold-menus 11-29: HOLD = status row for a hold action, SAVESNIP = folder picker, TXTSHORT = text shortcut list, SYMBOLS = chip row on the ?123 page; Command layer: CONFIRM = "Send?" row for items with a real side effect

    // Command layer: the confirm row for Send to Hermes / Open Loops / Mac (release alone never sends)
    private var confirmTitle = ""
    private var confirmAction: (() -> Unit)? = null

    // Thoth G state (memory only): snippet folder chip, {date}/{time} values still to tap through, selection helper row
    private var snippetFolder: String? = null           // null = All
    private val prefilled = ArrayDeque<String>()
    private var editAuto = false                        // helper row was opened by a selection (closes when the selection goes)
    private var editClosedFor: Pair<Int, Int>? = null   // selection the user closed the row for: do not reopen for the same one
    private var lastSelHasText = false

    // Thoth F state (memory only, never logged, never saved)
    private val capTags = LinkedHashSet<String>()
    private var projectList: List<ThothVault.Project> = emptyList()
    private var datesBack = Page.VAULT
    private var templatesBack: Page? = null // set when Templates is opened from the Snippets page
    private var lastIme: WeakReference<LatinIME>? = null
    private var lastConn: WeakReference<RichInputConnection>? = null
    private var scanAutoShown = false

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
    val isOpen get() = popup != null && page != Page.SYMBOLS && page != Page.OBSIDIAN // the ?123 chip row and the always-on Obsidian row are not rows the Back gesture should close first

    /** called when the user switches to another text field / the keyboard is hidden */
    fun onFieldChanged() {
        ThothCommandLayer.close() // Command layer never carries over to another field
        ThothIdeaPanel.onKeyboardStart() // Idea list never carries over either; a locked phone drops the in-memory list at once
        ThothDateChips.hide(); editAuto = false; editClosedFor = null; lastSelHasText = false; prefilled.clear() // Thoth G
        obsClosed = false // Idea System Phase 4: the Obsidian row comes back in every new field
        ThothVoice.cancel() // v2c: dictation never carries over to another field
        ThothVoiceNote.cancel() // Thoth F: a voice note never carries over to another field either
        dismiss()
        undoOriginal = null; undoResult = null
        macClips = emptyList(); armed = null; myText = null // M1: My apps text never carries over to another field
        // Thoth F: a finished "Photo to text" waits for the keyboard; show it once when the keyboard is back (after dismiss, which clears timers)
        if (ThothOcr.peek() != null && !scanAutoShown) main.postDelayed({ if (showPendingScan()) scanAutoShown = true }, 700)
    }

    /** Thoth H: why AI is off here (password type, banking/payment app, payment-looking field), or null when allowed. */
    fun blockReason(ime: LatinIME): String? {
        val info = ime.currentInputEditorInfo ?: return HermesErrors.BLOCKED
        if (HermesClient.isBlockedInputType(info.inputType)) return HermesErrors.BLOCKED
        return ThothAppBlock.reason(ThothPrivacy.settings(), info.packageName, info.hintText, info.label, info.privateImeOptions)
    }

    fun isBlocked(ime: LatinIME): Boolean = blockReason(ime) != null

    private fun blockedMsg(ime: LatinIME) = blockReason(ime) ?: HermesErrors.BLOCKED

    fun dismiss() {
        ThothDiaryUi.close() // Diary D3: its chip rows never outlive another row, a field change or a close
        main.removeCallbacksAndMessages(null)
        if (ThothVoiceNote.isActive) ThothVoiceNote.cancel() // closing the row ends a voice note: nothing records unseen
        call?.cancel(); call = null; busy = false; busyShown = false; redraw = null
        dismissBar(); pending = null
        popup?.dismiss(); popup = null; row = null
    }

    private fun dismissBar() { barPopup?.dismiss(); barPopup = null }

    fun onAiKey(ime: LatinIME, connection: RichInputConnection) = open(ime, connection, Page.MAIN)

    /** v2b icon strip: Tools / Snippets / Send / ... overflow open their row over the strip (AI and Emoji have their own paths). */
    fun onStripKey(ime: LatinIME, connection: RichInputConnection, code: Int) {
        if (code == KeyCode.HERMES_SLOT) { onSlotKey(ime, connection); return }
        // Idea capture v2: the permanent Idea icon. Tap = empty note; long press = the field text goes into the note. Works while locked (the phone asks to unlock, then Obsidian opens).
        if (code == KeyCode.HERMES_IDEA) { dismiss(); openIdea(ime, connection); return }
        if (code == KeyCode.HERMES_IDEA_FIELD) { dismiss(); saveFieldIdea(ime, connection); return }
        // Diary D3: the strip's Diary icon. Tap = chip rows (again = close). Gates (lock, password/banking field, switch) are checked inside.
        if (code == KeyCode.HERMES_DIARY) {
            val wasOpen = ThothDiaryUi.isOpen
            dismiss(); if (wasOpen) return // a second tap on the icon closes the rows
            lastIme = WeakReference(ime); lastConn = WeakReference(connection)
            anchor?.get()?.let { v -> ThothDiaryUi.toggle(ime, connection, v)?.let { msg -> holdToast(msg) } }
            return
        }
        val start = when (code) {
            KeyCode.HERMES_TOOLS -> Page.TOOLS
            KeyCode.HERMES_SNIPPETS -> Page.SNIPPETS
            KeyCode.HERMES_SEND -> Page.SEND
            KeyCode.HERMES_MENU -> Page.OVERFLOW
            else -> return
        }
        open(ime, connection, start)
    }

    /**
     * Layout tweak 11-29: the configurable second strip icon. One tap = the chosen action:
     * Clipboard opens the normal clipboard history panel (pinned clips first), Quick capture opens the capture chips,
     * Translate copied / Remind me run their action at once (the tap is the user's), Selection row opens the edit row.
     */
    fun onSlotKey(ime: LatinIME, connection: RichInputConnection) {
        val view = anchor?.get()
        when (HermesSettings.stripSlot(view?.context ?: ime)) {
            ThothLayout.StripSlot.CLIPBOARD -> { dismiss(); sendCode(ime, KeyCode.CLIPBOARD) }
            ThothLayout.StripSlot.CAPTURE -> { open(ime, connection, Page.CAPTURE); if (popup != null) { statusText = captureHint(); status?.text = statusText } }
            ThothLayout.StripSlot.SELECTION -> { editAuto = false; open(ime, connection, Page.EDIT) }
            ThothLayout.StripSlot.IDEA -> { dismiss(); openIdea(ime, connection) }
            ThothLayout.StripSlot.TRANSLATE -> {
                open(ime, connection, Page.COPIED)
                val v = anchor?.get()
                if (popup != null && v != null && !isBlocked(ime)) translateCopied(v, ime, connection)
            }
            ThothLayout.StripSlot.REMIND -> {
                open(ime, connection, Page.COPIED)
                val v = anchor?.get()
                if (popup != null && v != null && !isBlocked(ime)) remindParse(v, ime, connection)
            }
        }
    }

    /** Opens the row at [start]; tapping the same icon again closes it, another icon switches. */
    private fun open(ime: LatinIME, connection: RichInputConnection, start: Page, autoMode: Boolean = true) {
        ThothDiaryUi.close()
        if (popup != null) { val same = home == start && start != Page.SYMBOLS; dismiss(); if (same && autoMode) return }
        val view = anchor?.get() ?: return
        lastIme = WeakReference(ime); lastConn = WeakReference(connection)
        page = start; home = start
        armed = null
        profile = AppProfile.forPackage(ime.currentInputEditorInfo?.packageName)
        if (start != Page.HEIGHT && isBlocked(ime)) { statusText = blockedMsg(ime); showPopup(view, ime, connection, false); return } // the height bar is layout only: it works in password fields too
        // locked-device guard: re-checked on EVERY panel open; only the ?123 chip row, the height bar and the idea confirm row stay available
        if (start != Page.SYMBOLS && start != Page.CONFIRM && start != Page.HEIGHT && ThothLockGuard.locked(ime)) { statusText = ThothLockGuard.MESSAGE; showPopup(view, ime, connection, false); return }
        if (ThothPrivacy.isOffline() && (start == Page.MAIN || start == Page.SEND || start == Page.IDEABAR)) { // kill switch: AI + Send + Idea Bar rows are network only
            statusText = ThothPrivacy.OFFLINE_MESSAGE; showPopup(view, ime, connection, false); return
        }
        statusText = when {
            start != Page.MAIN -> ""
            profile == AppProfile.DEFAULT -> "Pick a mode \u2014 tap sends this text to Hermes"
            else -> "${profile.label} profile \u2014 tap sends this text to Hermes"
        }
        showPopup(view, ime, connection, true)
        if (start == Page.IDEABAR) { // Idea Bar: counts for the Inbox / Decide chips (60 s memory cache); gates are re-checked inside
            statusText = ThothIdeaPanel.barStatus(); status?.text = statusText
            ThothIdeaPanel.load { if (popup != null && page == Page.IDEABAR) { statusText = ThothIdeaPanel.barStatus(); redraw?.invoke() } }
        }
        // Thoth S: per-app Spanish mode. The tap on the AI key IS the user's tap: it opens the ES preview at once.
        // Only the package name decides this; nothing on screen is read and nothing is sent without Replace/Copy.
        if (autoMode && start == Page.MAIN && HermesSettings.spanishModeOn(view.context, ime.currentInputEditorInfo?.packageName))
            run(view, ime, connection, ModeRef.Builtin(HermesMode.TRANSLATE_ES))
        // Hold-menus: per-app Chinese supplier mode, same machinery: the AI tap opens the English -> Chinese preview
        else if (autoMode && start == Page.MAIN && HermesSettings.chineseModeOn(view.context, ime.currentInputEditorInfo?.packageName))
            run(view, ime, connection, ModeRef.Builtin(HermesMode.TRANSLATE_ZH))
    }

    // ================================================================================================================
    // Hold-menus (11-29): the glue (ThothHoldMenu) decides WHEN a menu opens and WHICH item was chosen; everything an item
    // does is the existing feature, started from here exactly like the matching chip (same gates, same toasts).
    // ================================================================================================================

    /** Remembers the live keyboard + connection so a hold on a keyboard key (space, mic) can act without a prior open(). */
    fun bind(ime: LatinIME, connection: RichInputConnection) { lastIme = WeakReference(ime); lastConn = WeakReference(connection); ThothAppRows.prepare(ime, ime.currentInputEditorInfo); obsAutoOpen(ime) }

    /** Password / e-mail field, banking-payment app, or no field at all: no hold menu opens. */
    fun holdFieldBlocked(): Boolean { val ime = lastIme?.get() ?: return true; return isBlocked(ime) }

    /** Package of the field being typed in (name only), for the letter holds' Spanish-accents rule. */
    fun currentPackage(): String? = try { lastIme?.get()?.currentInputEditorInfo?.packageName } catch (_: Exception) { null }

    fun holdLabelState(): ThothHold.LabelState {
        val ime = lastIme?.get(); val ctx = anchor?.get()?.context ?: ime ?: return ThothHold.LabelState()
        val pkg = ime?.currentInputEditorInfo?.packageName
        return ThothHold.LabelState(ThothLang.isHinglish(), HermesSettings.spanishModeOn(ctx, pkg), HermesSettings.chineseModeOn(ctx, pkg), HermesSettings.dictateClean(ctx),
            ThothNumberRowGlue.isOn(ctx))
    }

    private fun holdToast(msg: String) { anchor?.get()?.context?.let { android.widget.Toast.makeText(it, msg, android.widget.Toast.LENGTH_SHORT).show() } }

    /** Opens [start] fresh (closing any open row first) without the per-app auto preview. */
    private fun openFresh(ime: LatinIME, connection: RichInputConnection, start: Page) = open(ime, connection, start, autoMode = false)

    /** The user released over [id]. Returns a message when nothing could be done (shown by the glue as a toast). */
    fun holdSelect(id: String): String? {
        val ime = lastIme?.get() ?: return "Keyboard is not ready"
        val conn = lastConn?.get() ?: return "Keyboard is not ready"
        val view = anchor?.get() ?: return "Keyboard is not ready"
        val pkg = pkgOf(ime)
        ThothLockGuard.refuseHold(ThothLockGuard.locked(ime), id)?.let { return it } // locked-device guard
        when (id) {
            ThothHold.LANG_EN -> ThothLang.set(ThothHinglish.Mode.ENGLISH)
            ThothHold.LANG_HI -> ThothLang.set(ThothHinglish.Mode.HINGLISH)
            ThothHold.SPANISH -> {
                if (pkg == null) return "Can't tell which app this is"
                val on = HermesSettings.toggleSpanishMode(view.context, pkg)
                holdToast(if (on) "Spanish chat mode ON here \u2014 the AI key opens the ES preview" else "Spanish chat mode OFF here")
            }
            ThothHold.CHINESE -> {
                if (pkg == null) return "Can't tell which app this is"
                val on = HermesSettings.toggleChineseMode(view.context, pkg)
                holdToast(if (on) "Chinese supplier mode ON here \u2014 the AI key opens the English\u2192Chinese preview" else "Chinese supplier mode OFF here")
            }
            ThothHold.CLEAN_TOGGLE -> {
                val on = !HermesSettings.dictateClean(view.context); HermesSettings.setDictateClean(view.context, on)
                holdToast(if (on) "Clean dictation ON" else "Clean dictation OFF")
            }
            ThothHold.VOICE_NOTE -> { openFresh(ime, conn, Page.VAULT); if (popup != null) voiceNote(view, ime, conn) }
            ThothHold.PHOTO_TEXT -> { openFresh(ime, conn, Page.VAULT); if (popup != null) startScan(view, ime) }
            ThothHold.ASK, ThothHold.SUMMARIZE, ThothHold.EXPLAIN -> {
                val mode = when (id) { ThothHold.ASK -> HermesMode.ASK; ThothHold.SUMMARIZE -> HermesMode.SUMMARIZE; else -> HermesMode.EXPLAIN }
                openFresh(ime, conn, Page.MAIN)
                if (popup != null && !isBlocked(ime)) run(view, ime, conn, ModeRef.Builtin(mode))
            }
            ThothHold.SEND_MAC -> { openFresh(ime, conn, Page.HOLD); if (popup != null) sendClipToMac(view, ime, conn) }
            ThothHold.SNIP_FOLDERS -> openFresh(ime, conn, Page.SNIPPETS)
            ThothHold.TEMPLATES -> openFresh(ime, conn, Page.TEMPLATES)
            ThothHold.SNIP_SAVE -> openFresh(ime, conn, Page.SAVESNIP)
            ThothHold.SHORTCUTS -> openFresh(ime, conn, Page.TXTSHORT)
            // ?123 hold: the press already opened the symbols page, so after the switch go back to the letters
            ThothHold.NUMBER_ROW -> holdToast(ThothNumberRow.toast(ThothNumberRowGlue.toggle(view.context, backToLetters = true)))
            ThothHold.HEIGHT -> openHeightBar(ime, conn, backToLetters = true) // the press already opened ?123: back to the letters so you see them resize
            ThothHold.IDEA_BAR -> return openIdeaBar(ime, conn)
            ThothHold.IDEA_FIELD -> { dismiss(); saveFieldIdea(ime, conn) } // the old bulb long press
            // Diary D3 hold menu: Took my meds (confirm tap first) / Same as last meal / Feeling / Open Diary
            ThothHold.DIARY_MEDS, ThothHold.DIARY_SAME, ThothHold.DIARY_FEELING, ThothHold.DIARY_OPEN -> { dismiss(); return ThothDiaryUi.holdSelect(ime, conn, view, id) }
        }
        return null
    }

    /** Diary D3 "Type it": the selection, else what is typed in the field (<= 400 chars), one line. Null in blocked fields or on a locked phone. */
    fun diaryFieldText(): String? {
        val ime = lastIme?.get() ?: return null; val conn = lastConn?.get() ?: return null
        if (isBlocked(ime) || ThothLockGuard.locked(ime)) return null
        return try {
            conn.finishComposingText()
            val sel = conn.getSelectedText(0)?.toString()
            val raw = if (!sel.isNullOrEmpty()) sel else (conn.getTextBeforeCursor(400, 0)?.toString() ?: "") + (conn.getTextAfterCursor(400, 0)?.toString() ?: "")
            ThothDiaryLogic.cleanField(raw, 400)
        } catch (_: Exception) { null }
    }

    // ================================================================================================================
    // Command layer (11-29): the glue (ThothCommandLayer) decides WHEN a tile menu opens and WHICH item was released over;
    // every item is an existing feature started from here with its existing gates. The `when` over Act is exhaustive, so a
    // catalog item without an implementation can not compile. Items with a real side effect end in their own confirm tap.
    // ================================================================================================================

    /** Why the layer does not open here (the usual "AI is off in this app" wording). */
    fun commandBlockedMessage(): String = lastIme?.get()?.let { blockReason(it) } ?: HermesErrors.BLOCKED

    fun commandState(): CmdState {
        val ime = lastIme?.get(); val ctx = anchor?.get()?.context ?: ime
        if (ctx == null) return CmdState(offline = ThothPrivacy.isOffline())
        val pkg = try { ime?.currentInputEditorInfo?.packageName } catch (_: Exception) { null }
        return CmdState(ThothLang.isHinglish(), HermesSettings.spanishModeOn(ctx, pkg), HermesSettings.dictateClean(ctx), ThothPrivacy.isOffline(), ThothNumberRowGlue.isOn(ctx), HermesSettings.jumpRaw(ctx))
    }

    /** A real-side-effect item: opens a row with [title] and a Send button; the action runs only on that tap. */
    private fun confirmRow(ime: LatinIME, conn: RichInputConnection, title: String, status: String, action: () -> Unit) {
        openFresh(ime, conn, Page.CONFIRM)
        if (popup == null) return
        confirmTitle = title; confirmAction = action; statusText = status
        anchor?.get()?.let { render(it, ime, conn, true) }
    }

    /** The user released over [item]. Returns a message for a toast (also used for plain confirmations). */
    fun commandRun(item: CmdItem): String? {
        val ime = lastIme?.get() ?: return "Keyboard is not ready"
        val conn = lastConn?.get() ?: return "Keyboard is not ready"
        val view = anchor?.get() ?: return "Keyboard is not ready"
        ThothLockGuard.refuseAct(ThothLockGuard.locked(ime), item.act)?.let { return it } // locked-device guard: re-checked on every item run
        if (item.network && ThothPrivacy.isOffline()) return ThothPrivacy.OFFLINE_MESSAGE
        if (item.act != Act.KILL && item.act != Act.NUMBER_ROW && item.act != Act.HEIGHT && item.act != Act.IDEA && isBlocked(ime)) return blockedMsg(ime) // number row = layout setting, allowed everywhere
        fun withRow(start: Page, block: () -> Unit) { openFresh(ime, conn, start); if (popup != null && !isBlocked(ime)) block() }
        fun mode(m: HermesMode) = withRow(Page.MAIN) { run(view, ime, conn, ModeRef.Builtin(m)) }
        fun code(c: Int) = ime.onCodeInput(c, helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE,
            helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE, false)
        fun arm(s: HermesMac.Shortcut) = withRow(Page.SHORTCUTS) { armed = s.wire; statusText = "Tap again to confirm"; render(view, ime, conn, true) }
        when (item.act) {
            Act.ASK -> return holdSelect(ThothHold.ASK)
            Act.SUMMARIZE -> return holdSelect(ThothHold.SUMMARIZE)
            Act.EXPLAIN -> return holdSelect(ThothHold.EXPLAIN)
            Act.SPANISH -> return holdSelect(ThothHold.SPANISH)
            Act.CLEAN -> return holdSelect(ThothHold.CLEAN_TOGGLE)
            Act.VOICE_NOTE -> return holdSelect(ThothHold.VOICE_NOTE)
            Act.PHOTO -> return holdSelect(ThothHold.PHOTO_TEXT)
            Act.ZH -> mode(HermesMode.TRANSLATE_ZH)
            Act.ZH_EN -> mode(HermesMode.TRANSLATE_ZH_EN)
            Act.FIX -> mode(HermesMode.FIX)
            Act.REPLY -> mode(HermesMode.REPLY)
            Act.EMAIL -> mode(HermesMode.EMAIL)
            Act.CONTINUE -> mode(HermesMode.CONTINUE)
            Act.TELEGRAM -> mode(HermesMode.TELEGRAM)
            Act.TONE -> mode(HermesMode.TONE)
            Act.CALC -> withRow(Page.HOLD) { calcOrConvert(view, ime, conn) }
            Act.CURRENCY -> withRow(Page.HOLD) { currencyChip(view, ime, conn) }
            Act.DATE -> { insertPlain(ime, conn, HermesTools.dateStamp()); return "Inserted" }
            Act.TIME -> { insertPlain(ime, conn, HermesTools.timeStamp()); return "Inserted" }
            Act.DATETIME -> { insertPlain(ime, conn, HermesTools.dateTimeStamp()); return "Inserted" }
            Act.DAILY -> { insertPlain(ime, conn, ThothVault.dateChips(java.util.Calendar.getInstance()).first().text); return "Inserted" }
            Act.HINGLISH -> return if (ThothLang.toggle() == ThothHinglish.Mode.HINGLISH) "Typing: Hinglish" else "Typing: English"
            Act.LANG_SWITCH -> code(KeyCode.LANGUAGE_SWITCH)
            Act.TO_HERMES -> confirmRow(ime, conn, "Send to Hermes", "Sends your selected text (else the field, else the clipboard) as a Hermes task. Tap Send to confirm.") {
                sendTo(view, ime, conn, HermesMac.Target.HERMES) }
            Act.TO_LOOPS -> confirmRow(ime, conn, "Add to Open Loops", "Adds your text to Open Loops. Tap Add to confirm.") {
                sendTo(view, ime, conn, HermesMac.Target.LOOP) }
            Act.SEND_MAC -> confirmRow(ime, conn, "Send to Mac", "Sends your selected text (else the field, else the clipboard) to the Mac. Tap Send to confirm.") {
                sendToMac(view, ime, conn) }
            Act.MAC_CLIPS -> withRow(Page.OVERFLOW) { fetchMacClips(view, ime, conn) }
            Act.ISHA -> {
                if (view.context.packageManager.getLaunchIntentForPackage("com.iamgitgo.isha") == null) return "Isha app is not installed"
                openVoice(view)
            }
            Act.KILL -> { val on = !ThothPrivacy.isOffline(); ThothPrivacy.setOffline(on); return if (on) "Offline mode ON \u2014 network features are off" else "Offline mode OFF \u2014 network is back" }
            Act.FIND -> withRow(Page.HOLD) { findNote(view, ime, conn) }
            Act.QUICK_NOTE -> { openFresh(ime, conn, Page.CAPTURE); if (popup != null) { statusText = captureHint(); status?.text = statusText } }
            Act.NOTE_PROJECT -> withRow(Page.VAULT) { fetchProjects(view, ime, conn) }
            Act.PINNED -> sendCode(ime, KeyCode.CLIPBOARD)
            Act.REMIND -> withRow(Page.COPIED) { remindParse(view, ime, conn) }
            Act.SNIPPETS -> openFresh(ime, conn, Page.SNIPPETS)
            Act.TEMPLATES -> openFresh(ime, conn, Page.TEMPLATES)
            Act.SELECTION -> { editAuto = false; openFresh(ime, conn, Page.EDIT) }
            Act.TRANSLATE_COPIED -> withRow(Page.COPIED) { translateCopied(view, ime, conn) }
            Act.UNDO -> { if (!ThothTyping.on(ThothTyping.Opt.UNDO_REDO)) return "Undo is off in Thoth Keyboard > Typing"; code(KeyCode.UNDO) }
            Act.REDO -> { if (!ThothTyping.on(ThothTyping.Opt.UNDO_REDO)) return "Redo is off in Thoth Keyboard > Typing"; code(KeyCode.REDO) }
            Act.YOGA -> arm(HermesMac.Shortcut.YOGA_TV)
            Act.NEST -> arm(HermesMac.Shortcut.NEST_HUB)
            Act.NUMBER_ROW -> return ThothNumberRow.toast(ThothNumberRowGlue.toggle(view.context, backToLetters = false))
            Act.HEIGHT -> openHeightBar(ime, conn, backToLetters = false)
            Act.IDEA -> { dismiss(); openIdea(ime, conn); return null }
            Act.IDEA_BAR -> return openIdeaBar(ime, conn)
            // J1: open an app screen. Same gates as every item (locked phone / banking / password field / kill switch checked above).
            Act.APP_GO -> return ThothAppsGlue.openItem(view.context, item.id, try { conn.getSelectedText(0)?.toString() } catch (_: Exception) { null })
            Act.APP_JUMP -> return ThothAppsGlue.jump(view.context, item.id)
            Act.IDEA_FIELD -> confirmRow(ime, conn, "Save as idea", "Opens a new idea note in Obsidian with your selected text (else the whole field). Tap Save as idea to confirm.") {
                saveFieldIdea(ime, conn) }
        }
        return null
    }

    // ---- key-height bar (12-16): [-] 85% [+] [Reset] [Done]; every tap resizes the open keyboard at once ----

    private fun openHeightBar(ime: LatinIME, conn: RichInputConnection, backToLetters: Boolean) {
        if (backToLetters) helium314.keyboard.keyboard.KeyboardSwitcher.getInstance().reloadKeyboard() // letters, so the resize is visible
        openFresh(ime, conn, Page.HEIGHT)
    }

    private fun heightTap(view: View, ime: LatinIME, conn: RichInputConnection, action: (android.content.Context, Boolean) -> Unit) {
        val ctx = view.context.applicationContext
        action(ctx, ThothHeightGlue.hasRow())
        ThothHeightGlue.apply(keepPage = true)
        page = Page.HEIGHT; render(view, ime, conn, true)
        // the keyboard grows / shrinks from the bottom: move the bar with the icon strip once the new layout is in
        listOf(120L, 400L).forEach { d -> main.postDelayed({ if (popup != null && page == Page.HEIGHT) repositionPopup(view) }, d) }
    }

    private fun repositionPopup(view: View) {
        val pw = popup ?: return
        val loc = IntArray(2); view.getLocationInWindow(loc)
        pw.update(loc[0], loc[1], view.width, view.height.coerceAtLeast(dp(view, 44)))
    }

    /** Called when the keyboard page changes: the ?123 page gets the stamp chip row, any other page removes it. */
    fun onKeyboardPage(ime: LatinIME, connection: RichInputConnection, symbols: Boolean) {
        if (!symbols) { if (popup != null && page == Page.SYMBOLS) dismiss(); return }
        if (popup != null) { // another row is open: leave it alone (the ?123 row itself is redrawn: the Number row chip shows live state)
            if (page == Page.SYMBOLS) anchor?.get()?.let { render(it, ime, connection, true) }
            return
        }
        if (anchor?.get() == null || !ime.isInputViewShown || isBlocked(ime)) return
        open(ime, connection, Page.SYMBOLS, autoMode = false)
    }

    /** Where a Back chip goes from [p]; null = close the row. */
    private fun backTarget(p: Page): Page? = when (p) {
        Page.MORE -> Page.MAIN
        Page.WRITE, Page.TRANS, Page.EXPLAIN -> Page.MORE
        Page.TONE -> toneBack
        Page.SNIPPETS -> if (home == Page.SNIPPETS) null else Page.TOOLS
        Page.SHORTCUTS -> if (home == Page.OVERFLOW) Page.OVERFLOW else Page.SEND
        Page.CLIPS -> Page.OVERFLOW
        Page.VAULT -> if (home == Page.OVERFLOW) Page.OVERFLOW else Page.SEND
        Page.CAPTURE -> if (home == Page.CAPTURE) null else Page.VAULT
        Page.PROJECTS -> Page.VAULT
        Page.DATES -> datesBack
        Page.TEMPLATES -> if (home == Page.TEMPLATES) null else (templatesBack ?: home) // opened from the Obsidian row (or Snippets): Back returns there
        else -> null
    }

    // ---------------- Thoth G: selection helper row + smart-date chip follow the cursor ----------------

    /** Called from LatinIME.onUpdateSelection: shows the helper row when text gets selected, hides it when the selection goes. */
    fun onSelectionChanged(ime: LatinIME, connection: RichInputConnection, start: Int, end: Int) {
        ThothDateChips.schedule(ime, connection)
        val has = start != end
        if (!ThothTyping.on(ThothTyping.Opt.SELECTION_ROW)) {
            if (editAuto && popup != null && page == Page.EDIT) dismiss()
            editAuto = false; return
        }
        if (has) {
            val sel = minOf(start, end) to maxOf(start, end)
            if (popup == null && anchor?.get() != null && ime.isInputViewShown && !isBlocked(ime) && editClosedFor != sel) {
                editAuto = true; ThothDateChips.hide(); open(ime, connection, Page.EDIT)
            }
        } else {
            editClosedFor = null
            if (editAuto && popup != null && page == Page.EDIT) dismiss()
            editAuto = false
        }
        lastSelHasText = has
    }

    private fun rememberEditClose(connection: RichInputConnection) {
        if (connection.hasSelection()) editClosedFor = minOf(connection.expectedSelectionStart, connection.expectedSelectionEnd) to
            maxOf(connection.expectedSelectionStart, connection.expectedSelectionEnd)
        editAuto = false
    }

    /** A normal keyboard code (select word / all, cut, copy, paste, undo, redo) that keeps our row open. */
    private fun editKey(ime: LatinIME, code: Int, done: String) {
        ime.onCodeInput(code, helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE,
            helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE, false)
        statusText = done; status?.text = done
    }

    /** Selects the whole line(s) the cursor or selection sits in. */
    private fun selectLine(connection: RichInputConnection) {
        connection.finishComposingText()
        val s = minOf(connection.expectedSelectionStart, connection.expectedSelectionEnd)
        val e = maxOf(connection.expectedSelectionStart, connection.expectedSelectionEnd)
        if (s < 0) return
        val before = connection.getTextBeforeCursor(2000, 0) ?: ""
        val ic = lastIme?.get()?.currentInputConnection
        // text after the END of the selection (the cursor-based call returns the text after the selection already)
        val after = ic?.getTextAfterCursor(2000, 0) ?: connection.getTextAfterCursor(2000, 0) ?: ""
        val (back, fwd) = ThothSelect.lineAround(before, after)
        connection.setSelection(s + back, e + fwd)
        statusText = "Line selected"; status?.text = statusText
    }

    /** Runs a normal keyboard code (Settings, Clipboard) from a chip, after closing our row. */
    private fun sendCode(ime: LatinIME, code: Int) {
        dismiss()
        if (ThothLockGuard.locked(ime)) return // the clipboard panel reads stored clips: never while locked
        ime.onCodeInput(code, helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE,
            helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE, false)
    }

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()

    private var compact = false // App rows: the Obsidian row now sits over the 38 dp app row, so its chips are a little smaller

    private fun chip(v: View, text: String, accent: Boolean = false, tool: Boolean = false): TextView = TextView(v.context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = if (compact) 13f else 14f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(v, if (compact) 10 else 12), dp(v, if (compact) 3 else 6), dp(v, if (compact) 10 else 12), dp(v, if (compact) 3 else 6))
        background = GradientDrawable().apply {
            cornerRadius = dp(v, 16).toFloat()
            setColor(if (accent) 0xFF1565C0.toInt() else if (tool) 0xFF2E7D32.toInt() else 0xFF455A64.toInt())
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(v, 3), 0, dp(v, 3), 0)
        layoutParams = lp
    }

    private fun showPopup(view: View, ime: LatinIME, connection: RichInputConnection, enabled: Boolean) {
        // App rows: the Obsidian row lies exactly over the thin app row (the icon strip stays visible); every other row covers the strip as before
        val onRow = if (home == Page.OBSIDIAN) ThothAppRows.view() else null
        compact = onRow != null
        val r = LinearLayout(view.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(view, 6), dp(view, if (compact) 1 else 4), dp(view, 6), dp(view, if (compact) 1 else 4))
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
            setOnClickListener { if (page == Page.EDIT) rememberEditClose(connection); if (home == Page.OBSIDIAN) obsClosed = true; dismiss() }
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

        val target = onRow ?: view
        val loc = IntArray(2); target.getLocationInWindow(loc)
        val pw = PopupWindow(frame, target.width, if (onRow != null) onRow.height else view.height.coerceAtLeast(dp(view, 44)), false)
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
                add("Command layer", accent = true) { ThothCommandLayer.openTapMode(view) } // hold the Tools key does the same in one gesture
                add("Idea Bar", tool = true) { openIdeaBarFromUi()?.let { setBusy(false, it) } } // Phase 3 (hidden behind the lock, kill switch and blocked fields)
                add("My apps", accent = true) { startMyApps(view, ime, connection, connection.getSelectedText(0)?.toString()) } // M1: send selected/copied text to one of your apps (confirm first)
                add("Cheat sheet", tool = true) { dismiss(); view.context.startActivity(android.content.Intent(view.context, ThothCommandCheatActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                add("Vault \u25B8", tool = true) { statusText = ""; go(Page.VAULT) } // Thoth F: capture, remind, project note, find note, dates, photo to text, voice note
                add("Ask Isha \u2728", accent = true) { openVoice(view) } // v2c: sparkle name, never confused with the dictation mic
                add("Translate copied", tool = true) { translateCopied(view, ime, connection) }
                add(spanishToggleLabel(view, ime), accent = spanishOn(view, ime)) { toggleSpanish(view, ime, connection) }
                add("Block AI in this app", tool = true) { blockThisApp(view, ime) } // Thoth H: undo it in the Privacy screen
                add(cleanToggleLabel(view), accent = HermesSettings.dictateClean(view.context)) { toggleClean(view, ime, connection) }
                if (ThothLayout.sendInOverflow) add("Send \u25B8", accent = true) { go(Page.SEND) } // strip too narrow for the Idea icon + Send: Send lives here
                add("Mac clips", tool = true) { fetchMacClips(view, ime, connection) }
                add("Send to Mac", tool = true) { sendToMac(view, ime, connection) }
                // Thoth G: selection helper row, undo / redo, clipboard clear (pins stay)
                if (ThothTyping.on(ThothTyping.Opt.SELECTION_ROW)) add("Edit \u25B8", tool = true) { editAuto = false; statusText = ""; go(Page.EDIT) }
                if (ThothTyping.on(ThothTyping.Opt.UNDO_REDO)) {
                    add("\u21B6 Undo typing", tool = true) { editKey(ime, KeyCode.UNDO, "Undo sent") }
                    add("\u21B7 Redo typing", tool = true) { editKey(ime, KeyCode.REDO, "Redo sent") }
                }
                add("Clipboard", tool = true) { sendCode(ime, KeyCode.CLIPBOARD) }
                add("Clear clips", tool = true) { ThothClip.clearAll(view.context, includePinned = false); setBusy(false, "Clipboard cleared (pinned kept)") }
                add("Settings", tool = true) { sendCode(ime, KeyCode.SETTINGS) }
                add("Shortcuts \u25B8", tool = true) { go(Page.SHORTCUTS) }
                profile.quick.forEach { t -> add(t.label, tool = true) { sendTo(view, ime, connection, t) } }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.MORE -> {
                add("\u25C2 Back") { go(backTarget(Page.MORE) ?: Page.MAIN) }
                // Amit 11-29: the Spanish toggle does not fit on the main row (5 chips already fill it), so it is the first item here
                add(spanishToggleLabel(view, ime), accent = spanishOn(view, ime)) { toggleSpanish(view, ime, connection) }
                // Thoth E: the writing helpers live in three groups, right after Back so they are seen first; the older flat modes follow
                ModeGroup.entries.forEach { g -> add("${g.title} \u25B8", tool = true) { go(groupPage(g)) } }
                add("Translate copied", tool = true) { translateCopied(view, ime, connection) }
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
                add("Dates \u25B8", tool = true) { datesBack = Page.TOOLS; statusText = ""; go(Page.DATES) } // Thoth F: daily-note links + more formats
                add("= Calc", tool = true) { calcOrConvert(view, ime, connection) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.SNIPPETS -> {
                add("\u25C2 Back") { backTarget(Page.SNIPPETS)?.let { go(it) } ?: dismiss() }
                add("Templates \u25B8", accent = true) { statusText = ""; templatesBack = Page.SNIPPETS; go(Page.TEMPLATES) } // the 9 starters + yours + blanks walker (moved here from the Obsidian row)
                val all = HermesSnippets.list(view.context)
                // Thoth G: folder chips (All + each ## folder); only when the list has folders and the switch is on
                val folders = if (ThothTyping.on(ThothTyping.Opt.FOLDERS)) HermesSnippets.folders(all) else emptyList()
                if (snippetFolder != null && snippetFolder !in folders) snippetFolder = null
                if (folders.isNotEmpty()) {
                    add("All", accent = snippetFolder == null) { snippetFolder = null; render(view, ime, connection, enabled) }
                    folders.forEach { f -> add(f, accent = snippetFolder == f) { snippetFolder = f; render(view, ime, connection, enabled) } }
                }
                val snippets = if (snippetFolder == null) all else all.filter { it.folder == snippetFolder }
                if (all.isEmpty()) statusText = "No snippets \u2014 add them in the Thoth Keyboard app"
                snippets.forEach { s -> add(s.name, tool = true) { insertSnippet(view, ime, connection, s, enabled) } }
            }
            Page.SEND -> {
                add("\u2715 Close") { dismiss() }
                add("Vault \u25B8", accent = true) { statusText = ""; go(Page.VAULT) } // Thoth F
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
            // ---------------- Thoth F: Hermes + Obsidian ----------------
            Page.VAULT -> {
                add("\u25C2 Back") { statusText = ""; go(backTarget(Page.VAULT) ?: Page.SEND) }
                add("Capture \u25B8", tool = true) { statusText = captureHint(); go(Page.CAPTURE) }
                add("Remind me", tool = true) { remindParse(view, ime, connection) }
                add("Project note \u25B8", tool = true) { fetchProjects(view, ime, connection) }
                add("Find [[note]]", tool = true) { findNote(view, ime, connection) }
                add("Dates \u25B8", tool = true) { datesBack = Page.VAULT; statusText = ""; go(Page.DATES) }
                add("Photo to text", tool = true) { startScan(view, ime) }
                add(if (ThothVoiceNote.isActive) "Voice note \u25CF" else "Voice note", tool = true) { voiceNote(view, ime, connection) }
                if (ThothOcr.peek() != null) add("Last scan", tool = true) { showPendingScan(true) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.COPIED -> { // top-strip slot Translate copied / Remind me: the action runs on the tap; this row only offers Close
                add("\u2715 Close") { dismiss() }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.CAPTURE -> {
                if (home == Page.CAPTURE) add("\u2715 Close") { dismiss() } else add("\u25C2 Back") { statusText = ""; go(Page.VAULT) }
                ThothVault.TAG_CHIPS.forEach { t ->
                    add("#$t", accent = t in capTags) {
                        if (!capTags.add(t)) capTags.remove(t)
                        statusText = captureHint(); render(view, ime, connection, enabled)
                    }
                }
                add("Save to inbox", accent = true) { captureSave(view, ime, connection) }
            }
            Page.PROJECTS -> {
                add("\u25C2 Back") { statusText = ""; go(Page.VAULT) }
                if (projectList.isEmpty()) statusText = "No projects found in Projects/_Projects.md"
                projectList.forEach { p ->
                    val isArmed = armed == "proj:" + p.id
                    add(if (isArmed) "Tap again: ${p.name}" else p.name, accent = isArmed, tool = !isArmed) { projectNote(view, ime, connection, p) }
                }
            }
            Page.DATES -> {
                add("\u25C2 Back") { statusText = ""; go(datesBack) }
                ThothVault.dateChips(java.util.Calendar.getInstance()).forEach { c ->
                    add(c.label, tool = c.text.startsWith("[[")) { insertPlain(ime, connection, c.text) }
                }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.EDIT -> { // Thoth G: selection helper row
                if (editAuto || home == Page.EDIT) add("\u2715 Close") { rememberEditClose(connection); dismiss() } else add("\u25C2 Back") { go(Page.OVERFLOW) }
                add("Word", tool = true) { editKey(ime, KeyCode.CLIPBOARD_SELECT_WORD, "Word selected") }
                add("Line", tool = true) { selectLine(connection) }
                add("All", tool = true) { editKey(ime, KeyCode.CLIPBOARD_SELECT_ALL, "All selected") }
                add("Cut", tool = true) { editKey(ime, KeyCode.CLIPBOARD_CUT, "Cut") }
                add("Copy", tool = true) { editKey(ime, KeyCode.CLIPBOARD_COPY, "Copied") }
                add("Paste", tool = true) { editKey(ime, KeyCode.CLIPBOARD_PASTE, "Pasted") }
                add("Save as template", tool = true) { startSaveTemplate(view, ime, connection) } // Phase 4: the selected text becomes a template (preview first)
                if (ThothTyping.on(ThothTyping.Opt.UNDO_REDO)) {
                    add("\u21B6 Undo") { editKey(ime, KeyCode.UNDO, "Undo sent") }
                    add("\u21B7 Redo") { editKey(ime, KeyCode.REDO, "Redo sent") }
                }
            }
            Page.HOLD -> { // hold action in progress (Send to Mac): only Close; the toast + status line carry the result
                add("\u2715 Close") { dismiss() }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.SAVESNIP -> { // hold on Snippets > Save as snippet: pick the folder; the tap saves the selected text (else the field text)
                add("\u2715 Close") { dismiss() }
                if (statusText.isEmpty()) statusText = "Save into:"
                val folders = HermesSnippets.folders(HermesSnippets.list(view.context))
                add("No folder", accent = true) { saveSnippet(view, ime, connection, "") }
                folders.forEach { f -> add(f, tool = true) { saveSnippet(view, ime, connection, f) } }
            }
            Page.TXTSHORT -> { // hold on Snippets > Shortcuts list: tap a shortcut to insert its text
                add("\u2715 Close") { dismiss() }
                val map = ThothTyping.shortcutMap()
                if (map.isEmpty()) statusText = "No text shortcuts \u2014 add them in Thoth Keyboard > Typing"
                else if (statusText.isEmpty()) statusText = "Tap to insert. Typing the key then ; expands it too."
                map.forEach { (k, v) -> add("$k;", tool = true) { insertShortcut(view, ime, connection, v) } }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.SYMBOLS -> { // ?123 page: stamp chips. Only entry points; Calc / Currency use the Tools feature, Unit has its own tiny local converter
                add("Date", tool = true) { insertPlain(ime, connection, HermesTools.dateStamp()) }
                add("Time", tool = true) { insertPlain(ime, connection, HermesTools.timeStamp()) }
                add("Date+time", tool = true) { insertPlain(ime, connection, HermesTools.dateTimeStamp()) }
                // one tap flips HeliBoard's own "Show number row" setting; the keyboard rebuilds at once and stays on this page
                val rowOn = ThothNumberRowGlue.isOn(view.context)
                add(ThothNumberRow.chipLabel(rowOn), accent = rowOn, tool = !rowOn) { // blue = ON, so the state shows at a glance
                    holdToast(ThothNumberRow.toast(ThothNumberRowGlue.toggle(view.context, backToLetters = false)))
                    go(Page.SYMBOLS) // redraw the chip with the new state
                }
                add("Daily note", tool = true) { insertPlain(ime, connection, ThothVault.dateChips(java.util.Calendar.getInstance()).first().text) }
                add("Calculator", tool = true) { calcOrConvert(view, ime, connection) }
                add("Currency", tool = true) { currencyChip(view, ime, connection) }
                add("Unit converter", tool = true) { unitConvert(ime, connection) }
                if (undoOriginal != null) add("Undo") { undo(ime, connection) }
            }
            Page.IDEABAR -> { // Idea System Phase 3: Ideas / Inbox N / Decide N + the actions that need an idea; next-step chips while a choice is pending
                add("\u2715 Close") { ThothIdeaPanel.flow.cancel(); dismiss() }
                val steps = if (ThothIdeaPanel.isOpen) emptyList() else ThothIdeaPanel.stepOptions()
                (if (steps.isNotEmpty() && ThothIdeaPanel.flow.step != ThothIdeaBar.Flow.Step.NONE) steps else ThothIdeaPanel.barOptions())
                    .forEach { o -> add(o.label, accent = o.accent, tool = o.tool) { o.tap() } }
            }
            Page.OBSIDIAN -> { // Idea System Phase 4: Obsidian helper row (only ever opened while the focused app is md.obsidian; every tap edits the note through the InputConnection)
                // Slimmed 12-16 (docs/OBSIDIAN-ROW-AUDIT.md): formatting lives on Obsidian's own bar; Templates moved to Snippets; Daily/Stamp live in Tools > Dates
                add("Save as template", tool = true) { startSaveTemplate(view, ime, connection) }
                add("Pin to home", tool = true) { pinNote(view, ime) }
                add("AI \u2728") { open(ime, connection, Page.MAIN) }
                add("Tools", tool = true) { open(ime, connection, Page.TOOLS) }
            }
            Page.TEMPLATES -> { // starter set + your own; insert only on a tap, blanks walked with Next blank
                add(if (home == Page.TEMPLATES) "\u2715 Close" else "\u25C2 Back") { backTarget(Page.TEMPLATES)?.let { statusText = ""; go(it) } ?: dismiss() }
                val mine = ThothTemplatesGlue.user(view.context)
                ThothTemplates.all(mine).forEach { t -> add(t.name, tool = !t.builtin, accent = false) { insertTemplate(view, ime, connection, t, enabled) } }
                add("Save selection \u25B8", accent = true) { startSaveTemplate(view, ime, connection) }
                add("Manage", tool = true) { openTemplatesScreen(view) }
            }
            Page.HEIGHT -> { // key-height bar: edits the size for the kind of app in front of you (with a row / without a row)
                val withRow = ThothHeightGlue.hasRow()
                val cur = ThothHeightGlue.get(view.context, withRow)
                statusText = ThothHeight.caption(withRow)
                add("\u2212") { if (ThothHeight.canStep(cur, -1)) heightTap(view, ime, connection) { c, w -> ThothHeightGlue.set(c, w, ThothHeight.step(cur, -1)) } }
                add("${ThothHeight.percent(cur)}%", accent = true) { }
                add("+") { if (ThothHeight.canStep(cur, 1)) heightTap(view, ime, connection) { c, w -> ThothHeightGlue.set(c, w, ThothHeight.step(cur, 1)) } }
                add("Reset", tool = true) { heightTap(view, ime, connection) { c, w -> ThothHeightGlue.reset(c, w) } }
                add("Done") { dismiss() }
            }
            Page.MYAPPS -> { // My apps (M1): title chip, then one chip per destination; picking one only opens the confirm row
                val t = myText.orEmpty()
                add("\u2715 Cancel") { myText = null; dismiss() }
                add(ThothMyApps.sheetTitle(t), tool = true) { }
                ThothMyApps.available(t).forEach { d -> add(d.label, accent = true) { myAppsPick(view, ime, connection, d) } }
            }
            Page.CONFIRM -> { // Command layer: a real-side-effect item waits here for its own confirm tap
                add("\u2715 Cancel") { confirmAction = null; dismiss() }
                add(confirmTitle, accent = true) { val a = confirmAction; confirmAction = null; a?.invoke() }
            }
            Page.VNOTE -> {
                if (ThothVoiceNote.isRecording) {
                    val stop = chip(view, "\u25A0 Stop  ${ThothNoteSession.clock(ThothVoiceNote.seconds)}").apply {
                        (background as GradientDrawable).setColor(0xFFC62828.toInt())
                        setOnClickListener { ThothVoiceNote.stop() }
                    }
                    r.addView(stop); buttons += stop
                } else {
                    r.addView(android.widget.ProgressBar(view.context).apply {
                        isIndeterminate = true
                        layoutParams = LinearLayout.LayoutParams(dp(view, 26), dp(view, 26)).apply { setMargins(dp(view, 8), 0, dp(view, 8), 0) }
                    })
                }
                add("Cancel") { ThothVoiceNote.cancel(); statusText = "Voice note cancelled \u2014 nothing kept"; go(Page.VAULT) }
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

    /** Thoth H: adds the current app (package name only) to the AI-off list; the row closes and shows the off state. */
    private fun blockThisApp(view: View, ime: LatinIME) {
        val s = ThothPrivacy.settings(); val pkg = pkgOf(ime)
        if (s == null || pkg.isNullOrBlank()) { setBusy(false, "Can't tell which app this is"); return }
        ThothAppBlock.add(s, pkg)
        android.widget.Toast.makeText(view.context, "${ThothAppBlock.OFF_MESSAGE}. Undo: Thoth app > Network privacy", android.widget.Toast.LENGTH_LONG).show()
        dismiss()
        ime.refreshAiKey()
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
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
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

    /**
     * Ask AI (Amit 11-29): the question stays; the answer is added on a new line AFTER it (after the selection, or after the whole
     * field text). Nothing is deleted, so Undo (which removes exactly what was added) always restores the original.
     */
    private fun insertAfter(ime: LatinIME, connection: RichInputConnection, sent: String, wasSelection: Boolean, out: String): Boolean {
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return false }
        val now = readText(ime, connection)
        if (now == null || now.first != sent) { setBusy(false, "Text changed meanwhile \u2014 nothing inserted"); return false }
        val ex = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (ex?.text != null) { // move the cursor behind the question first
            val end = if (wasSelection) maxOf(ex.selectionStart, ex.selectionEnd) else maxOf(ex.selectionStart, ex.selectionEnd) + now.third.second
            ic.setSelection(end + ex.startOffset, end + ex.startOffset)
        }
        val typed = ThothWrite.afterText(out)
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
            ThothWrite.Apply.AFTER -> insertAfter(ime, connection, p.sent, p.wasSelection, p.out)
        }
        if (!ok) { pending = null; return }
        pending = null
        render(view, ime, connection, true) // Undo chip on the strip as well
        val added = if (p.apply == ThothWrite.Apply.REPLACE || p.apply == ThothWrite.Apply.TAIL) "Replaced" else "Added"
        setBusy(false, "$added \u2014 Undo available")
        showUndoBar(view, ime, connection, added)
    }

    /** Clear Undo bar after Replace: stays at least 10 s (the strip's Undo chip stays until the field changes). */
    private fun showUndoBar(view: View, ime: LatinIME, connection: RichInputConnection, what: String = "Replaced") {
        val col = LinearLayout(view.context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(view.context).apply { text = "$what \u2713"; setTextColor(Color.WHITE); textSize = 15f })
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
        // Thoth G: {date} / {time} are filled in now (Amit's date format) and remain tap-through stops; {name}, {qty}, ... stay blanks
        val now = java.util.Calendar.getInstance()
        val (body, filled) = ThothSnippetText.prefill(s.body, ThothSmartDates.format(now, ThothTyping.dateFormat(view.context)),
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(now.time))
        prefilled.clear(); prefilled.addAll(filled)
        ic.commitText(body, 1)
        undoOriginal = ""; undoResult = body
        if (HermesSnippets.hasBlanks(body) || filled.isNotEmpty()) {
            page = Page.BLANKS
            statusText = "Type the answer, then tap Next blank"
            render(view, ime, connection, enabled)
            // select the first stop of the text just inserted
            val ex = ic.getExtractedText(ExtractedTextRequest(), 0)
            if (ex?.text != null) {
                val start = (ex.startOffset + ex.selectionStart - body.length).coerceAtLeast(0)
                selectNextStop(ic, ex.text.toString(), ex.startOffset, (start - ex.startOffset).coerceAtLeast(0))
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
        if (text == null) { relNextBlank(view, ime, connection, enabled, ic); return } // Phase 4: WebView editors (Obsidian) give no extracted text
        val from = maxOf(ex.selectionStart, ex.selectionEnd)
        val label = selectNextStop(ic, text, ex.startOffset, from)
        if (label == null) {
            prefilled.clear()
            page = home; render(view, ime, connection, enabled)
            setBusy(false, "All blanks filled")
        } else {
            statusText = "Fill in: $label"; status?.text = statusText
        }
    }

    /**
     * Thoth G: selects the next tap-through stop at or after [from]: a {blank} or one of the prefilled {date}/{time} values,
     * whichever comes first. Returns what it selected ("name", "date / time value") or null when nothing is left.
     */
    private fun selectNextStop(ic: android.view.inputmethod.InputConnection, text: String, startOffset: Int, from: Int): String? {
        val blank = HermesSnippets.nextBlank(text, from)
        val lit = prefilled.firstOrNull()?.let { v -> text.indexOf(v, from.coerceIn(0, text.length)).takeIf { it >= 0 }?.let { it until it + v.length } }
        if (lit == null && prefilled.isNotEmpty()) prefilled.removeFirst() // the value was edited away: skip it
        val useLit = lit != null && (blank == null || lit.first < blank.first)
        val hit = if (useLit) lit else blank
        if (hit == null) return null
        ThothObsidian.selectChecked(ic, hit.first + startOffset, hit.last + 1 + startOffset, text.substring(hit.first, hit.last + 1))
        if (useLit) { prefilled.removeFirst(); return "today's value (type to change)" }
        return ThothSnippetText.blankLabel(text.substring(hit.first, hit.last + 1))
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

    // ---- hold-menus helpers ----

    /** ?123 Currency chip: the existing "100 usd to inr" converter; explains the format when nothing matches. */
    private fun currencyChip(view: View, ime: LatinIME, connection: RichInputConnection) {
        connection.finishComposingText()
        val before = connection.getTextBeforeCursor(200, 0)?.toString() ?: ""
        if (HermesTools.findCurrency(before) == null) { setBusy(false, "Type e.g. 100 usd to inr, then tap Currency"); return }
        calcOrConvert(view, ime, connection)
    }

    /** ?123 Unit chip: "5 km to mi" -> "3.1069 mi" (local, no network, Undo available). */
    private fun unitConvert(ime: LatinIME, connection: RichInputConnection) {
        connection.finishComposingText()
        val before = connection.getTextBeforeCursor(80, 0)?.toString() ?: ""
        val hit = ThothUnits.find(before)
        if (hit == null) { setBusy(false, "Type e.g. 5 km to mi or 70 f to c, then tap Unit converter"); return }
        replaceTail(ime, hit.first, hit.second)
        anchor?.get()?.let { render(it, ime, connection, true) }
        setBusy(false, "Converted \u2014 Undo available")
    }

    /** Snippets hold > Save as snippet: selected text, else the whole field, goes into [folder] ("" = no folder). Local only. */
    private fun saveSnippet(view: View, ime: LatinIME, connection: RichInputConnection, folder: String) {
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        val text = readText(ime, connection)?.first?.trim()
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to save \u2014 select text or type something first"); return }
        val body = text.take(2000)
        val name = ThothHold.snippetName(body)
        HermesSnippets.save(view.context, ThothHold.appendSnippet(HermesSnippets.raw(view.context), folder, name, body))
        dismiss()
        android.widget.Toast.makeText(view.context, "Saved snippet \"$name\"" + if (folder.isEmpty()) "" else " in $folder", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Snippets hold > Shortcuts list: inserts one expansion ({date} / {time} filled in) at the cursor. */
    private fun insertShortcut(view: View, ime: LatinIME, connection: RichInputConnection, expansion: String) {
        val now = java.util.Calendar.getInstance()
        val text = ThothSnippetText.resolve(expansion, ThothSmartDates.format(now, ThothTyping.dateFormat(view.context)),
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(now.time))
        insertPlain(ime, connection, text)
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
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        val text = textForSend(view, ime, connection)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to send \u2014 type or select text first"); return }
        netTask(view, "Sending\u2026") { ep, tk -> HermesMac.send(ep, tk, target, text) }
    }

    // ---------------- Idea System Phase 3: Idea Bar (chips) + Ideas list (ThothIdeaPanel) ----------------

    /**
     * Opens the Idea Bar row. Every gate is checked HERE (locked phone, kill switch, blocked field) and again in [open] / ThothIdeaPanel:
     * the answer is a message to show, or null when the bar opened. Nothing is loaded while locked.
     */
    private fun openIdeaBar(ime: LatinIME, conn: RichInputConnection): String? {
        val g = ThothIdeaBar.gate(ThothLockGuard.locked(ime), ThothPrivacy.isOffline(), isBlocked(ime))
        if (g != ThothIdeaBar.Gate.OPEN) return ThothIdeaBar.gateMessage(g, blockedMsg(ime))
        openFresh(ime, conn, Page.IDEABAR)
        return null
    }

    /** Overflow / Command layer / bulb hold all land here. */
    fun openIdeaBarFromUi(): String? {
        val ime = lastIme?.get() ?: return "Keyboard is not ready"
        val conn = lastConn?.get() ?: return "Keyboard is not ready"
        return openIdeaBar(ime, conn)
    }

    fun redrawIdeaBar() { if (popup != null && page == Page.IDEABAR) { statusText = ThothIdeaPanel.barStatus(); redraw?.invoke() } }

    /** Result / confirm / undo bar for the Idea Bar and the list: the existing preview bar. Memory only. */
    fun showIdeaResult(title: String, text: String, buttons: List<Pair<String, () -> Unit>>) {
        val v = anchor?.get() ?: return
        showTextBar(v, title, text, buttons)
    }

    fun dismissIdeaResult() = dismissBar()

    fun copyToClipboard(text: String) { anchor?.get()?.let { copyText(it, text) } }

    /** What is typed in the field (selection first), one line, for the list search and the park condition. Null in blocked fields. */
    fun ideaFieldText(): String? {
        val ime = lastIme?.get() ?: return null; val conn = lastConn?.get() ?: return null
        if (isBlocked(ime) || ThothLockGuard.locked(ime)) return null
        return try {
            conn.finishComposingText()
            val sel = conn.getSelectedText(0)?.toString()
            if (!sel.isNullOrEmpty()) sel else (conn.getTextBeforeCursor(200, 0)?.toString() ?: "") + (conn.getTextAfterCursor(200, 0)?.toString() ?: "")
        } catch (_: Exception) { null }
    }

    // ---------------- Idea System: keyboard doors (write-only; nothing read from the vault) ----------------

    /** Idea capture v2: opens a NEW EMPTY idea note in Obsidian through the invisible trampoline. Nothing is read from the field. */
    private fun openIdea(ime: LatinIME, @Suppress("UNUSED_PARAMETER") connection: RichInputConnection) {
        ThothNewIdeaActivity.start(ime, null)
    }

    /** The field text for an idea: the selection, else the whole field. Null in blocked fields (password, banking...) or when empty. */
    private fun fieldTextForIdea(ime: LatinIME, connection: RichInputConnection): String? {
        if (isBlocked(ime)) return null
        return try {
            connection.finishComposingText()
            val sel = connection.getSelectedText(0)?.toString()
            val text = if (!sel.isNullOrEmpty()) sel else {
                val cap = ThothObsidianIdea.MAX_CHARS + 1
                (connection.getTextBeforeCursor(cap, 0)?.toString() ?: "") + (connection.getTextAfterCursor(cap, 0)?.toString() ?: "")
            }
            ThothObsidianIdea.clean(text)
        } catch (_: Exception) { null }
    }

    /** Strip Idea icon, long press / Command layer "Save field text as idea": the field text goes into the new note (empty field = empty note). */
    private fun saveFieldIdea(ime: LatinIME, connection: RichInputConnection) {
        ThothNewIdeaActivity.start(ime, fieldTextForIdea(ime, connection))
    }

    private fun sendToMac(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        val text = textForSend(view, ime, connection)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to send \u2014 type, select or copy text first"); return }
        netTask(view, "Sending to Mac\u2026") { ep, tk -> HermesMac.sendToMac(ep, tk, text) }
    }

    /** Clipboard hold > Send to Mac: the SELECTED text, else the phone clipboard (never the whole field). Same route + toast as Send to Mac. */
    private fun sendClipToMac(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        connection.finishComposingText()
        val text = (connection.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() } ?: clipboardText(view.context))?.take(MAX_CHARS)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to send \u2014 copy or select text first"); return }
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

    // ================================================================================================================
    // Thoth F: Hermes + Obsidian (capture, remind me, project note, find note, dates, photo to text, voice note)
    // Everything starts from a tap, goes only to the Mac route (ThothPrivacy-gated), never logs, never keeps text.
    // ================================================================================================================

    private fun captureHint() = "Saves your text to Obsidian > Keyboard Inbox (${ThothVault.tagLine(ThothVault.cleanTags(capTags, ""))})"

    private fun endpointOrNull(view: View): Pair<String, String>? {
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx); val token = HermesSettings.token(ctx)
        if (endpoint.isBlank() || token.isNullOrBlank()) { setBusy(false, "Set endpoint + token in the Thoth Keyboard app"); return null }
        return endpoint to token
    }

    /** Runs [work] off the main thread and shows its text as a toast (works even after the strip row was closed). */
    private fun toastTask(view: View, busyText: String, work: (String, String) -> String) {
        if (offlineBlock()) return
        val (ep, tk) = endpointOrNull(view) ?: return
        if (popup != null) setBusy(true, busyText) else android.widget.Toast.makeText(view.context, busyText, android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val res = try { Result.success(work(ep, tk)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                val msg = res.getOrNull() ?: (res.exceptionOrNull()?.message ?: "Failed")
                if (popup != null) { busy = false; setBusy(false, msg) } else android.widget.Toast.makeText(view.context, msg, android.widget.Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    // ---- 12 capture with tags ----
    private fun captureSave(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        val text = textForSend(view, ime, connection)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to save \u2014 type or select text first"); return }
        val tags = ThothVault.cleanTags(capTags, text)
        netTask(view, "Saving\u2026") { ep, tk -> HermesMac.capture(ep, tk, text, tags) }
    }

    // ---- 13 remind me: parse on the Mac, show what and when, create only after "Set reminder" ----
    private fun remindParse(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (busy) return
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        val text = readText(ime, connection)?.first?.trim()?.take(400)
        if (text.isNullOrBlank()) { setBusy(false, "Type e.g.  remind me 5pm call Rahul  then tap Remind me"); return }
        if (offlineBlock()) return
        val (ep, tk) = endpointOrNull(view) ?: return
        setBusy(true, "Reading the time\u2026")
        Thread {
            val res = try { Result.success(HermesMac.remindParse(ep, tk, text)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                busy = false
                val r = res.getOrNull()
                if (r == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed"); return@post }
                setBusy(false, "Check the time above, then tap Set reminder")
                showTextBar(view, "Reminder \u2014 nothing is set yet", "${r.human}\n${r.what}", listOf(
                    "Set reminder" to { dismissBar(); remindSet(view, text) },
                    "Dismiss" to { dismissBar(); setBusy(false, "No reminder created") }))
            }
        }.start()
    }

    private fun remindSet(view: View, text: String) {
        if (offlineBlock()) return
        val (ep, tk) = endpointOrNull(view) ?: return
        setBusy(true, "Setting the reminder\u2026")
        Thread {
            val res = try { Result.success(HermesMac.remindSet(ep, tk, text)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                busy = false
                val r = res.getOrNull()
                if (r == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed \u2014 no reminder was created"); return@post }
                setBusy(false, "Reminder set: ${r.human}")
                showTextBar(view, "Reminder set \u2713 (Hermes will message you on Telegram)", "${r.human}\n${r.what}", listOf("OK" to { dismissBar() }))
            }
        }.start()
    }

    // ---- 14 project note: picker from Projects/_Projects.md, append a dated line under 'From keyboard' ----
    private fun fetchProjects(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (busy) return
        if (offlineBlock()) return
        val (ep, tk) = endpointOrNull(view) ?: return
        setBusy(true, "Getting projects\u2026")
        Thread {
            val res = try { Result.success(HermesMac.projects(ep, tk)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (popup == null) { busy = false; return@post }
                busy = false
                val list = res.getOrNull()
                if (list == null) { setBusy(false, res.exceptionOrNull()?.message ?: "Failed"); return@post }
                projectList = list; armed = null; page = Page.PROJECTS
                statusText = if (list.isEmpty()) "No projects found" else "Pick a project \u2014 tap twice to add your text"
                render(view, ime, connection, true); scrollRef?.scrollTo(0, 0)
            }
        }.start()
    }

    private fun projectNote(view: View, ime: LatinIME, connection: RichInputConnection, p: ThothVault.Project) {
        if (busy) return
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        val text = textForSend(view, ime, connection)
        if (text.isNullOrBlank()) { setBusy(false, "Nothing to add \u2014 type or select text first"); return }
        if (armed != "proj:" + p.id) { // first tap only arms: a second tap on the same project writes the line
            armed = "proj:" + p.id
            val shown = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 40) it.take(40) + "\u2026" else it }
            statusText = "Add \u201C$shown\u201D to ${p.name}? Tap again"
            render(view, ime, connection, true)
            return
        }
        armed = null
        render(view, ime, connection, true)
        netTask(view, "Adding\u2026") { ep, tk -> HermesMac.projectNote(ep, tk, p.id, text); "Added to ${p.name} \u2713" }
    }

    // ---- 15 find a note and insert its [[link]] ----
    private fun findNote(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (busy) return
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        connection.finishComposingText()
        val sel = connection.getSelectedText(0)?.toString()
        val before = connection.getTextBeforeCursor(120, 0)?.toString().orEmpty()
        val cands = ThothVault.queryCandidates(sel, before)
        if (cands.isEmpty()) { setBusy(false, "Type or select a few words of the note title first"); return }
        if (offlineBlock()) return
        val (ep, tk) = endpointOrNull(view) ?: return
        val tails = cands.map { if (it.fromSelection) sel.orEmpty() else before.takeLast(it.replaceChars) }
        setBusy(true, "Searching your vault\u2026")
        Thread {
            var found: Triple<ThothVault.Query, String, List<ThothVault.Hit>>? = null
            var error: HermesException? = null
            try {
                for ((i, q) in cands.withIndex()) {
                    val hits = HermesMac.search(ep, tk, q.text)
                    if (hits.isNotEmpty()) { found = Triple(q, tails[i], hits); break }
                }
            } catch (e: HermesException) { error = e }
            main.post {
                busy = false
                val f = found
                when {
                    error != null -> setBusy(false, error.message ?: "Failed")
                    f == null -> setBusy(false, "No note found for \u201C${cands.first().text}\u201D")
                    else -> { setBusy(false, "${f.third.size} found \u2014 tap one to insert its link"); showHitsBar(view, ime, connection, f.first, f.second, f.third) }
                }
            }
        }.start()
    }

    private fun showHitsBar(view: View, ime: LatinIME, connection: RichInputConnection, q: ThothVault.Query, tail: String, hits: List<ThothVault.Hit>) {
        val col = LinearLayout(view.context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(view.context).apply { text = "Notes for \u201C${q.text}\u201D \u2014 tap to insert the link"; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f })
        hits.take(5).forEach { h ->
            col.addView(LinearLayout(view.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(view, 8), dp(view, 6), dp(view, 8), dp(view, 6))
                background = GradientDrawable().apply { cornerRadius = dp(view, 8).toFloat(); setColor(0xFF2C3E47.toInt()) }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(view, 4) }
                addView(TextView(view.context).apply { text = h.title; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(TextView(view.context).apply { text = ThothVault.hitDetail(h); setTextColor(0xFF90A4AE.toInt()); textSize = 12f; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
                setOnClickListener { dismissBar(); insertLink(view, ime, connection, q, tail, h) }
            })
        }
        col.addView(barButtons(view, "Dismiss" to { dismissBar(); setBusy(false, "Nothing inserted") }))
        showBar(view, col)
    }

    /** Puts the note's [[link]] where the search words are (selection, or the typed words before the cursor), with Undo. */
    private fun insertLink(view: View, ime: LatinIME, connection: RichInputConnection, q: ThothVault.Query, tail: String, h: ThothVault.Hit) {
        val ic = ime.currentInputConnection ?: run { setBusy(false, "No input connection"); return }
        connection.finishComposingText()
        val link = ThothVault.linkFor(h)
        if (q.fromSelection) {
            val now = ic.getSelectedText(0)?.toString()
            if (now == tail) { ic.commitText(link, 1); undoOriginal = tail; undoResult = link }
            else { ic.commitText(link, 1); undoOriginal = ""; undoResult = link }
        } else {
            val tailNow = ic.getTextBeforeCursor(q.replaceChars, 0)?.toString()
            if (tailNow == tail) {
                // Phase 4: "[[abc" typed in Obsidian arrives as "[[abc]]" (auto-close): the link brings its own brackets, so drop the old closer
                val drop = ThothObsidianEdit.closerToDrop(tail, ic.getTextAfterCursor(2, 0)?.toString().orEmpty())
                ic.beginBatchEdit(); ic.deleteSurroundingText(q.replaceChars, drop); ic.commitText(link + q.trailing, 1); ic.endBatchEdit()
                undoOriginal = tail; undoResult = link + q.trailing
            } else { ic.commitText(link, 1); undoOriginal = ""; undoResult = link } // text moved on: insert at the cursor, replace nothing
        }
        anchor?.get()?.let { render(it, ime, connection, true) }
        setBusy(false, "Inserted $link \u2014 Undo available")
    }

    // ---- 17 photo / screenshot to text ----
    private fun startScan(view: View, ime: LatinIME) {
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        if (offlineBlock()) return
        endpointOrNull(view) ?: return
        val i = android.content.Intent(view.context, ThothOcrActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        try { scanAutoShown = false; ThothOcr.clear(); view.context.startActivity(i); dismiss() } catch (_: Exception) { setBusy(false, "Could not open the picture picker") }
    }

    /** The OCR activity finished: show the text above the keyboard once it is back on screen. */
    fun onScanReady() { scanAutoShown = false; main.postDelayed({ if (showPendingScan()) scanAutoShown = true }, 900) }

    /** Shows the waiting scan in the preview bar (Insert / Copy / Send to Hermes / Dismiss). [force] = from the Last scan chip. */
    private fun showPendingScan(force: Boolean = false): Boolean {
        val s = ThothOcr.peek() ?: return false
        val view = anchor?.get() ?: return false
        val ime = lastIme?.get() ?: return false
        val conn = lastConn?.get() ?: return false
        if (!view.isAttachedToWindow || !ime.isInputViewShown) return false
        if (isBlocked(ime)) return false
        val text = s.text
        showTextBar(view, "Text from the picture", text, listOf(
            "Insert" to { dismissBar(); insertPlain(ime, conn, text); ThothOcr.clear() },
            "Copy" to { copyText(view, text) },
            "Send to Hermes" to { toastTask(view, "Sending\u2026") { ep, tk -> HermesMac.send(ep, tk, HermesMac.Target.HERMES, text) } },
            "Dismiss" to { dismissBar(); ThothOcr.clear() }))
        return true
    }

    private fun copyText(view: View, text: String) {
        (view.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(android.content.ClipData.newPlainText("Thoth", text))
        android.widget.Toast.makeText(view.context, "Copied", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Result bar above the keys: a small title, the text (max 8 lines) and buttons in rows of three. Memory only. */
    private fun showTextBar(view: View, title: String, text: String, buttons: List<Pair<String, () -> Unit>>) {
        val col = LinearLayout(view.context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(view.context).apply { this.text = title; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f })
        col.addView(TextView(view.context).apply {
            this.text = text; setTextColor(Color.WHITE); textSize = 15f
            maxLines = 8; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(view, 4), 0, 0)
        })
        buttons.chunked(3).forEachIndexed { i, row ->
            val r = barButtons(view, *row.toTypedArray())
            // only the very first button is the highlighted main action; the first button of a second row is a plain one
            if (i > 0) (r.getChildAt(0).background as? GradientDrawable)?.setColor(0xFF455A64.toInt())
            col.addView(r)
        }
        showBar(view, col)
    }

    // ---- 18 voice note to text ----
    private fun voiceNote(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (ThothVoiceNote.isActive) { if (ThothVoiceNote.isRecording) ThothVoiceNote.stop(); return }
        if (busy) return
        if (isBlocked(ime)) { setBusy(false, blockedMsg(ime)); return }
        if (offlineBlock()) return
        val (ep, tk) = endpointOrNull(view) ?: return
        if (android.os.Build.VERSION.SDK_INT >= 23 && ime.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            ThothVoice.openPermissionScreen(ime); setBusy(false, "Allow the microphone, then tap Voice note again"); return
        }
        ThothVoice.cancel() // the dictation mic and a voice note never run together
        dismissBar(); pending = null
        val l = object : ThothVoiceNote.Listener {
            override fun onTick() { if (popup != null && page == Page.VNOTE) render(view, ime, connection, true) }
            override fun onStopped() { if (popup != null) { statusText = "Turning speech into text\u2026"; render(view, ime, connection, true) } }
            override fun onDone(done: ThothNoteSession.Done) {
                if (popup != null) { page = Page.VAULT; statusText = ""; render(view, ime, connection, true) }
                val t = done.text
                if (t.isBlank()) { setBusy(false, "No speech heard \u2014 nothing saved"); return }
                showTextBar(view, "Voice note" + if (done.incomplete) " (part of it could not be read)" else "", t, listOf(
                    "Save note" to { dismissBar(); toastTask(view, "Saving\u2026") { e, k -> HermesMac.capture(e, k, t, listOf("voice")) } },
                    "Insert" to { dismissBar(); insertPlain(ime, connection, t) },
                    "Copy" to { copyText(view, t) },
                    "To Hermes" to { dismissBar(); toastTask(view, "Sending\u2026") { e, k -> HermesMac.send(e, k, HermesMac.Target.HERMES, t) } },
                    "Dismiss" to { dismissBar(); setBusy(false, "Voice note discarded") }))
            }
            override fun onFailed(message: String) {
                if (popup != null) { page = Page.VAULT; render(view, ime, connection, true) }
                setBusy(false, message)
            }
        }
        if (!ThothVoiceNote.start(ime, ep, tk, l)) { setBusy(false, "Microphone problem \u2014 try again"); return }
        page = Page.VNOTE; armed = null
        statusText = "Recording \u2014 tap Stop when done (max 3 min, nothing is kept)"
        render(view, ime, connection, true); scrollRef?.scrollTo(0, 0)
    }

    // ================================================================================================================
    // Idea System Phase 4: Obsidian helper row, templates, pin note to home.
    // Everything edits the focused note through its InputConnection, on a tap. Nothing is read from or written to the vault.
    // ================================================================================================================

    private var obsClosed = false // the user closed the Obsidian row in this field

    /** Shows the Obsidian row by itself when the focused app is md.obsidian (switch in the Thoth Obsidian page, default on). */
    private fun obsAutoOpen(ime: LatinIME, tries: Int = 0) {
        val pkg = try { ime.currentInputEditorInfo?.packageName } catch (_: Exception) { null }
        if (!ThothObsidianEdit.isObsidian(pkg) || !ThothAppRows.isActive(AppRowProfiles.Profile.OBSIDIAN)) return // App rows: master switch + Obsidian switch + privacy gates decide
        main.postDelayed({
            val conn = lastConn?.get() ?: return@postDelayed
            val v = anchor?.get()
            if (obsClosed || popup != null) return@postDelayed
            if (v == null || v.width == 0 || !ime.isInputViewShown) { if (tries < 6) obsAutoOpen(ime, tries + 1); return@postDelayed }
            if (ThothLockGuard.locked(ime) || isBlocked(ime)) return@postDelayed
            open(ime, conn, Page.OBSIDIAN, autoMode = false)
        }, if (tries == 0) 450L else 300L)
    }

    /** The row's status text sits at the far right of the chips, so every message is also a toast. */
    private fun obsStatus(msg: String) {
        statusText = msg; status?.text = msg
        anchor?.get()?.context?.let { android.widget.Toast.makeText(it, msg, if (msg.length > 60) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show() }
    }

    /** Next blank when the field gives no extracted text: look at the text after the cursor and select the stop with arrow keys. */
    private fun relNextBlank(view: View, ime: LatinIME, connection: RichInputConnection, enabled: Boolean, ic: android.view.inputmethod.InputConnection) {
        val hadSel = !ic.getSelectedText(0).isNullOrEmpty()
        val after = ic.getTextAfterCursor(3000, 0)?.toString()
        if (after == null) { setBusy(false, "This field can't tap through blanks"); return }
        val blank = HermesSnippets.nextBlank(after, 0)
        val lit = prefilled.firstOrNull()?.let { v -> after.indexOf(v).takeIf { it >= 0 }?.let { it until it + v.length } }
        if (lit == null && prefilled.isNotEmpty()) prefilled.removeFirst()
        val useLit = lit != null && (blank == null || lit.first < blank.first)
        val hit = if (useLit) lit else blank
        if (hit == null) {
            prefilled.clear(); page = home; render(view, ime, connection, enabled); setBusy(false, "All blanks filled"); return
        }
        ThothObsidian.selectAhead(ic, hit.first, hit.last + 1 - hit.first, hadSel)
        val label = if (useLit) { prefilled.removeFirst(); "today's value (type to change)" } else ThothSnippetText.blankLabel(after.substring(hit.first, hit.last + 1))
        statusText = "Fill in: $label"; status?.text = statusText
    }

    /** Inserts a template at the cursor (a fresh line first when the line has text), then selects the first blank. Only on a tap. */
    private fun insertTemplate(view: View, ime: LatinIME, connection: RichInputConnection, t: ThothTemplates.Template, enabled: Boolean) {
        if (isBlocked(ime)) { obsStatus(blockedMsg(ime)); return }
        val ic = ime.currentInputConnection ?: return
        connection.finishComposingText()
        val now = java.util.Calendar.getInstance()
        val (body, filled) = ThothSnippetText.prefill(t.body, ThothSmartDates.format(now, ThothTemplatesGlue.ISO_DATE),
            java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(now.time))
        prefilled.clear(); prefilled.addAll(filled)
        val ctx = ThothObsidian.readCtx(ic)
        val lead = if (ctx != null && ctx.head.isNotBlank()) "\n" else ""
        ic.finishComposingText()
        ic.commitText(lead + body, 0) // cursor stays BEFORE the new text, so every blank is ahead of it
        if (ThothTemplates.stops(body) > 0 || filled.isNotEmpty()) {
            page = Page.BLANKS
            statusText = "Type the answer, then tap Next blank"
            render(view, ime, connection, enabled)
            nextBlank(view, ime, connection, enabled)
        } else { page = home; render(view, ime, connection, enabled); obsStatus("Inserted \u201C${t.name}\u201D") }
    }

    private fun openTemplatesScreen(view: View) {
        dismiss()
        view.context.startActivity(android.content.Intent(view.context, ThothObsidianActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * "Save selection as template": the selected text is turned into a template with proposed blanks, shown in a preview first.
     * The Mac model proposes (checked: it may only swap spans for blanks, never reword); offline or on a bad answer the local
     * rules propose. Nothing is saved until Amit taps Save; Edit opens the app screen to rename and change the blanks.
     */
    private fun startSaveTemplate(view: View, ime: LatinIME, connection: RichInputConnection) {
        if (busy) return
        if (isBlocked(ime)) { obsStatus(blockedMsg(ime)); return }
        connection.finishComposingText()
        val sel = connection.getSelectedText(0)?.toString()?.replace("\r\n", "\n")
        if (sel.isNullOrBlank()) { obsStatus("Select the text first, then tap Save as template"); return }
        val text = sel.take(3000)
        val rules = ThothTemplates.proposeByRules(text)
        val ctx = view.context.applicationContext
        val endpoint = HermesSettings.endpoint(ctx); val token = HermesSettings.token(ctx)
        val modelOk = !ThothPrivacy.isOffline() && endpoint.isNotBlank() && !token.isNullOrBlank() &&
            '<' !in text && '>' !in text && "%%" !in text // the Mac strips angle brackets and %% blocks, so those texts use the local rules
        if (!modelOk) { showTemplatePreview(view, ime, connection, text, rules, rules, "Local suggestion"); return }
        dismissBar(); pending = null
        val c = HermesCall(); call = c; busy = true
        statusText = "Finding the blanks\u2026"
        render(view, ime, connection, true)
        Thread {
            val res = try { Result.success(HermesClient.rewrite(endpoint, token!!, text, ModeRef.Builtin(HermesMode.TEMPLATE_BLANKS), c)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (c !== call || c.cancelled) return@post
                busy = false; call = null
                val raw = res.getOrNull()?.let { ThothTemplates.cleanProposal(it) }
                val good = raw != null && ThothTemplates.verifyProposal(text, raw)
                redraw?.invoke()
                showTemplatePreview(view, ime, connection, text, if (good) raw!! else rules, rules,
                    if (good) "Suggested by the Mac model" else if (raw == null) "Mac not reachable: local suggestion" else "Model changed the text: local suggestion")
            }
        }.start()
    }

    private fun showTemplatePreview(view: View, ime: LatinIME, connection: RichInputConnection, original: String, proposal: String, rules: String, source: String) {
        val name = ThothTemplates.suggestName(original)
        val blanks = ThothTemplates.stops(proposal)
        val buttons = ArrayList<Pair<String, () -> Unit>>()
        buttons += "Save" to {
            dismissBar()
            val saved = ThothTemplatesGlue.store(view.context).add(name, proposal)
            obsStatus(if (saved != null) "Saved template \u201C${saved.name}\u201D" else "Could not save (40 templates max, or the phone's secure storage is unavailable)")
            if (saved != null) android.widget.Toast.makeText(view.context, "Saved \u201C${saved.name}\u201D \u2014 rename or edit it in Thoth Keyboard > Templates", android.widget.Toast.LENGTH_LONG).show()
        }
        buttons += "Edit in app" to {
            dismissBar(); ThothTemplatesGlue.draft = ThothTemplatesGlue.Draft(name, proposal); openTemplatesScreen(view)
        }
        buttons += "Cancel" to { dismissBar(); obsStatus("Nothing saved") }
        if (rules != proposal && ThothTemplates.stops(rules) > 0) buttons += "Use simple blanks" to { dismissBar(); showTemplatePreview(view, ime, connection, original, rules, rules, "Local suggestion") }
        if (proposal != original) buttons += "No blanks" to { dismissBar(); showTemplatePreview(view, ime, connection, original, original, rules, "Plain copy (no blanks)") }
        showTextBar(view, "Save as template \u201C$name\u201D \u2014 $blanks blank${if (blanks == 1) "" else "s"} \u2014 $source", proposal, buttons)
    }

    // ---------------- pin this note to home ----------------

    /** Pin button: asks ARK Hermes (the home launcher) to pin the note that is open in Obsidian. Only on tap; never touches the vault. */
    private fun pinNote(view: View, ime: LatinIME) {
        val ctx = view.context
        val clip = clipboardText(ctx) // read only because the button was tapped
        val link = if (ThothPinNote.looksLikeLink(clip)) clip else null
        val ref = ThothPinNote.parseOpenUrl(link)
        // The note that is open right now is the default. A copied link can be old (an earlier Copy Obsidian URL), so it is
        // only an extra, clearly named choice, never picked silently.
        val buttons = mutableListOf<Pair<String, () -> Unit>>(
            "Pin as icon" to { dismissBar(); launchPin(view, true, null) },
            "Pin as text" to { dismissBar(); launchPin(view, false, null) })
        if (ref != null) buttons += "Copied: ${ref.title.take(18)}" to { dismissBar(); launchPin(view, true, link) }
        buttons += "Cancel" to { dismissBar(); obsStatus("Nothing pinned") }
        showTextBar(view, "Pin this note to the home screen",
            "Pins the note that is open in Obsidian right now. Tapping it on the home screen opens that note." +
                (if (ref != null) " A link you copied (${ref.title}) is offered too." else ""), buttons)
    }

    private fun launchPin(view: View, asIcon: Boolean, link: String?) {
        val ctx = view.context
        val i = android.content.Intent(ThothPinNote.ARK_ACTION).setPackage(ThothPinNote.ARK_PACKAGE)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(ThothPinNote.EXTRA_PRESELECT_OPEN, link == null)
            .putExtra(ThothPinNote.EXTRA_ICON, asIcon)
        if (link != null) i.putExtra(ThothPinNote.EXTRA_SHARED_TEXT, link)
        try { ctx.startActivity(i); obsStatus("Pin screen opened") }
        catch (_: Exception) { pinFallback(view, link) }
    }

    /** ARK Hermes missing: a standard Android pinned shortcut (default icon, label = note title) that opens the note. Needs the copied link. */
    private fun pinFallback(view: View, link: String?) {
        val ref = ThothPinNote.parseOpenUrl(link)
        if (ref == null) { obsStatus("ARK Hermes is not here. In Obsidian: note menu > Copy Obsidian URL, then tap Pin again"); return }
        val ctx = view.context
        val sm = ctx.getSystemService(android.content.pm.ShortcutManager::class.java)
        if (sm == null || !sm.isRequestPinShortcutSupported) { obsStatus("This launcher can't pin shortcuts"); return }
        val info = android.content.pm.ShortcutInfo.Builder(ctx, ThothPinNote.shortcutId(ref))
            .setShortLabel(ThothPinNote.label(ref).take(24)).setLongLabel(ThothPinNote.label(ref))
            .setIcon(android.graphics.drawable.Icon.createWithResource(ctx, ctx.applicationInfo.icon))
            .setIntent(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(ThothPinNote.openUri(ref.vault, ref.file))))
            .build()
        obsStatus(if (sm.requestPinShortcut(info, null)) "Confirm the pin on the home screen" else "The launcher refused the pin")
    }

    // ================================================================================================================
    // App rows (12-02): the buttons of the thin row (AppRowView / AppRowProfiles). Every button starts an EXISTING feature
    // exactly like its own chip (same gates, same preview bars). Buttons act only on SELECTED or COPIED text (the clipboard is
    // read only because the user tapped a button that says so); nothing reads a whole chat and nothing is sent without a tap.
    // ================================================================================================================

    /** The Obsidian chip on the app row: brings the Phase 4 chips back after the user closed them in this field. */
    fun reopenObsidianRow() {
        val ime = lastIme?.get() ?: return; val conn = lastConn?.get() ?: return
        if (isBlocked(ime) || ThothLockGuard.locked(ime)) return
        obsClosed = false
        open(ime, conn, Page.OBSIDIAN, autoMode = false)
    }

    private fun rowToast(view: View, msg: String) { // also shown in the row itself: Android may have toasts switched off for this app
        android.widget.Toast.makeText(view.context, msg, android.widget.Toast.LENGTH_SHORT).show(); ThothAppRows.flash(msg)
    }

    /** The confirm row for a side-effect row button; the action runs only on its second tap. Text is taken now, so a changed selection can not swap it. */
    private fun rowConfirm(btn: AppRowProfiles.Btn, view: View, ime: LatinIME, conn: RichInputConnection, sel: String?, clip: () -> String?) {
        when (btn) {
            B.SEND_MAC -> confirmRow(ime, conn, "Send to Mac", "Sends your selected text (else the copied text) to the Mac. Tap Send to Mac to confirm.") {
                sendClipToMac(view, ime, conn) }
            B.BUY -> { val t = sel ?: clip() ?: return
                confirmRow(ime, conn, "Save buy note", "Saves your selected (else copied) text as a #buy note. Tap Save buy note to confirm.") {
                    toastTask(view, "Saving\u2026") { ep, tk -> HermesMac.capture(ep, tk, t, listOf("buy")) } } }
            B.TO_TASK -> { val t = ThothMyApps.pick(sel, clip()) ?: return // same GGGP route and wording as My apps > GGGP task
                val (title, line) = ThothMyApps.confirm(ThothMyApps.Dest.GGGP)
                confirmRow(ime, conn, title, line) {
                    if (isBlocked(ime)) { rowToast(view, blockedMsg(ime)); return@confirmRow }
                    if (ThothLockGuard.locked(ime)) { rowToast(view, ThothLockGuard.MESSAGE); return@confirmRow }
                    toastTask(view, "Sending\u2026") { ep, tk -> HermesMac.appsSend(ep, tk, ThothMyApps.gggpBody(t)); ThothMyApps.doneMessage(ThothMyApps.Dest.GGGP) } } }
            B.IDEA -> { val t = sel?.let { ThothObsidianIdea.clean(it) }
                confirmRow(ime, conn, "Save as idea", "Opens a new idea note in Obsidian with your selected text. Tap Save as idea to confirm.") {
                    ThothNewIdeaActivity.start(ime, t) } }
            else -> {}
        }
    }

    // ---------------- My apps (M1) ----------------
    private var myText: String? = null // memory only; cleared on Cancel / dismiss / field change

    /** The 'My apps' chip on every app row. Same gates as every row button; the clipboard is read only now, on this tap. */
    fun myAppsFromRow() {
        val ime = lastIme?.get() ?: return; val conn = lastConn?.get() ?: return; val view = anchor?.get() ?: return
        if (isBlocked(ime)) { rowToast(view, blockedMsg(ime)); return }
        if (ThothLockGuard.locked(ime)) { rowToast(view, ThothLockGuard.MESSAGE); return }
        startMyApps(view, ime, conn, conn.getSelectedText(0)?.toString())
    }

    private fun startMyApps(view: View, ime: LatinIME, conn: RichInputConnection, selected: String?) {
        if (isBlocked(ime)) { rowToast(view, blockedMsg(ime)); return }
        if (ThothLockGuard.locked(ime)) { rowToast(view, ThothLockGuard.MESSAGE); return }
        conn.finishComposingText()
        val text = ThothMyApps.pick(selected, clipboardText(view.context)) ?: run { rowToast(view, "Select or copy the text first"); return }
        openFresh(ime, conn, Page.MYAPPS)
        if (popup != null) myText = text // set after openFresh: opening clears the old text
        if (popup != null) anchor?.get()?.let { render(it, ime, conn, true) }
    }

    /** A destination was picked: nothing is sent yet, the confirm row (Cancel / Send) comes first. */
    private fun myAppsPick(view: View, ime: LatinIME, conn: RichInputConnection, d: ThothMyApps.Dest) {
        val text = myText ?: return
        val (title, line) = ThothMyApps.confirm(d)
        confirmRow(ime, conn, title, line) { myAppsRun(view, ime, conn, d, text) }
    }

    /** The confirm tap. Gates are checked again here: password / banking field, locked phone, kill switch. */
    private fun myAppsRun(view: View, ime: LatinIME, conn: RichInputConnection, d: ThothMyApps.Dest, text: String) {
        myText = null
        if (isBlocked(ime)) { rowToast(view, blockedMsg(ime)); return }
        if (ThothLockGuard.locked(ime)) { rowToast(view, ThothLockGuard.MESSAGE); return }
        val ctx = view.context.applicationContext
        when (d) {
            ThothMyApps.Dest.ASTRAL, ThothMyApps.Dest.CHITRAGUPT -> {
                val (pkg, url) = if (d == ThothMyApps.Dest.ASTRAL) ThothApps.ASTRAL to ThothMyApps.astralUrl(text)
                                 else ThothApps.CHITRAGUPT to (ThothMyApps.chitraguptUrl(text) ?: run { rowToast(view, "No link in the text"); return })
                val gate = try { ThothPrivacy.begin(ThothPrivacy.Feature.SEND) } catch (e: HermesException) { rowToast(view, e.message ?: ThothPrivacy.OFFLINE_MESSAGE); return }
                val err = try { ThothAppsGlue.openUrlIn(ctx, pkg, url, d.label) } finally { gate.end() } // the page loads from your Mac, so it counts as a send and obeys the kill switch
                dismiss(); if (err != null) rowToast(view, err)
            }
            ThothMyApps.Dest.IDEA -> { dismiss(); ThothNewIdeaActivity.start(ime, ThothObsidianIdea.clean(text)) }
            ThothMyApps.Dest.DIARY -> {
                val l = ThothDiary.log(ctx, listOf(ThothDiary.entry("note", ThothMyApps.diaryText(text), null, "kb")))
                dismiss(); rowToast(view, if (l == null) "Nothing to log" else ThothMyApps.doneMessage(d)) // offline: it is saved and waits, same as every diary entry
            }
            ThothMyApps.Dest.GGGP -> toastTask(view, "Sending\u2026") { ep, tk -> HermesMac.appsSend(ep, tk, ThothMyApps.gggpBody(text)); ThothMyApps.doneMessage(d) }
            ThothMyApps.Dest.LEAD -> {
                val lead = ThothMyApps.lead(text) ?: run { rowToast(view, "A lead needs a name or @handle"); return }
                toastTask(view, "Sending\u2026") { ep, tk -> HermesMac.appsSend(ep, tk, ThothMyApps.leadBody(lead)); ThothMyApps.doneMessage(d) }
            }
        }
    }

    fun runAppRow(btn0: AppRowProfiles.Btn, snippetFolderHint: String? = null) {
        // W1: "+ Task" and "-> Idea" are the same actions as the existing Task / Idea buttons (same confirm rules), just labelled for the web-app rows
        val btn = when (btn0) { B.NEW_TASK -> B.TO_TASK; B.TO_IDEA -> B.IDEA; else -> btn0 }
        val ime = lastIme?.get() ?: return; val conn = lastConn?.get() ?: return; val view = anchor?.get() ?: return
        if (isBlocked(ime)) { rowToast(view, blockedMsg(ime)); return }          // privacy gates are re-checked on every tap
        if (ThothLockGuard.locked(ime)) { rowToast(view, ThothLockGuard.MESSAGE); return }
        conn.finishComposingText()
        val sel = conn.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }?.take(MAX_CHARS)
        // text-reading buttons: need a selection (or, for the message readers, the copied text); never the whole field
        val needSel = btn in setOf(B.EN_ES, B.ES_EN, B.EN_ZH, B.EMAIL, B.TONE, B.ES_EN_AUTO, B.SEARCH_ASTRAL)
        val needSelOrClip = btn in setOf(B.REPLY_SAME, B.SUMMARIZE, B.ASK_AI, B.BUY, B.SEND_MAC, B.REMIND, B.FOLLOWUP, B.TODO_LIST, B.TO_TASK, B.EXPLAIN)
        if (needSel && sel == null) { rowToast(view, "Select the text first"); return }
        val clip by lazy { clipboardText(view.context)?.take(MAX_CHARS) }
        if (needSelOrClip && sel == null && clip == null) { rowToast(view, "Select or copy the text first"); return }
        // Side-effect buttons (send / write a note) never fire on the first tap: same "Send?" confirm row as the Command layer (AppRowProfiles.needsConfirm, tested)
        if (AppRowProfiles.needsConfirm(btn, sel != null)) { rowConfirm(btn, view, ime, conn, sel, clip = { clip }); return }
        fun ai(mode: HermesMode) { openFresh(ime, conn, Page.COPIED); if (popup != null) run(view, ime, conn, ModeRef.Builtin(mode)) }
        when (btn) {
            B.REPLY_SAME -> ai(HermesMode.REPLY_SAME)
            B.EN_ES -> ai(HermesMode.TRANSLATE_ES)     // the same translate-to-Spanish preview the per-app Spanish mode opens
            B.ES_EN -> ai(HermesMode.TRANSLATE_EN)
            B.EN_ZH -> ai(HermesMode.TRANSLATE_ZH)
            B.SUMMARIZE -> ai(HermesMode.SUMMARIZE)
            B.ASK_AI -> ai(HermesMode.ASK)
            B.EMAIL -> ai(HermesMode.EMAIL)
            B.FOLLOWUP -> ai(HermesMode.FOLLOWUP)       // R1 Call Notes: preview first, nothing is sent
            B.TODO_LIST -> ai(HermesMode.TODO_LIST)     // R1 Call Notes: preview first
            B.TO_TASK -> rowConfirm(btn, view, ime, conn, sel, clip = { clip }) // never reached (needsConfirm above); kept so no path can send without the confirm row
            B.TONE -> ai(HermesMode.TONE)              // opens the formal-to-casual slider; nothing is sent until Apply
            B.SNIPPET -> { snippetFolder = snippetFolderHint; open(ime, conn, Page.SNIPPETS) }
            B.SIGNATURE -> {
                val s = HermesSnippets.list(view.context).firstOrNull { it.name.contains("signature", ignoreCase = true) }
                if (s != null) { openFresh(ime, conn, Page.SNIPPETS); if (popup != null) insertSnippet(view, ime, conn, s, true) }
                else { snippetFolder = "Signature"; open(ime, conn, Page.SNIPPETS) }
            }
            B.VOICE -> { openFresh(ime, conn, Page.VAULT); if (popup != null) voiceNote(view, ime, conn) }
            B.IDEA -> ThothNewIdeaActivity.start(ime, sel?.let { ThothObsidianIdea.clean(it) }) // selected text goes in; no selection = an empty new note
            B.SEND_MAC, B.BUY -> rowConfirm(btn, view, ime, conn, sel, clip = { clip }) // never reached (needsConfirm above); kept so no path can send without the confirm row
            B.REMIND -> { openFresh(ime, conn, Page.COPIED); if (popup != null) remindParse(view, ime, conn) }
            B.PASTE -> { val t = clip ?: run { rowToast(view, "Nothing copied"); return }; conn.commitText(t, 1) }
            B.PASTE_GO -> {
                val t = clip ?: run { rowToast(view, "Nothing copied"); return }
                conn.commitText(t, 1)
                val a = (ime.currentInputEditorInfo?.imeOptions ?: 0) and android.view.inputmethod.EditorInfo.IME_MASK_ACTION
                // Go / Search only: never a Send action
                if (a == android.view.inputmethod.EditorInfo.IME_ACTION_GO || a == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) ime.currentInputConnection?.performEditorAction(a)
                else rowToast(view, "Pasted (this field has no Go key)")
            }
            // ---- W1: web-app rows. Each reuses an existing feature; the ones that send or write still go through the confirm row above. ----
            B.NEW_TASK, B.TO_IDEA -> {} // mapped to TO_TASK / IDEA at the top of this function
            B.SEARCH_ASTRAL -> { // opens Astral's Library with the selected text as the search (read-only; page loads from the Mac, so the kill switch applies)
                val place = ThothApps.place("go_library_astral") ?: return
                val gate = try { ThothPrivacy.begin(ThothPrivacy.Feature.SEND) } catch (e: HermesException) { rowToast(view, e.message ?: ThothPrivacy.OFFLINE_MESSAGE); return }
                val err = try { ThothAppsGlue.open(view.context.applicationContext, place, sel) } finally { gate.end() }
                if (err != null) rowToast(view, err)
            }
            B.BRAND_NAMES, B.OUTREACH, B.CREATOR_BRIEF -> { snippetFolder = btn.folder; open(ime, conn, Page.SNIPPETS) } // a folder that does not exist shows All
            B.AI_STAR -> open(ime, conn, Page.MAIN)
            B.TODAY -> conn.commitText(HermesTools.dateStamp(), 1)
            B.DATE_TIME -> conn.commitText(HermesTools.dateTimeStamp(), 1)
            B.DIARY -> { dismiss(); lastIme = WeakReference(ime); lastConn = WeakReference(conn); ThothDiaryUi.toggle(ime, conn, view)?.let { rowToast(view, it) } }
            B.ES_EN_AUTO -> { // English goes to Spanish, anything else to English (same guess as select-to-translate); always previewed
                val text = sel ?: return
                ai(if (ThothTranslate.defaultDirection(text, false) == ThothTranslate.Direction.TO_SPANISH) HermesMode.TRANSLATE_ES else HermesMode.TRANSLATE_EN)
            }
            B.EXPLAIN -> ai(HermesMode.EXPLAIN)
            B.TO_OBSIDIAN -> openFresh(ime, conn, Page.CAPTURE) // the capture chips; nothing is saved until the 'Save to inbox' tap
            B.COPY -> { val t = sel ?: run { rowToast(view, "Select the text first"); return }; copyText(view, t) }
            B.COPY_URL -> { // the address bar: select all of THIS field, copy it
                val ic = ime.currentInputConnection ?: return
                ic.performContextMenuAction(android.R.id.selectAll)
                val t = conn.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() }
                if (t == null) rowToast(view, "No address to copy") else copyText(view, t)
            }
        }
    }
}
