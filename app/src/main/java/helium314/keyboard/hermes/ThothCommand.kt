// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth Command layer (11-29). Pure logic, no Android classes (JVM tests in ThothCommandTest).
 *
 * Hold the Tools key and the keyboard turns into labelled tiles in QWERTY positions. EVERY lettered tile opens a small
 * menu (even with one item); the letter is the first letter of the feature so nothing needs memorising. One smooth gesture:
 * hold Tools -> slide to a tile (its menu opens next to it) -> slide onto an item -> release runs it. Releasing on the tile
 * or on empty space cancels. If the finger lifts straight away (no slide) the layer stays open for tap-then-tap use.
 *
 * Every item is an existing Thoth action: [Act] is an enum and HermesController.commandRun() switches over it with an
 * exhaustive `when`, so an item without an implementation can not compile.
 */
enum class Act {
    ASK, ZH, ZH_EN, CLEAN, CALC, CURRENCY, DATE, TIME, DATETIME, DAILY, EXPLAIN, FIX, TONE, HINGLISH, TO_HERMES, TO_LOOPS,
    ISHA, KILL, FIND, LANG_SWITCH, SEND_MAC, MAC_CLIPS, QUICK_NOTE, NOTE_PROJECT, PHOTO, PINNED, REMIND, REPLY,
    SUMMARIZE, SPANISH, SNIPPETS, SELECTION, TRANSLATE_COPIED, TELEGRAM, UNDO, REDO, VOICE_NOTE, EMAIL, CONTINUE, YOGA, NEST, NUMBER_ROW, HEIGHT, IDEA, IDEA_FIELD, IDEA_BAR, TEMPLATES,
    /** J1: open an app screen ([ThothApps] knows where) / reopen one of the last places opened this way. */
    APP_GO, APP_JUMP
}

/**
 * One feature that can sit in a tile menu. [network] items grey out while the kill switch is on; [confirm] items have a real
 * side effect and always end in their own confirm tap (release alone never fires them); [hint] is the grey line under the name.
 */
data class CmdItem(val id: String, val act: Act, val label: String, val hint: String, val network: Boolean = false, val confirm: Boolean = false)

/** State that changes the wording of some items. */
data class CmdState(val hinglish: Boolean = false, val spanish: Boolean = false, val clean: Boolean = false, val offline: Boolean = false, val numberRow: Boolean = false,
                    /** Raw "Jump back" list (place ids, newest first); shows the place names on the J items. */
                    val jumpRaw: String = "")

object ThothCommand {
    /** Every feature that can be placed on a tile. Order = how the pickers list them. */
    val CATALOG: List<CmdItem> = listOf(
        CmdItem("ask", Act.ASK, "Ask AI", "Answers what you typed, below it", network = true),
        CmdItem("zh", Act.ZH, "English to Chinese", "Supplier-friendly Chinese, preview first", network = true),
        CmdItem("zh_en", Act.ZH_EN, "Chinese to English", "Reads Chinese text, preview first", network = true),
        CmdItem("clean", Act.CLEAN, "Clean dictation", "Tidies dictated text after the mic stops"),
        CmdItem("calc", Act.CALC, "Calculator", "Solves 12*5+3 before the cursor"),
        CmdItem("currency", Act.CURRENCY, "Currency", "100 usd to inr, live rate", network = true),
        CmdItem("date", Act.DATE, "Date", "Types today's date"),
        CmdItem("time", Act.TIME, "Time", "Types the time now"),
        CmdItem("datetime", Act.DATETIME, "Date + time", "Types date and time"),
        CmdItem("daily", Act.DAILY, "Daily-note link", "Types today's [[date]] link"),
        CmdItem("explain", Act.EXPLAIN, "Explain", "Explains the text in plain words", network = true),
        CmdItem("fix", Act.FIX, "Fix", "Fixes spelling and grammar, preview first", network = true),
        CmdItem("tone", Act.TONE, "Tone slider", "Formal to casual, you tap Apply", network = true),
        CmdItem("hinglish", Act.HINGLISH, "Hinglish typing", "Switches English and Hinglish typing"),
        CmdItem("to_hermes", Act.TO_HERMES, "Send to Hermes", "Sends your text as a task, asks first", network = true, confirm = true),
        CmdItem("loops", Act.TO_LOOPS, "Add to Open Loops", "Adds your text to Open Loops, asks first", network = true, confirm = true),
        CmdItem("isha", Act.ISHA, "Ask Isha", "Opens the Isha voice assistant"),
        CmdItem("kill", Act.KILL, "Offline mode", "Cuts every network feature"),
        CmdItem("find", Act.FIND, "Find [[link]]", "Finds a vault note and types its link", network = true),
        CmdItem("lang", Act.LANG_SWITCH, "Language switch", "Next keyboard language"),
        CmdItem("send_mac", Act.SEND_MAC, "Send to Mac", "Sends text to the Mac clipboard, asks first", network = true, confirm = true),
        CmdItem("mac_clips", Act.MAC_CLIPS, "Mac clips", "Pick from the Mac clipboard history", network = true),
        CmdItem("quick_note", Act.QUICK_NOTE, "Quick note capture", "Saves a note to your inbox with tags", network = true),
        CmdItem("note_project", Act.NOTE_PROJECT, "Note to a project", "Adds a line to a project, asks twice", network = true, confirm = true),
        CmdItem("photo", Act.PHOTO, "Photo to text", "Reads text from a picture", network = true),
        CmdItem("pinned", Act.PINNED, "Pinned clips", "Opens the clipboard, pinned first"),
        CmdItem("project_note", Act.NOTE_PROJECT, "Project note", "Adds a line to a project, asks twice", network = true, confirm = true),
        CmdItem("remind", Act.REMIND, "Remind me", "Reads the time, you tap Set reminder", network = true, confirm = true),
        CmdItem("reply", Act.REPLY, "Reply for me", "Drafts a reply, preview first", network = true),
        CmdItem("summarize", Act.SUMMARIZE, "Summarize", "Two-line summary, preview first", network = true),
        CmdItem("spanish", Act.SPANISH, "Spanish chat mode", "AI key writes Spanish in this app"),
        CmdItem("snippets", Act.SNIPPETS, "Snippets", "Your saved phrases"),
        CmdItem("templates", Act.TEMPLATES, "Templates", "Meeting, quote, idea card with tap-through blanks"),
        CmdItem("selection", Act.SELECTION, "Selection row", "Word, line, all, cut, copy, paste"),
        CmdItem("translate_copied", Act.TRANSLATE_COPIED, "Translate copied", "Translates what you copied, read-only", network = true),
        CmdItem("telegram", Act.TELEGRAM, "Telegram-length", "Makes it short and chatty", network = true),
        CmdItem("undo", Act.UNDO, "Undo", "Undoes the last typing"),
        CmdItem("redo", Act.REDO, "Redo", "Redoes what you undid"),
        CmdItem("voice_note", Act.VOICE_NOTE, "Voice note", "Records, converts to text, saves it", network = true),
        CmdItem("email", Act.EMAIL, "Email draft", "Turns your notes into an email", network = true),
        CmdItem("continue", Act.CONTINUE, "Continue my sentence", "Adds the next few words", network = true),
        CmdItem("yoga", Act.YOGA, "Yoga on LR TV", "Starts yoga on the TV, asks to confirm", network = true, confirm = true),
        CmdItem("nest", Act.NEST, "Nest Hub cast", "Casts to the Nest Hub, asks to confirm", network = true, confirm = true),
        CmdItem("number_row", Act.NUMBER_ROW, "Number row on/off", "Shows or hides the digit row (same setting as ?123 hold)"),
        CmdItem("height", Act.HEIGHT, "Height", "Taller or shorter keys: a small - % + bar (layout only)"),
        CmdItem("idea", Act.IDEA, "New idea", "Opens a new idea note in Obsidian (works offline, type or dictate there)"),
        CmdItem("idea_field", Act.IDEA_FIELD, "Save field text as idea", "Opens a new idea note in Obsidian with your selection or field text, asks first", confirm = true),
        CmdItem("idea_bar", Act.IDEA_BAR, "Idea Bar", "Ideas list, park, promote (not while the phone is locked)", network = true),
    ) + ThothApps.catalogItems() // J1: 'Place · App' jumps + Jump back

    private val BY_ID = CATALOG.associateBy { it.id }
    fun item(id: String): CmdItem? = BY_ID[id]

    /** Short wording of one catalog item for the tile label when a tile is re-assigned (<= 7 chars). */
    private fun short(i: CmdItem) = when (i.id) {
        "zh" -> "Chinese"; "zh_en" -> "Chinese"; "datetime" -> "Date"; "daily" -> "Daily"; "to_hermes" -> "Hermes"; "loops" -> "Loops"
        "find" -> "Find"; "lang" -> "Lang"; "send_mac" -> "Mac"; "mac_clips" -> "Mac"; "quick_note" -> "Note"; "note_project" -> "Project"
        "project_note" -> "Project"; "translate_copied" -> "Transl."; "voice_note" -> "Voice"; "continue" -> "Continue"; "email" -> "Email"
        "selection" -> "Select"; "spanish" -> "Spanish"; "telegram" -> "Telegr."; "yoga" -> "Yoga"; "nest" -> "Nest"
        else -> i.label.substringBefore(' ').take(9)
    }

    const val MAX_ITEMS = 8 // C holds 5 features + 2 app places (J1)
    val ROWS = listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
    val LETTERS: List<Char> = ROWS.flatMap { it.toList() }
    const val SPARE = "QXZ"

    /** Default map: letter, tile label (<= 7 chars so it fits the tile), items (first = most used). */
    data class TileDef(val letter: Char, val label: String, val items: List<String>)

    val DEFAULTS: List<TileDef> = listOf(
        TileDef('A', "Ask", listOf("ask")),
        TileDef('B', "Brands", listOf("go_brands_astral", "go_brands_gggp")), // J1: each place under its OWN first letter; new items at the bottom
        TileDef('C', "Chinese", listOf("zh", "zh_en", "clean", "calc", "currency", "go_calendar_mauj", "go_call_notes")),
        TileDef('D', "Date", listOf("date", "time", "datetime", "daily", "go_diary_mauj")),
        TileDef('E', "Explain", listOf("explain")),
        TileDef('F', "Fix", listOf("fix", "tone")),
        TileDef('G', "Goals", listOf("go_goals_gggp")),
        TileDef('H', "Hinglish", listOf("hinglish", "to_hermes", "loops", "height")), // H = Hinglish, and H = Height
        TileDef('I', "Idea", listOf("idea", "idea_bar", "idea_field", "isha", "go_influencers_astral", "go_influencers_lajiiiwibe")), // I = Idea (Isha moved to the fourth item; Idea Bar second)
        TileDef('J', "Jump", ThothApps.JUMP_IDS), // J = Jump back: the last 3 places opened with the keyboard
        TileDef('K', "Kill", listOf("kill")),
        TileDef('L', "Link", listOf("find", "lang", "go_library_astral", "go_loops_gggp")),
        TileDef('M', "Mac", listOf("send_mac", "mac_clips", "go_market_astral")),
        TileDef('N', "Note", listOf("quick_note", "note_project", "number_row")), // N = Note, and N = Number row
        TileDef('O', "OCR", listOf("photo", "go_occasions_astral")),
        TileDef('P', "Pinned", listOf("pinned", "project_note", "go_packaging_astral", "go_products_astral", "go_projects_gggp")),
        TileDef('R', "Remind", listOf("remind", "reply")),
        TileDef('S', "Summary", listOf("summarize", "spanish", "snippets", "selection")),
        TileDef('T', "Transl.", listOf("translate_copied", "telegram", "templates", "go_today_gggp")), // T also = Templates
        TileDef('U', "Undo", listOf("undo", "redo")),
        TileDef('V', "Voice", listOf("voice_note")),
        TileDef('W', "Write", listOf("email", "continue")),
        TileDef('Y', "Yoga", listOf("yoga", "nest")),
    )
    private val DEFAULT_BY_LETTER = DEFAULTS.associateBy { it.letter }
    fun defaultFor(letter: Char): TileDef? = DEFAULT_BY_LETTER[letter.uppercaseChar()]

    // ================================================================================================================
    // config: the user's changes are stored as ONE short string of overrides, "S=summarize,snippets;K=;B=ask"
    // (a letter listed with nothing = hidden tile). Anything not listed keeps its default. "" = reset.
    // ================================================================================================================

    fun parse(raw: String?): Map<Char, List<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<Char, List<String>>()
        for (part in raw.split(';')) {
            val eq = part.indexOf('=')
            if (eq != 1) continue
            val letter = part[0].uppercaseChar()
            if (letter !in LETTERS) continue
            val ids = part.substring(eq + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() && BY_ID.containsKey(it) }.distinct().take(MAX_ITEMS)
            out[letter] = ids
        }
        return out
    }

    fun serialize(ov: Map<Char, List<String>>): String =
        ov.entries.sortedBy { LETTERS.indexOf(it.key) }.joinToString(";") { it.key + "=" + it.value.joinToString(",") }

    /** Item ids on [letter] after the user's overrides. Empty = nothing there (dim spare tile or a hidden tile). */
    fun idsFor(raw: String?, letter: Char): List<String> {
        val l = letter.uppercaseChar()
        parse(raw)[l]?.let { return it }
        return DEFAULT_BY_LETTER[l]?.items ?: emptyList()
    }

    fun itemsFor(raw: String?, letter: Char): List<CmdItem> = idsFor(raw, letter).mapNotNull { BY_ID[it] }

    /** The whole map, every letter present (empty list = dim tile). */
    fun resolve(raw: String?): Map<Char, List<CmdItem>> = LETTERS.associateWith { itemsFor(raw, it) }

    fun isActive(raw: String?, letter: Char) = itemsFor(raw, letter).isNotEmpty()

    /** One line of the cheat sheet: a letter and the names of the items on it. */
    data class CheatRow(val letter: Char, val labels: List<String>)

    /**
     * The cheat sheet, A to Z, only letters that have items. [query] filters (case-insensitive): a single character matches that
     * letter, longer text matches any item name or the tile name. Blank = everything.
     */
    fun cheatRows(raw: String?, s: CmdState, query: String): List<CheatRow> {
        val q = query.trim().lowercase()
        return LETTERS.sorted().mapNotNull { letter ->
            val items = itemsFor(raw, letter)
            if (items.isEmpty()) return@mapNotNull null
            val labels = items.map { labelFor(it, s).substringBefore(":") }
            val hit = q.isEmpty() ||
                (q.length == 1 && letter.lowercaseChar() == q[0]) ||
                (q.length > 1 && (labels.any { it.lowercase().contains(q) } || tileLabel(raw, letter).lowercase().contains(q) ||
                    items.any { it.hint.lowercase().contains(q) }))
            if (hit) CheatRow(letter, labels) else null
        }
    }

    fun isChanged(raw: String?, letter: Char) = parse(raw).containsKey(letter.uppercaseChar())

    /** Tile label: the default name while the tile still holds its default items, else the first item's short name. */
    fun tileLabel(raw: String?, letter: Char): String {
        val items = itemsFor(raw, letter)
        if (items.isEmpty()) return ""
        val def = DEFAULT_BY_LETTER[letter.uppercaseChar()]
        return if (def != null && !isChanged(raw, letter)) def.label else short(items.first())
    }

    /** Stores [ids] for [letter] (an override equal to the default is dropped, so reset-by-hand really resets). */
    fun setTile(raw: String?, letter: Char, ids: List<String>): String {
        val l = letter.uppercaseChar()
        if (l !in LETTERS) return raw.orEmpty()
        val clean = ids.filter { BY_ID.containsKey(it) }.distinct().take(MAX_ITEMS)
        val ov = LinkedHashMap(parse(raw))
        val def = DEFAULT_BY_LETTER[l]?.items ?: emptyList()
        if (clean == def) ov.remove(l) else ov[l] = clean
        return serialize(ov)
    }

    fun hideTile(raw: String?, letter: Char) = setTile(raw, letter, emptyList())
    fun removeItem(raw: String?, letter: Char, id: String) = setTile(raw, letter, idsFor(raw, letter) - id)
    fun addItem(raw: String?, letter: Char, id: String): String {
        val cur = idsFor(raw, letter)
        return if (id in cur || cur.size >= MAX_ITEMS) raw.orEmpty() else setTile(raw, letter, cur + id)
    }
    /** Replaces the item at [index] with [newId] (the picker for "change this item"). */
    fun replaceItem(raw: String?, letter: Char, index: Int, newId: String): String {
        val cur = idsFor(raw, letter).toMutableList()
        if (index !in cur.indices) return raw.orEmpty()
        cur[index] = newId
        return setTile(raw, letter, cur.distinct())
    }
    fun moveToFront(raw: String?, letter: Char, id: String): String {
        val cur = idsFor(raw, letter)
        return if (id !in cur) raw.orEmpty() else setTile(raw, letter, listOf(id) + (cur - id))
    }
    fun reset(): String = ""

    // ================================================================================================================
    // labels, gating
    // ================================================================================================================

    fun labelFor(i: CmdItem, s: CmdState): String = when (i.act) {
        Act.CLEAN -> "Clean dictation: " + if (s.clean) "ON" else "OFF"
        Act.HINGLISH -> "Hinglish typing: " + if (s.hinglish) "ON" else "OFF"
        Act.SPANISH -> "Spanish chat mode: " + if (s.spanish) "ON" else "OFF"
        Act.KILL -> "Offline mode: " + if (s.offline) "ON" else "OFF"
        Act.NUMBER_ROW -> ThothNumberRow.commandLabel(s.numberRow)
        Act.APP_JUMP -> ThothApps.jumpTarget(s.jumpRaw, i.id)?.label ?: i.label + " (empty)" // the place name once something was opened
        else -> i.label
    }

    fun hintFor(i: CmdItem, s: CmdState): String = when (i.act) {
        Act.KILL -> if (s.offline) "Release to turn it OFF (network back on)" else "Release to turn it ON (cuts the network)"
        else -> i.hint
    }

    /** Tile label with state (the Kill tile shows ON when offline). */
    fun tileLabelWithState(raw: String?, letter: Char, s: CmdState): String {
        val base = tileLabel(raw, letter)
        return if (itemsFor(raw, letter).firstOrNull()?.act == Act.KILL && !isChanged(raw, letter)) (if (s.offline) "Kill ON" else "Kill") else base
    }

    fun itemUsable(i: CmdItem, offline: Boolean) = !(i.network && offline)

    /** A tile is greyed when it has items but none of them can run (network-only tile while offline). */
    fun tileUsable(items: List<CmdItem>, offline: Boolean) = items.isEmpty() || items.any { itemUsable(it, offline) }

    /** [switchOn] = the Command layer switch; [fieldBlocked] = password / e-mail field or banking-payment app. */
    fun gate(switchOn: Boolean, fieldBlocked: Boolean): ThothHold.Gate = ThothHold.gate(switchOn, fieldBlocked)

    const val OFFLINE_NOTE = "Offline mode is on"

    // ================================================================================================================
    // geometry (pure so it can be tested)
    // ================================================================================================================

    /** Tile boxes in QWERTY positions inside [area]; the bottom [bandH] is kept for the status line. Row 2 is inset half a tile, row 3 one and a half. */
    fun grid(area: HoldBox, bandH: Float): Map<Char, HoldBox> {
        val tileW = (area.r - area.l) / 10f
        val tileH = (area.b - area.t - bandH) / 3f
        val out = LinkedHashMap<Char, HoldBox>()
        ROWS.forEachIndexed { r, row ->
            val inset = when (r) { 0 -> 0f; 1 -> 0.5f; else -> 1.5f }
            row.forEachIndexed { c, ch ->
                val l = area.l + (inset + c) * tileW
                out[ch] = HoldBox(l, area.t + r * tileH, l + tileW, area.t + (r + 1) * tileH)
            }
        }
        return out
    }

    /** Where a tile's menu goes. [up] = the list grows upward from the tile (first item nearest it), else downward. */
    data class MenuPlacement(val box: HoldBox, val items: List<HoldBox>, val up: Boolean, val toRight: Boolean)

    /**
     * Menu next to a tile, toward the screen centre and away from the thumb: it sits directly above the tile (first item at the
     * bottom, touching the tile) and flips below only when there is no room above. Horizontally it extends toward the centre
     * (centred on the tile near the middle). Never covers the tile itself, so it is never under the finger. The first item box
     * reaches across the small [gap] so the slide from the tile has no dead strip.
     */
    fun placeMenu(tile: HoldBox, n: Int, w: Float, itemH: Float, gap: Float, screenW: Float, screenTop: Float, margin: Float): MenuPlacement {
        val tw = tile.r - tile.l
        val cx = (tile.l + tile.r) / 2f
        val centre = screenW / 2f
        val width = minOf(w, screenW - 2 * margin)
        val toRight: Boolean
        var l: Float
        if (kotlin.math.abs(cx - centre) <= tw * 1.6f) { l = cx - width / 2f; toRight = cx <= centre }
        else if (cx < centre) { l = tile.l; toRight = true }
        else { l = tile.r - width; toRight = false }
        l = l.coerceIn(margin, maxOf(margin, screenW - margin - width))
        val total = n * itemH
        val upTop = tile.t - gap - total
        val up = upTop >= screenTop + margin
        val items = ArrayList<HoldBox>(n)
        val top: Float
        if (up) {
            top = upTop
            for (i in 0 until n) {
                val b = top + total - (i + 1) * itemH
                items.add(HoldBox(l, b, l + width, if (i == 0) tile.t else b + itemH)) // first item reaches the tile
            }
        } else {
            top = tile.b + gap
            for (i in 0 until n) {
                val t = top + i * itemH
                items.add(HoldBox(l, if (i == 0) tile.b else t, l + width, t + itemH))
            }
        }
        return MenuPlacement(HoldBox(l, top, l + width, top + total), items, up, toRight)
    }
}

/**
 * The Command layer gesture as a pure state machine; the glue feeds it touch coordinates and draws what it says.
 *
 * - HOLD: the layer was just opened under the finger that is still on the Tools key. Moves open menus, release runs an item.
 *   A release without ever sliding (finger stayed on the Tools key, no menu) leaves the layer OPEN for tap-then-tap use.
 *   A release after sliding that is not on an item (on the tile, empty space, or back on the Tools key) CLOSES the layer: cancel.
 * - OPEN: finger up, layer stays. A new touch can tap a tile (menu opens, tap again closes it), tap an item (runs it), press-slide-release
 *   like the hold, or tap empty space (closes the layer).
 * - Moving never closes anything: only a release does. Another tile only takes over the menu when the finger is well inside it
 *   ([tilePad]), so a diagonal slide toward the menu does not flip it. Item boxes are widened by [itemTol] sideways.
 */
class CommandMachine(
    private val tiles: Map<Char, HoldBox>,          // ACTIVE tiles only
    private val inert: List<HoldBox>,                 // dim tiles: touching them does nothing
    private val menuOf: (Char) -> List<HoldBox>,      // item boxes of a tile's menu (first = nearest the tile)
    private val slopPx: Float, private val tilePad: Float, private val itemTol: Float,
) {
    enum class Phase { CLOSED, HOLD, OPEN }

    sealed interface Out {
        data object None : Out
        data object Changed : Out                      // highlight or menu changed: redraw (and tick)
        data class Run(val tile: Char, val index: Int) : Out
        data object Close : Out                        // cancel: close the layer
        data object Stay : Out                         // finger lifted, layer stays open
    }

    var phase = Phase.CLOSED; private set
    var openTile: Char? = null; private set
    var hoverItem: Int? = null; private set
    var items: List<HoldBox> = emptyList(); private set

    private var touching = false
    private var downX = 0f; private var downY = 0f
    private var slid = false
    private var startTile: Char? = null
    private var startInert = false
    private var openedBefore: Char? = null

    fun openLayer(x: Float, y: Float) {
        phase = Phase.HOLD; touching = true; downX = x; downY = y; slid = false
        openTile = null; hoverItem = null; items = emptyList(); startTile = null; startInert = false
    }

    private fun tileAt(x: Float, y: Float, strict: Boolean): Char? {
        for ((c, b) in tiles) {
            val box = if (strict) HoldBox(b.l + tilePad, b.t + tilePad, b.r - tilePad, b.b - tilePad) else b
            if (box.contains(x, y)) return c
        }
        return null
    }

    private fun itemAt(x: Float, y: Float): Int? =
        items.indexOfFirst { HoldBox(it.l - itemTol, it.t, it.r + itemTol, it.b).contains(x, y) }.takeIf { it >= 0 }

    private fun update(x: Float, y: Float): Boolean {
        val pt = openTile; val pi = hoverItem
        val ih = if (openTile != null) itemAt(x, y) else null
        if (ih != null) hoverItem = ih
        else {
            hoverItem = null
            val t = tileAt(x, y, strict = openTile != null)
            if (t != null && t != openTile) { openTile = t; items = menuOf(t); slid = true }
        }
        return pt != openTile || pi != hoverItem
    }

    fun down(x: Float, y: Float): Out {
        if (phase != Phase.OPEN) return Out.None
        touching = true; downX = x; downY = y; slid = false
        openedBefore = openTile
        startTile = tileAt(x, y, false)
        startInert = inert.any { it.contains(x, y) }
        return if (update(x, y)) Out.Changed else Out.None
    }

    fun move(x: Float, y: Float): Out {
        if (!touching) return Out.None
        val dx = x - downX; val dy = y - downY
        if (dx * dx + dy * dy > slopPx * slopPx) slid = true
        return if (update(x, y)) Out.Changed else Out.None
    }

    fun up(x: Float, y: Float): Out {
        if (!touching) return Out.None
        touching = false
        update(x, y)
        val hi = hoverItem; val ot = openTile
        if (hi != null && ot != null) { phase = Phase.CLOSED; return Out.Run(ot, hi) }
        return when (phase) {
            Phase.HOLD -> if (!slid && ot == null) { phase = Phase.OPEN; Out.Stay } else { phase = Phase.CLOSED; Out.Close }
            Phase.OPEN -> when {
                startInert -> Out.Stay
                startTile != null -> {
                    if (!slid && openedBefore == startTile && ot == startTile) { openTile = null; items = emptyList(); hoverItem = null; Out.Changed }
                    else Out.Stay
                }
                else -> { phase = Phase.CLOSED; Out.Close }
            }
            Phase.CLOSED -> Out.None
        }
    }

    /** The touch was taken away (ACTION_CANCEL): a hold in progress closes, an open layer stays. */
    fun cancelTouch(): Out {
        touching = false; hoverItem = null
        return if (phase == Phase.HOLD) { phase = Phase.CLOSED; Out.Close } else Out.None
    }

    /** Back, a second Tools tap, tap outside the layer. */
    fun close(): Out { phase = Phase.CLOSED; touching = false; openTile = null; hoverItem = null; items = emptyList(); return Out.Close }
}
