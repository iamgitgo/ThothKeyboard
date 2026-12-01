// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Idea System Phase 4: note templates. PURE (storage and crypto come in as interfaces, like the idea queue).
 *
 * A template body is plain Markdown with `{blank}` stops (the snippet fill-in system: [HermesSnippets.nextBlank], one tap on
 * "Next blank" walks through them). `{date}` and `{time}` are filled in right away and stay stops. No angle brackets, no
 * `%%` blocks: the text is also what the Mac model sees when proposing blanks. Templates never insert themselves; only a tap.
 */
object ThothTemplates {
    data class Template(val id: String, val name: String, val body: String, val builtin: Boolean = false)

    const val MAX_NAME = 40
    const val MAX_BODY = 6000
    const val MAX_USER = 40
    private const val FILE = "templates.v1"

    // ------------------------------------------------------------------------------------------------ starter set

    private fun t(id: String, name: String, vararg lines: String) = Template("starter-$id", name, lines.joinToString("\n"), true)

    val STARTERS: List<Template> = listOf(
        t("idea", "Idea card",
            "# {idea title}", "Date: {date}", "Topic: {topic}", "",
            "## The idea", "{one or two lines}", "",
            "## Why it matters", "{why}", "",
            "## First small step", "- [ ] {next step}", "",
            "## Not now because", "{what has to start first}"),
        t("meeting", "Meeting notes",
            "# Meeting: {topic}", "Date: {date} {time}", "With: {who}", "",
            "## Decisions", "- {decision}", "",
            "## Actions", "- [ ] {action} (owner: {owner}, by {due date})", "",
            "## Notes", "{notes}", "",
            "## Next meeting", "{when}"),
        t("quote", "Supplier quote comparison",
            "# Quote check: {product}", "Date: {date}", "Bottle: 100ml only (MON FRAGRANCE)", "Qty asked: {qty}", "",
            "## {supplier A}", "- Unit price: {price A}", "- MOQ: {MOQ A}", "- Lead time: {days A}", "- Sample cost: {sample cost A}", "- Notes: {notes A}", "",
            "## {supplier B}", "- Unit price: {price B}", "- MOQ: {MOQ B}", "- Lead time: {days B}", "- Sample cost: {sample cost B}", "- Notes: {notes B}", "",
            "## Pick", "Winner: {winner and why}", "- [ ] Ask {supplier} for a sample of {item}", "- [ ] Reply to the other one by {due date}"),
        t("concept", "Product concept",
            "# Concept: {name}", "Brand: MON FRAGRANCE", "Bottle: 100ml only", "Date: {date}", "",
            "## Who it is for", "{customer}", "",
            "## Scent story", "{story, Hinglish is fine}", "Top: {top notes}", "Heart: {heart notes}", "Base: {base notes}", "",
            "## Packaging", "- Box: {box idea}", "- Label: {label idea}", "",
            "## Price", "Cost {cost} / retail {retail}", "",
            "## Open questions", "- [ ] {question}"),
        t("decision", "Decision (why and next)",
            "# Decision: {what}", "Date: {date}", "",
            "## Decided", "{decision}", "",
            "## Why", "- {reason 1}", "- {reason 2}", "",
            "## What we gave up", "{trade-off}", "",
            "## Next", "- [ ] {next step} (by {due date})", "",
            "## Look again", "{when or what changes}"),
        t("sample", "Sample review",
            "# Sample review: {product}", "Supplier: {supplier}", "Received: {date}", "",
            "## Check", "- [ ] 100ml size, weight and fill level right",
            "- [ ] Spray works, no leak", "- [ ] Cap and collar fit tight", "- [ ] Glass clean, no bubbles or scratches",
            "- [ ] Box and print match our file", "",
            "Scent and quality notes: {notes}", "Score 1 to 5: {score}", "",
            "## Verdict", "{approve, fix or reject}: {why}", "- [ ] Tell {supplier}: {what to change}"),
        t("influencer", "Influencer brief",
            "# Influencer brief: {name}", "Handle: {handle}", "Date: {date}", "Product: {product}", "Topic: Beauty Influencers", "",
            "## Goal", "{goal}", "",
            "## What to show", "- {point 1}", "- {point 2}", "",
            "## Do and avoid", "- Do: {do}", "- Avoid: {avoid}", "",
            "## Deliverables", "{count} posts or reels by {due date}", "",
            "## Deal", "{fee or gift}", "",
            "- [ ] Send sample", "- [ ] Share brief", "- [ ] Confirm posting date"),
        t("script", "Content or ad script",
            "# Script: {title}", "Platform: {platform}, length {seconds} sec", "Product: {product}", "",
            "## Hook (first 3 seconds)", "{hook}", "",
            "## Body", "1. {beat 1}", "2. {beat 2}", "3. {beat 3}", "",
            "## Call to action", "{call to action}", "",
            "## Visuals and sound", "{visuals}", "Caption: {caption}", "",
            "- [ ] Shoot", "- [ ] Edit", "- [ ] Post on {date}"),
        t("checkin", "Daily check-in",
            "# Check-in {date}", "Energy 1 to 10: {energy}", "",
            "## Top 3 today", "- [ ] {first}", "- [ ] {second}", "- [ ] {third}", "",
            "## Waiting on", "- {who}: {what}", "",
            "## Win so far", "{win}", "",
            "## Evening", "- Done: {done}", "- Tomorrow: {tomorrow}"),
    )

    /** Mine first (newest last), then the starter set. */
    fun all(user: List<Template>): List<Template> = user + STARTERS

    /** Your own templates only need text and a sane size (a saved selection may hold a quote or a callout). */
    fun userProblems(body: String): List<String> = buildList {
        if (body.isBlank()) add("empty")
        if (body.length > MAX_BODY) add("too long")
    }

    /** The strict rule the STARTER set is tested against: plain text, no angle brackets, no %% blocks. */
    fun problems(body: String): List<String> = buildList {
        if ('<' in body || '>' in body) add("angle bracket")
        if ("%%" in body) add("%% block")
        if (body.isBlank()) add("empty")
        if (body.length > MAX_BODY) add("too long")
    }

    // ------------------------------------------------------------------------------------------------ blanks

    private val BLANK = Regex("""\{[^{}\n]{1,30}\}""")

    fun blanks(body: String): List<String> = BLANK.findAll(body).map { it.value.trim('{', '}').trim() }.toList()

    /** Labels of the stops in order, with {date} / {time} named for the status line. */
    fun stops(body: String): Int = BLANK.findAll(body).count()

    // ------------------------------------------------------------------------------------------------ names

    fun cleanName(raw: String): String = raw.replace(Regex("""[\r\n\t]+"""), " ").replace(Regex("""\s+"""), " ").trim().take(MAX_NAME)

    /** First heading, else the first 4 words of the first line, without marks and blanks. */
    fun suggestName(text: String): String {
        val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return "New template"
        val plain = first.replace(Regex("""^(#{1,6}|>|[-*+]\s+(\[[ xX]\])?|\d+[.)])\s*"""), "").replace(BLANK, "").replace(Regex("""[*_`\[\]]"""), "").trim()
        val words = plain.split(Regex("""\s+""")).filter { it.isNotEmpty() }.take(4).joinToString(" ")
        return cleanName(words).ifEmpty { "New template" }
    }

    /** Name that is free among [taken] ("Name", "Name 2", ...). */
    fun uniqueName(name: String, taken: Collection<String>): String {
        val low = taken.map { it.lowercase() }.toSet()
        var n = cleanName(name).ifEmpty { "New template" }
        if (n.lowercase() !in low) return n
        var i = 2
        while ("${cleanName(name).take(MAX_NAME - 3)} $i".lowercase() in low) i++
        n = "${cleanName(name).take(MAX_NAME - 3)} $i"
        return n
    }

    // ------------------------------------------------------------------------------------------------ proposing blanks

    private val RULES: List<Pair<Regex, String>> = listOf(
        Regex("""\[\[[^\[\]\n]{1,60}\]\]""") to "note",
        Regex("""https?://\S+""") to "link",
        Regex("""[\w.+-]+@[\w-]+(\.[\w-]+)+""") to "email",
        Regex("""\b\d{4}-\d{2}-\d{2}\b""") to "date",
        Regex("""\b\d{1,2}:\d{2}\s?([AaPp][Mm])?""") to "time",
        Regex("""[$₹€£]\s?\d[\d,]*(\.\d+)?""") to "amount",
        Regex("""\b\d+(\.\d+)?\s?%""") to "percent",
        Regex("""\b\d[\d,]*\s?(pcs|pieces|units|bottles|ml|kg|g|days|weeks)\b""", RegexOption.IGNORE_CASE) to "qty",
        Regex("""(?<=\b(Hi|Hello|Dear|Hey)\s)[A-Z][a-z]{1,15}""") to "name",
    )

    /** Offline fallback: dates, times, amounts, links, quantities and greeted names become blanks. Returns the text unchanged when nothing matches. */
    fun proposeByRules(text: String): String {
        val hits = ArrayList<Triple<Int, Int, String>>()
        for ((re, label) in RULES) for (m in re.findAll(text)) {
            val s = m.range.first; val e = m.range.last + 1
            if (hits.none { s < it.second && e > it.first }) hits += Triple(s, e, label)
        }
        if (hits.isEmpty()) return text
        val sb = StringBuilder(); var pos = 0; val used = HashMap<String, Int>()
        for ((s, e, label) in hits.sortedBy { it.first }.take(MAX_BLANKS)) {
            sb.append(text, pos, s)
            val n = (used[label] ?: 0) + 1; used[label] = n
            sb.append('{').append(if (n == 1) label else "$label $n").append('}')
            pos = e
        }
        sb.append(text, pos, text.length)
        return sb.toString()
    }

    const val MAX_BLANKS = 14

    /**
     * Is [proposed] really [original] with some spans swapped for {blanks}? The model may NOT reword, drop or add text:
     * the literal pieces between blanks must appear in the original, in order, with the first piece at the start and the
     * last at the end, and each blank must stand for at least one character. Anything else = refuse (use the rule-based one).
     */
    fun verifyProposal(original: String, proposed: String): Boolean {
        if (proposed.length > MAX_BODY || '<' in proposed || '>' in proposed && '>' !in original) return false
        val marks = BLANK.findAll(proposed).toList()
        if (marks.isEmpty() || marks.size > MAX_BLANKS) return false
        val lits = ArrayList<String>(); var pos = 0
        for (m in marks) { lits += proposed.substring(pos, m.range.first); pos = m.range.last + 1 }
        lits += proposed.substring(pos)
        // blanks may not touch each other (a blank would stand for nothing)
        if (marks.zipWithNext().any { (a, b) -> a.range.last + 1 == b.range.first }) return false
        if (!original.startsWith(lits.first())) return false
        if (!original.endsWith(lits.last())) return false
        var at = lits.first().length
        val endLimit = original.length - lits.last().length
        if (at > endLimit) return false
        for (i in 1 until lits.size - 1) {
            val lit = lits[i]
            val idx = original.indexOf(lit, at + 1)
            if (lit.isEmpty() || idx < 0 || idx + lit.length > endLimit) return false
            at = idx + lit.length
        }
        // each blank is a non-empty span of the original and not the whole text
        val literalChars = lits.sumOf { it.length }
        return literalChars > 0
    }

    /** The blank labels as the model wrote them, cut to the 30-char rule; blanks that are too long or empty are refused by [verifyProposal]. */
    fun cleanProposal(raw: String): String = raw.trim().removePrefix("```").removeSuffix("```").trim()

    // ------------------------------------------------------------------------------------------------ user store (sealed)

    /** All user templates in ONE sealed file. [crypto].seal == null (Keystore refused) = nothing is written: templates are never stored in plain text. */
    class Store(private val st: ThothIdea.Storage, private val crypto: ThothIdea.Crypto) {
        private val lock = Any()

        fun read(): List<Template> = synchronized(lock) { parse(st.read(FILE)?.let { crypto.open(it) }?.toString(Charsets.UTF_8)) }

        /** False when it could not be stored (secure storage unavailable, too many, bad text). */
        fun write(list: List<Template>): Boolean = synchronized(lock) {
            val sealed = crypto.seal(serialize(list).toByteArray(Charsets.UTF_8)) ?: return false
            try { st.write(FILE, sealed); true } catch (_: Exception) { false }
        }

        fun add(name: String, body: String, idGen: () -> String = { java.util.UUID.randomUUID().toString().take(8) }): Template? = synchronized(lock) {
            val cur = read()
            if (cur.size >= MAX_USER || userProblems(body).isNotEmpty()) return null
            val tpl = Template(idGen(), uniqueName(name, cur.map { it.name } + STARTERS.map { it.name }), body.replace("\r\n", "\n"))
            if (write(cur + tpl)) tpl else null
        }

        fun update(id: String, name: String, body: String): Boolean = synchronized(lock) {
            val cur = read(); val i = cur.indexOfFirst { it.id == id }
            if (i < 0 || userProblems(body).isNotEmpty()) return false
            val others = cur.filterIndexed { j, _ -> j != i }.map { it.name } + STARTERS.map { it.name }
            write(cur.toMutableList().also { it[i] = Template(id, uniqueName(name, others), body.replace("\r\n", "\n")) })
        }

        fun remove(id: String): Boolean = synchronized(lock) { val cur = read(); cur.any { it.id == id } && write(cur.filter { it.id != id }) }
    }

    fun serialize(list: List<Template>): String =
        JsonArray(list.map { buildJsonObject { put("id", it.id); put("name", it.name); put("body", it.body) } }).toString()

    fun parse(json: String?): List<Template> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            (Json.parseToJsonElement(json) as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                val id = s("id"); val name = cleanName(s("name")); val body = s("body")
                if (id.isEmpty() || name.isEmpty() || body.isEmpty()) null else Template(id, name, body)
            }
        } catch (_: Exception) { emptyList() }
    }

    // ------------------------------------------------------------------------------------------------ export / import (one plain text file Amit picks)

    private const val MAGIC = "THOTH TEMPLATES v1"
    private const val SEP = "=== "

    fun exportText(list: List<Template>): String =
        MAGIC + "\n" + list.joinToString("") { SEP + it.name + "\n" + it.body.trimEnd('\n') + "\n" }

    /** Reads an export. Lines before the first separator are ignored; templates with problems are skipped (counted in [Imported.skipped]). */
    data class Imported(val templates: List<Pair<String, String>>, val skipped: Int)

    fun parseImport(text: String): Imported {
        val lines = text.replace("\r\n", "\n").lines()
        if (lines.firstOrNull()?.trim() != MAGIC) return Imported(emptyList(), 0)
        val out = ArrayList<Pair<String, String>>(); var skipped = 0
        var name: String? = null; val buf = StringBuilder()
        fun flush() {
            val n = name ?: return
            val body = buf.toString().trim('\n')
            if (cleanName(n).isEmpty() || userProblems(body).isNotEmpty()) skipped++ else out += cleanName(n) to body
            buf.clear()
        }
        for (line in lines.drop(1)) {
            if (line.startsWith(SEP)) { flush(); name = line.removePrefix(SEP) } else if (name != null) buf.append(line).append('\n')
        }
        flush()
        return Imported(out, skipped)
    }

    /** Adds imported templates to the store (a name that exists gets "2", "3"...), capped at [MAX_USER]. Returns how many were added. */
    fun importInto(store: Store, imp: Imported): Int {
        var added = 0
        for ((n, b) in imp.templates) if (store.add(n, b) != null) added++
        return added
    }
}
