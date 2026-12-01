// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.URLDecoder
import java.util.Calendar
import java.util.GregorianCalendar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Idea capture v2: the obsidian:// link builder (pure). */
class ThothObsidianIdeaTest {
    private fun at(h: Int, m: Int, s: Int = 0): Calendar = GregorianCalendar(2026, Calendar.NOVEMBER, 30, h, m, s)
    private fun dec(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") // our encoder never emits '+' for a space, so a literal + must survive
    private fun param(uri: String, key: String): String? =
        uri.substringAfter('?').split('&').firstOrNull { it == key || it.startsWith("$key=") }?.let { if (it.contains('=')) dec(it.substringAfter('=')) else "" }

    @Test fun nameIsLocalMinuteWithSpaces() {
        assertEquals("Idea 2026-11-30 0937", ThothObsidianIdea.minuteName(at(9, 37)))
        assertEquals("Idea 2026-11-30 2359", ThothObsidianIdea.minuteName(at(23, 59)))
        assertEquals("Idea 2026-01-05 0007", ThothObsidianIdea.minuteName(2026, 1, 5, 0, 7))
    }

    @Test fun emptyNoteLinkHasVaultAndFolderOnly() {
        val p = ThothObsidianIdea.plan(at(9, 37), null)
        assertEquals("obsidian://new?vault=MainSync&file=_New%20Notes%20Inbox%2FIdea%202026-11-30%200937", p.uri)
        assertEquals(ThothObsidianIdea.Via.NONE, p.via)
        assertNull(p.clipboardText)
        assertFalse(p.uri.contains("content=") || p.uri.contains("clipboard"))
        assertFalse(p.uri.contains("+"), "spaces are %20, never +")
    }

    @Test fun blankTextIsAnEmptyNote() {
        for (t in listOf("", "   ", "\n\n", "\u0000")) assertEquals(ThothObsidianIdea.Via.NONE, ThothObsidianIdea.plan(at(9, 37), t).via, "'$t'")
    }

    @Test fun hinglishRomanRoundTrips() {
        val text = "Mon Fragrance ke liye ek naya idea: bottle ka cap magnetic ho, aur box mein ek chhota mirror."
        val p = ThothObsidianIdea.plan(at(9, 37), text)
        assertEquals(ThothObsidianIdea.Via.LINK, p.via)
        assertEquals(text, param(p.uri, "content"))
        assertEquals("MainSync", param(p.uri, "vault"))
        assertEquals("_New Notes Inbox/Idea 2026-11-30 0937", param(p.uri, "file"))
    }

    @Test fun quotesAmpersandsPercentsNewlinesAndPlusSurvive() {
        val text = "He said \"50% off\" & 'more'; a+b=c?\nline two #tag [[link]] \$5 <b>\tTab"
        val p = ThothObsidianIdea.plan(at(9, 37), text)
        val enc = p.uri.substringAfter("&content=")
        assertFalse(enc.contains('&') || enc.contains('"') || enc.contains(' ') || enc.contains('\n') || enc.contains('+') || enc.contains('#') || enc.contains('<'), enc)
        assertTrue(enc.contains("%26") && enc.contains("%25") && enc.contains("%0A") && enc.contains("%22") && enc.contains("%2B") && enc.contains("%23"))
        assertEquals(text, param(p.uri, "content"))
        // exactly four top-level parameters: vault, file, content (the content value holds no raw & or =)
        assertEquals(3, p.uri.substringAfter('?').split('&').size)
    }

    @Test fun crlfBecomesLfAndTrailingBlanksGo() {
        assertEquals("a\nb", ThothObsidianIdea.clean("a\r\nb  \n\n"))
        assertEquals("a\nb", ThothObsidianIdea.clean("a\rb"))
        assertNull(ThothObsidianIdea.clean(null))
    }

    @Test fun unicodeAndEmojiAreUtf8Encoded() {
        val text = "Idea \u2014 caf\u00e9 \uD83D\uDCA1 \u4F60\u597D"
        val p = ThothObsidianIdea.plan(at(9, 37), text)
        assertEquals(text, param(p.uri, "content"))
        assertTrue(p.uri.all { it.code < 128 }, "link is pure ASCII")
    }

    @Test fun longTextGoesThroughTheClipboard() {
        val exactly = "x".repeat(ThothObsidianIdea.CLIPBOARD_OVER)
        assertEquals(ThothObsidianIdea.Via.LINK, ThothObsidianIdea.plan(at(9, 37), exactly).via, "1500 chars still fits the link")
        val long = "word ".repeat(400).trim() // 1999 chars
        val p = ThothObsidianIdea.plan(at(9, 37), long)
        assertEquals(ThothObsidianIdea.Via.CLIPBOARD, p.via)
        assertEquals(long, p.clipboardText)
        assertTrue(p.uri.endsWith("&clipboard"))
        assertFalse(p.uri.contains("content="))
        assertTrue(p.uri.length < 200, "no body in the link")
    }

    @Test fun absurdlyLongTextIsCappedNotDropped() {
        val huge = "a".repeat(ThothObsidianIdea.MAX_CHARS + 500)
        val p = ThothObsidianIdea.plan(at(9, 37), huge)
        assertEquals(ThothObsidianIdea.Via.CLIPBOARD, p.via)
        assertEquals(ThothObsidianIdea.MAX_CHARS, p.clipboardText!!.length)
    }

    @Test fun nameCollisionAddsSecondsThenACounter() {
        val c = at(9, 37, 42)
        val base = "Idea 2026-11-30 0937"
        assertEquals(base, ThothObsidianIdea.uniqueName(c, emptyList()))
        assertEquals(base, ThothObsidianIdea.uniqueName(c, listOf("Idea 2026-11-30 0936")))
        assertEquals("$base 42", ThothObsidianIdea.uniqueName(c, listOf(base)))
        assertEquals("$base 42 2", ThothObsidianIdea.uniqueName(c, listOf(base, "$base 42")))
        assertEquals("$base 42 3", ThothObsidianIdea.uniqueName(c, listOf(base, "$base 42", "$base 42 2")))
        val p = ThothObsidianIdea.plan(c, "hello", listOf(base))
        assertEquals("$base 42", p.name)
        assertEquals("_New Notes Inbox/$base 42", param(p.uri, "file"))
    }

    @Test fun rememberedNamesKeepTheLastEight() {
        var s: String? = null
        for (i in 1..12) s = ThothObsidianIdea.rememberName(s, "Idea $i")
        val names = ThothObsidianIdea.recentNames(s)
        assertEquals(8, names.size)
        assertEquals("Idea 12", names.last())
        assertEquals("Idea 5", names.first())
        assertTrue(ThothObsidianIdea.recentNames(null).isEmpty())
    }

    @Test fun noFrontmatterTemplateOrAiTextIsAdded() {
        val p = ThothObsidianIdea.plan(at(9, 37), "just my words")
        assertEquals("just my words", param(p.uri, "content"))
        assertFalse(dec(p.uri).contains("---"))
        for (key in listOf("template", "append", "overwrite", "silent")) assertNull(param(p.uri, key), key)
    }
}

/** Idea capture v2: the invisible trampoline, its manifest entries, the strip fit rule and the retired screen. */
@RunWith(RobolectricTestRunner::class)
class ThothNewIdeaActivityTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun run(intent: Intent): Pair<android.app.Activity, Intent?> {
        val a = Robolectric.buildActivity(ThothNewIdeaActivity::class.java, intent).create().get()
        return a to shadowOf(ctx as android.app.Application).nextStartedActivity
    }

    @Test fun launcherTapOpensAnEmptyNoteInObsidianAndFinishesAtOnce() {
        ctx.getSharedPreferences("thoth_idea_obsidian", Context.MODE_PRIVATE).edit().clear().commit()
        val (a, started) = run(Intent(Intent.ACTION_MAIN))
        assertTrue(a.isFinishing, "no UI: finishes in onCreate")
        assertEquals(Intent.ACTION_VIEW, started!!.action)
        assertEquals("md.obsidian", started.`package`)
        val uri = started.data.toString()
        assertTrue(uri.startsWith("obsidian://new?vault=MainSync&file=_New%20Notes%20Inbox%2FIdea%20"), uri)
        assertFalse(uri.contains("content=") || uri.contains("clipboard"))
    }

    @Test fun shareTextBecomesTheNoteContent() {
        ctx.getSharedPreferences("thoth_idea_obsidian", Context.MODE_PRIVATE).edit().clear().commit()
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com/reel?a=1&b=2")
        val (_, started) = run(i)
        val uri = started!!.data.toString()
        assertTrue(uri.contains("&content=https%3A%2F%2Fexample.com%2Freel%3Fa%3D1%26b%3D2"), uri)
    }

    @Test fun keyboardIntentCarriesTheFieldText() {
        ctx.getSharedPreferences("thoth_idea_obsidian", Context.MODE_PRIVATE).edit().clear().commit()
        val (_, started) = run(ThothNewIdeaActivity.intent(ctx, "kal supplier se baat karni hai"))
        assertTrue(started!!.data.toString().contains("&content=kal%20supplier%20se%20baat%20karni%20hai"))
    }

    @Test fun longTextGoesToTheClipboardAndTheLinkSaysClipboard() {
        ctx.getSharedPreferences("thoth_idea_obsidian", Context.MODE_PRIVATE).edit().clear().commit()
        val long = "lambi baat ".repeat(200)
        val (_, started) = run(ThothNewIdeaActivity.intent(ctx, long))
        assertTrue(started!!.data.toString().endsWith("&clipboard"))
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(long.trimEnd(), cm.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun shortTextNeverTouchesTheClipboard() {
        ctx.getSharedPreferences("thoth_idea_obsidian", Context.MODE_PRIVATE).edit().clear().commit()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("keep", "my clipboard"))
        run(ThothNewIdeaActivity.intent(ctx, "short idea"))
        assertEquals("my clipboard", cm.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun twoIdeasInTheSameMinuteGetDifferentNames() {
        ctx.getSharedPreferences("thoth_idea_obsidian", Context.MODE_PRIVATE).edit().clear().commit()
        val now = GregorianCalendar(2026, Calendar.NOVEMBER, 30, 10, 5, 7)
        val a = ThothNewIdeaActivity.launch(ctx, null, now)!!
        val b = ThothNewIdeaActivity.launch(ctx, null, now)!!
        assertEquals("Idea 2026-11-30 1005", a.name)
        assertEquals("Idea 2026-11-30 1005 07", b.name)
        assertNotEquals(a.uri, b.uri)
    }

    @Test fun launcherAndShareEntriesResolveToTheTrampolineAndNotTheOldScreen() {
        val pm = ctx.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(ctx.packageName)
        val labels = pm.queryIntentActivities(main, 0).map { it.activityInfo.name to it.loadLabel(pm).toString() }
        assertTrue(labels.any { it.first.endsWith("ThothIdeaLaunchAlias") && it.second == "New idea" }, labels.toString())
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(ctx.packageName)
        val share = pm.queryIntentActivities(send, 0).map { it.activityInfo.name to it.loadLabel(pm).toString() }
        assertTrue(share.any { it.first.endsWith("ThothIdeaShareAlias") && it.second == "Add to Ideas" }, share.toString())
        // the old screen is unreachable from any launcher entry or share target
        assertTrue(labels.none { it.first.endsWith(".ThothIdeaActivity") }, "no launcher icon for the legacy screen")
        assertTrue(share.none { it.first.endsWith(".ThothIdeaActivity") }, "no share filter for the legacy screen")
        val old = pm.getActivityInfo(android.content.ComponentName(ctx, ThothIdeaActivity::class.java), 0)
        assertFalse(old.exported)
    }

    @Test fun trampolineManifestEntryIsInvisible() {
        val m = File("src/main/AndroidManifest.xml").readText()
        val a = m.substringAfter("hermes.ThothNewIdeaActivity\"").substringBefore("/>")
        assertTrue(a.contains("Theme.NoDisplay") && a.contains("android:excludeFromRecents=\"true\"") && a.contains("android:exported=\"false\""))
        val src = File("src/main/java/helium314/keyboard/hermes/ThothNewIdeaActivity.kt").readText()
        assertTrue(src.contains("finish()"))
        for (bad in listOf("android.util.Log", "Log.d(", "println(", "printStackTrace", "setContentView", "openFileOutput", "FileWriter"))
            assertFalse(src.contains(bad), "trampoline must not contain $bad")
    }

    @Test fun legacySwitchDefaultsOffAndPersists() {
        HermesSettings.setLegacyIdeaScreen(ctx, false)
        assertFalse(HermesSettings.legacyIdeaScreen(ctx))
        HermesSettings.setLegacyIdeaScreen(ctx, true)
        assertTrue(HermesSettings.legacyIdeaScreen(ctx))
        HermesSettings.setLegacyIdeaScreen(ctx, false)
        // nothing in the keyboard code starts the old screen any more
        val ctl = File("src/main/java/helium314/keyboard/hermes/HermesController.kt").readText()
        assertFalse(ctl.contains("ThothIdeaActivity"))
        val set = File("src/main/java/helium314/keyboard/hermes/HermesSettingsActivity.kt").readText()
        assertTrue(set.contains("legacyIdeaScreen") && set.indexOf("ThothIdeaActivity.intent") > set.indexOf("legacyButton"))
    }
}

/** Idea capture v2: the permanent strip icon and the fit / overflow rule. */
class ThothIdeaStripTest {
    private val ids = ThothLayout.ITEMS.map { it.id }

    @Test fun ideaIconIsItsOwnItemJustBeforeAi() {
        assertEquals(ids.indexOf("ai") - 1, ids.indexOf("idea"))
        val item = ThothLayout.ITEMS.first { it.id == "idea" }
        assertEquals("New idea", item.description)
        assertEquals(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.HERMES_IDEA, item.code)
        assertNull(item.label)
        assertTrue(ids.contains("slot"), "slot is still a separate, configurable item")
    }

    @Test fun s26WidthFitsEverythingAndKeepsSend() {
        // S26 keyboard is 384 dp wide (1080 px at 450 dpi)
        assertTrue(ThothLayout.fits(384.0))
        assertEquals(ids, ThothLayout.visibleItems(384.0).map { it.id })
        assertTrue(ThothLayout.visibleItems(384.0).any { it.id == "send" })
    }

    @Test fun narrowScreenMovesOnlySendToTheOverflowMenu() {
        val narrow = ThothLayout.visibleItems(340.0).map { it.id }
        assertEquals(ids.filter { it != "send" }, narrow)
        assertTrue("idea" in narrow && "ai" in narrow && "menu" in narrow)
        assertTrue(ThothLayout.fits(340.0, ThothLayout.visibleItems(340.0)), "without Send the strip fits")
    }

    @Test fun thresholdIsMonotonic() {
        var last = false
        for (w in 300..600 step 5) { val f = ThothLayout.fits(w.toDouble()); assertTrue(!last || f, "once it fits it keeps fitting at $w"); last = f }
        assertTrue(last)
    }

    @Test fun everyIdeaDoorIsReachableAndSendStaysReachable() {
        // Command layer I menu keeps both idea items; Send stays in the Command layer H and the overflow menu
        assertEquals(listOf("idea", "idea_bar", "idea_field", "isha"), ThothCommand.defaultFor('I')!!.items)
        assertTrue(ThothCommand.defaultFor('H')!!.items.contains("to_hermes"), "Send-to-Hermes stays in Command layer H")
        val ctl = java.io.File("src/main/java/helium314/keyboard/hermes/HermesController.kt").readText()
        assertTrue(ctl.contains("ThothLayout.sendInOverflow"))
        assertTrue(ctl.contains("KeyCode.HERMES_IDEA_FIELD") && ctl.contains("KeyCode.HERMES_IDEA"))
    }

    @Test fun stripKeyCodesAreRoutedToTheController() {
        val l = java.io.File("src/main/java/helium314/keyboard/keyboard/KeyboardActionListenerImpl.kt").readText()
        assertTrue(l.contains("KeyCode.HERMES_IDEA, KeyCode.HERMES_IDEA_FIELD"))
        val k = java.io.File("src/main/java/helium314/keyboard/keyboard/internal/keyboard_parser/floris/KeyCode.kt").readText()
        assertTrue(k.contains("HERMES_IDEA, HERMES_IDEA_FIELD"))
        assertNotEquals(helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.HERMES_IDEA, helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.HERMES_IDEA_FIELD)
    }
}
