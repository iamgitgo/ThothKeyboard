// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/*
 * Thoth G: pure logic for the typing-comfort features (no Android classes, JVM-testable).
 * Nothing here stores, logs or sends typed text.
 */

/** Text shortcuts: "addr = 12 Example Street" typed as `addr;` or `addr ` expands in place. */
object ThothShortcuts {
    const val MAX_KEY = 20
    const val MAX_COUNT = 100

    const val DEFAULT = "addr = 123 Example Street, City, ST 00000 (edit me in Typing settings)\n" +
        "omw = On my way, will be there soon.\n" +
        "thx = Thanks so much, I really appreciate it!\n" +
        "sig = Thanks and regards,\\nAmit\n"

    /** "key = text" per line. Key: no spaces, no trailing ';', 1..20 chars. Text: `\n` = new line. Later duplicate keys win. */
    fun parse(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in raw.lines()) {
            val i = line.indexOf('=')
            if (i < 1) continue
            val key = line.substring(0, i).trim().trimEnd(';').lowercase(Locale.ROOT)
            val text = line.substring(i + 1).trim().replace("\\n", "\n")
            if (key.isEmpty() || key.length > MAX_KEY || key.any { it.isWhitespace() || it == ';' } || text.isEmpty()) continue
            out[key] = text
            if (out.size >= MAX_COUNT) break
        }
        return out
    }

    /** Is [c] one of the two triggers (';' or space) that make a shortcut expand? */
    fun isTrigger(c: Int) = c == ';'.code || c == ' '.code

    /** The word right before the cursor (everything after the last white space). */
    fun wordBefore(before: CharSequence): String {
        var i = before.length
        while (i > 0 && !before[i - 1].isWhitespace()) i--
        return before.substring(i)
    }

    /**
     * Returns the expansion for [word] (case-insensitive) or null. Never expands in blocked fields
     * ([blocked] = password / e-mail field) and ignores words that are not a whole shortcut key.
     */
    fun lookup(map: Map<String, String>, word: String, blocked: Boolean): String? {
        if (blocked || word.isEmpty() || word.length > MAX_KEY) return null
        return map[word.lowercase(Locale.ROOT)]
    }
}

/** Snippet text helpers: folders (`## Name` header lines) and {date} / {time} variables. */
object ThothSnippetText {
    private val FOLDER = Regex("""^\s*##\s*(.{1,24}?)\s*$""")

    fun folderOf(line: String): String? = FOLDER.find(line)?.groupValues?.get(1)

    /** Replaces {date} and {time} (any case); {name}, {qty} and every other {blank} stay for the tap-through. */
    fun resolve(body: String, dateText: String, timeText: String): String =
        body.replace(Regex("""\{date\}""", RegexOption.IGNORE_CASE), dateText)
            .replace(Regex("""\{time\}""", RegexOption.IGNORE_CASE), timeText)

    private val DT = Regex("""\{(date|time)\}""", RegexOption.IGNORE_CASE)

    /**
     * For snippets: {date} / {time} are filled in right away but stay tap-through stops (Next blank selects them so you can
     * type over them). Returns the text plus the filled values in the order they appear.
     */
    fun prefill(body: String, dateText: String, timeText: String): Pair<String, List<String>> {
        val values = ArrayList<String>()
        val text = DT.replace(body) { m ->
            val v = if (m.groupValues[1].equals("date", true)) dateText else timeText
            values.add(v); v
        }
        return text to values
    }

    /** Small hint for the status line: "{qty}" -> "qty". */
    fun blankLabel(blank: String): String = blank.trim('{', '}').trim()

    const val STARTER_FOLDERS = "## Suppliers\n" +
        "Price request | Hi {name}, could you send your best price for {qty} pieces? Please include MOQ and lead time. Thanks, {date}.\n" +
        "Sample request | Hi {name}, we'd like a sample of this item before ordering {qty}. Please share cost and shipping time.\n" +
        "## Brand\n" +
        "Brand intro | Hi {name}, thanks for your interest. We'll get back to you by {date} {time}.\n" +
        "## Personal\n" +
        "Running late | Running late, will be there by {time}.\n"
}

/** Smart dates: "tomorrow", "next Friday", "in 3 days", Hinglish "kal", "parso". Local rules only. */
object ThothSmartDates {
    const val DEFAULT_FORMAT = "EEE, MMM d, yyyy"

    /** [phrase] = the exact text before the cursor to replace (kept in the user's own casing, incl. one trailing space). */
    data class Hit(val phrase: String, val date: Calendar, val hint: String)

    fun format(c: Calendar, pattern: String): String = try {
        SimpleDateFormat(pattern, Locale.US).also { it.timeZone = c.timeZone }.format(c.time)
    } catch (_: Exception) { SimpleDateFormat(DEFAULT_FORMAT, Locale.US).also { it.timeZone = c.timeZone }.format(c.time) }

    private val DAYS = mapOf(
        // full names only: 3-letter forms (sun, wed, sat, mon) are ordinary words and would pop chips all the time
        "monday" to Calendar.MONDAY, "tuesday" to Calendar.TUESDAY, "tues" to Calendar.TUESDAY,
        "wednesday" to Calendar.WEDNESDAY, "thursday" to Calendar.THURSDAY, "thurs" to Calendar.THURSDAY,
        "friday" to Calendar.FRIDAY, "saturday" to Calendar.SATURDAY, "sunday" to Calendar.SUNDAY,
        // roman Hindi weekday names
        "somvar" to Calendar.MONDAY, "somwar" to Calendar.MONDAY, "mangalvar" to Calendar.TUESDAY, "mangalwar" to Calendar.TUESDAY,
        "budhvar" to Calendar.WEDNESDAY, "budhwar" to Calendar.WEDNESDAY, "guruvar" to Calendar.THURSDAY, "guruwar" to Calendar.THURSDAY,
        "veervar" to Calendar.THURSDAY, "shukravar" to Calendar.FRIDAY, "shukrawar" to Calendar.FRIDAY, "shanivar" to Calendar.SATURDAY,
        "shaniwar" to Calendar.SATURDAY, "ravivar" to Calendar.SUNDAY, "itwar" to Calendar.SUNDAY, "itvar" to Calendar.SUNDAY,
    )
    private val NUMBER_WORDS = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "twelve" to 12, "fourteen" to 14)

    private val DAY_ALT = DAYS.keys.sortedByDescending { it.length }.joinToString("|")
    private val R_WEEKDAY = Regex("""(?:(this|next|last|agle|agla|pichle|pichla)\s+)?($DAY_ALT)""")
    private val R_IN = Regex("""in\s+(\d{1,3}|a|an|one|two|three|four|five|six|seven|eight|nine|ten|twelve|fourteen)\s+(days|day|weeks|week|months|month)""")
    private val R_HI_AFTER = Regex("""(\d{1,3})\s+(din|hafte|hafta|mahine|mahina)\s+(baad|bad|pehle|pahle)""")
    // NOTE: in every alternation the longer word comes first (days|day, parson|parso): the end-of-text check runs after the match
    private val R_SIMPLE = Regex(
        """day\s+after\s+tomorrow|day\s+before\s+yesterday|next\s+week|next\s+month|agle\s+hafte|agla\s+hafta|agle\s+mahine|agla\s+mahina|""" +
        """tomorrow|tomorow|tmrw|yesterday|today|tonight|aaj|kal|parson|parso""")

    private fun at(base: Calendar, days: Int = 0, months: Int = 0): Calendar =
        (base.clone() as Calendar).apply { add(Calendar.MONTH, months); add(Calendar.DAY_OF_MONTH, days) }

    /** Monday of the week that holds [c] (weeks run Monday-Sunday). */
    private fun mondayOf(c: Calendar): Calendar {
        val x = at(c); val back = (x.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
        x.add(Calendar.DAY_OF_MONTH, -back); return x
    }

    private fun upcoming(today: Calendar, dow: Int): Calendar { // strictly after today
        var d = (dow - today.get(Calendar.DAY_OF_WEEK) + 7) % 7
        if (d == 0) d = 7
        return at(today, d)
    }

    private fun previous(today: Calendar, dow: Int): Calendar { // strictly before today
        var d = (today.get(Calendar.DAY_OF_WEEK) - dow + 7) % 7
        if (d == 0) d = 7
        return at(today, -d)
    }

    private fun nextWeekDay(today: Calendar, dow: Int): Calendar =
        at(mondayOf(today), 7 + (dow - Calendar.MONDAY + 7) % 7)

    private fun unitDays(base: Calendar, n: Int, unit: String, sign: Int): Calendar = when {
        unit.startsWith("day") || unit == "din" -> at(base, sign * n)
        unit.startsWith("week") || unit.startsWith("haft") -> at(base, sign * 7 * n)
        else -> at(base, months = sign * n)
    }

    /** What the typed word / phrase at the cursor could mean as a date. Empty when nothing matches. */
    fun find(before: CharSequence, today: Calendar): List<Hit> {
        val tail = before.takeLast(48).toString()
        val trailingSpace = tail.endsWith(" ")
        val body = if (trailingSpace) tail.dropLast(1) else tail
        if (body.isEmpty() || body.endsWith(" ")) return emptyList()
        val lower = body.lowercase(Locale.ROOT)
        data class Cand(val start: Int, val hits: List<Pair<Calendar, String>>)
        val cands = ArrayList<Cand>()

        fun tryRule(rx: Regex, build: (MatchResult) -> List<Pair<Calendar, String>>?) {
            var m = rx.find(lower)
            while (m != null) {
                if (m.range.last == lower.length - 1 && (m.range.first == 0 || !lower[m.range.first - 1].isLetterOrDigit())) {
                    build(m)?.takeIf { it.isNotEmpty() }?.let { cands.add(Cand(m!!.range.first, it)) }
                }
                m = m.next()
            }
        }

        tryRule(R_SIMPLE) { m ->
            when (m.value.replace(Regex("\\s+"), " ")) {
                "today", "tonight", "aaj" -> listOf(at(today) to "today")
                "tomorrow", "tomorow", "tmrw" -> listOf(at(today, 1) to "tomorrow")
                "yesterday" -> listOf(at(today, -1) to "yesterday")
                "day after tomorrow" -> listOf(at(today, 2) to "day after tomorrow")
                "day before yesterday" -> listOf(at(today, -2) to "day before yesterday")
                "next week", "agle hafte", "agla hafta" -> listOf(at(today, 7) to "next week")
                "next month", "agle mahine", "agla mahina" -> listOf(at(today, months = 1) to "next month")
                "kal" -> listOf(at(today, 1) to "tomorrow", at(today, -1) to "yesterday") // kal means both: tomorrow first
                "parso", "parson" -> listOf(at(today, 2) to "in 2 days", at(today, -2) to "2 days ago")
                else -> null
            }
        }
        tryRule(R_WEEKDAY) { m ->
            val mod = m.groupValues[1]; val dow = DAYS[m.groupValues[2]] ?: return@tryRule null
            val name = m.groupValues[2].replaceFirstChar { it.uppercase() }
            when (mod) {
                "", "this" -> listOf(upcoming(today, dow) to name)
                "next", "agle", "agla" -> {
                    val a = nextWeekDay(today, dow); val b = upcoming(today, dow)
                    if (a == b || a.timeInMillis == b.timeInMillis) listOf(a to "next $name")
                    else listOf(a to "next $name (next week)", b to "$name (coming)")
                }
                else -> listOf(previous(today, dow) to "last $name")
            }
        }
        tryRule(R_IN) { m ->
            val n = m.groupValues[1].toIntOrNull() ?: NUMBER_WORDS[m.groupValues[1]] ?: return@tryRule null
            if (n < 1) return@tryRule null
            listOf(unitDays(today, n, m.groupValues[2], 1) to "in $n ${m.groupValues[2]}")
        }
        tryRule(R_HI_AFTER) { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@tryRule null
            if (n < 1) return@tryRule null
            val sign = if (m.groupValues[3].startsWith("b")) 1 else -1
            listOf(unitDays(today, n, m.groupValues[2], sign) to (if (sign > 0) "$n ${m.groupValues[2]} baad" else "$n ${m.groupValues[2]} pehle"))
        }
        val best = cands.minByOrNull { it.start } ?: return emptyList() // longest phrase wins ("day after tomorrow" beats "tomorrow")
        val phrase = body.substring(best.start) + if (trailingSpace) " " else ""
        return best.hits.map { Hit(phrase, it.first, it.second) }
    }

    /** Chip text: the date, plus the reading when there are several. */
    fun label(h: Hit, all: List<Hit>, pattern: String, today: Calendar): String {
        val d = format(h.date, pattern)
        return if (all.size > 1) "$d \u00B7 ${h.hint}" else d
    }
}

/** Space-bar cursor slide: dead zone before a slide starts (so long-press language toggle still works) and step size. */
object ThothSlide {
    const val SLOP_DP = 16   // finger must travel this far before it counts as a slide; a held-still / wobbling finger stays a long-press
    const val SPACE_SLOP_DP = 6   // space bar only: a real slide counts after a few mm, so it wins over the hold menu timer
    const val STEP_DP = 10   // one cursor step per this much travel after that
    const val LONG_PRESS_MS_DEFAULT = 400

    fun slideStarted(dx: Int, dy: Int, slopPx: Int): Boolean = Math.abs(dx) >= slopPx || Math.abs(dy) >= slopPx

    /** The long-press toggle may fire only while no slide has started. */
    fun longPressAllowed(slideStarted: Boolean, heldMs: Long, longPressMs: Int = LONG_PRESS_MS_DEFAULT) = !slideStarted && heldMs >= longPressMs

    fun steps(travelPx: Int, stepPx: Int): Int = if (stepPx <= 0) 0 else travelPx / stepPx

    fun dpToPx(dp: Int, density: Float) = Math.round(dp * density)
}

/** Clipboard: what counts as sensitive and when an unpinned sensitive item is wiped. */
object ThothClipRules {
    const val SENSITIVE_TTL_MS = 60_000L

    /** Package names of password managers: a copy made while the keyboard is open in one of them is treated as sensitive. */
    val PASSWORD_MANAGERS = setOf(
        "com.x8bit.bitwarden", "com.bitwarden.authenticator", "com.agilebits.onepassword", "com.onepassword.android", "com.lastpass.lpandroid",
        "com.dashlane", "me.proton.android.pass", "org.keepassxc", "keepass2android.keepass2android", "keepass2android.keepass2android_nonet",
        "com.beemdevelopment.aegis", "com.google.android.apps.authenticator2", "com.samsung.android.samsungpass", "com.keepersecurity.passwordmanager",
        "com.roboform.android", "com.enpass.android", "com.nordpass.android.app.password.manager",
    )

    /** [osFlag] = ClipDescription extra android.content.extra.IS_SENSITIVE; [pkg] = app the keyboard is in; [passwordField] = current field type. */
    fun isSensitive(osFlag: Boolean?, pkg: String?, passwordField: Boolean): Boolean =
        osFlag == true || passwordField || (pkg != null && pkg in PASSWORD_MANAGERS)

    /** Remembers which clip ids expire when. Ids only: no clip text lives here. */
    class Tracker(private val ttlMs: Long = SENSITIVE_TTL_MS) {
        private val due = LinkedHashMap<Long, Long>()

        fun mark(id: Long, now: Long) { due[id] = now + ttlMs }
        fun forget(id: Long) { due.remove(id) }
        fun size() = due.size
        fun nextDueAt(): Long? = due.values.minOrNull()

        /** Ids whose time is up and that are still not pinned. Pinned and vanished ids are dropped from the list silently. */
        fun sweep(now: Long, isPinned: (Long) -> Boolean, exists: (Long) -> Boolean): List<Long> {
            val gone = ArrayList<Long>(); val wipe = ArrayList<Long>()
            for ((id, at) in due) {
                if (!exists(id) || isPinned(id)) { gone.add(id); continue }   // pinned items stay for good
                if (now >= at) wipe.add(id)
            }
            gone.forEach { due.remove(it) }; wipe.forEach { due.remove(it) }
            return wipe
        }

        fun encode(): String = due.entries.joinToString(",") { "${it.key}:${it.value}" }
        fun load(s: String) {
            due.clear()
            s.split(',').forEach { p ->
                val kv = p.split(':'); val k = kv.getOrNull(0)?.toLongOrNull(); val v = kv.getOrNull(1)?.toLongOrNull()
                if (k != null && v != null) due[k] = v
            }
        }
    }
}

/** Select helpers that need only the text around the cursor. */
object ThothSelect {
    /** Line range (start, end) as offsets relative to the cursor: (-chars back to line start, chars forward to line end). */
    fun lineAround(before: CharSequence, after: CharSequence): Pair<Int, Int> {
        var back = 0
        while (back < before.length && before[before.length - 1 - back] != '\n') back++
        var fwd = 0
        while (fwd < after.length && after[fwd] != '\n') fwd++
        return -back to fwd
    }
}
