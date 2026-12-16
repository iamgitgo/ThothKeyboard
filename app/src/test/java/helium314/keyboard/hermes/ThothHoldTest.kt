// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThothHoldTest {
    private val key = HoldBox(100f, 900f, 300f, 960f)
    // 3 items stacked above the key; item 0 sits at the bottom (nearest the thumb)
    private val boxes = listOf(HoldBox(100f, 840f, 300f, 890f), HoldBox(100f, 790f, 300f, 840f), HoldBox(100f, 740f, 300f, 790f))

    private fun openMachine(quickDefault: Boolean = false, holdMs: Long = 450): HoldMachine {
        val m = HoldMachine(holdMs, slopPx = 10f, quickDefault = quickDefault)
        m.down(0, 200f, 930f)
        assertEquals(HoldMachine.Out.OpenMenu, m.timer(holdMs))
        m.setItemBoxes(boxes)
        return m
    }

    // ---------------- state machine ----------------

    @Test fun menuOpensOnlyAfterTheHoldTime() {
        val m = HoldMachine(450, 10f, false)
        m.down(0, 200f, 930f)
        assertEquals(HoldMachine.Out.None, m.timer(449))
        assertEquals(HoldMachine.State.PRESSED, m.state)
        assertEquals(HoldMachine.Out.OpenMenu, m.timer(450))
        assertEquals(HoldMachine.State.MENU, m.state)
    }

    @Test fun releaseBeforeTheHoldTimeIsAnOrdinaryTap() {
        val m = HoldMachine(450, 10f, false)
        m.down(0, 200f, 930f)
        assertEquals(HoldMachine.Out.None, m.timer(200))
        assertEquals(HoldMachine.Out.Tap, m.up(200, 200f, 930f))
    }

    @Test fun releaseOverAnItemSelectsIt() {
        val m = openMachine()
        m.move(500, 200f, 815f)
        assertEquals(1, m.hover)
        assertEquals(HoldMachine.Out.Select(1), m.up(900, 200f, 815f))
    }

    @Test fun releaseOutsideTheMenuCancels() {
        val m = openMachine()
        m.move(500, 200f, 815f)            // over item 1
        m.move(600, 20f, 815f)             // slid off to the left, outside every box
        assertNull(m.hover)
        assertEquals(HoldMachine.Out.Cancel, m.up(900, 20f, 815f))
    }

    @Test fun nonSpaceHoldReleasedWithoutMovingDoesNothing() { // mic / AI / clipboard / snippets: accidental holds are harmless
        val m = openMachine(quickDefault = false)
        assertEquals(HoldMachine.Out.Cancel, m.up(900, 200f, 930f))
    }

    @Test fun spaceQuickReleaseWithoutMovingStillTogglesLanguage() {
        val m = openMachine(quickDefault = true)
        m.move(500, 203f, 931f)            // a wobble inside the slop is not a move
        assertEquals(HoldMachine.Out.Quick, m.up(900, 203f, 931f))
    }

    @Test fun spaceMovedAwayAndBackToTheKeyDoesNotToggle() {
        val m = openMachine(quickDefault = true)
        m.move(500, 200f, 700f)            // far above the menu
        m.move(600, 200f, 930f)            // back on the key
        assertEquals(HoldMachine.Out.Cancel, m.up(900, 200f, 930f))
    }

    @Test fun spaceReleaseOverAnItemSelectsItInsteadOfToggling() {
        val m = openMachine(quickDefault = true)
        m.move(500, 200f, 765f)
        assertEquals(HoldMachine.Out.Select(2), m.up(900, 200f, 765f))
    }

    @Test fun slideBeforeTheHoldTimeIsASlideNotAHold() { // cursor slide on the space bar keeps working
        val m = HoldMachine(450, 10f, true)
        m.down(0, 200f, 930f)
        assertEquals(HoldMachine.Out.None, m.move(100, 205f, 930f))
        assertEquals(HoldMachine.Out.Slide, m.move(200, 240f, 930f))
        assertEquals(HoldMachine.State.SLIDING, m.state)
        assertEquals(HoldMachine.Out.None, m.timer(450)) // the timer can no longer open a menu
        assertEquals(HoldMachine.Out.None, m.up(600, 300f, 930f))
    }

    @Test fun holdWithoutMovingOpensTheMenuNotASlide() {
        val m = HoldMachine(450, 10f, true)
        m.down(0, 200f, 930f)
        m.move(100, 203f, 932f)
        assertEquals(HoldMachine.Out.OpenMenu, m.timer(450))
    }

    @Test fun cancelClosesAnOpenMenuWithoutAction() {
        val m = openMachine()
        assertEquals(HoldMachine.Out.Cancel, m.cancel())
        assertEquals(HoldMachine.Out.None, m.up(900, 200f, 815f))
    }

    // ---------------- timing ----------------

    @Test fun micHoldIsLongerThanEveryOtherKey() {
        val base = 300L
        val mic = ThothHold.holdMs(HoldKey.MIC, base)
        HoldKey.entries.filter { it != HoldKey.MIC }.forEach { assertTrue(mic > ThothHold.holdMs(it, base), "mic must be longer than ${it.id}") }
        assertEquals(660L, mic)
        assertEquals(450L, ThothHold.holdMs(HoldKey.SPACE, base)) // same as the stock space-bar long press (1.5x)
        assertEquals(300L, ThothHold.holdMs(HoldKey.AI, base))
    }

    @Test fun micMachineDoesNotOpenAtTheShorterTime() {
        val hold = ThothHold.holdMs(HoldKey.MIC, 300)
        val m = HoldMachine(hold, 10f, false)
        m.down(0, 0f, 0f)
        assertEquals(HoldMachine.Out.None, m.timer(450))
        assertEquals(HoldMachine.Out.OpenMenu, m.timer(hold))
    }

    // ---------------- gating ----------------

    @Test fun holdNeverOpensInPasswordOrBankingFields() {
        assertEquals(ThothHold.Gate.BLOCKED_FIELD, ThothHold.gate(switchOn = true, fieldBlocked = true))
        assertEquals(ThothHold.Gate.OPEN, ThothHold.gate(switchOn = true, fieldBlocked = false))
        // space falls back to the old instant toggle, it never opens the menu there
        assertTrue(ThothHold.spaceFallsBackToToggle(ThothHold.Gate.BLOCKED_FIELD))
        assertFalse(ThothHold.spaceFallsBackToToggle(ThothHold.Gate.OPEN))
    }

    @Test fun switchOffWinsAndSpaceGoesBackToTheStockToggle() {
        assertEquals(ThothHold.Gate.SWITCH_OFF, ThothHold.gate(switchOn = false, fieldBlocked = false))
        assertEquals(ThothHold.Gate.SWITCH_OFF, ThothHold.gate(switchOn = false, fieldBlocked = true))
        assertTrue(ThothHold.spaceFallsBackToToggle(ThothHold.Gate.SWITCH_OFF))
    }

    @Test fun killSwitchGreysEveryNetworkItemAndNothingElse() {
        val all = HoldKey.entries.flatMap { ThothHold.items(it) }
        all.filter { it.network }.forEach { assertFalse(ThothHold.itemUsable(it, offline = true), it.id) }
        all.filter { !it.network }.forEach { assertTrue(ThothHold.itemUsable(it, offline = true), it.id) }
        all.forEach { assertTrue(ThothHold.itemUsable(it, offline = false), it.id) }
        // the network ones are exactly the AI items, Send to Mac, Voice note, Photo to text and the Idea Bar
        assertEquals(setOf("ask", "summarize", "explain", "send_mac", "voice_note", "photo_text", "idea_bar"), all.filter { it.network }.map { it.id }.toSet())
    }

    // ---------------- the map ----------------

    @Test fun everyMenuHasTheApprovedItemsInOrder() {
        assertEquals(listOf("English", "Hinglish", "Spanish chat mode", "Chinese supplier mode"), ThothHold.items(HoldKey.SPACE).map { it.label })
        assertEquals(listOf("Voice note", "Photo to text", "Clean dictation"), ThothHold.items(HoldKey.MIC).map { it.label })
        assertEquals(listOf("Ask AI", "Summarize", "Explain"), ThothHold.items(HoldKey.AI).map { it.label })
        assertEquals(listOf("Send to Mac"), ThothHold.items(HoldKey.CLIPBOARD).map { it.label })
        assertEquals(listOf("Snippet folders", "Save as snippet", "Shortcuts list", "Templates"), ThothHold.items(HoldKey.SNIPPETS).map { it.label })
    }

    @Test fun onlyTheApprovedKeysHaveAHoldMenuAndEmojiHasNone() {
        // ?123 joined on 11-30 (number row quick switch); the emoji key still has no hold
        assertEquals(setOf("space", "mic", "ai", "clipboard", "snippets", "numrow", "idea", "diary"), HoldKey.entries.map { it.id }.toSet())
        assertEquals(listOf("Number row", "Height"), ThothHold.items(HoldKey.NUMBER_ROW).map { it.label })
    }

    @Test fun labelsShowTheCurrentState() {
        val s = ThothHold.LabelState(hinglish = true, spanish = true, chinese = false, clean = true)
        val space = ThothHold.labelled(HoldKey.SPACE, s).map { it.label }
        assertEquals(listOf("English", "\u2713 Hinglish", "Spanish chat mode: ON", "Chinese supplier mode: OFF"), space)
        assertEquals("Clean dictation: ON", ThothHold.labelled(HoldKey.MIC, s).last().label)
        assertEquals("Clean dictation: OFF", ThothHold.labelled(HoldKey.MIC, ThothHold.LabelState()).last().label)
        assertEquals("\u2713 English", ThothHold.labelled(HoldKey.SPACE, ThothHold.LabelState()).first().label)
    }

    @Test fun symbolsPageChipRow() {
        assertEquals(listOf("Date", "Time", "Date+time", "Number row", "Daily note", "Calculator", "Currency", "Unit converter"), ThothHold.SYMBOL_CHIPS)
    }

    // ---------------- Hold actions switches (config) ----------------

    @Test fun everyHoldIsOnByDefault() {
        val store = HashMap<String, Boolean>()
        HoldKey.entries.forEach { assertTrue(ThothHold.isOn({ store[it] }, it), it.id) }
    }

    @Test fun eachSwitchIsStoredUnderItsOwnKeyAndOnlyChangesThatHold() {
        val store = HashMap<String, Boolean>()
        ThothHold.setOn({ k, v -> store[k] = v }, HoldKey.MIC, false)
        assertEquals(mapOf("hold_mic" to false), store)
        assertFalse(ThothHold.isOn({ store[it] }, HoldKey.MIC))
        assertTrue(ThothHold.isOn({ store[it] }, HoldKey.SPACE))
        ThothHold.setOn({ k, v -> store[k] = v }, HoldKey.MIC, true)
        assertTrue(ThothHold.isOn({ store[it] }, HoldKey.MIC))
        assertEquals(setOf("hold_space", "hold_mic", "hold_ai", "hold_clipboard", "hold_snippets", "hold_numrow", "hold_idea", "hold_diary"), HoldKey.entries.map { ThothHold.prefKey(it) }.toSet())
    }

    // ---------------- Save as snippet ----------------

    private val raw = "## Personal\nThanks | Thanks so much!\n## Suppliers\nFollow up | Hi {name}\n"

    @Test fun snippetGoesToTheEndOfItsFolder() {
        val out = ThothHold.appendSnippet(raw, "Suppliers", "Quote", "Please quote 500 pcs")
        val s = HermesSnippets.parse(out)
        assertEquals("Suppliers", s.first { it.name == "Quote" }.folder)
        assertEquals("Personal", s.first { it.name == "Thanks" }.folder) // other folders untouched
        assertEquals(3, s.size)
    }

    @Test fun snippetWithoutFolderGoesBeforeTheFirstHeader() {
        val out = ThothHold.appendSnippet(raw, "", "Loose", "no folder text")
        assertEquals("", HermesSnippets.parse(out).first { it.name == "Loose" }.folder)
        assertEquals("Personal", HermesSnippets.parse(out).first { it.name == "Thanks" }.folder)
    }

    @Test fun newFolderGetsAHeaderAndDuplicateNamesAreNumbered() {
        val a = ThothHold.appendSnippet(raw, "Brand", "Hello", "one")
        assertEquals("Brand", HermesSnippets.parse(a).first { it.name == "Hello" }.folder)
        val b = ThothHold.appendSnippet(a, "Brand", "Hello", "two")
        assertEquals(listOf("Hello", "Hello 2"), HermesSnippets.parse(b).filter { it.folder == "Brand" }.map { it.name })
    }

    @Test fun multilineBodyIsStoredEscapedAndRoundTrips() {
        val out = ThothHold.appendSnippet("", "", "Two lines", "line one\nline two")
        assertEquals("line one\nline two", HermesSnippets.parse(out).single().body)
    }

    @Test fun snippetNameIsShortAndHasNoPipe() {
        assertEquals("Snippet", ThothHold.snippetName("   "))
        val n = ThothHold.snippetName("Hello | there my friend how are you doing today\nsecond line")
        assertTrue(n.length <= 24 && '|' !in n && '\n' !in n, n)
    }

    // ---------------- unit converter chip ----------------

    @Test fun unitsConvertLocally() {
        assertEquals("5 km to mi" to "3.1069 mi", ThothUnits.find("lunch 5 km to mi"))
        assertEquals("70 f to c" to "21.1111 c", ThothUnits.find("70 f to c"))
        assertEquals("2 kg to lb" to "4.4092 lb", ThothUnits.find("2 kg to lb"))
        assertNull(ThothUnits.find("5 km to kg")) // different kinds of unit
        assertNull(ThothUnits.find("hello world"))
    }
}
