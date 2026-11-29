// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Before
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Thoth S pure logic: selected-text extraction, direction defaults, per-app Spanish mode, ES + back-translation call flow. */
class ThothTranslateTest {
    // ---------- text from the selection menu ----------
    @Test fun extractTrimsAndCaps() {
        assertEquals("hola", ThothTranslate.extract("  hola \n"))
        assertNull(ThothTranslate.extract(null)); assertNull(ThothTranslate.extract("   \n "))
        assertEquals(ThothTranslate.MAX_CHARS, ThothTranslate.extract("a".repeat(9000))!!.length)
    }

    @Test fun referrerPackage() {
        assertEquals("org.telegram.messenger", ThothTranslate.packageFromReferrer("android-app://org.telegram.messenger"))
        assertEquals("com.whatsapp", ThothTranslate.packageFromReferrer("android-app://com.whatsapp/extra"))
        assertNull(ThothTranslate.packageFromReferrer(null)); assertNull(ThothTranslate.packageFromReferrer("https://evil.example/x"))
        assertNull(ThothTranslate.packageFromReferrer("android-app://"))
    }

    // ---------- direction ----------
    @Test fun spanishTextDefaultsToEnglish() {
        assertEquals(ThothTranslate.Direction.TO_ENGLISH, ThothTranslate.defaultDirection("Hola! \u00bfCu\u00e1nto cuesta el env\u00edo a Guadalajara?", false))
        assertEquals(ThothTranslate.Direction.TO_ENGLISH, ThothTranslate.defaultDirection("Me encant\u00f3 el perfume, gracias", false))
    }

    @Test fun englishTextGoesToSpanishUnlessSpanishModeIsOn() {
        val en = "Thanks, we can ship the package on Tuesday if that works for you"
        assertEquals(ThothTranslate.Direction.TO_SPANISH, ThothTranslate.defaultDirection(en, false))
        assertEquals(ThothTranslate.Direction.TO_ENGLISH, ThothTranslate.defaultDirection(en, true)) // Spanish mode: default English
    }

    @Test fun unsureAndNamesDefaultToEnglish() {
        for (t in listOf("MON FRAGRANCE", "12345", "ok", "\ud83d\ude00")) assertEquals(ThothTranslate.Direction.TO_ENGLISH, ThothTranslate.defaultDirection(t, false), t)
    }

    @Test fun flip() = assertEquals(ThothTranslate.Direction.TO_SPANISH, ThothTranslate.Direction.TO_ENGLISH.flipped())

    @Test fun directionsUseTheRightWireModes() {
        assertEquals("translate_en", ThothTranslate.Direction.TO_ENGLISH.mode.wire)
        assertEquals("translate_es", ThothTranslate.Direction.TO_SPANISH.mode.wire)
        assertEquals("translate_es", HermesMode.TRANSLATE_ES.wire); assertEquals("ES", HermesMode.TRANSLATE_ES.label)
    }

    // ---------- per-app Spanish mode ----------
    @Test fun toggleAddsAndRemoves() {
        var raw: String? = null
        raw = ThothTranslate.toggle(raw, "org.telegram.messenger")
        assertTrue(ThothTranslate.isOn(raw, "org.telegram.messenger")); assertFalse(ThothTranslate.isOn(raw, "com.whatsapp"))
        raw = ThothTranslate.toggle(raw, "com.whatsapp")
        assertEquals(setOf("org.telegram.messenger", "com.whatsapp"), ThothTranslate.parseApps(raw))
        raw = ThothTranslate.toggle(raw, "org.telegram.messenger")
        assertFalse(ThothTranslate.isOn(raw, "org.telegram.messenger")); assertTrue(ThothTranslate.isOn(raw, "com.whatsapp"))
    }

    @Test fun nullPackageNeverTurnsOn() {
        assertFalse(ThothTranslate.isOn("a.b", null)); assertEquals("a.b", ThothTranslate.toggle("a.b", null)); assertEquals("a.b", ThothTranslate.toggle("a.b", " "))
    }

    @Test fun parseIsTolerant() {
        assertEquals(setOf("a.b", "c.d"), ThothTranslate.parseApps(" a.b,, c.d ,a.b"))
        assertTrue(ThothTranslate.parseApps(null).isEmpty()); assertTrue(ThothTranslate.parseApps("").isEmpty())
        assertTrue(ThothTranslate.parseApps((1..200).joinToString(",") { "p$it" }).size <= ThothTranslate.MAX_APPS)
    }

    @Test fun storedValueIsPackageNamesOnly() {
        val raw = ThothTranslate.toggle(null, "org.telegram.messenger")
        assertTrue(Regex("[a-z0-9_.,]+").matches(raw))
    }

    // ---------- preview rules ----------
    @Test fun translationsAlwaysPreview() {
        assertTrue(ThothTranslate.alwaysPreview(HermesMode.TRANSLATE_ES)); assertTrue(ThothTranslate.alwaysPreview(HermesMode.TRANSLATE_EN))
        assertFalse(ThothTranslate.alwaysPreview(HermesMode.FIX)); assertFalse(ThothTranslate.alwaysPreview(null))
    }

    @Test fun backLine() {
        assertEquals("EN: Hello", ThothTranslate.backLine(" Hello "))
        assertNull(ThothTranslate.backLine(null)); assertNull(ThothTranslate.backLine("  "))
    }

    // ---------- ES + back-translation call flow (stubbed rewrite) ----------
    @Test fun esFetchesBackTranslationOfTheSpanish() {
        val seen = ArrayList<Pair<String, HermesMode>>()
        val r = ThothTranslate.translate("e", "t", "Hello", HermesMode.TRANSLATE_ES, null) { t, m -> seen += t to m; if (m == HermesMode.TRANSLATE_ES) "Hola" else "Hello again" }
        assertEquals("Hola", r.text); assertEquals("Hello again", r.back)
        assertEquals(listOf("Hello" to HermesMode.TRANSLATE_ES, "Hola" to HermesMode.TRANSLATE_EN), seen)
    }

    @Test fun enIsASingleCall() {
        var n = 0
        val r = ThothTranslate.translate("e", "t", "Hola", HermesMode.TRANSLATE_EN, null) { _, _ -> n++; "Hi" }
        assertEquals(1, n); assertEquals("Hi", r.text); assertNull(r.back)
    }

    @Test fun backTranslationFailureStillGivesTheSpanish() {
        val r = ThothTranslate.translate("e", "t", "Hello", HermesMode.TRANSLATE_ES, null) { _, m -> if (m == HermesMode.TRANSLATE_ES) "Hola" else throw HermesException("Timed out") }
        assertEquals("Hola", r.text); assertNull(r.back)
    }

    @Test fun killSwitchDuringBackTranslationAbortsEverything() {
        assertFailsWith<HermesException> {
            ThothTranslate.translate("e", "t", "Hello", HermesMode.TRANSLATE_ES, null) { _, m -> if (m == HermesMode.TRANSLATE_ES) "Hola" else throw HermesException(ThothPrivacy.OFFLINE_MESSAGE) }
        }
    }

    @Test fun cancelledCallAbortsEverything() {
        val c = HermesCall(); 
        assertFailsWith<HermesException> {
            ThothTranslate.translate("e", "t", "Hello", HermesMode.TRANSLATE_ES, c) { _, m -> if (m == HermesMode.TRANSLATE_ES) { c.cancel(); "Hola" } else throw HermesException("x") }
        }
    }

    @Test fun nothingIsReturnedWhenTheFirstCallFails() {
        assertFailsWith<HermesException> { ThothTranslate.translate("e", "t", "Hello", HermesMode.TRANSLATE_ES, null) { _, _ -> throw HermesException("Mac unreachable") } }
    }
}

/** Wire format: the app really posts mode translate_es / translate_en with the text (no custom_instruction), through the privacy gate. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ThothTranslateWireTest {
    private lateinit var server: HttpServer
    private val bodies = CopyOnWriteArrayList<String>()
    private lateinit var base: String
    private val store = object : ThothPrivacy.Store {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(pairs: Map<String, String>) { m.putAll(pairs) }
    }

    @Before fun setUp() {
        ThothPrivacy.attachStore(store)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/rewrite") { ex ->
            val body = String(ex.requestBody.readBytes()); bodies += body
            val out = if ("translate_es" in body) "Hola" else "Hello"
            val b = """{"result":"$out"}""".toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        server.start(); base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun tearDown() { server.stop(0); ThothPrivacy.attachStore(null) }

    @Test fun esSendsTwoCallsWithTheRightModes() {
        val r = ThothTranslate.translate(base, "tok", "Hello MON FRAGRANCE", HermesMode.TRANSLATE_ES)
        assertEquals("Hola", r.text); assertEquals("Hello", r.back)
        assertEquals(2, bodies.size)
        assertTrue("\"mode\":\"translate_es\"" in bodies[0] && "MON FRAGRANCE" in bodies[0])
        assertTrue("\"mode\":\"translate_en\"" in bodies[1] && "Hola" in bodies[1])
        assertTrue(bodies.none { "custom_instruction" in it })
        assertEquals(2, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE)) // counted, gated by the privacy panel
    }

    @Test fun offlineSendsNothing() {
        ThothPrivacy.setOffline(true)
        assertFailsWith<HermesException> { ThothTranslate.translate(base, "tok", "Hello", HermesMode.TRANSLATE_ES) }
        assertTrue(bodies.isEmpty())
    }
}
