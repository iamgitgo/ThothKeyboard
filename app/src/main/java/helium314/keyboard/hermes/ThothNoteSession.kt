// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth F: voice note to text, as a pure session (tested with fake audio and a fake route in ThothNoteSessionTest).
 *
 * Record on tap -> [onAudio] blocks go to [ThothChunker] (cut at ~700 ms pauses, max 12 s) -> every chunk goes to the Mac
 * Whisper route ([Route]) -> on [stop] the last open chunk is flushed and, once every reply is in, the transcript is
 * handed to the [Sink] in chunk order. NO audio is kept anywhere: chunks exist only in memory until sent.
 * All calls happen on ONE thread (the app's main thread); the route answers on that thread too.
 *
 * Caps: [MAX_MS] of recording (then it stops by itself). An unreachable Mac or a bad token ends the note with a clear
 * message; a single failed chunk only marks the transcript [Done.incomplete].
 */
class ThothNoteSession(
    private val route: Route,
    private val sink: Sink,
    private val chunker: ThothChunker = ThothChunker(),
) {
    interface Route {
        fun submit(pcm: ShortArray, done: (ThothMacDictation.Reply) -> Unit)
        fun abortAll()
    }

    interface Sink {
        /** Recording must stop now (microphone closed). Called once. */
        fun onStopRecording()
        /** Transcript ready (may be empty = no speech heard). */
        fun onDone(result: Done)
        fun onFailed(message: String)
    }

    data class Done(val text: String, val incomplete: Boolean)
    enum class State { RECORDING, WAITING, DONE, CANCELLED }

    var state = State.RECORDING
        private set
    val isRecording get() = state == State.RECORDING
    /** Seconds recorded so far (from the audio itself, not a clock). */
    val seconds get() = (samples / ThothStt.SAMPLE_RATE).toInt()

    private var samples = 0L
    private var seq = 0
    private var inFlight = 0
    private val parts = HashMap<Int, String>()
    private var incomplete = false
    private var failure: String? = null

    /** Microphone block (16 kHz mono PCM16). */
    fun onAudio(block: ShortArray) {
        if (state != State.RECORDING) return
        samples += block.size
        chunker.feed(block).forEach { send(it) }
        if (samples * 1000 / ThothStt.SAMPLE_RATE >= MAX_MS) stop()
    }

    /** The user tapped Stop (or the cap hit): flush the open chunk and wait for the replies. */
    fun stop() {
        if (state != State.RECORDING) return
        state = State.WAITING
        sink.onStopRecording()
        chunker.flush()?.let { send(it) }
        maybeFinish()
    }

    /** Cancel / kill switch / field change: everything is thrown away, nothing is delivered. */
    fun cancel() {
        if (state == State.DONE || state == State.CANCELLED) return
        val wasRecording = state == State.RECORDING
        state = State.CANCELLED
        chunker.reset(); parts.clear()
        route.abortAll()
        if (wasRecording) sink.onStopRecording()
    }

    private fun send(c: ThothChunker.Chunk) {
        val idx = seq++
        inFlight++
        route.submit(c.pcm) { reply ->
            if (state == State.CANCELLED || state == State.DONE) return@submit
            inFlight--
            when (reply) {
                is ThothMacDictation.Reply.Text -> parts[idx] = safe(reply.text)
                ThothMacDictation.Reply.Unreachable -> failure = failure ?: "Voice notes need your Mac \u2014 is Tailscale on?"
                ThothMacDictation.Reply.BadToken -> failure = failure ?: "Token rejected \u2014 check the Thoth Keyboard app"
                ThothMacDictation.Reply.Offline -> { cancel(); return@submit }
                is ThothMacDictation.Reply.Failed -> incomplete = true
            }
            if (failure != null && state == State.RECORDING) { // end the recording at once, the note cannot be made
                state = State.WAITING; sink.onStopRecording(); chunker.reset(); route.abortAll(); inFlight = 0
            }
            maybeFinish()
        }
    }

    /** Amit's rule: never Devanagari. The Mac already guards; this is the second check (transliterate or drop the chunk). */
    private fun safe(t: String): String = if (ThothRoman.containsDevanagari(t)) (ThothRoman.toRoman(t).text ?: "") else t

    private fun maybeFinish() {
        if (state != State.WAITING) return
        val f = failure
        if (f != null) { state = State.DONE; parts.clear(); sink.onFailed(f); return }
        if (inFlight > 0) return
        state = State.DONE
        val text = (0 until seq).mapNotNull { parts[it]?.trim()?.takeIf { s -> s.isNotEmpty() } }.joinToString(" ")
        parts.clear()
        sink.onDone(Done(text, incomplete))
    }

    companion object {
        /** 3 minutes per note. */
        const val MAX_MS = 180_000L

        fun clock(seconds: Int) = String.format(java.util.Locale.US, "%d:%02d", seconds / 60, seconds % 60)
    }
}
