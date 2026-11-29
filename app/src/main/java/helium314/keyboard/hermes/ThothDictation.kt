// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Continuous dictation as a pure state machine (no Android classes), so it is unit-tested with a fake recognizer
 * and a fake clock (ThothDictationTest). Android's SpeechRecognizer ends after every utterance; this keeps the
 * session open: each final result is committed, then the recognizer is restarted (~150 ms) until the user taps the
 * mic again, ~20 s pass without any speech, or the 5 minute hard cap hits.
 *
 * Privacy: the machine only hands text to the [Sink]; it never stores or logs it, and never sees audio.
 */
class ThothDictation(
    private val engine: Engine,
    private val clock: Clock,
    private val sink: Sink,
) {
    /** The platform recognizer. [start] creates it if needed and begins one recognition. */
    interface Engine {
        fun start()
        /** Ask for the final result of what was heard so far (arrives as onResults). */
        fun stopListening()
        /** Destroy the recognizer (BUSY / client errors, and at the end). */
        fun release()
    }

    interface Clock {
        fun now(): Long
        fun postDelayed(ms: Long, r: () -> Unit): Handle
    }
    fun interface Handle { fun cancel() }

    interface Sink {
        /** A final sentence to type at the cursor (already roman-only, trimmed). */
        fun onCommit(text: String)
        /** Live partial text for the bar; null clears it. Never typed into the field. */
        fun onPartial(text: String?)
        /** A short notice for the user (for example "Didn't catch that"). */
        fun onNotice(message: String)
        /** The user tapped stop: close the bar and the mic highlight NOW (a late final result may still be committed). */
        fun onStopping()
        fun onFinished(reason: End, message: String?)
    }

    enum class End { USER, IDLE_TIMEOUT, HARD_CAP, ERROR, PERMISSION, LANGUAGE, CANCELLED, START_FAILED }
    enum class State { IDLE, LISTENING, RESTARTING, STOPPING, DONE }

    var state = State.IDLE
        private set
    val isActive get() = state == State.LISTENING || state == State.RESTARTING
    /** Listening or still finishing: the keyboard must not start a second session meanwhile. */
    val isRunning get() = state != State.IDLE && state != State.DONE

    private var startedAt = 0L
    private var lastActivity = 0L
    private var errors = 0
    private var hardCap: Handle? = null
    private var idleCap: Handle? = null
    private var restartH: Handle? = null
    private var graceH: Handle? = null
    private var notedUnusable = false

    val elapsedMs get() = if (state == State.IDLE) 0L else clock.now() - startedAt

    fun start() {
        if (state != State.IDLE && state != State.DONE) return
        state = State.LISTENING
        startedAt = clock.now(); lastActivity = startedAt; errors = 0; notedUnusable = false
        hardCap = clock.postDelayed(ThothVoiceLogic.MAX_LISTEN_MS) { finish(End.HARD_CAP, "Voice typing stopped (5 minute limit)") }
        armIdle()
        launch()
    }

    /** Tap on the mic again: instant for the user; a final result that is already on its way is still typed. */
    fun userStop() {
        when (state) {
            State.LISTENING -> {
                state = State.STOPPING
                cancelTimers()
                sink.onStopping()
                try { engine.stopListening() } catch (_: Exception) { finish(End.USER, null); return }
                graceH = clock.postDelayed(ThothVoiceLogic.STOP_GRACE_MS) { finish(End.USER, null) }
            }
            State.RESTARTING -> { sink.onStopping(); finish(End.USER, null) } // nothing is being recognised right now
            else -> {}
        }
    }

    /** Field changed / keyboard hidden / kill switch: drop everything, type nothing more. */
    fun cancel() { if (isRunning) finish(End.CANCELLED, null) }

    // ---- recognizer callbacks (the Android listener forwards here) ----

    fun onBeginningOfSpeech() { if (isActive) { activity(); errors = 0 } }

    fun onPartial(alternatives: List<String>?) {
        if (!isActive) return
        activity(); errors = 0
        val p = ThothVoiceLogic.pickDisplay(alternatives)
        sink.onPartial(p)
    }

    fun onResults(alternatives: List<String>?) {
        if (!isRunning) return
        val wasStopping = state == State.STOPPING
        errors = 0
        sink.onPartial(null)
        val pick = ThothVoiceLogic.pickResult(alternatives)
        when {
            pick.text != null -> { activity(); sink.onCommit(pick.text) }
            pick.droppedDevanagari && !notedUnusable -> { notedUnusable = true; sink.onNotice("Didn't catch that in roman letters \u2014 say it again") }
        }
        if (wasStopping) { finish(End.USER, null); return }
        scheduleRestart(ThothVoiceLogic.RESTART_DELAY_MS, release = false)
    }

    fun onError(code: Int) {
        if (!isRunning) return
        sink.onPartial(null)
        if (state == State.STOPPING) { finish(End.USER, null); return } // no match after the stop tap is normal
        when (code) {
            ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT -> scheduleRestart(ThothVoiceLogic.RESTART_DELAY_MS, release = false)
            ERROR_INSUFFICIENT_PERMISSIONS -> finish(End.PERMISSION, ThothVoiceLogic.errorMessage(code))
            ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE -> finish(End.LANGUAGE, ThothVoiceLogic.errorMessage(code))
            else -> { // BUSY, CLIENT, AUDIO, NETWORK, SERVER ...: destroy and recreate, a few tries, then give up
                errors++
                if (errors > ThothVoiceLogic.MAX_ERROR_RETRIES) finish(End.ERROR, ThothVoiceLogic.errorMessage(code))
                else scheduleRestart(ThothVoiceLogic.RECREATE_DELAY_MS * errors, release = true)
            }
        }
    }

    // ---- internals ----

    private fun activity() { lastActivity = clock.now(); armIdle() }

    private fun armIdle() {
        idleCap?.cancel()
        idleCap = clock.postDelayed(ThothVoiceLogic.IDLE_CAP_MS) { finish(End.IDLE_TIMEOUT, "Stopped: no speech for 20 seconds") }
    }

    private fun scheduleRestart(delayMs: Long, release: Boolean) {
        if (state == State.STOPPING || state == State.DONE) return
        state = State.RESTARTING
        if (release) try { engine.release() } catch (_: Exception) {}
        restartH?.cancel()
        restartH = clock.postDelayed(delayMs) { if (state == State.RESTARTING) launch() }
    }

    private fun launch() {
        state = State.LISTENING
        try { engine.start() } catch (_: Exception) {
            errors++
            if (errors > ThothVoiceLogic.MAX_ERROR_RETRIES) finish(End.START_FAILED, "Voice typing could not start")
            else scheduleRestart(ThothVoiceLogic.RECREATE_DELAY_MS * errors, release = true)
        }
    }

    private fun cancelTimers() {
        hardCap?.cancel(); idleCap?.cancel(); restartH?.cancel(); graceH?.cancel()
        hardCap = null; idleCap = null; restartH = null; graceH = null
    }

    private fun finish(reason: End, message: String?) {
        if (state == State.DONE) return
        state = State.DONE
        cancelTimers()
        try { engine.release() } catch (_: Exception) {}
        sink.onPartial(null)
        sink.onFinished(reason, message)
    }

    companion object {
        // values of android.speech.SpeechRecognizer.ERROR_* (kept here so this class stays Android-free)
        const val ERROR_NETWORK_TIMEOUT = 1
        const val ERROR_NETWORK = 2
        const val ERROR_AUDIO = 3
        const val ERROR_SERVER = 4
        const val ERROR_CLIENT = 5
        const val ERROR_SPEECH_TIMEOUT = 6
        const val ERROR_NO_MATCH = 7
        const val ERROR_RECOGNIZER_BUSY = 8
        const val ERROR_INSUFFICIENT_PERMISSIONS = 9
        const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        const val ERROR_LANGUAGE_UNAVAILABLE = 13
    }
}
