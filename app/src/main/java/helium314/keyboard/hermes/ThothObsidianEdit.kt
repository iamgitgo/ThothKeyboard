// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Idea System Phase 4: the Obsidian helper row's edit logic. PURE (no Android): every tap becomes one [ObsEdit] that the glue
 * ([ThothObsidian]) applies through the focused note's InputConnection. Nothing is read from or written to the vault by Thoth.
 *
 * An edit = delete [delBefore] chars before / [delAfter] chars after the selection, commit [left] (cursor after it), then
 * commit [right] (cursor stays BEFORE it). So "cursor inside" never needs an absolute position, which a WebView editor
 * does not always report.
 */
data class ObsEdit(
    val delBefore: Int,
    val delAfter: Int,
    val left: String,
    val right: String = "",
    /** The closer Obsidian may have auto-inserted after [left]; the glue checks [ThothObsidianEdit.needsCloser] before it commits [right]. */
    val autoCloser: String? = null,
    /** Instead of rewriting the line: swap [ObsPrefix.oldLen] chars that start [ObsPrefix.skip] chars after the line start (cursor kept). */
    val prefix: ObsPrefix? = null,
)

/** Targeted change at the start of the cursor's line; the rest of the line (hidden widgets included) is never touched. */
data class ObsPrefix(val skip: Int, val oldLen: Int, val new: String, val headLen: Int, val old: String = "")

/** What the glue read around the cursor: text before the selection, the selected text, text after the selection. */
data class ObsCtx(val before: String, val sel: String, val after: String, val window: Int = ThothObsidianEdit.WINDOW) {
    /** Start of the first line in [before]. */
    val ls: Int get() = before.lastIndexOf('\n') + 1
    /** End of the last line in [after] (index of its newline, or the whole text). */
    val le: Int get() = after.indexOf('\n').let { if (it < 0) after.length else it }
    val head: String get() = before.substring(ls)
    val tail: String get() = after.substring(0, le)
    /** The whole line(s) the selection touches. */
    val region: String get() = head + sel + tail
    /** The first line starts before the window and may be longer than we can see. */
    val beforeCut: Boolean get() = ls == 0 && before.length >= window
    val afterCut: Boolean get() = after.indexOf('\n') < 0 && after.length >= window
    val hasSel: Boolean get() = sel.isNotEmpty()
    /**
     * Live Preview hides markup (checkbox, link brackets, heading marks) and hands the keyboard U+FFFC for each hidden piece.
     * Text that holds one can not be rewritten faithfully (typing it back would put junk characters into the note), so
     * every edit that rewrites existing text refuses; edits that only INSERT at the cursor are always safe.
     */
    val hidden: Boolean get() = region.contains(ThothObsidianEdit.HIDDEN)
}

object ThothObsidianEdit {
    const val WINDOW = 1500
    /** What the editor shows the keyboard in place of markup that Live Preview hides. */
    const val HIDDEN = '\uFFFC'

    const val HIDDEN_MSG = "This line has hidden formatting (a checkbox, link or heading mark). Tap the checkbox itself to tick it, or switch the note to Source mode to edit it here."
    const val LIMIT_MSG = "Can't do that here (no line above or below, or the line is too long)"

    /** Why an op returned null for this context. */
    fun refusal(c: ObsCtx): String = if ((c.before.takeLast(400) + c.sel + c.after.take(400)).contains(HIDDEN)) HIDDEN_MSG else LIMIT_MSG
    const val PKG = "md.obsidian"
    const val INDENT = "\t"

    fun isObsidian(pkg: String?) = pkg == PKG

    // ------------------------------------------------------------------------------------------------ inline marks

    /**
     * Wraps the selection, or opens an empty pair with the cursor inside. Unwraps when the selection already carries the
     * marks, and steps OVER the closer when the cursor sits right before it (a second tap leaves the pair).
     */
    fun wrap(c: ObsCtx, open: String, close: String): ObsEdit? {
        if (c.hasSel) {
            if (c.sel.contains(HIDDEN)) return null // hidden marks in the selection would be typed back as junk
            val s = c.sel
            if (s.length >= open.length + close.length && s.startsWith(open) && s.endsWith(close))
                return ObsEdit(0, 0, s.substring(open.length, s.length - close.length)) // unwrap
            return ObsEdit(0, 0, open + s + close)
        }
        // a second tap while typing inside the pair leaves it: the cursor sits before the closer and the line holds an unmatched opener
        if (c.after.startsWith(close) && insidePair(c.head, open, close)) return ObsEdit(0, close.length, close)
        return ObsEdit(0, 0, open, close, autoCloser = close)
    }

    /** Is the cursor (end of [head], the text before it on the line) inside an open [open]...[close] pair? */
    fun insidePair(head: String, open: String, close: String): Boolean {
        if (open != close) return head.lastIndexOf(open).let { it >= 0 && it > head.lastIndexOf(close) }
        // symmetric marks: an odd number of them before the cursor (a lone * does not count the ** pairs)
        val h = if (open == "*") head.replace("**", "") else head
        var n = 0; var i = h.indexOf(open)
        while (i >= 0) { n++; i = h.indexOf(open, i + open.length) }
        return n % 2 == 1
    }

    fun wikilink(c: ObsCtx) = wrap(c, "[[", "]]")
    fun bold(c: ObsCtx) = wrap(c, "**", "**")
    fun italic(c: ObsCtx) = wrap(c, "*", "*")
    fun code(c: ObsCtx) = wrap(c, "`", "`")
    fun tag(): ObsEdit = ObsEdit(0, 0, "#")

    /**
     * True when the closer still has to be typed: Obsidian did NOT add it. [afterBefore] = the text after the cursor before the
     * opener was committed, [afterNow] = the same read after it (same window). Obsidian's own auto-close shows as afterNow ==
     * closer + afterBefore (cut to the window).
     */
    fun needsCloser(afterBefore: String, afterNow: String, closer: String): Boolean {
        if (closer.isEmpty()) return false
        val autoClosed = afterNow.startsWith(closer) && afterNow == (closer + afterBefore).take(afterNow.length)
        return !autoClosed
    }

    // ------------------------------------------------------------------------------------------------ line prefixes

    /** A prefix swap on one line: the first [oldLen] chars become [new]. */
    private data class Pre(val oldLen: Int, val new: String)

    private val TASK = Regex("""^(\s*)([-*+]|\d+[.)])(\s+)\[( |x|X)\](\s?)""")
    private val LIST = Regex("""^(\s*)([-*+]|\d+[.)])(\s+)""")
    private val HEAD = Regex("""^(#{1,6})(\s?)""")
    private val QUOTE = Regex("""^>\s?""")

    private fun taskPre(line: String): Pre {
        TASK.find(line)?.let { m ->
            val on = m.groupValues[4].equals("x", true)
            return Pre(m.value.length, m.groupValues[1] + m.groupValues[2] + m.groupValues[3] + (if (on) "[ ]" else "[x]") + " ")
        }
        LIST.find(line)?.let { m -> return Pre(m.value.length, m.value + "[ ] ") }
        val ind = line.takeWhile { it == ' ' || it == '\t' }
        return Pre(ind.length, "$ind- [ ] ")
    }

    private fun headingPre(line: String): Pre {
        val m = HEAD.find(line) ?: return Pre(0, "# ")
        val level = m.groupValues[1].length
        return if (level >= 3) Pre(m.value.length, "") else Pre(m.value.length, "#".repeat(level + 1) + " ")
    }

    private fun quotePre(line: String): Pre = QUOTE.find(line)?.let { Pre(it.value.length, "") } ?: Pre(0, "> ")

    private fun indentPre(line: String): Pre = Pre(0, INDENT)

    private fun outdentPre(line: String): Pre = when {
        line.startsWith("\t") -> Pre(1, "")
        line.startsWith(" ") -> Pre(line.takeWhile { it == ' ' }.length.coerceAtMost(4), "")
        else -> Pre(0, "")
    }

    private fun applyPre(line: String, p: Pre) = p.new + line.substring(p.oldLen)

    /** New column of the cursor after a prefix swap (a cursor inside the swapped prefix lands after the new prefix). */
    private fun mapCol(col: Int, p: Pre) = if (col >= p.oldLen) col - p.oldLen + p.new.length else minOf(col, p.new.length)

    /** Applies [pre] to every line of the region. One line: the cursor keeps its column. Several: the cursor ends at the end. */
    private fun lineOp(c: ObsCtx, pre: (String) -> Pre): ObsEdit? {
        if (c.beforeCut || c.afterCut || c.hidden) return null
        val lines = c.region.split('\n')
        val delB = c.before.length - c.ls
        if (lines.size == 1 && !c.hasSel) {
            val line = lines[0]; val col = c.head.length
            val p = pre(line)
            val nl = applyPre(line, p)
            val nc = mapCol(col, p).coerceIn(0, nl.length)
            return ObsEdit(delB, c.le, nl.substring(0, nc), nl.substring(nc))
        }
        val out = lines.joinToString("\n") { applyPre(it, pre(it)) }
        return ObsEdit(delB, c.le, out)
    }

    fun taskToggle(c: ObsCtx) = lineOp(c, ::taskPre)
    /**
     * # then ## then ### then none. A heading the cursor is on reaches the keyboard as "<FFFC># text" (Obsidian puts a fold widget
     * in front), so a run of leading FFFC is skipped and only the "#" marks are swapped, in place: nothing else is retyped.
     */
    fun headingCycle(c: ObsCtx): ObsEdit? {
        if (c.beforeCut || c.afterCut || c.hasSel || c.region.contains('\n')) return null
        val lead = c.head.takeWhile { it == HIDDEN }.length
        if (lead == 0) return lineOp(c, ::headingPre)
        val line = c.region.drop(lead)
        if (line.contains(HIDDEN) || !HEAD.containsMatchIn(line)) return null // some other widget (task, quote ...): not ours to rewrite
        val p = headingPre(line)
        return ObsEdit(0, 0, "", prefix = ObsPrefix(lead, p.oldLen, p.new, c.head.length, line.take(p.oldLen)))
    }
    fun quote(c: ObsCtx) = lineOp(c, ::quotePre)
    fun indent(c: ObsCtx) = lineOp(c, ::indentPre)
    fun outdent(c: ObsCtx) = lineOp(c, ::outdentPre)

    /**
     * Checkbox button: on an empty or indent-only line it types "- [ ] " there; on a line with text it starts a NEW task line
     * below (same indent, keeps the list going). A selection is turned into task lines.
     */
    fun checkbox(c: ObsCtx): ObsEdit? {
        if (c.hasSel) return lineOp(c) { line -> if (TASK.containsMatchIn(line)) Pre(0, "") else taskPre(line) }
        if (c.head.isBlank()) return ObsEdit(0, 0, "- [ ] ")
        val ind = c.head.takeWhile { it == ' ' || it == '\t' }
        return ObsEdit(0, 0, "\n$ind- [ ] ")
    }

    fun callout(c: ObsCtx, type: String = "note"): ObsEdit? {
        if (c.hasSel) {
            if (c.sel.contains(HIDDEN)) return null
            val body = c.sel.split('\n').joinToString("\n") { "> $it" }
            val lead = if (c.head.isBlank()) "" else "\n"
            return ObsEdit(0, 0, "$lead> [!$type] \n$body")
        }
        val lead = if (c.head.isBlank()) "" else "\n"
        return ObsEdit(0, 0, "$lead> [!$type] ", "\n> ")
    }

    // ------------------------------------------------------------------------------------------------ line tools

    fun deleteLine(c: ObsCtx): ObsEdit? {
        if (c.beforeCut || c.afterCut || c.hidden) return null
        val hasNext = c.le < c.after.length
        return if (hasNext) ObsEdit(c.before.length - c.ls, c.le + 1, "")
        else if (c.ls > 0) ObsEdit(c.before.length - c.ls + 1, c.le, "") // last line: take the newline before it
        else ObsEdit(c.before.length - c.ls, c.le, "")
    }

    fun duplicateLine(c: ObsCtx): ObsEdit? {
        if (c.beforeCut || c.afterCut || c.hidden) return null
        val r = c.region
        val delB = c.before.length - c.ls
        if (!c.hasSel && !r.contains('\n')) { val col = c.head.length; return ObsEdit(delB, c.le, r + "\n" + r.substring(0, col), r.substring(col)) }
        return ObsEdit(delB, c.le, r + "\n" + r)
    }

    /** Moves the line(s) of the selection above the previous line. Null when there is none (or it is out of reach). */
    fun moveUp(c: ObsCtx): ObsEdit? {
        if (c.beforeCut || c.afterCut || c.hidden || c.ls == 0) return null
        val prevEnd = c.ls - 1 // the newline that ends the previous line
        val prevStart = c.before.lastIndexOf('\n', prevEnd - 1) + 1
        if (prevStart == 0 && c.before.length >= c.window) return null // previous line may start outside the window
        val prev = c.before.substring(prevStart, prevEnd)
        if (prev.contains(HIDDEN) || prev.isEmpty()) return null // an empty line is a placeholder in the editor: moving it changed the blank-line count on the S26
        val r = c.region
        val delB = c.before.length - prevStart
        return if (!c.hasSel && !r.contains('\n')) {
            val col = c.head.length
            ObsEdit(delB, c.le, r.substring(0, col), r.substring(col) + "\n" + prev)
        } else ObsEdit(delB, c.le, r + "\n" + prev)
    }

    /** Moves the line(s) of the selection below the next line. */
    fun moveDown(c: ObsCtx): ObsEdit? {
        if (c.beforeCut || c.afterCut || c.hidden || c.le >= c.after.length) return null
        val nextStart = c.le + 1
        val nextEnd = c.after.indexOf('\n', nextStart).let { if (it < 0) c.after.length else it }
        if (nextEnd >= c.after.length && c.after.length >= c.window) return null // next line may run past the window
        val next = c.after.substring(nextStart, nextEnd)
        if (next.contains(HIDDEN) || next.isEmpty()) return null
        val r = c.region
        val delB = c.before.length - c.ls
        return if (!c.hasSel && !r.contains('\n')) {
            val col = c.head.length
            ObsEdit(delB, nextEnd, next + "\n" + r.substring(0, col), r.substring(col))
        } else ObsEdit(delB, nextEnd, next + "\n" + r)
    }

    // ------------------------------------------------------------------------------------------------ stamps

    /** "[[2026-12-01]]" for today (the daily note link). */
    fun dailyLink(now: Calendar, tz: TimeZone = TimeZone.getDefault()): String = ThothVault.dailyLink(now, 0, tz)

    /** A time-stamped bullet, "- 2:05 PM ". On a line with text it starts a new line. */
    fun timeBullet(c: ObsCtx, now: Calendar, tz: TimeZone = TimeZone.getDefault()): ObsEdit {
        val f = java.text.SimpleDateFormat("h:mm a", Locale.US).apply { timeZone = tz }.format(now.time)
        val lead = if (c.head.isBlank()) "" else "\n"
        return ObsEdit(0, 0, "$lead- $f ")
    }

    // ------------------------------------------------------------------------------------------------ links

    /**
     * Find [[note]] result: the user typed "[[abc" and Obsidian auto-closed it to "[[abc]]". The words being replaced ([tail],
     * which already holds the typed "[[") are swapped for a full "[[Title]]" link, so the old "]]" after the cursor must go
     * too or the link would end in "]]]]". Returns how many chars after the cursor to delete (0 or 2).
     */
    fun closerToDrop(tail: String, after: String): Int = if (tail.contains("[[") && after.startsWith("]]")) 2 else 0
}
