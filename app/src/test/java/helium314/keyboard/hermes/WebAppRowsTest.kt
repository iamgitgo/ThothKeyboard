// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.AppRowProfiles.Btn
import helium314.keyboard.hermes.AppRowProfiles.Config
import helium314.keyboard.hermes.AppRowProfiles.Profile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** W1: web-app rows (Astral, GGGP, Mauj, LAJIIIWIBE, Chitragupt) chosen by the one value the Thoth Window helper hands over. */
class WebAppRowsTest {
    private val chrome = "com.android.chrome"
    private fun row(web: String?, c: Config = Config(), pkg: String? = chrome, hidden: Boolean = false) = AppRowProfiles.resolve(pkg, c, hidden, web)

    @Test fun eachWebAppGetsItsOwnRowWithTheApprovedButtons() {
        assertEquals(listOf(Btn.SEARCH_ASTRAL, Btn.BRAND_NAMES, Btn.AI_STAR), row("astral")?.buttons)
        assertEquals(listOf(Btn.NEW_TASK, Btn.TODAY, Btn.SNIPPET, Btn.AI_STAR), row("gggp")?.buttons)
        assertEquals(listOf(Btn.DIARY, Btn.DATE_TIME, Btn.REMIND), row("mauj")?.buttons)
        assertEquals(listOf(Btn.OUTREACH, Btn.ES_EN_AUTO, Btn.CREATOR_BRIEF, Btn.SIGNATURE), row("lajiiiwibe")?.buttons)
        assertEquals(listOf(Btn.SUMMARIZE, Btn.EXPLAIN, Btn.TO_OBSIDIAN, Btn.TO_IDEA), row("chitragupt")?.buttons)
    }

    @Test fun noHelperValueMeansTheNormalChromeRowAsToday() { // lock 6: service off / helper missing = fallback
        assertEquals(Profile.BROWSER, row(null)?.profile)
        assertEquals(Profile.BROWSER, row("")?.profile)
        assertEquals(Profile.BROWSER, row("not-an-app")?.profile)
    }

    @Test fun theHelperValueIsOnlyTrustedInsideChrome() {
        assertEquals(Profile.WHATSAPP, row("astral", pkg = "com.whatsapp")?.profile)
        assertNull(row("astral", pkg = "some.unknown.app"))
        assertNull(AppRowProfiles.webProfileOf(null, "astral"))
    }

    @Test fun gatesStillWin() {
        assertNull(row("astral", hidden = true))                                   // password / banking / locked phone
        assertNull(row("astral", Config(master = false)))                          // master switch
        assertNull(row("astral", AppRowProfiles.withOn(Config(), Profile.ASTRAL, false))) // that app's own switch (no fallback to the Chrome row)
        assertEquals(Profile.GGGP_WEB, row("gggp", AppRowProfiles.withOn(Config(), Profile.ASTRAL, false))?.profile)
    }

    @Test fun profilesAreUniqueAndBounded() {
        val ids = Profile.values().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        Profile.values().forEach { assertTrue(it.buttons.size <= 6, "${it.id} has more than 6 default buttons") }
        Btn.values().map { it.id }.let { assertEquals(it.size, it.toSet().size) }
        Profile.values().filter { it.webId != null }.forEach { assertTrue(it.webId in ThothWindowClient.IDS, it.id) }
        assertEquals(ThothWindowClient.IDS, Profile.values().mapNotNull { it.webId }.toSet())
    }

    @Test fun taskAndIdeaStillAskFirst() { // every button that sends or writes goes through the confirm row
        assertTrue(AppRowProfiles.needsConfirm(Btn.NEW_TASK, false))
        assertTrue(AppRowProfiles.needsConfirm(Btn.NEW_TASK, true))
        assertTrue(AppRowProfiles.needsConfirm(Btn.TO_IDEA, true))
        assertFalse(AppRowProfiles.needsConfirm(Btn.TO_IDEA, false)) // empty new note = same as the Command layer's New idea
        // local / preview-first buttons never confirm
        listOf(Btn.SEARCH_ASTRAL, Btn.BRAND_NAMES, Btn.AI_STAR, Btn.TODAY, Btn.DIARY, Btn.DATE_TIME, Btn.OUTREACH, Btn.ES_EN_AUTO, Btn.CREATOR_BRIEF, Btn.EXPLAIN, Btn.TO_OBSIDIAN)
            .forEach { assertFalse(AppRowProfiles.needsConfirm(it, true), it.id) }
    }

    @Test fun snippetFolderButtonsNameTheirFolder() {
        assertEquals("Brand names", Btn.BRAND_NAMES.folder); assertEquals("Outreach", Btn.OUTREACH.folder); assertEquals("Creator brief", Btn.CREATOR_BRIEF.folder)
        assertNull(Btn.SNIPPET.folder)
    }

    @Test fun savedChoicesRoundTripForWebProfiles() {
        val c = AppRowProfiles.withHidden(AppRowProfiles.withOn(Config(), Profile.CHITRAGUPT, true), Profile.CHITRAGUPT, Btn.EXPLAIN, true)
        val back = AppRowProfiles.parse(AppRowProfiles.serialize(c))
        assertEquals(listOf(Btn.SUMMARIZE, Btn.TO_OBSIDIAN, Btn.TO_IDEA), back.shown(Profile.CHITRAGUPT))
    }

    @Test fun clientOnlyAcceptsTheFiveIds() {
        assertEquals("astral", ThothWindowClient.sanitize(" Astral "))
        assertEquals("lajiiiwibe", ThothWindowClient.sanitize("lajiiiwibe"))
        assertNull(ThothWindowClient.sanitize(null)); assertNull(ThothWindowClient.sanitize("")); assertNull(ThothWindowClient.sanitize("whatsapp")); assertNull(ThothWindowClient.sanitize("astral;drop"))
        assertEquals(5, ThothWindowClient.IDS.size)
        assertNotNull(ThothWindowClient.AUTHORITY)
    }
}
