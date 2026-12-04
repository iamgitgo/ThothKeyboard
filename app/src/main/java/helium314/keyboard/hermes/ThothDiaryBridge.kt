// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Diary D7: the pure half of the bridge that lets the ARK launcher's home-screen Diary strip use the keyboard's Mac connection.
 *
 * ARK has NO network permission on purpose (a test guards it). Thoth already holds the Mac endpoint + token, the sealed offline
 * queue and the sealed copy of the log, so ARK asks Thoth (same-signature permission, see ThothDiaryBridgeProvider) for the chips
 * and hands it every tap and every tick. No diary text is ever sent anywhere except to the owner's own Mac.
 *
 * Chip source order (the strip says which one it used): the Mac answer (`GET /v1/diary/chips`, ONE ranking) -> the last Mac answer
 * of today when it is younger than [CACHE_MAX_AGE_MS] -> the keyboard's own ranking of its sealed copy (identical algorithm,
 * held to the same fixture) -> nothing. Pure: no Android classes (ThothDiaryBridgeTest).
 */
object ThothDiaryBridge {
    const val CACHE_MAX_AGE_MS = 90 * 60_000L
    const val DEFAULT_N = 3
    val CHIP_KINDS = listOf("food", "drink", "med", "supp", "note")

    enum class State { MAC, CACHE, LOCAL, NONE, OFF }

    data class Chip(val name: String, val kind: String, val qty: Double? = null, val unit: String? = null)

    /** [origin] = the Mac endpoint the answer came from: an answer from another endpoint (settings changed) is never shown as "last known". */
    data class Cached(val day: String, val atMs: Long, val chips: List<Chip>, val origin: String = "")

    private fun chipFrom(x: JsonObject): Chip? {
        val name = ThothDiaryLogic.cleanField((x["name"] as? JsonPrimitive)?.contentOrNull)
        val kind = (x["kind"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (name.isEmpty() || kind !in CHIP_KINDS) return null
        return Chip(name, kind, (x["qty"] as? JsonPrimitive)?.doubleOrNull, (x["unit"] as? JsonPrimitive)?.contentOrNull?.ifEmpty { null })
    }

    /** The Mac's `/v1/diary/chips` answer, or null when it is not a valid answer (never throws). */
    fun parseChips(text: String): List<Chip>? = try {
        val o = Json.parseToJsonElement(text) as JsonObject
        if ((o["ok"] as? JsonPrimitive)?.booleanOrNull != true) null
        else (o["chips"] as JsonArray).mapNotNull { chipFrom(it as JsonObject) }
    } catch (_: Exception) { null }

    /** Open chips from the keyboard's own ranking: the "main" group only (done-today items are not offered again), mood/body never. */
    fun fromRank(ranked: List<ThothDiaryRank.Chip>, items: List<ThothDiaryRank.Item>, history: List<ThothDiaryRank.Log>, n: Int): List<Chip> {
        val by = items.associateBy { it.name }
        return ranked.filter { it.group == "main" }.mapNotNull { c ->
            val it = by[c.name] ?: return@mapNotNull null
            if (it.kind !in CHIP_KINDS) null
            else Chip(it.name, it.kind, if (it.unit == null) null else (ThothDiaryRank.lastQty(it.name, history) ?: 1.0), it.unit)
        }.take(n.coerceIn(1, 6))
    }

    /** Picks what the strip shows and says where it came from. */
    fun choose(mac: List<Chip>?, cached: Cached?, local: List<Chip>, nowMs: Long, today: String, waiting: Int = 0, origin: String = ""): Pair<State, List<Chip>> = when {
        mac != null -> State.MAC to mac
        // taps still waiting to reach the Mac: the Mac's old answer does not know them, the local ranking does (it merges the queue),
        // so a chip that was just logged leaves the strip even while offline
        waiting > 0 && local.isNotEmpty() -> State.LOCAL to local
        cached != null && cached.origin == origin && cached.day == today && nowMs - cached.atMs in 0..CACHE_MAX_AGE_MS && cached.chips.isNotEmpty() -> State.CACHE to cached.chips
        local.isNotEmpty() -> State.LOCAL to local
        else -> State.NONE to emptyList()
    }

    fun encodeCache(c: Cached): String = buildJsonObject {
        put("v", 1); put("day", c.day); put("at", c.atMs); put("origin", c.origin)
        put("chips", buildJsonArray { c.chips.forEach { x -> add(buildJsonObject { put("name", x.name); put("kind", x.kind); if (x.qty != null) put("qty", x.qty); if (x.unit != null) put("unit", x.unit) }) } })
    }.toString()

    fun decodeCache(text: String): Cached? = try {
        val o = Json.parseToJsonElement(text) as JsonObject
        Cached((o["day"] as JsonPrimitive).content, (o["at"] as JsonPrimitive).long, (o["chips"] as JsonArray).map { chipFrom(it as JsonObject)!! }, (o["origin"] as? JsonPrimitive)?.contentOrNull.orEmpty())
    } catch (_: Exception) { null }

    // ---- request checks (the provider trusts nothing from the caller beyond the signature permission) ----
    private val DAY_RE = Regex("""^\d{4}-\d{2}-\d{2}$""")
    private val TIME_RE = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")

    /** A chip tap: a known chip kind and a non-empty name. */
    fun checkLog(name: String?, kind: String?, qty: Double?): String? = when {
        ThothDiaryLogic.cleanField(name).isEmpty() -> "empty name"
        kind !in CHIP_KINDS -> "unknown kind"
        qty != null && (qty.isNaN() || qty < 0 || qty > 1000) -> "bad quantity"
        else -> null
    }

    /** An ARK tick event: card slug (a file name without .md: no slash, no leading dot), sub-task text, the phone's own day + time. */
    fun checkTick(card: String?, text: String?, day: String?, time: String?, pts: Int?): String? = when {
        card.isNullOrBlank() || card.contains('/') || card.startsWith('.') || card.length > 80 -> "bad card"
        ThothDiaryLogic.cleanField(text).isEmpty() -> "empty text"
        day == null || !DAY_RE.matches(day) -> "bad day"
        time == null || !TIME_RE.matches(time) -> "bad time"
        pts != null && (pts < 0 || pts > 1000) -> "bad points"
        else -> null
    }

    /** Queue payload of a tick: [Item.text] = "card\u001Ftext" (the unit separator cannot appear in cleaned text), [Item.ekind] = on|off, [Item.qty] = pts. */
    const val SEP = '\u001F'
    fun tickText(card: String, text: String) = "${ThothDiaryLogic.cleanField(card, 80)}$SEP${ThothDiaryLogic.cleanField(text)}"
    fun splitTick(packed: String): Pair<String, String> = packed.substringBefore(SEP) to packed.substringAfter(SEP, "")
}
