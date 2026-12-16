// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** J1: the approved letter map for app places, the launch-intent builder and the Jump back list (all pure). */
class ThothAppsTest {
    private fun labels(letter: Char) = ThothCommand.itemsFor("", letter).map { ThothCommand.labelFor(it, CmdState()) }

    // ---------------- the approved map ----------------

    @Test fun newItemsSitUnderTheirOwnFirstLetterAtTheBottom() {
        assertEquals(listOf("Brands \u00B7 Astral", "Brands \u00B7 GGGP"), labels('B'))
        assertEquals(listOf("Calendar \u00B7 Mauj", "Call Notes"), labels('C').takeLast(2))
        assertEquals("Diary \u00B7 Mauj", labels('D').last())
        assertEquals(listOf("Goals \u00B7 GGGP"), labels('G'))
        assertEquals(listOf("Influencers \u00B7 Astral", "Influencers \u00B7 LAJIIIWIBE"), labels('I').takeLast(2))
        assertEquals(listOf("Library \u00B7 Astral", "Loops \u00B7 GGGP"), labels('L').takeLast(2))
        assertEquals("Market \u00B7 Astral", labels('M').last())
        assertEquals("Occasions \u00B7 Astral", labels('O').last())
        assertEquals(listOf("Packaging \u00B7 Astral", "Products \u00B7 Astral", "Projects \u00B7 GGGP"), labels('P').takeLast(3))
        assertEquals("Today \u00B7 GGGP", labels('T').last())
    }

    @Test fun everyPlaceStartsWithTheLetterItSitsUnder() {
        for (t in ThothCommand.DEFAULTS) for (id in t.items) {
            val p = ThothApps.place(id) ?: continue
            assertEquals(t.letter, p.place.first().uppercaseChar(), "${p.label} sits on ${t.letter}")
        }
    }

    @Test fun existingItemsStayAndKeepTheirOrder() {
        assertEquals(listOf("idea", "idea_bar", "idea_field", "isha"), ThothCommand.idsFor("", 'I').take(4))
        assertEquals(listOf("zh", "zh_en", "clean", "calc", "currency"), ThothCommand.idsFor("", 'C').take(5))
        assertEquals(listOf("pinned", "project_note"), ThothCommand.idsFor("", 'P').take(2))
        assertEquals(listOf("find", "lang"), ThothCommand.idsFor("", 'L').take(2))
        assertEquals(listOf("send_mac", "mac_clips"), ThothCommand.idsFor("", 'M').take(2))
        assertEquals(listOf("photo"), ThothCommand.idsFor("", 'O').take(1))
        assertEquals(listOf("translate_copied", "telegram", "templates"), ThothCommand.idsFor("", 'T').take(3))
    }

    @Test fun everyPlaceIsInTheMapOnceAndInTheCatalog() {
        val inMap = ThothCommand.DEFAULTS.flatMap { it.items }.filter { ThothApps.isPlaceId(it) }
        assertEquals(ThothApps.PLACES.map { it.id }.sorted(), inMap.sorted())
        for (p in ThothApps.PLACES) assertEquals(Act.APP_GO, ThothCommand.item(p.id)?.act)
    }

    @Test fun commandLayerAndLetterHoldShareTheOneMap() {
        // the letter holds read ThothCommand.resolve(): same object the Command layer uses
        val resolved = ThothCommand.resolve("")
        assertEquals(listOf("go_brands_astral", "go_brands_gggp"), resolved.getValue('B').map { it.id })
        assertTrue(ThothCommand.isActive("", 'J') && ThothCommand.isActive("", 'G'))
    }

    @Test fun removingAnItemInSettingsWorksAndNeverTouchesTheDefaultsList() {
        val raw = ThothCommand.removeItem("", 'I', "go_influencers_astral")
        assertFalse("go_influencers_astral" in ThothCommand.idsFor(raw, 'I'))
        assertTrue("go_influencers_lajiiiwibe" in ThothCommand.idsFor(raw, 'I'))
        assertTrue("go_influencers_astral" in ThothCommand.idsFor("", 'I'))
    }

    // ---------------- launch intent builder ----------------

    @Test fun webApkPlacesLaunchTheExplicitWebApkComponentWithTheUrl() {
        val l = assertNotNull(ThothApps.launchFor(ThothApps.place("go_brands_astral")!!, null))
        assertEquals(ThothApps.ACTION_VIEW, l.action)
        assertEquals("org.chromium.webapk.a7e05587cea2332ab_v2", l.pkg)
        assertEquals("org.chromium.webapk.shell_apk.h2o.H2OTransparentLauncherActivity", l.cls)
        assertEquals("https://mac-studio.tail06b7db.ts.net:8446/?destination=brands", l.uri)
        assertFalse(l.categoryLauncher)
    }

    @Test fun eachAppUsesItsOwnPackageAndUrl() {
        fun u(id: String) = ThothApps.launchFor(ThothApps.place(id)!!, null)!!
        assertEquals("org.chromium.webapk.a683e10f22b116ba3_v2", u("go_goals_gggp").pkg)
        assertEquals("https://mac-studio.tail06b7db.ts.net/#goals", u("go_goals_gggp").uri)
        assertEquals("https://mac-studio.tail06b7db.ts.net/#loops", u("go_loops_gggp").uri)
        assertEquals("https://mac-studio.tail06b7db.ts.net/#projects", u("go_projects_gggp").uri)
        assertEquals("https://mac-studio.tail06b7db.ts.net/#brands", u("go_brands_gggp").uri)
        assertEquals("https://mac-studio.tail06b7db.ts.net/#today", u("go_today_gggp").uri)
        assertEquals("org.chromium.webapk.a2a3a3af1fd97569c_v2", u("go_diary_mauj").pkg)
        assertEquals("https://mac-studio.tail06b7db.ts.net:8447/index.html#/diary?quick=1", u("go_diary_mauj").uri)
        assertEquals("org.chromium.webapk.a5f906cfda0e6d15f_v2", u("go_influencers_lajiiiwibe").pkg)
        assertEquals("https://mac-studio.tail06b7db.ts.net:8448/?go=creators", u("go_influencers_lajiiiwibe").uri)
        assertEquals("https://mac-studio.tail06b7db.ts.net:8446/?destination=packaging_production", u("go_packaging_astral").uri)
    }

    @Test fun nativeCallNotesLaunchesItsMainActivityNotAUrl() {
        val l = assertNotNull(ThothApps.launchFor(ThothApps.place("go_call_notes")!!, "ignored"))
        assertEquals(ThothApps.ACTION_MAIN, l.action)
        assertEquals("com.iamgitgo.callnotes", l.pkg)
        assertEquals("com.iamgitgo.callnotes.ui.MainActivity", l.cls)
        assertNull(l.uri)
        assertTrue(l.categoryLauncher)
    }

    @Test fun selectedTextBecomesTheSearchOnlyWhereThePlaceHasSearch() {
        val lib = ThothApps.place("go_library_astral")!!
        assertEquals("https://mac-studio.tail06b7db.ts.net:8446/?destination=library&search=gold%20foil%20%26%20box", ThothApps.launchFor(lib, "  gold foil &\n box ")!!.uri)
        // no selection / blank selection: plain URL
        assertEquals("https://mac-studio.tail06b7db.ts.net:8446/?destination=library", ThothApps.launchFor(lib, null)!!.uri)
        assertEquals("https://mac-studio.tail06b7db.ts.net:8446/?destination=library", ThothApps.launchFor(lib, "   ")!!.uri)
        // places without a search param ignore the selection
        for (id in listOf("go_brands_astral", "go_products_astral", "go_goals_gggp", "go_diary_mauj", "go_influencers_lajiiiwibe")) {
            val p = ThothApps.place(id)!!
            assertEquals(ThothApps.launchFor(p, null)!!.uri, ThothApps.launchFor(p, "secret text")!!.uri, id)
        }
    }

    @Test fun theQueryIsOneShortLine() {
        assertEquals(ThothApps.MAX_QUERY, ThothApps.cleanQuery("x".repeat(500))!!.length)
        assertNull(ThothApps.cleanQuery(null))
        assertEquals("a b", ThothApps.cleanQuery("a\t\n b"))
    }

    // ---------------- Jump back ----------------

    @Test fun jumpListKeepsTheLastThreeNewestFirstWithoutDuplicates() {
        var raw = ""
        raw = ThothApps.pushRecent(raw, "go_brands_astral")
        raw = ThothApps.pushRecent(raw, "go_goals_gggp")
        assertEquals("go_goals_gggp,go_brands_astral", raw)
        raw = ThothApps.pushRecent(raw, "go_brands_astral") // re-open moves it to the front
        assertEquals("go_brands_astral,go_goals_gggp", raw)
        raw = ThothApps.pushRecent(raw, "go_loops_gggp")
        raw = ThothApps.pushRecent(raw, "go_today_gggp")
        assertEquals("go_today_gggp,go_loops_gggp,go_brands_astral", raw) // only 3 kept
    }

    @Test fun jumpListIgnoresUnknownIdsAndGarbage() {
        assertEquals("", ThothApps.pushRecent("", "ask"))
        assertEquals("go_goals_gggp", ThothApps.pushRecent("zzz,,ask", "go_goals_gggp"))
        assertEquals(emptyList(), ThothApps.parseRecent(null))
    }

    @Test fun jumpItemsShowTheRecentPlaceNamesNewestFirst() {
        val s = CmdState(jumpRaw = "go_goals_gggp,go_brands_astral")
        val items = ThothCommand.itemsFor("", 'J')
        assertEquals(3, items.size) // the menu always has the three slots
        assertEquals("Goals \u00B7 GGGP", ThothCommand.labelFor(items[0], s))
        assertEquals("Brands \u00B7 Astral", ThothCommand.labelFor(items[1], s))
        assertTrue(ThothCommand.labelFor(items[2], s).contains("empty"))
        assertEquals("go_goals_gggp", ThothApps.jumpTarget(s.jumpRaw, "jump_1")?.id)
        assertEquals("go_brands_astral", ThothApps.jumpTarget(s.jumpRaw, "jump_2")?.id)
        assertNull(ThothApps.jumpTarget(s.jumpRaw, "jump_3"))
        assertNull(ThothApps.jumpTarget(s.jumpRaw, "go_goals_gggp"))
    }

    // ---------------- gates ----------------

    @Test fun lockedPhoneRefusesEveryAppJump() {
        assertNotNull(ThothLockGuard.refuseAct(true, Act.APP_GO))
        assertNotNull(ThothLockGuard.refuseAct(true, Act.APP_JUMP))
        assertNull(ThothLockGuard.refuseAct(false, Act.APP_GO))
    }

    @Test fun passwordAndBankingFieldsKeepTheLettersPlain() {
        val on = ThothLetterLogic.Settings(master = true)
        assertEquals(ThothLetterLogic.Gate.BLOCKED_FIELD, ThothLetterLogic.gate(on, 'b'.code, 2, false, true))
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(on, 'b'.code, 2, false, false))
        assertEquals(ThothLetterLogic.Gate.OPEN, ThothLetterLogic.gate(on, 'g'.code, 1, false, false)) // one item still pops a menu
    }
}
