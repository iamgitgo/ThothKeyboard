// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A user-defined rewrite mode: a [name] on the strip + an [instruction] sent to the Mac as `custom_instruction`.
 * The instruction is untrusted style guidance (the server fences it and never gives the model tools).
 */
@Serializable
data class CustomMode(val id: String, val name: String, val instruction: String)

/** Something the strip can run: a built-in [HermesMode] or a [CustomMode]. [key] is the stored pin token. */
sealed class ModeRef {
    abstract val key: String
    abstract val label: String
    /** The built-in mode, or null for a custom one. */
    open val builtin: HermesMode? get() = null

    data class Builtin(val mode: HermesMode) : ModeRef() {
        override val key get() = mode.name
        override val label get() = mode.label
        override val builtin get() = mode
    }

    data class Custom(val mode: CustomMode) : ModeRef() {
        override val key get() = CustomModes.PIN_PREFIX + mode.id
        override val label get() = mode.name
    }
}

/** Pure logic (no Android classes), unit-tested: sanitising, storage format, add / edit / delete / reorder. */
object CustomModes {
    const val WIRE = "custom"
    const val PIN_PREFIX = "c:"
    const val MAX_NAME = 24
    const val MAX_INSTRUCTION = 500 // keep in sync with MAX_CUSTOM in api/keyboard_api.py
    const val MAX_COUNT = 20

    val SEEDS = listOf(
        CustomMode("seed-mon", "MON FRAGRANCE ad tone",
            "Rewrite as short, elegant luxury perfume ad copy for MON FRAGRANCE: sensual, confident, refined. No hype words, no emojis, no invented claims or prices."),
        CustomMode("seed-supplier", "Supplier message",
            "Rewrite as a clear, polite and direct message to a supplier. State quantities, dates and what is needed. Professional but friendly, short paragraphs."),
        CustomMode("seed-telegram", "Short Telegram reply",
            "Rewrite as a short, casual Telegram reply of 1 to 2 lines. Keep the meaning and the language (Hinglish stays Hinglish)."),
    )

    private val json = Json { ignoreUnknownKeys = true }

    /** Trim, drop control characters, collapse whitespace and cap the length. */
    fun clean(s: String, max: Int): String =
        s.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().replace(Regex("\\s+"), " ").take(max).trim()

    /** Sanitised copy, or null when the name or instruction is blank. */
    fun sanitize(m: CustomMode): CustomMode? {
        val name = clean(m.name, MAX_NAME); val instr = clean(m.instruction, MAX_INSTRUCTION)
        val id = m.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(40)
        return if (name.isEmpty() || instr.isEmpty() || id.isEmpty()) null else CustomMode(id, name, instr)
    }

    /** Stored form is a JSON array. Missing (first run) or corrupt storage gives the seeds; "[]" really means none. */
    fun parse(raw: String?): List<CustomMode> {
        if (raw == null) return SEEDS
        val list = try { json.decodeFromString<List<CustomMode>>(raw) } catch (_: Exception) { return SEEDS }
        return list.mapNotNull { sanitize(it) }.distinctBy { it.id }.take(MAX_COUNT)
    }

    fun serialize(list: List<CustomMode>): String =
        json.encodeToString(list.mapNotNull { sanitize(it) }.distinctBy { it.id }.take(MAX_COUNT))

    fun newId(list: List<CustomMode>): String {
        var n = list.size + 1
        while (list.any { it.id == "c$n" }) n++
        return "c$n"
    }

    /** Adds a mode; returns the list unchanged if the input is blank or the list is full. */
    fun add(list: List<CustomMode>, name: String, instruction: String): List<CustomMode> {
        if (list.size >= MAX_COUNT) return list
        val m = sanitize(CustomMode(newId(list), name, instruction)) ?: return list
        return list + m
    }

    /** Edits a mode in place; a blank name or instruction keeps the old mode. */
    fun update(list: List<CustomMode>, id: String, name: String, instruction: String): List<CustomMode> =
        list.map { if (it.id == id) (sanitize(CustomMode(id, name, instruction)) ?: it) else it }

    fun delete(list: List<CustomMode>, id: String): List<CustomMode> = list.filter { it.id != id }

    /** Moves a mode up (delta -1) or down (+1); stays put at the ends. */
    fun move(list: List<CustomMode>, id: String, delta: Int): List<CustomMode> {
        val i = list.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j < 0 || j >= list.size) return list
        return list.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
    }
}
