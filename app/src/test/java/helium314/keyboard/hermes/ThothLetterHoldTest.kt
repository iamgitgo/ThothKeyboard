// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.LetterHoldMachine.Out
import helium314.keyboard.hermes.LetterHoldMachine.Phase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThothLetterHoldTest {
    private val hold = 500L
    private val guard = 350L
    private val slop = 30f
    private fun machine() = LetterHoldMachine(hold, guard, slop)

    /** A pause (no key for a long time), then finger down on a letter at (100, 100). */
    private fun pressed(m: LetterHoldMachine = machine(), t: Long = 10_000, pointer: Int = 0, eligible: Boolean = true): LetterHoldMachine {
        m.down(pointer, t, 100f, 100f, eligible); return m
    }

    // ---------------- hold threshold + cue ----------------

    @Test fun cueAtSeventyPercentThenOpenAtHoldTime() {
        val m = pressed()
        assertEquals(Out.None, m.timer(0, 10_000 + 300))
        assertEquals(Out.Cue, m.timer(0, 10_000 + 350)) // 70% of 500
        assertEquals(Phase.CUE, m.phase)
        assertEquals(Out.None, m.timer(0, 10_000 + 450))
        assertEquals(Out.Open, m.timer(0, 10_000 + 500))
        assertEquals(Phase.OPEN, m.phase)
        assertTrue(m.menuOpenFor(0))
    }

    @Test fun holdTimeSliderRangeAndCueShare() {
        assertEquals(350, ThothLetterLogic.clampHold(100))
        assertEquals(800, ThothLetterLogic.clampHold(5000))
        assertEquals(500, ThothLetterLogic.clampHold(500))
        assertEquals(350L, ThothLetterLogic.cueAfter(500))
        assertEquals(245L, ThothLetterLogic.cueAfter(350))
        assertEquals(560L, ThothLetterLogic.cueAfter(800))
        assertEquals(500, ThothLetterLogic.HOLD_DEFAULT)
    }

    @Test fun releaseBeforeTheHoldTimeIsAPlainTap() {
        val m = pressed()
        assertEquals(Out.None, m.timer(0, 10_000 + 200))
        assertEquals(Out.None, m.up(0, 10_000 + 220, null, true)) // not consumed: the tracker types the letter as always
        assertEquals(Phase.IDLE, m.phase)
    }

    @Test fun releaseDuringTheCueIsAPlainTapAndTheCueGoesAway() {
        val m = pressed()
        m.timer(0, 10_000 + 360)
        assertEquals(Out.Dismiss, m.up(0, 10_000 + 400, null, true))
    }

    @Test fun aLateTimerAfterTheReleaseOpensNothing() {
        val m = pressed()
        m.up(0, 10_000 + 100, null, true)
        assertEquals(Out.None, m.timer(0, 10_000 + 600))
        assertEquals(Phase.IDLE, m.phase)
    }

    // ---------------- fast-typing guard ----------------

    @Test fun anotherKeyJustBeforeMeansPlainTapEvenWhenHeldForever() {
        val m = machine()
        m.down(0, 10_000, 50f, 50f, true); m.up(0, 10_060, null, true)
        m.down(0, 10_200, 100f, 100f, true) // 200 ms after the last key: fast typing
        assertEquals(Phase.DEAD, m.phase)
        assertEquals(Out.None, m.timer(0, 10_200 + 350))
        assertEquals(Out.None, m.timer(0, 10_200 + 500))
        assertEquals(Out.None, m.timer(0, 10_200 + 5_000))
        assertEquals(Out.None, m.up(0, 15_300, null, true))
    }

    @Test fun afterAPauseTheHoldWorksAgain() {
        val m = machine()
        m.down(0, 10_000, 50f, 50f, true); m.up(0, 10_060, null, true)
        m.down(0, 10_060 + 351, 100f, 100f, true) // paused just over the guard
        assertEquals(Phase.PENDING, m.phase)
        assertEquals(Out.Open, m.timer(0, 10_060 + 351 + 500))
    }

    @Test fun guardSeesNonLetterKeysToo() {
        val m = machine()
        m.down(0, 10_000, 500f, 500f, false) // space
        m.up(0, 10_050, null, true)
        m.down(0, 10_200, 100f, 100f, true)
        assertEquals(Phase.DEAD, m.phase)
    }

    @Test fun guardCountsAReleaseToo() {
        val m = machine()
        m.down(0, 10_000, 50f, 50f, true) // held on purpose, no menu (slid away) ...
        m.move(0, 300f, 50f)
        m.up(0, 11_000, null, true)       // ... lifted at 11 000
        m.down(0, 11_100, 100f, 100f, true) // 100 ms after that release
        assertEquals(Phase.DEAD, m.phase)
    }

    @Test fun guardSettingMovesTheLine() {
        val tight = LetterHoldMachine(hold, 150, slop)
        tight.down(0, 10_000, 0f, 0f, true); tight.up(0, 10_030, null, true)
        tight.down(0, 10_200, 100f, 100f, true)
        assertEquals(Phase.PENDING, tight.phase) // 170 ms after the release: past a 150 ms guard
        val loose = LetterHoldMachine(hold, 800, slop)
        loose.down(0, 10_000, 0f, 0f, true); loose.up(0, 10_030, null, true)
        loose.down(0, 10_500, 100f, 100f, true)
        assertEquals(Phase.DEAD, loose.phase)
    }

    @Test fun aSecondFingerKillsTheFirstHold() {
        val m = pressed()
        m.timer(0, 10_000 + 360) // cue showing
        assertEquals(Out.Dismiss, m.down(1, 10_380, 400f, 100f, true))
        assertEquals(Out.None, m.timer(0, 10_000 + 500))
        assertFalse(m.menuOpenFor(0))
    }

    // ---------------- sideways slop = glide / cursor slide ----------------

    @Test fun movingMoreThanTheSlopBeforeTheHoldTimeNeverOpens() {
        val m = pressed()
        assertEquals(Out.None, m.move(0, 120f, 110f)) // wobble, still inside the slop
        assertEquals(Phase.PENDING, m.phase)
        assertEquals(Out.None, m.move(0, 100f + slop + 1, 100f)) // glide
        assertEquals(Phase.DEAD, m.phase)
        assertEquals(Out.None, m.timer(0, 10_000 + 500))
        assertEquals(Out.None, m.timer(0, 10_000 + 900))
    }

    @Test fun movingAfterTheCueShowedTakesTheCueAway() {
        val m = pressed()
        m.timer(0, 10_000 + 360)
        assertEquals(Out.Dismiss, m.move(0, 200f, 100f))
        assertEquals(Out.None, m.timer(0, 10_000 + 500))
    }

    @Test fun verticalDriftPastTheSlopCancelsToo() {
        val m = pressed()
        m.move(0, 100f, 100f + slop + 5)
        assertEquals(Phase.DEAD, m.phase)
    }

    @Test fun smallWobbleKeepsTheHold() {
        val m = pressed()
        for (i in 1..20) m.move(0, 100f + (i % 3), 100f - (i % 2))
        assertEquals(Out.Open, m.timer(0, 10_000 + 500))
    }

    // ---------------- release outcomes ----------------

    private fun opened(): LetterHoldMachine { val m = pressed(); m.timer(0, 10_000 + 350); m.timer(0, 10_000 + 500); return m }

    @Test fun releaseOnAnItemRunsIt() {
        val m = opened()
        assertEquals(Out.Run(2), m.up(0, 10_900, 2, true))
        assertEquals(Phase.IDLE, m.phase)
    }

    @Test fun releaseBackOnTheOriginalKeyTypesTheLetter() {
        val m = opened()
        assertEquals(Out.TypeLetter, m.up(0, 10_700, null, true))
    }

    @Test fun releaseOutsideTheMenuTypesTheLetter() {
        val m = opened()
        m.move(0, 900f, 900f) // no-op once open
        assertEquals(Out.TypeLetter, m.up(0, 10_700, null, true))
    }

    @Test fun releaseOnAGreyedItemRunsNothingAndExplains() {
        val m = opened()
        assertEquals(Out.Blocked, m.up(0, 10_700, 1, false))
    }

    @Test fun cancelNeverRunsAnythingAndDismisses() {
        val m = opened()
        assertEquals(Out.Dismiss, m.cancel())
        assertEquals(Out.None, m.up(0, 10_700, 0, true))
    }

    @Test fun aSecondFingerWhileOpenClosesTheMenuAndTheFirstReleaseIsNotConsumed() {
        val m = opened()
        assertEquals(Out.Dismiss, m.down(1, 10_800, 400f, 100f, true))
        assertEquals(Out.None, m.up(0, 10_900, 1, true)) // owner changed: the tracker types the letter, nothing runs
    }

    @Test fun nonEligibleKeysNeverStartAHold() {
        val m = pressed(eligible = false)
        assertEquals(Phase.IDLE, m.phase)
        assertEquals(Out.None, m.timer(0, 10_000 + 900))
    }

    @Test fun moveAndUpWithoutADownDoNothing() {
        val m = machine()
        assertEquals(Out.None, m.move(0, 1f, 1f))
        assertEquals(Out.None, m.up(0, 5, 0, true))
        assertEquals(Out.None, m.timer(0, 900))
    }

    // ---------------- regressions: normal typing and glide typing ----------------

    @Test fun sixtyCharacterSentenceAtOneTwentyMsNeverOpensAMenu() {
        val m = machine()
        var t = 5_000L
        var opens = 0; var consumed = 0
        repeat(60) { i ->
            m.down(0, t, 100f + i, 100f, true)
            // the glue's timers would fire at 350 and 500 ms; the finger is long gone by then
            for (late in listOf(350L, 500L)) if (t + late > t + 80) { /* released at t+80 */ }
            val o = m.up(0, t + 80, null, true)
            if (o is Out.Run || o == Out.TypeLetter || o == Out.Blocked) consumed++
            // a stray timer from this press ticking after the release must not open anything
            if (m.timer(0, t + 500) == Out.Open) opens++
            t += 120
        }
        assertEquals(0, opens)
        assertEquals(0, consumed)
    }

    @Test fun slowDeliberateTypingStillNeverOpensWhileLettersAreTapped() {
        val m = machine()
        var t = 5_000L
        repeat(30) {
            m.down(0, t, 100f, 100f, true)
            assertEquals(Out.None, m.timer(0, t + 200)) // tapped for 200 ms: nothing yet
            assertEquals(Out.None, m.up(0, t + 200, null, true))
            t += 600
        }
    }

    @Test fun glideAcrossManyKeysNeverOpensAMenuNoMatterHowLongItTakes() {
        val m = pressed()
        var x = 100f
        repeat(40) { x += 25f; m.move(0, x, 100f + (it % 5) * 4) }
        assertEquals(Phase.DEAD, m.phase)
        for (late in listOf(350L, 500L, 800L, 3_000L)) assertEquals(Out.None, m.timer(0, 10_000 + late))
        assertEquals(Out.None, m.up(0, 13_000, null, true)) // not consumed: glide / tap handling is HeliBoard's
    }

    @Test fun twoThumbTypingNeverOpens() {
        val m = machine()
        m.down(0, 20_000, 100f, 100f, true)
        m.down(1, 20_090, 600f, 100f, true) // the other thumb 90 ms later
        assertFalse(m.menuOpenFor(0)); assertFalse(m.menuOpenFor(1))
        assertEquals(Out.None, m.timer(0, 20_500))
        assertEquals(Out.None, m.timer(1, 20_590))
    }

    // ---------------- gating ----------------

    private val onSettings = ThothLetterLogic.Settings(master = true)
    private val S = 'S'.code

    @Test fun masterSwitchIsOffOnTheFirstBuildAndGatesEverything() {
        assertFalse(ThothLetterLogic.Settings().master)
        assertEquals(ThothLetterLogic.Gate.MASTER_OFF, ThothLetterLogic.gate(ThothLetterLogic.Settings(), S, 4, false, false))
    }

    @Test fun openForAMappedLetterInANormalField() {
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(onSettings, S, 4, false, false))
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(onSettings, 's'.code, 4, false, false)) // any case
    }

    @Test fun spareLettersKeepNormalBehaviour() {
        for (c in "BGJQXZ") {
            val items = ThothCommand.itemsFor("", c)
            assertEquals(ThothLetterLogic.Gate.NO_ITEMS, ThothLetterLogic.gate(onSettings, c.code, items.size, false, false), "spare letter $c")
        }
    }

    @Test fun anAssignedSpareLetterBecomesActive() {
        val raw = ThothCommand.addItem("", 'B', "date")
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(onSettings, 'b'.code, ThothCommand.itemsFor(raw, 'B').size, false, false))
    }

    @Test fun spanishModeBringsTheAccentsBackAndSwitchesFeaturesOffThere() {
        assertEquals(ThothLetterLogic.Gate.SPANISH_ACCENTS, ThothLetterLogic.gate(onSettings, 'n'.code, 2, true, false))
        assertEquals(ThothLetterLogic.Gate.SPANISH_ACCENTS, ThothLetterLogic.gate(onSettings, 'a'.code, 1, true, false))
    }

    @Test fun spanishSettingOffKeepsFeatureMenusEvenInSpanishApps() {
        val s = onSettings.copy(accentsInSpanish = false)
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(s, 'n'.code, 2, true, false))
    }

    @Test fun spanishAccentsDefaultIsOn() = assertTrue(ThothLetterLogic.Settings().accentsInSpanish)

    @Test fun passwordPaymentAndBankingFieldsNeverOpen() {
        assertEquals(ThothLetterLogic.Gate.BLOCKED_FIELD, ThothLetterLogic.gate(onSettings, S, 4, false, true))
    }

    @Test fun perLetterSwitchTurnsOneLetterOff() {
        val s = onSettings.copy(offLetters = setOf('S'))
        assertEquals(ThothLetterLogic.Gate.LETTER_OFF, ThothLetterLogic.gate(s, S, 4, false, false))
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(s, 'D'.code, 4, false, false))
    }

    @Test fun nonLettersAreNeverOwned() {
        for (code in listOf('1'.code, ','.code, '.'.code, ' '.code, 0xE1 /* a-acute */, 0xF1 /* n-tilde */, -1, -10065)) {
            assertEquals(ThothLetterLogic.Gate.NOT_A_LETTER, ThothLetterLogic.gate(onSettings, code, 4, false, false), "code $code")
        }
    }

    @Test fun panicOffSwitchesOnlyTheMasterOff() {
        val s = ThothLetterLogic.Settings(master = true, holdMs = 700, guardMs = 500, offLetters = setOf('Q'), accentsInSpanish = false)
        val p = ThothLetterLogic.panicOff(s)
        assertFalse(p.master)
        assertEquals(s.copy(master = false), p)
        assertEquals(ThothLetterLogic.Gate.MASTER_OFF, ThothLetterLogic.gate(p, S, 4, false, false))
    }

    @Test fun offLettersRoundTrip() {
        assertEquals("ABZ", ThothLetterLogic.serializeOff(setOf('Z', 'A', 'B', '3')))
        assertEquals(setOf('A', 'B', 'Z'), ThothLetterLogic.parseOff("abz!"))
        assertEquals(emptySet(), ThothLetterLogic.parseOff(null))
    }

    @Test fun lettersUseTheSharedCommandMapNotACopy() {
        // every letter that has Command-layer items is a letter the hold gate opens for, and vice versa
        val raw = ""
        for (c in ThothCommand.LETTERS) {
            val n = ThothCommand.itemsFor(raw, c).size
            val g = ThothLetterLogic.gate(onSettings, c.code, n, false, false)
            assertEquals(if (n > 0) ThothLetterLogic.Gate.OPEN else ThothLetterLogic.Gate.NO_ITEMS, g, "letter $c")
        }
        // a Command-layer edit shows up at once
        val edited = ThothCommand.hideTile("", 'S')
        assertEquals(ThothLetterLogic.Gate.NO_ITEMS, ThothLetterLogic.gate(onSettings, S, ThothCommand.itemsFor(edited, 'S').size, false, false))
    }

    // ---------------- menu geometry ----------------

    private val d = 3f
    private val screenW = 1080f

    private fun keyAt(x: Float, y: Float) = HoldBox(x, y, x + 100f, y + 150f)

    @Test fun menuSitsAboveTheKeyWithTheFirstItemTouchingIt() {
        val key = keyAt(500f, 1600f)
        val p = ThothLetterLogic.place(key, 3, screenW, 0f, d)
        assertTrue(p.up)
        assertEquals(3, p.items.size)
        assertEquals(key.t, p.items[0].b, 0.5f) // first item reaches the key
        assertTrue(p.items[0].t > p.items[1].t) // first nearest the key, list reads upward
        assertEquals(ThothLetterLogic.ROW_DP * d, p.items[1].b - p.items[1].t, 0.5f) // 48dp rows
    }

    @Test fun menuFlipsBelowAtTheTopEdge() {
        val key = keyAt(500f, 40f)
        val p = ThothLetterLogic.place(key, 5, screenW, 0f, d)
        assertFalse(p.up)
        assertEquals(key.b, p.items[0].t, 0.5f)
    }

    @Test fun menuStaysOnScreenAtBothSideEdges() {
        for (x in listOf(0f, 980f)) {
            val p = ThothLetterLogic.place(keyAt(x, 1600f), 4, screenW, 0f, d)
            assertTrue(p.box.l >= 0f, "left edge for x=$x"); assertTrue(p.box.r <= screenW, "right edge for x=$x")
        }
    }

    @Test fun itemHitTestingUsesTheSidewaysTolerance() {
        val p = ThothLetterLogic.place(keyAt(500f, 1600f), 3, screenW, 0f, d)
        val b = p.items[1]
        val cy = (b.t + b.b) / 2
        assertEquals(1, ThothLetterLogic.itemAt(p.items, (b.l + b.r) / 2, cy, 30f))
        assertEquals(1, ThothLetterLogic.itemAt(p.items, b.l - 10f, cy, 30f)) // just outside sideways, still inside the tolerance
        assertNull(ThothLetterLogic.itemAt(p.items, b.l - 60f, cy, 30f))
        assertNull(ThothLetterLogic.itemAt(p.items, (b.l + b.r) / 2, 2000f, 30f)) // far below the menu = the key area / outside
    }

    @Test fun theKeyItselfIsNotAnItem() {
        val key = keyAt(500f, 1600f)
        val p = ThothLetterLogic.place(key, 3, screenW, 0f, d)
        assertNull(ThothLetterLogic.itemAt(p.items, 550f, 1675f, 30f)) // the middle of the pressed key
    }

    // ---------------- cheat sheet search ----------------

    @Test fun cheatSheetListsLettersAToZWithItems() {
        val rows = ThothCommand.cheatRows("", CmdState(), "")
        assertEquals(rows.map { it.letter }, rows.map { it.letter }.sorted())
        assertTrue(rows.none { it.letter in ThothCommand.SPARE })
        assertNotNull(rows.firstOrNull { it.letter == 'S' })
    }

    @Test fun searchByLetterFeatureNameOrHint() {
        assertEquals(listOf('S'), ThothCommand.cheatRows("", CmdState(), "s").map { it.letter })
        assertTrue(ThothCommand.cheatRows("", CmdState(), "summar").any { it.letter == 'S' })
        assertTrue(ThothCommand.cheatRows("", CmdState(), "YOGA").any { it.letter == 'Y' })
        assertTrue(ThothCommand.cheatRows("", CmdState(), "xyzzy").isEmpty())
    }

    @Test fun cheatSheetFollowsCommandLayerEdits() {
        val raw = ThothCommand.addItem("", 'B', "date")
        assertTrue(ThothCommand.cheatRows(raw, CmdState(), "").any { it.letter == 'B' })
    }
}
