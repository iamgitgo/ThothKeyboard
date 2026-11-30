// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.os.Handler
import android.os.Looper
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.utils.prefs

/**
 * Thoth number-row quick switch (11-30). ONE setting, three doors:
 *  1. hold ?123 -> small popup "Number row: ON/OFF", release over it to toggle ([HoldKey.NUMBER_ROW]);
 *  2. a chip on the ?123 page chip row ([ThothHold.NUMBER_ROW_CHIP]);
 *  3. the Command layer N tile ([Act.NUMBER_ROW], same shared map as the cheat sheet and the letter holds).
 * All three read and write HeliBoard's own "Show number row" preference ([PREF], Settings > Preferences), so the state is
 * the same everywhere and survives restarts. Nothing here builds a row: HeliBoard's layout code does that.
 *
 * Pure part (this object, JVM tests in ThothNumberRowTest): preference access through lambdas, wording, hold-vs-slide rule.
 * Android part: [ThothNumberRowGlue].
 */
object ThothNumberRow {
    /** HeliBoard's Settings.PREF_SHOW_NUMBER_ROW (kept as a literal so this stays Android-free; a test pins the value). */
    const val PREF = "show_number_row"
    /** HeliBoard's Defaults.PREF_SHOW_NUMBER_ROW. */
    const val DEFAULT = false

    fun isOn(read: (String) -> Boolean?): Boolean = read(PREF) ?: DEFAULT

    fun set(write: (String, Boolean) -> Unit, on: Boolean) = write(PREF, on)

    /** Flips the stored value; returns the NEW state. */
    fun toggle(read: (String) -> Boolean?, write: (String, Boolean) -> Unit): Boolean {
        val now = !isOn(read)
        set(write, now)
        return now
    }

    fun word(on: Boolean) = if (on) "ON" else "OFF"

    /** Hold-menu item: the current state, with a tick when the row is on. */
    fun holdLabel(on: Boolean) = (if (on) "\u2713 " else "") + "Number row: " + word(on)

    /** ?123 page chip. */
    fun chipLabel(on: Boolean) = "Number row: " + word(on)

    /** Command layer item (the cheat sheet shows only the part before the colon). */
    fun commandLabel(on: Boolean) = "Number row: " + word(on)

    /** Toast after a toggle, same words from every door. */
    fun toast(on: Boolean) = if (on) "Number row ON" else "Number row OFF"

    // ---- ?123 hold vs slide ----

    /**
     * HeliBoard lets you press ?123, slide onto a symbol and release (types it, returns to letters). The hold menu must never
     * steal that: it opens only if the finger has stayed within [slopPx] of where it went down for the whole hold time.
     */
    fun holdStill(dx: Float, dy: Float, slopPx: Float): Boolean = dx * dx + dy * dy <= slopPx * slopPx

    /**
     * May the ?123 press start the hold timer at all?
     * [fromLetters] = this very press switched the keyboard from the letters page to the symbols page (HeliBoard switches on
     * press); a press on the symbols page's own ABC key does not qualify (not required).
     * [numpadLongPress] = HeliBoard's own "long press ?123 for numpad" option is on: it keeps the key, our menu stays out.
     */
    fun mayStartHold(switchOn: Boolean, fromLetters: Boolean, numpadLongPress: Boolean) = switchOn && fromLetters && !numpadLongPress

    /** The ?123 hold never needs the "field is blocked" check: the row is a layout setting, not a feature that reads text. */
    fun holdIgnoresBlockedField() = true
}

/** Android side: reads and writes the shared preference and rebuilds the open keyboard. */
object ThothNumberRowGlue {
    private val main = Handler(Looper.getMainLooper())

    fun isOn(c: Context): Boolean = ThothNumberRow.isOn { c.prefs().takeIf { p -> p.contains(it) }?.getBoolean(it, ThothNumberRow.DEFAULT) }

    /**
     * Flips the setting, rebuilds the keyboard right away (no app restart) and returns the new state.
     * [backToLetters]: true = the hold menu (the press switched to ?123 on the way in, go back to letters);
     * false = chip / Command layer: stay on the page you are on (the ?123 page keeps its chip row).
     */
    fun toggle(c: Context, backToLetters: Boolean): Boolean {
        val p = c.prefs()
        val now = ThothNumberRow.toggle({ if (p.contains(it)) p.getBoolean(it, ThothNumberRow.DEFAULT) else null }) { k, v -> p.edit().putBoolean(k, v).apply() }
        applyNow(backToLetters)
        return now
    }

    /** HeliBoard rebuilds the layout from Settings values (reloaded by the preference listener); we only ask for the reload. */
    private fun applyNow(backToLetters: Boolean) {
        main.post {
            val ks = KeyboardSwitcher.getInstance()
            if (!backToLetters && ks.isShowingKeyboardId(helium314.keyboard.keyboard.KeyboardElement.SYMBOLS, helium314.keyboard.keyboard.KeyboardElement.SYMBOLS_SHIFTED))
                ks.saveKeyboardState() // loadKeyboard restores it: the ?123 page stays open and re-shows its chip row
            ks.reloadKeyboard()
        }
    }

}
