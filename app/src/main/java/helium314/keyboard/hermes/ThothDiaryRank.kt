// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Diary D3: Kotlin port of Mauj's smart-chip ranking (Mario World `src/diary/rank.ts`). Pure: no Android classes, no clock,
 * no storage. It must give IDENTICAL results to the TypeScript module on the SAME shared fixture (`diary-rank.json`,
 * checked by ThothDiaryRankTest). If the algorithm changes in rank.ts, regenerate the fixture there and copy it here.
 *
 * Time is plain numbers on purpose (day = "YYYY-MM-DD", time = minutes since local midnight): no timezone maths.
 * Score per item = 0.50 time-fit + 0.25 recency-weighted frequency (last 14 days) + 0.25 sequence-fit.
 */
object ThothDiaryRank {
    data class Item(val name: String, val kind: String, val slot: String, val unit: String? = null, val aliases: List<String> = emptyList())
    data class Log(val day: String, val minute: Int, val item: String, val qty: Double? = null)
    data class Now(val day: String, val minute: Int)
    data class Overrides(val pin: List<String> = emptyList(), val hide: List<String> = emptyList(), val always: List<String> = emptyList())
    data class Chip(val name: String, val score: Double, val reason: String, val group: String, val pinned: Boolean, val doneAt: Int? = null)

    private val SLOT_WINDOWS = mapOf("Start" to (300 to 540), "Breakfast" to (420 to 630), "Day" to (660 to 1020), "Night" to (1140 to 1439))
    private const val TIME_SPAN = 240
    private const val ALWAYS_FIT = 0.35
    private const val SEQ_WINDOW = 90
    private const val TIME_LOOKBACK = 21
    private const val FREQ_LOOKBACK = 14
    private const val MIN_LOGS_FOR_MEDIAN = 3
    private const val W_TIME = 0.5
    private const val W_FREQ = 0.25
    private const val W_SEQ = 0.25

    /** Days since 1970-01-01, or null for a malformed day (TS gives NaN and every comparison with it is false). */
    fun dayNumber(day: String): Long? = try { if (Regex("""^\d{4}-\d{2}-\d{2}$""").matches(day)) LocalDate.parse(day).toEpochDay() else null } catch (_: Exception) { null }

    fun dayString(n: Long): String = LocalDate.ofEpochDay(n).toString()

    private fun absMin(day: Long, minute: Int): Long = day * 1440 + minute

    fun circDist(a: Int, b: Int): Int { val d = abs(a - b) % 1440; return min(d, 1440 - d) }
    fun circDist(a: Double, b: Double): Double { val d = abs(a - b) % 1440; return min(d, 1440 - d) }

    /** Plain median (average of the two middle values when even). */
    fun median(xs: List<Double>): Double {
        if (xs.isEmpty()) return Double.NaN
        val s = xs.sorted(); val n = s.size
        return if (n % 2 == 1) s[n shr 1] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    /** Median time of day that survives midnight (23:50 and 00:10 give ~00:00, not noon). Same integer procedure as the TS version. */
    fun circMedian(minutes: List<Int>): Double {
        if (minutes.isEmpty()) return Double.NaN
        var bestStart = 0; var bestSpan = Int.MAX_VALUE
        for (r in minutes.sorted()) {
            val span = minutes.maxOf { (it - r + 1440) % 1440 }
            if (span < bestSpan) { bestSpan = span; bestStart = r }
        }
        return (bestStart + median(minutes.map { ((it - bestStart + 1440) % 1440).toDouble() })) % 1440
    }

    /** JS Math.round: halves go up. */
    private fun jsRound(x: Double): Double = floor(x + 0.5)

    fun fmtMin(m: Double): String { val r = jsRound(m).toInt(); return "${(r / 60) % 24}:${(r % 60).toString().padStart(2, '0')}" }

    private fun r4(x: Double): Double = jsRound(x * 10000) / 10000

    private fun windowFit(minute: Int, w: Pair<Int, Int>): Double {
        if (minute >= w.first && minute <= w.second) return 1.0
        val d = min(circDist(minute, w.first), circDist(minute, w.second))
        return max(0.0, 1 - min(d, TIME_SPAN).toDouble() / TIME_SPAN)
    }

    private class Part(val time: Double, val timeWhy: String, val freq: Double, val seq: Double, val follows: String)

    fun rank(items: List<Item>, history: List<Log>, now: Now, overrides: Overrides = Overrides()): List<Chip> {
        val nowDay = dayNumber(now.day) ?: return emptyList()
        val nowAbs = absMin(nowDay, now.minute)
        val byItem = HashMap<String, MutableList<Log>>()
        for (l in history) {
            val dn = dayNumber(l.day) ?: continue
            if (dn > nowDay || absMin(dn, l.minute) > nowAbs) continue // ignore the future
            byItem.getOrPut(l.item) { ArrayList() }.add(l)
        }
        fun ageDays(l: Log): Long = nowDay - dayNumber(l.day)!!

        // frequency: recency weight 1 - age/14, normalised by the busiest item
        val freqRaw = HashMap<String, Double>()
        for (it in items) {
            var s = 0.0
            for (l in byItem[it.name].orEmpty()) if (ageDays(l) < FREQ_LOOKBACK) s += 1 - ageDays(l).toDouble() / FREQ_LOOKBACK
            freqRaw[it.name] = s
        }
        val freqMax = max(0.0, freqRaw.values.maxOrNull() ?: 0.0)

        // sequence: the last item logged in the past 90 minutes, and what usually follows it
        val all = history.filter { l -> val dn = dayNumber(l.day); dn != null && dn <= nowDay && absMin(dn, l.minute) <= nowAbs }
            .sortedBy { absMin(dayNumber(it.day)!!, it.minute) }
        fun am(l: Log): Long = absMin(dayNumber(l.day)!!, l.minute)
        var lastIdx = -1
        for (i in all.indices.reversed()) if (nowAbs - am(all[i]) <= SEQ_WINDOW) { lastIdx = i; break }
        val followCount = HashMap<String, Int>()
        var occurrences = 0
        if (lastIdx >= 0) {
            val last = all[lastIdx]
            for (i in all.indices) {
                if (all[i].item != last.item) continue
                if (i == lastIdx) continue // the anchor itself is not evidence
                val t0 = am(all[i])
                occurrences++
                val seen = HashSet<String>()
                for (j in i + 1 until all.size) {
                    val dt = am(all[j]) - t0
                    if (dt > SEQ_WINDOW) break
                    if (all[j].item != last.item && seen.add(all[j].item)) followCount[all[j].item] = (followCount[all[j].item] ?: 0) + 1
                }
            }
        }
        val lastItem = if (lastIdx >= 0) all[lastIdx].item else ""

        val parts = HashMap<String, Part>()
        for (it in items) {
            val logs = byItem[it.name].orEmpty().filter { l -> ageDays(l) < TIME_LOOKBACK }
            val time: Double; val timeWhy: String
            if (logs.size >= MIN_LOGS_FOR_MEDIAN) {
                val med = circMedian(logs.map { l -> l.minute })
                time = 1 - min(circDist(now.minute.toDouble(), med), TIME_SPAN.toDouble()) / TIME_SPAN
                timeWhy = "usually ~${fmtMin(med)}"
            } else if (it.slot == "Always") { time = ALWAYS_FIT; timeWhy = "always available" }
            else { time = windowFit(now.minute, SLOT_WINDOWS[it.slot] ?: (0 to 0)); timeWhy = "${it.slot.lowercase()} slot" }
            val seq = if (lastIdx >= 0 && occurrences > 0) min(1.0, (followCount[it.name] ?: 0).toDouble() / occurrences) else 0.0
            parts[it.name] = Part(time, timeWhy, if (freqMax > 0) (freqRaw[it.name] ?: 0.0) / freqMax else 0.0, seq, lastItem)
        }

        // done today: median count per active day <= 1 (previous days), already logged today, not a quantity item
        val doneAt = HashMap<String, Int>()
        for (it in items) {
            if (it.unit != null) continue
            val today = byItem[it.name].orEmpty().filter { l -> l.day == now.day }
            if (today.isEmpty()) continue
            val perDay = HashMap<String, Int>()
            for (l in byItem[it.name].orEmpty()) if (l.day != now.day && ageDays(l) < TIME_LOOKBACK) perDay[l.day] = (perDay[l.day] ?: 0) + 1
            val med = if (perDay.isNotEmpty()) median(perDay.values.map { v -> v.toDouble() }) else 1.0
            if (med <= 1 && today.size <= 1) doneAt[it.name] = today.maxOf { l -> l.minute }
        }

        val pin = overrides.pin; val hide = overrides.hide.toSet(); val always = overrides.always.toSet()
        val out = ArrayList<Chip>()
        val order = HashMap<String, Int>()
        items.forEachIndexed { idx, it ->
            order[it.name] = idx
            if (it.name in hide && it.name !in always) return@forEachIndexed
            val p = parts[it.name]!!
            val score = r4(W_TIME * p.time + W_FREQ * p.freq + W_SEQ * p.seq)
            val why = ArrayList<String>(); why.add(p.timeWhy)
            if (p.seq >= 0.3 && p.follows.isNotEmpty()) why.add("follows ${p.follows}")
            val isDone = doneAt.containsKey(it.name) && it.name !in pin && it.name !in always
            out.add(Chip(it.name, score, why.joinToString(", "), if (isDone) "done" else "main", it.name in pin, if (isDone) doneAt[it.name] else null))
        }
        fun rk(c: Chip) = if (c.group == "done") 2 else if (c.pinned) 0 else 1
        return out.sortedWith { a, b ->
            val r = rk(a) - rk(b)
            if (r != 0) return@sortedWith r
            if (a.pinned && b.pinned) { val q = pin.indexOf(a.name) - pin.indexOf(b.name); if (q != 0) return@sortedWith q }
            val s = if (a.group == "done") (a.doneAt!! - b.doneAt!!).toDouble() else b.score - a.score
            if (s != 0.0) return@sortedWith if (s < 0) -1 else 1
            order[a.name]!! - order[b.name]!!
        }
    }

    /** Last quantity logged for an item (quantity memory), or null. */
    fun lastQty(item: String, history: List<Log>): Double? {
        var best: Log? = null
        for (l in history) {
            if (l.item != item || l.qty == null) continue
            val b = best
            if (b == null || absMin(dayNumber(l.day) ?: continue, l.minute) >= absMin(dayNumber(b.day)!!, b.minute)) best = l
        }
        return best?.qty
    }

    /** "Same as last time": the food items of the latest day (before today) logged inside the slot's window. */
    fun sameAsLast(items: List<Item>, history: List<Log>, now: Now, slot: String): List<String> {
        val kindOf = items.associate { it.name to it.kind }
        val w = SLOT_WINDOWS[slot] ?: return emptyList()
        val rows = history.filter { it.day < now.day && kindOf[it.item] == "food" && it.minute >= w.first && it.minute <= w.second }
        val d = rows.map { it.day }.distinct().sorted().lastOrNull() ?: return emptyList()
        return rows.filter { it.day == d }.sortedBy { it.minute }.map { it.item }.distinct()
    }

    /** The slot for the meal-like "Same as last ..." chip: null outside Breakfast / Day / Night (same as Mauj's slotNow). */
    fun slotNow(minute: Int): String? {
        for (s in listOf("Breakfast", "Day", "Night")) { val w = SLOT_WINDOWS[s]!!; if (minute >= w.first && minute <= w.second) return s }
        return null
    }

    /** The slot whose meds "Took my meds" logs (hold menu): the first of Start / Day / Night whose window holds [minute]; else the nearest. */
    fun medSlot(minute: Int): String {
        for (s in listOf("Start", "Day", "Night")) { val w = SLOT_WINDOWS[s]!!; if (minute >= w.first && minute <= w.second) return s }
        return listOf("Start", "Day", "Night").minByOrNull { s -> val w = SLOT_WINDOWS[s]!!; min(circDist(minute, w.first), circDist(minute, w.second)) }!!
    }
}
