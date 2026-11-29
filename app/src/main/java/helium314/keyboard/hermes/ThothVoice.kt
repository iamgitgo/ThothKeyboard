// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.Manifest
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
 * v2 build C: dictation mic key ("Mic" in the icon strip). Approach (a): Android SpeechRecognizer in the keyboard,
 * text typed at the cursor. If no recogniser exists on the phone it falls back to approach (b): HeliBoard's built-in
 * voice key, which switches to the system voice-typing keyboard.
 *
 * Rules: records only after a tap, tap again = stop, auto-stop after ~2.5 s of silence or 60 s, never in password
 * fields, a visible listening bar + red pulsing mic while it runs. Audio and text are never stored or logged
 * (the recogniser is Google's own service; nothing goes through Hermes or the Mac).
 */
object ThothVoice {
    private const val PREF_LANG = "thoth_voice_lang"
    private val main = Handler(Looper.getMainLooper())

    private var recognizer: SpeechRecognizer? = null
    private var bar: PopupWindow? = null
    private var partialView: TextView? = null
    private var titleView: TextView? = null
    private var imeRef: LatinIME? = null
    private var connRef: RichInputConnection? = null
    private var stopping = false
    private var voiceCall: ThothPrivacy.Call? = null

    /** Strip icon listens here to turn red / pulse. Set by [ThothIconStrip]. */
    var stateListener: ((Boolean) -> Unit)? = null

    val isListening get() = recognizer != null

    fun language(ctx: Context) = ThothVoiceLogic.Lang.fromTag(ctx.prefs().getString(PREF_LANG, null))

    /** Mic icon tap: start, or stop when already listening. */
    fun onMicKey(ime: LatinIME, connection: RichInputConnection) {
        if (isListening) { stop(); return }
        start(ime, connection)
    }

    /** Language chip in the listening bar: flip English (India) <-> Hindi and listen again with the new language. */
    private fun switchLanguage() {
        val ime = imeRef ?: return
        val conn = connRef ?: return
        val next = language(ime).next()
        ime.prefs().edit().putString(PREF_LANG, next.tag).apply()
        finish()
        toast(ime, "Voice language: ${next.hint}")
        start(ime, conn)
    }

    private fun toast(ctx: Context, msg: String) {
        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun start(ime: LatinIME, connection: RichInputConnection) {
        val info = ime.currentInputEditorInfo
        if (info == null || ThothVoiceLogic.isPasswordField(info.inputType)) {
            toast(ime, "Voice typing is off in password fields"); return
        }
        ThothPrivacy.attach(ime)
        if (ThothPrivacy.isOffline()) { toast(ime, ThothPrivacy.OFFLINE_MESSAGE); return } // kill switch: no mic, no recogniser, no voice-keyboard fallback
        if (Build.VERSION.SDK_INT >= 23 && ime.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // first run: a clear explanation screen, then Android's own permission dialog
            val i = Intent(ime, ThothMicPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ime.startActivity(i) } catch (_: Exception) { toast(ime, "Allow the microphone for Thoth Keyboard in Settings > Apps") }
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(ime)) {
            // approach (b): the system voice-typing keyboard
            toast(ime, "No speech service here \u2014 switching to voice typing")
            ime.onCodeInput(KeyCode.VOICE_INPUT, helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE,
                helium314.keyboard.latin.common.Constants.SUGGESTION_STRIP_COORDINATE, false)
            return
        }
        val pc = try { ThothPrivacy.begin(ThothPrivacy.Feature.VOICE) } catch (e: HermesException) { toast(ime, e.message ?: ThothPrivacy.OFFLINE_MESSAGE); return }
        pc.abortWith { main.post { cancel() } } // kill switch while listening: recogniser cancelled, nothing typed
        voiceCall = pc
        imeRef = ime; connRef = connection; stopping = false
        val lang = language(ime)
        val r = SpeechRecognizer.createSpeechRecognizer(ime)
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang.tag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ime.packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, ThothVoiceLogic.SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, ThothVoiceLogic.SILENCE_MS)
        }
        try { r.startListening(intent) } catch (e: Exception) { finish(); toast(ime, "Voice typing could not start"); return }
        showBar(ime, lang)
        stateListener?.invoke(true)
        main.postDelayed({ if (isListening) stop() }, ThothVoiceLogic.MAX_LISTEN_MS) // 60 s hard limit
    }

    /** Tap again: ask the recogniser for its final result (it arrives in onResults). */
    fun stop() {
        val r = recognizer ?: return
        if (stopping) return
        stopping = true
        titleView?.text = "Finishing\u2026"
        try { r.stopListening() } catch (_: Exception) { finish(); return }
        main.postDelayed({ if (isListening && stopping) finish() }, 4000) // no result came: just close
    }

    /** Field changed / keyboard hidden / language switched: drop everything, type nothing. */
    fun cancel() { if (recognizer != null) finish() }

    private fun finish() {
        main.removeCallbacksAndMessages(null)
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null; stopping = false
        voiceCall?.end(); voiceCall = null
        bar?.dismiss(); bar = null; partialView = null; titleView = null
        stateListener?.invoke(false)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { titleView?.text = "Finishing\u2026" }
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            // live preview inside the bar only; the field is not touched until the final result
            val p = ThothVoiceLogic.best(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
            if (p != null) partialView?.text = p
        }

        override fun onResults(results: Bundle?) {
            val ime = imeRef; val conn = connRef
            val text = ThothVoiceLogic.best(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
            finish()
            if (ime == null || conn == null || text == null) return
            if (ThothPrivacy.isOffline()) return // kill switch went on: drop the result
            // never type into a password field even if focus moved while listening
            val info = ime.currentInputEditorInfo
            if (info == null || ThothVoiceLogic.isPasswordField(info.inputType)) return
            val before = conn.getTextBeforeCursor(1, 0)
            ime.onTextInput(ThothVoiceLogic.withSpacing(before, text))
        }

        override fun onError(error: Int) {
            val ime = imeRef
            finish()
            if (ime == null) return
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                ime.startActivity(Intent(ime, ThothMicPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            toast(ime, ThothVoiceLogic.errorMessage(error))
        }
    }

    // ---------------- listening bar (a popup just above the icon strip, so the red mic stays visible) ----------------

    private fun dp(v: View, n: Int) = (n * v.resources.displayMetrics.density).toInt()

    private fun showBar(ime: LatinIME, lang: ThothVoiceLogic.Lang) {
        val view = HermesController.anchorView() ?: return
        val ctx = view.context
        val dot = View(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0xFFE53935.toInt()) }
            layoutParams = LinearLayout.LayoutParams(dp(view, 12), dp(view, 12)).apply { setMargins(dp(view, 4), 0, dp(view, 10), 0) }
            animate().alpha(0.25f).setDuration(600).withEndAction(object : Runnable {
                override fun run() { if (isAttachedToWindow) animate().alpha(if (alpha < 0.5f) 1f else 0.25f).setDuration(600).withEndAction(this) }
            }).start()
        }
        val title = TextView(ctx).apply { text = ThothVoiceLogic.barTitle(lang); setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val partial = TextView(ctx).apply {
            setTextColor(0xFFCFD8DC.toInt()); textSize = 13f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleView = title; partialView = partial
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; addView(title); addView(partial) }
        val stop = TextView(ctx).apply {
            text = "Stop"; setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(view, 14), dp(view, 6), dp(view, 14), dp(view, 6))
            background = GradientDrawable().apply { cornerRadius = dp(view, 8).toFloat(); setColor(0xFFC62828.toInt()) }
            setOnClickListener { stop() }
        }
        val langChip = TextView(ctx).apply {
            text = "${lang.short} \u21C4"; setTextColor(Color.WHITE); textSize = 14f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            contentDescription = "Voice language ${lang.hint}. Tap to switch English / Hindi"
            setPadding(dp(view, 12), dp(view, 6), dp(view, 12), dp(view, 6))
            background = GradientDrawable().apply { cornerRadius = dp(view, 8).toFloat(); setColor(0xFF455A64.toInt()) }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, 0, dp(view, 8), 0) }
            setOnClickListener { switchLanguage() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF1C2B33.toInt())
            setPadding(dp(view, 12), dp(view, 8), dp(view, 12), dp(view, 8))
            addView(dot)
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(langChip)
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
