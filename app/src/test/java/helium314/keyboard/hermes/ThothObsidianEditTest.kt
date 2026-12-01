// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.util.Calendar
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Idea System Phase 4: the Obsidian helper row's pure edit logic. `|` in expected strings = where the cursor ends. */
class ThothObsidianEditTest {
    /** Applies the edit like the InputConnection does and shows the cursor as `|`. Null = the op refused. */
    private fun run(before: String, after: String = "", sel: String = "", window: Int = ThothObsidianEdit.WINDOW, op: (ObsCtx) -> ObsEdit?): String? {
        val c = ObsCtx(before, sel, after, window)
        val e = op(c) ?: return null
        e.prefix?.let { p -> // in-place prefix swap: the rest of the line is untouched
            val full = before + sel + after
            val start = before.length - p.headLen + p.skip
            val text = full.substring(0, start) + p.new + full.substring(start + p.oldLen)
            val cur = before.length + p.new.length - p.oldLen
            return text.substring(0, cur) + "|" + text.substring(cur)
        }
        return before.dropLast(e.delBefore) + e.left + "|" + e.right + after.drop(e.delAfter)
    }

    // ---------------------------------------------------------------- pairs and auto-close

    @Test fun wikilinkOpensEmptyPairWithCursorInside() {
        assertEquals("[[|]]", run("", "") { ThothObsidianEdit.wikilink(it) })
        assertEquals("ab [[|]]cd", run("ab ", "cd") { ThothObsidianEdit.wikilink(it) })
    }

    @Test fun wikilinkWrapsSelection() = assertEquals("x [[note]]| y", run("x ", " y", sel = "note") { ThothObsidianEdit.wikilink(it) })

    @Test fun wikilinkUnwrapsSelectionThatAlreadyHasTheMarks() = assertEquals("x note| y", run("x ", " y", sel = "[[note]]") { ThothObsidianEdit.wikilink(it) })

    @Test fun secondTapStepsOutOfThePair() {
        // Obsidian already produced [[|]]: tapping again must not nest more brackets, it leaves the pair
        assertEquals("[[]]|tail", run("[[", "]]tail") { ThothObsidianEdit.wikilink(it) })
    }

    @Test fun secondTapAfterTypingInsideStepsOverTheCloserNotANewPair() {
        // seen on the S26: **xx|** then B must leave the bold, not add **|** a second time
        assertEquals("a **xx**| c", run("a **xx", "** c") { ThothObsidianEdit.bold(it) })
        assertEquals("a *x*| b", run("a *x", "* b") { ThothObsidianEdit.italic(it) })
        assertEquals("[[abc]]| z", run("[[abc", "]] z") { ThothObsidianEdit.wikilink(it) })
        assertEquals("a `c`|", run("a `c", "`") { ThothObsidianEdit.code(it) })
        // not inside a pair (the bold before is closed): a new pair opens
        assertEquals("a **xx** b **|****c", run("a **xx** b ", "**c") { ThothObsidianEdit.bold(it) })
        // italic next to a bold: ** pairs do not count as an open italic
        assertEquals("**b** *|*", run("**b** ", "") { ThothObsidianEdit.italic(it) })
        assertTrue(ThothObsidianEdit.insidePair("x [[a", "[[", "]]"))
        assertFalse(ThothObsidianEdit.insidePair("x [[a]] b", "[[", "]]"))
        assertFalse(ThothObsidianEdit.insidePair("**b** ", "*", "*"))
        assertTrue(ThothObsidianEdit.insidePair("**b** *i", "*", "*"))
    }

    @Test fun openingAnEmptyPairAsksTheGlueToWatchForObsidiansOwnCloser() {
        assertEquals("]]", ThothObsidianEdit.wikilink(ObsCtx("", "", ""))!!.autoCloser)
        assertEquals("*", ThothObsidianEdit.italic(ObsCtx("", "", ""))!!.autoCloser)
        assertEquals("`", ThothObsidianEdit.code(ObsCtx("", "", ""))!!.autoCloser)
        assertNull(ThothObsidianEdit.tag().autoCloser)
    }

    @Test fun needsCloserOnlyWhenObsidianDidNotAddIt() {
        // end of note: nothing after the cursor
        assertFalse(ThothObsidianEdit.needsCloser("", "]]", "]]"))        // Obsidian closed it
        assertTrue(ThothObsidianEdit.needsCloser("", "", "]]"))           // it did not
        assertFalse(ThothObsidianEdit.needsCloser("xyz", "]]xyz", "]]"))  // closed, text after it
        assertTrue(ThothObsidianEdit.needsCloser("xyz", "xyz", "]]"))
        // text after the cursor already starts with the same closer characters, Obsidian added nothing
        assertTrue(ThothObsidianEdit.needsCloser("]]rest", "]]rest", "]]"))
        assertFalse(ThothObsidianEdit.needsCloser("]]rest", "]]]]rest", "]]"))
        assertFalse(ThothObsidianEdit.needsCloser("", "**", "**"))
        assertTrue(ThothObsidianEdit.needsCloser("x", "x", "**"))
        assertFalse(ThothObsidianEdit.needsCloser("x", "x", "")) // nothing to close
    }

    @Test fun boldItalicCodeWrapAndUnwrap() {
        assertEquals("**|**", run("", "") { ThothObsidianEdit.bold(it) })
        assertEquals("a **b**| c", run("a ", " c", sel = "b") { ThothObsidianEdit.bold(it) })
        assertEquals("a b| c", run("a ", " c", sel = "**b**") { ThothObsidianEdit.bold(it) })
        assertEquals("*|*", run("", "") { ThothObsidianEdit.italic(it) })
        assertEquals("a `x`| c", run("a ", " c", sel = "x") { ThothObsidianEdit.code(it) })
    }

    @Test fun tagInsertsAHash() = assertEquals("note #|", run("note ", "") { ThothObsidianEdit.tag().let { e -> e } })

    // ---------------------------------------------------------------- checkbox, task toggle, headings, quote, callout

    @Test fun checkboxOnEmptyLineAndNewTaskLineBelowText() {
        assertEquals("- [ ] |", run("", "") { ThothObsidianEdit.checkbox(it) })
        assertEquals("one\n- [ ] |", run("one\n", "") { ThothObsidianEdit.checkbox(it) })
        assertEquals("buy milk\n- [ ] |", run("buy milk", "") { ThothObsidianEdit.checkbox(it) })
        assertEquals("  - [ ] a\n  - [ ] |", run("  - [ ] a", "") { ThothObsidianEdit.checkbox(it) }) // keeps the list going at the same indent
    }

    @Test fun taskToggleTicksAndUnticksKeepingTheCursorColumn() {
        assertEquals("- [x] buy| milk", run("- [ ] buy", " milk") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("- [ ] buy| milk", run("- [x] buy", " milk") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("- [ ] buy| milk", run("- [X] buy", " milk") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("  1. [x] two|", run("  1. [ ] two", "") { ThothObsidianEdit.taskToggle(it) })
    }

    @Test fun taskToggleTurnsPlainAndListLinesIntoTasks() {
        assertEquals("- [ ] hello|", run("hello", "") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("- [ ] foo|", run("- foo", "") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("1. [ ] foo|", run("1. foo", "") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("  - [ ] foo|", run("  foo", "") { ThothObsidianEdit.taskToggle(it) })
        assertEquals("- [ ] |", run("", "") { ThothObsidianEdit.taskToggle(it) })
    }

    @Test fun taskToggleOnTheMiddleLineOnlyTouchesThatLine() =
        assertEquals("a\n- [ ] b|\nc", run("a\nb", "\nc") { ThothObsidianEdit.taskToggle(it) })

    @Test fun taskToggleOnSeveralSelectedLines() {
        assertEquals("- [ ] a\n- [ ] b|", run("", "", sel = "a\nb") { ThothObsidianEdit.taskToggle(it) })
        // selection starts and ends mid-line: whole lines change
        assertEquals("- [ ] xxa\n- [ ] byy|", run("xx", "yy", sel = "a\nb") { ThothObsidianEdit.taskToggle(it) })
    }

    @Test fun headingCycleGoesOneTwoThreeThenNone() {
        assertEquals("# pl|ain", run("pl", "ain") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("## plain|", run("# plain", "") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("### plain|", run("## plain", "") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("plain|", run("### plain", "") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("x\n## y|", run("x\n# y", "") { ThothObsidianEdit.headingCycle(it) })
    }

    @Test fun quoteToggles() {
        assertEquals("> hello|", run("hello", "") { ThothObsidianEdit.quote(it) })
        assertEquals("hello|", run("> hello", "") { ThothObsidianEdit.quote(it) })
    }

    @Test fun calloutOpensWithTheCursorAtTheTitle() {
        assertEquals("> [!note] |\n> ", run("", "") { ThothObsidianEdit.callout(it) })
        assertEquals("text\n> [!note] |\n> ", run("text", "") { ThothObsidianEdit.callout(it) })
        assertEquals("> [!note] \n> a\n> b|", run("", "", sel = "a\nb") { ThothObsidianEdit.callout(it) })
    }

    // ---------------------------------------------------------------- indent / outdent

    @Test fun indentAndOutdentAListLine() {
        assertEquals("\t- a|", run("- a", "") { ThothObsidianEdit.indent(it) })
        assertEquals("- a|", run("\t- a", "") { ThothObsidianEdit.outdent(it) })
        assertEquals("- a|", run("    - a", "") { ThothObsidianEdit.outdent(it) })
        assertEquals("- a|", run("  - a", "") { ThothObsidianEdit.outdent(it) })
        assertEquals("- a|", run("- a", "") { ThothObsidianEdit.outdent(it) }) // nothing to remove
        assertEquals("\t- a\n\t- b|", run("", "", sel = "- a\n- b") { ThothObsidianEdit.indent(it) })
    }

    // ---------------------------------------------------------------- line tools

    @Test fun deleteLineMiddleLastAndOnly() {
        assertEquals("one\n|three", run("one\ntw", "o\nthree") { ThothObsidianEdit.deleteLine(it) })
        assertEquals("one|", run("one\ntw", "o") { ThothObsidianEdit.deleteLine(it) })
        assertEquals("|", run("abc", "") { ThothObsidianEdit.deleteLine(it) })
        // two selected lines go together
        assertEquals("keep\n|z", run("keep\nx", "y\nz", sel = "1\n2") { ThothObsidianEdit.deleteLine(it) })
    }

    @Test fun duplicateLineKeepsTheCursorOnTheCopy() {
        assertEquals("abcd\nab|cd\nnext", run("ab", "cd\nnext") { ThothObsidianEdit.duplicateLine(it) })
        assertEquals("a\nb\na\nb|", run("", "", sel = "a\nb") { ThothObsidianEdit.duplicateLine(it) })
    }

    @Test fun moveLineUp() {
        assertEquals("sec|ond\nfirst\nthird", run("first\nsec", "ond\nthird") { ThothObsidianEdit.moveUp(it) })
        assertNull(run("fir", "st\nsecond") { ThothObsidianEdit.moveUp(it) }) // already the first line
    }

    @Test fun moveLineDown() {
        assertEquals("second\nfir|st\nthird", run("fir", "st\nsecond\nthird") { ThothObsidianEdit.moveDown(it) })
        assertNull(run("first\nsec", "ond") { ThothObsidianEdit.moveDown(it) }) // already the last line
    }

    @Test fun moveBlockOfSelectedLines() {
        assertEquals("b\nc\na|\nd", run("a\n", "\nd", sel = "b\nc") { ThothObsidianEdit.moveUp(it) })
        assertEquals("d\nb\nc|", run("", "\nd", sel = "b\nc") { ThothObsidianEdit.moveDown(it) })
    }

    @Test fun linesTooLongForTheWindowAreRefusedNotGuessed() {
        val long = "x".repeat(ThothObsidianEdit.WINDOW)
        assertNull(run(long, "") { ThothObsidianEdit.taskToggle(it) })
        assertNull(run("a", long) { ThothObsidianEdit.deleteLine(it) })
        assertNull(run("p\n" + "y".repeat(20), "z", window = 22) { ThothObsidianEdit.moveUp(it) }) // the line above would start outside the window
    }

    // ---------------------------------------------------------------- stamps and links

    private fun at(h: Int, m: Int): Calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(2026, Calendar.DECEMBER, 1, h, m) }

    @Test fun dailyLinkAndTimeBullet() {
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("[[2026-12-01]]", ThothObsidianEdit.dailyLink(at(14, 5), utc))
        assertEquals("- 2:05 PM |", run("", "") { ThothObsidianEdit.timeBullet(it, at(14, 5), utc) })
        assertEquals("note\n- 9:30 AM |", run("note", "") { ThothObsidianEdit.timeBullet(it, at(9, 30), utc) })
    }

    @Test fun findLinkDropsObsidiansOldCloser() {
        assertEquals(2, ThothObsidianEdit.closerToDrop("[[abc", "]]rest"))
        assertEquals(0, ThothObsidianEdit.closerToDrop("abc", "]]rest"))   // no opener typed: leave the text alone
        assertEquals(0, ThothObsidianEdit.closerToDrop("[[abc", "rest"))
        assertEquals(0, ThothObsidianEdit.closerToDrop("[[abc", ""))
    }

    // ---------------------------------------------------------------- Live Preview hides markup: U+FFFC (phone finding 12-01)

    private val F = ThothObsidianEdit.HIDDEN

    @Test fun editsThatRewriteTextRefuseWhenALineHoldsHiddenMarks() {
        // a rendered task line reaches the keyboard as "<FFFC>... text": typing that back would write junk characters into the note
        val before = "$F$F$F$F buy mi"; val after = "lk"
        assertNull(run(before, after) { ThothObsidianEdit.taskToggle(it) })
        assertNull(run(before, after) { ThothObsidianEdit.headingCycle(it) })
        assertNull(run(before, after) { ThothObsidianEdit.quote(it) })
        assertNull(run(before, after) { ThothObsidianEdit.indent(it) })
        assertNull(run(before, after) { ThothObsidianEdit.outdent(it) })
        assertNull(run(before, after) { ThothObsidianEdit.deleteLine(it) })
        assertNull(run(before, after) { ThothObsidianEdit.duplicateLine(it) })
        assertNull(run("x\n$before", after) { ThothObsidianEdit.moveUp(it) })
        assertNull(run("keep\nline", "\n$F$F tail") { ThothObsidianEdit.moveDown(it) })   // the line below holds hidden marks
        assertNull(run("a ", " b", sel = "x$F$F") { ThothObsidianEdit.bold(it) })
        assertNull(run("", "", sel = "x$F") { ThothObsidianEdit.callout(it) })
        assertEquals(ThothObsidianEdit.HIDDEN_MSG, ThothObsidianEdit.refusal(ObsCtx(before, "", after)))
        assertEquals(ThothObsidianEdit.LIMIT_MSG, ThothObsidianEdit.refusal(ObsCtx("first", "", "")))
    }

    @Test fun moveRefusesToSwapWithAnEmptyLine() {
        // S26: an empty line is a placeholder in Obsidian's editor and a swap with it changed the blank-line count
        assertNull(run("a\n\nb", "") { ThothObsidianEdit.moveUp(it) })
        assertNull(run("a", "\n\nb") { ThothObsidianEdit.moveDown(it) })
    }

    @Test fun headingCycleWorksInPlaceOnAHeadingLineWithObsidiansFoldWidget() {
        // seen on the S26: the heading line the cursor is on arrives as "<FFFC># first line"
        assertEquals("$F## pl|ain", run("$F# pl", "ain") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("$F### plain|", run("$F## plain", "") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("${F}plain|", run("$F### plain", "") { ThothObsidianEdit.headingCycle(it) })
        assertEquals("x\n$F## y|", run("x\n$F# y", "") { ThothObsidianEdit.headingCycle(it) })
        assertNull(run("$F$F$F$F buy milk", "") { ThothObsidianEdit.headingCycle(it) })      // a task line is not ours to rewrite
        assertNull(run("$F# a$F", "") { ThothObsidianEdit.headingCycle(it) })                // hidden marks inside the line too
    }

    @Test fun editsThatOnlyInsertStillWorkNextToHiddenMarks() {
        val before = "$F$F$F$F buy milk"
        assertEquals("$before [[|]]", run("$before ", "") { ThothObsidianEdit.wikilink(it) })
        assertEquals("$before #|", run("$before ", "") { ThothObsidianEdit.tag() })
        assertEquals("$before\n- [ ] |", run(before, "") { ThothObsidianEdit.checkbox(it) })      // a new task line below: nothing existing is rewritten
        assertEquals("$before\n- 2:05 PM |", run(before, "") { ThothObsidianEdit.timeBullet(it, at(14, 5), TimeZone.getTimeZone("UTC")) })
        assertEquals("$before\n> [!note] |\n> ", run(before, "") { ThothObsidianEdit.callout(it) })
    }

    @Test fun obsidianPackageOnly() {
        assertTrue(ThothObsidianEdit.isObsidian("md.obsidian"))
        assertFalse(ThothObsidianEdit.isObsidian("md.obsidian.beta"))
        assertFalse(ThothObsidianEdit.isObsidian(null))
    }
}
