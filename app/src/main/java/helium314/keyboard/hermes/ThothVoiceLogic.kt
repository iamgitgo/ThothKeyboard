// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.text.InputType

/**
 * Pure rules for the dictation (mic) key. No Android classes beyond InputType constants,
 * so it is unit-tested (ThothVoiceLogicTest, ThothDictationTest). Nothing here ever sees audio, and spoken text is never logged.
 */
object ThothVoiceLogic {
    /** Hard stop for one dictation session (5 minutes), even if the speaker keeps talking. */
    const val MAX_LISTEN_MS = 300_000L
    /** No speech at all for this long: the session ends by itself. */
    const val IDLE_CAP_MS = 20_000L
    /** Silence after speech before the recogniser closes one utterance (2.5-3.5 s so thinking pauses do not cut the sentence). */
    const val SILENCE_MS = 3_000L
    /** Pause before the recogniser is started again after an utterance / no-match. */
    const val RESTART_DELAY_MS = 150L
    /** Base wait before destroying and recreating the recogniser after BUSY / client / network errors (times the retry number). */
    const val RECREATE_DELAY_MS = 500L
    const val MAX_ERROR_RETRIES = 4
    /** After the stop tap a result that is already on its way may still arrive; wait this long, then close. */
    const val STOP_GRACE_MS = 1_200L

    /**
     * Recognition languages. Amit's rule (11-29): roman letters only. en-IN returns roman text and copes with Hinglish
     * words, so BOTH toggle states use it. hi-IN returns Devanagari and exists only as a hidden experimental switch.
     */
    enum class Lang(val tag: String, val short: String, val hint: String) {
        EN_IN("en-IN", "EN", "English (India), Hinglish in roman letters"),
        HI_IN("hi-IN", "HI", "Hindi (experimental, may return Devanagari)");

        companion object {
            fun fromTag(tag: String?): Lang = entries.firstOrNull { it.tag == tag } ?: EN_IN
        }
    }

    /** Language for the recogniser: always en-IN unless the hidden experimental pref asks for hi-IN. */
    fun recognitionLang(hinglishToggle: Boolean, experimentalHindi: Boolean): Lang =
        if (hinglishToggle && experimentalHindi) Lang.HI_IN else Lang.EN_IN

    /** Result of choosing one hypothesis. [droppedDevanagari]: something came back but could not be made roman. */
    data class Pick(val text: String?, val droppedDevanagari: Boolean)

    /** Final result: first alternative that is already roman; otherwise a confident roman conversion; otherwise nothing. */
    fun pickResult(alternatives: List<String>?): Pick {
        val usable = alternatives?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return Pick(null, false)
        if (usable.isEmpty()) return Pick(null, false)
        usable.firstOrNull { !ThothRoman.containsDevanagari(it) }?.let { return Pick(it, false) }
        for (a in usable) { val r = ThothRoman.toRoman(a); if (r.text != null && r.text.isNotBlank()) return Pick(r.text.trim(), false) }
        return Pick(null, true)
    }

    /** Partial text for the bar: roman only, or null (never show Devanagari either). */
    fun pickDisplay(alternatives: List<String>?): String? = pickResult(alternatives).text

    /**
     * What to type for a final [spoken] sentence given the text just before the cursor ([before], a few chars are enough):
     * one space between sentences, a capital after . ? ! (and at the start of the field); punctuation is never added.
     */
    fun compose(before: CharSequence?, spoken: String): String {
        val s = spoken.trim()
        if (s.isEmpty()) return ""
        val tail = before?.toString().orEmpty()
        val lastChar = tail.lastOrNull()
        val trimmed = tail.trimEnd()
        val atSentenceStart = trimmed.isEmpty() || trimmed.last() in ".?!" || tail.endsWith("\n")
        val cased = if (atSentenceStart) s.replaceFirstChar { if (it.isLowerCase()) it.uppercaseChar() else it } else s
        val needSpace = lastChar != null && !lastChar.isWhitespace()
        return if (needSpace) " $cased" else cased
    }

    /** Mic is off ONLY in password-type fields (e-mail fields are fine for dictation). */
    fun isPasswordField(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_NUMBER) return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        if (cls != InputType.TYPE_CLASS_TEXT) return false
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
            || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    }

    /** First non-blank recogniser hypothesis, trimmed; null when nothing usable. */
    fun best(results: List<String>?): String? = results?.firstOrNull { it.isNotBlank() }?.trim()

    /** Text to type: adds one leading space when the cursor sits right after a non-space character. */
    fun withSpacing(charBeforeCursor: CharSequence?, spoken: String): String {
        if (spoken.isEmpty()) return spoken
        val c = charBeforeCursor?.lastOrNull() ?: return spoken
        return if (c.isWhitespace() || spoken.first().isWhitespace()) spoken else " $spoken"
    }

    /** Short plain-language message for a SpeechRecognizer error code (values from android.speech.SpeechRecognizer). */
    fun errorMessage(code: Int): String = when (code) {
        7 -> "Didn't catch that \u2014 try again"                  // ERROR_NO_MATCH
        6 -> "No speech heard"                                    // ERROR_SPEECH_TIMEOUT
        1, 2 -> "Voice needs internet \u2014 check your connection" // NETWORK_TIMEOUT / NETWORK
        3 -> "Microphone problem \u2014 try again"                  // ERROR_AUDIO
        8 -> "Voice engine busy \u2014 try again"                   // ERROR_RECOGNIZER_BUSY
        9 -> "Microphone permission is off"                        // ERROR_INSUFFICIENT_PERMISSIONS
        12, 13 -> "${"This language isn't available for voice"}"   // LANGUAGE_NOT_SUPPORTED / UNAVAILABLE
        else -> "Voice typing failed (code $code)"
    }

    const val STOP_HINT = "Tap the mic to stop"

    /** "0:07" style elapsed time for the bar. */
    fun formatElapsed(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** Listening bar title: state, language label (English / Hinglish) and elapsed time. Never includes spoken text. */
    fun barTitle(label: String, elapsedMs: Long) = "Listening\u2026 $label  \u00B7  ${formatElapsed(elapsedMs)}"
}
