// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.AppRowProfiles.Btn
import helium314.keyboard.hermes.AppRowProfiles.Config
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quick key-height control (12-16) + the app-row confirm gating. Pure logic, no Android. */
class ThothHeightTest {
    private fun near(a: Float, b: Float) = assertEquals(a, b, 1e-4f)

    // ---- steps ----
    @Test fun stepsAreFivePercentMarks() {
        near(0.95f, ThothHeight.step(0.94f, 1))   // the old default is off the grid: + goes to the next mark
        near(0.90f, ThothHeight.step(0.94f, -1))
        near(0.90f, ThothHeight.step(0.85f, 1))
        near(0.80f, ThothHeight.step(0.85f, -1))
        near(1.00f, ThothHeight.step(0.95f, 1))
    }

    @Test fun rangeIs70To120() {
        near(0.70f, ThothHeight.step(0.70f, -1))
        near(1.20f, ThothHeight.step(1.20f, 1))
        near(0.70f, ThothHeight.step(0.72f, -1))
        near(1.20f, ThothHeight.step(1.18f, 1))
        assertFalse(ThothHeight.canStep(0.70f, -1)); assertTrue(ThothHeight.canStep(0.70f, 1))
        assertFalse(ThothHeight.canStep(1.20f, 1)); assertTrue(ThothHeight.canStep(1.20f, -1))
        near(0.70f, ThothHeight.clamp(0.1f)); near(1.20f, ThothHeight.clamp(5f))
    }

    @Test fun walkingUpAndDownNeverLeavesTheRange() {
        var v = 0.94f
        repeat(30) { v = ThothHeight.step(v, 1); assertTrue(v in 0.70f..1.20f) }
        near(1.20f, v)
        repeat(30) { v = ThothHeight.step(v, -1); assertTrue(v in 0.70f..1.20f) }
        near(0.70f, v)
    }

    @Test fun percentIsWhole() { assertEquals(94, ThothHeight.percent(0.94f)); assertEquals(85, ThothHeight.percent(0.85f)); assertEquals(120, ThothHeight.percent(1.2f)) }

    // ---- two remembered sizes ----
    @Test fun rowAppsUseTheirOwnSizeOthersUseThePlainOne() {
        near(0.94f, ThothHeight.scaleFor(false, 0.94f, 1.10f))
        near(1.10f, ThothHeight.scaleFor(true, 0.94f, 1.10f))
        near(0.94f, ThothHeight.scaleFor(true, 0.94f, null)) // no row size set yet: follows the plain size
    }

    @Test fun rowSizeIsSavedInTheRowConfigAndSurvivesAReload() {
        val c = ThothHeight.withRowScale(Config(), 0.90f)
        near(0.90f, AppRowProfiles.parse(AppRowProfiles.serialize(c)).rowScale!!)
        assertEquals(c, AppRowProfiles.parse(AppRowProfiles.serialize(c)))
        assertNull(AppRowProfiles.parse(AppRowProfiles.serialize(Config())).rowScale)
        assertNull(AppRowProfiles.parse(AppRowProfiles.serialize(ThothHeight.withRowScale(c, null))).rowScale) // Reset
        near(1.20f, AppRowProfiles.parse("rowscale=999").rowScale!!) // clamped
        near(0.70f, AppRowProfiles.parse("rowscale=3").rowScale!!)
        assertNull(AppRowProfiles.parse("rowscale=abc").rowScale)
    }

    @Test fun rowSizeDoesNotDisturbTheOtherChoices() {
        val c = AppRowProfiles.withOn(Config(rowScale = 0.9f), AppRowProfiles.Profile.YOUTUBE, true)
        val back = AppRowProfiles.parse(AppRowProfiles.serialize(c))
        assertEquals(c, back)
        assertTrue(back.isOn(AppRowProfiles.Profile.YOUTUBE))
    }

    // ---- "Row adds no height" default OFF + one-time migration ----
    @Test fun freshInstallHasRowAddsNoHeightOff() {
        assertFalse(Config().keepTotalHeight)
        assertFalse(AppRowProfiles.parse(null).keepTotalHeight)
        assertFalse(AppRowProfiles.parse("master=1\n").keepTotalHeight)
    }

    @Test fun migrationTurnsItOffOnceAndOnlyOnce() {
        val old = AppRowProfiles.parse("master=1\nkeep=1\n") // what the phone has today
        assertTrue(old.keepTotalHeight)
        val migrated = ThothHeight.migrateKeepOff(old, alreadyDone = false)
        assertFalse(migrated.keepTotalHeight)
        // after the flag is set the user's own choice is left alone, even when they turn it back on in Settings > App rows
        val userOn = migrated.copy(keepTotalHeight = true)
        assertTrue(ThothHeight.migrateKeepOff(userOn, alreadyDone = true).keepTotalHeight)
    }

    @Test fun withNoCapKeysKeepFullSizeAndTheRowAddsHeight() {
        val d = 1000; val row = 150
        assertEquals((d * 0.94f).toInt(), AppRowProfiles.keysHeightPx(d, 0.94f, row, false))
        assertEquals((d * 1.05f).toInt(), AppRowProfiles.keysHeightPx(d, 1.05f, row, false))
        assertTrue(AppRowProfiles.keysHeightPx(d, 0.94f, row, true) < (d * 0.94f).toInt()) // the old cap is still there when asked for
    }

    // ---- the bar's wording ----
    @Test fun captionNamesTheSizeBeingEdited() {
        assertEquals("Row app", ThothHeight.caption(true))
        assertEquals("Other app", ThothHeight.caption(false))
    }

    // ---- hold / command entries ----
    @Test fun holdQ123AndCommandHHaveAHeightItem() {
        assertEquals(listOf("Number row", "Height"), ThothHold.items(HoldKey.NUMBER_ROW).map { it.label })
        assertTrue(ThothCommand.defaultFor('H')!!.items.contains("height"))
        assertEquals(Act.HEIGHT, ThothCommand.item("height")!!.act)
        assertFalse(ThothCommand.item("height")!!.network)
        assertFalse(ThothCommand.item("height")!!.confirm) // layout only, nothing to confirm
    }

    @Test fun heightIsLayoutOnlySoItWorksWhileLocked() {
        assertNull(ThothLockGuard.refuseAct(true, Act.HEIGHT))
        assertNull(ThothLockGuard.refuseHold(true, ThothHold.HEIGHT))
    }

    // ---- app-row confirm gating (Hermes amendment 12-16) ----
    @Test fun sendToMacAndBuyAlwaysNeedTheConfirmTap() {
        assertTrue(AppRowProfiles.needsConfirm(Btn.SEND_MAC, true)); assertTrue(AppRowProfiles.needsConfirm(Btn.SEND_MAC, false))
        assertTrue(AppRowProfiles.needsConfirm(Btn.BUY, true)); assertTrue(AppRowProfiles.needsConfirm(Btn.BUY, false))
    }

    @Test fun ideaNeedsConfirmOnlyWhenSelectedTextGoesIntoTheNote() {
        assertTrue(AppRowProfiles.needsConfirm(Btn.IDEA, true))
        assertFalse(AppRowProfiles.needsConfirm(Btn.IDEA, false)) // an empty new note, same as the Command layer's New idea
    }

    @Test fun localOrPreviewedButtonsStayOneTap() {
        val oneTap = listOf(Btn.PASTE, Btn.COPY, Btn.COPY_URL, Btn.PASTE_GO, Btn.SNIPPET, Btn.SIGNATURE, Btn.VOICE,
            Btn.REPLY_SAME, Btn.EN_ES, Btn.ES_EN, Btn.EN_ZH, Btn.SUMMARIZE, Btn.ASK_AI, Btn.EMAIL, Btn.TONE, Btn.REMIND, Btn.FOLLOWUP, Btn.TODO_LIST)
        oneTap.forEach { assertFalse(it.name, AppRowProfiles.needsConfirm(it, true)); assertFalse(it.name, AppRowProfiles.needsConfirm(it, false)) }
    }

    @Test fun everyRowButtonIsAccountedFor() {
        val confirm = Btn.values().filter { AppRowProfiles.needsConfirm(it, true) }.toSet()
        assertEquals(setOf(Btn.SEND_MAC, Btn.BUY, Btn.IDEA, Btn.TO_TASK, Btn.NEW_TASK, Btn.TO_IDEA), confirm) // W1: + Task and -> Idea are the same gated actions. A new button that sends or writes must be added here on purpose
    }

    @Test fun builtInRowsThatCarryToMacOrBuyAreGated() {
        val withSend = AppRowProfiles.Profile.values().filter { Btn.SEND_MAC in it.buttons || Btn.BUY in it.buttons }
        assertTrue(withSend.isNotEmpty())
        withSend.forEach { p -> p.buttons.filter { it == Btn.SEND_MAC || it == Btn.BUY }.forEach { assertTrue("${p.id}/${it.id}", AppRowProfiles.needsConfirm(it, false)) } }
    }
}
