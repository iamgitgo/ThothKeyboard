// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.ThothMacDictation.End
import helium314.keyboard.hermes.ThothMacDictation.Reply
import helium314.keyboard.hermes.ThothMacDictation.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hinglish dictation session: fake audio feed + fake Mac route + fake clock. No phone, no network. */
class ThothMacDictationTest {
    private class FakeClock : ThothDictation.Clock {
        var t = 0L
        private class Task(val at: Long, val seq: Int, val r: () -> Unit) { var cancelled = false }
        private val tasks = ArrayList<Task>(); private var seq = 0
        override fun now() = t
        override fun postDelayed(ms: Long, r: () -> Unit): ThothDictation.Handle {
            val task = Task(t + ms, seq++, r); tasks.add(task)
            return ThothDictation.Handle { task.cancelled = true }
        }
        fun advance(ms: Long) {
            val target = t + ms
            while (true) {
                val next = tasks.filter { !it.cancelled && it.at <= target }.minWithOrNull(compareBy({ it.at }, { it.seq })) ?: break
                tasks.remove(next); t = next.at; next.r()
            }
            t = target
        }
    }

    /** Collects requests; the test answers them in any order. */
    private class FakeRoute : ThothMacDictation.Route {
        class Req(val pcm: ShortArray, val done: (Reply) -> Unit) { var answered = false }
        val reqs = ArrayList<Req>(); var aborted = 0
        override fun submit(pcm: ShortArray, done: (Reply) -> Unit) { reqs.add(Req(pcm, done)) }
        override fun abortAll() { aborted++ }
        fun answer(i: Int, r: Reply) { reqs[i].answered = true; reqs[i].done(r) }
    }

    private class FakeSink : ThothMacDictation.Sink {
        val commits = ArrayList<String>(); val notices = ArrayList<String>()
        var stopping = 0; var recordingStops = 0; var finished: End? = null; var message: String? = null
        override fun onCommit(text: String) { commits.add(text) }
        override fun onNotice(message: String) { notices.add(message) }
        override fun onStopping() { stopping++ }
        override fun onStopRecording() { recordingStops++ }
        override fun onFinished(reason: End, message: String?) { finished = reason; this.message = message }
    }

    private val clock = FakeClock(); private val route = FakeRoute(); private val sink = FakeSink()
    private fun session() = ThothMacDictation(clock, route, sink)

    private fun tone(ms: Int, amp: Int = 3000) = ShortArray(16 * ms) { i -> (if ((i / 20) % 2 == 0) amp else -amp).toShort() }
    private fun quiet(ms: Int) = tone(ms, 60)
    /** Feed audio in 100 ms blocks and advance the fake clock with it, like the microphone thread does. */
    private fun play(m: ThothMacDictation, audio: ShortArray) {
        var i = 0
        while (i < audio.size) { m.onAudio(audio.copyOfRange(i, minOf(audio.size, i + 1600))); clock.advance(100); i += 1600 }
    }
    /** "kal shaam" 1 s, pause 1 s */
    private fun sentence(m: ThothMacDictation) = play(m, tone(1000) + quiet(1000))

    @Test fun chunkIsSentAtEachPauseAndTextAppearsWhenItReturns() {
        val m = session(); m.start()
        play(m, quiet(300)); sentence(m)
        assertEquals(1, route.reqs.size); assertTrue(sink.commits.isEmpty(), "nothing typed before the Mac answers")
        route.answer(0, Reply.Text("kal shaam ko milte hain"))
        assertEquals(listOf("kal shaam ko milte hain"), sink.commits)
        sentence(m)
        assertEquals(2, route.reqs.size)
        route.answer(1, Reply.Text("mujhe paise bhej do"))
        assertEquals(listOf("kal shaam ko milte hain", "mujhe paise bhej do"), sink.commits)
        assertEquals(State.LISTENING, m.state)
    }

    @Test fun textIsTypedInSpokenOrderEvenIfTheMacAnswersOutOfOrder() {
        val m = session(); m.start(); play(m, quiet(300))
        sentence(m); sentence(m); sentence(m)
        assertEquals(3, route.reqs.size)
        route.answer(2, Reply.Text("teesra")); assertTrue(sink.commits.isEmpty())
        route.answer(0, Reply.Text("pehla")); assertEquals(listOf("pehla"), sink.commits)
        route.answer(1, Reply.Text("doosra")); assertEquals(listOf("pehla", "doosra", "teesra"), sink.commits)
    }

    @Test fun emptyAnswersTypeNothingButKeepOrder() {
        val m = session(); m.start(); play(m, quiet(300))
        sentence(m); sentence(m)
        route.answer(1, Reply.Text("doosra")); route.answer(0, Reply.Text("  "))
        assertEquals(listOf("doosra"), sink.commits)
    }

    @Test fun devanagariIsNeverTypedEvenIfTheMacSlipsOne() {
        val m = session(); m.start(); play(m, quiet(300))
        sentence(m); sentence(m); sentence(m)
        route.answer(0, Reply.Text("कल शाम को मिलते हैं"))
        route.answer(1, Reply.Text("ॐ \u0904 \u0905\u0904\u0904"))
        route.answer(2, Reply.Text("supplier ko bol do"))
        assertTrue(sink.commits.none { ThothRoman.containsDevanagari(it) }, sink.commits.toString())
        assertEquals("kal shaam ko milte hain", sink.commits.first())
        assertEquals("supplier ko bol do", sink.commits.last())
    }

    @Test fun otherScriptsAreNotTypedEither() {
        val m = session(); m.start(); play(m, quiet(300)); sentence(m)
        route.answer(0, Reply.Text("سپلائر کو بول دو"))
        assertTrue(sink.commits.isEmpty())
    }

    @Test fun macUnreachableEndsWithTheClearMessageAndTypesNothing() {
        val m = session(); m.start(); play(m, quiet(300)); sentence(m)
        route.answer(0, Reply.Unreachable)
        assertEquals(End.UNREACHABLE, sink.finished)
        assertEquals("Hinglish needs your Mac, is Tailscale on?", sink.message)
        assertTrue(sink.commits.isEmpty())
        assertEquals(State.DONE, m.state)
        assertTrue(sink.recordingStops >= 1)
    }

    @Test fun noSilentFallbackNothingElseIsCalledWhenTheMacFails() {
        val m = session(); m.start(); play(m, quiet(300)); sentence(m)
        route.answer(0, Reply.Unreachable)
        // after the end, more audio does nothing: no recogniser, no second route, no text
        play(m, tone(1000) + quiet(1000))
        assertEquals(1, route.reqs.size); assertTrue(sink.commits.isEmpty())
    }

    @Test fun wrongTokenAndKillSwitchHaveTheirOwnEnds() {
        var m = session(); m.start(); play(m, quiet(300)); sentence(m); route.answer(0, Reply.BadToken)
        assertEquals(End.AUTH, sink.finished); assertTrue(sink.message!!.contains("Token"))
        val s2 = FakeSink(); val r2 = FakeRoute()
        m = ThothMacDictation(clock, r2, s2); m.start(); play(m, quiet(300)); sentence(m); r2.answer(0, Reply.Offline)
        assertEquals(End.OFFLINE, s2.finished); assertEquals(ThothPrivacy.OFFLINE_MESSAGE, s2.message)
    }

    @Test fun oneBadChunkIsANoticeThreeInARowEndTheSession() {
        val m = session(); m.start(); play(m, quiet(300))
        sentence(m); route.answer(0, Reply.Failed("try again"))
        assertEquals(State.LISTENING, m.state); assertEquals(listOf("try again"), sink.notices)
        sentence(m); route.answer(1, Reply.Text("theek hai"))   // a good answer resets the count
        sentence(m); route.answer(2, Reply.Failed("x")); sentence(m); route.answer(3, Reply.Failed("x"))
        assertEquals(State.LISTENING, m.state)
        sentence(m); route.answer(4, Reply.Failed("x"))
        assertEquals(End.ERROR, sink.finished)
    }

    @Test fun stopTapIsInstantAndTheLastChunkIsStillTyped() {
        val m = session(); m.start(); play(m, quiet(300)); play(m, tone(1500))   // still talking, no pause yet
        assertEquals(0, route.reqs.size)
        m.userStop()
        assertEquals(1, sink.stopping); assertEquals(1, sink.recordingStops)
        assertEquals(1, route.reqs.size, "the open piece is sent on stop")
        assertEquals(State.STOPPING, m.state); assertNull(sink.finished)
        route.answer(0, Reply.Text("bas itna hi"))
        assertEquals(listOf("bas itna hi"), sink.commits)
        assertEquals(End.USER, sink.finished); assertEquals(State.DONE, m.state)
    }

    @Test fun stopWithNothingPendingFinishesAtOnce() {
        val m = session(); m.start(); play(m, quiet(500))
        m.userStop()
        assertEquals(End.USER, sink.finished); assertEquals(1, sink.stopping); assertEquals(1, sink.recordingStops)
    }

    @Test fun stopWaitsForAnAnswerAlreadyOnItsWayButNotForever() {
        val m = session(); m.start(); play(m, quiet(300)); sentence(m)
        m.userStop()
        assertEquals(State.STOPPING, m.state)
        clock.advance(ThothMacDictation.STOP_GRACE_MS + 10)
        assertEquals(End.USER, sink.finished)
        assertEquals(1, route.aborted)
        route.reqs[0].done(Reply.Text("late"))   // too late: dropped
        assertTrue(sink.commits.isEmpty())
    }

    @Test fun twentySecondsWithoutSpeechEndsTheSession() {
        val m = session(); m.start()
        play(m, quiet(19_000)); assertEquals(State.LISTENING, m.state)
        play(m, quiet(1_500))
        assertEquals(End.IDLE_TIMEOUT, sink.finished)
        assertEquals("Stopped: no speech for 20 seconds", sink.message)
    }

    @Test fun speechKeepsTheSessionAliveAcrossTheIdleCap() {
        val m = session(); m.start()
        repeat(4) { play(m, quiet(12_000)); play(m, tone(800) + quiet(900)) }   // 4 x ~13.7 s with speech inside
        assertEquals(State.LISTENING, m.state, "speech every <20 s must keep it open")
    }

    @Test fun fiveMinutesIsTheHardCap() {
        val m = session(); m.start()
        var t = 0
        while (t < 305_000 && m.isRunning) { play(m, tone(500) + quiet(1500)); t += 2000 }
        assertEquals(End.HARD_CAP, sink.finished)
        assertTrue(sink.message!!.contains("5 minute"))
        assertTrue(m.elapsedMs >= 300_000)
    }

    @Test fun cancelDropsEverythingAndTypesNothing() {
        val m = session(); m.start(); play(m, quiet(300)); sentence(m)
        m.cancel()
        assertEquals(End.CANCELLED, sink.finished); assertEquals(1, route.aborted)
        route.reqs[0].done(Reply.Text("late")); assertTrue(sink.commits.isEmpty())
    }

    @Test fun roomNoiseOnlyNeverReachesTheMac() {
        val m = session(); m.start(); play(m, quiet(15_000))
        assertEquals(0, route.reqs.size)
    }

    @Test fun chunksHandedToTheRouteAreAtMostTwelveSeconds() {
        val m = session(); m.start(); play(m, quiet(300)); play(m, tone(30_000)); play(m, quiet(1500))
        assertTrue(route.reqs.size >= 3)
        route.reqs.forEach { assertTrue(it.pcm.size <= 16_000 * 12, "chunk too long") }
    }

    @Test fun cannotStartTwiceWhileRunning() {
        val m = session(); m.start(); play(m, quiet(300)); sentence(m)
        m.start()
        assertEquals(1, route.reqs.size); assertFalse(sink.finished != null)
    }
}
