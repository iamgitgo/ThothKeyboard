// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings

/**
 * Thoth hold-menus (11-29): Android glue. [HoldMachine] / [ThothHold] (pure, tested) decide; this draws the popup above the
 * key and starts the chosen item through [HermesController.holdSelect]. Nothing here reads text, logs, or touches the network:
 * every item runs the existing feature with its existing gates (ThothPrivacy, blocked fields, kill switch).
 *
 * Two entry paths share one popup:
 *  - keyboard keys (space, bottom mic): PointerTracker asks [openFromKey] when its long-press timer fires and forwards the
 *    finger with [onKeyMove] / [onKeyUp];
 *  - strip views (AI, clipboard slot, Snippets): [attachStrip] installs a touch listener that runs its own [HoldMachine].
 * Coordinates are WINDOW coordinates of the anchor view, so item boxes can be computed without waiting for layout.
 */
object ThothHoldMenu {
    private val main = Handler(Looper.getMainLooper())

    private class Session(
        val key: HoldKey, val machine: HoldMachine, val items: List<HoldItem>, val offline: Boolean,
        val popup: PopupWindow, val views: List<TextView>, val addX: Int, val addY: Int, val accent: Int, val onAccent: Int, val bg: Int, val text: Int,
    )
    private var session: Session? = null

    val active get() = session != null

    // ---- switch cache (so onDraw never reads preferences) ----
    @Volatile private var switches: Map<HoldKey, Boolean> = emptyMap()
    @Volatile private var dotsEnabled = false // Amit 11-29: hint dots are OFF unless Settings > Hold actions > Show hold hint dots is on
    fun refreshSwitches(c: Context) { switches = HoldKey.entries.associateWith { HermesSettings.holdOn(c, it) }; dotsEnabled = HermesSettings.holdDotsOn(c) }
    fun switchOn(key: HoldKey) = switches[key] ?: true
    /** True only when the user switched the hint dots on. */
    fun dotsShown() = dotsEnabled

    private fun dp(c: Context, n: Int) = (n * c.resources.displayMetrics.density).toInt()

    // ================================================================================================================
    // keyboard keys (space, mic)
    // ================================================================================================================

    private fun keyFor(code: Int): HoldKey? = when (code) {
        Constants.CODE_SPACE -> HoldKey.SPACE
        KeyCode.HERMES_MIC -> HoldKey.MIC
        KeyCode.SYMBOL_ALPHA -> HoldKey.NUMBER_ROW // only reached from PointerTracker's ?123 hook (it checks the press came from the letters page)
        else -> null
    }

    /** Keys that draw the corner hint dot (not ?123: the same key is ABC on the symbols page, where there is no hold). */
    @JvmStatic fun hasHold(code: Int): Boolean = dotsEnabled && (keyFor(code)?.takeIf { it != HoldKey.NUMBER_ROW }?.let { switchOn(it) } ?: false)

    /** Hold time for the PointerTracker timer; <= 0 = no hold on this key (switch off) so the stock behaviour stays. */
    @JvmStatic fun holdMsFor(code: Int, baseMs: Int): Long {
        val key = keyFor(code) ?: return -1
        if (!switchOn(key)) return -1
        return ThothHold.holdMs(key, baseMs.toLong())
    }

    /**
     * PointerTracker's long-press timer fired on [code]. True = the menu is open and PointerTracker must stop treating the
     * touch as a key press (and forward move / up to us). False = stock behaviour continues (switch off, blocked field, dictating).
     * (keyX..) = key rect and (touchX, touchY) the finger, all in [view] coordinates.
     */
    @JvmStatic fun openFromKey(view: View, code: Int, keyX: Int, keyY: Int, keyW: Int, keyH: Int, touchX: Int, touchY: Int): Boolean {
        val key = keyFor(code) ?: return false
        if (session != null) return false
        val ctx = view.context
        val gate = ThothHold.gateFor(key, HermesSettings.holdOn(ctx, key), if (key == HoldKey.NUMBER_ROW) false else HermesController.holdFieldBlocked())
        if (gate != ThothHold.Gate.OPEN) return false
        if (key == HoldKey.MIC && ThothVoice.isListening) return false // a tap stops dictation; no menu while it listens
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val keyBox = HoldBox((loc[0] + keyX).toFloat(), (loc[1] + keyY).toFloat(), (loc[0] + keyX + keyW).toFloat(), (loc[1] + keyY + keyH).toFloat())
        val m = HoldMachine(holdMs = 0, slopPx = slopPx(ctx), quickDefault = key == HoldKey.SPACE)
        m.down(0, (loc[0] + touchX).toFloat(), (loc[1] + touchY).toFloat())
        m.timer(0) // holdMs = 0: the platform timer already fired
        return show(view, key, keyBox, m, loc[0], loc[1])
    }

    /** PointerTracker: is a ?123 hold even allowed to start (switch on, press came from letters, numpad long press off)? */
    @JvmStatic fun q123HoldMs(baseMs: Int, fromLetters: Boolean, numpadLongPress: Boolean): Long {
        if (!ThothNumberRow.mayStartHold(switchOn(HoldKey.NUMBER_ROW), fromLetters, numpadLongPress)) return -1
        return ThothHold.holdMs(HoldKey.NUMBER_ROW, baseMs.toLong())
    }

    /** PointerTracker: finger still on the key (within the slop) after the hold time? Any slide before that keeps stock behaviour. */
    @JvmStatic fun q123Still(dx: Int, dy: Int, density: Float): Boolean = ThothNumberRow.holdStill(dx.toFloat(), dy.toFloat(), ThothSlide.SLOP_DP * density)

    @JvmStatic fun onKeyMove(x: Int, y: Int) {
        val s = session ?: return
        s.machine.move(0, (x + s.addX).toFloat(), (y + s.addY).toFloat())
        highlight(s)
    }

    @JvmStatic fun onKeyUp(x: Int, y: Int) {
        val s = session ?: return
        finish(s, s.machine.up(0, (x + s.addX).toFloat(), (y + s.addY).toFloat()))
    }

    @JvmStatic fun cancel() { session?.let { finish(it, it.machine.cancel()) } }

    private fun slopPx(c: Context) = ViewConfiguration.get(c).scaledTouchSlop.toFloat()

    // ================================================================================================================
    // strip views (AI, clipboard slot, snippets)
    // ================================================================================================================

    /** [keyOf] is asked on every touch (the slot may be Clipboard or something else); null = no hold on that touch. */
    fun attachStrip(view: View, keyOf: () -> HoldKey?) {
        var machine: HoldMachine? = null
        var current: HoldKey? = null
        var timer: Runnable? = null
        var add = intArrayOf(0, 0)
        fun stopTimer() { timer?.let { main.removeCallbacks(it) }; timer = null }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    stopTimer(); machine = null
                    val key = keyOf() ?: return@setOnTouchListener false
                    if (!switchOn(key)) return@setOnTouchListener false
                    if (ThothHold.gate(true, HermesController.holdFieldBlocked()) != ThothHold.Gate.OPEN) return@setOnTouchListener false
                    current = key
                    val base = ViewConfiguration.getLongPressTimeout().toLong()
                    val m = HoldMachine(ThothHold.holdMs(key, base), slopPx(v.context), quickDefault = false)
                    machine = m
                    run { val l = IntArray(2); val sc = IntArray(2); v.getLocationInWindow(l); v.getLocationOnScreen(sc); add = intArrayOf(l[0] - sc[0], l[1] - sc[1]) }
                    m.down(SystemClock.uptimeMillis(), e.rawX + add[0], e.rawY + add[1])
                    val r = Runnable {
                        if (m.timer(SystemClock.uptimeMillis()) == HoldMachine.Out.OpenMenu) {
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            v.isPressed = false
                            val loc = IntArray(2); v.getLocationInWindow(loc)
                            val scr = IntArray(2); v.getLocationOnScreen(scr)
                            val box = HoldBox(loc[0].toFloat(), loc[1].toFloat(), (loc[0] + v.width).toFloat(), (loc[1] + v.height).toFloat())
                            if (!show(v, key, box, m, loc[0] - scr[0], loc[1] - scr[1])) machine = null
                        }
                    }
                    timer = r; main.postDelayed(r, m.holdMs)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val m = machine ?: return@setOnTouchListener false
                    val s = session
                    if (s != null && s.machine === m) {
                        m.move(SystemClock.uptimeMillis(), e.rawX + add[0], e.rawY + add[1]); highlight(s); true
                    } else {
                        if (m.move(SystemClock.uptimeMillis(), e.rawX + add[0], e.rawY + add[1]) == HoldMachine.Out.Slide) { stopTimer(); machine = null }
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopTimer()
                    val m = machine; machine = null
                    val s = session
                    if (m != null && s != null && s.machine === m) {
                        finish(s, if (e.actionMasked == MotionEvent.ACTION_CANCEL) m.cancel() else m.up(SystemClock.uptimeMillis(), e.rawX + add[0], e.rawY + add[1]))
                        v.isPressed = false
                        true // the release belongs to the menu: no click on the key
                    } else false
                }
                else -> false
            }
        }
    }

    // ================================================================================================================
    // popup
    // ================================================================================================================

    private fun show(view: View, key: HoldKey, keyBox: HoldBox, m: HoldMachine, addX: Int, addY: Int): Boolean {
        val ctx = view.context
        val colors = Settings.getValues().mColors
        val bg = colors.get(ColorType.POPUP_KEYS_BACKGROUND)
        val text = colors.get(ColorType.POPUP_KEY_TEXT)
        val accent = colors.get(ColorType.ACTION_KEY_BACKGROUND)
        val onAccent = colors.get(ColorType.ACTION_KEY_ICON)
        val offline = ThothPrivacy.isOffline()
        val items = ThothHold.itemsWhenLocked(key, ThothHold.labelled(key, HermesController.holdLabelState()), ThothLockGuard.locked(ctx)) // Idea Bar hidden while locked
        val itemH = dp(ctx, 46); val pad = dp(ctx, 4)
        val width = maxOf(dp(ctx, 270), (keyBox.r - keyBox.l).toInt())
        val total = items.size * itemH + 2 * pad
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { cornerRadius = dp(ctx, 14).toFloat(); setColor(bg); setStroke(dp(ctx, 1), withAlpha(text, 0x33)) }
            elevation = dp(ctx, 8).toFloat()
        }
        val views = ArrayList<TextView>()
        // first item sits at the bottom, next to the thumb; the list reads upward
        val boxes = arrayOfNulls<HoldBox>(items.size)
        val rootW = view.rootView.width.takeIf { it > 0 } ?: (keyBox.r.toInt() + width)
        val px = (((keyBox.l + keyBox.r) / 2 - width / 2).toInt()).coerceIn(dp(ctx, 4), (rootW - width - dp(ctx, 4)).coerceAtLeast(dp(ctx, 4)))
        val py = (keyBox.t - total - dp(ctx, 6)).toInt()
        for (j in items.indices.reversed()) { // j = display position from the top = items.size-1-index
            val idx = items.size - 1 - j
            val it = items[idx]
            val usable = ThothHold.itemUsable(it, offline)
            val tv = TextView(ctx).apply {
                this.text = it.label; textSize = 16f; setTextColor(text); typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(ctx, 14), 0, dp(ctx, 14), 0); setSingleLine()
                alpha = if (usable) 1f else 0.4f
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, itemH)
            }
            // display order top -> bottom is items.size-1 .. 0
            views.add(0, tv)
            boxes[idx] = HoldBox(px.toFloat(), (py + pad + j * itemH).toFloat(), (px + width).toFloat(), (py + pad + (j + 1) * itemH).toFloat())
        }
        // views list is now in display order (top first); add to the layout in that order, keep index mapping via boxes
        val byIndex = arrayOfNulls<TextView>(items.size)
        views.forEachIndexed { disp, tv -> root.addView(tv); byIndex[items.size - 1 - disp] = tv }
        m.setItemBoxes(boxes.map { it!! })
        val pw = PopupWindow(root, width, total, false)
        pw.isTouchable = false; pw.isFocusable = false; pw.isClippingEnabled = false
        pw.setBackgroundDrawable(null)
        return try {
            pw.showAtLocation(view.rootView, Gravity.NO_GRAVITY, px, py)
            val s = Session(key, m, items, offline, pw, byIndex.map { it!! }, addX, addY, accent, onAccent, bg, text)
            session = s
            highlight(s)
            true
        } catch (_: Exception) { false }
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    private fun highlight(s: Session) {
        s.views.forEachIndexed { i, tv ->
            val on = s.machine.hover == i && ThothHold.itemUsable(s.items[i], s.offline)
            tv.background = if (on) GradientDrawable().apply { cornerRadius = tv.resources.displayMetrics.density * 10; setColor(s.accent) } else null
            tv.setTextColor(if (on) s.onAccent else s.text)
        }
    }

    private fun finish(s: Session, out: HoldMachine.Out) {
        if (session !== s) return
        session = null
        s.popup.dismiss()
        val ctx = s.popup.contentView.context
        when (out) {
            is HoldMachine.Out.Select -> {
                val item = s.items[out.index]
                if (!ThothHold.itemUsable(item, s.offline)) { Toast.makeText(ctx, ThothPrivacy.OFFLINE_MESSAGE, Toast.LENGTH_SHORT).show(); return }
                HermesController.holdSelect(item.id)?.let { Toast.makeText(ctx, it, Toast.LENGTH_SHORT).show() }
            }
            HoldMachine.Out.Quick -> if (s.key == HoldKey.SPACE) ThothLang.toggle() // exactly the old long-press: English <-> Hinglish
            else -> {}
        }
    }

    // ================================================================================================================
    // corner hint dots (Gboard style): keys draw it in onDrawKey, strip views use a foreground drawable
    // ================================================================================================================

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Called from KeyboardView.onDrawKey after the key is drawn; draws nothing for keys without a hold menu. */
    @JvmStatic fun drawKeyDot(canvas: Canvas, code: Int, keyW: Int, density: Float) {
        if (!hasHold(code)) return
        dotPaint.color = withAlpha(Settings.getValues().mColors.get(ColorType.KEY_HINT_TEXT), 0xB0)
        canvas.drawCircle(keyW - 7f * density, 7f * density, 2.4f * density, dotPaint)
    }

    /** Small corner dot for strip views; [color] decided by the strip (accent pill uses the on-accent colour). */
    class DotDrawable(private val density: Float, color: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        var shown = true
        fun setDotColor(c: Int) { p.color = c; invalidateSelf() }
        override fun draw(canvas: Canvas) { if (shown) canvas.drawCircle(bounds.right - 7f * density, bounds.top + 7f * density, 2.4f * density, p) }
        override fun setAlpha(alpha: Int) { p.alpha = alpha }
        override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    fun dotColor(): Int = withAlpha(Settings.getValues().mColors.get(ColorType.KEY_HINT_TEXT), 0xB0)
}
