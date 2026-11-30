// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.PopupWindow
import android.widget.Toast
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.Key
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * Thoth letter holds (11-29): the ONE class that hooks into HeliBoard's PointerTracker (a handful of one-line calls, listed in
 * docs/HELIBOARD-HOOKS.md). [LetterHoldMachine] / [ThothLetterLogic] (pure, tested) decide; this runs its OWN timers (HeliBoard's
 * long-press timer is switched off for the letters that belong to the feature menu), draws the cue and the popup, and starts the
 * chosen item through [HermesController.commandRun] (same item, same gates as the Command layer).
 *
 * The tracker keeps owning the finger: while the menu is open it swallows MOVEs (so the original key stays the current key) and
 * asks [onUp]. Not consumed = the tracker types the letter exactly as for a normal tap (NEVER LOSE THE LETTER).
 * Nothing here reads text, logs, or touches the network. The master switch is OFF on the first build: with it off every entry
 * point returns at once and HeliBoard behaves exactly as before.
 */
object ThothLetterHold {
    /** Asked when the hold time is up: the tracker checks that its key is still the pressed letter and no gesture runs. */
    fun interface Host { fun accept(): Boolean }

    private val main = Handler(Looper.getMainLooper())
    private var settings = ThothLetterLogic.Settings()
    private var items: Map<Char, List<CmdItem>> = emptyMap()
    private var fieldBlocked = true
    private var machine: LetterHoldMachine? = null
    private var density = 3f

    // Spanish memo: the per-app list is compared by reference, so a keystroke does no parsing
    private var spanishRaw: String? = null
    private var spanishPkg: String? = null
    private var spanishVal = false
    private var appCtx: Context? = null

    // the finger currently being watched
    private class Pending(val view: View, val key: Key, val letter: Char, val pointer: Int, val host: Host, val addX: Int, val addY: Int)
    private var pending: Pending? = null
    private var cueTimer: Runnable? = null
    private var openTimer: Runnable? = null

    private class Session(val menu: PopupWindow, val cue: PopupWindow?, val view: MenuView, val placement: ThothCommand.MenuPlacement,
                          val items: List<CmdItem>, val letter: Char, val offline: Boolean)
    private var session: Session? = null
    private var cuePopup: PopupWindow? = null

    /** Reads the settings again (keyboard start, settings page). Also drops anything open. */
    @JvmStatic fun refresh(c: Context) {
        cancel()
        val ctx = c.applicationContext ?: c
        appCtx = ctx
        density = ctx.resources.displayMetrics.density
        settings = HermesSettings.letterSettings(ctx)
        items = ThothCommand.resolve(HermesSettings.commandConfig(ctx))
        fieldBlocked = HermesController.holdFieldBlocked()
        machine = if (settings.master)
            LetterHoldMachine(settings.holdMs.toLong(), settings.guardMs.toLong(), ThothLetterLogic.SLOP_DP * density) else null
        spanishRaw = null; spanishPkg = null
    }

    private fun spanishHere(): Boolean {
        val c = appCtx ?: return false
        val raw = HermesSettings.spanishAppsRaw(c)
        val pkg = HermesController.currentPackage()
        if (raw !== spanishRaw || pkg != spanishPkg) { spanishRaw = raw; spanishPkg = pkg; spanishVal = HermesSettings.spanishModeOn(c, pkg) }
        return spanishVal
    }

    private fun gateOf(code: Int): ThothLetterLogic.Gate {
        val letter = ThothLetterLogic.letterOf(code) ?: return ThothLetterLogic.Gate.NOT_A_LETTER
        return ThothLetterLogic.gate(settings, code, items[letter]?.size ?: 0, spanishHere(), fieldBlocked)
    }

    /**
     * True = this key's hold belongs to the feature menu, so HeliBoard's own long-press (accent popup) must not start.
     * [ctxOk] = the main alphabet keyboard (not a popup panel, no gesture running). Master off = false at once.
     */
    @JvmStatic fun owns(key: Key?, ctxOk: Boolean): Boolean {
        if (!settings.master || key == null || !ctxOk) return false
        return gateOf(key.code) == ThothLetterLogic.Gate.OPEN
    }

    // ================================================================================================================
    // the tracker's entry points
    // ================================================================================================================

    /** A key went down (ANY key: the fast-typing guard has to see space and delete too). (x, y) in the keyboard view's coordinates. */
    @JvmStatic fun onDown(view: android.view.View?, pointer: Int, key: Key?, x: Int, y: Int, ctxOk: Boolean, host: Host) {
        val m = machine ?: return
        if (!settings.master) return
        val eligible = view != null && key != null && owns(key, ctxOk)
        val now = SystemClock.uptimeMillis()
        stopTimers()
        handle(m, m.down(pointer, now, x.toFloat(), y.toFloat(), eligible))
        if (m.phase != LetterHoldMachine.Phase.PENDING || view == null || key == null) { pending = null; return }
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val letter = ThothLetterLogic.letterOf(key.code) ?: run { pending = null; return }
        pending = Pending(view, key, letter, pointer, host, loc[0], loc[1])
        val holdMs = settings.holdMs.toLong()
        val cue = Runnable { machine?.let { handle(it, it.timer(pointer, SystemClock.uptimeMillis())) } }
        val open = Runnable { machine?.let { handle(it, it.timer(pointer, SystemClock.uptimeMillis())) } }
        cueTimer = cue; openTimer = open
        main.postDelayed(cue, ThothLetterLogic.cueAfter(holdMs))
        main.postDelayed(open, holdMs)
    }

    /** A move. True = the menu is open and owns the finger (the tracker must not process the move). */
    @JvmStatic fun onMove(pointer: Int, x: Int, y: Int): Boolean {
        val m = machine ?: return false
        if (m.phase == LetterHoldMachine.Phase.IDLE) return false
        handle(m, m.move(pointer, x.toFloat(), y.toFloat()))
        if (m.phase == LetterHoldMachine.Phase.DEAD) stopTimers()
        val s = session
        if (s != null && m.menuOpenFor(pointer)) {
            val p = pending
            s.view.hover = if (p == null) null else hitIndex(s, x + p.addX, y + p.addY)
            s.view.invalidate()
            return true
        }
        return false
    }

    /** Finger lifted. True = consumed (an item ran / was refused): the tracker must NOT type the letter. False = tracker carries on as usual. */
    @JvmStatic fun onUp(pointer: Int, x: Int, y: Int): Boolean {
        val m = machine ?: return false
        stopTimers()
        val s = session
        val p = pending
        var hit: Int? = null
        var usable = true
        if (s != null && p != null && m.menuOpenFor(pointer)) {
            hit = hitIndex(s, x + p.addX, y + p.addY)
            usable = hit == null || ThothCommand.itemUsable(s.items[hit], s.offline)
        }
        val out = m.up(pointer, SystemClock.uptimeMillis(), hit, usable)
        val ctx = p?.view?.context
        return when (out) {
            is LetterHoldMachine.Out.Run -> {
                val item = s?.items?.getOrNull(out.index)
                dismissAll(); pending = null
                if (item != null && ctx != null) main.post { HermesController.commandRun(item)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
                true
            }
            LetterHoldMachine.Out.Blocked -> {
                dismissAll(); pending = null
                if (ctx != null) Toast.makeText(ctx, ThothPrivacy.OFFLINE_MESSAGE, Toast.LENGTH_SHORT).show()
                true
            }
            else -> { dismissAll(); pending = null; false } // tap, glide, or release on the key / outside: the letter types normally
        }
    }

    /** ACTION_CANCEL / keyboard hidden / field changed: nothing runs and nothing types. */
    @JvmStatic fun cancel() {
        stopTimers()
        machine?.cancel()
        dismissAll()
        pending = null
    }

    // ================================================================================================================
    // internals
    // ================================================================================================================

    private fun stopTimers() {
        cueTimer?.let { main.removeCallbacks(it) }; cueTimer = null
        openTimer?.let { main.removeCallbacks(it) }; openTimer = null
    }

    private fun handle(m: LetterHoldMachine, out: LetterHoldMachine.Out) {
        when (out) {
            LetterHoldMachine.Out.Cue -> showCue()
            LetterHoldMachine.Out.Open -> if (!tryOpen()) { m.cancel(); dismissAll(); pending = null }
            LetterHoldMachine.Out.Dismiss -> { stopTimers(); dismissAll() }
            else -> {}
        }
    }

    private fun hitIndex(s: Session, wx: Int, wy: Int): Int? =
        ThothLetterLogic.itemAt(s.placement.items, wx.toFloat(), wy.toFloat(), 10f * density)

    private fun keyBox(p: Pending): HoldBox {
        val k = p.key
        val l = (p.addX + k.drawX).toFloat(); val t = (p.addY + k.y).toFloat()
        return HoldBox(l, t, l + k.drawWidth, t + k.height - k.verticalGap)
    }

    private fun colors() = Settings.getValues().mColors

    private fun contrastOn(bg: Int): Int {
        val lum = 0.299 * ((bg shr 16) and 0xFF) + 0.587 * ((bg shr 8) and 0xFF) + 0.114 * (bg and 0xFF)
        return if (lum > 150) 0xFF10151A.toInt() else 0xFFFFFFFF.toInt()
    }

    /** The key lights up at ~70% of the hold time: a touch popup-free overlay, so it never changes what HeliBoard draws. */
    private fun showCue() {
        val p = pending ?: return
        if (cuePopup != null) return
        val b = keyBox(p)
        val accent = colors().get(ColorType.ACTION_KEY_BACKGROUND)
        val bg = GradientDrawable().apply { cornerRadius = 8f * density; setColor((accent and 0x00FFFFFF) or (0x70 shl 24)) }
        val v = View(p.view.context).apply { background = bg }
        val pw = PopupWindow(v, (b.r - b.l).toInt(), (b.b - b.t).toInt(), false)
        pw.isTouchable = false; pw.isFocusable = false; pw.isClippingEnabled = false; pw.setBackgroundDrawable(null)
        try { pw.showAtLocation(p.view.rootView, Gravity.NO_GRAVITY, b.l.toInt(), b.t.toInt()); cuePopup = pw } catch (_: Exception) {}
    }

    /** Hold time is up. False = do not open (field blocked, gesture running, key changed): the touch stays a plain tap. */
    private fun tryOpen(): Boolean {
        val p = pending ?: return false
        if (HermesController.holdFieldBlocked()) return false // live check, belt and braces next to the cached one
        if (!p.host.accept()) return false
        val ctx = p.view.context
        val list = items[p.letter].orEmpty()
        if (list.isEmpty()) return false
        val state = HermesController.commandState()
        val offline = ThothPrivacy.isOffline()
        val root = p.view.rootView
        val rs = IntArray(2); root.getLocationOnScreen(rs)
        val dm = ctx.resources.displayMetrics
        val screenW = root.width.toFloat().takeIf { it > 0 } ?: dm.widthPixels.toFloat()
        val kb = keyBox(p)
        val pl = ThothLetterLogic.place(kb, list.size, screenW, (-rs[1]).toFloat(), density)
        val view = MenuView(ctx, list.map { ThothCommand.labelFor(it, state) }, list.map { ThothCommand.itemUsable(it, offline) }, pl)
        val m = pl.box
        val pw = PopupWindow(view, (m.r - m.l).toInt(), (m.b - m.t).toInt(), false)
        pw.isTouchable = false; pw.isFocusable = false; pw.isClippingEnabled = false; pw.setBackgroundDrawable(null)
        return try {
            pw.showAtLocation(p.view.rootView, Gravity.NO_GRAVITY, m.l.toInt(), m.t.toInt())
            session = Session(pw, cuePopup, view, pl, list, p.letter, offline)
            try { AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(p.view, HapticEvent.KEY_PRESS) } catch (_: Exception) {}
            true
        } catch (_: Exception) { false }
    }

    private fun dismissAll() {
        session?.let { try { it.menu.dismiss() } catch (_: Exception) {} }
        session = null
        cuePopup?.let { try { it.dismiss() } catch (_: Exception) {} }
        cuePopup = null
    }

    /** Names only, about 48dp rows, first item nearest the key (drawn at the boxes the pure placement computed). */
    private class MenuView(ctx: Context, val labels: List<String>, val usable: List<Boolean>, val pl: ThothCommand.MenuPlacement) : View(ctx) {
        var hover: Int? = null
        private val d = ctx.resources.displayMetrics.density
        private val colors = Settings.getValues().mColors
        private val menuBg = colors.get(ColorType.POPUP_KEYS_BACKGROUND)
        private val menuText = colors.get(ColorType.POPUP_KEY_TEXT)
        private val accent = colors.get(ColorType.ACTION_KEY_BACKGROUND)
        private val onAccent = run {
            val lum = 0.299 * ((accent shr 16) and 0xFF) + 0.587 * ((accent shr 8) and 0xFF) + 0.114 * (accent and 0xFF)
            if (lum > 150) 0xFF10151A.toInt() else 0xFFFFFFFF.toInt()
        }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        init { elevation = 8f * d }
        private fun a(c: Int, alpha: Int) = (c and 0x00FFFFFF) or (alpha shl 24)
        override fun onDraw(c: Canvas) {
            val m = pl.box
            c.translate(-m.l, -m.t)
            p.style = Paint.Style.FILL; p.color = menuBg
            r.set(m.l, m.t, m.r, m.b); c.drawRoundRect(r, 12 * d, 12 * d, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = a(menuText, 0x33)
            c.drawRoundRect(r, 12 * d, 12 * d, p)
            p.style = Paint.Style.FILL
            labels.forEachIndexed { i, label ->
                val b = pl.items[i]
                val vl = maxOf(b.l, m.l); val vt = maxOf(b.t, m.t); val vr = minOf(b.r, m.r); val vb = minOf(b.b, m.b)
                val ok = usable[i]
                val on = hover == i && ok
                if (on) { p.color = accent; r.set(vl + 3 * d, vt + 2 * d, vr - 3 * d, vb - 2 * d); c.drawRoundRect(r, 9 * d, 9 * d, p) }
                p.color = if (on) onAccent else if (ok) menuText else a(menuText, 0x66)
                p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 16 * d; p.textAlign = Paint.Align.LEFT
                val shown = TextUtils.ellipsize(label, android.text.TextPaint(p), vr - vl - 28 * d, TextUtils.TruncateAt.END).toString()
                c.drawText(shown, vl + 14 * d, vt + (vb - vt) * 0.62f, p)
            }
        }
    }
}
