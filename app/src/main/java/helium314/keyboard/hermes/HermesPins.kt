// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Pure logic (no Android classes) so it is unit-testable: which 3 modes sit on the main strip. */
object HermesPins {
    const val COUNT = 3
    val DEFAULT = listOf(HermesMode.FIX, HermesMode.HINGLISH, HermesMode.SHORTER)

    /** Stored form: comma separated enum names. Bad / duplicate / missing entries fall back to the defaults. */
    fun parse(raw: String?): List<HermesMode> {
        val picked = (raw ?: "").split(',').mapNotNull { n -> HermesMode.pinnable.firstOrNull { it.name == n.trim() } }.distinct()
        val out = picked.take(COUNT).toMutableList()
        for (d in DEFAULT) if (out.size < COUNT && d !in out) out += d
        return out
    }

    fun serialize(modes: List<HermesMode>): String = modes.joinToString(",") { it.name }

    /** Modes shown in the More page: everything that is not already on the main strip. */
    fun moreModes(onMain: Collection<HermesMode>): List<HermesMode> = HermesMode.pinnable.filter { it !in onMain }

    // ---- build D: pins that may also point at custom modes (token "c:<id>") ----

    /** Like [parse] but tokens can be built-in names or "c:<id>" of an existing custom mode. Unknown / deleted ones are dropped. */
    fun parseRefs(raw: String?, customs: List<CustomMode>): List<ModeRef> {
        val picked = (raw ?: "").split(',').mapNotNull { t -> resolve(t.trim(), customs) }.distinctBy { it.key }
        val out = picked.take(COUNT).toMutableList()
        for (d in DEFAULT) if (out.size < COUNT && out.none { it.key == d.name }) out += ModeRef.Builtin(d)
        return out
    }

    fun serializeRefs(refs: List<ModeRef>): String = refs.joinToString(",") { it.key }

    fun resolve(token: String, customs: List<CustomMode>): ModeRef? =
        if (token.startsWith(CustomModes.PIN_PREFIX)) customs.firstOrNull { CustomModes.PIN_PREFIX + it.id == token }?.let { ModeRef.Custom(it) }
        else HermesMode.pinnable.firstOrNull { it.name == token }?.let { ModeRef.Builtin(it) }

    /** Everything that can be picked: built-ins first (Thoth E helpers included, hidden steps not), then custom modes in their saved order. */
    fun allRefs(customs: List<CustomMode>): List<ModeRef> = HermesMode.pinnable.map { ModeRef.Builtin(it) } + customs.map { ModeRef.Custom(it) }

    fun moreRefs(onMain: Collection<ModeRef>, customs: List<CustomMode>): List<ModeRef> =
        allRefs(customs).filter { r -> onMain.none { it.key == r.key } }

    // ---- Thoth E: grouped helpers (More page shows the flat list without them, plus Write / Translate / Explain pages) ----

    /** More page, flat part: [moreRefs] without the grouped Thoth E helpers (those have their own group pages). */
    fun moreFlatRefs(onMain: Collection<ModeRef>, customs: List<CustomMode>): List<ModeRef> =
        moreRefs(onMain, customs).filter { it.builtin?.group == null }

    /** Every helper of a group, pinned or not (pinning only adds the chip to the main strip; the group page keeps listing it). */
    fun groupRefs(group: ModeGroup): List<ModeRef> = HermesMode.pinnable.filter { it.group == group }.map { ModeRef.Builtin(it) }

    fun mainRefs(pinned: List<ModeRef>, profile: AppProfile): List<ModeRef> {
        val lead = profile.modes.firstOrNull { it == HermesMode.REPLY && pinned.none { p -> p.builtin == it } }
        return listOfNotNull(lead?.let { ModeRef.Builtin(it) }) + pinned
    }

    /** Main strip order: optional profile lead chip (Reply for me in chat apps), then the pinned modes. */
    fun mainModes(pinned: List<HermesMode>, profile: AppProfile): List<HermesMode> {
        val lead = profile.modes.firstOrNull { it == HermesMode.REPLY && it !in pinned }
        return listOfNotNull(lead) + pinned
    }
}

/** Short, clear messages for failures. Never contains request or response text. */
object HermesErrors {
    const val UNREACHABLE = "Mac unreachable \u2014 is Tailscale on?"
    const val TIMEOUT = "Timed out after 30 s \u2014 try again"
    const val TOKEN = "Token wrong \u2014 fix it in the Thoth app"
    const val EMPTY = "Nothing to rewrite \u2014 type something first"
    const val BLOCKED = "AI is off in password / e-mail fields"
    const val CANCELLED = "Cancelled \u2014 text untouched"

    fun fromHttp(code: Int): String = when (code) {
        401, 403 -> TOKEN
        413 -> "Text too long"
        else -> "Server error $code"
    }

    fun fromException(e: Exception): String = when {
        e is SocketTimeoutException -> if (e.message?.contains("connect", ignoreCase = true) == true) UNREACHABLE else TIMEOUT
        e is ConnectException || e is UnknownHostException || e is NoRouteToHostException -> UNREACHABLE
        e is java.io.IOException -> UNREACHABLE
        else -> "Failed"
    }
}
