// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Idea System Phase 3 (11-30): the Idea Bar and the Ideas list. PURE logic, no Android classes (JVM tests in ThothIdeaBarTest).
 *
 * Rules (SPEC "Phase 3: Idea Bar + promotion" + "Ideas list inside the Idea Bar"):
 *  - the list route is READ-ONLY and returns ids, titles, topics, state and a url-safe file name only; this class never holds a note body
 *  - the list lives in memory for [CACHE_MS] (60 s) and never on disk; nothing here logs
 *  - nothing shows or loads while the device is locked, in password / payment / banking fields, or with the privacy kill switch on ([gate])
 *  - Park / Done / Drop apply through POST /v1/idea/{id}/state with an Undo for [UNDO_MS] (8 s); Drop asks one confirm tap first
 *  - Promote creates nothing until a confirm row (the Mac route previews first and writes only with confirm=true)
 */
object ThothIdeaBar {
    const val VAULT = "MainSync"
    const val CACHE_MS = 60_000L
    const val UNDO_MS = 8_000L
    const val LIST_LIMIT = 100
    const val MAX_QUERY = 60
    const val MAX_WAKE = 120
    const val DONE_MARK = "done"                 // "Done" = state promoted with promoted_to "done" (no new registry state)
    val BOTS = listOf("Mark", "Rada", "Deva", "Mary", "Desi", "Loki", "Krishna")
    private val ID_RE = Regex("^[A-Za-z0-9_-]{4,64}$")
    private val FILE_RE = Regex("^[A-Za-z0-9._~%-]{1,300}$")

    // ---------------------------------------------------------------- list rows
    enum class Tab(val label: String, val wire: String) {
        DECIDE("Decide", "decide"), INBOX("Inbox", "inbox"), ACTIVE("Active", "active"), PARKED("Parked", "parked")
    }

    data class Idea(
        val id: String, val title: String, val topics: List<String>, val area: String, val state: String, val score: Int?,
        val parkedUntil: String?, val wake: String?, val created: String?, val file: String,
        val constellation: Constellation? = null,
    ) {
        /** One grey line under the row (read-only, no join button): 'In: X' (confirmed) or 'May belong to: X' (proposed / hint). */
        val constellationLine: String? get() = constellation?.let { (if (it.hint) "May belong to: " else "In: ") + it.title }
        val tab: Tab? get() = when (state) { "triaged" -> Tab.DECIDE; "inbox" -> Tab.INBOX; "active" -> Tab.ACTIVE; "parked" -> Tab.PARKED; else -> null }
        val topic: String get() = topics.firstOrNull().orEmpty()
        /** The second line of a row: topic, state, park info. Never the note text. */
        val detail: String get() = listOfNotNull(topic.ifBlank { null }, stateLabel(),
            parkedUntil?.let { "until $it" }, wake?.let { "when: $it" }).joinToString("  \u00B7  ")
        fun stateLabel() = when (state) { "triaged" -> "decide"; else -> state }
    }

    /** From the Mac's `constellation` key (id + plain title already privacy-filtered there; hint=true means not confirmed). */
    data class Constellation(val id: String, val title: String, val hint: Boolean)

    data class Counts(val inbox: Int = 0, val decide: Int = 0, val active: Int = 0, val parked: Int = 0) {
        operator fun get(t: Tab) = when (t) { Tab.DECIDE -> decide; Tab.INBOX -> inbox; Tab.ACTIVE -> active; Tab.PARKED -> parked }
        fun plus(t: Tab, n: Int) = when (t) {
            Tab.DECIDE -> copy(decide = (decide + n).coerceAtLeast(0)); Tab.INBOX -> copy(inbox = (inbox + n).coerceAtLeast(0))
            Tab.ACTIVE -> copy(active = (active + n).coerceAtLeast(0)); Tab.PARKED -> copy(parked = (parked + n).coerceAtLeast(0))
        }
    }

    data class Listing(val items: List<Idea>, val counts: Counts, val total: Int)

    private fun root(body: String): JsonObject? = try { Json.parseToJsonElement(body) as? JsonObject } catch (_: Exception) { null }
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun JsonObject.strOrNull(k: String) = str(k).ifBlank { null }

    private fun parseConstellation(e: kotlinx.serialization.json.JsonElement?): Constellation? {
        val o = e as? JsonObject ?: return null
        val title = o.str("title").replace(Regex("[\\u0000-\\u001f\\u007f]+"), " ").trim().take(60)
        if (title.isBlank()) return null
        return Constellation(o.str("id").take(60), title, (o["hint"] as? JsonPrimitive)?.content != "false")
    }

    /** Parses GET /v1/ideas. Rows with a bad id or file name are dropped (never opened, never sent back). */
    fun parseList(body: String): Listing? {
        val r = root(body) ?: return null
        val arr = r["items"] as? JsonArray ?: return null
        val items = arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val id = o.str("id"); val file = o.str("file")
            if (!ID_RE.matches(id) || !FILE_RE.matches(file)) return@mapNotNull null
            Idea(id, o.str("title").ifBlank { "Idea" },
                (o["topics"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.take(3),
                o.str("area"), o.str("state"), (o["score"] as? JsonPrimitive)?.intOrNull, o.strOrNull("parked_until"), o.strOrNull("wake_condition"),
                o.strOrNull("created"), file, parseConstellation(o["constellation"]))
        }
        val c = r["counts"] as? JsonObject
        fun n(k: String) = (c?.get(k) as? JsonPrimitive)?.intOrNull ?: 0
        return Listing(items, Counts(n("inbox"), n("decide"), n("active"), n("parked")), (r["total"] as? JsonPrimitive)?.intOrNull ?: items.size)
    }

    /** The link a row opens: obsidian://open?vault=MainSync&file=... The file part is validated and already url-encoded by the Mac. */
    fun noteUrl(i: Idea): String? = if (FILE_RE.matches(i.file)) "obsidian://open?vault=$VAULT&file=${i.file}" else null

    fun listPath(tab: Tab? = null, limit: Int = LIST_LIMIT) = "/v1/ideas?state=${tab?.wire ?: "all"}&limit=${limit.coerceIn(1, LIST_LIMIT)}"

    // ---------------------------------------------------------------- local filter (search box, tabs, topic chip)
    fun filter(items: List<Idea>, tab: Tab, query: String, topic: String?): List<Idea> {
        val q = query.trim().lowercase(Locale.ROOT).take(MAX_QUERY)
        return items.filter { it.tab == tab }
            .filter { topic == null || topic in it.topics }
            .filter { q.isEmpty() || (it.title + " " + it.topics.joinToString(" ") + " " + it.area).lowercase(Locale.ROOT).contains(q) }
    }

    fun topicsOf(items: List<Idea>, tab: Tab): List<String> =
        items.filter { it.tab == tab }.flatMap { it.topics }.groupingBy { it }.eachCount().entries
            .sortedWith(compareBy({ -it.value }, { it.key })).map { it.key }.take(8)

    /** The search text a user took from the field: one line, trimmed, capped. */
    fun cleanQuery(raw: String?): String = oneLine(raw, MAX_QUERY)

    private fun oneLine(raw: String?, cap: Int): String =
        (raw ?: "").replace(Regex("[\\u0000-\\u001f\\u007f]+"), " ").replace(Regex("\\s+"), " ").trim().take(cap)

    // ---------------------------------------------------------------- gates (lock screen, kill switch, blocked fields)
    enum class Gate { OPEN, LOCKED, OFFLINE, BLOCKED }

    /** Order matters: a locked phone says "locked" before anything else; the kill switch beats a blocked field. */
    fun gate(locked: Boolean, offline: Boolean, fieldBlocked: Boolean): Gate = when {
        locked -> Gate.LOCKED
        offline -> Gate.OFFLINE
        fieldBlocked -> Gate.BLOCKED
        else -> Gate.OPEN
    }

    fun gateMessage(g: Gate, blockedText: String = HermesErrors.BLOCKED): String? = when (g) {
        Gate.OPEN -> null
        Gate.LOCKED -> ThothLockGuard.MESSAGE
        Gate.OFFLINE -> ThothPrivacy.OFFLINE_MESSAGE
        Gate.BLOCKED -> blockedText
    }

    // ---------------------------------------------------------------- 60 s memory cache (never on disk)
    class Cache(private val clock: () -> Long = System::currentTimeMillis) {
        private var at = 0L
        private var value: Listing? = null
        fun put(l: Listing) { value = l; at = clock() }
        fun get(): Listing? { val v = value ?: return null; if (clock() - at >= CACHE_MS) { clear(); return null }; return v }
        fun clear() { value = null; at = 0L }
        fun isEmpty() = value == null
    }

    /** What a list load may do right now. [Blocked] means: no network call, no list shown (locked / offline / blocked field). */
    sealed interface Plan {
        data class Blocked(val gate: Gate, val message: String) : Plan
        data class FromCache(val listing: Listing) : Plan
        data object Fetch : Plan
    }

    fun plan(g: Gate, cache: Cache, force: Boolean): Plan {
        gateMessage(g)?.let { return Plan.Blocked(g, it) }
        if (!force) cache.get()?.let { return Plan.FromCache(it) }
        return Plan.Fetch
    }

    /** Locked phone / keyboard start while locked: nothing stays in memory. */
    fun wipe(cache: Cache, model: ListModel, flow: Flow) { cache.clear(); model.clear(); flow.select(null) }

    // ---------------------------------------------------------------- presets (no free typing inside an IME popup)
    data class Preset(val label: String, val value: String)

    /** Park until: dates relative to [now] (local calendar). */
    fun untilPresets(now: Calendar): List<Preset> {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = now.timeZone }
        fun plus(field: Int, n: Int) = (now.clone() as Calendar).apply { add(field, n) }.let { f.format(it.time) }
        return listOf(Preset("1 week", plus(Calendar.DAY_OF_YEAR, 7)), Preset("1 month", plus(Calendar.MONTH, 1)),
            Preset("3 months", plus(Calendar.MONTH, 3)), Preset("6 months", plus(Calendar.MONTH, 6)))
    }

    /** Short wake-up conditions; "Use field text" can supply any other one (what you typed in the field, max [MAX_WAKE]). */
    val WAKE_PRESETS = listOf("After the India trip", "When Mon Fragrance has a launch date", "When there is budget", "When I have time")

    fun cleanWake(raw: String?): String? = oneLine(raw, MAX_WAKE).ifBlank { null }

    val REMIND_PRESETS = listOf("tomorrow 9am", "in 3 days", "next monday 9am", "in 2 weeks")

    // ---------------------------------------------------------------- request bodies / replies
    private fun obj(vararg p: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(mapOf(*p)).toString()

    fun validId(id: String) = ID_RE.matches(id)
    fun statePath(id: String) = "/v1/idea/$id/state"
    fun assistPath(id: String) = "/v1/idea/$id/assist"
    fun promotePath(id: String) = "/v1/idea/$id/promote"
    const val REVIEW_PATH = "/v1/ideas/review"

    fun stateBody(state: String, until: String? = null, wake: String? = null, promotedTo: String? = null): String {
        val m = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("state" to JsonPrimitive(state))
        until?.let { m["until"] = JsonPrimitive(it) }; wake?.let { m["when"] = JsonPrimitive(it) }; promotedTo?.let { m["promoted_to"] = JsonPrimitive(it) }
        return JsonObject(m).toString()
    }

    fun assistBody(kind: String) = obj("kind" to JsonPrimitive(kind))
    fun reviewBody(topic: String) = obj("topic" to JsonPrimitive(topic))
    fun promoteBody(kind: String, bot: String?, whenText: String?, confirm: Boolean): String {
        val m = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("kind" to JsonPrimitive(kind), "confirm" to JsonPrimitive(confirm))
        bot?.let { m["bot"] = JsonPrimitive(it) }; whenText?.let { m["when"] = JsonPrimitive(it) }
        return JsonObject(m).toString()
    }

    data class Preview(val created: Boolean, val target: String, val text: String, val promotedTo: String)
    fun parsePromote(body: String): Preview? = root(body)?.let {
        Preview((it["created"] as? JsonPrimitive)?.booleanOrNull ?: false, it.str("target"), it.str("preview"), it.str("promoted_to"))
    }

    data class Review(val topic: String, val text: String, val url: String)
    fun parseReview(body: String): Review? = root(body)?.let { r ->
        val url = r.str("url")
        if (r.str("text").isBlank() || !url.startsWith("obsidian://open?vault=$VAULT&file=")) null else Review(r.str("topic"), r.str("text"), url)
    }

    fun parseText(body: String): String = root(body)?.str("text").orEmpty()
    fun parseError(body: String): String = root(body)?.str("error").orEmpty()
    fun parseState(body: String): String = root(body)?.str("state").orEmpty()

    // ---------------------------------------------------------------- the Idea Bar chips
    enum class BarAction(val label: String) {
        TITLE("Title"), CLARIFY("Clarify"), RELATED("Related"), NEXT("Next step"), REMIND("Remind me"), MAKE_TASK("Make task"),
        SEND_BOT("Send to a bot"), PARK("Park"), DONE("Done"), DROP("Drop")
    }

    val ASSIST_KIND = mapOf(BarAction.TITLE to "title", BarAction.CLARIFY to "clarify", BarAction.RELATED to "related", BarAction.NEXT to "next")

    // ---------------------------------------------------------------- commands the glue executes
    sealed interface Cmd {
        /** Park / Done / Drop (and Undo): POST /v1/idea/{id}/state. [label] is the toast text. */
        data class SetState(val idea: Idea, val state: String, val until: String?, val wake: String?, val promotedTo: String?, val label: String, val isUndo: Boolean = false) : Cmd
        data class Assist(val idea: Idea, val kind: String) : Cmd
        data class PromotePreview(val idea: Idea, val kind: String, val bot: String?, val whenText: String?) : Cmd
        data class PromoteDo(val idea: Idea, val kind: String, val bot: String?, val whenText: String?) : Cmd
        /** The Bar chip needs an idea and none is chosen: the glue opens the list in pick mode. */
        data class NeedIdea(val action: BarAction) : Cmd
    }

    // ================================================================================================================
    // the action flow shared by the Idea Bar row and the Ideas list row menu
    // ================================================================================================================
    class Flow(private val clock: () -> Long = System::currentTimeMillis) {
        enum class Step { NONE, MENU, PARK, PROMOTE_KIND, PROMOTE_BOT, PROMOTE_WHEN, DROP_CONFIRM, PROMOTE_CONFIRM }

        /** The idea the Bar / row menu acts on. */
        var idea: Idea? = null; private set
        var step = Step.NONE; private set

        private var kind: String? = null
        private var bot: String? = null
        private var whenText: String? = null
        /** The text the Mac says it would write; shown in the confirm row. Only set between preview and confirm. */
        var preview: String? = null; private set

        class Undo(val idea: Idea, val label: String, val expiresAt: Long)
        var undo: Undo? = null; private set

        fun select(i: Idea?) { idea = i; reset() }
        fun reset() { step = Step.NONE; kind = null; bot = null; whenText = null; preview = null }
        fun cancel() = reset()

        /** A row menu opens for [i] (long press / the row's menu button). */
        fun openMenu(i: Idea) { idea = i; reset(); step = Step.MENU }

        /** A Bar chip was tapped. Null = the step changed (render the next chips) and nothing runs yet. */
        fun bar(a: BarAction): Cmd? {
            val i = idea ?: return Cmd.NeedIdea(a)
            return when (a) {
                BarAction.TITLE, BarAction.CLARIFY, BarAction.RELATED, BarAction.NEXT -> { reset(); Cmd.Assist(i, ASSIST_KIND.getValue(a)) }
                BarAction.REMIND -> { reset(); kind = "remind"; step = Step.PROMOTE_WHEN; null }
                BarAction.MAKE_TASK -> { reset(); kind = "loop"; Cmd.PromotePreview(i, "loop", null, null) }
                BarAction.SEND_BOT -> { reset(); kind = "bot"; step = Step.PROMOTE_BOT; null }
                BarAction.PARK -> { reset(); step = Step.PARK; null }
                BarAction.DONE -> done(i)
                BarAction.DROP -> { reset(); step = Step.DROP_CONFIRM; null }
            }
        }

        // ---- row menu items (same flow) ----
        fun menuPark() { step = Step.PARK }
        fun menuPromote() { step = Step.PROMOTE_KIND }
        fun menuDone(): Cmd? = idea?.let { done(it) }
        fun menuDrop() { step = Step.DROP_CONFIRM }

        private fun done(i: Idea): Cmd = stateCmd(i, "promoted", null, null, DONE_MARK, "Marked done")

        /** "Park" with no date and no condition (the plain park). */
        fun parkPlain(): Cmd? = idea?.let { stateCmd(it, "parked", null, null, null, "Parked") }
        fun parkUntil(date: String): Cmd? = idea?.let { stateCmd(it, "parked", date, null, null, "Parked until $date") }
        fun parkWhen(text: String): Cmd? { val w = cleanWake(text) ?: return null; return idea?.let { stateCmd(it, "parked", null, w, null, "Parked until: $w") } }

        /** The one confirm tap for Drop. Without the Drop step nothing happens. */
        fun confirmDrop(): Cmd? { val i = idea ?: return null; if (step != Step.DROP_CONFIRM) return null; return stateCmd(i, "dropped", null, null, null, "Dropped") }

        private fun stateCmd(i: Idea, st: String, until: String?, wake: String?, promotedTo: String?, label: String): Cmd {
            reset()
            return Cmd.SetState(i, st, until, wake, promotedTo, label)
        }

        /** The glue reports the state change went through: an Undo is offered for [UNDO_MS]. */
        fun stateApplied(c: Cmd.SetState) {
            undo = if (c.isUndo) null else Undo(c.idea, c.label, clock() + UNDO_MS)
            if (idea?.id == c.idea.id) idea = null // the idea left its list: the Bar has no idea context any more
        }

        fun undoAvailable(): Boolean { val u = undo ?: return false; if (clock() >= u.expiresAt) { undo = null; return false }; return true }

        /** Undo = put the idea back into the state it had (always its old registry state). Null when the 8 s are over. */
        fun undoCmd(): Cmd.SetState? {
            if (!undoAvailable()) return null
            val u = undo ?: return null
            undo = null
            val back = u.idea.state.takeIf { it in setOf("inbox", "triaged", "active", "parked") } ?: return null
            return Cmd.SetState(u.idea, back, u.idea.parkedUntil.takeIf { back == "parked" }, u.idea.wake.takeIf { back == "parked" }, null, "Undone", isUndo = true)
        }

        // ---- promote ----
        fun promoteKind(k: String): Cmd? {
            val i = idea ?: return null
            kind = k; bot = null; whenText = null
            return when (k) {
                "loop" -> Cmd.PromotePreview(i, "loop", null, null)
                "bot" -> { step = Step.PROMOTE_BOT; null }
                "remind" -> { step = Step.PROMOTE_WHEN; null }
                else -> null
            }
        }

        fun promoteBot(name: String): Cmd? {
            val i = idea ?: return null
            if (name !in BOTS) return null
            kind = "bot"; bot = name
            return Cmd.PromotePreview(i, "bot", name, null)
        }

        fun promoteWhen(text: String): Cmd? {
            val i = idea ?: return null
            kind = "remind"; whenText = text
            return Cmd.PromotePreview(i, "remind", null, text)
        }

        /** The Mac answered the preview: show the confirm row. Nothing has been created yet. */
        fun previewReady(text: String) { preview = text; step = Step.PROMOTE_CONFIRM }

        /** The confirm tap: ONLY this call can produce a write. */
        fun confirmPromote(): Cmd? {
            if (step != Step.PROMOTE_CONFIRM) return null
            val i = idea ?: return null
            val k = kind ?: return null
            val c = Cmd.PromoteDo(i, k, bot, whenText)
            reset()
            return c
        }

        /** After a successful promote the idea leaves its list. */
        fun promoted() { idea = null; reset() }
    }

    // ================================================================================================================
    // the list model (tabs, search, topic chip, optimistic removal)
    // ================================================================================================================
    class ListModel {
        var tab = Tab.DECIDE
        var query = ""; private set
        var topic: String? = null; private set
        private var items: List<Idea> = emptyList()
        var counts = Counts(); private set

        fun load(l: Listing) { items = l.items; counts = l.counts }
        fun clear() { items = emptyList(); counts = Counts(); query = ""; topic = null }
        fun setQuery(q: String) { query = cleanQuery(q) }
        fun clearQuery() { query = "" }
        fun toggleTopic(t: String) { topic = if (topic == t) null else t }
        fun selectTab(t: Tab) { tab = t; topic = null }
        fun visible(): List<Idea> = filter(items, tab, query, topic)
        fun topics(): List<String> = topicsOf(items, tab)
        fun all(): List<Idea> = items

        /** Optimistic: the idea leaves the list at once; [putBack] restores it if the Mac said no, or on Undo. */
        fun remove(id: String) {
            val i = items.firstOrNull { it.id == id } ?: return
            items = items.filterNot { it.id == id }
            i.tab?.let { counts = counts.plus(it, -1) }
        }
        fun putBack(i: Idea) {
            if (items.none { it.id == i.id }) { items = items + i; i.tab?.let { counts = counts.plus(it, 1) } }
        }
    }
}
