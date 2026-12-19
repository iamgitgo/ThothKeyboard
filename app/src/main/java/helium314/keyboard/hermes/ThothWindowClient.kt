// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.net.Uri

/**
 * W1: asks the separate "Thoth Window" helper app (org.thoth.window, its own repo, a locked accessibility service with NO internet and
 * NO screen access) which of Amit's web apps is in front. The keyboard itself has NO accessibility service.
 *
 * Hand-off = ONE tiny value: "astral" | "gggp" | "mauj" | "lajiiiwibe" | "chitragupt" or nothing. Door = a ContentProvider guarded by a
 * signature-level permission (only an app signed with the same Thoth debug key can ask). Nothing else is exchanged, nothing is stored here.
 *
 * Off switch: helper not installed, permission not granted, or the accessibility service turned off in Android Settings
 * -> every failure path returns null -> the keyboard silently shows its normal rows (Chrome row as before).
 */
object ThothWindowClient {
    const val AUTHORITY = "org.thoth.window.current"
    const val PERMISSION = "org.thoth.window.permission.READ_CURRENT_APP"
    /** The only values accepted from the helper; anything else is ignored. */
    val IDS = setOf("astral", "gggp", "mauj", "lajiiiwibe", "chitragupt")

    /** Pure: trusts only the five known ids. */
    fun sanitize(raw: String?): String? = raw?.trim()?.lowercase()?.takeIf { it in IDS }

    /** The web app in front, or null (helper missing / off / not one of the five). Never throws; a few ms of IPC. */
    fun current(c: Context): String? = try {
        val b = c.applicationContext.contentResolver.call(Uri.parse("content://$AUTHORITY"), "current", null, null)
        sanitize(b?.getString("app"))
    } catch (_: Exception) { null } // SecurityException (permission), IllegalArgumentException (no provider), DeadObject ... = off
}
