// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.KeyguardManager
import android.content.Context

/**
 * Idea System Phase 1 (locked-device guard, 11-30).
 *
 * The idea capture screen can sit over the lock screen and it uses the Thoth keyboard. While the phone is locked
 * (KeyguardManager.isDeviceLocked OR isKeyguardLocked) the keyboard must not show or load anything that READS stored data:
 * clipboard history / pins / paste, Mac clips, snippet and shortcut lists, vault Find, project lists, and every Command layer
 * item that reads or sends. Plain typing, mic dictation and the Idea save stay allowed.
 *
 * Nothing is cached: [locked] asks the system again on every call (keyboard start, every panel open, every item run).
 * Fail closed: if the keyguard state cannot be read it counts as locked.
 */
object ThothLockGuard {
    const val MESSAGE = "Locked: unlock the phone to use this"

    /** Seam for tests: the fake KeyguardManager's two answers. */
    fun interface Keyguard { fun locked(): Boolean }

    /** Both flags matter: isDeviceLocked (secure lock) or isKeyguardLocked (lock screen showing, even if trust agents unlocked it). */
    fun lockedFrom(km: KeyguardManager?): Boolean = try {
        if (km == null) true else (km.isDeviceLocked || km.isKeyguardLocked)
    } catch (_: Exception) { true }

    fun locked(c: Context): Boolean = lockedFrom(try { c.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager } catch (_: Exception) { null })

    /**
     * Command layer items that stay usable while locked: they only type a stamp, flip a setting or save an idea.
     * Everything else (AI, Find, Mac clips, snippets, pinned clips, selection row with paste, project notes, send-to-...) is refused.
     */
    private val ALLOWED_ACTS = setOf(
        Act.IDEA, Act.IDEA_FIELD, Act.DATE, Act.TIME, Act.DATETIME, Act.DAILY, Act.HINGLISH, Act.LANG_SWITCH,
        Act.KILL, Act.UNDO, Act.REDO, Act.NUMBER_ROW, Act.HEIGHT, Act.CLEAN,
    )

    fun actAllowedWhileLocked(a: Act) = a in ALLOWED_ACTS

    /** Hold-menu actions that stay usable while locked (pure toggles / language). */
    private val ALLOWED_HOLD = setOf(ThothHold.LANG_EN, ThothHold.LANG_HI, ThothHold.CLEAN_TOGGLE, ThothHold.NUMBER_ROW, ThothHold.HEIGHT, ThothHold.IDEA_FIELD) // IDEA_BAR is NOT here: it reads the idea list

    fun holdAllowedWhileLocked(id: String) = id in ALLOWED_HOLD

    /** [what] = the item or action name for a log-free message; returns the message to show, or null when allowed. */
    fun refuseAct(isLocked: Boolean, a: Act): String? = if (isLocked && !actAllowedWhileLocked(a)) MESSAGE else null
    fun refuseHold(isLocked: Boolean, id: String): String? = if (isLocked && !holdAllowedWhileLocked(id)) MESSAGE else null
}
