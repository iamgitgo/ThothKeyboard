// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth hold-menus (11-29). Pure logic, no Android classes (JVM tests in ThothHoldTest).
 *
 * Rule: TAP does the one main thing; HOLD opens a small popup menu above the key; releasing over an item selects it.
 * Space, bottom mic, AI, the top-strip slot (Clipboard) and Snippets have a menu. Emoji and ?123 have none.
 */
enum class HoldKey(val id: String, val title: String, val help: String) {
    SPACE("space", "Space bar", "Hold: English / Hinglish, Spanish chat mode, Chinese supplier mode. A quick hold and release still toggles English <-> Hinglish."),
    MIC("mic", "Mic key", "Hold (a bit longer than other keys): Voice note, Photo to text, Clean dictation on or off. Tap still dictates."),
    AI("ai", "AI key", "Hold: Ask AI, Summarize, Explain. Tap still opens the AI row."),
    CLIPBOARD("clipboard", "Clipboard key (top strip slot)", "Hold: Send to Mac (clipboard or selected text). Only when the slot is set to Clipboard."),
    SNIPPETS("snippets", "Snippets key", "Hold: Snippet folders, Save as snippet, Shortcuts list, Templates."),
    NUMBER_ROW("numrow", "?123 key (number row)", "Hold ?123 without sliding: Number row ON or OFF, or Height (key height bar), release over it to choose. Tap still opens the symbols page; press, slide to a symbol and release still types it."),
    IDEA("idea", "Idea bulb (top strip)", "Hold: Idea Bar (lists, park, promote), Save field text as idea. Tap still opens a new idea note in Obsidian, exactly as before. The Idea Bar never opens while the phone is locked."),
    DIARY("diary", "Diary icon (top strip)", "Hold: Took my meds (this slot's meds, after a confirm tap), Same as last meal, Feeling, Open Diary (Mauj). Tap opens the chip row. Nothing opens while the phone is locked.");
}

/** One entry of a hold menu. [network] items are greyed while the privacy kill switch is on. */
data class HoldItem(val id: String, val label: String, val network: Boolean = false)

/** Axis-aligned box in one shared coordinate space (screen pixels in the glue, anything in tests). */
data class HoldBox(val l: Float, val t: Float, val r: Float, val b: Float) {
    fun contains(x: Float, y: Float) = x >= l && x < r && y >= t && y < b
}

object ThothHold {
    // ---- item ids ----
    const val LANG_EN = "lang_en"
    const val LANG_HI = "lang_hi"
    const val SPANISH = "spanish"
    const val CHINESE = "chinese"
    const val VOICE_NOTE = "voice_note"
    const val PHOTO_TEXT = "photo_text"
    const val CLEAN_TOGGLE = "clean_toggle"
    const val ASK = "ask"
    const val SUMMARIZE = "summarize"
    const val EXPLAIN = "explain"
    const val SEND_MAC = "send_mac"
    const val SNIP_FOLDERS = "snip_folders"
    const val SNIP_SAVE = "snip_save"
    const val SHORTCUTS = "shortcuts_list"
    const val TEMPLATES = "templates"
    const val NUMBER_ROW = "number_row"
    const val HEIGHT = "height" // 12-16: opens the key-height bar (- % +)
    const val IDEA_BAR = "idea_bar"
    const val IDEA_FIELD = "idea_field"
    const val DIARY_MEDS = "diary_meds"
    const val DIARY_SAME = "diary_same"
    const val DIARY_FEELING = "diary_feeling"
    const val DIARY_OPEN = "diary_open"

    /** Static items per key (labels without state). Order = top-to-bottom as the user reads it. */
    fun items(key: HoldKey): List<HoldItem> = when (key) {
        HoldKey.SPACE -> listOf(
            HoldItem(LANG_EN, "English"), HoldItem(LANG_HI, "Hinglish"),
            HoldItem(SPANISH, "Spanish chat mode"), HoldItem(CHINESE, "Chinese supplier mode"))
        HoldKey.MIC -> listOf(
            HoldItem(VOICE_NOTE, "Voice note", network = true), HoldItem(PHOTO_TEXT, "Photo to text", network = true),
            HoldItem(CLEAN_TOGGLE, "Clean dictation"))
        HoldKey.AI -> listOf(
            HoldItem(ASK, "Ask AI", network = true), HoldItem(SUMMARIZE, "Summarize", network = true), HoldItem(EXPLAIN, "Explain", network = true))
        HoldKey.CLIPBOARD -> listOf(HoldItem(SEND_MAC, "Send to Mac", network = true))
        HoldKey.SNIPPETS -> listOf(
            HoldItem(SNIP_FOLDERS, "Snippet folders"), HoldItem(SNIP_SAVE, "Save as snippet"), HoldItem(SHORTCUTS, "Shortcuts list"), HoldItem(TEMPLATES, "Templates"))
        HoldKey.NUMBER_ROW -> listOf(HoldItem(NUMBER_ROW, "Number row"), HoldItem(HEIGHT, "Height"))
        // Idea Bar is the FIRST item (Amit 11-30); a tap on the bulb stays "new idea note in Obsidian". The old bulb long press (field text as idea) is the second item.
        HoldKey.IDEA -> listOf(HoldItem(IDEA_BAR, "Idea Bar", network = true), HoldItem(IDEA_FIELD, "Save field text as idea"))
        // Diary D3 (spec 1A): logging is local (sealed queue), so none of these is a network item; Open Diary only starts the browser.
        HoldKey.DIARY -> listOf(HoldItem(DIARY_MEDS, "Took my meds"), HoldItem(DIARY_SAME, "Same as last meal"), HoldItem(DIARY_FEELING, "Feeling"), HoldItem(DIARY_OPEN, "Open Diary (Mauj)"))
    }

    /** The bulb's menu while the phone is locked: the Idea Bar is not offered at all (capture stays). Other keys keep their menus. */
    fun itemsWhenLocked(key: HoldKey, items: List<HoldItem>, locked: Boolean): List<HoldItem> =
        if (key == HoldKey.IDEA && locked) items.filter { it.id != IDEA_BAR } else items

    /** State shown in the labels: current language, per-app modes, clean dictation. */
    data class LabelState(val hinglish: Boolean = false, val spanish: Boolean = false, val chinese: Boolean = false, val clean: Boolean = false, val numberRow: Boolean = false)

    /** Menu items with state in the label (a check mark = current / on). */
    fun labelled(key: HoldKey, s: LabelState): List<HoldItem> = items(key).map { it.copy(label = labelFor(it, s)) }

    fun labelFor(item: HoldItem, s: LabelState): String = when (item.id) {
        LANG_EN -> (if (!s.hinglish) "\u2713 " else "") + "English"
        LANG_HI -> (if (s.hinglish) "\u2713 " else "") + "Hinglish"
        SPANISH -> "Spanish chat mode: " + if (s.spanish) "ON" else "OFF"
        CHINESE -> "Chinese supplier mode: " + if (s.chinese) "ON" else "OFF"
        CLEAN_TOGGLE -> "Clean dictation: " + if (s.clean) "ON" else "OFF"
        NUMBER_ROW -> ThothNumberRow.holdLabel(s.numberRow)
        else -> item.label
    }

    // ---- timing ----
    private const val DEFAULT_X10 = 10
    private const val SPACE_X10 = 15 // same as the stock space-bar long press (1.5 x)
    private const val MIC_X10 = 22   // mic only: clearly longer, so a resting thumb does not open the menu

    /** Hold time in ms for [key] given the base long-press time of the keyboard. */
    fun holdMs(key: HoldKey, baseMs: Long): Long = baseMs * when (key) {
        HoldKey.MIC -> MIC_X10
        HoldKey.SPACE, HoldKey.NUMBER_ROW -> SPACE_X10 // ?123: same 1.5x as the stock numpad long press, so a quick tap or slide never reaches it
        else -> DEFAULT_X10
    } / 10

    // ---- switches (Settings > Hold actions) ----
    fun prefKey(key: HoldKey) = "hold_" + key.id

    /** Default is ON for every hold. [read] returns the stored value or null. */
    fun isOn(read: (String) -> Boolean?, key: HoldKey): Boolean = read(prefKey(key)) ?: true

    fun setOn(write: (String, Boolean) -> Unit, key: HoldKey, on: Boolean) = write(prefKey(key), on)

    // ---- corner hint dots: Amit 11-29, OFF by default (they would take over the keyboard); the setting keeps the code path alive ----
    const val DOTS_PREF = "hold_dots"
    fun dotsOn(read: (String) -> Boolean?): Boolean = read(DOTS_PREF) ?: false

    // ---- gating ----
    enum class Gate { OPEN, SWITCH_OFF, BLOCKED_FIELD }

    /** [fieldBlocked] = password / e-mail field or banking-payment app (HermesController.isBlocked). */
    fun gate(switchOn: Boolean, fieldBlocked: Boolean): Gate = when {
        !switchOn -> Gate.SWITCH_OFF
        fieldBlocked -> Gate.BLOCKED_FIELD
        else -> Gate.OPEN
    }

    /** The ?123 number-row hold is a layout setting, not a feature that reads text: only its own switch gates it, never the field. */
    fun gateFor(key: HoldKey, switchOn: Boolean, fieldBlocked: Boolean): Gate =
        if (key == HoldKey.NUMBER_ROW) gate(switchOn, false) else gate(switchOn, fieldBlocked)

    /** A network item can not be chosen while the privacy kill switch is on. */
    fun itemUsable(item: HoldItem, offline: Boolean) = !(item.network && offline)

    /** What to do with the space bar when the menu does not open (switch off, blocked field): the old instant toggle. */
    fun spaceFallsBackToToggle(g: Gate) = g != Gate.OPEN

    // ---- ?123 chip row ----
    /** Stamp chips at the top of the symbols page. Only entry points: the features already exist in Tools. */
    const val NUMBER_ROW_CHIP = "Number row" // the chip shows the state ("Number row: ON"), see ThothNumberRow.chipLabel
    val SYMBOL_CHIPS = listOf("Date", "Time", "Date+time", NUMBER_ROW_CHIP, "Daily note", "Calculator", "Currency", "Unit converter")

    // ---- Save as snippet ----
    /** Short name for a new snippet: first words of [body], at most 24 chars, no '|' or line breaks. */
    fun snippetName(body: String): String {
        val flat = body.replace(Regex("[|\\s]+"), " ").trim()
        if (flat.isEmpty()) return "Snippet"
        val cut = if (flat.length <= 24) flat else flat.take(24).substringBeforeLast(' ', flat.take(24)).trim().ifEmpty { flat.take(24) }
        return cut
    }

    /**
     * Adds "name | body" to the snippet list text under `## folder` ([folder] empty = no folder: the line goes before the
     * first header). Creates the header when the folder is new. A name that already exists in that folder gets " 2", " 3"...
     * Newlines in [body] are stored as \n like the editor does. Returns the new list text.
     */
    fun appendSnippet(raw: String, folder: String, name: String, body: String): String {
        val lines = raw.lines().toMutableList()
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.size - 1)
        val existing = HermesSnippets.parse(raw).filter { it.folder == folder }.map { it.name }.toSet()
        var n = name.trim().ifEmpty { "Snippet" }
        var i = 2
        while (n in existing) { n = "${name.trim()} $i"; i++ }
        val line = n + " | " + body.trim().replace("\r", "").replace("\n", "\\n")
        if (folder.isEmpty()) {
            val firstHeader = lines.indexOfFirst { ThothSnippetText.folderOf(it) != null }
            if (firstHeader < 0) lines.add(line) else lines.add(firstHeader, line)
        } else {
            val header = lines.indexOfFirst { ThothSnippetText.folderOf(it) == folder }
            if (header < 0) { lines.add("## $folder"); lines.add(line) }
            else {
                var end = header + 1
                while (end < lines.size && ThothSnippetText.folderOf(lines[end]) == null) end++
                var at = end
                while (at > header + 1 && lines[at - 1].isBlank()) at--
                lines.add(at, line)
            }
        }
        return lines.joinToString("\n") + "\n"
    }
}

/**
 * The press-hold-release gesture as a pure state machine. The glue feeds it touch events and a timer callback and
 * draws the menu; the machine decides: tap, slide (not a hold), menu open, item chosen, quick release, cancel.
 *
 * - [holdMs]: time the finger must rest before the menu opens (the mic uses a longer one, see [ThothHold.holdMs]).
 * - [slopPx]: wobble allowed before a press becomes a slide / drag (space bar cursor slide must keep working).
 * - [quickDefault]: only the space bar: a hold released without moving fires the first action (English <-> Hinglish toggle).
 */
class HoldMachine(val holdMs: Long, val slopPx: Float, val quickDefault: Boolean) {
    enum class State { IDLE, PRESSED, SLIDING, MENU, DONE }

    sealed interface Out {
        data object None : Out
        data object Tap : Out          // released before the hold time without sliding: the normal key tap
        data object Slide : Out        // moved beyond the slop before the hold time: not a hold, the key's own slide takes over
        data object OpenMenu : Out
        data class Select(val index: Int) : Out
        data object Quick : Out        // space only: hold + release without moving
        data object Cancel : Out       // released outside the menu, or cancelled
    }

    var state = State.IDLE; private set
    private var downT = 0L
    private var downX = 0f
    private var downY = 0f
    private var menuMoved = false
    private var items: List<HoldBox> = emptyList()
    var hover: Int? = null; private set

    /** Boxes of the menu items, same coordinate space as the touch events. Set when the menu opens. */
    fun setItemBoxes(boxes: List<HoldBox>) { items = boxes }

    fun down(t: Long, x: Float, y: Float) { state = State.PRESSED; downT = t; downX = x; downY = y; menuMoved = false; hover = null }

    private fun beyondSlop(x: Float, y: Float): Boolean { val dx = x - downX; val dy = y - downY; return dx * dx + dy * dy > slopPx * slopPx }

    private fun hit(x: Float, y: Float): Int? = items.indexOfFirst { it.contains(x, y) }.takeIf { it >= 0 }

    fun move(t: Long, x: Float, y: Float): Out {
        when (state) {
            State.PRESSED -> if (beyondSlop(x, y)) { state = State.SLIDING; return Out.Slide }
            State.MENU -> { if (beyondSlop(x, y)) menuMoved = true; hover = hit(x, y) }
            else -> {}
        }
        return Out.None
    }

    /** The platform long-press timer fired at time [t]. */
    fun timer(t: Long): Out =
        if (state == State.PRESSED && t - downT >= holdMs) { state = State.MENU; Out.OpenMenu } else Out.None

    fun up(t: Long, x: Float, y: Float): Out {
        val s = state
        state = State.DONE
        return when (s) {
            State.PRESSED -> Out.Tap
            State.MENU -> {
                val h = hit(x, y)
                when {
                    h != null -> Out.Select(h)
                    quickDefault && !menuMoved -> Out.Quick
                    else -> Out.Cancel
                }
            }
            else -> Out.None
        }
    }

    fun cancel(): Out { val s = state; state = State.DONE; return if (s == State.MENU) Out.Cancel else Out.None }
}

/** Unit converter for the ?123 chip (no unit feature existed in Tools): "5 km to mi", "70 f to c". Pure, local, no network. */
object ThothUnits {
    private data class U(val group: String, val toBase: Double)

    private val UNITS: Map<String, U> = buildMap {
        fun add(group: String, f: Double, vararg names: String) = names.forEach { put(it, U(group, f)) }
        add("len", 1.0, "m", "meter", "meters", "metre", "metres")
        add("len", 1000.0, "km", "kilometer", "kilometers")
        add("len", 0.01, "cm")
        add("len", 0.001, "mm")
        add("len", 1609.344, "mi", "mile", "miles")
        add("len", 0.9144, "yd", "yard", "yards")
        add("len", 0.3048, "ft", "foot", "feet")
        add("len", 0.0254, "in", "inch", "inches")
        add("mass", 1.0, "kg", "kilo", "kilos")
        add("mass", 0.001, "g", "gram", "grams")
        add("mass", 0.45359237, "lb", "lbs", "pound", "pounds")
        add("mass", 0.028349523125, "oz", "ounce", "ounces")
        add("vol", 1.0, "l", "liter", "liters", "litre", "litres")
        add("vol", 0.001, "ml")
        add("vol", 3.785411784, "gal", "gallon", "gallons")
        add("vol", 0.2365882365, "cup", "cups")
        add("temp", 1.0, "c", "f", "k")
    }

    private val PATTERN = Regex("""(-?\d+(?:[.,]\d+)?)\s*([a-zA-Z]{1,12})\s+(?:to|in|into)\s+([a-zA-Z]{1,12})\s*$""")

    /** The conversion that ends [before] (text before the cursor): matched text + converted text, or null. */
    fun find(before: String): Pair<String, String>? {
        val m = PATTERN.find(before) ?: return null
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val from = m.groupValues[2].lowercase(); val to = m.groupValues[3].lowercase()
        val uf = UNITS[from] ?: return null; val ut = UNITS[to] ?: return null
        if (uf.group != ut.group) return null
        val out = if (uf.group == "temp") temp(n, from, to) else n * uf.toBase / ut.toBase
        val shown = String.format(java.util.Locale.US, "%.4f", out).trimEnd('0').trimEnd('.')
        return m.value to "$shown $to"
    }

    private fun temp(v: Double, from: String, to: String): Double {
        val c = when (from) { "f" -> (v - 32) * 5 / 9; "k" -> v - 273.15; else -> v }
        return when (to) { "f" -> c * 9 / 5 + 32; "k" -> c + 273.15; else -> c }
    }
}
