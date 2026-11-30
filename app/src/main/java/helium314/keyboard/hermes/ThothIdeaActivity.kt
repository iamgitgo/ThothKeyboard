// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Idea System Phase 1 (B): the capture screen. Opens straight on a text box; big mic; one big Save.
 *
 * - Shows over the lock screen (setShowWhenLocked) and never asks to unlock. WRITE-ONLY: it never reads the vault, and it
 *   never shows the text of ideas that are already queued (only a count).
 * - Save = private sealed queue first, then one send attempt: "Saved and synced" or "Saved, will sync ...".
 * - English mic = the phone's own recogniser, on-device when Android has it (obeys the kill switch like the keyboard mic).
 *   Hinglish mic = a short recording (max 28 s) goes to the Mac's Whisper route; roman letters only. If the Mac cannot be
 *   reached the recording is held privately (sealed) until it can be converted, then deleted. Audio is never logged or kept.
 * - Entry points: Top strip slot / Command layer I (source keyboard), share sheet "Add to Ideas" (alias, source share),
 *   launcher/lock-screen shortcut "Thoth Idea" (alias; source lock when the phone is locked).
 */
class ThothIdeaActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var box: EditText
    private lateinit var status: TextView
    private lateinit var pending: TextView
    private lateinit var save: Button
    private lateinit var mic: Button
    private lateinit var lang: Button
    private var source = ThothIdea.Source.APP
    private var hinglish = false
    private var saving = false
    private var finishing = false

    // English recogniser
    private var machine: ThothDictation? = null
    private var recognizer: SpeechRecognizer? = null
    private var recIntent: Intent? = null
    private var enCall: ThothPrivacy.Call? = null
    // Hinglish recorder
    private var recorder: ThothVoice.MicRecorder? = null
    private val pcm = java.io.ByteArrayOutputStream()
    private var recStart = 0L
    private var converting = false

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThothPrivacy.attach(this)
        // show over the lock screen; nothing here ever asks to dismiss the keyguard, so no PIN prompt comes from this screen
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)

        val incoming = incomingText(intent)
        source = sourceFor(intent)
        buildUi()
        val start = incoming ?: savedInstanceState?.getString(KEY_TEXT) ?: ThothIdeas.draftLoad(this)
        if (!start.isNullOrEmpty()) { box.setText(start); box.setSelection(box.text.length) }
        refreshPending()
        // anything waiting from before gets another try whenever the screen opens
        Thread { try { ThothIdeas.syncNow(applicationContext) } catch (_: Exception) {}; ui.post { refreshPending() } }.start()
        box.requestFocus()
    }

    /** Where this capture came from: share sheet, keyboard door, lock screen (keyguard showing) or the app itself. */
    private fun sourceFor(i: Intent?): ThothIdea.Source {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val extra = i?.getStringExtra(EXTRA_SOURCE)
        return when {
            i?.action == Intent.ACTION_SEND -> ThothIdea.Source.SHARE
            extra != null -> ThothIdea.Source.entries.firstOrNull { it.wire == extra } ?: ThothIdea.Source.APP
            km?.isKeyguardLocked == true -> ThothIdea.Source.LOCK
            else -> ThothIdea.Source.APP
        }
    }

    // singleTask: a share or keyboard door while the box is already open arrives here, not in onCreate
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        source = sourceFor(intent)
        incomingText(intent)?.let { t -> val cur = box.text.toString(); box.setText(if (cur.isBlank()) t else cur.trimEnd() + "\n" + t); box.setSelection(box.text.length) }
        refreshPending()
    }

    override fun onResume() { super.onResume(); if (::pending.isInitialized) refreshPending() }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString(KEY_TEXT, box.text.toString()) }

    override fun onPause() {
        super.onPause()
        stopEnglish(); stopRecording(convert = false, quiet = true)
        if (!finishing) ThothIdeas.draftSave(this, box.text.toString())
    }

    override fun onDestroy() { stopEnglish(); stopRecording(false, true); ui.removeCallbacksAndMessages(null); super.onDestroy() }

    // ---------------------------------------------------------------- UI
    private fun buildUi() {
        val dark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val fg = if (dark) Color.WHITE else Color.parseColor("#1B1B1F")
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = dp(16); setPadding(p, thothTopInset() + dp(8), p, p) }
        col.addView(TextView(this).apply {
            text = "Saved privately on this phone first, then sent to your Mac. Nothing is read back."
            textSize = 13f; setTextColor(if (dark) 0xFFB0B0B8.toInt() else 0xFF55555C.toInt()); setPadding(0, dp(2), 0, dp(10))
        })
        // status line sits ABOVE the box so it stays visible with the keyboard up
        status = TextView(this).apply { textSize = 17f; setTextColor(fg); setPadding(0, 0, 0, dp(6)); minLines = 1; tag = "idea_status" }
        col.addView(status)
        box = EditText(this).apply {
            hint = "Type your idea, or tap the mic"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4; maxLines = 8; gravity = Gravity.TOP or Gravity.START; textSize = 18f
            setHorizontallyScrolling(false)
            tag = "idea_box"
        }
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val micRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(6)) }
        lang = Button(this).apply {
            isAllCaps = false; textSize = 15f; tag = "idea_lang"
            setOnClickListener { if (!micBusy()) { hinglish = !hinglish; refreshMic() } }
        }
        mic = Button(this).apply {
            isAllCaps = false; textSize = 20f; tag = "idea_mic"
            setOnClickListener { onMic() }
        }
        micRow.addView(lang, LinearLayout.LayoutParams(0, dp(64), 0.9f).apply { rightMargin = dp(8) })
        micRow.addView(mic, LinearLayout.LayoutParams(0, dp(64), 2.1f))
        col.addView(micRow)

        save = Button(this).apply {
            text = "Save idea"; isAllCaps = false; textSize = 22f; tag = "idea_save"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { setColor(0xFF2E7D32.toInt()); cornerRadius = dp(14).toFloat() }
            setOnClickListener { onSave() }
        }
        col.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(76)))
        pending = TextView(this).apply {
            textSize = 14f; setTextColor(if (dark) 0xFFFFCC80.toInt() else 0xFF8A5A00.toInt()); setPadding(0, dp(12), 0, 0); tag = "idea_pending"
            setOnClickListener { syncNowFromUi() }
        }
        col.addView(pending)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        refreshMic()
    }

    private fun refreshMic() {
        lang.text = if (hinglish) "Hinglish" else "English"
        mic.text = when {
            converting -> "\u2026 turning it into text"
            englishRunning() -> "\u25A0 Stop  (listening)"
            recorder != null -> "\u25A0 Stop  ${(System.currentTimeMillis() - recStart) / 1000}s / ${ThothIdea.MAX_RECORD_SECONDS}s"
            else -> "\uD83C\uDFA4  Tap to speak"
        }
        val active = englishRunning() || recorder != null
        mic.background = GradientDrawable().apply { setColor(if (active) 0xFFC62828.toInt() else 0xFF3F51B5.toInt()); cornerRadius = dp(14).toFloat() }
        mic.setTextColor(Color.WHITE)
        mic.isEnabled = !converting
        lang.alpha = if (micBusy()) 0.4f else 1f
    }

    private fun micBusy() = englishRunning() || recorder != null || converting
    private fun englishRunning() = machine?.isRunning == true

    private fun say(msg: String) { status.text = msg }

    private fun refreshPending() {
        val line = try { ThothIdea.pendingLine(ThothIdeas.counts(this)) } catch (_: Exception) { null }
        val warn = try { ThothIdea.unsealedWarning(ThothIdeas.counts(this)) } catch (_: Exception) { null }
        pending.text = (if (line == null) "" else "$line \u00B7 tap to sync now") + (if (warn != null) (if (line == null) "" else "\n") + warn else "")
    }

    private fun syncNowFromUi() {
        say("Syncing\u2026")
        Thread {
            val r = try { ThothIdeas.syncNow(applicationContext, force = true) } catch (_: Exception) { null }
            ui.post {
                refreshPending()
                say(when {
                    r == null -> "Sync already running\u2026"
                    r.stop == ThothIdea.Stop.OFFLINE -> ThothPrivacy.OFFLINE_MESSAGE
                    r.stop == ThothIdea.Stop.BAD_TOKEN -> "Set endpoint + token in the Thoth Keyboard app"
                    r.stop == ThothIdea.Stop.UNREACHABLE -> "Your Mac is not reachable (is Tailscale on?) \u2014 will retry"
                    r.sent + r.converted > 0 -> "Synced \u2713"
                    else -> ""
                })
            }
        }.start()
    }

    // ---------------------------------------------------------------- Save
    private fun onSave() {
        if (saving) return
        stopEnglish()
        val text = box.text.toString()
        when (ThothIdea.check(text)) {
            ThothIdea.Check.EMPTY -> { say(ThothIdea.saveMessage(ThothIdea.SaveState.EMPTY)); return }
            ThothIdea.Check.TOO_LONG -> { say(ThothIdea.saveMessage(ThothIdea.SaveState.TOO_LONG)); return }
            else -> {}
        }
        saving = true; save.isEnabled = false; say("Saving\u2026")
        val src = source
        Thread {
            val st = try { ThothIdeas.saveText(applicationContext, text, src) } catch (_: Exception) { ThothIdea.SaveState.EMPTY }
            ui.post { saving = false; save.isEnabled = true; afterSave(st) }
        }.start()
    }

    private fun afterSave(st: ThothIdea.SaveState) {
        val warn = if (st == ThothIdea.SaveState.EMPTY || st == ThothIdea.SaveState.TOO_LONG) null
                   else try { ThothIdea.unsealedWarning(ThothIdeas.counts(this)) } catch (_: Exception) { null }
        say(ThothIdea.saveMessage(st) + if (warn != null) "\n$warn" else "")
        refreshPending()
        if (st == ThothIdea.SaveState.EMPTY || st == ThothIdea.SaveState.TOO_LONG) return
        box.setText(""); ThothIdeas.draftClear(this) // the idea is safe in the private queue now
        status.setTextColor(if (warn != null) 0xFFB26A00.toInt() else 0xFF2E7D32.toInt())
        finishing = true
        hideKeyboard()
        ui.postDelayed({ if (!isFinishing) finish() }, if (warn != null) 4500L else 1600L) // a warning stays readable longer
    }

    private fun hideKeyboard() { (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(box.windowToken, 0) }

    // ---------------------------------------------------------------- mic
    private fun hasMicPermission() = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun onMic() {
        if (englishRunning()) { machine?.userStop(); refreshMic(); return }
        if (recorder != null) { stopRecording(convert = true, quiet = false); return }
        if (!hasMicPermission()) {
            if (Build.VERSION.SDK_INT >= 23) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            say("Allow the microphone, then tap the mic again"); return
        }
        if (hinglish) startRecording() else startEnglish()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) say(if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) "Microphone allowed \u2014 tap the mic" else "Microphone is off for Thoth Keyboard")
    }

    private fun append(spoken: String) {
        val cur = box.text
        val before = cur.takeLast(3)
        val typed = ThothVoiceLogic.compose(before, spoken)
        if (typed.isNotEmpty() && cur.length + typed.length <= ThothIdea.MAX_CHARS) { box.append(typed); box.setSelection(box.text.length) }
    }

    // ---- English: the phone's own recogniser (on-device when available), same state machine as the keyboard mic
    private val clock = object : ThothDictation.Clock {
        override fun now() = android.os.SystemClock.elapsedRealtime()
        override fun postDelayed(ms: Long, r: () -> Unit): ThothDictation.Handle { val run = Runnable { r() }; ui.postDelayed(run, ms); return ThothDictation.Handle { ui.removeCallbacks(run) } }
    }

    private val engine = object : ThothDictation.Engine {
        override fun start() {
            val r = recognizer ?: (if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this@ThothIdeaActivity))
                SpeechRecognizer.createOnDeviceSpeechRecognizer(this@ThothIdeaActivity) else SpeechRecognizer.createSpeechRecognizer(this@ThothIdeaActivity))
                .also { it.setRecognitionListener(listener); recognizer = it }
            r.startListening(recIntent)
        }
        override fun stopListening() { recognizer?.stopListening() }
        override fun release() { val r = recognizer ?: return; recognizer = null; try { r.cancel() } catch (_: Exception) {}; try { r.destroy() } catch (_: Exception) {} }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() { machine?.onBeginningOfSpeech() }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) { machine?.onPartial(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)) }
        override fun onResults(results: Bundle?) { machine?.onResults(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)) }
        override fun onError(error: Int) { machine?.onError(error) }
    }

    private val sink = object : ThothDictation.Sink {
        override fun onCommit(text: String) { if (ThothPrivacy.isOffline()) { machine?.cancel(); return }; append(text) }
        override fun onPartial(text: String?) { if (!text.isNullOrBlank()) say("\u2026 $text") }
        override fun onNotice(message: String) { say(message) }
        override fun onStopping() { refreshMic() }
        override fun onFinished(reason: ThothDictation.End, message: String?) {
            recognizer?.let { try { it.cancel() } catch (_: Exception) {}; try { it.destroy() } catch (_: Exception) {} }
            recognizer = null; machine = null; recIntent = null
            enCall?.end(); enCall = null
            if (message != null) say(message) else if (!status.text.startsWith("Saved")) say("")
            refreshMic()
        }
    }

    private fun startEnglish() {
        if (ThothPrivacy.isOffline()) { say("English voice is off while offline mode is on \u2014 use Hinglish (kept on the phone until your Mac is back) or type"); return }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { say("No speech service on this phone \u2014 try Hinglish or type"); return }
        val pc = try { ThothPrivacy.begin(ThothPrivacy.Feature.VOICE) } catch (e: HermesException) { say(e.message ?: ThothPrivacy.OFFLINE_MESSAGE); return }
        pc.abortWith { ui.post { machine?.cancel() } }
        enCall = pc
        recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, ThothVoiceLogic.Lang.EN_IN.tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, ThothVoiceLogic.SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, ThothVoiceLogic.SILENCE_MS)
        }
        val m = ThothDictation(engine, clock, sink)
        machine = m
        say("Listening (English, on this phone)\u2026")
        m.start()
        refreshMic()
    }

    private fun stopEnglish() { machine?.cancel(); machine = null }

    // ---- Hinglish: short recording -> Mac Whisper; held privately (sealed) if the Mac cannot be reached
    private val ticker = object : Runnable {
        override fun run() {
            if (recorder == null) return
            if (System.currentTimeMillis() - recStart >= ThothIdea.MAX_RECORD_SECONDS * 1000L) { stopRecording(convert = true, quiet = false); return }
            refreshMic(); ui.postDelayed(this, 500)
        }
    }

    private fun startRecording() {
        synchronized(pcm) { pcm.reset() }
        val rec = ThothVoice.MicRecorder { block ->
            synchronized(pcm) {
                if (pcm.size() + block.size * 2 <= ThothIdea.MAX_PCM_BYTES) pcm.write(ThothIdea.shortsToPcm(block))
            }
        }
        if (!rec.start()) { say("Microphone problem \u2014 try again"); return }
        recorder = rec; recStart = System.currentTimeMillis()
        say("Recording (Hinglish) \u2014 speak, then tap Stop. Roman letters only.")
        refreshMic(); ui.postDelayed(ticker, 500)
    }

    private fun stopRecording(convert: Boolean, quiet: Boolean) {
        val rec = recorder ?: return
        recorder = null
        ui.removeCallbacks(ticker)
        rec.stop()
        val bytes = synchronized(pcm) { pcm.toByteArray().also { pcm.reset() } }
        if (!convert || bytes.size < ThothStt.SAMPLE_RATE / 2) { if (!quiet) { say(if (bytes.isEmpty() || convert) "That was too short \u2014 tap the mic and try again" else ""); refreshMic() }; return }
        converting = true; refreshMic(); say("Turning your voice into text\u2026")
        val app = applicationContext
        Thread {
            val r = try { ThothIdeas.transcribeNow(app, bytes) } catch (_: Exception) { ThothIdea.Tr.Retry }
            var held: ThothIdea.SaveState? = null
            if (r !is ThothIdea.Tr.Text && r !is ThothIdea.Tr.BadToken && r !is ThothIdea.Tr.Rejected) {
                // Mac unreachable (or offline mode): keep the short recording privately, sealed, until it can be converted
                held = try { ThothIdeas.saveVoice(app, bytes) } catch (_: Exception) { null }
            }
            ui.post {
                converting = false
                when {
                    r is ThothIdea.Tr.Text -> {
                        val t = ThothIdea.romanOnly(r.text)
                        if (t == null) say("Didn't catch that in roman letters \u2014 say it again") else { append(t); say("") }
                    }
                    r is ThothIdea.Tr.BadToken -> say("Set endpoint + token in the Thoth Keyboard app, then try the mic again")
                    r is ThothIdea.Tr.Rejected -> say("The Mac could not read that recording \u2014 try again")
                    held != null && held != ThothIdea.SaveState.EMPTY -> {
                        say(if (held == ThothIdea.SaveState.SYNCED) "Voice converted and saved \u2713" else ThothIdea.saveMessage(ThothIdea.SaveState.QUEUED_VOICE))
                    }
                    else -> say("Could not keep the recording \u2014 try again")
                }
                refreshPending(); refreshMic()
            }
        }.start()
    }

    companion object {
        const val EXTRA_SOURCE = "thoth_idea_source"
        const val EXTRA_TEXT_IN = "thoth_idea_text"
        private const val KEY_TEXT = "idea_text"
        private const val REQ_MIC = 7312

        /** Intent used by the keyboard doors (strip slot / Command layer). [text] = a selection to start from. */
        fun intent(c: Context, source: ThothIdea.Source, text: String? = null): Intent =
            Intent(c, ThothIdeaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_SOURCE, source.wire).apply { if (text != null) putExtra(EXTRA_TEXT_IN, text) }

        /** Text handed in by the keyboard (extra) or the share sheet (SEND: subject + text, links stay as they are). */
        fun incomingText(i: Intent?): String? {
            i ?: return null
            if (i.action == Intent.ACTION_SEND) {
                val body = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim().orEmpty()
                val subj = i.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
                return ThothIdeaShare.compose(subj, body)
            }
            return i.getStringExtra(EXTRA_TEXT_IN)?.takeIf { it.isNotBlank() }
        }
    }
}

/** Pure share-sheet wording, tested. */
object ThothIdeaShare {
    /** Subject on its own line before the shared text/link; skipped when it is empty or already part of the text. */
    fun compose(subject: String, body: String): String? {
        val b = body.trim(); val s = subject.trim()
        val out = when {
            b.isEmpty() && s.isEmpty() -> return null
            b.isEmpty() -> s
            s.isEmpty() || b.contains(s) -> b
            else -> "$s\n$b"
        }
        return out.take(ThothIdea.MAX_CHARS)
    }
}
