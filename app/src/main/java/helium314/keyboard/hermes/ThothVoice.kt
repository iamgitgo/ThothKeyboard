// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.RichInputConnection
import helium314.keyboard.latin.utils.prefs

/**
 * Dictation mic (strip icon + bottom-right key). Approach (a): Android SpeechRecognizer in the keyboard, text typed at
 * the cursor. If no recogniser exists on the phone it falls back to approach (b): HeliBoard's built-in voice key.
 *
 * v2f: CONTINUOUS. A tap opens a session that stays open across pauses and sentences ([ThothDictation] restarts the
 * recogniser after every utterance) until the next tap, ~20 s without speech, or 5 minutes. Final results are typed at
 * the cursor with one space between sentences and a capital after . ? !; partials only show in the bar.
 *
 * v3m: in the HINGLISH toggle state the Android recogniser is not used at all (en-IN cannot do roman Hinglish). The mic
 * records 16 kHz audio, [ThothChunker] cuts it at ~700 ms pauses (max 12 s), each chunk goes to the Mac's Whisper
 * (`/v1/stt`, [ThothStt], gated by [ThothPrivacy] as "Voice (Hinglish)") and the roman text is typed as each chunk
 * returns ([ThothMacDictation]). Mac unreachable = a clear message, never a silent fallback. Audio stays in memory.
 *
 * Rules (English path): records only after a tap, never in password fields, no audio or text is stored or logged (the recogniser is
 * Google's own service; nothing goes through Hermes or the Mac), kill switch blocks it, never types Devanagari.
 */
object ThothVoice {
    private const val PREF_EXPERIMENTAL_HI = "thoth_voice_experimental_hi" // hidden: measure hi-IN, never the default
    private const val PREF_BEEP_MUTED = "thoth_voice_beep_muted"
    private val main = Handler(Looper.getMainLooper())

    private var machine: ThothDictation? = null
    /** Hinglish state: record-on-tap, chunks go to the Mac (Whisper). Null in the English state. See [ThothMacDictation]. */
    private var mac: ThothMacDictation? = null
    private var recorder: MicRecorder? = null
    private var macEndpoint = ""
    private var macToken = ""
    private var recognizer: SpeechRecognizer? = null
    private var intent: Intent? = null
    private var bar: PopupWindow? = null
    private var partialView: TextView? = null
    private var titleView: TextView? = null
    private var imeRef: LatinIME? = null
    private var connRef: RichInputConnection? = null
    private var voiceCall: ThothPrivacy.Call? = null
    private var langLabel = "English"
    private var beepMuted = false
    private var pulse = false
    /** Thoth E: text typed by the current dictation session (memory only, never logged), handed to the "Clean dictation" option when the mic stops normally. */
    private val dictated = StringBuilder()

    /** Normal endings only (you tapped stop, silence, 5 min cap): errors, kill switch and cancels never trigger a clean-up. */
    private fun finishDictation(ime: LatinIME?, normalEnd: Boolean) {
        val typed = dictated.toString(); dictated.setLength(0)
        val conn = connRef
        if (ime == null || conn == null || !normalEnd) return
        if (!ThothWrite.cleanAfterDictation(true, HermesSettings.dictateClean(ime), typed)) return
        main.post { HermesController.onDictationFinished(ime, conn, typed) }
    }

    private fun cleanSuffix(ime: Context) = if (HermesSettings.dictateClean(ime)) " \u00B7 clean-up on" else ""

    /** Strip icon listens here to turn red / pulse. Set by [ThothIconStrip]. */
    var stateListener: ((Boolean) -> Unit)? = null
    /** The bottom-row mic key redraws itself (active state) when this fires. Set by MainKeyboardView. */
    var keyRedraw: (() -> Unit)? = null

    /** True from the start tap until the stop tap (the stop is instant: after it this is false at once). */
    val isListening get() = machine?.isActive == true || mac?.isActive == true

    /** Pulse phase for the key animation (flips every 500 ms while listening). */
    val pulseOn get() = pulse

    /** Mic icon tap: start, or stop when already listening. */
    fun onMicKey(ime: LatinIME, connection: RichInputConnection) {
        if (ThothVoiceNote.isActive) ThothVoiceNote.cancel() // Thoth F: the mic key and a voice note never record together
        if (isListening) { stop(); return }
        machine?.cancel() // a stop that is still waiting for its last result: close it, then start fresh
        mac?.cancel()
        start(ime, connection)
    }

    private fun toast(ctx: Context, msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun start(ime: LatinIME, connection: RichInputConnection) {
        restoreBeepIfStale(ime)
        val info = ime.currentInputEditorInfo
        if (info == null || ThothVoiceLogic.isPasswordField(info.inputType)) {
            toast(ime, "Voice typing is off in password fields"); return
        }
        ThothPrivacy.attach(ime)
        // Thoth H: no dictation in banking / payment apps or payment fields unless Amit overrode this one app
        if (ThothAppBlock.micBlocked(ThothPrivacy.settings(), info.packageName, info.hintText, info.label, info.privateImeOptions)) {
            toast(ime, ThothAppBlock.MIC_OFF_MESSAGE); return
        }
        if (ThothPrivacy.isOffline()) { toast(ime, ThothPrivacy.OFFLINE_MESSAGE); return } // kill switch: no mic, no recogniser, no voice-keyboard fallback
        if (Build.VERSION.SDK_INT >= 23 && ime.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            openPermissionScreen(ime); return
        }
        // Hinglish state: the Android recogniser cannot do roman Hinglish, so the mic records and the MAC turns it into text
        if (ThothLang.isHinglish() && !ime.prefs().getBoolean(PREF_EXPERIMENTAL_HI, false)) { startMac(ime, connection); return }
        if (!SpeechRecognizer.isRecognitionAvailable(ime)) {
            // approach (b): the system voice-typing keyboard
            toast(ime, "No speech service here \u2014 switching to voice typing")
            ime.onCodeInput(KeyCode.VOICE_INPUT, helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE,
                helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE, false)
            return
        }
        val pc = try { ThothPrivacy.begin(ThothPrivacy.Feature.VOICE) } catch (e: HermesException) { toast(ime, e.message ?: ThothPrivacy.OFFLINE_MESSAGE); return }
        pc.abortWith { main.post { cancel() } } // kill switch while listening: recogniser cancelled, nothing more typed
        voiceCall = pc
        imeRef = ime; connRef = connection
        val hinglish = ThothLang.isHinglish()
        langLabel = (if (hinglish) "Hinglish" else "English") + cleanSuffix(ime)
        dictated.setLength(0)
        val experimental = ime.prefs().getBoolean(PREF_EXPERIMENTAL_HI, false)
        val lang = ThothVoiceLogic.recognitionLang(hinglish, experimental)
        intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3) // alternatives: a roman one is preferred over any Devanagari one
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ime.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, ThothVoiceLogic.SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, ThothVoiceLogic.SILENCE_MS)
        }
        val m = ThothDictation(engine, clock, sink)
        machine = m
        showBar(ime)
        muteBeep(ime)
        m.start()
        if (machine === m && m.isRunning) { stateListener?.invoke(true); keyRedraw?.invoke(); tick() }
    }

    internal fun openPermissionScreen(ime: Context) {
        val i = Intent(ime, ThothMicPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ime.startActivity(i) } catch (_: Exception) { toast(ime, "Allow the microphone for Thoth Keyboard in Settings > Apps") }
    }

    /** Tap again: instant. Text already committed stays; a final result that is already on its way is still typed. */
    fun stop() { machine?.userStop(); mac?.userStop() }

    /** Field changed / keyboard hidden / kill switch: drop everything, type nothing more. */
    fun cancel() { machine?.cancel(); mac?.cancel() }

    // ---------------- Hinglish state: record-on-tap, VAD chunks -> Mac Whisper -> text at the cursor ----------------

    private fun startMac(ime: LatinIME, connection: RichInputConnection) {
        val endpoint = HermesSettings.endpoint(ime)
        val token = HermesSettings.token(ime).orEmpty()
        if (endpoint.isBlank() || token.isBlank()) { toast(ime, "Set endpoint + token in the Thoth Keyboard app"); return }
        imeRef = ime; connRef = connection
        macEndpoint = endpoint; macToken = token
        langLabel = "Hinglish" + cleanSuffix(ime)
        dictated.setLength(0)
        val m = ThothMacDictation(clock, macRoute, macSink)
        val rec = MicRecorder { block -> main.post { if (mac === m) { if (ThothPrivacy.isOffline()) m.cancel() else m.onAudio(block) } } }
        if (!rec.start()) { toast(ime, "Microphone problem \u2014 try again"); return }
        mac = m; recorder = rec
        showBar(ime)
        m.start()
        stateListener?.invoke(true); keyRedraw?.invoke(); tick()
    }

    /** Chunks go to the Mac one at a time, in order, off the main thread; replies come back on the main thread. */
    private val macExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "thoth-stt").apply { isDaemon = true } }
    private val macHandles = HashSet<ThothStt.Handle>()
    private val macRoute = object : ThothMacDictation.Route {
        override fun submit(pcm: ShortArray, done: (ThothMacDictation.Reply) -> Unit) {
            val h = ThothStt.Handle()
            synchronized(macHandles) { macHandles.add(h) }
            val ep = macEndpoint; val tk = macToken
            macExecutor.execute {
                val reply = if (h.cancelled) ThothMacDictation.Reply.Offline else ThothStt.transcribe(ep, tk, pcm, h)
                synchronized(macHandles) { macHandles.remove(h) }
                main.post { if (!h.cancelled) done(reply) }
            }
        }
        override fun abortAll() {
            val all = synchronized(macHandles) { macHandles.toList().also { macHandles.clear() } }
            all.forEach { it.cancel() }
        }
    }

    private val macSink = object : ThothMacDictation.Sink {
        override fun onCommit(text: String) {
            val ime = imeRef ?: return
            if (ThothPrivacy.isOffline()) { mac?.cancel(); return }
            val info = ime.currentInputEditorInfo
            if (info == null || ThothVoiceLogic.isPasswordField(info.inputType)) { mac?.cancel(); return }
            val before = ime.currentInputConnection?.getTextBeforeCursor(3, 0) ?: connRef?.getTextBeforeCursor(3, 0)
            val typed = ThothVoiceLogic.compose(before, text)
            if (typed.isNotEmpty()) { ime.onTextInput(typed); dictated.append(typed) }
        }
        override fun onNotice(message: String) { imeRef?.let { toast(it, message) } }
        override fun onStopping() { bar?.dismiss(); bar = null; stateListener?.invoke(false); keyRedraw?.invoke() }
        override fun onStopRecording() { recorder?.stop(); recorder = null }
        override fun onFinished(reason: ThothMacDictation.End, message: String?) {
            val ime = imeRef
            main.removeCallbacks(tickRunnable)
            recorder?.stop(); recorder = null
            mac = null
            bar?.dismiss(); bar = null; partialView = null; titleView = null
            stateListener?.invoke(false); keyRedraw?.invoke()
            if (ime != null && message != null) toast(ime, message)
            finishDictation(ime, reason == ThothMacDictation.End.USER || reason == ThothMacDictation.End.IDLE_TIMEOUT || reason == ThothMacDictation.End.HARD_CAP)
        }
    }

    /** The microphone for the Hinglish path: 16 kHz mono PCM16, 100 ms blocks, read on a helper thread. Memory only. */
    internal class MicRecorder(private val onBlock: (ShortArray) -> Unit) {
        @Volatile private var running = false
        private var ar: AudioRecord? = null
        private var thread: Thread? = null

        @android.annotation.SuppressLint("MissingPermission") // RECORD_AUDIO is checked by the caller before this is created
        fun start(): Boolean {
            val min = AudioRecord.getMinBufferSize(ThothStt.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return false
            val rec = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, ThothStt.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 16_000 * 2))
            } catch (_: Exception) { return false }
            if (rec.state != AudioRecord.STATE_INITIALIZED) { try { rec.release() } catch (_: Exception) {}; return false }
            try { rec.startRecording() } catch (_: Exception) { try { rec.release() } catch (_: Exception) {}; return false }
            ar = rec; running = true
            thread = Thread {
                val buf = ShortArray(1600)
                while (running) {
                    val n = try { rec.read(buf, 0, buf.size) } catch (_: Exception) { -1 }
                    if (n <= 0) { if (!running) break; if (n < 0) break; continue }
                    if (running) onBlock(buf.copyOf(n))
                }
            }.apply { isDaemon = true; name = "thoth-mic"; start() }
            return true
        }

        fun stop() {
            running = false
            val rec = ar ?: return
            ar = null
            try { rec.stop() } catch (_: Exception) {}
            try { rec.release() } catch (_: Exception) {}
        }
    }

    // ---------------- platform pieces behind the state machine ----------------

    private val clock = object : ThothDictation.Clock {
        override fun now() = android.os.SystemClock.elapsedRealtime()
        override fun postDelayed(ms: Long, r: () -> Unit): ThothDictation.Handle {
            val run = Runnable { r() }
            main.postDelayed(run, ms)
            return ThothDictation.Handle { main.removeCallbacks(run) }
        }
    }

    private val engine = object : ThothDictation.Engine {
        override fun start() {
            val ime = imeRef ?: throw IllegalStateException("no ime")
            val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(ime).also { it.setRecognitionListener(listener); recognizer = it }
            r.startListening(intent)
        }
        override fun stopListening() { recognizer?.stopListening() }
        override fun release() {
            val r = recognizer ?: return
            recognizer = null
            try { r.cancel() } catch (_: Exception) {}
            try { r.destroy() } catch (_: Exception) {}
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() { machine?.onBeginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) {
            machine?.onPartial(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        }
        override fun onResults(results: Bundle?) {
            machine?.onResults(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        }
        override fun onError(error: Int) { machine?.onError(error) }
    }

    private val sink = object : ThothDictation.Sink {
        override fun onCommit(text: String) {
            val ime = imeRef ?: return
            if (ThothPrivacy.isOffline()) { machine?.cancel(); return } // kill switch went on: drop the result
            // never type into a password field even if focus moved while listening
            val info = ime.currentInputEditorInfo
            if (info == null || ThothVoiceLogic.isPasswordField(info.inputType)) { machine?.cancel(); return }
            // read the text before the cursor straight from the app's connection (the cached copy is stale after our own commits)
            val before = ime.currentInputConnection?.getTextBeforeCursor(3, 0) ?: connRef?.getTextBeforeCursor(3, 0)
            val typed = ThothVoiceLogic.compose(before, text)
            if (typed.isNotEmpty()) { ime.onTextInput(typed); dictated.append(typed) }
        }
        override fun onPartial(text: String?) { partialView?.text = text ?: "" }
        override fun onNotice(message: String) { imeRef?.let { toast(it, message) } }
        override fun onStopping() { // the stop is instant for the user: bar and highlight go now
            bar?.dismiss(); bar = null
            stateListener?.invoke(false); keyRedraw?.invoke()
        }
        override fun onFinished(reason: ThothDictation.End, message: String?) {
            val ime = imeRef
            main.removeCallbacks(tickRunnable)
            recognizer?.let { try { it.cancel() } catch (_: Exception) {}; try { it.destroy() } catch (_: Exception) {} }
            recognizer = null; intent = null; machine = null
            voiceCall?.end(); voiceCall = null
            bar?.dismiss(); bar = null; partialView = null; titleView = null
            restoreBeep()
            stateListener?.invoke(false); keyRedraw?.invoke()
            if (ime != null) {
                if (reason == ThothDictation.End.PERMISSION) openPermissionScreen(ime)
                else if (message != null) toast(ime, message)
            }
            finishDictation(ime, reason == ThothDictation.End.USER || reason == ThothDictation.End.IDLE_TIMEOUT || reason == ThothDictation.End.HARD_CAP)
        }
    }

    // ---- elapsed time + pulse (500 ms) ----
    private val tickRunnable = Runnable { tick() }
    private fun tick() {
        val mm = mac
        if (mm != null) { // Hinglish: show that chunks are being recognised on the Mac (a status line, never the text)
            if (!mm.isActive) return
            pulse = !pulse
            titleView?.text = ThothVoiceLogic.barTitle(langLabel, mm.elapsedMs)
            partialView?.text = if (mm.pending > 0) "Recognising on your Mac\u2026" else ""
            keyRedraw?.invoke()
            main.postDelayed(tickRunnable, 500)
            return
        }
        val m = machine ?: return
        if (!m.isActive) return
        pulse = !pulse
        titleView?.text = ThothVoiceLogic.barTitle(langLabel, m.elapsedMs)
        keyRedraw?.invoke()
        main.postDelayed(tickRunnable, 500)
    }

    // ---- beep: mute only the notification stream while listening, restore after; flag survives a crash ----
    private fun audio(ctx: Context) = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private fun muteBeep(ime: Context) {
        try {
            val am = audio(ime) ?: return
            if (am.isStreamMute(AudioManager.STREAM_NOTIFICATION)) return // already muted by the user: leave it alone
            am.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_MUTE, 0)
            beepMuted = true
            ime.prefs().edit().putBoolean(PREF_BEEP_MUTED, true).apply()
        } catch (_: Exception) {} // do-not-disturb without policy access can refuse: the beeps are cosmetic
    }

    private fun restoreBeep() {
        val ime = imeRef ?: return
        if (!beepMuted) return
        beepMuted = false
        try { audio(ime)?.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        ime.prefs().edit().putBoolean(PREF_BEEP_MUTED, false).apply()
    }

    /** If the keyboard process died while muted, un-mute on the next start / field change. */
    fun restoreBeepIfStale(ctx: Context) {
        if (beepMuted || !ctx.prefs().getBoolean(PREF_BEEP_MUTED, false)) return
        try { audio(ctx)?.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {}
        ctx.prefs().edit().putBoolean(PREF_BEEP_MUTED, false).apply()
    }

    // ---------------- listening bar (a popup just above the icon strip, so the mic stays visible) ----------------

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()

    private fun showBar(ime: LatinIME) {
        val view = HermesController.anchorView() ?: return
        val ctx = view.context
        val dot = View(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE53935.toInt()) }
            layoutParams = LinearLayout.LayoutParams(dp(view, 12), dp(view, 12)).apply { setMargins(dp(view, 4), 0, dp(view, 10), 0) }
            animate().alpha(0.25f).setDuration(600).withEndAction(object : Runnable {
                override fun run() { if (isAttachedToWindow) animate().alpha(if (alpha < 0.5f) 1f else 0.25f).setDuration(600).withEndAction(this) }
            }).start()
        }
        val title = TextView(ctx).apply {
            text = ThothVoiceLogic.barTitle(langLabel, 0); setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setSingleLine(true)
        }
        val partial = TextView(ctx).apply {
            setTextColor(0xFFCFD8DC.toInt()); textSize = 13f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val hint = TextView(ctx).apply {
            text = ThothVoiceLogic.STOP_HINT; setTextColor(0xFFFFCDD2.toInt()); textSize = 12f; setSingleLine(true)
        }
        titleView = title; partialView = partial
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(partial); addView(hint) }
        val stop = TextView(ctx).apply {
            text = "Stop"; setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setSingleLine(true)
            setPadding(dp(view, 14), dp(view, 6), dp(view, 14), dp(view, 6))
            background = GradientDrawable().apply { cornerRadius = dp(view, 8).toFloat(); setColor(0xFFC62828.toInt()) }
            setOnClickListener { stop() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF1C2B33.toInt())
            setPadding(dp(view, 12), dp(view, 8), dp(view, 12), dp(view, 8))
            addView(dot)
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(stop)
        }
        row.measure(View.MeasureSpec.makeMeasureSpec(view.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val loc = IntArray(2); view.getLocationInWindow(loc)
        val pw = PopupWindow(row, view.width, row.measuredHeight, false)
        pw.isClippingEnabled = false
        pw.showAtLocation(view.rootView, Gravity.NO_GRAVITY, loc[0], loc[1] - row.measuredHeight)
        bar = pw
    }
}
