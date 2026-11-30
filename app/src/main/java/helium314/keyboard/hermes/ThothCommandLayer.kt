// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.PopupWindow
import android.widget.Toast
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * Thoth Command layer (11-29): Android glue. [ThothCommand] / [CommandMachine] (pure, tested) decide; this draws the layer over the
 * keys area and hands the chosen item to [HermesController.commandRun] (the existing feature with its existing gates).
 *
 * The same touch that held the Tools key keeps driving the layer: the strip view keeps receiving that pointer's MOVE / UP, which we
 * forward to the machine (same idea as ThothHoldMenu.attachStrip). If the finger lifts without sliding, the layer stays open and its
 * own touch handling (tap tile, tap item, tap outside) takes over. All coordinates are IME-WINDOW coordinates.
 * Nothing here reads text, logs, or touches the network.
 */
object ThothCommandLayer {
    private val main = Handler(Looper.getMainLooper())

    private class Session(val popup: PopupWindow, val view: CommandView, val machine: CommandMachine)
    private var session: Session? = null
    @Volatile private var closedAt = 0L

    val isOpen get() = session != null

    /** A tap on the Tools key right after the layer closed by an outside tap must not reopen the Tools row. */
    fun justClosed() = SystemClock.uptimeMillis() - closedAt < 350

    private fun dp(c: Context, n: Float) = n * c.resources.displayMetrics.density

    // ================================================================================================================
    // the Tools key: hold = layer under the same finger; tap = unchanged
    // ================================================================================================================

    fun attachTools(view: View) {
        var timer: Runnable? = null
        var opened = false
        var suppress = false
        var add = floatArrayOf(0f, 0f)
        var downX = 0f; var downY = 0f
        fun stopTimer() { timer?.let { main.removeCallbacks(it) }; timer = null }
        fun raw(e: MotionEvent) = floatArrayOf(e.rawX + add[0], e.rawY + add[1])
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopTimer(); opened = false; suppress = false
                    if (session != null) return@setOnTouchListener false
                    if (!HermesSettings.commandOn(v.context)) return@setOnTouchListener false
                    val l = IntArray(2); val sc = IntArray(2); v.getLocationInWindow(l); v.getLocationOnScreen(sc)
                    add = floatArrayOf((l[0] - sc[0]).toFloat(), (l[1] - sc[1]).toFloat())
                    downX = e.rawX; downY = e.rawY
                    val r = Runnable {
                        timer = null
                        val gate = ThothCommand.gate(true, HermesController.holdFieldBlocked())
                        if (gate == ThothHold.Gate.BLOCKED_FIELD) { // password / banking: the usual "AI is off" state, nothing opens
                            suppress = true; v.isPressed = false
                            Toast.makeText(v.context, HermesController.commandBlockedMessage(), Toast.LENGTH_SHORT).show()
                            return@Runnable
                        }
                        val ks = KeyboardSwitcher.getInstance()
                        if (ks.isShowingEmojiPalettes || ks.isShowingClipboardHistory) return@Runnable // letters only
                        val p = raw(e)
                        if (open(v, p[0], p[1])) { opened = true; v.parent?.requestDisallowInterceptTouchEvent(true); v.isPressed = false }
                    }
                    timer = r; main.postDelayed(r, ViewConfiguration.getLongPressTimeout().toLong())
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (opened) { val p = raw(e); session?.let { s -> handle(s, s.machine.move(p[0], p[1])) }; true }
                    else {
                        val dx = e.rawX - downX; val dy = e.rawY - downY
                        val slop = ViewConfiguration.get(v.context).scaledTouchSlop
                        if (timer != null && dx * dx + dy * dy > slop * slop) stopTimer() // a slide before the hold time is not a hold
                        suppress
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopTimer()
                    val was = opened; val sup = suppress
                    opened = false; suppress = false
                    val s = session
                    if (was && s != null) {
                        val p = raw(e)
                        handle(s, if (e.actionMasked == MotionEvent.ACTION_CANCEL) s.machine.cancelTouch() else s.machine.up(p[0], p[1]))
                        v.isPressed = false
                        true // the release belongs to the layer: no click on the Tools key
                    } else sup
                }
                else -> false
            }
        }
    }

    // ================================================================================================================
    // open / close
    // ================================================================================================================

    /** Opens the layer over the keys. (rawX, rawY) = the finger in window coordinates, null = opened without a finger (tap mode). */
    fun open(anchor: View, x: Float, y: Float): Boolean = openInternal(anchor, x, y, withFinger = true)

    /** Opens in tap mode (no finger down): used by the overflow menu chip. */
    fun openTapMode(anchor: View): Boolean = openInternal(anchor, 0f, 0f, withFinger = false)

    private fun openInternal(anchor: View, x: Float, y: Float, withFinger: Boolean): Boolean {
        if (session != null) return false
        val ctx = anchor.context
        val root = anchor.rootView
        val mkv = KeyboardSwitcher.getInstance().mainKeyboardView ?: return false
        HermesController.dismiss() // our Thoth row (if any) steps aside first
        val cfg = HermesSettings.commandConfig(ctx)
        val dm = ctx.resources.displayMetrics
        val ml = IntArray(2); mkv.getLocationInWindow(ml)
        val rs = IntArray(2); root.getLocationOnScreen(rs)
        val nav = androidx.core.view.ViewCompat.getRootWindowInsets(root)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        // same lift as the emoji / clipboard panels: nothing under Samsung's keyboard-switcher icon
        val lift = ThothNavGuard.wantedPadding(rs[1] + root.height, dm.heightPixels, nav, (40 * dm.density).toInt())
        val area = HoldBox(ml[0].toFloat(), ml[1].toFloat(), (ml[0] + mkv.width).toFloat(), (ml[1] + mkv.height - lift).toFloat())
        val bandH = dp(ctx, 22f)
        val grid = ThothCommand.grid(area, bandH)
        val screenW = root.width.toFloat().takeIf { it > 0 } ?: dm.widthPixels.toFloat()
        val px = -rs[0]; val py = -rs[1] // popup origin in window coordinates = top-left of the screen
        val itemH = dp(ctx, if (HermesSettings.commandHints(ctx)) 48f else 42f)
        val menuW = minOf(dp(ctx, 270f), screenW - dp(ctx, 8f))
        val gap = dp(ctx, 4f)
        val tileW = (area.r - area.l) / 10f

        val items = ThothCommand.resolve(cfg)
        val active = LinkedHashMap<Char, HoldBox>(); val inert = ArrayList<HoldBox>()
        grid.forEach { (c, b) -> if (items[c].orEmpty().isNotEmpty()) active[c] = b else inert.add(b) }
        val placements = HashMap<Char, ThothCommand.MenuPlacement>()
        fun placement(c: Char) = placements.getOrPut(c) {
            ThothCommand.placeMenu(grid.getValue(c), items[c].orEmpty().size, menuW, itemH, gap, screenW, py.toFloat(), dp(ctx, 4f))
        }
        val machine = CommandMachine(active, inert, { c -> placement(c).items }, ViewConfiguration.get(ctx).scaledTouchSlop.toFloat(), tileW * 0.18f, dp(ctx, 10f))
        val view = CommandView(ctx, area, grid, items, cfg, machine, ::placement, itemH, bandH, px, py)
        val pw = PopupWindow(view, dm.widthPixels, rs[1] + root.height, false)
        pw.isTouchable = true; pw.isFocusable = false; pw.isClippingEnabled = false; pw.setBackgroundDrawable(null)
        pw.isOutsideTouchable = false
        return try {
            pw.showAtLocation(root, Gravity.NO_GRAVITY, px, py)
            val s = Session(pw, view, machine)
            session = s
            if (withFinger) machine.openLayer(x, y) else { machine.openLayer(x, y); machine.up(x, y) } // tap mode = lifted at once, no slide
            view.invalidate()
            tick(view)
            true
        } catch (_: Exception) { false }
    }

    fun close() {
        val s = session ?: return
        session = null
        closedAt = SystemClock.uptimeMillis()
        s.machine.close()
        try { s.popup.dismiss() } catch (_: Exception) {}
    }

    private fun tick(v: View) {
        try { AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(v, HapticEvent.KEY_PRESS) } catch (_: Exception) {}
    }

    private fun handle(s: Session, out: CommandMachine.Out) {
        when (out) {
            CommandMachine.Out.None -> {}
            CommandMachine.Out.Changed -> { s.view.invalidate(); if (s.machine.openTile != null) tick(s.view) }
            CommandMachine.Out.Stay -> s.view.invalidate()
            CommandMachine.Out.Close -> close()
            is CommandMachine.Out.Run -> {
                val ctx = s.view.context
                val item = ThothCommand.itemsFor(HermesSettings.commandConfig(ctx), out.tile).getOrNull(out.index)
                close()
                if (item == null) return
                if (!ThothCommand.itemUsable(item, ThothPrivacy.isOffline())) {
                    Toast.makeText(ctx, ThothPrivacy.OFFLINE_MESSAGE, Toast.LENGTH_SHORT).show(); return
                }
                // after the popup is gone, so the row / preview the feature opens is not under the overlay
                main.post { HermesController.commandRun(item)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() } }
            }
        }
    }

    // ================================================================================================================
    // drawing + the layer's own touches (tap mode)
    // ================================================================================================================

    private class CommandView(
        ctx: Context, val area: HoldBox, val grid: Map<Char, HoldBox>, val items: Map<Char, List<CmdItem>>, val cfg: String,
        val machine: CommandMachine, val placement: (Char) -> ThothCommand.MenuPlacement, val itemH: Float, val bandH: Float,
        val px: Int, val py: Int,
    ) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val colors = Settings.getValues().mColors
        private val bg = colors.get(ColorType.MAIN_BACKGROUND)
        private val tileBg = colors.get(ColorType.KEY_BACKGROUND)
        private val tileText = colors.get(ColorType.KEY_TEXT)
        private val hintText = colors.get(ColorType.KEY_HINT_TEXT)
        private val accent = colors.get(ColorType.ACTION_KEY_BACKGROUND)
        private val onAccent = contrastOn(accent) // the theme's icon colour is white on a pale accent in light mode: pick by brightness
        private val menuBg = colors.get(ColorType.POPUP_KEYS_BACKGROUND)
        private val menuText = colors.get(ColorType.POPUP_KEY_TEXT)
        private val dimBg = colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)
        private val hints = HermesSettings.commandHints(ctx)
        private val state = HermesController.commandState()
        private val offline = ThothPrivacy.isOffline()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        init { contentDescription = "Command layer"; isClickable = true }

        private fun contrastOn(bg: Int): Int {
            val lum = 0.299 * ((bg shr 16) and 0xFF) + 0.587 * ((bg shr 8) and 0xFF) + 0.114 * (bg and 0xFF)
            return if (lum > 150) 0xFF10151A.toInt() else 0xFFFFFFFF.toInt()
        }

        private fun a(c: Int, alpha: Int) = (c and 0x00FFFFFF) or (alpha shl 24)

        private fun fit(text: String, maxW: Float, size: Float, bold: Boolean): Float {
            p.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            var s = size
            p.textSize = s
            while (p.measureText(text) > maxW && s > 6f * d) { s -= 0.5f * d; p.textSize = s }
            return s
        }

        override fun onDraw(c: Canvas) {
            c.translate(-px.toFloat(), -py.toFloat())
            // layer background over the keys
            p.style = Paint.Style.FILL; p.color = bg
            r.set(area.l, area.t, area.r, area.b); c.drawRoundRect(r, 10 * d, 10 * d, p)
            val open = machine.openTile
            for ((ch, b) in grid) {
                val its = items[ch].orEmpty()
                val activeTile = its.isNotEmpty()
                val usable = ThothCommand.tileUsable(its, offline)
                val sel = ch == open
                r.set(b.l + 2 * d, b.t + 3 * d, b.r - 2 * d, b.b - 3 * d)
                p.style = Paint.Style.FILL
                p.color = when { sel -> accent; !activeTile -> a(dimBg, 0x55); else -> tileBg }
                c.drawRoundRect(r, 8 * d, 8 * d, p)
                val cx = (b.l + b.r) / 2
                val letterColor = when { sel -> onAccent; !activeTile -> a(tileText, 0x44); !usable -> a(tileText, 0x70); else -> tileText }
                p.color = letterColor; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 19 * d; p.textAlign = Paint.Align.CENTER
                c.drawText(ch.toString(), cx, b.t + (b.b - b.t) * 0.50f, p)
                if (activeTile) {
                    val label = ThothCommand.tileLabelWithState(cfg, ch, state)
                    val fs = fit(label, (b.r - b.l) - 4 * d, 10 * d, false)
                    p.textSize = fs; p.typeface = Typeface.DEFAULT; p.color = if (sel) onAccent else if (!usable) a(hintText, 0x70) else a(tileText, 0xCC)
                    c.drawText(label, cx, b.t + (b.b - b.t) * 0.50f + 15 * d, p)
                }
            }
            // status band under the tiles (where the bottom row of keys is)
            p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT; p.textSize = 11 * d
            val msg = if (offline) ThothCommand.OFFLINE_NOTE + " \u2014 network items are greyed" else "Hold, slide to a letter, slide to an item, let go"
            p.color = if (offline) accent else a(hintText, 0xDD)
            val fs = fit(msg, (area.r - area.l) - 12 * d, 11 * d, offline)
            p.textSize = fs
            c.drawText(msg, (area.l + area.r) / 2, area.b - bandH * 0.32f, p)

            if (open != null) drawMenu(c, open)
            p.textAlign = Paint.Align.LEFT
        }

        private fun drawMenu(c: Canvas, tile: Char) {
            val its = items[tile].orEmpty()
            val pl = placement(tile)
            val m = pl.box
            p.style = Paint.Style.FILL; p.color = menuBg
            r.set(m.l, m.t, m.r, m.b)
            c.drawRoundRect(r, 12 * d, 12 * d, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = a(menuText, 0x33)
            c.drawRoundRect(r, 12 * d, 12 * d, p)
            p.style = Paint.Style.FILL
            its.forEachIndexed { i, it ->
                val b = pl.items[i]
                val vl = maxOf(b.l, m.l); val vt = maxOf(b.t, m.t); val vr = minOf(b.r, m.r); val vb = minOf(b.b, m.b)
                val usable = ThothCommand.itemUsable(it, offline)
                val on = machine.hoverItem == i && usable
                if (on) { p.color = accent; r.set(vl + 3 * d, vt + 2 * d, vr - 3 * d, vb - 2 * d); c.drawRoundRect(r, 9 * d, 9 * d, p) }
                val tc = if (on) onAccent else if (usable) menuText else a(menuText, 0x66)
                val label = ThothCommand.labelFor(it, state)
                val maxW = vr - vl - 24 * d
                p.textAlign = Paint.Align.LEFT; p.color = tc
                p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 15 * d
                val shown = TextUtils.ellipsize(label, android.text.TextPaint(p), maxW, TextUtils.TruncateAt.END).toString()
                if (hints) {
                    c.drawText(shown, vl + 12 * d, vt + (vb - vt) * 0.44f, p)
                    p.typeface = Typeface.DEFAULT; p.textSize = 11 * d; p.color = if (on) a(onAccent, 0xDD) else a(hintText, if (usable) 0xFF else 0x66)
                    val hint = TextUtils.ellipsize(ThothCommand.hintFor(it, state), android.text.TextPaint(p), maxW, TextUtils.TruncateAt.END).toString()
                    c.drawText(hint, vl + 12 * d, vt + (vb - vt) * 0.80f, p)
                } else {
                    c.drawText(shown, vl + 12 * d, vt + (vb - vt) * 0.62f, p)
                }
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val s = session ?: return true
            if (s.machine.phase == CommandMachine.Phase.HOLD) return true // the Tools-key finger owns the gesture
            val x = e.x + px; val y = e.y + py
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> handle(s, s.machine.down(x, y))
                MotionEvent.ACTION_MOVE -> handle(s, s.machine.move(x, y))
                MotionEvent.ACTION_UP -> handle(s, s.machine.up(x, y))
                MotionEvent.ACTION_CANCEL -> handle(s, s.machine.cancelTouch())
            }
            return true
        }
    }
}
