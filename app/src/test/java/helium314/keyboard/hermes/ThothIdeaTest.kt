// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class IdeaMemStorage : ThothIdea.Storage {
    val files = LinkedHashMap<String, ByteArray>()
    override fun names() = files.keys.toList()
    override fun read(name: String) = files[name]
    override fun write(name: String, bytes: ByteArray) { files[name] = bytes }
    override fun delete(name: String) { files.remove(name) }
}

/** Not real crypto: XOR + marker, enough to prove the queue never writes plain text or audio through the Storage. */
private object IdeaFakeCrypto : ThothIdea.Crypto {
    override fun seal(plain: ByteArray) = byteArrayOf(9) + ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }
    override fun open(sealed: ByteArray) = if (sealed.isNotEmpty() && sealed[0] == 9.toByte()) ByteArray(sealed.size - 1) { (sealed[it + 1].toInt() xor 0x5A).toByte() } else null
}

private class IdeaFakeStore : ThothPrivacy.Store {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(pairs: Map<String, String>) { map.putAll(pairs) }
}

/** Idea System Phase 1: queue/retry, idempotent ids, voice held privately then deleted, privacy gates, share wording, entry-point wiring. */
@RunWith(RobolectricTestRunner::class)
class ThothIdeaTest {
    private var now = 1_000_000L
    private lateinit var st: IdeaMemStorage
    private lateinit var q: ThothIdea.Queue
    private val pcm = ByteArray(32_000) { (it % 7).toByte() } // 1 s

    @Before fun setUp() { now = 1_000_000L; st = IdeaMemStorage(); q = ThothIdea.Queue(st, IdeaFakeCrypto) }
    @After fun tearDown() { ThothPrivacy.attachStore(null) }

    private fun drain(send: ThothIdea.Sender, tr: ThothIdea.Transcriber = ThothIdea.Transcriber { ThothIdea.Tr.Retry }, force: Boolean = false) = q.drain({ now }, send, tr, force)

    // ---------------------------------------------------------------- basics
    @Test fun idsMatchTheMacRouteRule() {
        val rx = Regex("^[A-Za-z0-9_-]{8,64}$")
        val ids = (1..50).map { ThothIdea.newId() }
        assertTrue(ids.all { rx.matches(it) })
        assertEquals(50, ids.toSet().size)
    }

    @Test fun checkRules() {
        assertEquals(ThothIdea.Check.EMPTY, ThothIdea.check(null))
        assertEquals(ThothIdea.Check.EMPTY, ThothIdea.check("  \n"))
        assertEquals(ThothIdea.Check.OK, ThothIdea.check("a"))
        assertEquals(ThothIdea.Check.OK, ThothIdea.check("x".repeat(ThothIdea.MAX_CHARS)))
        assertEquals(ThothIdea.Check.TOO_LONG, ThothIdea.check("x".repeat(ThothIdea.MAX_CHARS + 1)))
        assertNull(q.addText("   ", ThothIdea.Source.APP, now))
        assertNull(q.addText("x".repeat(ThothIdea.MAX_CHARS + 1), ThothIdea.Source.APP, now))
        assertEquals(0, st.files.size)
    }

    @Test fun backoffGrowsAndCaps() {
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 240_000L), (1..4).map { ThothIdea.backoffMs(it) })
        assertEquals(3_600_000L, ThothIdea.backoffMs(30))
        assertEquals(30_000L, ThothIdea.backoffMs(0))
    }

    @Test fun messagesAreClear() {
        assertEquals("Saved and synced \u2713", ThothIdea.saveMessage(ThothIdea.SaveState.SYNCED))
        assertTrue(ThothIdea.saveMessage(ThothIdea.SaveState.QUEUED_TEXT).startsWith("Saved, will sync"))
        assertTrue(ThothIdea.saveMessage(ThothIdea.SaveState.QUEUED_OFFLINE).contains("offline mode"))
        assertTrue(ThothIdea.saveMessage(ThothIdea.SaveState.QUEUED_VOICE).contains("Voice saved privately"))
        assertNull(ThothIdea.pendingLine(ThothIdea.Counts(0, 0, 0)))
        assertEquals("2 ideas waiting to sync \u00B7 1 voice note waiting", ThothIdea.pendingLine(ThothIdea.Counts(2, 1, 0)))
    }

    // ---------------------------------------------------------------- queue + retry
    @Test fun savedBeforeAnySendAndNothingIsPlainOnDisk() {
        val item = q.addText("Invented: lavender candle for the airport shop", ThothIdea.Source.LOCK, now)!!
        assertEquals(1, q.counts().text)
        val raw = st.files.values.joinToString("") { String(it, Charsets.ISO_8859_1) }
        assertFalse(raw.contains("lavender"), "idea text must be sealed at rest")
        assertEquals("Invented: lavender candle for the airport shop", q.get(item.id)!!.text)
    }

    @Test fun successRemovesTheItemAndSendsSourceAndId() {
        val item = q.addText("hello idea", ThothIdea.Source.SHARE, now)!!
        val seen = ArrayList<Triple<String, String, String>>()
        val r = drain({ id, t, s -> seen.add(Triple(id, t, s)); ThothIdea.Send.Ok })
        assertEquals(1, r.sent); assertEquals(0, r.left)
        assertEquals(listOf(Triple(item.id, "hello idea", "share")), seen)
        assertEquals(0, st.files.size)
    }

    @Test fun unreachableKeepsItAndBacksOffThenRetriesWithTheSameId() {
        val item = q.addText("retry me", ThothIdea.Source.APP, now)!!
        val ids = ArrayList<String>()
        var r = drain({ id, _, _ -> ids.add(id); ThothIdea.Send.Retry })
        assertEquals(ThothIdea.Stop.UNREACHABLE, r.stop); assertEquals(1, r.left)
        assertEquals(30_000L, r.nextDelayMs)
        // too early: nothing is tried
        now += 10_000
        r = drain({ id, _, _ -> ids.add(id); ThothIdea.Send.Ok })
        assertEquals(0, r.sent); assertEquals(1, ids.size)
        // due: sent, same client id as before (so the Mac cannot duplicate)
        now += 25_000
        r = drain({ id, _, _ -> ids.add(id); ThothIdea.Send.Ok })
        assertEquals(1, r.sent); assertEquals(listOf(item.id, item.id), ids)
        assertEquals(0, st.files.size)
    }

    @Test fun lostAcknowledgementResendsSameIdAndMacAnswersDuplicate() {
        // the Mac saved it but the reply was lost: phone sees Retry, tries again with the same id; the Mac says ok/duplicate
        val item = q.addText("ack lost", ThothIdea.Source.KEYBOARD, now)!!
        val macSaw = HashSet<String>()
        drain({ id, _, _ -> macSaw.add(id); ThothIdea.Send.Retry })
        now += 40_000
        drain({ id, _, _ -> macSaw.add(id); ThothIdea.Send.Ok })
        assertEquals(setOf(item.id), macSaw)
    }

    @Test fun offlineModeKeepsItWithoutCountingAFailure() {
        val item = q.addText("offline mode on", ThothIdea.Source.APP, now)!!
        val r = drain({ _, _, _ -> ThothIdea.Send.Offline })
        assertEquals(ThothIdea.Stop.OFFLINE, r.stop); assertEquals(1, r.left)
        assertEquals(0, q.get(item.id)!!.attempts)
        assertEquals(0L, r.nextDelayMs) // due again the moment the switch is off
    }

    @Test fun badTokenStopsWithoutLosingAnything() {
        q.addText("a", ThothIdea.Source.APP, now); q.addText("b", ThothIdea.Source.APP, now + 1)
        val r = drain({ _, _, _ -> ThothIdea.Send.BadToken })
        assertEquals(ThothIdea.Stop.BAD_TOKEN, r.stop); assertEquals(2, r.left)
    }

    @Test fun rejectedItemIsKeptAsNeedsAttentionAndOthersStillGo() {
        val bad = q.addText("rejected one", ThothIdea.Source.APP, now)!!
        q.addText("good one", ThothIdea.Source.APP, now + 1)
        val sent = ArrayList<String>()
        val r = drain({ _, t, _ -> if (t == "rejected one") ThothIdea.Send.Rejected else { sent.add(t); ThothIdea.Send.Ok } })
        assertEquals(listOf("good one"), sent)
        assertEquals(1, r.stuck); assertNotNull(q.get(bad.id))
        assertEquals(ThothIdea.Counts(0, 0, 1), q.counts())
        q.retryStuck()
        assertEquals(ThothIdea.Counts(1, 0, 0), q.counts())
    }

    @Test fun sendsOldestFirst() {
        q.addText("second", ThothIdea.Source.APP, now + 5); q.addText("first", ThothIdea.Source.APP, now)
        val order = ArrayList<String>()
        drain({ _, t, _ -> order.add(t); ThothIdea.Send.Ok })
        assertEquals(listOf("first", "second"), order)
    }

    @Test fun anUnreadableFileIsSkippedNeverDeleted() {
        val item = q.addText("keep me", ThothIdea.Source.APP, now)!!
        st.files["junk.q"] = byteArrayOf(1, 2, 3)
        val r = drain({ _, _, _ -> ThothIdea.Send.Ok })
        assertEquals(1, r.sent); assertTrue(st.files.containsKey("junk.q")); assertNull(q.get(item.id))
    }

    // ---------------------------------------------------------------- voice held privately, then deleted
    @Test fun voiceIsHeldSealedUntilConvertedThenAudioIsDeleted() {
        val v = q.addVoice(pcm, now)!!
        assertTrue(st.files.containsKey("${v.id}.pcm"))
        assertFalse(String(st.files["${v.id}.pcm"]!!, Charsets.ISO_8859_1) == String(pcm, Charsets.ISO_8859_1), "audio sealed at rest")
        assertEquals(ThothIdea.Counts(0, 1, 0), q.counts())
        // Mac off: nothing is sent, audio stays
        var r = drain({ _, _, _ -> error("must not send text before transcription") }, { ThothIdea.Tr.Retry })
        assertEquals(ThothIdea.Stop.UNREACHABLE, r.stop); assertTrue(st.files.containsKey("${v.id}.pcm"))
        // Mac back: text arrives, audio is deleted, idea is sent under the SAME id with source voice
        now += 40_000
        val sent = ArrayList<Triple<String, String, String>>()
        r = drain({ id, t, s -> sent.add(Triple(id, t, s)); ThothIdea.Send.Ok }, { ThothIdea.Tr.Text("kal supplier se baat karni hai") })
        assertEquals(1, r.converted); assertEquals(1, r.sent)
        assertEquals(listOf(Triple(v.id, "kal supplier se baat karni hai", "voice")), sent)
        assertEquals(0, st.files.size, "no audio and no text left behind")
    }

    @Test fun textIsDurableBeforeTheAudioGoesEvenIfSendingFails() {
        val v = q.addVoice(pcm, now)!!
        val r = drain({ _, _, _ -> ThothIdea.Send.Retry }, { ThothIdea.Tr.Text("note to self") })
        assertEquals(1, r.converted)
        assertFalse(st.files.containsKey("${v.id}.pcm"), "audio deleted once text exists")
        assertEquals("note to self", q.get(v.id)!!.text); assertEquals(ThothIdea.Kind.TEXT, q.get(v.id)!!.kind)
    }

    @Test fun devanagariFromTheMacBecomesRomanOrIsDropped() {
        assertEquals("hello world", ThothIdea.romanOnly("  hello world "))
        assertNull(ThothIdea.romanOnly("   "))
        assertNull(ThothIdea.romanOnly("\u4F60\u597D"))
        val out = ThothIdea.romanOnly("\u0928\u092E\u0938\u094D\u0924\u0947")
        assertTrue(out == null || out.none { it in '\u0900'..'\u097F' })
        val v = q.addVoice(pcm, now)!!
        val sent = ArrayList<String>()
        drain({ _, t, _ -> sent.add(t); ThothIdea.Send.Ok }, { ThothIdea.Tr.Text("\u4F60\u597D") })
        assertTrue(sent.isEmpty()); assertNull(q.get(v.id)); assertEquals(0, st.files.size, "unusable transcript: nothing kept, audio gone")
    }

    @Test fun silenceIsDroppedAndAudioDeleted() {
        q.addVoice(pcm, now)
        val r = drain({ _, _, _ -> error("nothing to send") }, { ThothIdea.Tr.Text("   ") })
        assertEquals(0, r.left); assertEquals(0, st.files.size)
    }

    @Test fun voiceOverTheCapIsRefused() {
        assertNull(q.addVoice(ByteArray(ThothIdea.MAX_PCM_BYTES + 2), now))
        assertNotNull(q.addVoice(ByteArray(ThothIdea.MAX_PCM_BYTES), now))
        assertTrue(ThothIdea.MAX_PCM_BYTES + 44 < ThothStt.MAX_BODY_BYTES, "28 s WAV fits the Mac's 1 MB body cap")
    }

    @Test fun voiceOfflineAndBadTokenKeepTheAudio() {
        val v = q.addVoice(pcm, now)!!
        assertEquals(ThothIdea.Stop.OFFLINE, drain({ _, _, _ -> error("no") }, { ThothIdea.Tr.Offline }).stop)
        assertEquals(ThothIdea.Stop.BAD_TOKEN, drain({ _, _, _ -> error("no") }, { ThothIdea.Tr.BadToken }).stop)
        assertTrue(st.files.containsKey("${v.id}.pcm"))
    }

    // ---------------------------------------------------------------- long recordings go to the Mac in <= 12 s slices (its cap is 15 s)
    @Test fun longRecordingIsSlicedUnderTheMacCapAndNothingIsLost() {
        val sec = ThothStt.SAMPLE_RATE * 2
        val loud = ByteArray(27 * sec) { (if (it % 2 == 0) 100 else 20).toByte() }
        // a quiet gap at 11.2-11.4 s: the first cut should land there, not at 12.0 s
        for (i in (11.2 * sec).toInt() until (11.4 * sec).toInt()) loud[i] = 0
        val parts = ThothIdea.splitPcm(loud)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.size <= 12 * sec && it.size % 2 == 0 })
        assertEquals(loud.size, parts.sumOf { it.size })
        assertTrue(loud.contentEquals(parts.reduce { a, b -> a + b }), "slices rebuild the recording exactly")
        assertTrue(parts[0].size in (11.1 * sec).toInt()..(11.5 * sec).toInt(), "cut at the quiet block, got ${parts[0].size}")
        assertEquals(1, ThothIdea.splitPcm(ByteArray(5 * sec)).size)
        assertTrue(ThothIdea.MAX_RECORD_SECONDS <= 3 * ThothIdea.SLICE_SECONDS)
        assertTrue(ThothIdea.SLICE_SECONDS < 15, "under the server's 15 s limit")
    }

    @Test fun sliceResultsAreJoinedAndFailuresMapToTheRightRetryRule() {
        val pcm = ByteArray(26 * ThothStt.SAMPLE_RATE * 2)
        var n = 0
        val ok = ThothIdeas.transcribe("", "", pcm) { ThothMacDictation.Reply.Text("part ${++n}") }
        assertEquals(ThothIdea.Tr.Text("part 1 part 2 part 3"), ok)
        assertEquals(ThothIdea.Tr.Retry, ThothIdeas.transcribe("", "", pcm) { ThothMacDictation.Reply.Unreachable })
        assertEquals(ThothIdea.Tr.Offline, ThothIdeas.transcribe("", "", pcm) { ThothMacDictation.Reply.Offline })
        assertEquals(ThothIdea.Tr.BadToken, ThothIdeas.transcribe("", "", pcm) { ThothMacDictation.Reply.BadToken })
        assertEquals(ThothIdea.Tr.Rejected, ThothIdeas.transcribe("", "", pcm) { ThothMacDictation.Reply.Failed("Voice chunk was rejected \u2014 try again") })
        assertEquals(ThothIdea.Tr.Retry, ThothIdeas.transcribe("", "", pcm) { ThothMacDictation.Reply.Failed("The Mac could not turn that into text") })
        // second slice fails after the first worked: the whole recording is retried later, nothing half-typed
        var k = 0
        assertEquals(ThothIdea.Tr.Retry, ThothIdeas.transcribe("", "", pcm) { if (++k == 1) ThothMacDictation.Reply.Text("one") else ThothMacDictation.Reply.Unreachable })
    }

    @Test fun pcmRoundTrip() {
        val s = shortArrayOf(0, 1, -1, 32767, -32768, 300)
        assertTrue(s.contentEquals(ThothIdea.pcmToShorts(ThothIdea.shortsToPcm(s))))
    }

    // ---------------------------------------------------------------- share wording
    @Test fun shareWording() {
        assertEquals("https://example.com/p/abc", ThothIdeaShare.compose("", " https://example.com/p/abc "))
        assertEquals("Cool reel\nhttps://example.com/r/1", ThothIdeaShare.compose("Cool reel", "https://example.com/r/1"))
        assertEquals("Title and more", ThothIdeaShare.compose("Title", "Title and more"))
        assertEquals("Only subject", ThothIdeaShare.compose("Only subject", ""))
        assertNull(ThothIdeaShare.compose(" ", " "))
    }

    // ---------------------------------------------------------------- privacy gates on the network path
    private lateinit var server: HttpServer
    private val hits = AtomicInteger()
    private val lastBody = AtomicReference<String>()
    private val lastAuth = AtomicReference<String>()
    private val lastPath = AtomicReference<String>()
    private val lastMethod = AtomicReference<String>()
    private var status = 200

    private fun startServer(): String {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            hits.incrementAndGet()
            lastBody.set(String(ex.requestBody.readBytes())); lastAuth.set(ex.requestHeaders.getFirst("Authorization")); lastPath.set(ex.requestURI.path); lastMethod.set(ex.requestMethod)
            val out = """{"ok":true,"saved":true,"duplicate":false}""".toByteArray()
            ex.sendResponseHeaders(status, out.size.toLong()); ex.responseBody.use { it.write(out) }
        }
        server.start()
        return "http://127.0.0.1:${server.address.port}"
    }

    @Test fun killSwitchBlocksTheSendButTheIdeaStaysQueued() {
        val base = startServer()
        try {
            val priv = IdeaFakeStore(); ThothPrivacy.attachStore(priv); ThothPrivacy.setOffline(true)
            assertEquals(ThothIdea.Send.Offline, ThothIdeas.sendIdea(base, "tok", "id12345678", "text", "app"))
            assertEquals(0, hits.get(), "nothing leaves the phone while offline mode is on")
            assertEquals(0, ThothPrivacy.callsToday(ThothPrivacy.Feature.IDEAS))
            // Save still works: the idea is in the queue
            assertNotNull(q.addText("saved while offline", ThothIdea.Source.LOCK, now))
            val r = drain({ id, t, s -> ThothIdeas.sendIdea(base, "tok", id, t, s) })
            assertEquals(ThothIdea.Stop.OFFLINE, r.stop); assertEquals(1, r.left); assertEquals(0, hits.get())
            // switch off: it goes out
            ThothPrivacy.setOffline(false)
            val r2 = drain({ id, t, s -> ThothIdeas.sendIdea(base, "tok", id, t, s) })
            assertEquals(1, r2.sent); assertEquals(1, hits.get())
            assertEquals(1, ThothPrivacy.callsToday(ThothPrivacy.Feature.IDEAS), "shows in the privacy panel")
        } finally { server.stop(0) }
    }

    @Test fun theOnlyRequestIsAPostToV1IdeaWithBearer() {
        val base = startServer()
        try {
            ThothPrivacy.attachStore(IdeaFakeStore())
            assertEquals(ThothIdea.Send.Ok, ThothIdeas.sendIdea(base, "sekret", "abcdefgh12", "my text", "keyboard"))
            assertEquals("POST", lastMethod.get()); assertEquals("/v1/idea", lastPath.get()); assertEquals("Bearer sekret", lastAuth.get())
            assertEquals("""{"id":"abcdefgh12","text":"my text","source":"keyboard"}""", lastBody.get())
            status = 401; assertEquals(ThothIdea.Send.BadToken, ThothIdeas.sendIdea(base, "bad", "abcdefgh12", "t", "app"))
            status = 400; assertEquals(ThothIdea.Send.Rejected, ThothIdeas.sendIdea(base, "t", "abcdefgh12", "t", "app"))
            status = 502; assertEquals(ThothIdea.Send.Retry, ThothIdeas.sendIdea(base, "t", "abcdefgh12", "t", "app"))
        } finally { server.stop(0) }
    }

    @Test fun noStoreOrNoEndpointFailsClosed() {
        ThothPrivacy.attachStore(null)
        assertEquals(ThothIdea.Send.BadToken, ThothIdeas.sendIdea("", "tok", "abcdefgh12", "t", "app"))
        assertEquals(ThothIdea.Send.Offline, ThothIdeas.sendIdea("http://127.0.0.1:1", "tok", "abcdefgh12", "t", "app")) // no store = offline
    }

    @Test fun unreachableMacIsARetryNotALoss() {
        ThothPrivacy.attachStore(IdeaFakeStore())
        assertEquals(ThothIdea.Send.Retry, ThothIdeas.sendIdea("http://127.0.0.1:1", "tok", "abcdefgh12", "t", "app"))
    }

    // ---------------------------------------------------------------- wiring and static guarantees
    private fun src(rel: String) = File("src/main/java/helium314/keyboard/hermes/$rel").readText()

    @Test fun captureCodeIsWriteOnlyAndLogsNothing() {
        val code = listOf("ThothIdea.kt", "ThothIdeas.kt", "ThothIdeaActivity.kt").joinToString("\n") { src(it) }
        for (bad in listOf("android.util.Log", "Log.d(", "Log.i(", "Log.w(", "Log.e(", "println(", "printStackTrace", "\"GET\"", "/v1/capture", "/v1/vault_search", "/v1/projects", "/v1/clip", "/v1/status", "/v1/ocr"))
            assertFalse(code.contains(bad), "capture code must not contain $bad")
        assertTrue(src("ThothIdeas.kt").contains("ThothPrivacy.begin(ThothPrivacy.Feature.IDEAS)"))
        assertFalse(src("ThothIdeaActivity.kt").contains("requestDismissKeyguard"), "never asks to unlock")
        assertTrue(src("ThothIdeaActivity.kt").contains("setShowWhenLocked(true)"))
    }

    @Test fun manifestRegistersTheCaptureScreenShareTargetAndLaunchEntry() {
        val m = File("src/main/AndroidManifest.xml").readText()
        val act = m.substringAfter("hermes.ThothIdeaActivity\"").substringBefore("/>")
        assertTrue(act.contains("android:showWhenLocked=\"true\""))
        assertTrue(act.contains("android:exported=\"false\""))
        // idea capture v2: the aliases now target the invisible trampoline, never the old screen
        val share = m.substringAfter("ThothIdeaShareAlias").substringBefore("</activity-alias>")
        assertTrue(share.contains("android:label=\"Add to Ideas\"") && share.contains("android.intent.action.SEND") && share.contains("text/plain"))
        assertTrue(share.contains("hermes.ThothNewIdeaActivity") && !share.contains("hermes.ThothIdeaActivity"))
        val launch = m.substringAfter("ThothIdeaLaunchAlias").substringBefore("</activity-alias>")
        assertTrue(launch.contains("android.intent.category.LAUNCHER"))
        assertTrue(launch.contains("android:label=\"New idea\"") && launch.contains("hermes.ThothNewIdeaActivity") && !launch.contains("hermes.ThothIdeaActivity"))
        assertTrue(m.contains("ThothIdeaSyncService") && m.contains("BIND_JOB_SERVICE"))
        assertTrue(m.contains("android.permission.ACCESS_NETWORK_STATE"), "the retry job has a network constraint: without this permission schedule() throws")
        assertTrue(m.contains("android.permission.RECEIVE_BOOT_COMPLETED"), "persisted job")
    }

    @Test fun keyboardDoors() {
        assertTrue(ThothLayout.StripSlot.entries.any { it.id == "idea" })
        assertEquals(ThothLayout.StripSlot.IDEA, ThothLayout.StripSlot.fromId("idea"))
        assertEquals(ThothLayout.StripSlot.CLIPBOARD, ThothLayout.StripSlot.DEFAULT, "default slot unchanged")
        assertEquals(listOf("idea", "idea_bar", "idea_field", "isha"), ThothCommand.defaultFor('I')!!.items)
        assertEquals("Idea", ThothCommand.defaultFor('I')!!.label)
        val field = ThothCommand.item("idea_field")!!
        assertTrue(field.confirm, "saving the field text keeps its confirm tap")
        assertFalse(ThothCommand.item("idea")!!.network, "opening the box works offline")
        assertFalse(field.network, "saving locally works offline")
        assertNotEquals(ThothCommand.item("idea")!!.act, ThothCommand.item("idea_field")!!.act)
    }
}
