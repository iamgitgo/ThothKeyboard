// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.net.URLEncoder
import java.util.Calendar

/**
 * Idea capture v2 (11-30): ideas live INSIDE Obsidian. Pure logic of the obsidian:// "new note" link; no Android classes,
 * so it is unit-tested (ThothObsidianIdeaTest).
 *
 * The phone never writes into the vault itself: it only asks Obsidian (package md.obsidian) to create a NEW note in
 * `MainSync/_New Notes Inbox/` named `Idea YYYY-MM-DD HHMM` (local time). No frontmatter, no template, no AI text: the
 * body is Amit's own words (MainSync contract; Organizer properties are added later by the Mac job).
 *
 * Text handling: short text travels inside the link (`&content=`); text over [CLIPBOARD_OVER] characters goes through the
 * system clipboard and the link says `&clipboard` instead. The previous clipboard content is NOT restored (said so in the docs).
 */
object ThothObsidianIdea {
    const val VAULT = "MainSync"
    const val FOLDER = "_New Notes Inbox"
    const val PACKAGE = "md.obsidian"
    /** Over this many characters the text goes through the clipboard (a very long link is fragile). */
    const val CLIPBOARD_OVER = 1500
    /** Hard cap, same as the old capture screen. */
    const val MAX_CHARS = ThothIdea.MAX_CHARS

    /** How the text reaches the note. */
    enum class Via { NONE, LINK, CLIPBOARD }

    /** The finished plan: [uri] to open, and [clipboardText] to put on the clipboard first (only for [Via.CLIPBOARD]). */
    data class Plan(val uri: String, val name: String, val via: Via, val clipboardText: String?)

    /** `Idea 2026-11-30 0937`. Month is 1-based here. */
    fun minuteName(y: Int, month: Int, day: Int, hour: Int, minute: Int): String =
        "Idea %04d-%02d-%02d %02d%02d".format(y, month, day, hour, minute)

    fun minuteName(c: Calendar): String =
        minuteName(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))

    /**
     * Collision rule: the plain minute name is used unless this app already used that name (it cannot read the vault, so it
     * remembers the names it asked for); then seconds are added (`Idea 2026-11-30 0937 42`), and if even that was used a
     * counter (`... 42 2`). [used] = names this app handed out recently.
     */
    fun uniqueName(c: Calendar, used: Collection<String>): String {
        val base = minuteName(c)
        if (base !in used) return base
        val withSec = "$base %02d".format(c.get(Calendar.SECOND))
        if (withSec !in used) return withSec
        var n = 2
        while ("$withSec $n" in used) n++
        return "$withSec $n"
    }

    /** Percent-encoding for a URI query value: UTF-8, space = %20 (never +), newline = %0A, only A-Z a-z 0-9 - _ . ~ stay plain. */
    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    /** The `file=` value: folder + name, slash encoded (%2F) as Obsidian's own docs show. */
    fun filePath(name: String) = "$FOLDER/$name"

    /** Text that may go into a note: NUL removed, trailing blanks trimmed, null when nothing is left. CRLF becomes LF. */
    fun clean(text: String?): String? {
        val t = text?.replace("\u0000", "")?.replace("\r\n", "\n")?.replace('\r', '\n')?.trimEnd()
        return t?.takeIf { it.isNotBlank() }
    }

    /** Text longer than the cap is cut (never silently dropped: a long text still makes a note). */
    fun cap(text: String): String = if (text.length > MAX_CHARS) text.substring(0, MAX_CHARS) else text

    fun via(text: String?): Via = when {
        text == null -> Via.NONE
        text.length > CLIPBOARD_OVER -> Via.CLIPBOARD
        else -> Via.LINK
    }

    /** Builds the link (and the clipboard text for long input). [rawText] null/blank = a new EMPTY note. */
    fun plan(c: Calendar, rawText: String?, used: Collection<String> = emptyList()): Plan {
        val text = clean(rawText)?.let { cap(it) }
        val name = uniqueName(c, used)
        val head = "obsidian://new?vault=${enc(VAULT)}&file=${enc(filePath(name))}"
        return when (via(text)) {
            Via.NONE -> Plan(head, name, Via.NONE, null)
            Via.LINK -> Plan("$head&content=${enc(text!!)}", name, Via.LINK, null)
            Via.CLIPBOARD -> Plan("$head&clipboard", name, Via.CLIPBOARD, text)
        }
    }

    /** Remembers the last few names handed out (newest last), so a second idea in the same minute gets seconds. Pure helper for the prefs string. */
    fun rememberName(stored: String?, name: String, keep: Int = 8): String =
        (stored.orEmpty().split('\n').filter { it.isNotBlank() } + name).takeLast(keep).joinToString("\n")

    fun recentNames(stored: String?): List<String> = stored.orEmpty().split('\n').filter { it.isNotBlank() }
}
