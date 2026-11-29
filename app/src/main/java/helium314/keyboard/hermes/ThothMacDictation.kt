// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Hinglish dictation session (Mac Whisper route) as a pure state machine, tested with a fake audio feed, fake route
 * and fake clock (ThothMacDictationTest). Everything runs on ONE thread (the main thread in the app); the route
 * delivers its reply back on that thread.
 *
 * Flow: [onAudio] blocks go to [ThothChunker]; each finished chunk is sent to the [Route] (the Mac, /v1/stt);
 * replies are typed at the cursor strictly in chunk order. Ends on the stop tap (a chunk still being recognised is
 * waited for), 20 s without speech, the 5 minute cap, or a route failure. Nothing is stored or logged; text only goes
 * to the [Sink]. Devanagari is never typed (guard in [safe]); an unreachable Mac ends the session with a clear
 * message instead of silently falling back to anything else.
 */
class ThothMacDictation(
    private val clock: ThothDictation.Clock,
    private val route: Route,
    private val sink: Sink,
    private val chunker: ThothChunker = ThothChunker(),
) {
    sealed class Reply {
        data class Text(val text: String) : Reply()
        object Unreachable : Reply()
        object BadToken : Reply()
        object Offline : Reply()
        data class Failed(val message: String) : Reply()
    }

    interface Route {
        /** Send one chunk to the Mac. [done] is called exactly once, on the session thread. */
        fun submit(pcm: ShortArray, done: (Reply) -> Unit)
        /** Drop requests that are still running (cancel / kill switch). */
        fun abortAll()
    }

    interface Sink {
        fun onCommit(text: String)
        fun onNotice(message: String)
        /** Stop tapped: close the bar and the mic highlight NOW; a chunk that is already being recognised is still typed. */
        fun onStopping()
        /** Recording must stop (microphone closed). Called once, at stop / end. */
        fun onStopRecording()
        fun onFinished(reason: End, message: String?)
    }

    enum class End { USER, IDLE_TIMEOUT, HARD_CAP, UNREACHABLE, AUTH, OFFLINE, ERROR, CANCELLED }
    enum class State { IDLE, LISTENING, STOPPING, DONE }

    var state = State.IDLE
        private set
    val isActive get() = state == State.LISTENING
    val isRunning get() = state == State.LISTENING || state == State.STOPPING
    /** Chunks sent and not answered yet. */
    val pending get() = inFlight

    private var startedAt = 0L
    private var lastActivity = 0L
    private var seq = 0
    private var nextCommit = 0
    private var inFlight = 0
    private var failures = 0
    private var notedUnusable = false
    private val ready = HashMap<Int, String?>() // finished replies waiting for their turn (null = nothing to type)
    private var hardCap: ThothDictation.Handle? = null
    private var idleCheck: ThothDictation.Handle? = null
    private var graceH: ThothDictation.Handle? = null

    val elapsedMs get() = if (state == State.IDLE) 0L else clock.now() - startedAt

    fun start() {
        if (state != State.IDLE && state != State.DONE) return
        state = State.LISTENING
        startedAt = clock.now(); lastActivity = startedAt
        seq = 0; nextCommit = 0; inFlight = 0; failures = 0; notedUnusable = false; ready.clear()
        chunker.reset()
        hardCap = clock.postDelayed(ThothVoiceLogic.MAX_LISTEN_MS) { finish(End.HARD_CAP, "Voice typing stopped (5 minute limit)") }
        armIdleCheck(ThothVoiceLogic.IDLE_CAP_MS)
    }

    /** A block of 16 kHz mono PCM16 from the microphone. */
    fun onAudio(samples: ShortArray) {
        if (state != State.LISTENING) return
        val chunks = chunker.feed(samples)
        if (chunker.inSpeech || chunks.isNotEmpty()) lastActivity = clock.now()
        for (c in chunks) { if (state != State.LISTENING) return; send(c) }
    }

    /** Tap on the mic again: instant for the user; the last pause-less chunk is sent and its text is still typed. */
    fun userStop() {
        if (state != State.LISTENING) return
        state = State.STOPPING
        cancelTimers()
        sink.onStopping()
        sink.onStopRecording()
        chunker.flush()?.let { send(it) }
        if (inFlight == 0) { finish(End.USER, null); return }
        graceH = clock.postDelayed(STOP_GRACE_MS) { finish(End.USER, null) }
    }

    /** Field changed / keyboard hidden / kill switch: drop everything, type nothing more. */
    fun cancel() { if (isRunning) finish(End.CANCELLED, null) }

    // ---- internals ----

    private fun send(c: ThothChunker.Chunk) {
        val id = seq++
        inFlight++
        route.submit(c.pcm) { reply -> onReply(id, reply) }
    }

    private fun onReply(id: Int, reply: Reply) {
        if (!isRunning) return // finished or cancelled meanwhile: drop it
        inFlight--
        when (reply) {
            is Reply.Text -> { failures = 0; ready[id] = safe(reply.text) }
            is Reply.Unreachable -> { finish(End.UNREACHABLE, UNREACHABLE_MESSAGE); return }
            is Reply.BadToken -> { finish(End.AUTH, "Token wrong \u2014 fix it in the Thoth app"); return }
            is Reply.Offline -> { finish(End.OFFLINE, ThothPrivacy.OFFLINE_MESSAGE); return }
            is Reply.Failed -> {
                ready[id] = null
                failures++
                if (failures >= MAX_FAILURES) { finish(End.ERROR, "Hinglish voice keeps failing \u2014 try again later"); return }
                sink.onNotice(reply.message)
            }
        }
        drain()
        if (state == State.STOPPING && inFlight == 0) finish(End.USER, null)
    }

    /** Type finished chunks strictly in the order they were spoken. */
    private fun drain() {
        while (ready.containsKey(nextCommit)) {
            val t = ready.remove(nextCommit)
            nextCommit++
            if (!t.isNullOrBlank()) { lastActivity = clock.now(); sink.onCommit(t) }
        }
    }

    /** Roman only, always. Devanagari is turned into roman or dropped; any other non-Latin script is dropped; never typed. */
    private fun safe(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        var out: String? = t
        if (ThothRoman.containsDevanagari(t)) {
            val r = ThothRoman.toRoman(t)
            out = r.text?.trim()?.takeIf { it.isNotBlank() }
        }
        if (out != null && (ThothRoman.containsDevanagari(out) || ThothRoman.hasForeignScript(out))) out = null
        if (out == null && !notedUnusable) { notedUnusable = true; sink.onNotice("Didn't catch that in roman letters \u2014 say it again") }
        return out
    }

    private fun armIdleCheck(ms: Long) {
        idleCheck?.cancel()
        idleCheck = clock.postDelayed(ms) {
            if (state != State.LISTENING) return@postDelayed
            val quiet = clock.now() - lastActivity
            if (quiet >= ThothVoiceLogic.IDLE_CAP_MS) finish(End.IDLE_TIMEOUT, "Stopped: no speech for 20 seconds")
            else armIdleCheck(ThothVoiceLogic.IDLE_CAP_MS - quiet)
        }
    }

    private fun cancelTimers() {
        hardCap?.cancel(); idleCheck?.cancel(); graceH?.cancel()
        hardCap = null; idleCheck = null; graceH = null
    }

    private fun finish(reason: End, message: String?) {
        if (state == State.DONE) return
        val wasListening = state == State.LISTENING
        state = State.DONE
        cancelTimers()
        route.abortAll()
        chunker.reset()
        ready.clear()
        if (wasListening) sink.onStopRecording()
        sink.onFinished(reason, message)
    }

    companion object {
        const val UNREACHABLE_MESSAGE = "Hinglish needs your Mac, is Tailscale on?"
        /** After the stop tap: how long a chunk that is already at the Mac may still take. */
        const val STOP_GRACE_MS = 8_000L
        const val MAX_FAILURES = 3
    }
}
