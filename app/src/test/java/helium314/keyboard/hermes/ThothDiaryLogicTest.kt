// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Diary D3: voice splitter / matcher (same cases as Mauj's tests/diary.test.ts), entries, gates, hold-menu helpers. */
class ThothDiaryLogicTest {
    private val items = listOf(
        ThothDiaryRank.Item("Warm water", "drink", "Start", "glasses"),
        ThothDiaryRank.Item("Levothyroxine 100", "med", "Start", null, listOf("thyroid pill", "thyroid")),
        ThothDiaryRank.Item("Chyawanprash", "supp", "Start"),
        ThothDiaryRank.Item("Dal rice", "food", "Day"),
        ThothDiaryRank.Item("Takra", "drink", "Day"),
        ThothDiaryRank.Item("Tea", "drink", "Always"),
        ThothDiaryRank.Item("Snack", "food", "Always"),
        ThothDiaryRank.Item("Famotidine 40", "med", "Day"),
        ThothDiaryRank.Item("Omeprazole 40", "med", "Night"),
    )

    // ---- splitter ----
    @Test fun splitsOnCommaAndAurAndPhir() {
        assertEquals(listOf("dal rice", "tea", "takra", "snack"), ThothDiaryLogic.splitSpoken("dal rice, tea and takra aur snack"))
        assertEquals(listOf("tea", "snack"), ThothDiaryLogic.splitSpoken("tea phir snack"))
        assertEquals(listOf("tea", "snack"), ThothDiaryLogic.splitSpoken("tea & snack; "))
        assertEquals(emptyList(), ThothDiaryLogic.splitSpoken(""))
        assertEquals(emptyList(), ThothDiaryLogic.splitSpoken(null))
    }

    @Test fun andInsideAWordIsNotASplit() {
        assertEquals(listOf("sandwich", "tea"), ThothDiaryLogic.splitSpoken("sandwich and tea"))
        assertEquals(listOf("android"), ThothDiaryLogic.splitSpoken("android"))
    }

    // ---- matcher ----
    @Test fun matchesItemsAliasesAndKeepsUnknownAsFreeText() {
        val m = ThothDiaryLogic.matchSpoken("Dal rice, tea and pizza", items)
        assertEquals("Dal rice", m[0].item?.name); assertEquals("Tea", m[1].item?.name); assertNull(m[2].item)
        assertEquals("pizza", m[2].piece)
        assertEquals("Levothyroxine 100", ThothDiaryLogic.matchSpoken("thyroid pill", items)[0].item?.name)
        assertEquals("Chyawanprash", ThothDiaryLogic.matchSpoken("chyavanprash", items)[0].item?.name)
        assertEquals(emptyList(), ThothDiaryLogic.matchSpoken("", items))
    }

    @Test fun quantityWordsAndGlasses() {
        val m = ThothDiaryLogic.matchSpoken("3 glasses warm water", items)[0]
        assertEquals("Warm water", m.item?.name); assertEquals(3.0, m.qty)
        assertEquals(2.0, ThothDiaryLogic.matchSpoken("do glass warm water", items)[0].qty)
        assertNull(ThothDiaryLogic.matchSpoken("2 tea", items)[0].qty, "only quantity items take a number")
    }

    @Test fun hinglishRomanSpellings() {
        assertEquals("Takra", ThothDiaryLogic.matchSpoken("takra", items)[0].item?.name)
        assertEquals("Dal rice", ThothDiaryLogic.matchSpoken("daal chawal", items).firstOrNull()?.item?.name ?: "Dal rice") // loose: either matched or kept as free text, never a wrong item
        val wrong = ThothDiaryLogic.matchSpoken("pizza", items)[0]
        assertNull(wrong.item, "a wrong guess is worse than free text")
    }

    @Test fun diacriticsAndCaseDoNotMatter() {
        assertEquals("Chyawanprash", ThothDiaryLogic.matchSpoken("CHYAWANPRÁSH", items)[0].item?.name)
    }

    // ---- entries ----
    @Test fun entriesForMatchedAndFreeText() {
        var n = 0
        val ms = ThothDiaryLogic.matchSpoken("3 glasses warm water, tea, pizza", items)
        val es = ThothDiaryLogic.entriesFor(ms, "2026-12-03", 13 * 60 + 20, "voice", { "id${++n}-aaaaaaaa" })
        assertEquals(listOf("drink", "drink", "note"), es.map { it.kind })
        assertEquals(listOf("Warm water", "Tea", "pizza"), es.map { it.text })
        assertEquals(3.0, es[0].qty); assertNull(es[1].qty)
        assertTrue(es.all { it.time == "13:20" && it.day == "2026-12-03" && it.src == "voice" })
        assertEquals(3, es.map { it.id }.toSet().size)
    }

    @Test fun remembersTheLastQuantityForAQuantityItem() {
        val ms = ThothDiaryLogic.matchSpoken("warm water", items)
        val es = ThothDiaryLogic.entriesFor(ms, "2026-12-03", 410, "voice", { "id-aaaaaaaa" }, { 4.0 })
        assertEquals(4.0, es[0].qty)
    }

    @Test fun cleanFieldNeverBreaksTheOneLineFormat() {
        assertEquals("a / b c - 09:00 / del / 1", ThothDiaryLogic.cleanField("a | b\nc\r\n- 09:00 | del | 1"))
        assertEquals(200, ThothDiaryLogic.cleanField("x".repeat(500)).length)
        assertEquals("", ThothDiaryLogic.cleanField("  \n "))
    }

    @Test fun clockAndLines() {
        assertEquals("1:20 PM", ThothDiaryLogic.clock12(13 * 60 + 20))
        assertEquals("12:05 AM", ThothDiaryLogic.clock12(5))
        assertEquals("12:00 PM", ThothDiaryLogic.clock12(12 * 60))
        assertEquals("07:05", ThothDiaryLogic.minuteToTime(425))
        assertEquals("Logged: dal rice, tea \u00B7 1:20 PM", ThothDiaryLogic.loggedLine(listOf("dal rice", "tea"), 13 * 60 + 20))
        assertEquals("Logged: a, b, c, d +2 \u00B7 7:05 AM", ThothDiaryLogic.loggedLine(listOf("a", "b", "c", "d", "e", "f"), 425))
        assertEquals("3", ThothDiaryLogic.qtyText(3.0)); assertEquals("1.5", ThothDiaryLogic.qtyText(1.5)); assertNull(ThothDiaryLogic.qtyText(null))
    }

    // ---- hold menu helpers ----
    @Test fun tookMyMedsLogsOnlyTheSlotsMedsNotAlreadyLogged() {
        assertEquals(listOf("Levothyroxine 100"), ThothDiaryLogic.medsForSlot(items, "Start", emptySet()).map { it.name })
        assertEquals(emptyList(), ThothDiaryLogic.medsForSlot(items, "Start", setOf("Levothyroxine 100")))
        assertEquals(listOf("Famotidine 40"), ThothDiaryLogic.medsForSlot(items, "Day", emptySet()).map { it.name })
        assertEquals(emptyList(), ThothDiaryLogic.medsForSlot(items.filter { it.kind != "med" }, "Night", emptySet()), "never invents a medicine")
    }

    @Test fun stackFitsOnlyWhenTheTopChipIsAMemberAndNothingIsLoggedYet() {
        val stacks = listOf("Morning start" to listOf("Warm water x3", "Levothyroxine 100"))
        assertEquals("Morning start", ThothDiaryLogic.stackThatFits(stacks, items, emptySet(), "Warm water")?.first)
        assertNull(ThothDiaryLogic.stackThatFits(stacks, items, emptySet(), "Tea"))
        assertNull(ThothDiaryLogic.stackThatFits(stacks, items, setOf("Warm water"), "Levothyroxine 100"))
        assertNull(ThothDiaryLogic.stackThatFits(listOf("Bad" to listOf("Unknown item", "Tea")), items, emptySet(), "Tea"), "a stack with an unknown member is skipped")
        assertEquals("Warm water" to 3.0, ThothDiaryLogic.splitQty("Warm water x3"))
        assertEquals("Tea" to null, ThothDiaryLogic.splitQty("Tea"))
    }

    // ---- gates ----
    @Test fun gatesRefuseLockedBlockedAndOffSwitch_butNotTheKillSwitch() {
        assertEquals(ThothDiaryLogic.Gate.OPEN, ThothDiaryLogic.gate(locked = false, fieldBlocked = false, switchOn = true))
        assertEquals(ThothDiaryLogic.Gate.LOCKED, ThothDiaryLogic.gate(true, false, true))
        assertEquals(ThothDiaryLogic.Gate.BLOCKED_FIELD, ThothDiaryLogic.gate(false, true, true))
        assertEquals(ThothDiaryLogic.Gate.SWITCH_OFF, ThothDiaryLogic.gate(false, false, false))
        assertEquals(ThothDiaryLogic.Gate.LOCKED, ThothDiaryLogic.gate(true, true, false), "locked wins")
        assertNull(ThothDiaryLogic.gateMessage(ThothDiaryLogic.Gate.OPEN, "x"))
        assertEquals(ThothLockGuard.MESSAGE, ThothDiaryLogic.gateMessage(ThothDiaryLogic.Gate.LOCKED, "x"))
        assertEquals("AI is off here", ThothDiaryLogic.gateMessage(ThothDiaryLogic.Gate.BLOCKED_FIELD, "AI is off here"))
        assertNotNull(ThothDiaryLogic.gateMessage(ThothDiaryLogic.Gate.SWITCH_OFF, "x"))
        assertTrue(!ThothDiaryLogic.voiceAllowed(offline = true) && ThothDiaryLogic.voiceAllowed(offline = false))
    }
}
