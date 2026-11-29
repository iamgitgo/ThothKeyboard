// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** JVM tests for the voice-activity chunker with synthetic audio (no microphone, no phone). */
class ThothChunkerTest {
    private val rate = 16_000
    private fun samples(ms: Int) = rate * ms / 1000
    /** Square wave: rms == amp. */
    private fun tone(ms: Int, amp: Int = 3000) = ShortArray(samples(ms)) { i -> (if ((i / 20) % 2 == 0) amp else -amp).toShort() }
    private fun quiet(ms: Int, amp: Int = 60) = tone(ms, amp)
    private fun cat(vararg parts: ShortArray): ShortArray { var o = ShortArray(0); for (p in parts) o += p; return o }
    private fun feedAll(c: ThothChunker, audio: ShortArray, block: Int = 1600): List<ThothChunker.Chunk> {
        val out = ArrayList<ThothChunker.Chunk>(); var i = 0
        while (i < audio.size) { out += c.feed(audio.copyOfRange(i, minOf(audio.size, i + block))); i += block }
        return out
    }

    @Test fun silenceAloneNeverMakesAChunk() {
        val c = ThothChunker()
        assertTrue(feedAll(c, quiet(10_000)).isEmpty())
        assertFalse(c.inSpeech)
        assertNull(c.flush())
    }

    @Test fun cutsAfterAbout700msOfSilence() {
        val c = ThothChunker()
        val chunks = feedAll(c, cat(quiet(500), tone(1000), quiet(2000)))
        assertEquals(1, chunks.size)
        val ch = chunks[0]
        assertFalse(ch.forced)
        // ~200 ms pre-roll + 1000 ms speech + 160 ms tail (the rest of the silence is trimmed)
        assertTrue(ch.durationMs in 1200..1500, "duration ${ch.durationMs}")
        assertTrue(ch.speechMs in 900..1300, "speech ${ch.speechMs}")
    }

    @Test fun cutHappensAtTheSilenceLimitNotBefore() {
        val c = ThothChunker()
        val chunks = ArrayList<ThothChunker.Chunk>()
        chunks += c.feed(cat(quiet(300), tone(1000)))
        // 600 ms of silence: still one open chunk
        chunks += c.feed(quiet(600))
        assertTrue(chunks.isEmpty()); assertTrue(c.inSpeech)
        // 120 more ms crosses 700 ms
        chunks += c.feed(quiet(120))
        assertEquals(1, chunks.size); assertFalse(c.inSpeech)
    }

    @Test fun shortPauseInsideASentenceDoesNotCut() {
        val c = ThothChunker()
        val chunks = feedAll(c, cat(quiet(300), tone(800), quiet(400), tone(800), quiet(1500)))
        assertEquals(1, chunks.size)
        assertTrue(chunks[0].speechMs >= 1500)
    }

    @Test fun longPauseSplitsIntoTwoChunks() {
        val c = ThothChunker()
        val chunks = feedAll(c, cat(quiet(300), tone(800), quiet(900), tone(800), quiet(1500)))
        assertEquals(2, chunks.size)
    }

    @Test fun nothingIsSentBeyondTwelveSeconds() {
        val c = ThothChunker()
        val chunks = feedAll(c, cat(quiet(300), tone(30_000), quiet(1500)))
        assertTrue(chunks.size >= 3, "30 s of speech must be cut: got ${chunks.size}")
        chunks.forEach { assertTrue(it.durationMs <= 12_000, "chunk ${it.durationMs} ms is over 12 s") }
        assertTrue(chunks.first().forced)
        val total = chunks.sumOf { it.speechMs }
        assertTrue(total >= 28_000, "audio must not be lost at the cuts: $total ms")
    }

    @Test fun clicksAndCoughsUnder240msAreDropped() {
        val c = ThothChunker()
        assertTrue(feedAll(c, cat(quiet(500), tone(100), quiet(2000), tone(160), quiet(2000))).isEmpty())
    }

    @Test fun stoppingFlushesTheOpenChunk() {
        val c = ThothChunker()
        assertTrue(feedAll(c, cat(quiet(300), tone(1500))).isEmpty())
        assertTrue(c.inSpeech)
        val last = assertNotNull(c.flush())
        assertTrue(last.speechMs >= 1400)
        assertFalse(c.inSpeech)
        assertNull(c.flush())
    }

    @Test fun stoppingDuringJustNoiseGivesNothing() {
        val c = ThothChunker()
        feedAll(c, cat(quiet(300), tone(100)))
        assertNull(c.flush())
    }

    @Test fun blockSizeDoesNotMatter() {
        val audio = cat(quiet(400), tone(900), quiet(1000), tone(1200), quiet(1500))
        val a = feedAll(ThothChunker(), audio, 1600).map { it.pcm.size to it.speechMs }
        val b = feedAll(ThothChunker(), audio, 7).map { it.pcm.size to it.speechMs }
        val d = feedAll(ThothChunker(), audio, 320).map { it.pcm.size to it.speechMs }
        assertEquals(2, a.size)
        assertEquals(a, b); assertEquals(a, d)
    }

    @Test fun wordStartIsNotClipped() {
        val c = ThothChunker()
        val chunks = feedAll(c, cat(quiet(1000), tone(1000), quiet(1500)))
        val ch = chunks.single()
        // the first samples of the chunk are the pre-roll (quiet), i.e. audio from before the first loud frame
        val head = ch.pcm.copyOfRange(0, samples(100))
        assertTrue(ThothChunker.rms(head) < 500, "pre-roll missing")
        assertTrue(ch.durationMs >= 1000 + 150)
    }

    @Test fun roomNoiseIsLearnedAndDoesNotCountAsSpeech() {
        val c = ThothChunker()
        // steady room noise at rms 300 (below the 450 floor), then speech 3000
        val chunks = feedAll(c, cat(tone(3000, 300), tone(1000, 3000), tone(2000, 300)))
        assertEquals(1, chunks.size)
        assertTrue(chunks[0].speechMs in 900..1300)
    }

    @Test fun resetDropsEverything() {
        val c = ThothChunker()
        feedAll(c, cat(quiet(300), tone(1000)))
        c.reset()
        assertFalse(c.inSpeech); assertNull(c.flush())
    }

    @Test fun framingIsExactlyTwentyMilliseconds() {
        assertEquals(320, ThothChunker.Config().frameSamples)
        assertEquals(35, ThothChunker.Config().silenceFrames)
        assertEquals(600, ThothChunker.Config().maxFrames)
    }
}
