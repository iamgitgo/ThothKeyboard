package helium314.keyboard.hermes

import helium314.keyboard.hermes.ThothMyApps.Dest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** M1: My apps. Source pick, sheet title, which places show, launch URLs, lead parsing, JSON bodies (all pure). */
class ThothMyAppsTest {
    @Test fun selectionWinsThenClipboardAndBlankIsNothing() {
        assertEquals("picked", ThothMyApps.pick("picked", "copied"))
        assertEquals("copied", ThothMyApps.pick(null, "copied"))
        assertEquals("copied", ThothMyApps.pick("   ", " copied "))
        assertNull(ThothMyApps.pick(null, null)); assertNull(ThothMyApps.pick("", "  "))
        assertEquals(ThothMyApps.MAX_TEXT, ThothMyApps.pick("x".repeat(9000), null)!!.length)
    }

    @Test fun sheetTitleShowsFirst40CharsOnOneLine() {
        assertEquals("Send \"TESTONLY my apps\" to\u2026", ThothMyApps.sheetTitle("TESTONLY my apps"))
        val t = ThothMyApps.sheetTitle("line one\nline   two " + "z".repeat(60))
        assertTrue(t.startsWith("Send \"line one line two ${"z".repeat(22)}\u2026\" to"), t)
        assertEquals(40 + 1, ThothMyApps.preview("a".repeat(100)).length)
    }

    @Test fun chitraguptOnlyWhenThereIsALink() {
        assertEquals(listOf(Dest.ASTRAL, Dest.IDEA, Dest.DIARY, Dest.GGGP, Dest.LEAD), ThothMyApps.available("plain words"))
        assertTrue(Dest.CHITRAGUPT in ThothMyApps.available("read https://example.com/a?b=1 now"))
        assertEquals("https://example.com/a", ThothMyApps.firstUrl("see https://example.com/a."))
        assertEquals("http://x.org/p", ThothMyApps.firstUrl("(http://x.org/p)"))
        assertNull(ThothMyApps.firstUrl("no link, just example.com"))
    }

    @Test fun everyPlaceHasAConfirmThatNamesItsOwnButton() {
        Dest.entries.forEach { d ->
            val (title, line) = ThothMyApps.confirm(d)
            assertTrue(line.endsWith("Tap $title to confirm."), "$d: $line")
        }
    }

    @Test fun astralUrlIsTheShareTargetWithEncodedFields() {
        val u = ThothMyApps.astralUrl("Buy roses & lilies\nsee https://shop.example/x?a=1")
        assertTrue(u.startsWith("https://mac-studio.tail06b7db.ts.net:8446/capture?title=Buy%20roses%20%26%20lilies&text="), u)
        assertTrue(u.endsWith("&url=https%3A%2F%2Fshop.example%2Fx%3Fa%3D1"), u)
        assertFalse(u.contains(' ') || u.contains('+'))
        assertFalse(ThothMyApps.astralUrl("no link here").contains("&url="))
        assertTrue(ThothMyApps.astralUrl("t".repeat(5000)).length < 2 * ThothMyApps.MAX_ASTRAL_TEXT + 300)
    }

    @Test fun chitraguptUrlIsShareWithTheLinkOnly() {
        assertEquals("https://mac-studio.tail06b7db.ts.net:8445/share?url=https%3A%2F%2Fexample.com%2Fa", ThothMyApps.chitraguptUrl("look https://example.com/a ok"))
        assertNull(ThothMyApps.chitraguptUrl("nothing"))
    }

    @Test fun webApkPackagesAreTheMappedOnes() {
        assertEquals("org.chromium.webapk.a7e05587cea2332ab_v2", ThothApps.ASTRAL)
        assertEquals("org.chromium.webapk.afcf8c9e1ce84e6fc_v2", ThothApps.CHITRAGUPT)
    }

    @Test fun leadSplitsNameHandleAndNote() {
        val l = ThothMyApps.lead("Maya Rao @maya.rao https://instagram.com/maya.rao\nmet at the fair")!!
        assertEquals("Maya Rao", l.name); assertEquals("maya.rao", l.handle)
        assertTrue(l.note!!.contains("met at the fair"))
        val h = ThothMyApps.lead("@onlyhandle")!!
        assertEquals("onlyhandle", h.name); assertEquals("onlyhandle", h.handle); assertNull(h.note?.takeIf { it == h.name })
        assertEquals("Just A Name", ThothMyApps.lead("Just A Name")!!.name)
        assertNull(ThothMyApps.lead("\n \n")); assertNull(ThothMyApps.lead("x"))
    }

    @Test fun jsonBodiesAreEscapedAndCarryOnlyWhatTheRouteWants() {
        assertEquals("{\"app\":\"gggp\",\"text\":\"say \\\"hi\\\"\\nnext\\\\\"}", ThothMyApps.gggpBody("say \"hi\"\nnext\\"))
        assertEquals("{\"app\":\"lead\",\"name\":\"A B\"}", ThothMyApps.leadBody(ThothMyApps.Lead("A B", null, null)))
        assertEquals("{\"app\":\"lead\",\"name\":\"A B\",\"handle\":\"ab\",\"note\":\"n\"}", ThothMyApps.leadBody(ThothMyApps.Lead("A B", "ab", "n")))
        assertEquals("\"\\u0001\"", ThothMyApps.jsonStr("\u0001"))
    }

    @Test fun diaryTextIsOneLineWithoutPipes() {
        assertEquals("a b / c", ThothMyApps.diaryText("a\nb | c"))
        assertTrue(ThothMyApps.diaryText("q".repeat(900)).length <= ThothMyApps.MAX_DIARY)
        assertNotNull(ThothMyApps.doneMessage(Dest.GGGP))
    }
}
