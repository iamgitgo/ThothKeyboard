// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import helium314.keyboard.latin.LatinIME

/**
 * Diary D3: one-shot "Say it". Starts only after a tap, records one sentence, hands back TEXT; the caller splits it on
 * comma / "and" / "aur", matches it against the owner's items and logs it (ThothDiaryLogic). No audio or text is kept or logged here.
 *
 * English (default): Android's own recogniser (privacy row "Voice": Google speech service, set by Android).
 * Hinglish (the space-bar toggle): the recogniser cannot do roman Hinglish, so the mic records 16 kHz audio into memory and the
 * Mac's Whisper turns it into ROMAN text (`POST /v1/stt`, privacy row "Voice (Hinglish)"); Devanagari never gets through.
 * Both need the network: with the kill switch on, nothing starts. Mac unreachable = a clear message, never a silent fallback.
 */
object ThothDiaryVoice {
    interface Listener {
        /** Recording started ([manualStop] = the row shows a Stop button: the Hinglish mic records until Stop). */
        fun onListening(manualStop: Boolean)
        /** Microphone closed, waiting for the Mac's text. */
        fun onThinking()
        fun onText(text: String)
        fun onFailed(message: String)
    }

    private const val MAX_LISTEN_MS = 20_000L
    private val main = Handler(Looper.getMainLooper())
    private var listener: Listener? = null
    private var recognizer: SpeechRecognizer? = null
    private var recorder: ThothVoice.MicRecorder? = null
    private val pcm = java.io.ByteArrayOutputStream()
    private var call: ThothPrivacy.Call? = null
    private var handle: ThothStt.Handle? = null
    private var hinglish = false
    private var stopTimer: Runnable? = null
    private var macEp = ""
    private var macTk = ""
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "thoth-diary-stt").apply { isDaemon = true } }
    @Volatile private var generation = 0

    val isActive get() = listener != null

    /** Returns a message when it could not start (shown by the caller), else null. Preconditions on the field / lock are the caller's. */
    fun start(ime: LatinIME, l: Listener): String? {
        cancel()
        ThothPrivacy.attach(ime)
        if (ThothPrivacy.isOffline()) return ThothPrivacy.OFFLINE_MESSAGE
        val info = ime.currentInputEditorInfo
        if (info != null && ThothAppBlock.micBlocked(ThothPrivacy.settings(), info.packageName, info.hintText, info.label, info.privateImeOptions)) return ThothAppBlock.MIC_OFF_MESSAGE
        if (Build.VERSION.SDK_INT >= 23 && ime.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ThothVoice.openPermissionScreen(ime); return "Allow the microphone, then tap Say it again"
        }
        ThothVoice.cancel(); ThothVoiceNote.cancel() // the dictation mic and a voice note never record together with this
        val gen = ++generation
        hinglish = ThothLang.isHinglish()
        return if (hinglish) startMac(ime, l, gen) else startAndroid(ime, l, gen)
    }

    // ---------------------------------------------------------------- English: Android recogniser
    private fun startAndroid(ime: LatinIME, l: Listener, gen: Int): String? {
        if (!SpeechRecognizer.isRecognitionAvailable(ime)) return "No speech service here \u2014 use Type it"
        val pc = try { ThothPrivacy.begin(ThothPrivacy.Feature.VOICE) } catch (e: HermesException) { return e.message ?: ThothPrivacy.OFFLINE_MESSAGE }
        pc.abortWith { main.post { cancel() } } // kill switch while listening: nothing more is used
        call = pc; listener = l
        val lang = ThothVoiceLogic.recognitionLang(false, false)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ime.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2_000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2_000L)
        }
        try {
            val r = SpeechRecognizer.createSpeechRecognizer(ime)
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onResults(results: Bundle?) {
                    if (gen != generation) return
                    val best = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().firstNotNullOfOrNull { ThothIdea.romanOnly(it) }
                    finish { if (best.isNullOrBlank()) it.onFailed("Didn't catch that \u2014 tap Say it again") else it.onText(best) }
                }
                override fun onError(error: Int) {
                    if (gen != generation) return
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that \u2014 tap Say it again"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone for Thoth Keyboard"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "The speech service needs a connection"
                        else -> "Speech did not work \u2014 use Type it"
                    }
                    finish { it.onFailed(msg + "") }
                }
            })
            recognizer = r
            r.startListening(intent)
        } catch (_: Exception) { cancel(); return "Speech did not start \u2014 use Type it" }
        l.onListening(false)
        armTimeout(gen) { finish { it.onFailed("Didn't catch that \u2014 tap Say it again") } }
        return null
    }

    // ---------------------------------------------------------------- Hinglish: record, then the Mac's Whisper
    private fun startMac(ime: LatinIME, l: Listener, gen: Int): String? {
        val ep = HermesSettings.endpoint(ime); val tk = HermesSettings.token(ime).orEmpty()
        if (ep.isBlank() || tk.isBlank()) return "Set endpoint + token in the Thoth Keyboard app"
        pcm.reset(); listener = l; macEp = ep; macTk = tk
        val rec = ThothVoice.MicRecorder { block -> main.post {
            if (gen == generation && recorder != null) {
                if (ThothPrivacy.isOffline()) cancel()
                else { pcm.write(ThothIdea.shortsToPcm(block)); if (pcm.size() >= ThothIdea.MAX_PCM_BYTES) stop() }
            }
        } }
        if (!rec.start()) { listener = null; return "Microphone problem \u2014 try again" }
        recorder = rec
        l.onListening(true)
        armTimeout(gen) { stop() }
        return null
    }

    /** Stop tap (Hinglish): the microphone closes at once, the Mac turns the audio into roman text. */
    fun stop() {
        val l = listener ?: return
        val r = recorder ?: return
        recorder = null; r.stop(); clearTimeout()
        val audio = pcm.toByteArray(); pcm.reset()
        val gen = generation
        if (audio.size < 3_200) { finishWith(l) { it.onFailed("Didn't catch that \u2014 tap Say it again") }; return }
        l.onThinking()
        val ep = macEp; val tk = macTk
        val h = ThothStt.Handle(); handle = h
        executor.execute {
            val tr = if (h.cancelled) ThothIdea.Tr.Offline else ThothIdeas.transcribe(ep, tk, audio) { s -> ThothStt.transcribe(ep, tk, s, h, ThothPrivacy.Feature.VOICE_HINGLISH) }
            main.post {
                if (gen != generation || listener !== l) return@post
                finishWith(l) {
                    when (tr) {
                        is ThothIdea.Tr.Text -> { val t = ThothIdea.romanOnly(tr.text); if (t.isNullOrBlank()) it.onFailed("Didn't catch that \u2014 tap Say it again") else it.onText(t) }
                        ThothIdea.Tr.Offline -> it.onFailed(ThothPrivacy.OFFLINE_MESSAGE)
                        ThothIdea.Tr.BadToken -> it.onFailed("Set endpoint + token in the Thoth Keyboard app")
                        ThothIdea.Tr.Retry -> it.onFailed("Can't reach your Mac (Tailscale off?) \u2014 use Type it")
                        ThothIdea.Tr.Rejected -> it.onFailed("The Mac refused that recording \u2014 try a shorter one")
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- shared
    private fun armTimeout(gen: Int, then: () -> Unit) {
        clearTimeout()
        val r = Runnable { if (gen == generation && listener != null) then() }
        stopTimer = r; main.postDelayed(r, MAX_LISTEN_MS)
    }

    private fun clearTimeout() { stopTimer?.let { main.removeCallbacks(it) }; stopTimer = null }

    private fun finish(f: (Listener) -> Unit) { val l = listener ?: return; finishWith(l, f) }

    private fun finishWith(l: Listener, f: (Listener) -> Unit) {
        release()
        f(l)
    }

    private fun release() {
        clearTimeout()
        listener = null
        recognizer?.let { try { it.cancel() } catch (_: Exception) {}; try { it.destroy() } catch (_: Exception) {} }; recognizer = null
        recorder?.stop(); recorder = null; pcm.reset()
        call?.end(); call = null
        handle?.cancel(); handle = null
    }

    /** Close, field change, kill switch: audio and text are dropped, nothing is delivered. */
    fun cancel() { generation++; release() }
}
