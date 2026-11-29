// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.math.sqrt

/**
 * Simple voice-activity chunking for the Hinglish mic (audio is sent to the Mac in pieces, so text appears while the
 * user keeps talking). Pure Kotlin, no Android classes: unit-tested with synthetic audio (ThothChunkerTest).
 *
 * Input: 16 kHz mono PCM16, any block size. Output: [Chunk]s, cut when the speaker pauses for [Config.silenceMs]
 * (default ~700 ms) after speech, or at [Config.maxChunkMs] (12 s) even mid-word. A chunk keeps a little audio before
 * the first loud frame (pre-roll) so word starts are not clipped, and a short tail. Very short blips (clicks, coughs)
 * under [Config.minSpeechMs] of speech are dropped without ever leaving the phone.
 *
 * Threshold: the larger of a fixed floor and a multiple of the running room-noise level, so a noisy room does not turn
 * into endless speech and a quiet one still triggers. Audio lives only in these buffers (memory), never on disk.
 */
class ThothChunker(private val cfg: Config = Config()) {
    data class Config(
        val sampleRate: Int = 16_000,
        val frameMs: Int = 20,
        val silenceMs: Int = 700,
        val maxChunkMs: Int = 12_000,
        val minSpeechMs: Int = 240,
        val startFrames: Int = 4,           // consecutive loud frames that open a chunk (80 ms)
        val preRollMs: Int = 200,
        val tailMs: Int = 160,              // silence kept at the end of a chunk
        val minRms: Double = 450.0,         // absolute floor of the speech threshold (PCM16 units)
        val noiseFactor: Double = 2.8,      // threshold = max(minRms, noiseFloor * noiseFactor)
        val keepFactor: Double = 0.6,       // while inside speech, frames above threshold*keepFactor still count as speech
    ) {
        val frameSamples get() = sampleRate * frameMs / 1000
        val silenceFrames get() = silenceMs / frameMs
        val maxFrames get() = maxChunkMs / frameMs
        val preRollFrames get() = preRollMs / frameMs
        val tailFrames get() = tailMs / frameMs
    }

    /** One piece of speech. [forced] = cut at the 12 s limit rather than at a pause. */
    class Chunk(val pcm: ShortArray, val speechMs: Int, val forced: Boolean) {
        val durationMs get() = pcm.size * 1000 / 16_000
    }

    private val frameLen = cfg.frameSamples
    private var carry = ShortArray(0)
    private val preRoll = ArrayDeque<ShortArray>()
    private val frames = ArrayList<ShortArray>()
    private var speech = false
    private var loudRun = 0
    private var speechFrames = 0
    private var silenceRun = 0
    private var noiseFloor = -1.0

    /** True while a chunk is open (speaker is talking, or in a pause shorter than the cut length). */
    val inSpeech get() = speech

    /** Feed audio of any length; returns the chunks completed by it (usually zero or one). */
    fun feed(samples: ShortArray): List<Chunk> {
        var data = samples
        if (carry.isNotEmpty()) { data = carry + samples; carry = ShortArray(0) }
        val out = ArrayList<Chunk>(0)
        var pos = 0
        while (data.size - pos >= frameLen) {
            val f = data.copyOfRange(pos, pos + frameLen)
            pos += frameLen
            frame(f)?.let { out.add(it) }
        }
        if (pos < data.size) carry = data.copyOfRange(pos, data.size)
        return out
    }

    /** The user stopped: whatever speech is open becomes a last chunk (null when it was only noise). */
    fun flush(): Chunk? {
        carry = ShortArray(0)
        return if (speech) finish(false) else { reset(); null }
    }

    /** Throw everything away (cancel). */
    fun reset() {
        preRoll.clear(); frames.clear(); carry = ShortArray(0)
        speech = false; loudRun = 0; speechFrames = 0; silenceRun = 0
    }

    private fun frame(f: ShortArray): Chunk? {
        val r = rms(f)
        if (noiseFloor < 0) noiseFloor = minOf(r, 1200.0) // first frame calibrates the room (capped, in case speech starts at once)
        val threshold = maxOf(cfg.minRms, noiseFloor * cfg.noiseFactor)
        if (!speech) {
            if (r > threshold) loudRun++ else {
                loudRun = 0
                noiseFloor = noiseFloor * 0.95 + r * 0.05 // learn the room only while nobody is talking
            }
            preRoll.addLast(f)
            while (preRoll.size > cfg.preRollFrames + cfg.startFrames) preRoll.removeFirst()
            if (loudRun >= cfg.startFrames) {
                speech = true
                frames.clear(); frames.addAll(preRoll); preRoll.clear()
                speechFrames = loudRun; silenceRun = 0
            }
            return null
        }
        frames.add(f)
        if (r > threshold * cfg.keepFactor) { speechFrames++; silenceRun = 0 } else silenceRun++
        if (silenceRun >= cfg.silenceFrames) return finish(false)
        if (frames.size >= cfg.maxFrames) return finish(true)
        return null
    }

    private fun finish(forced: Boolean): Chunk? {
        val usable = speechFrames * cfg.frameMs >= cfg.minSpeechMs
        var n = frames.size
        if (silenceRun > cfg.tailFrames) n -= (silenceRun - cfg.tailFrames) // trim the long silence, keep a short tail
        val pcm = ShortArray(n * frameLen)
        for (i in 0 until n) frames[i].copyInto(pcm, i * frameLen)
        val sp = speechFrames * cfg.frameMs
        frames.clear(); preRoll.clear()
        speech = false; loudRun = 0; speechFrames = 0; silenceRun = 0
        return if (usable) Chunk(pcm, sp, forced) else null
    }

    companion object {
        fun rms(f: ShortArray): Double {
            if (f.isEmpty()) return 0.0
            var s = 0.0
            for (v in f) s += v.toDouble() * v
            return sqrt(s / f.size)
        }
    }
}
