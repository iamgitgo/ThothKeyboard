// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.os.Handler
import android.os.Looper

/**
 * Thoth F: Android glue for the voice note (the logic is [ThothNoteSession]). Records only after a tap, 16 kHz mono, audio
 * chunks go one at a time to the Mac's `/v1/stt` (gated by [ThothPrivacy] as "Voice note") and are gone as soon as they
 * are sent. No file is ever written. The caller ([HermesController]) shows the recording row and the transcript bar.
 */
object ThothVoiceNote {
    interface Listener {
        /** Once a second while recording. */
        fun onTick()
        /** Microphone closed, replies still coming. */
        fun onStopped()
        fun onDone(done: ThothNoteSession.Done)
        fun onFailed(message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: ThothNoteSession? = null
    private var recorder: ThothVoice.MicRecorder? = null
    private var listener: Listener? = null
    private var endpoint = ""
    private var token = ""
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "thoth-note").apply { isDaemon = true } }
    private val handles = HashSet<ThothStt.Handle>()

    val isRecording get() = session?.isRecording == true
    /** Recording or still waiting for the Mac. */
    val isActive get() = session != null
    val seconds get() = session?.seconds ?: 0

    private val tick = object : Runnable {
        override fun run() { if (isRecording) { listener?.onTick(); main.postDelayed(this, 1000) } }
    }

    /** Returns false when the microphone could not be opened. Preconditions (permission, kill switch, field) are the caller's. */
    fun start(ctx: android.content.Context, endpoint: String, token: String, l: Listener): Boolean {
        cancel()
        this.endpoint = endpoint; this.token = token; listener = l
        val s = ThothNoteSession(route, sink)
        val rec = ThothVoice.MicRecorder { block -> main.post { if (session === s) { if (ThothPrivacy.isOffline()) cancel() else s.onAudio(block) } } }
        session = s
        if (!rec.start()) { session = null; listener = null; return false }
        recorder = rec
        main.postDelayed(tick, 1000)
        return true
    }

    /** Stop tap: the microphone closes at once, the transcript arrives through [Listener.onDone]. */
    fun stop() { session?.stop() }

    /** Close, field change, kill switch: audio and text are dropped, nothing is delivered. */
    fun cancel() {
        val s = session
        main.removeCallbacks(tick)
        session = null
        s?.cancel()
        recorder?.stop(); recorder = null
        abortAll()
        listener = null
    }

    private fun abortAll() {
        val all = synchronized(handles) { handles.toList().also { handles.clear() } }
        all.forEach { it.cancel() }
    }

    private val route = object : ThothNoteSession.Route {
        override fun submit(pcm: ShortArray, done: (ThothMacDictation.Reply) -> Unit) {
            val h = ThothStt.Handle()
            synchronized(handles) { handles.add(h) }
            val ep = endpoint; val tk = token
            executor.execute {
                val reply = if (h.cancelled) ThothMacDictation.Reply.Offline else ThothStt.transcribe(ep, tk, pcm, h, ThothPrivacy.Feature.VOICE_NOTE)
                synchronized(handles) { handles.remove(h) }
                main.post { if (!h.cancelled) done(reply) }
            }
        }
        override fun abortAll() = this@ThothVoiceNote.abortAll()
    }

    private val sink = object : ThothNoteSession.Sink {
        override fun onStopRecording() {
            main.removeCallbacks(tick)
            recorder?.stop(); recorder = null
            listener?.onStopped()
        }
        override fun onDone(result: ThothNoteSession.Done) {
            val l = listener; session = null; listener = null
            l?.onDone(result)
        }
        override fun onFailed(message: String) {
            val l = listener; session = null; listener = null
            l?.onFailed(message)
        }
    }
}
