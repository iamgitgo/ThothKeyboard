// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth "My apps" (M1): send the selected (else copied) text to one of Amit's own apps. Pure logic, no Android classes
 * (JVM tests in ThothMyAppsTest). The Android side (sheet, confirm row, launching) is in HermesController / ThothAppsGlue.
 *
 * Rules: the text is read only when the My apps chip is tapped; nothing is ever sent before the confirm tap; every
 * destination is one of Amit's own apps on his own Mac / tailnet; nothing is logged or stored here.
 *
 *  - Astral      opens Astral's share target (GET /capture?title=&text=&url=) in the Astral WebAPK. Pre-fills the Add form;
 *                Amit taps Save in Astral himself.
 *  - Idea        the existing Obsidian new-idea path (text goes in).
 *  - Mauj diary  the existing diary queue, kind "note" (same route the diary chips use).
 *  - Chitragupt  GET /share?url= in the Chitragupt WebAPK. Only offered when the text contains a link.
 *  - GGGP task   POST /v1/apps/send {app:gggp} on the Mac API -> one task note in GGGP's keyboard inbox.
 *  - Lead        POST /v1/apps/send {app:lead} on the Mac API -> one creator-lead note in LAJIIIWIBE (name / handle / note).
 */
object ThothMyApps {
    enum class Dest(val id: String, val label: String) {
        ASTRAL("astral", "Astral"),
        IDEA("idea", "Idea"),
        DIARY("diary", "Mauj diary"),
        CHITRAGUPT("chitragupt", "Chitragupt"),
        GGGP("gggp", "GGGP task"),
        LEAD("lead", "LAJIIIWIBE lead"),
    }

    const val MAX_TEXT = 4000
    const val PREVIEW_CHARS = 40
    const val MAX_TITLE = 60
    const val MAX_ASTRAL_TEXT = 1800 // keeps the share URL short enough for a WebAPK intent
    const val MAX_DIARY = 300

    /** The text to send: the selection, else the copied text; blank = nothing. */
    fun pick(selection: String?, clipboard: String?): String? =
        (selection?.takeIf { it.isNotBlank() } ?: clipboard?.takeIf { it.isNotBlank() })?.trim()?.take(MAX_TEXT)

    private val URL_RE = Regex("https?://[^\\s<>\"')\\]]+", RegexOption.IGNORE_CASE)

    /** The first web link in [text] (trailing punctuation dropped), or null. */
    fun firstUrl(text: String): String? = URL_RE.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?')?.takeIf { it.length > 8 }

    /** The places the sheet lists, in order. Chitragupt only when there is a link. */
    fun available(text: String): List<Dest> = Dest.entries.filter { it != Dest.CHITRAGUPT || firstUrl(text) != null }

    private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** First 40 characters on one line, "…" when cut. */
    fun preview(text: String): String { val t = oneLine(text); return if (t.length > PREVIEW_CHARS) t.take(PREVIEW_CHARS).trimEnd() + "\u2026" else t }

    fun sheetTitle(text: String): String = "Send \"${preview(text)}\" to\u2026"

    /** Confirm row: (button title, line under it). The line says exactly what happens; the button runs it. */
    fun confirm(d: Dest): Pair<String, String> = when (d) {
        Dest.ASTRAL -> "Send to Astral" to "Opens Astral's Add form with this text filled in. You tap Save there. Tap Send to Astral to confirm."
        Dest.IDEA -> "Send to Idea" to "Opens a new idea note in Obsidian with this text. Tap Send to Idea to confirm."
        Dest.DIARY -> "Send to diary" to "Adds this text to today's Mauj diary as a note. Tap Send to diary to confirm."
        Dest.CHITRAGUPT -> "Send to Chitragupt" to "Opens Chitragupt and saves this link to its Ideas inbox. Tap Send to Chitragupt to confirm."
        Dest.GGGP -> "Send to GGGP" to "Adds this text as one task in the GGGP inbox on your Mac. Tap Send to GGGP to confirm."
        Dest.LEAD -> "Send as lead" to "Adds one creator lead (name, handle, note) in LAJIIIWIBE. It is only a note, not a creator. Tap Send as lead to confirm."
    }

    // ---------------- Astral / Chitragupt launch URLs ----------------

    private fun enc(s: String) = ThothApps.encode(s)

    /** Astral share target: /capture?title=&text=&url= (title = first line, text = the rest of the selection, url = first link). */
    fun astralUrl(text: String): String {
        val firstLine = oneLine(text.lineSequence().firstOrNull { it.isNotBlank() } ?: text).take(MAX_TITLE)
        val body = text.trim().take(MAX_ASTRAL_TEXT)
        val sb = StringBuilder(ThothApps.ASTRAL_URL).append("capture?title=").append(enc(firstLine)).append("&text=").append(enc(body))
        firstUrl(text)?.let { sb.append("&url=").append(enc(it)) }
        return sb.toString()
    }

    /** Chitragupt share target: GET /share?url=. Null when the text has no link. */
    fun chitraguptUrl(text: String): String? = firstUrl(text)?.let { "${ThothApps.HOST}:8445/share?url=${enc(it)}" }

    // ---------------- Lead (name / handle / note) ----------------

    data class Lead(val name: String, val handle: String?, val note: String?)

    private val HANDLE_RE = Regex("@([A-Za-z0-9._]{2,40})")

    /** Name = the first line without links and @handle; handle = the first @handle; note = the whole text when it says more than the name. */
    fun lead(text: String): Lead? {
        val handle = HANDLE_RE.find(text)?.groupValues?.get(1)
        val line = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        var name = oneLine(line.replace(URL_RE, " ").replace(HANDLE_RE, " ")).trim(' ', '-', '\u2013', '\u2014', ',', ':').take(80)
        if (name.length < 2) name = handle.orEmpty()
        if (name.length < 2) return null
        val whole = oneLine(text).take(500)
        return Lead(name, handle, whole.takeIf { it != name })
    }

    /** JSON body for POST /v1/apps/send (built by hand: no org.json in the pure tests). */
    fun gggpBody(text: String): String = "{\"app\":\"gggp\",\"text\":${jsonStr(text.take(MAX_TEXT))}}"

    fun leadBody(l: Lead): String = buildString {
        append("{\"app\":\"lead\",\"name\":").append(jsonStr(l.name))
        l.handle?.let { append(",\"handle\":").append(jsonStr(it)) }
        l.note?.let { append(",\"note\":").append(jsonStr(it)) }
        append('}')
    }

    fun jsonStr(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    /** Diary note text: one line, no pipe, capped. */
    fun diaryText(text: String): String = ThothDiaryLogic.cleanField(text, MAX_DIARY)

    /** The toast after a successful Mac-API send. */
    fun doneMessage(d: Dest): String = when (d) {
        Dest.GGGP -> "Added to the GGGP inbox"
        Dest.LEAD -> "Saved as a LAJIIIWIBE lead"
        Dest.DIARY -> "Added to the Mauj diary"
        else -> "Sent"
    }
}
