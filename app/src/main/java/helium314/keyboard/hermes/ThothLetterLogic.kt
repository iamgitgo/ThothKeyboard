// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth letter holds (11-29): hold ANY mapped letter in normal typing, slide to an item, release to run it.
 * Pure logic, no Android classes (JVM tests in ThothLetterHoldTest). The Android glue is [ThothLetterHold].
 *
 * The map is the Command layer's map ([ThothCommand.resolve]): ONE source of truth, never copied here.
 *
 * TYPING FEEL IS THE TOP PRIORITY, so the state machine is deliberately conservative:
 *  - its own timer (not HeliBoard's long-press timer): ~500 ms to open (350..800 in settings), a cue at 70% of that;
 *  - FAST-TYPING GUARD: a key pressed or released within the last [Settings.guardMs] before this press = plain tap, no menu;
 *  - SIDEWAYS SLOP: a finger that moves more than the slop before the menu opens (glide typing, cursor slide) never opens one;
 *  - NEVER LOSE THE LETTER: once the menu is open, release on the original key, on empty space or outside = the letter types
 *    (the tracker is told "not consumed"); only a release ON an item runs it.
 */
object ThothLetterLogic {
    const val HOLD_DEFAULT = 500
    const val HOLD_MIN = 350
    const val HOLD_MAX = 800
    const val GUARD_DEFAULT = 350
    const val GUARD_MIN = 150
    const val GUARD_MAX = 800
    /** The key lights up at this share of the hold time, so the menu is felt before it appears. */
    const val CUE_PERCENT = 70
    /** Finger travel (dp) before the hold time that means "this is a glide / slide, not a hold". */
    const val SLOP_DP = 12f
    const val ROW_DP = 48f
    const val MENU_W_DP = 232f

    fun clampHold(ms: Int) = ms.coerceIn(HOLD_MIN, HOLD_MAX)
    fun clampGuard(ms: Int) = ms.coerceIn(GUARD_MIN, GUARD_MAX)
    fun cueAfter(holdMs: Long): Long = holdMs * CUE_PERCENT / 100

    /** The A..Z letter of a key code (any case), or null for every other key (digits, punctuation, space, accents...). */
    fun letterOf(code: Int): Char? = if ((code in 'A'.code..'Z'.code) || (code in 'a'.code..'z'.code)) code.toChar().uppercaseChar() else null

    /** Everything the settings page stores. The master switch is OFF on the first build (Amit turns it on after trying it). */
    data class Settings(
        val master: Boolean = false,
        val holdMs: Int = HOLD_DEFAULT,
        val guardMs: Int = GUARD_DEFAULT,
        val offLetters: Set<Char> = emptySet(),
        /** 'Accents instead of features in Spanish mode' (default on). */
        val accentsInSpanish: Boolean = true,
    )

    /** One-tap Panic off: only the master switch changes; every other choice is kept. */
    fun panicOff(s: Settings) = s.copy(master = false)

    fun parseOff(raw: String?): Set<Char> = raw.orEmpty().uppercase().filter { it in 'A'..'Z' }.toSet()
    fun serializeOff(s: Set<Char>): String = s.filter { it in 'A'..'Z' }.sorted().joinToString("")

    enum class Gate { OPEN, NOT_A_LETTER, MASTER_OFF, LETTER_OFF, NO_ITEMS, SPANISH_ACCENTS, BLOCKED_FIELD }

    /**
     * Does a hold on [code] belong to the feature menu? Anything but OPEN keeps HeliBoard's stock behaviour for that key
     * (accent popup, nothing for letters without one). [itemCount] = items the shared map has for that letter,
     * [spanishHere] = per-app Spanish chat mode is on, [fieldBlocked] = password / payment / banking field or app.
     */
    fun gate(s: Settings, code: Int, itemCount: Int, spanishHere: Boolean, fieldBlocked: Boolean): Gate {
        val letter = letterOf(code) ?: return Gate.NOT_A_LETTER
        return when {
            !s.master -> Gate.MASTER_OFF
            letter in s.offLetters -> Gate.LETTER_OFF
            itemCount <= 0 -> Gate.NO_ITEMS
            spanishHere && s.accentsInSpanish -> Gate.SPANISH_ACCENTS
            fieldBlocked -> Gate.BLOCKED_FIELD
            else -> Gate.OPEN
        }
    }

    /** Index of the item under (x, y), boxes widened sideways by [tol]; null = not on an item. */
    fun itemAt(items: List<HoldBox>, x: Float, y: Float, tol: Float): Int? =
        items.indexOfFirst { HoldBox(it.l - tol, it.t, it.r + tol, it.b).contains(x, y) }.takeIf { it >= 0 }

    /**
     * Menu next to the pressed key: above it (first item touching the key, so the thumb is not covering it), flipped below
     * when there is no room, clamped to the screen edges. Same geometry as the Command layer's tile menus.
     */
    fun place(key: HoldBox, n: Int, screenW: Float, screenTop: Float, density: Float): ThothCommand.MenuPlacement =
        ThothCommand.placeMenu(key, n, MENU_W_DP * density, ROW_DP * density, 4f * density, screenW, screenTop, 4f * density)
}

/**
 * One finger's hold on one letter. The glue calls [down] for EVERY key press (eligible or not, so the fast-typing guard sees
 * space, delete, ...), [up] for every release, and [timer] from its own timers.
 */
class LetterHoldMachine(private val holdMs: Long, private val guardMs: Long, private val slopPx: Float) {
    enum class Phase { IDLE, PENDING, CUE, OPEN, DEAD }

    sealed interface Out {
        data object None : Out
        /** The key should light up now. */
        data object Cue : Out
        /** Open the menu now (the cue is already showing). */
        data object Open : Out
        /** Take the cue / menu away (the touch is a normal tap, glide or slide). */
        data object Dismiss : Out
        /** Menu was open and the release is on item [index]: run it, the letter does NOT type. */
        data class Run(val index: Int) : Out
        /** Release on a greyed item (offline): nothing runs, nothing types, the glue explains with a toast. */
        data object Blocked : Out
        /** Menu was open, release not on an item: the menu closes and the LETTER TYPES NORMALLY. */
        data object TypeLetter : Out
    }

    var phase = Phase.IDLE; private set
    private var owner = -1
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastActivity = Long.MIN_VALUE / 2

    /** True while this finger's release belongs to the menu (the tracker must not type the letter on its own for a Run). */
    fun menuOpenFor(pointer: Int) = phase == Phase.OPEN && pointer == owner

    private fun ends(): Out { val was = phase; phase = Phase.DEAD; return if (was == Phase.CUE || was == Phase.OPEN) Out.Dismiss else Out.None }

    /** Any key went down. [eligible] = a mapped letter that passed the gate. */
    fun down(pointer: Int, t: Long, x: Float, y: Float, eligible: Boolean): Out {
        // a second finger while one is pending / open: that first touch is part of fast typing or a chord, never a hold
        val out = if (phase == Phase.PENDING || phase == Phase.CUE || phase == Phase.OPEN) { if (pointer != owner) ends() else Out.None } else Out.None
        val guarded = t - lastActivity < guardMs
        lastActivity = t
        if (pointer == owner && (phase == Phase.PENDING || phase == Phase.CUE || phase == Phase.OPEN)) return out // repeated down of the same finger: ignore
        if (eligible && !guarded) {
            phase = Phase.PENDING; owner = pointer; downAt = t; downX = x; downY = y
        } else {
            phase = if (eligible) Phase.DEAD else Phase.IDLE
            owner = pointer
        }
        return out
    }

    fun move(pointer: Int, x: Float, y: Float): Out {
        if (pointer != owner) return Out.None
        if (phase != Phase.PENDING && phase != Phase.CUE) return Out.None
        val dx = x - downX; val dy = y - downY
        return if (dx * dx + dy * dy > slopPx * slopPx) ends() else Out.None
    }

    /** The glue's timer ticked at [t]. */
    fun timer(pointer: Int, t: Long): Out {
        if (pointer != owner) return Out.None
        val held = t - downAt
        return when (phase) {
            Phase.PENDING -> when {
                held >= holdMs -> { phase = Phase.OPEN; Out.Open }
                held >= ThothLetterLogic.cueAfter(holdMs) -> { phase = Phase.CUE; Out.Cue }
                else -> Out.None
            }
            Phase.CUE -> if (held >= holdMs) { phase = Phase.OPEN; Out.Open } else Out.None
            else -> Out.None
        }
    }

    /**
     * Finger lifted. [hit] = index of the item under it (null = not on an item), [usable] = that item can run (not greyed).
     * A release while still pending / cueing is a normal tap: [Out.Dismiss] (or None) and the tracker types the letter as usual.
     */
    fun up(pointer: Int, t: Long, hit: Int?, usable: Boolean): Out {
        lastActivity = t
        if (pointer != owner) return Out.None
        val was = phase
        phase = Phase.IDLE
        return when (was) {
            Phase.OPEN -> when {
                hit == null -> Out.TypeLetter
                !usable -> Out.Blocked
                else -> Out.Run(hit)
            }
            Phase.CUE -> Out.Dismiss
            else -> Out.None
        }
    }

    /** ACTION_CANCEL, keyboard hidden, field changed. Nothing runs and nothing types. */
    fun cancel(): Out { val was = phase; phase = Phase.IDLE; return if (was == Phase.CUE || was == Phase.OPEN) Out.Dismiss else Out.None }
}
