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
        val picked = (raw ?: "").split(',').mapNotNull { n -> HermesMode.entries.firstOrNull { it.name == n.trim() } }.distinct()
        val out = picked.take(COUNT).toMutableList()
        for (d in DEFAULT) if (out.size < COUNT && d !in out) out += d
        return out
    }

    fun serialize(modes: List<HermesMode>): String = modes.joinToString(",") { it.name }

    /** Modes shown in the More page: everything that is not already on the main strip. */
    fun moreModes(onMain: Collection<HermesMode>): List<HermesMode> = HermesMode.entries.filter { it !in onMain }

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
