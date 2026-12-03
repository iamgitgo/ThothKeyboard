// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputConnection
import java.lang.ref.WeakReference

/**
 * Diary D3 (spec layout 1A): the chip rows that the strip's Diary icon opens. Own popup over the icon strip, growing UP for
 * the three chip rows (row 1 ranked chips, row 2 mood + belly, row 3 Say it / Type it); every other state (Type it, listening,
 * confirm) is ONE row over the strip so the text field stays visible. Nothing is logged without a tap; no text is read except
 * the field when the owner taps "Log it" (Type it). Tap a chip = logs with the current time (sealed queue first, sync later),
 * one Undo bar for 8 s; hold a chip = Pin / Hide / Always show / quantity stepper + "why here".
 * Gates (locked phone, password / banking field, master switch) are re-checked on every open and every tap.
 */
object ThothDiaryUi {
    private enum class Mode { CHIPS, PANEL, TYPE, VOICE, CONFIRM, FEEL }

    private val main = Handler(Looper.getMainLooper())
    private var ime: LatinIME? = null
    private var conn: WeakReference<RichInputConnection>? = null
    private var anchor: WeakReference<View>? = null
    private var popup: PopupWindow? = null
    private var bar: PopupWindow? = null
    private var barTimer: Runnable? = null
    private var mode = Mode.CHIPS
    private var panelName = ""
    private var panelQty = 1
    private var doneOpen = false
    private val justLogged = HashMap<String, Int>()      // item -> minute: shows "check + time" on its chip for this session
    private var lastLogged: ThothDiary.Logged? = null
    private var status = ""
    private var voiceManual = false
    private var voiceText = ""
    private var confirmText = ""
    private var confirmAction: (() -> Unit)? = null
    private var pullNote = ""

    val isOpen get() = popup != null

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()
    private const val ROW_DP = 40

    // ---------------------------------------------------------------- doors
    /** Strip icon tap: opens the chip rows, or closes them when they are already open. Returns a message when the gate refuses. */
    fun toggle(ime: LatinIME, conn: RichInputConnection, view: View): String? {
        if (isOpen) { close(); return null }
        gate(ime)?.let { return it }
        this.ime = ime; this.conn = WeakReference(conn); anchor = WeakReference(view)
        mode = Mode.CHIPS; doneOpen = false; status = ""; pullNote = ""; justLogged.clear()
        render()
        val ctx = view.context
        ThothDiary.pullAsync(ctx) { ok -> main.post {
            if (!isOpen) return@post
            pullNote = if (ok) "" else if (ThothPrivacy.isOffline()) "Offline mode \u2014 using the copy on this phone" else "Mac not reachable \u2014 using the copy on this phone"
            if (mode == Mode.CHIPS) render()
        } }
        return null
    }

    fun close() {
        ThothDiaryVoice.cancel()
        dismissBar()
        popup?.dismiss(); popup = null; holder = null
        confirmAction = null
    }

    /** The reason the diary may not open or log right now, or null when everything is fine. */
    private fun gate(ime: LatinIME): String? {
        ThothPrivacy.attach(ime)
        val g = ThothDiaryLogic.gate(ThothLockGuard.locked(ime), HermesController.isBlocked(ime), ThothDiary.switchOn())
        return ThothDiaryLogic.gateMessage(g, HermesController.blockReason(ime) ?: HermesErrors.BLOCKED)
    }

    private fun ctx(): Context? = anchor?.get()?.context ?: ime
    private fun toast(msg: String) { ctx()?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() } }

    /** Re-check before acting on a tap: a phone that locked meanwhile closes everything. */
    private fun stillAllowed(): Boolean {
        val i = ime ?: return false
        gate(i)?.let { toast(it); close(); return false }
        return true
    }

    // ---------------------------------------------------------------- logging
    private fun log(entries: List<ThothDiaryLogic.Entry>, shown: List<String> = entries.map { it.text }) {
        val c = ctx() ?: return
        if (!stillAllowed()) return
        val l = ThothDiary.log(c, entries, shown) ?: run { toast("Nothing to log"); return }
        lastLogged = l
        entries.forEach { if (it.kind != "mood" && it.kind != "body") justLogged[it.text] = ThothDiaryCache.minuteOf(it.time) }
        showUndo(ThothDiaryLogic.loggedLine(shown, l.minute), l)
        if (mode == Mode.CHIPS) render()
        main.postDelayed({ if (isOpen && mode == Mode.CHIPS) render() }, 1_800) // the sync line settles
    }

    private fun logItem(it: ThothDiaryRank.Item, qty: Double?) {
        val v = ThothDiary.view(ctx() ?: return)
        log(listOf(ThothDiary.entry(it.kind, it.name, qty ?: ThothDiary.qtyFor(v, it), "kb", v.now)))
    }

    private fun logNames(names: List<String>, v: ThothDiary.View) {
        val es = names.mapNotNull { n -> val (name, q) = ThothDiaryLogic.splitQty(n); v.items.firstOrNull { it.name == name }?.let { it2 -> ThothDiary.entry(it2.kind, it2.name, q ?: ThothDiary.qtyFor(v, it2), "kb", v.now) } }
        if (es.isEmpty()) { toast("Those items are not in your list"); return }
        log(es)
    }

    // ---------------------------------------------------------------- Undo bar (one at a time, 8 s)
    private fun showUndo(text: String, l: ThothDiary.Logged) {
        val a = anchor?.get() ?: return
        dismissBar()
        val row = LinearLayout(a.context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF1C2B33.toInt()); setPadding(dp(a, 10), dp(a, 6), dp(a, 8), dp(a, 6))
            addView(TextView(a.context).apply { this.text = text; setTextColor(Color.WHITE); textSize = 14f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(chip(a, "Undo", 0xFF1565C0.toInt()).also { c -> c.setOnClickListener { undo(l) } })
        }
        val h = dp(a, 46)
        val loc = IntArray(2); a.getLocationInWindow(loc)
        val topOfRows = if (popup != null) loc[1] + a.height - popupHeight(a) else loc[1]
        val pw = PopupWindow(row, a.width, h, false).apply { isClippingEnabled = false }
        pw.showAtLocation(a.rootView, Gravity.NO_GRAVITY, loc[0], topOfRows - h)
        bar = pw
        val t = Runnable { dismissBar() }
        barTimer = t; main.postDelayed(t, ThothDiaryLogic.UNDO_MS)
    }

    private fun undo(l: ThothDiary.Logged) {
        val c = ctx() ?: return
        ThothDiary.undo(c, l.ids)
        lastLogged = null
        dismissBar()
        toast("Undone")
        if (mode == Mode.CHIPS && isOpen) { l.names.forEach { justLogged.remove(it) }; render() }
    }

    private fun dismissBar() {
        barTimer?.let { main.removeCallbacks(it) }; barTimer = null
        bar?.dismiss(); bar = null
    }

    // ---------------------------------------------------------------- hold menu items (ThothHold.DIARY_*)
    /** Called by HermesController.holdSelect. Returns a message when nothing could be done (toast). */
    fun holdSelect(ime: LatinIME, conn: RichInputConnection, view: View, id: String): String? {
        gate(ime)?.let { return it }
        this.ime = ime; this.conn = WeakReference(conn); anchor = WeakReference(view)
        val c = view.context
        val v = ThothDiary.view(c)
        when (id) {
            ThothHold.DIARY_MEDS -> {
                val slot = ThothDiaryRank.medSlot(v.now.minute)
                val meds = ThothDiaryLogic.medsForSlot(v.items, slot, v.loggedToday)
                if (meds.isEmpty()) return "No ${slot.lowercase()} meds left to log in your items list"
                ask("Took my ${slot.lowercase()} meds: ${meds.joinToString(", ") { it.name }}?", "Log ${meds.size}") {
                    log(meds.map { ThothDiary.entry(it.kind, it.name, null, "kb", ThothDiary.now()) })
                }
            }
            ThothHold.DIARY_SAME -> {
                val slot = v.slot ?: return "No meal slot right now"
                if (v.same.isEmpty()) return "Nothing to repeat for ${slot.lowercase()} \u2014 no earlier meal logged there"
                open(Mode.CHIPS) // the rows give the Undo bar a place to sit
                log(v.same.mapNotNull { n -> v.items.firstOrNull { it.name == n }?.let { ThothDiary.entry(it.kind, it.name, ThothDiary.qtyFor(v, it), "kb", v.now) } })
            }
            ThothHold.DIARY_FEELING -> open(Mode.FEEL)
            ThothHold.DIARY_OPEN -> return openMauj(c)
        }
        return null
    }

    private fun openMauj(c: Context): String? {
        val host = ThothPrivacy.hostOf(HermesSettings.endpoint(c))
        if (host == ThothPrivacy.NOT_SET) return "Set endpoint + token in the Thoth Keyboard app first"
        return try {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://$host:5173/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
        } catch (_: Exception) { "No browser found" }
    }

    private fun open(m: Mode) { mode = m; if (!isOpen) { doneOpen = false; status = "" }; render() }

    private fun ask(text: String, button: String, action: () -> Unit) { confirmText = text; confirmAction = { action() }; confirmButton = button; open(Mode.CONFIRM) }
    private var confirmButton = "Log"

    // ---------------------------------------------------------------- voice + type
    private fun say() {
        val i = ime ?: return
        if (!stillAllowed()) return
        status = "" // an old message never hides the result of this try
        val l = object : ThothDiaryVoice.Listener {
            override fun onListening(manualStop: Boolean) { voiceManual = manualStop; voiceText = if (manualStop) "Recording \u2014 tap Stop when done" else "Listening\u2026"; open(Mode.VOICE) }
            override fun onThinking() { voiceManual = false; voiceText = "Turning speech into text\u2026"; render() }
            override fun onText(text: String) { open(Mode.CHIPS); logSpoken(text, "voice") }
            override fun onFailed(message: String) { status = message; open(Mode.CHIPS); toast(message) }
        }
        ThothDiaryVoice.start(i, l)?.let { toast(it); status = it; render() }
    }

    /** Text -> split on comma / and / aur -> match the owner's items -> log (unmatched pieces become notes). Works for voice and for Type it. */
    private fun logSpoken(text: String, src: String) {
        val c = ctx() ?: return
        val v = ThothDiary.view(c)
        val matches = ThothDiaryLogic.matchSpoken(text, v.items)
        val es = ThothDiaryLogic.entriesFor(matches, v.now.day, v.now.minute, src, { ThothDiary.newId() }, { ThothDiary.qtyFor(v, it) })
        if (es.isEmpty()) { toast("Nothing heard to log"); status = "Nothing to log"; render(); return }
        log(es)
    }

    private fun typeIt() {
        val i = ime ?: return
        if (!stillAllowed()) return
        ThothDiaryVoice.cancel()
        status = "Type in the field, then tap Log it. Use commas: dal rice, tea"
        open(Mode.TYPE)
    }

    private fun logTyped() {
        if (!stillAllowed()) return
        val t = HermesController.diaryFieldText()
        if (t.isNullOrBlank()) { toast("Type something in the field first"); return }
        logSpoken(t, "kb")
        // the field keeps your text on purpose: nothing of yours is ever deleted by the diary
        open(Mode.CHIPS)
    }

    // ---------------------------------------------------------------- drawing
    private fun chip(v: View, text: String, bg: Int = 0xFF455A64.toInt()): TextView = TextView(v.context).apply {
        this.text = text
        setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; maxLines = 1
        setPadding(dp(v, 12), dp(v, 5), dp(v, 12), dp(v, 5))
        background = GradientDrawable().apply { cornerRadius = dp(v, 16).toFloat(); setColor(bg) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(v, 3), 0, dp(v, 3), 0) }
    }

    private fun addChip(r: LinearLayout, v: View, text: String, bg: Int = 0xFF455A64.toInt(), onLong: (() -> Unit)? = null, onTap: () -> Unit): TextView {
        val c = chip(v, text, bg)
        c.setOnClickListener { onTap() }
        if (onLong != null) c.setOnLongClickListener { onLong(); true }
        r.addView(c); return c
    }

    private fun scrollRow(v: View): Pair<HorizontalScrollView, LinearLayout> {
        val r = LinearLayout(v.context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(v, 6), 0, dp(v, 6), 0) }
        val s = HorizontalScrollView(v.context).apply { isHorizontalScrollBarEnabled = false; addView(r) }
        return s to r
    }

    private fun label(v: View, t: String) = TextView(v.context).apply { text = t; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f; setPadding(dp(v, 8), 0, dp(v, 6), 0) }

    private fun rowsFor(m: Mode): Int = when (m) { Mode.CHIPS -> 3; Mode.PANEL -> 2; else -> 1 }
    private fun popupHeight(v: View) = dp(v, ROW_DP) * rowsFor(mode) + dp(v, 6)

    private fun render() {
        val a = anchor?.get() ?: return
        val c = a.context
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF263238.toInt()); setPadding(0, dp(a, 3), 0, dp(a, 3)) }
        fun rowLp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, ROW_DP))
        val closeChip: (LinearLayout) -> Unit = { r -> addChip(r, a, "\u2715", 0xFF37474F.toInt()) { close() }.also { it.contentDescription = "Close" } }
        when (mode) {
            Mode.CHIPS -> {
                val v = ThothDiary.view(c)
                val (s1, r1) = scrollRow(a); col.addView(s1, rowLp())
                chipsRow(r1, a, v)
                val (s2, r2) = scrollRow(a); col.addView(s2, rowLp())
                r2.addView(label(a, "Mood"))
                ThothDiaryLogic.MOODS.forEach { e -> addChip(r2, a, e, 0xFF37474F.toInt()) { log(listOf(ThothDiary.entry("mood", e, null)), listOf("Mood $e")) } }
                r2.addView(label(a, "Belly"))
                ThothDiaryLogic.BELLY.forEach { b -> addChip(r2, a, b, 0xFF37474F.toInt()) { log(listOf(ThothDiary.entry("body", "belly:$b", null)), listOf("Belly: $b")) } }
                val r3 = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(a, 6), 0, dp(a, 6), 0) }
                col.addView(r3, rowLp())
                addChip(r3, a, "\uD83C\uDFA4 Say it", 0xFF1565C0.toInt()) { say() }
                addChip(r3, a, "\u2328 Type it", 0xFF455A64.toInt()) { typeIt() }
                val note = listOfNotNull(status.ifEmpty { null }, pullNote.ifEmpty { null }, ThothDiaryQueue.pendingLine(ThothDiary.counts(c))).firstOrNull().orEmpty()
                r3.addView(TextView(c).apply { text = note; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f; maxLines = 2; setPadding(dp(a, 6), 0, dp(a, 6), 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                closeChip(r3)
            }
            Mode.PANEL -> panel(col, a, ::rowLp, closeChip)
            Mode.TYPE -> {
                val r = oneRow(c, a, col)
                r.addView(TextView(c).apply { text = status; setTextColor(0xFFCFD8DC.toInt()); textSize = 13f; maxLines = 2; setPadding(dp(a, 8), 0, dp(a, 8), 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addChip(r, a, "Log it", 0xFF1565C0.toInt()) { logTyped() }
                addChip(r, a, "\u25C2 Back") { status = ""; open(Mode.CHIPS) }
            }
            Mode.VOICE -> {
                val r = oneRow(c, a, col)
                if (voiceManual) addChip(r, a, "\u25A0 Stop", 0xFFC62828.toInt()) { ThothDiaryVoice.stop() }
                else r.addView(android.widget.ProgressBar(c).apply { isIndeterminate = true }, LinearLayout.LayoutParams(dp(a, 26), dp(a, 26)).apply { setMargins(dp(a, 8), 0, dp(a, 8), 0) })
                r.addView(TextView(c).apply { text = voiceText; setTextColor(0xFFCFD8DC.toInt()); textSize = 14f; setPadding(dp(a, 8), 0, dp(a, 8), 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addChip(r, a, "Cancel") { ThothDiaryVoice.cancel(); status = ""; open(Mode.CHIPS) }
            }
            Mode.CONFIRM -> {
                val r = oneRow(c, a, col)
                r.addView(TextView(c).apply { text = confirmText; setTextColor(Color.WHITE); textSize = 14f; maxLines = 2; setPadding(dp(a, 8), 0, dp(a, 8), 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addChip(r, a, confirmButton, 0xFF1565C0.toInt()) { val act = confirmAction; confirmAction = null; open(Mode.CHIPS); act?.invoke() }
                addChip(r, a, "Cancel") { confirmAction = null; close() }
            }
            Mode.FEEL -> {
                val (s, r) = scrollRow(a); col.addView(s, rowLp())
                r.addView(label(a, "Feeling"))
                ThothDiaryLogic.MOODS.forEach { e -> addChip(r, a, e, 0xFF37474F.toInt()) { log(listOf(ThothDiary.entry("mood", e, null)), listOf("Mood $e")) } }
                r.addView(label(a, "Belly"))
                ThothDiaryLogic.BELLY.forEach { b -> addChip(r, a, b, 0xFF37474F.toInt()) { log(listOf(ThothDiary.entry("body", "belly:$b", null)), listOf("Belly: $b")) } }
                addChip(r, a, "All chips \u25B8", 0xFF1565C0.toInt()) { open(Mode.CHIPS) }
                closeChip(r)
            }
        }
        place(a, col)
    }

    private fun oneRow(c: Context, a: View, col: LinearLayout): LinearLayout {
        val r = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(a, 6), 0, dp(a, 6), 0) }
        col.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(a, ROW_DP))); return r
    }

    private fun chipsRow(r1: LinearLayout, a: View, v: ThothDiary.View) {
        if (v.items.isEmpty()) {
            r1.addView(TextView(a.context).apply { text = if (pullNote.isEmpty()) "Loading your items\u2026" else "No items yet \u2014 connect to your Mac once to load your list"; setTextColor(0xFFCFD8DC.toInt()); textSize = 13f; setPadding(dp(a, 8), 0, dp(a, 8), 0) })
            return
        }
        val byName = v.items.associateBy { it.name }
        v.stack?.let { (name, members) -> addChip(r1, a, "\u26A1 $name", 0xFF1565C0.toInt()) { logNames(members, v) } }
        if (v.same.isNotEmpty() && v.slot != null)
            addChip(r1, a, "Same as last ${v.slot.lowercase()}: ${v.same.joinToString(", ").take(40)}", 0xFF2E7D32.toInt()) { logNames(v.same, v) }
        val live = v.chips.filter { it.group == "main" }; val done = v.chips.filter { it.group == "done" }
        live.forEach { ch ->
            val it = byName[ch.name] ?: return@forEach
            val ticked = justLogged[ch.name]
            val q = ThothDiary.qtyFor(v, it)?.let { x -> " \u00D7${ThothDiaryLogic.qtyText(x)}" }.orEmpty()
            val text = (if (ticked != null) "\u2713 ${ThothDiaryLogic.clock12(ticked)} " else if (ch.pinned) "\uD83D\uDCCC " else "") + ch.name + q
            addChip(r1, a, text, if (ticked != null) 0xFF2E7D32.toInt() else 0xFF455A64.toInt(), onLong = { panelName = ch.name; panelQty = ThothDiary.qtyFor(v, it)?.toInt() ?: 1; open(Mode.PANEL) }) { logItem(it, null) }
        }
        if (done.isNotEmpty()) {
            addChip(r1, a, "Done today (${done.size}) ${if (doneOpen) "\u25BE" else "\u25B8"}", 0xFF37474F.toInt()) { doneOpen = !doneOpen; render() }
            if (doneOpen) done.forEach { ch ->
                val it = byName[ch.name] ?: return@forEach
                addChip(r1, a, "\u2713 ${ch.name} ${ThothDiaryLogic.clock12(ch.doneAt ?: 0)}", 0xFF37474F.toInt(), onLong = { panelName = ch.name; panelQty = 1; open(Mode.PANEL) }) { logItem(it, null) } // still tappable: a second time
            }
        }
    }

    private fun panel(col: LinearLayout, a: View, rowLp: () -> LinearLayout.LayoutParams, closeChip: (LinearLayout) -> Unit) {
        val c = a.context
        val v = ThothDiary.view(c)
        val it = v.items.firstOrNull { x -> x.name == panelName }
        val o = ThothDiary.cache(c).overrides
        val why = ThothDiary.reasonFor(c, panelName)
        val r1 = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(a, 10), 0, dp(a, 10), 0) }
        r1.addView(TextView(c).apply { text = panelName; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD; maxLines = 1 })
        r1.addView(TextView(c).apply { text = "Why here: $why"; setTextColor(0xFFB0BEC5.toInt()); textSize = 12f; maxLines = 1 })
        col.addView(r1, rowLp())
        val (s, r) = scrollRow(a); col.addView(s, rowLp())
        fun setO(n: ThothDiaryRank.Overrides) { ThothDiary.setOverrides(c, n); render() }
        addChip(r, a, "\u25C2 Back") { open(Mode.CHIPS) }
        addChip(r, a, if (panelName in o.pin) "Unpin" else "Pin on top", 0xFF6A1B9A.toInt()) { setO(ThothDiaryCache.togglePin(o, panelName)); status = if (panelName in ThothDiary.cache(c).overrides.pin) "Pinned on top" else "Unpinned" }
        addChip(r, a, "Hide", 0xFF455A64.toInt()) { setO(ThothDiaryCache.hide(o, panelName)); status = "Hidden \u2014 Privacy > Reset chip learning brings it back"; open(Mode.CHIPS) }
        addChip(r, a, if (panelName in o.always) "Always show: ON" else "Always show", 0xFF455A64.toInt()) { setO(ThothDiaryCache.toggleAlways(o, panelName)) }
        if (it?.unit != null) {
            addChip(r, a, "\u2212", 0xFF37474F.toInt()) { panelQty = (panelQty - 1).coerceAtLeast(1); render() }
            r.addView(TextView(c).apply { text = "$panelQty ${it.unit}"; setTextColor(Color.WHITE); textSize = 14f; setPadding(dp(a, 6), 0, dp(a, 6), 0) })
            addChip(r, a, "+", 0xFF37474F.toInt()) { panelQty = (panelQty + 1).coerceAtMost(20); render() }
            addChip(r, a, "Log \u00D7$panelQty", 0xFF1565C0.toInt()) { logItem(it, panelQty.toDouble()); open(Mode.CHIPS) }
        }
        closeChip(r)
    }

    /** Chip rows grow UP from the strip (bottom edge = strip bottom); the one-row states sit exactly over the strip. */
    private fun place(a: View, content: View) {
        val loc = IntArray(2); a.getLocationInWindow(loc)
        val h = if (mode == Mode.CHIPS || mode == Mode.PANEL) popupHeight(a) else a.height.coerceAtLeast(dp(a, 44))
        val y = if (mode == Mode.CHIPS || mode == Mode.PANEL) loc[1] + a.height - h else loc[1]
        val p = popup
        // PopupWindow.setContentView does nothing while the popup is showing: the popup holds ONE FrameLayout and each redraw swaps its child
        val frame = holder?.takeIf { p != null } ?: FrameLayout(a.context).also { holder = it }
        frame.removeAllViews()
        frame.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (p == null) {
            val pw = PopupWindow(frame, a.width, h, false).apply { isClippingEnabled = false; isOutsideTouchable = false }
            pw.showAtLocation(a.rootView, Gravity.NO_GRAVITY, loc[0], y)
            popup = pw
        } else {
            p.update(loc[0], y, a.width, h)
        }
    }

    private var holder: FrameLayout? = null
}
