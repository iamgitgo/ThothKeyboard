// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Thoth F: pure logic for the Hermes + Obsidian features (no Android, no network): tag rules, the search query taken from
 * the text before the cursor, daily-note link and date/time chips, JSON bodies and replies of the Mac routes.
 * Nothing here logs; text lives only as long as the caller holds it.
 */
object ThothVault {
    /** Tap-chips on the Capture page. Typed #tags in the text count too. */
    val TAG_CHIPS = listOf("idea", "task", "buy")
    const val MAX_TAGS = 6
    private val TAG_RE = Regex("(?<![\\w#])#([A-Za-z][A-Za-z0-9_-]{0,23})")

    /** Same rules as the server (`obsidian_routes.clean_tags`): lower-case words, unique, first letter a-z, max [MAX_TAGS]. */
    fun cleanTags(selected: Collection<String>, text: String): List<String> {
        val out = LinkedHashSet<String>()
        (selected + TAG_RE.findAll(text).map { it.groupValues[1] }).forEach { raw ->
            val t = raw.trimStart('#').lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }.take(24)
            if (t.isNotEmpty() && t[0] in 'a'..'z') out.add(t)
        }
        return out.take(MAX_TAGS)
    }

    fun tagLine(tags: List<String>): String = if (tags.isEmpty()) "no tags" else tags.joinToString(" ") { "#$it" }

    /** "remind me 5pm call X": starts with remind / reminder (the Mac does the real parsing; this only decides the hint). */
    fun looksLikeReminder(text: String): Boolean = Regex("^\\s*(please\\s+)?(set\\s+(a\\s+)?)?remind(er)?\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)

    // ---------------- vault search query ----------------

    const val QUERY_MAX = 40
    const val QUERY_MIN = 2

    /** What to search for and how many characters before the cursor it covers (replaced by the link when picked). */
    data class Query(val text: String, val replaceChars: Int, val fromSelection: Boolean, val trailing: String = "")

    /**
     * Selection wins; else the last up to 3 words of the current line before the cursor (max [QUERY_MAX] chars).
     * Spaces right before the cursor (suggestion taps add one) are not part of the query: they are kept after the link.
     */
    fun queryFrom(selection: String?, before: String): Query? = queryCandidates(selection, before).firstOrNull()

    /**
     * Longest first, then fewer words ("tomorrow film lab" -> "film lab" -> "lab"): the caller searches in this order and
     * stops at the first one with hits. A selection gives exactly one candidate.
     */
    fun queryCandidates(selection: String?, before: String): List<Query> {
        val sel = selection?.trim().orEmpty()
        if (sel.isNotEmpty()) {
            val q = sel.replace(Regex("\\s+"), " ").take(QUERY_MAX).trim()
            return if (q.length >= QUERY_MIN) listOf(Query(q, 0, true)) else emptyList()
        }
        val full = before.substringAfterLast('\n')
        val line = full.trimEnd()
        val trailing = full.substring(line.length)
        val words = Regex("\\S+").findAll(line).toList().takeLast(3)
        val out = ArrayList<Query>()
        for (i in words.indices) { // i = how many leading words are dropped
            val start = words[i].range.first
            if (line.length - start > QUERY_MAX) continue // too long to be a title search
            val tail = line.substring(start)
            val q = tail.replace(Regex("[\\[\\]]"), "").trim()
            if (q.length >= QUERY_MIN) out.add(Query(q, tail.length + trailing.length, false, trailing))
        }
        return out
    }

    // ---------------- date / time chips ----------------

    class DateChip(val label: String, val text: String)

    private fun fmt(pattern: String, cal: Calendar, tz: TimeZone): String =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = tz }.format(cal.time)

    /** "[[2026-11-29]]" for today + [offsetDays]: Obsidian resolves it to the daily note of that name. */
    fun dailyLink(now: Calendar, offsetDays: Int, tz: TimeZone = TimeZone.getDefault()): String {
        val c = now.clone() as Calendar
        c.add(Calendar.DAY_OF_YEAR, offsetDays)
        return "[[" + fmt("yyyy-MM-dd", c, tz) + "]]"
    }

    /** ISO week "2026-W48" (Monday first, week 1 holds Jan 4th). */
    fun isoWeek(now: Calendar, tz: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(tz, Locale.US).apply { firstDayOfWeek = Calendar.MONDAY; minimalDaysInFirstWeek = 4; timeInMillis = now.timeInMillis }
        val wk = c.get(Calendar.WEEK_OF_YEAR)
        var year = c.get(Calendar.YEAR)
        if (wk >= 52 && c.get(Calendar.MONTH) == Calendar.JANUARY) year -= 1
        if (wk == 1 && c.get(Calendar.MONTH) == Calendar.DECEMBER) year += 1
        return String.format(Locale.US, "%d-W%02d", year, wk)
    }

    fun dateChips(now: Calendar, tz: TimeZone = TimeZone.getDefault()): List<DateChip> = listOf(
        DateChip("Daily note", dailyLink(now, 0, tz)),
        DateChip("Tomorrow note", dailyLink(now, 1, tz)),
        DateChip("Yesterday note", dailyLink(now, -1, tz)),
        DateChip(fmt("yyyy-MM-dd", now, tz), fmt("yyyy-MM-dd", now, tz)),
        DateChip(fmt("MMM d, yyyy", now, tz), fmt("MMM d, yyyy", now, tz)),
        DateChip(fmt("EEE, MMM d", now, tz), fmt("EEE, MMM d", now, tz)),
        DateChip(fmt("M/d/yyyy", now, tz), fmt("M/d/yyyy", now, tz)),
        DateChip(fmt("h:mm a", now, tz), fmt("h:mm a", now, tz)),
        DateChip("Date + time", fmt("EEE, d MMM yyyy h:mm a", now, tz)),
        DateChip("Stamp", fmt("yyyy-MM-dd HH:mm", now, tz)),
        DateChip("Time bullet", "- " + fmt("h:mm a", now, tz) + " "), // moved here from the Obsidian row ("- 3:45 PM ")
        DateChip(isoWeek(now, tz), isoWeek(now, tz)),
    )

    // ---------------- Mac route bodies and replies (kotlinx json: plain-JVM testable) ----------------

    private fun obj(vararg p: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf(*p)).toString()

    fun captureBody(text: String, tags: List<String>) =
        obj("text" to JsonPrimitive(text), "tags" to JsonArray(tags.map { JsonPrimitive(it) }))

    fun remindBody(text: String, confirm: Boolean) = obj("text" to JsonPrimitive(text), "confirm" to JsonPrimitive(confirm))
    fun projectNoteBody(id: String, text: String) = obj("id" to JsonPrimitive(id), "text" to JsonPrimitive(text))
    fun searchBody(q: String) = obj("q" to JsonPrimitive(q))

    data class Hit(val title: String, val path: String, val link: String, val snippet: String)
    data class Project(val id: String, val name: String)
    data class Remind(val what: String, val human: String, val created: Boolean)

    private fun root(body: String): JsonObject? = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()

    fun parseHits(body: String): List<Hit> =
        (root(body)?.get("items") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject) }.map {
            Hit(it.str("title"), it.str("path"), it.str("link"), it.str("snippet"))
        }.filter { it.title.isNotBlank() && it.link.startsWith("[[") && it.link.endsWith("]]") }

    fun parseProjects(body: String): List<Project> =
        (root(body)?.get("items") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject) }.map { Project(it.str("id"), it.str("name")) }.filter { it.id.isNotBlank() }

    fun parseRemind(body: String): Remind? = root(body)?.let {
        val what = it.str("what"); val human = it.str("human")
        if (what.isBlank() || human.isBlank()) null else Remind(what, human, (it["created"] as? JsonPrimitive)?.booleanOrNull ?: true)
    }

    fun parseResult(body: String): String = root(body)?.str("result").orEmpty()
    fun parseError(body: String): String = root(body)?.str("error").orEmpty()

    /** The text for the link insert: what goes into the field, never anything but the server's own `[[Title]]`. */
    fun linkFor(h: Hit): String = h.link

    /** One line under a result row: path + one short snippet (the server already limits it). */
    fun hitDetail(h: Hit): String = h.path.removeSuffix(".md") + if (h.snippet.isBlank()) "" else " \u2014 " + h.snippet

    // ---------------- OCR image preparation ----------------

    const val OCR_MAX_SIDE = 2200
    const val OCR_MAX_BYTES = 3_500_000

    /** BitmapFactory.inSampleSize: the biggest power of two that keeps the longest side at or above [OCR_MAX_SIDE]/2... (decode small, then scale). */
    fun sampleSize(w: Int, h: Int, maxSide: Int = OCR_MAX_SIDE): Int {
        var s = 1
        val longest = maxOf(w, h)
        while (longest / (s * 2) >= maxSide) s *= 2
        return s
    }

    /** Final size after decoding with [sampleSize]: scale so the longest side is at most [maxSide]. */
    fun scaledSize(w: Int, h: Int, maxSide: Int = OCR_MAX_SIDE): Pair<Int, Int> {
        val longest = maxOf(w, h)
        if (longest <= maxSide) return w to h
        val f = maxSide.toDouble() / longest
        return maxOf(1, Math.round(w * f).toInt()) to maxOf(1, Math.round(h * f).toInt())
    }
}
