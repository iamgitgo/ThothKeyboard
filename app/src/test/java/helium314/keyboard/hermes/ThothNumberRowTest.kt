// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Number row quick switch (11-30): three doors, ONE setting; ?123 hold vs slide; tap unchanged; gating. */
class ThothNumberRowTest {
    /** A fake preference store standing in for HeliBoard's default SharedPreferences. */
    private class Store { val m = HashMap<String, Boolean>(); val read: (String) -> Boolean? = { m[it] }; val write: (String, Boolean) -> Unit = { k, v -> m[k] = v } }

    // ---------------- one shared setting ----------------

    @Test fun usesHeliBoardsOwnPreferenceAndDefault() {
        assertEquals(Settings.PREF_SHOW_NUMBER_ROW, ThothNumberRow.PREF)
        assertEquals(Defaults.PREF_SHOW_NUMBER_ROW, ThothNumberRow.DEFAULT)
        assertFalse(ThothNumberRow.isOn(Store().read)) // never set = HeliBoard's default OFF
    }

    @Test fun threeEntryPointsReadAndWriteTheSameValue() {
        val s = Store()
        // door 1: the ?123 hold item, door 2: the chip, door 3: the Command layer item. All three call the same toggle on the same key.
        assertTrue(ThothNumberRow.toggle(s.read, s.write)) // hold menu turns it ON
        assertEquals(mapOf("show_number_row" to true), s.m)
        val on = ThothNumberRow.isOn(s.read)
        assertEquals("\u2713 Number row: ON", ThothNumberRow.holdLabel(on))
        assertEquals("Number row: ON", ThothNumberRow.chipLabel(on))
        assertEquals("Number row: ON", ThothNumberRow.commandLabel(on))
        assertFalse(ThothNumberRow.toggle(s.read, s.write)) // chip turns it OFF
        val off = ThothNumberRow.isOn(s.read)
        assertEquals("Number row: OFF", ThothNumberRow.holdLabel(off))
        assertEquals("Number row: OFF", ThothNumberRow.chipLabel(off))
        assertEquals("Number row: OFF", ThothNumberRow.commandLabel(off))
        assertTrue(ThothNumberRow.toggle(s.read, s.write)) // Command layer turns it ON again
        assertEquals(1, s.m.size) // still ONE key, no per-door copy
    }

    @Test fun stateAlsoFollowsAChangeMadeInHeliBoardSettings() {
        val s = Store()
        s.write(Settings.PREF_SHOW_NUMBER_ROW, true) // the stock settings switch writes the same key
        assertTrue(ThothNumberRow.isOn(s.read))
        assertTrue(ThothHold.labelled(HoldKey.NUMBER_ROW, ThothHold.LabelState(numberRow = ThothNumberRow.isOn(s.read))).first().label.endsWith("ON"))
        assertFalse(ThothNumberRow.toggle(s.read, s.write)) // and a Thoth toggle flips what the stock switch set
        assertEquals(false, s.m[Settings.PREF_SHOW_NUMBER_ROW])
    }

    @Test fun holdMenuItemShowsTheCurrentStateWithATickWhenOn() {
        assertEquals("Number row: OFF", ThothHold.labelled(HoldKey.NUMBER_ROW, ThothHold.LabelState()).first().label)
        assertEquals("\u2713 Number row: ON", ThothHold.labelled(HoldKey.NUMBER_ROW, ThothHold.LabelState(numberRow = true)).first().label)
        assertEquals("Height", ThothHold.labelled(HoldKey.NUMBER_ROW, ThothHold.LabelState()).last().label) // 12-16: second item
        assertFalse(ThothHold.items(HoldKey.NUMBER_ROW).any { it.network }) // works with the offline switch on
    }

    @Test fun toastWordsAreTheSameFromEveryDoor() {
        assertEquals("Number row ON", ThothNumberRow.toast(true))
        assertEquals("Number row OFF", ThothNumberRow.toast(false))
    }

    // ---------------- Command layer / cheat sheet ----------------

    @Test fun commandLayerNTileHasTheItemAndItIsInTheSharedMap() {
        val ids = ThothCommand.idsFor("", 'N')
        assertEquals(listOf("quick_note", "note_project", "number_row"), ids)
        val item = ThothCommand.item("number_row")!!
        assertEquals(Act.NUMBER_ROW, item.act)
        assertFalse(item.network); assertFalse(item.confirm)
        assertTrue(ThothCommand.itemUsable(item, offline = true)) // a layout setting stays usable with the kill switch on
        assertEquals("Number row: OFF", ThothCommand.labelFor(item, CmdState()))
        assertEquals("Number row: ON", ThothCommand.labelFor(item, CmdState(numberRow = true)))
    }

    @Test fun cheatSheetAndLetterHoldsUseTheSameMap() {
        val row = ThothCommand.cheatRows("", CmdState(), "").single { it.letter == 'N' }
        assertTrue("Number row" in row.labels)
        assertEquals('N', ThothCommand.cheatRows("", CmdState(), "number").single().letter)
        // letter holds read ThothCommand.resolve(): the N hold menu has the item too (nothing copied)
        assertTrue(ThothCommand.resolve("").getValue('N').any { it.id == "number_row" })
    }

    @Test fun commandLayerSettingsCanPlaceTheItemOnAnotherTile() {
        val raw = ThothCommand.addItem("", 'B', "number_row")
        assertEquals(listOf("number_row"), ThothCommand.idsFor(raw, 'B'))
    }

    // ---------------- ?123 hold vs slide vs tap ----------------

    private val hold = ThothHold.holdMs(HoldKey.NUMBER_ROW, 300L)

    @Test fun holdTimeIsOnePointFiveTimesTheKeyLongPressAndShorterThanTheMic() {
        assertEquals(450L, hold)
        assertTrue(hold < ThothHold.holdMs(HoldKey.MIC, 300L))
    }

    @Test fun aStillHoldOpensTheMenuAtTheHoldTime() {
        val m = HoldMachine(hold, slopPx = 30f, quickDefault = false)
        m.down(0, 100f, 100f)
        assertEquals(HoldMachine.Out.None, m.move(200, 103f, 101f)) // wobble inside the slop
        assertEquals(HoldMachine.Out.None, m.timer(hold - 1))        // not yet
        assertEquals(HoldMachine.Out.OpenMenu, m.timer(hold))
    }

    @Test fun aSlideBeforeTheHoldTimeIsNeverAHold() {
        val m = HoldMachine(hold, slopPx = 30f, quickDefault = false)
        m.down(0, 100f, 100f)
        assertEquals(HoldMachine.Out.Slide, m.move(120, 190f, 100f)) // press ?123, slide to a symbol key
        assertEquals(HoldMachine.Out.None, m.timer(hold + 500))      // the timer later does nothing
        assertEquals(HoldMachine.Out.None, m.up(hold + 600, 190f, 100f)) // release = stock "type that symbol" path, not ours
    }

    @Test fun aQuickTapStaysATap() {
        val m = HoldMachine(hold, slopPx = 30f, quickDefault = false)
        m.down(0, 100f, 100f)
        assertEquals(HoldMachine.Out.Tap, m.up(90, 100f, 100f)) // page switch exactly as before
        assertEquals(HoldMachine.Out.None, m.timer(hold))
    }

    @Test fun releaseOnTheItemTogglesAndReleaseElsewhereCancels() {
        val m = HoldMachine(hold, slopPx = 30f, quickDefault = false)
        m.down(0, 100f, 100f); m.timer(hold)
        m.setItemBoxes(listOf(HoldBox(0f, -200f, 300f, -100f)))
        m.move(hold + 50, 100f, -150f)
        assertEquals(HoldMachine.Out.Select(0), m.up(hold + 100, 100f, -150f))
        val c = HoldMachine(hold, slopPx = 30f, quickDefault = false)
        c.down(0, 100f, 100f); c.timer(hold); c.setItemBoxes(listOf(HoldBox(0f, -200f, 300f, -100f)))
        assertEquals(HoldMachine.Out.Cancel, c.up(hold + 100, 100f, 100f)) // nothing toggles, keyboard stays as stock leaves it
    }

    @Test fun holdStillRuleUsesTheSlop() {
        assertTrue(ThothNumberRow.holdStill(0f, 0f, 20f))
        assertTrue(ThothNumberRow.holdStill(12f, 12f, 20f))   // 17 px
        assertFalse(ThothNumberRow.holdStill(15f, 15f, 20f))  // 21 px
        assertFalse(ThothNumberRow.holdStill(-40f, 0f, 20f))
    }

    @Test fun holdOnlyStartsFromTheLettersPageWithTheSwitchOnAndNoNumpadOption() {
        assertTrue(ThothNumberRow.mayStartHold(switchOn = true, fromLetters = true, numpadLongPress = false))
        assertFalse(ThothNumberRow.mayStartHold(switchOn = false, fromLetters = true, numpadLongPress = false)) // Hold actions switch off = stock
        assertFalse(ThothNumberRow.mayStartHold(switchOn = true, fromLetters = false, numpadLongPress = false)) // ABC key on the symbols page
        assertFalse(ThothNumberRow.mayStartHold(switchOn = true, fromLetters = true, numpadLongPress = true))   // HeliBoard's numpad long press wins
    }

    // ---------------- gating ----------------

    @Test fun numberRowHoldIgnoresBlockedFieldsButNotItsOwnSwitch() {
        assertEquals(ThothHold.Gate.OPEN, ThothHold.gateFor(HoldKey.NUMBER_ROW, true, fieldBlocked = true))
        assertEquals(ThothHold.Gate.SWITCH_OFF, ThothHold.gateFor(HoldKey.NUMBER_ROW, false, fieldBlocked = false))
        // every other hold still closes in password / banking fields
        for (k in HoldKey.entries.filter { it != HoldKey.NUMBER_ROW })
            assertEquals(ThothHold.Gate.BLOCKED_FIELD, ThothHold.gateFor(k, true, fieldBlocked = true), k.id)
        assertTrue(ThothNumberRow.holdIgnoresBlockedField())
    }

    @Test fun defaultsAndSwitch() {
        val store = HashMap<String, Boolean>()
        assertTrue(ThothHold.isOn({ store[it] }, HoldKey.NUMBER_ROW)) // on by default
        ThothHold.setOn({ k, v -> store[k] = v }, HoldKey.NUMBER_ROW, false)
        assertEquals(mapOf("hold_numrow" to false), store)
    }

    // ---------------- number row ON must not disturb letter holds ----------------

    @Test fun digitKeysAreNotLetterHoldKeys() {
        for (c in '0'..'9') assertNull(ThothLetterLogic.letterOf(c.code), "digit $c must not be mapped by the letter holds")
        assertEquals('Q', ThothLetterLogic.letterOf('q'.code))
    }

    @Test fun chipRowKeepsTheDateChipsAndAddsNumberRowNextToThem() {
        val chips = ThothHold.SYMBOL_CHIPS
        assertEquals(chips.indexOf("Date+time") + 1, chips.indexOf(ThothHold.NUMBER_ROW_CHIP))
        assertTrue(chips.containsAll(listOf("Date", "Time", "Date+time", "Daily note", "Calculator", "Currency", "Unit converter")))
    }
}
