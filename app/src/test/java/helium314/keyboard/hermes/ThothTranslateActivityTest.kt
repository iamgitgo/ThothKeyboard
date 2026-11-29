// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The "Translate with Thoth" PROCESS_TEXT screen: registration, read-only contract, inputs it refuses, kill switch. */
@RunWith(RobolectricTestRunner::class)
class ThothTranslateActivityTest {
    private val store = object : ThothPrivacy.Store {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(pairs: Map<String, String>) { m.putAll(pairs) }
    }

    @Before fun setUp() { ThothPrivacy.attachStore(store) }
    @After fun tearDown() { ThothPrivacy.attachStore(null) }

    private fun texts(v: View, out: MutableList<String> = ArrayList()): List<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun launch(action: String?, text: CharSequence?): Activity {
        val i = Intent(action).setClassName(ApplicationProvider.getApplicationContext<android.content.Context>(), ThothTranslateActivity::class.java.name)
        if (text != null) i.putExtra(Intent.EXTRA_PROCESS_TEXT, text)
        i.type = "text/plain"
        return Robolectric.buildActivity(ThothTranslateActivity::class.java, i).create().start().resume().get()
    }

    // ---------- registration ----------
    @Test fun resolvesForProcessTextPlain() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val probe = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, "hola")
        val hits = ctx.packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
        val ours = hits.firstOrNull { it.activityInfo.name == ThothTranslateActivity::class.java.name }
        assertNotNull(ours, "Thoth must be offered for PROCESS_TEXT")
        assertTrue(ours.activityInfo.exported)
        assertEquals("Translate with Thoth", ours.activityInfo.loadLabel(ctx.packageManager).toString())
    }

    @Test fun manifestEntryIsExactlyProcessTextPlainText() {
        // plain XML read: the filter must not widen (no SEND, no VIEW, no other mime) and the screen must stay out of recents
        val f = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.exists() }
        val xml = f.readText()
        val block = xml.substringAfter("hermes.ThothTranslateActivity").substringBefore("</activity>")
        assertTrue("android.intent.action.PROCESS_TEXT" in block)
        assertTrue("android:mimeType=\"text/plain\"" in block)
        assertEquals(1, Regex("<action ").findAll(block).count())
        assertEquals(1, Regex("<data ").findAll(block).count())
        assertTrue("android:excludeFromRecents=\"true\"" in block)
        assertTrue("Translate with Thoth" in block)
    }

    @Test fun noExtraPermissionsForTranslate() {
        val f = listOf("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml").map(::File).first { it.exists() }
        val perms = Regex("uses-permission android:name=\"([^\"]+)\"").findAll(f.readText()).map { it.groupValues[1] }.toSet()
        assertFalse("android.permission.READ_LOGS" in perms); assertFalse("android.permission.READ_CLIPBOARD_IN_BACKGROUND" in perms)
        assertFalse("android.permission.BIND_ACCESSIBILITY_SERVICE" in perms)
    }

    // ---------- refuses what it should ----------
    @Test fun blankTextFinishes() = assertTrue(launch(Intent.ACTION_PROCESS_TEXT, "   ").isFinishing)
    @Test fun missingTextFinishes() = assertTrue(launch(Intent.ACTION_PROCESS_TEXT, null).isFinishing)
    @Test fun otherActionsFinish() = assertTrue(launch(Intent.ACTION_SEND, "hola").isFinishing)
    @Test fun mainLaunchFinishes() = assertTrue(launch(Intent.ACTION_MAIN, "hola").isFinishing)

    // ---------- shows the sheet only for selected text ----------
    @Test fun withoutSetupSaysSoAndSendsNothing() {
        val a = launch(Intent.ACTION_PROCESS_TEXT, "Hola, \u00bfcu\u00e1nto cuesta?")
        assertFalse(a.isFinishing)
        val shown = texts(a.findViewById(android.R.id.content))
        assertTrue(shown.any { it.contains("endpoint") }, "should explain setup: $shown")
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE))
        assertTrue(shown.any { it == "Copy" } && shown.any { it == "Close" })
    }

    @Test fun killSwitchBlocksBeforeAnyCall() {
        ThothPrivacy.setOffline(true)
        val a = launch(Intent.ACTION_PROCESS_TEXT, "Hola")
        val shown = texts(a.findViewById(android.R.id.content))
        assertTrue(shown.any { it == ThothPrivacy.OFFLINE_MESSAGE }, "$shown")
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE))
    }

    @Test fun headerShowsDirectionAndNeverTheSelectedTextTwice() {
        val a = launch(Intent.ACTION_PROCESS_TEXT, "Me encant\u00f3 el perfume, gracias por todo")
        val shown = texts(a.findViewById(android.R.id.content))
        assertTrue(shown.any { it.contains("Spanish \u2192 English") })
        assertTrue(shown.none { it.contains("Me encant") }, "the original is not echoed into the sheet")
    }

    @Test fun englishSelectionDefaultsToSpanishAndFlipLabelIsEnglish() {
        val a = launch(Intent.ACTION_PROCESS_TEXT, "Thanks, we can ship the package on Tuesday if that works for you")
        val shown = texts(a.findViewById(android.R.id.content))
        assertTrue(shown.any { it.contains("English \u2192 Spanish") }, "$shown")
        assertTrue(shown.any { it == "\u2192 English" })
    }

    @Test fun resultIsNeverReturnedToTheCallingApp() {
        // read-only contract: the activity never calls setResult with EXTRA_PROCESS_TEXT, so a selection can never be replaced
        val src = listOf("src/main/java", "app/src/main/java").map { File(it, "helium314/keyboard/hermes/ThothTranslateActivity.kt") }.first { it.exists() }.readText()
        assertFalse(Regex("setResult\\s*\\(").containsMatchIn(src.lines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("//") }.joinToString("\n")))
        assertFalse("ACTION_SEND" in src, "never sends")
    }
}
