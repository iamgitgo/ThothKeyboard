// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.ThothMacDictation.Reply
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Voice note to text: fake audio + fake Mac route. No phone, no network, no audio kept. */
class ThothNoteSessionTest {
    private class FakeRoute : ThothNoteSession.Route {
        class Req(val pcm: ShortArray, val done: (Reply) -> Unit)
        val reqs = ArrayList<Req>(); var aborted = 0
        override fun submit(pcm: ShortArray, done: (Reply) -> Unit) { reqs.add(Req(pcm, done)) }
        override fun abortAll() { aborted++ }
        fun answer(i: Int, r: Reply) = reqs[i].done(r)
    }

    private class FakeSink : ThothNoteSession.Sink {
        var micStops = 0; var done: ThothNoteSession.Done? = null; var failed: String? = null
        override fun onStopRecording() { micStops++ }
        override fun onDone(result: ThothNoteSession.Done) { done = result }
        override fun onFailed(message: String) { failed = message }
    }

    private val route = FakeRoute(); private val sink = FakeSink()
    private fun session() = ThothNoteSession(route, sink)

    private fun speech(ms: Int) = ShortArray(16 * ms) { i -> if ((i / 40) % 2 == 0) 6000 else -6000 }
    private fun silence(ms: Int) = ShortArray(16 * ms)
    private fun feed(s: ThothNoteSession, a: ShortArray) { var p = 0; while (p < a.size) { val n = minOf(1600, a.size - p); s.onAudio(a.copyOfRange(p, p + n)); p += n } }

    @Test fun twoSentencesBecomeOneTranscriptInOrder() {
        val s = session()
        feed(s, silence(300)); feed(s, speech(1500)); feed(s, silence(900))   // chunk 0 leaves at the pause
        assertEquals(1, route.reqs.size)
        feed(s, speech(1200))                                                 // still open
        s.stop()
        assertEquals(1, sink.micStops); assertFalse(s.isRecording)
        assertEquals(2, route.reqs.size)
        route.answer(1, Reply.Text("second sentence"))                         // answers may come out of order
        assertNull(sink.done)                                                  // waits for chunk 0
        route.answer(0, Reply.Text("first sentence"))
        assertEquals(ThothNoteSession.Done("first sentence second sentence", false), sink.done)
    }

    @Test fun silenceOnlyGivesAnEmptyNoteAndNothingIsSent() {
        val s = session()
        feed(s, silence(3000)); s.stop()
        assertEquals(0, route.reqs.size)
        assertEquals(ThothNoteSession.Done("", false), sink.done)
    }

    @Test fun oneFailedChunkMarksTheNoteIncomplete() {
        val s = session()
        feed(s, speech(1500)); feed(s, silence(900)); feed(s, speech(1500)); s.stop()
        route.answer(0, Reply.Failed("x")); route.answer(1, Reply.Text("only this part"))
        assertEquals(ThothNoteSession.Done("only this part", true), sink.done)
    }

    @Test fun unreachableMacEndsTheNoteWithAClearMessage() {
        val s = session()
        feed(s, speech(1500)); feed(s, silence(900))
        route.answer(0, Reply.Unreachable)
        assertEquals("Voice notes need your Mac \u2014 is Tailscale on?", sink.failed)
        assertEquals(1, sink.micStops); assertEquals(1, route.aborted); assertNull(sink.done)
        feed(s, speech(500)) // audio after the failure is ignored
        assertEquals(1, route.reqs.size)
    }

    @Test fun badTokenIsReported() {
        val s = session(); feed(s, speech(1500)); s.stop()
        route.answer(0, Reply.BadToken)
        assertTrue(sink.failed!!.startsWith("Token rejected"))
    }

    @Test fun cancelDeliversNothingAndDropsLateReplies() {
        val s = session()
        feed(s, speech(1500)); feed(s, silence(900))
        s.cancel()
        assertEquals(1, sink.micStops); assertEquals(1, route.aborted)
        route.answer(0, Reply.Text("late"))
        assertNull(sink.done); assertNull(sink.failed)
        s.stop(); feed(s, speech(500)) // nothing happens after cancel
        assertEquals(1, route.reqs.size)
    }

    @Test fun killSwitchReplyCancels() {
        val s = session(); feed(s, speech(1500)); s.stop()
        route.answer(0, Reply.Offline)
        assertNull(sink.done); assertNull(sink.failed); assertEquals(1, route.aborted)
    }

    @Test fun stopsItselfAtTheThreeMinuteCap() {
        val s = session()
        var t = 0
        while (s.isRecording && t < 200_000) { feed(s, speech(1000)); t += 1000; if (t % 10_000 == 0) feed(s, silence(900)) }
        assertFalse(s.isRecording)
        assertTrue(t in 150_000..181_000, "$t")
        assertEquals(1, sink.micStops)
    }

    @Test fun devanagariFromTheRouteIsNeverKept() {
        val s = session(); feed(s, speech(1500)); s.stop()
        route.answer(0, Reply.Text("\u0915\u0932 \u0936\u093E\u092E milte hain"))
        val t = sink.done!!.text
        assertFalse(t.any { it in '\u0900'..'\u097F' }, t)
    }

    @Test fun clockFormat() {
        assertEquals("0:07", ThothNoteSession.clock(7)); assertEquals("2:05", ThothNoteSession.clock(125))
    }

    @Test fun secondsComeFromTheAudio() {
        val s = session(); feed(s, silence(2500)); assertEquals(2, s.seconds)
    }
}
