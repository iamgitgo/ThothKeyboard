// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.content.Intent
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import java.util.Calendar

/**
 * Idea System Phase 3: the Android glue for the Idea Bar and the Ideas list. [ThothIdeaBar] (pure, tested) decides; this draws the
 * list panel over the keys (same nav-bar lift as the clipboard / Command panels, ABC key at the top-left) and runs the commands.
 *
 * Guards, checked on EVERY open, refresh and action (never cached): device locked -> nothing is shown or loaded and the cache is
 * dropped; kill switch -> 'Offline mode is on'; password / payment / banking field -> the usual blocked message.
 * Every network call is [HermesMac] -> ThothPrivacy.begin(IDEA_BAR). The list is kept in memory for 60 s, never on disk, and no
 * idea title is ever logged or put into a notification (titles only appear on screen).
 */
object ThothIdeaPanel {
    private val main = Handler(Looper.getMainLooper())
    val cache = ThothIdeaBar.Cache()
    val model = ThothIdeaBar.ListModel()
    val flow = ThothIdeaBar.Flow()

    private var popup: PopupWindow? = null
    private var column: LinearLayout? = null
    private var menuCard: LinearLayout? = null
    private var listBox: LinearLayout? = null
    private var statusView: TextView? = null
    private var headerTabs: List<TextView> = emptyList()
    private var searchView: TextView? = null
    private var topicBox: LinearLayout? = null
    private var pickFor: ThothIdeaBar.BarAction? = null
    private var loading = false
    private var error: String? = null
    private var undoToken = 0

    val isOpen get() = popup != null

    private fun dp(c: Context, n: Int) = (n * c.resources.displayMetrics.density).toInt()
    private fun ctx(): Context? = HermesController.anchorView()?.context

    // ================================================================================================================
    // gates
    // ================================================================================================================

    fun gateNow(): ThothIdeaBar.Gate {
        val c = ctx() ?: return ThothIdeaBar.Gate.LOCKED
        return ThothIdeaBar.gate(ThothLockGuard.locked(c), ThothPrivacy.isOffline(), HermesController.holdFieldBlocked())
    }

    /** Drops everything the panel holds (list, cache, flow) and closes it. Called on lock, field change and keyboard hide. */
    fun wipe() {
        close()
        ThothIdeaBar.wipe(cache, model, flow); pickFor = null; error = null
    }

    /** Keyboard start / field change: if the device is locked now, nothing may stay in memory. */
    fun onKeyboardStart() {
        close()
        val c = ctx()
        if (c == null || ThothLockGuard.locked(c)) wipe()
    }

    // ================================================================================================================
    // data
    // ================================================================================================================

    private fun <T> net(work: (String, String) -> T, done: (Result<T>) -> Unit) {
        val c = ctx() ?: return
        val g = gateNow()
        if (g != ThothIdeaBar.Gate.OPEN) { if (g == ThothIdeaBar.Gate.LOCKED) wipe(); done(Result.failure(HermesException(ThothIdeaBar.gateMessage(g) ?: "Not available"))); return }
        val ep = HermesSettings.endpoint(c.applicationContext); val tk = HermesSettings.token(c.applicationContext)
        if (ep.isBlank() || tk.isNullOrBlank()) { done(Result.failure(HermesException("Set endpoint + token in the Thoth Keyboard app"))); return }
        Thread {
            val r = try { Result.success(work(ep, tk)) } catch (e: HermesException) { Result.failure(e) } catch (_: Exception) { Result.failure(HermesException("Failed")) }
            main.post {
                val ok = ctx()?.let { !ThothLockGuard.locked(it) } ?: false // locked while the call ran: the answer is dropped unseen
                if (!ok) { wipe(); return@post }
                done(r)
            }
        }.start()
    }

    /** Loads the list (60 s memory cache unless [force]); [then] runs on the main thread when the model is ready or the load failed. */
    fun load(force: Boolean = false, then: () -> Unit = {}) {
        when (val p = ThothIdeaBar.plan(gateNow(), cache, force)) {
            is ThothIdeaBar.Plan.Blocked -> { error = p.message; if (p.gate == ThothIdeaBar.Gate.LOCKED) wipe(); then(); return }
            is ThothIdeaBar.Plan.FromCache -> { model.load(p.listing); error = null; then(); return }
            ThothIdeaBar.Plan.Fetch -> {}
        }
        loading = true; error = null; redraw()
        net({ ep, tk -> HermesMac.ideasList(ep, tk, ThothIdeaBar.listPath()) }) { r ->
            loading = false
            r.onSuccess { cache.put(it); model.load(it); error = null }.onFailure { error = it.message ?: "Failed" }
            redraw(); then()
        }
    }

    // ================================================================================================================
    // the Idea Bar row (chips): rendered by HermesController page IDEABAR
    // ================================================================================================================

    class Opt(val label: String, val accent: Boolean = false, val tool: Boolean = false, val tap: () -> Unit)

    private fun toast(msg: String) { ctx()?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() } }

    /** The idea the Bar acts on, one short line for the status text. */
    fun barStatus(): String {
        val i = flow.idea
        return when {
            i == null -> "No idea chosen \u2014 tap Ideas, then an idea's menu > Use in Idea Bar"
            else -> "Idea: ${i.title}"
        }
    }

    /** First level of the Bar: Ideas / Inbox N / Decide N, then the actions that need an idea. */
    fun barOptions(): List<Opt> {
        val c = model.counts
        val out = ArrayList<Opt>()
        out += Opt("Ideas", accent = true) { openPanel(null) }
        out += Opt("Inbox ${c.inbox}", tool = true) { openPanel(null, ThothIdeaBar.Tab.INBOX) }
        out += Opt("Decide ${c.decide}", tool = true) { openPanel(null, ThothIdeaBar.Tab.DECIDE) }
        ThothIdeaBar.BarAction.entries.forEach { a -> out += Opt(a.label, tool = true) { run(flow.bar(a)); HermesController.redrawIdeaBar() } }
        return out
    }

    /** The next-level chips while a Bar action waits for a choice (Park until, bot names, ...). Empty = first level. */
    fun stepOptions(): List<Opt> {
        val c = ctx() ?: return emptyList()
        val back = Opt("\u25C2 Back") { flow.cancel(); redraw(); HermesController.redrawIdeaBar() }
        fun again() { redraw(); HermesController.redrawIdeaBar() }
        val out = ArrayList<Opt>()
        when (flow.step) {
            ThothIdeaBar.Flow.Step.PARK -> {
                out += back
                out += Opt("Park (no date)", accent = true) { run(flow.parkPlain()) }
                ThothIdeaBar.untilPresets(Calendar.getInstance()).forEach { p -> out += Opt("Until ${p.label}", tool = true) { run(flow.parkUntil(p.value)) } }
                ThothIdeaBar.WAKE_PRESETS.forEach { w -> out += Opt(w, tool = true) { run(flow.parkWhen(w)) } }
                out += Opt("Condition = field text", tool = true) {
                    val t = ThothIdeaBar.cleanWake(HermesController.ideaFieldText())
                    if (t == null) toast("Type the condition in the field first") else run(flow.parkWhen(t))
                }
            }
            ThothIdeaBar.Flow.Step.PROMOTE_KIND -> {
                out += back
                out += Opt("Open Loops row", accent = true) { run(flow.promoteKind("loop")) }
                out += Opt("Bot task \u25B8", tool = true) { run(flow.promoteKind("bot")); again() }
                out += Opt("Reminder \u25B8", tool = true) { run(flow.promoteKind("remind")); again() }
            }
            ThothIdeaBar.Flow.Step.PROMOTE_BOT -> { out += back; ThothIdeaBar.BOTS.forEach { b -> out += Opt(b, tool = true) { run(flow.promoteBot(b)) } } }
            ThothIdeaBar.Flow.Step.PROMOTE_WHEN -> { out += back; ThothIdeaBar.REMIND_PRESETS.forEach { w -> out += Opt(w, tool = true) { run(flow.promoteWhen(w)) } } }
            ThothIdeaBar.Flow.Step.DROP_CONFIRM -> { out += Opt("\u2715 Cancel") { flow.cancel(); again() }; out += Opt("Drop this idea", accent = true) { run(flow.confirmDrop()) } }
            ThothIdeaBar.Flow.Step.MENU -> {
                out += Opt("\u25C2 Back") { flow.cancel(); again() }
                out += Opt("Open note", tool = true) { flow.idea?.let { openNote(it) } }
                out += Opt("Use in Idea Bar", accent = true) { flow.idea?.let { useInBar(it) } }
                out += Opt("Park", tool = true) { run(flow.parkPlain()) }
                out += Opt("Park until\u2026", tool = true) { flow.menuPark(); again() }
                out += Opt("Done", tool = true) { run(flow.menuDone()) }
                out += Opt("Drop", tool = true) { flow.menuDrop(); again() }
                out += Opt("Promote \u25B8", tool = true) { flow.menuPromote(); again() }
            }
            else -> {}
        }
        return out
    }

    // ================================================================================================================
    // commands
    // ================================================================================================================

    private fun showBar(title: String, text: String, buttons: List<Pair<String, () -> Unit>>) = HermesController.showIdeaResult(title, text, buttons)

    fun run(cmd: ThothIdeaBar.Cmd?) {
        when (cmd) {
            null -> redraw()
            is ThothIdeaBar.Cmd.NeedIdea -> { toast("Pick an idea first"); openPanel(cmd.action) }
            is ThothIdeaBar.Cmd.Assist -> assist(cmd)
            is ThothIdeaBar.Cmd.SetState -> setState(cmd)
            is ThothIdeaBar.Cmd.PromotePreview -> promotePreview(cmd)
            is ThothIdeaBar.Cmd.PromoteDo -> promoteDo(cmd)
        }
    }

    /** Bumped by every assist and by Cancel: an answer that arrives for an older token is dropped unseen. */
    private var assistToken = 0

    private fun assist(c: ThothIdeaBar.Cmd.Assist) {
        val token = ++assistToken
        // The local model can need up to a minute when it is busy (client timeout 90 s): a busy bar with Cancel instead of a 2 s toast.
        showBar("Asking the Mac\u2026", "The local model can take up to a minute when it is busy.",
            listOf("Cancel" to { assistToken++; HermesController.dismissIdeaResult(); redraw(); HermesController.redrawIdeaBar() }))
        net({ ep, tk -> HermesMac.ideaAssist(ep, tk, c.idea.id, c.kind) }) { r ->
            if (token != assistToken) return@net // cancelled or replaced by a newer request
            r.onFailure { HermesController.dismissIdeaResult() }
            r.onSuccess { text ->
                val title = when (c.kind) { "title" -> "Title suggestion"; "clarify" -> "Clarify"; "related" -> "Related"; else -> "Next step" }
                showBar(title, text, listOf("Copy" to { HermesController.copyToClipboard(text) }, "Dismiss" to { HermesController.dismissIdeaResult() }))
            }.onFailure { toast(it.message ?: "Failed") }
            redraw(); HermesController.redrawIdeaBar()
        }
    }

    private fun setState(c: ThothIdeaBar.Cmd.SetState) {
        model.remove(c.idea.id) // optimistic: the row leaves at once
        redraw()
        net({ ep, tk -> HermesMac.ideaState(ep, tk, c.idea.id, ThothIdeaBar.stateBody(c.state, c.until, c.wake, c.promotedTo)) }) { r ->
            r.onSuccess {
                flow.stateApplied(c)
                cache.clear()
                if (c.isUndo) { model.putBack(c.idea); load(force = true) { redraw(); HermesController.redrawIdeaBar() }; toast("Undone") }
                else offerUndo(c)
            }.onFailure {
                model.putBack(c.idea); toast(it.message ?: "Failed")
            }
            redraw(); HermesController.redrawIdeaBar()
        }
    }

    /** 8 s Undo bar. The bar disappears by itself; a later tap on a stale Undo does nothing ([ThothIdeaBar.Flow.undoCmd] checks the clock). */
    private fun offerUndo(c: ThothIdeaBar.Cmd.SetState) {
        val token = ++undoToken
        showBar(c.label, c.idea.title, listOf("Undo" to { run(flow.undoCmd()); HermesController.dismissIdeaResult() }, "Dismiss" to { HermesController.dismissIdeaResult() }))
        main.postDelayed({ if (token == undoToken) { HermesController.dismissIdeaResult(); flow.undoAvailable() } }, ThothIdeaBar.UNDO_MS)
    }

    private fun promotePreview(c: ThothIdeaBar.Cmd.PromotePreview) {
        toast("Checking\u2026")
        net({ ep, tk -> HermesMac.ideaPromote(ep, tk, c.idea.id, c.kind, c.bot, c.whenText, confirm = false) }) { r ->
            r.onSuccess { p ->
                flow.previewReady(p.text)
                showBar("Confirm: ${p.target}", p.text, listOf(
                    "Create" to { run(flow.confirmPromote()) },
                    "Cancel" to { flow.cancel(); HermesController.dismissIdeaResult(); redraw(); HermesController.redrawIdeaBar() }))
            }.onFailure { toast(it.message ?: "Failed"); flow.cancel() }
            redraw(); HermesController.redrawIdeaBar()
        }
    }

    private fun promoteDo(c: ThothIdeaBar.Cmd.PromoteDo) {
        HermesController.dismissIdeaResult()
        net({ ep, tk -> HermesMac.ideaPromote(ep, tk, c.idea.id, c.kind, c.bot, c.whenText, confirm = true) }) { r ->
            r.onSuccess { p ->
                model.remove(c.idea.id); cache.clear(); flow.promoted()
                toast(if (p.created) "Created (${p.promotedTo.ifBlank { p.target }})" else "Nothing was created")
            }.onFailure { toast(it.message ?: "Failed") }
            redraw(); HermesController.redrawIdeaBar()
        }
    }

    fun reviewTopic() {
        val t = model.topic ?: run { toast("Pick a topic chip first"); return }
        toast("Reviewing $t\u2026")
        net({ ep, tk -> HermesMac.ideasReview(ep, tk, t) }) { r ->
            r.onSuccess { rv ->
                val shown = reviewShown(rv.text)
                showBar("Review: ${rv.topic}", shown, listOf(
                    "Open review note" to { openUrl(rv.url) },
                    "Copy" to { HermesController.copyToClipboard(shown) },
                    "Dismiss" to { HermesController.dismissIdeaResult() }))
            }.onFailure { toast(it.message ?: "Failed") }
        }
    }

    /** The Mac's review text without its long obsidian:// line (the button opens the note). */
    fun reviewShown(text: String): String = text.lines().filterNot { it.contains("obsidian://") }.joinToString("\n").trim()

    // ================================================================================================================
    // links
    // ================================================================================================================

    fun openNote(i: ThothIdeaBar.Idea) { ThothIdeaBar.noteUrl(i)?.let { openUrl(it) } ?: toast("Cannot open this note") }

    private fun openUrl(url: String) {
        val c = ctx() ?: return
        if (ThothLockGuard.locked(c)) { toast(ThothLockGuard.MESSAGE); return }
        if (!url.startsWith("obsidian://open?vault=${ThothIdeaBar.VAULT}&file=")) return
        close(); HermesController.dismiss()
        try { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { toast("Obsidian could not open it") }
    }

    private fun useInBar(i: ThothIdeaBar.Idea) {
        flow.select(i); close()
        val act = pickFor; pickFor = null
        HermesController.redrawIdeaBar()
        if (act != null) run(flow.bar(act))
    }

    // ================================================================================================================
    // the list panel
    // ================================================================================================================

    /** Opens the list panel over the keys. [pick] = a Bar chip is waiting for an idea (a row tap then chooses it). */
    fun openPanel(pick: ThothIdeaBar.BarAction?, tab: ThothIdeaBar.Tab? = null) {
        val view = HermesController.anchorView() ?: return
        val g = gateNow()
        if (g != ThothIdeaBar.Gate.OPEN) { if (g == ThothIdeaBar.Gate.LOCKED) wipe(); toast(ThothIdeaBar.gateMessage(g) ?: ""); return }
        val ks = KeyboardSwitcher.getInstance()
        val mkv = ks.mainKeyboardView ?: return
        if (ks.isShowingEmojiPalettes || ks.isShowingClipboardHistory) return
        close()
        pickFor = pick
        tab?.let { model.selectTab(it) }
        val ctx = view.context; val root = view.rootView
        val dm = ctx.resources.displayMetrics
        val ml = IntArray(2); mkv.getLocationInWindow(ml)
        val rs = IntArray(2); root.getLocationOnScreen(rs)
        val nav = androidx.core.view.ViewCompat.getRootWindowInsets(root)?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val lift = ThothNavGuard.wantedPadding(rs[1] + root.height, dm.heightPixels, nav, (40 * dm.density).toInt()) // same lift as the clipboard panel
        val colors = Settings.getValues().mColors
        val frame = FrameLayout(ctx).apply { setBackgroundColor(colors.get(ColorType.MAIN_BACKGROUND)) }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(ctx, 2), 0, dp(ctx, 2)) }
        frame.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val card = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        frame.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        column = col; menuCard = card
        val pw = PopupWindow(frame, mkv.width, (mkv.height - lift).coerceAtLeast(dp(ctx, 200)), false)
        pw.isTouchable = true; pw.isFocusable = false; pw.isClippingEnabled = false; pw.isOutsideTouchable = false
        try { pw.showAtLocation(root, Gravity.NO_GRAVITY, ml[0] - rs[0], ml[1] - rs[1]) } catch (_: Exception) { column = null; menuCard = null; return }
        popup = pw
        redraw()
        load(force = cache.isEmpty()) { redraw() }
    }

    fun close() {
        popup?.let { try { it.dismiss() } catch (_: Exception) {} }
        popup = null; column = null; menuCard = null; listBox = null; statusView = null; headerTabs = emptyList(); searchView = null; topicBox = null
    }

    /** Re-draws everything from the model; cheap (max 100 rows). */
    fun redraw() {
        val col = column ?: return
        val ctx = col.context
        val g = gateNow()
        if (g != ThothIdeaBar.Gate.OPEN) { // lock / kill switch / blocked field appeared while open: nothing stays on screen
            if (g == ThothIdeaBar.Gate.LOCKED) { wipe(); return }
            col.removeAllViews(); col.addView(note(ctx, ThothIdeaBar.gateMessage(g) ?: "")); return
        }
        val colors = Settings.getValues().mColors
        val text = colors.get(ColorType.KEY_TEXT); val hint = colors.get(ColorType.KEY_HINT_TEXT)
        val accent = colors.get(ColorType.ACTION_KEY_BACKGROUND)
        // Light theme: the Enter-key icon colour (white) is unreadable on the pale accent; fall back to the normal key text when contrast < 3:1.
        val onAccent = colors.get(ColorType.ACTION_KEY_ICON).let { if (androidx.core.graphics.ColorUtils.calculateContrast(it or 0xFF000000.toInt(), accent or 0xFF000000.toInt()) >= 3.0) it else text }
        val chipBg = colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)
        col.removeAllViews()

        // ---- header: ABC + tabs ----
        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 44)) }
        ThothPanels.addBackButton(header) { close() }
        ThothIdeaBar.Tab.entries.forEach { t ->
            val on = t == model.tab
            header.addView(TextView(ctx).apply {
                this.text = "${t.label} ${model.counts[t]}"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setSingleLine()
                setTextColor(if (on) onAccent else text)
                background = GradientDrawable().apply { cornerRadius = dp(ctx, 16).toFloat(); setColor(if (on) accent else chipBg) }
                layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 34), 1f).apply { setMargins(dp(ctx, 2), 0, dp(ctx, 2), 0) }
                setOnClickListener { model.selectTab(t); redraw() }
            })
        }
        col.addView(header)
        pickFor?.let { a -> col.addView(TextView(ctx).apply { this.text = "Pick an idea for \u201C${a.label}\u201D (tap a row)"; textSize = 12f; setTextColor(hint); setPadding(dp(ctx, 10), 0, dp(ctx, 10), dp(ctx, 2)) }) }

        // ---- search (local filter) + Review this topic ----
        val search = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(ctx, 4), 0, dp(ctx, 4), 0) }
        search.addView(TextView(ctx).apply {
            this.text = if (model.query.isEmpty()) "\uD83D\uDD0D  Search: tap to use the field text" else "\uD83D\uDD0D  ${model.query}"
            textSize = 13f; setTextColor(if (model.query.isEmpty()) hint else text); setSingleLine(); gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 10), 0, dp(ctx, 10), 0)
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 16).toFloat(); setColor(chipBg) }
            layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 32), 1f).apply { setMargins(dp(ctx, 2), 0, dp(ctx, 2), 0) }
            setOnClickListener {
                val q = ThothIdeaBar.cleanQuery(HermesController.ideaFieldText())
                if (q.isEmpty()) toast("Type your search in the field first, then tap here") else { model.setQuery(q); redraw() }
            }
        }.also { searchView = it })
        if (model.query.isNotEmpty()) search.addView(smallChip(ctx, "\u2715", chipBg, text) { model.clearQuery(); redraw() })
        col.addView(search)

        val topics = model.topics()
        val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(ctx, 4), dp(ctx, 3), dp(ctx, 4), dp(ctx, 3)) }
        val sel = model.topic
        strip.addView(smallChip(ctx, if (sel == null) "Review this topic" else "Review: $sel", if (sel == null) chipBg else accent, if (sel == null) hint else onAccent) { reviewTopic() })
        topics.forEach { t -> strip.addView(smallChip(ctx, t, if (t == sel) accent else chipBg, if (t == sel) onAccent else text) { model.toggleTopic(t); redraw() }) }
        col.addView(HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false; addView(strip) })

        // ---- rows ----
        val rows = model.visible()
        val status = when {
            loading && model.all().isEmpty() -> "Loading\u2026"
            error != null && model.all().isEmpty() -> error!!
            rows.isEmpty() -> if (model.query.isNotEmpty() || model.topic != null) "No idea matches this filter" else "Nothing in ${model.tab.label}"
            else -> ""
        }
        if (status.isNotEmpty()) col.addView(note(ctx, status))
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        rows.forEach { i -> box.addView(row(ctx, i, text, hint, chipBg)) }
        col.addView(ScrollView(ctx).apply { addView(box); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) })
        listBox = box

        // ---- the row menu / next step card ----
        drawCard(ctx, text, hint, accent, onAccent, chipBg)
    }

    private fun note(ctx: Context, s: String) = TextView(ctx).apply {
        text = s; textSize = 14f; setTextColor(Settings.getValues().mColors.get(ColorType.KEY_HINT_TEXT)); setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 10))
    }

    private fun smallChip(ctx: Context, label: String, bg: Int, fg: Int, onTap: () -> Unit) = TextView(ctx).apply {
        text = label; textSize = 13f; setTextColor(fg); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setSingleLine()
        setPadding(dp(ctx, 12), 0, dp(ctx, 12), 0)
        background = GradientDrawable().apply { cornerRadius = dp(ctx, 16).toFloat(); setColor(bg) }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 32)).apply { setMargins(dp(ctx, 2), 0, dp(ctx, 2), 0) }
        setOnClickListener { onTap() }
    }

    private fun row(ctx: Context, i: ThothIdeaBar.Idea, text: Int, hint: Int, chipBg: Int): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(ctx, 10), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4))
        minimumHeight = dp(ctx, 52)
        contentDescription = "${i.title}, ${i.detail}"
        val tcol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        tcol.addView(TextView(ctx).apply { this.text = i.title; textSize = 15f; typeface = Typeface.DEFAULT_BOLD; setTextColor(text); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
        tcol.addView(TextView(ctx).apply { this.text = i.detail; textSize = 12f; setTextColor(hint); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
        i.constellationLine?.let { line ->   // P3: read-only grey line, no button (joining is confirmed in chat / StarLink only)
            tcol.addView(TextView(ctx).apply { this.text = line; textSize = 11f; setTextColor(hint); alpha = 0.8f; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
        }
        addView(tcol)
        addView(TextView(ctx).apply {
            this.text = "\u22EE"; textSize = 20f; setTextColor(text); gravity = Gravity.CENTER; contentDescription = "Idea menu"
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 44), dp(ctx, 44))
            setOnClickListener { flow.openMenu(i); redraw() }
        })
        setOnClickListener {
            val a = pickFor
            if (a != null) useInBar(i) else openNote(i) // tap = open the note in Obsidian (pick mode: choose it for the Bar)
        }
        setOnLongClickListener { flow.openMenu(i); redraw(); true }
    }

    /** The next-step card over the list: row menu, Park until, Promote kind / bot / when, Drop confirm. */
    private fun drawCard(ctx: Context, text: Int, hint: Int, accent: Int, onAccent: Int, chipBg: Int) {
        val card = menuCard ?: return
        card.removeAllViews()
        val idea = flow.idea
        val opts = if (idea != null && flow.step != ThothIdeaBar.Flow.Step.NONE && flow.step != ThothIdeaBar.Flow.Step.PROMOTE_CONFIRM) stepOptions() else emptyList()
        if (opts.isEmpty() || idea == null) { card.visibility = View.GONE; return }
        card.visibility = View.VISIBLE
        card.setBackgroundColor(Settings.getValues().mColors.get(ColorType.MAIN_BACKGROUND))
        card.addView(TextView(ctx).apply {
            this.text = if (flow.step == ThothIdeaBar.Flow.Step.DROP_CONFIRM) "Drop \u201C${idea.title}\u201D? Tap Drop this idea to confirm." else idea.title
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(text); setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 4)); maxLines = 2
        })
        val grid = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(ctx, 6), 0, dp(ctx, 6), 0) }
        opts.chunked(2).forEach { pair ->
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { o ->
                line.addView(TextView(ctx).apply {
                    this.text = o.label; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(if (o.accent) onAccent else text)
                    background = GradientDrawable().apply { cornerRadius = dp(ctx, 12).toFloat(); setColor(if (o.accent) accent else chipBg) }
                    layoutParams = LinearLayout.LayoutParams(0, dp(ctx, 40), 1f).apply { setMargins(dp(ctx, 3), dp(ctx, 3), dp(ctx, 3), dp(ctx, 3)) }
                    setOnClickListener { o.tap() }
                })
            }
            if (pair.size == 1) line.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            grid.addView(line)
        }
        card.addView(ScrollView(ctx).apply { addView(grid) })
    }
}
