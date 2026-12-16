// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.text.InputType
import helium314.keyboard.hermes.AppRowProfiles.Btn
import helium314.keyboard.hermes.AppRowProfiles.Config
import helium314.keyboard.hermes.AppRowProfiles.Profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class RowStore : ThothPrivacy.Store {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(pairs: Map<String, String>) { map.putAll(pairs) }
}

/** App rows: package -> profile, unknown apps, off-by-default apps, blocklist, password fields, saved choices, height rule. */
class AppRowProfilesTest {
    private val cfg = Config()
    private fun row(pkg: String?, c: Config = cfg, hidden: Boolean = false) = AppRowProfiles.resolve(pkg, c, hidden)

    // ---------------- package -> profile ----------------

    @Test fun packagesMapToProfiles() {
        assertEquals(Profile.OBSIDIAN, row("md.obsidian")?.profile)
        assertEquals(Profile.WHATSAPP, row("com.whatsapp")?.profile)
        assertEquals(Profile.WHATSAPP, row("com.whatsapp.w4b")?.profile)
        assertEquals(Profile.TELEGRAM, row("org.telegram.messenger")?.profile)
        assertEquals(Profile.BROWSER, row("org.mozilla.fenix")?.profile) // Firefox Nightly 163.0a1 on the S26
        assertEquals(Profile.BROWSER, row("com.android.chrome")?.profile)
        assertEquals(Profile.INSTAGRAM, row("com.instagram.android")?.profile)
        assertEquals(Profile.EMAIL, row("com.google.android.gm")?.profile)
        assertEquals(Profile.EMAIL, row("net.thunderbird.android")?.profile)
    }

    @Test fun defaultButtonsFollowTheApprovedDesign() {
        assertEquals(listOf(Btn.REPLY_SAME, Btn.EN_ES, Btn.SUMMARIZE, Btn.SNIPPET, Btn.VOICE, Btn.IDEA), row("com.whatsapp")!!.buttons)
        assertEquals(row("com.whatsapp")!!.buttons, row("org.telegram.messenger")!!.buttons)
        assertEquals(listOf(Btn.PASTE_GO, Btn.COPY_URL, Btn.SEND_MAC, Btn.ASK_AI, Btn.IDEA, Btn.SNIPPET), row("org.mozilla.fenix")!!.buttons)
        assertEquals(listOf(Btn.EMAIL, Btn.TONE, Btn.EN_ZH, Btn.SIGNATURE, Btn.SNIPPET, Btn.IDEA), row("com.google.android.gm")!!.buttons)
        assertEquals(listOf(Btn.REPLY_SAME, Btn.EN_ES, Btn.ES_EN, Btn.SNIPPET, Btn.IDEA, Btn.VOICE), row("com.instagram.android")!!.buttons)
        Profile.values().forEach { assertTrue(it.buttons.size <= 6, "${it.id} has more than 6 default buttons") }
    }

    // ---- R1: Call Notes row (the only app-specific row; web apps wait for a detection method) ----
    @Test fun callNotesGetsItsOwnRow() {
        val r = row("com.iamgitgo.callnotes")!!
        assertEquals(Profile.CALLNOTES, r.profile)
        assertEquals(listOf(Btn.FOLLOWUP, Btn.TODO_LIST, Btn.REMIND, Btn.TO_TASK), r.buttons)
        assertTrue(AppRowProfiles.needsConfirm(Btn.TO_TASK, false)) // sends a task: confirm tap always
        assertFalse(AppRowProfiles.needsConfirm(Btn.FOLLOWUP, false)) // preview bar, nothing sent
    }

    @Test fun otherOwnAppsGetNoRowYet() {
        listOf("com.iamgitgo.astralcam", "org.chromium.webapk.a7e05587cea2332ab_v2").forEach { assertNull(row(it), it) }
    }

    @Test fun callNotesButtonsSurviveSaveAndLoad() {
        val c = AppRowProfiles.withHidden(AppRowProfiles.Config(), Profile.CALLNOTES, Btn.REMIND, true)
        val back = AppRowProfiles.parse(AppRowProfiles.serialize(c))
        assertEquals(listOf(Btn.FOLLOWUP, Btn.TODO_LIST, Btn.TO_TASK), back.shown(Profile.CALLNOTES))
    }

    @Test fun obsidianKeepsItsOwnChips() {
        val r = row("md.obsidian")!!
        assertTrue(r.profile.custom)
        assertTrue(r.buttons.isEmpty()) // the Phase 4 chips are drawn by the existing row, not from this list
    }

    // ---------------- unknown apps and the generic row ----------------

    @Test fun unknownAppsGetNoRow() {
        assertNull(row("com.example.notes"))
        assertNull(row(null))
        assertNull(row(""))
    }

    @Test fun genericRowOnlyForAppsTheUserAdded() {
        val c = AppRowProfiles.withGenericApp(cfg, "com.example.notes", true)
        val r = row("com.example.notes", c)!!
        assertEquals(Profile.GENERIC, r.profile)
        assertEquals(listOf(Btn.IDEA, Btn.SNIPPET, Btn.REMIND), r.buttons)
        assertNull(row("com.example.other", c))
        assertNull(row("com.example.notes", AppRowProfiles.withGenericApp(c, "com.example.notes", false)))
    }

    @Test fun genericAppNameIsChecked() {
        assertEquals(cfg, AppRowProfiles.withGenericApp(cfg, "bad name!", true))
        assertEquals(cfg, AppRowProfiles.withGenericApp(cfg, "", true))
    }

    // ---------------- off-by-default apps ----------------

    @Test fun youtubeAndAmazonAreOffUntilEnabled() {
        assertNull(row("com.google.android.youtube"))
        assertNull(row("com.amazon.mShop.android.shopping"))
        val on = AppRowProfiles.withOn(AppRowProfiles.withOn(cfg, Profile.YOUTUBE, true), Profile.AMAZON, true)
        assertEquals(listOf(Btn.PASTE, Btn.IDEA, Btn.SEND_MAC, Btn.SUMMARIZE, Btn.SNIPPET), row("com.google.android.youtube", on)!!.buttons)
        assertEquals(listOf(Btn.PASTE, Btn.COPY, Btn.EN_ZH, Btn.BUY), row("com.amazon.mShop.android.shopping", on)!!.buttons)
    }

    @Test fun perAppSwitchTurnsARowOff() {
        assertNull(row("com.whatsapp", AppRowProfiles.withOn(cfg, Profile.WHATSAPP, false)))
        assertNotNull(row("org.telegram.messenger", AppRowProfiles.withOn(cfg, Profile.WHATSAPP, false)))
    }

    @Test fun masterSwitchTurnsEverythingOff() {
        val off = cfg.copy(master = false)
        assertNull(row("com.whatsapp", off)); assertNull(row("md.obsidian", off))
        assertNull(row("com.example.notes", AppRowProfiles.withGenericApp(off, "com.example.notes", true)))
    }

    // ---------------- blocklist, password fields, locked phone ----------------

    @Test fun bankingAppsHideTheRow() {
        val s = RowStore()
        val reason = AppRowProfiles.hideReason(s, "com.chase.sig.android", InputType.TYPE_CLASS_TEXT, null, null, null, false)
        assertNotNull(reason)
        assertNull(row("com.chase.sig.android")) // no profile for banks anyway
        // even a profiled app is hidden when the gate says so
        assertNull(row("com.whatsapp", hidden = reason != null))
    }

    @Test fun userAddedBlocklistEntryHidesAProfiledApp() {
        val s = RowStore()
        ThothAppBlock.add(s, "com.whatsapp")
        val reason = AppRowProfiles.hideReason(s, "com.whatsapp", InputType.TYPE_CLASS_TEXT, null, null, null, false)
        assertNotNull(reason)
        assertNull(row("com.whatsapp", hidden = true))
    }

    @Test fun passwordAndPaymentFieldsHideTheRow() {
        val s = RowStore()
        val pw = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertNotNull(AppRowProfiles.hideReason(s, "com.whatsapp", pw, null, null, null, false))
        assertNotNull(AppRowProfiles.hideReason(s, "com.whatsapp", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, null, null, null, false))
        assertNotNull(AppRowProfiles.hideReason(s, "com.whatsapp", InputType.TYPE_CLASS_TEXT, "Card number", null, null, false))
        assertNull(AppRowProfiles.hideReason(s, "com.whatsapp", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, "Message", null, null, false))
    }

    @Test fun lockedPhoneHidesTheRow() {
        assertNotNull(AppRowProfiles.hideReason(RowStore(), "com.whatsapp", InputType.TYPE_CLASS_TEXT, null, null, null, true))
    }

    @Test fun ordinaryChatFieldKeepsTheRow() {
        assertNull(AppRowProfiles.hideReason(RowStore(), "com.whatsapp", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, "Message", null, null, false))
    }

    // ---------------- saved choices ----------------

    @Test fun hideReorderAddRemoveReset() {
        var c = cfg
        c = AppRowProfiles.withHidden(c, Profile.WHATSAPP, Btn.VOICE, true)
        assertFalse(Btn.VOICE in row("com.whatsapp", c)!!.buttons)
        assertTrue(Btn.VOICE in c.list(Profile.WHATSAPP)) // still listed in Settings so it can be shown again
        c = AppRowProfiles.withMove(c, Profile.WHATSAPP, Btn.IDEA, -5)
        assertEquals(Btn.IDEA, row("com.whatsapp", c)!!.buttons.first())
        c = AppRowProfiles.withMove(c, Profile.WHATSAPP, Btn.IDEA, +1)
        assertEquals(Btn.IDEA, row("com.whatsapp", c)!!.buttons[1])
        c = AppRowProfiles.withAdd(c, Profile.WHATSAPP, Btn.BUY)
        assertEquals(Btn.BUY, row("com.whatsapp", c)!!.buttons.last())
        c = AppRowProfiles.withAdd(c, Profile.WHATSAPP, Btn.BUY) // no duplicates
        assertEquals(1, c.list(Profile.WHATSAPP).count { it == Btn.BUY })
        c = AppRowProfiles.withRemove(c, Profile.WHATSAPP, Btn.BUY)
        assertFalse(Btn.BUY in c.list(Profile.WHATSAPP))
        c = AppRowProfiles.withReset(c, Profile.WHATSAPP)
        assertEquals(row("com.whatsapp")!!.buttons, row("com.whatsapp", c)!!.buttons)
        // another profile never changes
        assertEquals(row("org.telegram.messenger")!!.buttons, row("org.telegram.messenger", AppRowProfiles.withHidden(cfg, Profile.WHATSAPP, Btn.IDEA, true))!!.buttons)
    }

    @Test fun rowIsCappedAtEightButtons() {
        var c = cfg
        Btn.values().forEach { c = AppRowProfiles.withAdd(c, Profile.WHATSAPP, it) }
        assertEquals(AppRowProfiles.MAX_BUTTONS, c.list(Profile.WHATSAPP).size)
    }

    @Test fun allButtonsHiddenMeansNoRow() {
        var c = cfg
        Profile.INSTAGRAM.buttons.forEach { c = AppRowProfiles.withHidden(c, Profile.INSTAGRAM, it, true) }
        assertNull(row("com.instagram.android", c))
    }

    @Test fun saveAndLoadRoundTrip() {
        var c = cfg.copy(master = false, keepTotalHeight = false)
        c = AppRowProfiles.withOn(c, Profile.YOUTUBE, true)
        c = AppRowProfiles.withHidden(c, Profile.EMAIL, Btn.TONE, true)
        c = AppRowProfiles.withMove(c, Profile.EMAIL, Btn.IDEA, -3)
        c = AppRowProfiles.withGenericApp(c, "com.example.notes", true)
        val back = AppRowProfiles.parse(AppRowProfiles.serialize(c))
        assertEquals(c, back)
    }

    // ---------------- row position ----------------

    @Test fun rowPositionDefaultsToAbove() {
        assertTrue(Config().rowAbove)
        assertTrue(AppRowProfiles.parse("master=1\nkeep=1\n").rowAbove) // old saves without a pos line = above
        assertTrue(AppRowProfiles.parse(null).rowAbove)
    }

    @Test fun rowPositionSwitchesAndPersists() {
        val below = cfg.copy(rowAbove = false)
        assertFalse(AppRowProfiles.parse(AppRowProfiles.serialize(below)).rowAbove)
        val back = AppRowProfiles.parse(AppRowProfiles.serialize(below)).copy(rowAbove = true)
        assertTrue(AppRowProfiles.parse(AppRowProfiles.serialize(back)).rowAbove)
        assertEquals(below, AppRowProfiles.parse(AppRowProfiles.serialize(below)))
        assertFalse(AppRowProfiles.parse("pos=below").rowAbove)
        assertTrue(AppRowProfiles.parse("pos=rubbish").rowAbove)
    }

    @Test fun rowPositionDoesNotChangeTheRowOrHeight() {
        val a = row("com.whatsapp", cfg)!!; val b = row("com.whatsapp", cfg.copy(rowAbove = false))!!
        assertEquals(a.buttons, b.buttons)
        assertNull(row("com.whatsapp", cfg.copy(rowAbove = false, master = false)))
    }

    @Test fun brokenSavedTextFallsBackToDefaults() {
        assertEquals(Config(), AppRowProfiles.parse(null))
        assertEquals(Config(), AppRowProfiles.parse(""))
        val c = AppRowProfiles.parse("p|nothing|1|x|y\nrubbish\np|whatsapp|1|nope,idea|-\n")
        assertEquals(listOf(Btn.IDEA), c.list(Profile.WHATSAPP)) // unknown ids dropped, known kept
        assertTrue(c.master)
    }

    // ---------------- height rule ----------------

    @Test fun noRowMeansPlainScale() {
        assertEquals((205 * 0.94f).toInt(), AppRowProfiles.keysHeightPx(205, 0.94f, 0, true))
    }

    @Test fun rowAddsNoNetHeightAtTheDefault() {
        val d = 205 * 3 // px at density 3 -> 615; row 38 dp = 114 px
        val row = AppRowProfiles.ROW_DP * 3
        val keys = AppRowProfiles.keysHeightPx(d, AppRowProfiles.DEFAULT_HEIGHT_SCALE, row, true)
        assertTrue(keys + row <= d, "keys $keys + row $row must be <= old total $d")
        assertTrue(keys >= (d * AppRowProfiles.FLOOR_SCALE).toInt())
    }

    @Test fun rowCanAddHeightWhenAskedTo() {
        val d = 615; val row = 114
        assertEquals((d * 0.94f).toInt(), AppRowProfiles.keysHeightPx(d, 0.94f, row, false))
    }

    @Test fun smallSliderValueIsNeverRaisedByTheRow() {
        val d = 615; val row = 114
        assertEquals((d * 0.75f).toInt(), AppRowProfiles.keysHeightPx(d, 0.75f, row, true).coerceAtMost((d * 0.75f).toInt()))
        assertTrue(AppRowProfiles.keysHeightPx(d, 0.75f, row, true) <= (d * 0.75f).toInt())
    }

    @Test fun floorStopsAnExtremeShrink() {
        assertEquals((1000 * AppRowProfiles.FLOOR_SCALE).toInt(), AppRowProfiles.keysHeightPx(1000, 1.0f, 600, true))
    }
}
