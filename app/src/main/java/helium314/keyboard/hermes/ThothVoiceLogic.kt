// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.text.InputType

/**
 * v2 build C: pure rules for the dictation (mic) key. No Android classes beyond InputType constants,
 * so it is unit-tested (ThothVoiceLogicTest). Nothing here ever sees audio, and spoken text is never logged.
 */
object ThothVoiceLogic {
    /** Hard stop for one dictation, even if the speaker keeps talking. */
    const val MAX_LISTEN_MS = 60_000L
    /** Silence after speech before the recogniser finishes by itself. */
    const val SILENCE_MS = 2_500L

    /** Dictation languages: English (India) and Hindi (Hinglish comes out roman via English-India where possible). */
    enum class Lang(val tag: String, val short: String, val hint: String) {
        EN_IN("en-IN", "EN", "English (India), Hinglish in roman letters"),
        HI_IN("hi-IN", "HI", "Hindi (Devanagari)");

        fun next(): Lang = entries[(ordinal + 1) % entries.size]

        companion object {
            fun fromTag(tag: String?): Lang = entries.firstOrNull { it.tag == tag } ?: EN_IN
        }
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

    /** Listening bar text (never includes what was said except the live partial the user is looking at). */
    fun barTitle(lang: Lang) = "Listening\u2026 ${lang.short}  \u00B7  tap the mic to stop"
}
