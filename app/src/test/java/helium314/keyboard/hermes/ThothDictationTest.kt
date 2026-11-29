// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.ThothDictation.End
import helium314.keyboard.hermes.ThothDictation.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** JVM tests for the continuous-dictation restart state machine: fake recognizer + fake clock, no phone. */
class ThothDictationTest {
    private class FakeClock : ThothDictation.Clock {
        var t = 0L
        private class Task(val at: Long, val seq: Int, val r: () -> Unit) { var cancelled = false }
        private val tasks = ArrayList<Task>()
        private var seq = 0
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

    private class FakeEngine : ThothDictation.Engine {
        var starts = 0; var releases = 0; var stopListens = 0
        var failNextStart = 0
        override fun start() { if (failNextStart > 0) { failNextStart--; throw IllegalStateException("x") }; starts++ }
        override fun stopListening() { stopListens++ }
        override fun release() { releases++ }
    }

    private class FakeSink : ThothDictation.Sink {
        val commits = ArrayList<String>(); val partials = ArrayList<String?>(); val notices = ArrayList<String>()
        var stopping = 0; var finished: End? = null; var message: String? = null
        override fun onCommit(text: String) { commits.add(text) }
        override fun onPartial(text: String?) { partials.add(text) }
        override fun onNotice(message: String) { notices.add(message) }
        override fun onStopping() { stopping++ }
        override fun onFinished(reason: End, message: String?) { finished = reason; this.message = message }
    }

    private val clock = FakeClock(); private val engine = FakeEngine(); private val sink = FakeSink()
    private val d = ThothDictation(engine, clock, sink)

    @Test fun startsTheRecogniserOnce() {
        d.start()
        assertEquals(1, engine.starts); assertEquals(State.LISTENING, d.state); assertTrue(d.isActive)
    }

    @Test fun resultsKeepTheSessionOpenAndRestartAfter150ms() {
        d.start()
        d.onResults(listOf("hello there"))
        assertEquals(listOf("hello there"), sink.commits)
        assertEquals(State.RESTARTING, d.state)
        assertEquals(1, engine.starts)                 // not yet: 150 ms delay
        clock.advance(149); assertEquals(1, engine.starts)
        clock.advance(1);   assertEquals(2, engine.starts); assertEquals(State.LISTENING, d.state)
        assertEquals(0, engine.releases)               // same recogniser reused
        d.onResults(listOf("second sentence"))
        clock.advance(150)
        d.onResults(listOf("third one"))
        assertEquals(listOf("hello there", "second sentence", "third one"), sink.commits) // appended in order, nothing replaced
        assertNull(sink.finished)
    }

    @Test fun partialsGoToTheBarOnlyNeverCommitted() {
        d.start()
        d.onPartial(listOf("hel")); d.onPartial(listOf("hello th"))
        assertEquals(listOf<String>(), sink.commits)
        assertEquals(listOf<String?>("hel", "hello th"), sink.partials)
        d.onResults(listOf("hello there"))
        assertNull(sink.partials.last())               // partial cleared when the final arrives
    }

    @Test fun noMatchAndSpeechTimeoutJustRestart() {
        d.start()
        d.onError(ThothDictation.ERROR_NO_MATCH);        clock.advance(150)
        d.onError(ThothDictation.ERROR_SPEECH_TIMEOUT);  clock.advance(150)
        assertEquals(3, engine.starts); assertEquals(0, engine.releases)
        assertEquals(State.LISTENING, d.state); assertNull(sink.finished)
        assertEquals(listOf<String>(), sink.commits)
    }

    @Test fun busyDestroysAndRecreatesThenGivesUpAfterRetries() {
        d.start()
        d.onError(ThothDictation.ERROR_RECOGNIZER_BUSY)
        assertEquals(1, engine.releases); assertEquals(State.RESTARTING, d.state)
        clock.advance(499); assertEquals(1, engine.starts)
        clock.advance(1);   assertEquals(2, engine.starts)
        // keeps failing: 4 retries allowed, the 5th consecutive error ends it with a message
        repeat(3) { d.onError(ThothDictation.ERROR_RECOGNIZER_BUSY); clock.advance(5_000) }
        assertNull(sink.finished)
        d.onError(ThothDictation.ERROR_RECOGNIZER_BUSY)
        assertEquals(End.ERROR, sink.finished); assertTrue(sink.message!!.contains("busy"))
    }

    @Test fun aGoodResultResetsTheErrorCounter() {
        d.start()
        repeat(3) { d.onError(ThothDictation.ERROR_CLIENT); clock.advance(5_000) }
        d.onResults(listOf("fine")); clock.advance(150)
        repeat(3) { d.onError(ThothDictation.ERROR_CLIENT); clock.advance(5_000) }
        assertNull(sink.finished)
    }

    @Test fun clientAndNetworkErrorsRecreateTheRecogniser() {
        d.start()
        d.onError(ThothDictation.ERROR_CLIENT); assertEquals(1, engine.releases)
        clock.advance(500)
        d.onError(ThothDictation.ERROR_NETWORK); assertEquals(2, engine.releases)
        clock.advance(1_000)
        assertEquals(3, engine.starts); assertNull(sink.finished)
    }

    @Test fun permissionAndLanguageErrorsEndImmediately() {
        d.start(); d.onError(ThothDictation.ERROR_INSUFFICIENT_PERMISSIONS)
        assertEquals(End.PERMISSION, sink.finished)
        val s2 = FakeSink(); val d2 = ThothDictation(FakeEngine(), FakeClock(), s2)
        d2.start(); d2.onError(ThothDictation.ERROR_LANGUAGE_NOT_SUPPORTED)
        assertEquals(End.LANGUAGE, s2.finished)
    }

    @Test fun userStopIsInstantAndKeepsCommittedText() {
        d.start()
        d.onResults(listOf("one")); clock.advance(150)
        d.userStop()
        assertEquals(1, sink.stopping)                 // bar/highlight closed right now
        assertFalse(d.isActive)
        assertEquals(1, engine.stopListens)
        assertEquals(listOf("one"), sink.commits)
        d.onResults(listOf("two"))                     // the last utterance's final result is still typed
        assertEquals(listOf("one", "two"), sink.commits)
        assertEquals(End.USER, sink.finished)
        clock.advance(10_000)                          // nothing restarts afterwards
        assertEquals(2, engine.starts)
    }

    @Test fun userStopWithNoResultClosesAfterTheGraceTimeOrOnError() {
        d.start(); d.userStop()
        assertNull(sink.finished)
        clock.advance(ThothVoiceLogic.STOP_GRACE_MS)
        assertEquals(End.USER, sink.finished)
        val s2 = FakeSink(); val d2 = ThothDictation(FakeEngine(), FakeClock(), s2)
        d2.start(); d2.userStop(); d2.onError(ThothDictation.ERROR_NO_MATCH)
        assertEquals(End.USER, s2.finished); assertEquals(listOf<String>(), s2.commits)
    }

    @Test fun userStopBetweenRestartsFinishesAtOnce() {
        d.start(); d.onResults(listOf("a"))             // now RESTARTING (150 ms gap)
        d.userStop()
        assertEquals(End.USER, sink.finished); assertEquals(1, sink.stopping)
        clock.advance(1_000); assertEquals(1, engine.starts)   // the pending restart was cancelled
    }

    @Test fun twentySecondsWithoutSpeechEndsTheSession() {
        d.start()
        // an endless no-match / timeout cycle with no speech
        var elapsed = 0L
        while (elapsed < 17_000L) { d.onError(ThothDictation.ERROR_SPEECH_TIMEOUT); clock.advance(2_000); elapsed += 2_000 }
        assertNull(sink.finished)
        clock.advance(2_000)
        assertEquals(End.IDLE_TIMEOUT, sink.finished); assertEquals(State.DONE, d.state)
    }

    @Test fun speechResetsTheSilenceCap() {
        d.start()
        clock.advance(15_000); d.onPartial(listOf("hi"))     // activity at 15 s
        clock.advance(15_000)                                  // 30 s total, only 15 s since speech
        assertNull(sink.finished)
        clock.advance(5_000)
        assertEquals(End.IDLE_TIMEOUT, sink.finished)
    }

    @Test fun fiveMinuteHardCapEndsEvenWhileTalking() {
        d.start()
        var t = 0L
        while (t < 290_000L) { clock.advance(10_000); t += 10_000; d.onResults(listOf("blah")); clock.advance(150); t += 150 }
        assertNull(sink.finished)
        clock.advance(10_000)
        assertEquals(End.HARD_CAP, sink.finished)
        assertTrue(sink.commits.isNotEmpty())                  // everything before the cap stays
    }

    @Test fun devanagariIsNeverCommitted() {
        d.start()
        d.onResults(listOf("\u0915\u0932 \u092E\u093F\u0932\u0924\u0947 \u0939\u0948\u0902"))
        assertEquals(listOf("kal milte hain"), sink.commits)
        clock.advance(150)
        d.onResults(listOf("\u0938\u0902\u0938\u094D\u0915\u0943\u0924\u093F\u0915 \u0935\u093F\u0935\u093F\u0927\u0924\u093E \u0905\u0928\u0941\u092D\u0935"))
        assertEquals(1, sink.commits.size)                     // dropped, not typed
        assertEquals(1, sink.notices.size)
        assertTrue(sink.commits.none { ThothRoman.containsDevanagari(it) })
        d.onPartial(listOf("\u0915\u0932"))
        assertTrue(sink.partials.none { ThothRoman.containsDevanagari(it) })
    }

    @Test fun cancelTypesNothingMoreAndIgnoresLateCallbacks() {
        d.start(); d.cancel()
        assertEquals(End.CANCELLED, sink.finished)
        d.onResults(listOf("late")); d.onError(ThothDictation.ERROR_NO_MATCH)
        assertEquals(listOf<String>(), sink.commits)
        clock.advance(60_000); assertEquals(1, engine.starts)
    }

    @Test fun engineStartFailureRetriesThenReports() {
        engine.failNextStart = 10
        d.start()
        repeat(6) { clock.advance(10_000) }
        assertEquals(End.START_FAILED, sink.finished)
    }

    @Test fun secondStartWhileRunningIsIgnored() {
        d.start(); d.start()
        assertEquals(1, engine.starts)
    }

    @Test fun elapsedTimeFollowsTheClock() {
        d.start(); clock.advance(7_400)
        assertEquals(7_400L, d.elapsedMs)
    }
}
