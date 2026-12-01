// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings

/**
 * v2 build C: panel navigation that never depends on the bottom-left corner of the screen
 * (Samsung draws its keyboard-switcher icon in the navigation bar there).
 *  - [addBackButton]: an "ABC" key at the START of the emoji / clipboard header strip (top-left, never covered).
 *  - [onBackDown] / [onBackUp]: the system Back gesture / key closes the open panel first (voice bar, Thoth row, emoji, clipboard)
 *    and only hides the keyboard when nothing is open.
 */
object ThothPanels {
    private const val TAG_BACK = "thoth_abc_back"

    /** Adds the ABC key as the first child of a header [strip] (once). [onBack] returns to the letter keyboard. */
    fun addBackButton(strip: LinearLayout, onBack: () -> Unit) {
        if (strip.findViewWithTag<TextView>(TAG_BACK) != null) return
        val ctx: Context = strip.context
        val density = ctx.resources.displayMetrics.density
        val colors = Settings.getValues().mColors
        val b = TextView(ctx).apply {
            tag = TAG_BACK
            text = "ABC"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = "Back to letters"
            setTextColor(colors.get(ColorType.KEY_TEXT))
            background = GradientDrawable().apply {
                cornerRadius = 8 * density
                setColor(colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND))
            }
            isClickable = true
            setOnClickListener { onBack() }
            layoutParams = LinearLayout.LayoutParams((60 * density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                setMargins((6 * density).toInt(), (5 * density).toInt(), (6 * density).toInt(), (5 * density).toInt())
            }
        }
        strip.addView(b, 0)
    }

    private fun panelOpen(): Boolean {
        val ks = KeyboardSwitcher.getInstance()
        return ks.isShowingEmojiPalettes || ks.isShowingClipboardHistory
    }

    /** Back DOWN: claim the event when something of ours can be closed (the actual close happens on UP). */
    fun onBackDown(ime: LatinIME): Boolean = ThothCommandLayer.isOpen || ThothIdeaPanel.isOpen || ThothVoice.isListening || HermesController.isOpen || panelOpen()

    /** Back UP: close the topmost thing. Returns true when it handled the Back. */
    fun onBackUp(ime: LatinIME): Boolean {
        if (ThothCommandLayer.isOpen) { ThothCommandLayer.close(); return true } // Command layer: Back closes it first
        if (ThothIdeaPanel.isOpen) { ThothIdeaPanel.close(); return true } // Ideas list: Back closes it first (the Idea Bar row stays)
        if (ThothVoice.isListening) { ThothVoice.cancel(); return true }
        if (HermesController.isOpen) { HermesController.dismiss(); return true }
        if (panelOpen()) {
            ime.onCodeInput(KeyCode.ALPHA, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false)
            return true
        }
        return false
    }
}

/**
 * v2 build C: keeps a full-height panel (emoji, clipboard) out of the system navigation bar.
 * Samsung draws its keyboard-switcher icon there; a bottom row that reaches the screen edge ends up underneath it.
 * After every layout the panel's bottom edge is compared with the top of the navigation bar (taken from the window insets);
 * any overlap becomes extra bottom padding. If the system already keeps the panel clear, nothing is added.
 */
object ThothNavGuard {
    private val guarded = java.util.WeakHashMap<android.view.View, Boolean>()

    fun guard(panel: android.view.View) {
        if (guarded.put(panel, true) != null) return
        panel.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.post { adjust(v) } }
        panel.post { adjust(panel) }
        panel.postDelayed({ adjust(panel) }, 400)
    }

    /** Extra bottom padding needed for a panel whose bottom is [panelBottom] with [navTop] as the nav bar top; pure maths for tests. */
    fun neededPadding(currentPadding: Int, panelBottom: Int, navTop: Int): Int =
        maxOf(0, currentPadding + (panelBottom - navTop))

    private fun adjust(v: android.view.View) {
        if (!v.isShown) return
        // v2e: FIXED, idempotent padding (a measured one fed back into wrap_content and grew without bound).
        // When the IME window reaches the very bottom of the screen (Samsung draws its switcher icon there),
        // keep CLEAR_DP free minus whatever the system already reports as navigation inset. Otherwise 0.
        val root = v.rootView
        val wi = androidx.core.view.ViewCompat.getRootWindowInsets(v)
        val nav = wi?.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val rl = IntArray(2); root.getLocationOnScreen(rl)
        val dm = v.resources.displayMetrics
        val want = wantedPadding(rl[1] + root.height, dm.heightPixels, nav, (CLEAR_DP * dm.density).toInt())
        // Container padding does not move the bottom row (the panel measures itself to a fixed height), so lift the row itself.
        val row = v.findViewById<android.view.View>(helium314.keyboard.latin.R.id.bottom_row_keyboard)
        row?.translationY = -want.toFloat()
    }

    private const val CLEAR_DP = 40

    fun wantedPadding(windowBottomOnScreen: Int, displayHeight: Int, navInset: Int, clearPx: Int): Int =
        if (windowBottomOnScreen >= displayHeight - 2) maxOf(0, clearPx - navInset) else 0
}
