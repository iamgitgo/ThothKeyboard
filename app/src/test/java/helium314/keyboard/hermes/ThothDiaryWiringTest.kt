// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class DiaryFakeStore : ThothPrivacy.Store {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(pairs: Map<String, String>) { map.putAll(pairs) }
}

/** Diary D3: strip icon, hold menu, lock / switch gates, privacy row, Mac answers, hook list. */
@RunWith(RobolectricTestRunner::class)
class ThothDiaryWiringTest {
    private val store = DiaryFakeStore()
    @Before fun setUp() { ThothPrivacy.attachStore(store); ThothPrivacy.today = { "2026-12-03" } }
    @After fun tearDown() { ThothPrivacy.attachStore(null) }

    private fun src(p: String) = File("src/main/java/helium314/keyboard/$p").readText()

    // ---- strip ----
    @Test fun diaryIconSitsBeforeTheIdeaBulbAndHasItsOwnCode() {
        val ids = ThothLayout.ITEMS.map { it.id }
        assertEquals(ids.indexOf("idea") - 1, ids.indexOf("diary"))
        val item = ThothLayout.ITEMS.first { it.id == "diary" }
        assertEquals("Diary", item.description); assertEquals(KeyCode.HERMES_DIARY, item.code); assertNull(item.label)
        assertEquals(-10069, KeyCode.HERMES_DIARY)
        assertEquals(ThothLayout.ITEMS.size, ThothLayout.ITEMS.map { it.code }.toSet().size, "no key code is reused")
    }

    @Test fun s26StripStillFitsEveryIconIncludingSend() {
        assertTrue(ThothLayout.fits(384.0)); assertEquals(ThothLayout.ITEMS.map { it.id }, ThothLayout.visibleItems(384.0).map { it.id })
    }

    @Test fun theCodeReachesTheControllerAndTheIconHasAHoldAndADrawable() {
        assertTrue(src("keyboard/KeyboardActionListenerImpl.kt").contains("KeyCode.HERMES_DIARY"))
        assertTrue(src("keyboard/internal/keyboard_parser/floris/KeyCode.kt").contains("HERMES_DIARY, \n") || src("keyboard/internal/keyboard_parser/floris/KeyCode.kt").contains("HERMES_DIARY,"))
        val strip = src("hermes/ThothIconStrip.kt")
        assertTrue(strip.contains("HoldKey.DIARY") && strip.contains("thoth_ic_diary") && strip.contains("\"diary\""))
        assertTrue(File("src/main/res/drawable/thoth_ic_diary.xml").isFile)
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("ThothDiarySyncService"))
    }

    // ---- hold menu ----
    @Test fun holdMenuIsMedsSameMealFeelingOpenDiary_noneIsANetworkItem() {
        val items = ThothHold.items(HoldKey.DIARY)
        assertEquals(listOf("Took my meds", "Same as last meal", "Feeling", "Open Diary (Mauj)"), items.map { it.label })
        assertTrue(items.none { it.network }, "logging is local; the kill switch never greys these")
        assertEquals("hold_diary", ThothHold.prefKey(HoldKey.DIARY))
        assertTrue(ThothHold.isOn({ null }, HoldKey.DIARY), "on by default")
    }

    @Test fun lockedPhoneRefusesEveryDiaryHold() {
        for (id in listOf(ThothHold.DIARY_MEDS, ThothHold.DIARY_SAME, ThothHold.DIARY_FEELING, ThothHold.DIARY_OPEN))
            assertEquals(ThothLockGuard.MESSAGE, ThothLockGuard.refuseHold(true, id), id)
        assertNull(ThothLockGuard.refuseHold(false, ThothHold.DIARY_MEDS))
    }

    @Test fun controllerRoutesTheFourHoldItems() {
        val c = src("hermes/HermesController.kt")
        assertTrue(c.contains("ThothHold.DIARY_MEDS, ThothHold.DIARY_SAME, ThothHold.DIARY_FEELING, ThothHold.DIARY_OPEN"))
        assertTrue(c.contains("ThothDiaryUi.close()"), "another row, a field change or a close always closes the chip rows")
    }

    // ---- privacy ----
    @Test fun diaryIsAPrivacyRowAndCountedPerCall() {
        assertEquals("Diary", ThothPrivacy.Feature.DIARY.label)
        val row = ThothPrivacy.rows("http://100.64.1.2:8651").first { it.feature == ThothPrivacy.Feature.DIARY }
        assertEquals("100.64.1.2", row.host)
        ThothPrivacy.begin(ThothPrivacy.Feature.DIARY).end()
        assertEquals(1, ThothPrivacy.callsToday(ThothPrivacy.Feature.DIARY))
    }

    @Test fun killSwitchStopsTheDiaryNetworkPathButNotLogging() {
        ThothPrivacy.setOffline(true)
        assertTrue(runCatching { ThothPrivacy.begin(ThothPrivacy.Feature.DIARY) }.isFailure, "no diary call while offline")
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.DIARY))
        assertEquals(ThothDiaryLogic.Gate.OPEN, ThothDiaryLogic.gate(false, false, true), "the gate for tapping a chip does not look at the kill switch")
        val s = src("hermes/ThothDiary.kt")
        assertTrue(s.contains("ThothPrivacy.begin(ThothPrivacy.Feature.DIARY)"), "both Mac calls go through the gate")
        // D7 added two callers of the same gated http(): the tick event in sendItem and macChips (the ARK strip). Still no other path to the Mac.
        assertEquals(5, Regex("""\bhttp\(""").findAll(s).count(), "the definition + sendItem (entry/del) + sendItem (tick) + pull + macChips: the only paths to the Mac")
    }

    @Test fun masterSwitchDefaultsOnAndIsStoredAsOneFlag() {
        assertTrue(ThothDiary.switchOn())
        ThothDiary.setSwitch(false)
        assertFalse(ThothDiary.switchOn()); assertEquals("0", store.map["diary_on"])
        ThothDiary.setSwitch(true); assertTrue(ThothDiary.switchOn())
    }

    // ---- Mac answers ----
    @Test fun parsesTheLineNumberFromSavedAndDuplicate() {
        assertEquals(7, ThothDiary.parseLine("""{"ok":true,"saved":[{"id":"a-aaaaaaaa","line":7}],"duplicate":[],"deleted":0}""", "a-aaaaaaaa"))
        assertEquals(3, ThothDiary.parseLine("""{"ok":true,"saved":[],"duplicate":[{"id":"a-aaaaaaaa","line":3}],"deleted":0}""", "a-aaaaaaaa"))
        assertNull(ThothDiary.parseLine("""{"ok":true,"saved":[],"duplicate":[],"deleted":1}""", "a-aaaaaaaa"))
        assertNull(ThothDiary.parseLine("not json", "x"))
        assertNull(ThothDiary.parseLine("""{"saved":[{"id":"other","line":9}]}""", "a-aaaaaaaa"))
    }

    @Test fun parsesTheHistoryAnswer() {
        val p = ThothDiary.parsePull("""{"ok":true,"end":"2026-12-03","days":21,
            "items":[{"name":"Warm water","kind":"drink","slot":"Start","unit":"glasses"},{"name":"Levothyroxine 100","kind":"med","slot":"Start","aliases":["thyroid pill","thyroid"]}],
            "stacks":[{"name":"Morning start","items":["Warm water x3","Levothyroxine 100"]}],
            "log":[{"day":"2026-12-02","minute":425,"item":"Levothyroxine 100"},{"day":"2026-12-02","minute":410,"item":"Warm water","qty":3}]}""")
        assertNotNull(p)
        assertEquals(listOf("Warm water", "Levothyroxine 100"), p.items.map { it.name })
        assertEquals("glasses", p.items[0].unit); assertEquals(listOf("thyroid pill", "thyroid"), p.items[1].aliases)
        assertEquals("Morning start" to listOf("Warm water x3", "Levothyroxine 100"), p.stacks.single())
        assertEquals(3.0, p.log[1].qty); assertNull(p.log[0].qty)
        assertNull(ThothDiary.parsePull("""{"ok":true}"""), "a broken answer never replaces the copy")
    }

    // ---- documentation ----
    @Test fun everyCoreFileTouchedIsListedInTheHooksDoc() {
        val doc = File("../docs/HELIBOARD-HOOKS.md").takeIf { it.isFile } ?: File("docs/HELIBOARD-HOOKS.md")
        if (!doc.isFile) return
        val t = doc.readText()
        for (f in listOf("KeyCode.kt", "KeyboardActionListenerImpl.kt")) assertTrue(t.contains(f) && t.contains("Diary"), f)
    }
}
