// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.latin.utils.prefs

/**
 * Quick key-height control (12-16): hold ?123 > Height, Command layer H > Height, Settings > Typing > Key height.
 * Pure logic only (tested in ThothHeightTest). Two remembered sizes: apps WITHOUT a row use HeliBoard's own
 * "keyboard_height_scale" preference; apps WITH an app row use [AppRowProfiles.Config.rowScale] (saved in app_rows_cfg).
 * Steps of 5%, 70%..120%.
 */
object ThothHeight {
    const val MIN = 0.70f
    const val MAX = 1.20f
    private const val PER_UNIT = 20 // 5% steps

    fun clamp(v: Float): Float = v.coerceIn(MIN, MAX)

    /** Whole percent for display and saving (0.94 -> 94). */
    fun percent(v: Float): Int = Math.round(v * 100f)

    /** One tap on + (dir 1) or - (dir -1): moves to the next 5% mark (0.94 + -> 0.95, 0.94 - -> 0.90), kept inside 70%..120%. */
    fun step(cur: Float, dir: Int): Float {
        val x = cur.toDouble() * PER_UNIT
        val n = if (dir > 0) Math.floor(x + 1e-3) + 1 else Math.ceil(x - 1e-3) - 1
        return clamp((n / PER_UNIT).toFloat())
    }

    fun canStep(cur: Float, dir: Int): Boolean = if (dir > 0) cur < MAX - 1e-3f else cur > MIN + 1e-3f

    /** Which scale the keys get: with a row = the remembered row size (or the plain size when none was set), else the plain size. */
    fun scaleFor(hasRow: Boolean, plain: Float, rowScale: Float?): Float = if (hasRow) (rowScale ?: plain) else plain

    /** The bar's caption: which of the two sizes is being edited. */
    fun caption(hasRow: Boolean) = if (hasRow) "App with row" else "App without row" // short: the bar must fit next to the close button

    /** One-time migration: "Row adds no height" turned OFF (the caller stores the done-flag). Returns the config to use. */
    fun migrateKeepOff(c: AppRowProfiles.Config, alreadyDone: Boolean): AppRowProfiles.Config =
        if (alreadyDone) c else c.copy(keepTotalHeight = false)

    fun withRowScale(c: AppRowProfiles.Config, v: Float?): AppRowProfiles.Config = c.copy(rowScale = v?.let { clamp(it) })
}

/** Android side: reads / writes the two sizes and rebuilds the open keyboard. Layout only: no text is read, so no field is blocked. */
object ThothHeightGlue {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** True when the field in front of you has an app row (so the bar edits the row size). */
    fun hasRow(): Boolean = ThothAppRows.current != null

    private fun plainKey(c: android.content.Context): String {
        val landscape = c.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val folded = helium314.keyboard.latin.utils.FoldableUtils.isFolded
        return helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings(
            helium314.keyboard.latin.settings.Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX,
            helium314.keyboard.latin.settings.findIndexOfDefaultSetting(landscape, folded), 2)
    }

    /** The size now in force for the chosen kind of app (the row size falls back to the plain size until it is set). */
    fun get(c: android.content.Context, withRow: Boolean): Float {
        val plain = c.prefs().getFloat(plainKey(c), AppRowProfiles.DEFAULT_HEIGHT_SCALE)
        return ThothHeight.scaleFor(withRow, plain, ThothAppRows.config(c).rowScale)
    }

    fun set(c: android.content.Context, withRow: Boolean, v: Float) {
        val s = ThothHeight.clamp(v)
        if (withRow) ThothAppRows.save(c, ThothHeight.withRowScale(ThothAppRows.config(c), s))
        else c.prefs().edit().putFloat(plainKey(c), s).apply() // HeliBoard's own pref: its listener reloads the settings values
    }

    /** Reset = the default size; for the row size that means "same as the plain size" again. */
    fun reset(c: android.content.Context, withRow: Boolean) {
        if (withRow) ThothAppRows.save(c, ThothHeight.withRowScale(ThothAppRows.config(c), null))
        else c.prefs().edit().putFloat(plainKey(c), AppRowProfiles.DEFAULT_HEIGHT_SCALE).apply()
    }

    /** Rebuilds the keyboard now (live resize). [keepPage] = stay on the ?123 page if that is where you are. */
    fun apply(keepPage: Boolean) {
        main.post {
            val ks = helium314.keyboard.keyboard.KeyboardSwitcher.getInstance()
            if (keepPage && ks.isShowingKeyboardId(helium314.keyboard.keyboard.KeyboardElement.SYMBOLS, helium314.keyboard.keyboard.KeyboardElement.SYMBOLS_SHIFTED)) ks.saveKeyboardState()
            ks.reloadKeyboard()
        }
    }
}
