// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Diary D3: the phone's own COPY of the Mac's log (pulled with `GET /v1/diary/history?days=21`), kept sealed in one app-private
 * file, so the chips rank (and the "Done today" tick shows) with no network. Pure: Storage + Crypto seams like the queue.
 *
 * Holds: the owner's items and stacks (from `_My Items.md` / `_Stacks.md`), the last 21 days of log lines, [mine] = entries this
 * phone sent after the last pull (with the Mac's line number, so an Undo after sync can append the right `del` line), and the
 * owner's pin / hide / always-show overrides (they live on the phone only, like Mauj's page keeps its own).
 * Ranking history = [log] + [mine] + still-queued entries (merged by [history]).
 */
object ThothDiaryCache {
    private const val FILE = "cache.dc"

    data class Mine(val id: String, val day: String, val minute: Int, val kind: String, val text: String, val qty: Double?, val line: Int?, val at: Long)

    data class Data(
        val items: List<ThothDiaryRank.Item> = emptyList(),
        val stacks: List<Pair<String, List<String>>> = emptyList(),
        val log: List<ThothDiaryRank.Log> = emptyList(),
        val mine: List<Mine> = emptyList(),
        val overrides: ThothDiaryRank.Overrides = ThothDiaryRank.Overrides(),
        val pulledDay: String = "",
        /** "Reset learning" (Privacy screen): history from before this day no longer counts for the ranking. Blank = all of it counts. */
        val resetFrom: String = "",
    )

    /** Chip-able history for the ranking: pulled log + own sent-since-pull + still queued. Only chip kinds count: mood / body and the category kinds
     *  (mind, emotion, symptom, sleep, move, sadhana, arth, kaam, any kind a category adds) are tolerated and ignored (same as the Mac side). */
    fun history(d: Data, queued: List<ThothDiaryQueue.Item>): List<ThothDiaryRank.Log> =
        (d.log + d.mine.filter { it.kind in ThothDiaryLogic.CHIP_KINDS }.map { ThothDiaryRank.Log(it.day, it.minute, it.text, it.qty) } +
            queued.filter { it.kind == ThothDiaryQueue.Kind.ENTRY && it.ekind in ThothDiaryLogic.CHIP_KINDS }
                .map { ThothDiaryRank.Log(it.day, minuteOf(it.time), it.text, it.qty) }).filter { d.resetFrom.isEmpty() || it.day >= d.resetFrom }

    fun minuteOf(time: String): Int { val p = time.split(':'); return (p.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0) }

    /** Replaces the pulled copy. Own entries sent in the last [keepMs] stay in [Data.mine] (an Undo may still need their line number). */
    fun withPull(d: Data, items: List<ThothDiaryRank.Item>, stacks: List<Pair<String, List<String>>>, log: List<ThothDiaryRank.Log>, today: String, now: Long, keepMs: Long = 120_000L): Data =
        d.copy(items = items, stacks = stacks, log = log, pulledDay = today, mine = d.mine.filter { now - it.at < keepMs })

    fun withMine(d: Data, m: Mine, keepDays: Int = 21): Data {
        val today = ThothDiaryRank.dayNumber(m.day)
        val kept = d.mine.filter { it.id != m.id && (today == null || ThothDiaryRank.dayNumber(it.day)?.let { x -> today - x < keepDays } != false) }
        return d.copy(mine = kept + m)
    }

    fun withoutMine(d: Data, id: String): Data = d.copy(mine = d.mine.filter { it.id != id })

    fun withLine(d: Data, id: String, line: Int?): Data = d.copy(mine = d.mine.map { if (it.id == id) it.copy(line = line) else it })

    fun withOverrides(d: Data, o: ThothDiaryRank.Overrides): Data = d.copy(overrides = o)

    // ---- pin / hide / always: one list each; an item is in at most one of Pin and Hide ----
    fun togglePin(o: ThothDiaryRank.Overrides, name: String): ThothDiaryRank.Overrides =
        if (name in o.pin) o.copy(pin = o.pin - name) else o.copy(pin = o.pin + name, hide = o.hide - name)

    fun hide(o: ThothDiaryRank.Overrides, name: String): ThothDiaryRank.Overrides = o.copy(hide = (o.hide - name) + name, pin = o.pin - name, always = o.always - name)

    fun toggleAlways(o: ThothDiaryRank.Overrides, name: String): ThothDiaryRank.Overrides =
        if (name in o.always) o.copy(always = o.always - name) else o.copy(always = o.always + name, hide = o.hide - name)

    fun resetOverrides(): ThothDiaryRank.Overrides = ThothDiaryRank.Overrides()

    // ---- serialization (JSON, sealed by the caller's Crypto) ----
    fun encode(d: Data): String = buildJsonObject {
        put("v", 1); put("pulledDay", d.pulledDay); put("resetFrom", d.resetFrom)
        put("items", buildJsonArray { d.items.forEach { i -> add(buildJsonObject {
            put("name", i.name); put("kind", i.kind); put("slot", i.slot); if (i.unit != null) put("unit", i.unit)
            if (i.aliases.isNotEmpty()) put("aliases", buildJsonArray { i.aliases.forEach { add(JsonPrimitive(it)) } }) }) } })
        put("stacks", buildJsonArray { d.stacks.forEach { (n, m) -> add(buildJsonObject { put("name", n); put("items", buildJsonArray { m.forEach { add(JsonPrimitive(it)) } }) }) } })
        put("log", buildJsonArray { d.log.forEach { l -> add(buildJsonObject { put("day", l.day); put("minute", l.minute); put("item", l.item); if (l.qty != null) put("qty", l.qty) }) } })
        put("mine", buildJsonArray { d.mine.forEach { m -> add(buildJsonObject {
            put("id", m.id); put("day", m.day); put("minute", m.minute); put("kind", m.kind); put("text", m.text); if (m.qty != null) put("qty", m.qty)
            if (m.line != null) put("line", m.line); put("at", m.at) }) } })
        put("pin", buildJsonArray { d.overrides.pin.forEach { add(JsonPrimitive(it)) } })
        put("hide", buildJsonArray { d.overrides.hide.forEach { add(JsonPrimitive(it)) } })
        put("always", buildJsonArray { d.overrides.always.forEach { add(JsonPrimitive(it)) } })
    }.toString()

    fun decode(text: String): Data? = try {
        val o = Json.parseToJsonElement(text) as JsonObject
        fun arr(k: String) = (o[k] as? JsonArray) ?: JsonArray(emptyList())
        fun str(e: JsonObject, k: String) = (e[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        fun strs(e: JsonObject, k: String) = ((e[k] as? JsonArray) ?: JsonArray(emptyList())).map { (it as JsonPrimitive).content }
        Data(
            items = arr("items").map { val e = it as JsonObject; ThothDiaryRank.Item(str(e, "name"), str(e, "kind"), str(e, "slot"), (e["unit"] as? JsonPrimitive)?.contentOrNull, strs(e, "aliases")) },
            stacks = arr("stacks").map { val e = it as JsonObject; str(e, "name") to strs(e, "items") },
            log = arr("log").map { val e = it as JsonObject; ThothDiaryRank.Log(str(e, "day"), (e["minute"] as JsonPrimitive).int, str(e, "item"), (e["qty"] as? JsonPrimitive)?.doubleOrNull) },
            mine = arr("mine").map { val e = it as JsonObject; Mine(str(e, "id"), str(e, "day"), (e["minute"] as JsonPrimitive).int, str(e, "kind"), str(e, "text"),
                (e["qty"] as? JsonPrimitive)?.doubleOrNull, (e["line"] as? JsonPrimitive)?.int, (e["at"] as JsonPrimitive).long) },
            overrides = ThothDiaryRank.Overrides(strs(o, "pin"), strs(o, "hide"), strs(o, "always")),
            pulledDay = str(o, "pulledDay"), resetFrom = str(o, "resetFrom"),
        )
    } catch (_: Exception) { null }

    /** Reads the sealed copy; an unreadable or missing file is just "no copy yet" (never an error, never deleted). */
    fun load(st: ThothIdea.Storage, crypto: ThothIdea.Crypto): Data {
        val b = st.read(FILE) ?: return Data()
        val plain = (if (b.isNotEmpty() && b[0] == ThothIdea.PLAIN) b.copyOfRange(1, b.size) else crypto.open(b)) ?: return Data()
        return decode(String(plain, Charsets.UTF_8)) ?: Data()
    }

    /** Sealed when the Keystore works; the owner's own item list and meal log are not secrets that must never be cached, but plain is flagged by the marker byte. */
    fun save(st: ThothIdea.Storage, crypto: ThothIdea.Crypto, d: Data) {
        val plain = encode(d).toByteArray(Charsets.UTF_8)
        st.write(FILE, crypto.seal(plain) ?: (byteArrayOf(ThothIdea.PLAIN) + plain))
    }
}
