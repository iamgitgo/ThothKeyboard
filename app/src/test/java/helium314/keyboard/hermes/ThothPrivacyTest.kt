// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private class FakeStore : ThothPrivacy.Store {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(pairs: Map<String, String>) { map.putAll(pairs) }
}

/** Counts, host-only display, kill switch on every network path, offline state. Runs against a real local HTTP server. */
@RunWith(RobolectricTestRunner::class)
class ThothPrivacyTest {
    private lateinit var store: FakeStore
    private var day = "2026-11-29"
    private lateinit var server: HttpServer
    private val hits = AtomicInteger()
    private val hold = CountDownLatch(1) // the hanging endpoint waits on this
    private lateinit var base: String

    @Before fun setUp() {
        store = FakeStore(); day = "2026-11-29"
        ThothPrivacy.today = { day }
        ThothPrivacy.attachStore(store)
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun reply(path: String, body: String) = server.createContext(path) { ex ->
            hits.incrementAndGet(); ex.requestBody.readBytes()
            val b = body.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
        }
        reply("/v1/rewrite", """{"result":"fixed"}""")
        reply("/v1/send", """{"result":"Sent"}""")
        reply("/v1/action", """{"result":"Done"}""")
        reply("/v1/clip", """{"result":"ok","items":["a","b"]}""")
        reply("/v1/fx", """{"rates":{"USD":0.012}}""")
        reply("/v1/stt", """{"text":"kal shaam ko milte hain"}""")
        server.createContext("/denied/v1/stt") { ex -> hits.incrementAndGet(); ex.requestBody.readBytes(); ex.sendResponseHeaders(401, -1) }
        server.createContext("/slow/v1/stt") { ex -> hits.incrementAndGet(); hold.await(10, TimeUnit.SECONDS); try { ex.sendResponseHeaders(200, -1) } catch (_: Exception) {} }
        server.createContext("/slow/v1/rewrite") { ex ->
            hits.incrementAndGet(); hold.await(10, TimeUnit.SECONDS)
            try { ex.sendResponseHeaders(200, -1) } catch (_: Exception) {}
        }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @After fun tearDown() { hold.countDown(); server.stop(0); ThothPrivacy.attachStore(null); ThothPrivacy.stateListener = null }

    private fun callAll() {
        HermesClient.rewrite(base, "t", "hello", HermesMode.FIX)
        HermesMac.send(base, "t", HermesMac.Target.HERMES, "hello")
        HermesMac.action(base, "t", HermesMac.Shortcut.YOGA_TV)
        HermesMac.sendToMac(base, "t", "hello")
        HermesMac.macClips(base, "t")
        HermesTools.convert(base, "t", 100.0, "INR", "USD")
    }

    // ---------- counts ----------
    @Test fun countsEachFeatureSeparately() {
        callAll()
        HermesClient.rewrite(base, "t", "again", HermesMode.SHORTER)
        assertEquals(2, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE))
        assertEquals(2, ThothPrivacy.callsToday(ThothPrivacy.Feature.SEND))       // /v1/send + /v1/action
        assertEquals(2, ThothPrivacy.callsToday(ThothPrivacy.Feature.MAC_CLIPS))  // post + get clip
        assertEquals(1, ThothPrivacy.callsToday(ThothPrivacy.Feature.RATES))
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.VOICE))
        ThothPrivacy.begin(ThothPrivacy.Feature.VOICE).end()
        assertEquals(1, ThothPrivacy.callsToday(ThothPrivacy.Feature.VOICE))
    }

    @Test fun countsResetOnANewDay() {
        callAll()
        day = "2026-11-30"
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE))
        HermesClient.rewrite(base, "t", "x", HermesMode.FIX)
        assertEquals(1, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE))
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.SEND)) // yesterday's numbers are gone
    }

    @Test fun blankConfigIsNotCounted() {
        assertFailsWith<HermesException> { HermesClient.rewrite("", "", "x", HermesMode.FIX) }
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.AI_REWRITE))
    }

    // ---------- only the switch, the day and numbers are stored ----------
    @Test fun storeHoldsOnlySwitchDayAndCounts() {
        callAll(); ThothPrivacy.setOffline(true)
        val allowedKeys = Regex("""offline|count_day|count_(ai|send|clips|voice|voice_hi|voice_note|vault|ocr|ideas|idea_bar|diary|rates)""")
        assertTrue(store.map.keys.all { allowedKeys.matches(it) }, "unexpected keys: ${store.map.keys}")
        val allowedValues = Regex("""\d{1,6}|\d{4}-\d{2}-\d{2}""")
        assertTrue(store.map.values.all { allowedValues.matches(it) }, "values must be numbers or the day: ${store.map.values}")
    }

    // ---------- host-only display ----------
    @Test fun hostOnlyStripsEverythingElse() {
        assertEquals("100.64.1.2", ThothPrivacy.hostOf("http://100.64.1.2:8651"))
        assertEquals("mac.tail1234.ts.net", ThothPrivacy.hostOf("https://user:secret@mac.tail1234.ts.net:8651/v1/rewrite?token=abc#frag"))
        assertEquals("mac.local", ThothPrivacy.hostOf("mac.local:8651/path"))
        assertEquals(ThothPrivacy.NOT_SET, ThothPrivacy.hostOf(""))
        assertEquals(ThothPrivacy.NOT_SET, ThothPrivacy.hostOf("   "))
    }

    @Test fun panelRowsShowFeatureHostAndCountOnly() {
        callAll()
        val rows = ThothPrivacy.rows("http://user:secret@100.64.1.2:8651/v1/rewrite?token=abc")
        assertEquals(listOf("AI rewrite", "Send", "Mac clips", "Voice", "Voice (Hinglish)", "Voice note", "Obsidian & reminders", "Photo to text", "Ideas", "Idea Bar", "Diary", "Currency rates"), rows.map { it.feature.label })
        rows.filter { it.feature != ThothPrivacy.Feature.VOICE }.forEach { assertEquals("100.64.1.2", it.host) }
        assertEquals(ThothPrivacy.VOICE_DESTINATION, rows.first { it.feature == ThothPrivacy.Feature.VOICE }.host)
        rows.forEach { r ->
            for (leak in listOf("secret", "token", "abc", "8651", "/v1", "http", "hello")) assertFalse(r.text.contains(leak), "${r.text} leaks $leak")
        }
        assertEquals("AI rewrite\n\u2192 100.64.1.2 \u00B7 1 call today", rows[0].text)
        assertEquals("Send\n\u2192 100.64.1.2 \u00B7 2 calls today", rows[1].text)
    }

    // ---------- kill switch blocks every path ----------
    private fun assertOffline(block: () -> Unit) {
        val e = assertFailsWith<HermesException> { block() }
        assertEquals(ThothPrivacy.OFFLINE_MESSAGE, e.message)
    }

    @Test fun offlineBlocksEveryNetworkPathWithoutTouchingTheNetwork() {
        ThothPrivacy.setOffline(true)
        assertOffline { HermesClient.rewrite(base, "t", "hello", HermesMode.FIX) }
        assertOffline { HermesMac.send(base, "t", HermesMac.Target.HERMES, "hello") }
        assertOffline { HermesMac.action(base, "t", HermesMac.Shortcut.YOGA_TV) }
        assertOffline { HermesMac.sendToMac(base, "t", "hello") }
        assertOffline { HermesMac.macClips(base, "t") }
        assertOffline { HermesTools.convert(base, "t", 1.0, "INR", "USD") }
        assertOffline { ThothPrivacy.begin(ThothPrivacy.Feature.VOICE) }   // the gate ThothVoice.start() uses
        assertEquals(0, hits.get(), "no request may reach the server while offline")
        ThothPrivacy.Feature.entries.forEach { assertEquals(0, ThothPrivacy.callsToday(it), "blocked calls are not counted") }
    }

    @Test fun switchingBackOnlineWorksAgain() {
        ThothPrivacy.setOffline(true); ThothPrivacy.setOffline(false)
        assertEquals("fixed", HermesClient.rewrite(base, "t", "hello", HermesMode.FIX))
        assertEquals(1, hits.get())
    }

    @Test fun noStoreMeansFailClosed() {
        ThothPrivacy.attachStore(null)
        assertTrue(ThothPrivacy.isOffline())
        assertFailsWith<HermesException> { HermesClient.rewrite(base, "t", "hello", HermesMode.FIX) }
        assertEquals(0, hits.get())
    }

    // ---------- kill switch cuts calls already running ----------
    @Test fun switchCutsAnInFlightRequest() {
        val failure = AtomicReference<Throwable?>()
        val worker = Thread {
            try { HermesClient.rewrite("$base/slow", "t", "hello", HermesMode.FIX) } catch (e: Throwable) { failure.set(e) }
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 5000
        while (hits.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, hits.get(), "request must be in flight")
        ThothPrivacy.setOffline(true)
        worker.join(5000)
        assertFalse(worker.isAlive, "the in-flight call must end right after the switch")
        val e = assertNotNull(failure.get())
        assertTrue(e is HermesException)
        assertEquals(ThothPrivacy.OFFLINE_MESSAGE, e.message)
    }

    @Test fun switchCutsAVoiceSessionThroughItsAbortHook() {
        val call = ThothPrivacy.begin(ThothPrivacy.Feature.VOICE)
        var cut = 0
        call.abortWith { cut++ }
        ThothPrivacy.setOffline(true)
        assertEquals(1, cut)
        ThothPrivacy.setOffline(true)  // second flip must not cut again
        assertEquals(1, cut)
    }

    @Test fun finishedCallsAreNotCutLater() {
        val call = ThothPrivacy.begin(ThothPrivacy.Feature.VOICE)
        var cut = 0
        call.abortWith { cut++ }
        call.end()
        ThothPrivacy.setOffline(true)
        assertEquals(0, cut)
    }

    // ---------- Hinglish mic (Mac Whisper route) goes through the same gates ----------
    private val pcm1s = ShortArray(16_000) { 1000 }

    @Test fun hinglishRouteIsCountedAsVoiceHinglishAndShowsMacHostOnly() {
        val r = ThothStt.transcribe(base, "t", pcm1s, ThothStt.Handle())
        assertEquals(ThothMacDictation.Reply.Text("kal shaam ko milte hain"), r)
        assertEquals(1, ThothPrivacy.callsToday(ThothPrivacy.Feature.VOICE_HINGLISH))
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.VOICE)) // the English recogniser is a different row
        val row = ThothPrivacy.rows("http://100.64.1.2:8651").first { it.feature == ThothPrivacy.Feature.VOICE_HINGLISH }
        assertEquals("100.64.1.2", row.host)
        assertEquals("Voice (Hinglish)\n\u2192 100.64.1.2 \u00B7 1 call today", row.text)
        assertEquals(ThothPrivacy.VOICE_DESTINATION, ThothPrivacy.rows("http://100.64.1.2:8651").first { it.feature == ThothPrivacy.Feature.VOICE }.host)
    }

    @Test fun killSwitchBlocksHinglishRouteWithoutTouchingTheNetwork() {
        ThothPrivacy.setOffline(true)
        assertEquals(ThothMacDictation.Reply.Offline, ThothStt.transcribe(base, "t", pcm1s, ThothStt.Handle()))
        assertEquals(0, hits.get())
        assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.VOICE_HINGLISH))
    }

    @Test fun killSwitchCutsAHinglishChunkThatIsInFlight() {
        val out = AtomicReference<ThothMacDictation.Reply?>()
        val worker = Thread { out.set(ThothStt.transcribe("$base/slow", "t", pcm1s, ThothStt.Handle())) }
        worker.start()
        val deadline = System.currentTimeMillis() + 5000
        while (hits.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, hits.get())
        ThothPrivacy.setOffline(true)
        worker.join(5000)
        assertFalse(worker.isAlive)
        assertEquals(ThothMacDictation.Reply.Offline, out.get())
    }

    @Test fun wrongTokenAndUnreachableMacAreDistinct() {
        assertEquals(ThothMacDictation.Reply.BadToken, ThothStt.transcribe("$base/denied", "bad", pcm1s, ThothStt.Handle()))
        val dead = server.address.port + 1
        assertEquals(ThothMacDictation.Reply.Unreachable, ThothStt.transcribe("http://127.0.0.1:$dead", "t", pcm1s, ThothStt.Handle()))
    }

    @Test fun missingEndpointOrTokenNeverOpensTheNetwork() {
        assertTrue(ThothStt.transcribe("", "t", pcm1s, ThothStt.Handle()) is ThothMacDictation.Reply.Failed)
        assertTrue(ThothStt.transcribe(base, "", pcm1s, ThothStt.Handle()) is ThothMacDictation.Reply.Failed)
        assertEquals(0, hits.get())
    }

    // ---------- offline state on the AI key ----------
    @Test fun aiKeyShowsOfflineState() {
        assertEquals("AI", ThothPrivacy.aiLabel(false))
        assertEquals("AI off", ThothPrivacy.aiLabel(true))
        assertTrue(ThothPrivacy.aiDescription(true).contains("offline"))
        assertFalse(ThothPrivacy.aiDescription(false).contains("offline"))
        var notified = 0
        ThothPrivacy.stateListener = { notified++ }
        ThothPrivacy.setOffline(true)
        assertTrue(ThothPrivacy.isOffline())
        ThothPrivacy.setOffline(false)
        assertFalse(ThothPrivacy.isOffline())
        assertEquals(2, notified)
    }

    @Test fun switchStateSurvivesRestart() {
        ThothPrivacy.setOffline(true)
        assertEquals("1", store.map["offline"])
        ThothPrivacy.attachStore(store)  // "restart": same persisted store
        assertTrue(ThothPrivacy.isOffline())
    }
}
