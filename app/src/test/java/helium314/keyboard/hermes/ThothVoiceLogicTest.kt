// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThothVoiceLogicTest {
    private val T = InputType.TYPE_CLASS_TEXT

    @Test fun passwordFieldsBlockTheMic() {
        assertTrue(ThothVoiceLogic.isPasswordField(T or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(ThothVoiceLogic.isPasswordField(T or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(ThothVoiceLogic.isPasswordField(T or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(ThothVoiceLogic.isPasswordField(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
    }

    @Test fun normalAndEmailFieldsAllowTheMic() {
        assertFalse(ThothVoiceLogic.isPasswordField(T))
        assertFalse(ThothVoiceLogic.isPasswordField(T or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(ThothVoiceLogic.isPasswordField(InputType.TYPE_CLASS_NUMBER))
        assertFalse(ThothVoiceLogic.isPasswordField(InputType.TYPE_CLASS_PHONE))
    }

    @Test fun bothToggleStatesUseEnglishIndiaRoman() {
        // Amit 11-29: no Devanagari ever, so English AND Hinglish listen as en-IN; hi-IN only via the hidden experimental switch
        assertEquals("en-IN", ThothVoiceLogic.recognitionLang(hinglishToggle = false, experimentalHindi = false).tag)
        assertEquals("en-IN", ThothVoiceLogic.recognitionLang(hinglishToggle = true, experimentalHindi = false).tag)
        assertEquals("en-IN", ThothVoiceLogic.recognitionLang(hinglishToggle = false, experimentalHindi = true).tag)
        assertEquals("hi-IN", ThothVoiceLogic.recognitionLang(hinglishToggle = true, experimentalHindi = true).tag)
    }

    @Test fun composeSpacingAndCapitals() {
        // first sentence in an empty field is capitalised, no punctuation added
        assertEquals("Hello there", ThothVoiceLogic.compose("", "hello there"))
        assertEquals("Hello there", ThothVoiceLogic.compose(null, "hello there"))
        // after . ? ! a capital and one space
        assertEquals(" Next one", ThothVoiceLogic.compose("e.", "next one"))
        assertEquals(" Next one", ThothVoiceLogic.compose("e?", "next one"))
        assertEquals(" Next one", ThothVoiceLogic.compose("e!", "next one"))
        assertEquals("Next one", ThothVoiceLogic.compose("e. ", "next one"))
        assertEquals("Next one", ThothVoiceLogic.compose("a\n", "next one"))
        // no terminal punctuation before: keep what the recogniser returned, one space
        assertEquals(" kal milte hain", ThothVoiceLogic.compose("hello", "kal milte hain"))
        assertEquals(" Kal milte hain", ThothVoiceLogic.compose("hello", "Kal milte hain"))
        assertEquals("kal milte hain", ThothVoiceLogic.compose("hello ", "kal milte hain"))
        // never invents punctuation, never replaces
        assertEquals(" ok", ThothVoiceLogic.compose("x", "  ok  "))
        assertEquals("", ThothVoiceLogic.compose("x", "   "))
    }

    @Test fun pickResultPrefersRomanAlternativeAndNeverReturnsDevanagari() {
        assertEquals("kal milte hain", ThothVoiceLogic.pickResult(listOf("\u0915\u0932 \u092E\u093F\u0932\u0924\u0947 \u0939\u0948\u0902", "kal milte hain")).text)
        assertEquals("kal milte hain", ThothVoiceLogic.pickResult(listOf("\u0915\u0932 \u092E\u093F\u0932\u0924\u0947 \u0939\u0948\u0902")).text)
        val bad = ThothVoiceLogic.pickResult(listOf("\u0938\u0902\u0938\u094D\u0915\u0943\u0924\u093F\u0915 \u0935\u093F\u0935\u093F\u0927\u0924\u093E \u0905\u0928\u0941\u092D\u0935"))
        assertNull(bad.text); assertTrue(bad.droppedDevanagari)
        assertNull(ThothVoiceLogic.pickResult(listOf("", " ")).text)
        assertNull(ThothVoiceLogic.pickResult(null).text)
    }

    @Test fun barTitleShowsStateLanguageAndElapsed() {
        assertEquals("Listening\u2026 Hinglish  \u00B7  0:07", ThothVoiceLogic.barTitle("Hinglish", 7_400))
        assertEquals("1:05", ThothVoiceLogic.formatElapsed(65_000))
        assertTrue(ThothVoiceLogic.STOP_HINT.contains("mic"))
    }

    @Test fun languageTagLookup() {
        assertEquals("en-IN", ThothVoiceLogic.Lang.fromTag(null).tag)
        assertEquals("hi-IN", ThothVoiceLogic.Lang.fromTag("hi-IN").tag)
        assertEquals("en-IN", ThothVoiceLogic.Lang.fromTag("garbage").tag)
    }

    @Test fun bestPicksFirstUsableHypothesis() {
        assertEquals("hello there", ThothVoiceLogic.best(listOf("", "  ", " hello there ", "x")))
        assertNull(ThothVoiceLogic.best(listOf("", " ")))
        assertNull(ThothVoiceLogic.best(null))
    }

    @Test fun spacingAddsOneSpaceOnlyWhenNeeded() {
        assertEquals(" kya haal", ThothVoiceLogic.withSpacing("o", "kya haal"))
        assertEquals("kya haal", ThothVoiceLogic.withSpacing(" ", "kya haal"))
        assertEquals("kya haal", ThothVoiceLogic.withSpacing("\n", "kya haal"))
        assertEquals("kya haal", ThothVoiceLogic.withSpacing("", "kya haal"))
        assertEquals("kya haal", ThothVoiceLogic.withSpacing(null, "kya haal"))
        assertEquals("", ThothVoiceLogic.withSpacing("a", ""))
    }

    @Test fun limitsAreSane() {
        assertEquals(300_000L, ThothVoiceLogic.MAX_LISTEN_MS)   // 5 minute hard cap
        assertEquals(20_000L, ThothVoiceLogic.IDLE_CAP_MS)      // 20 s without any speech
        assertTrue(ThothVoiceLogic.SILENCE_MS in 2_500L..3_500L)
        assertEquals(150L, ThothVoiceLogic.RESTART_DELAY_MS)
    }

    @Test fun errorMessagesAreHumanAndNeverEchoSpeech() {
        assertTrue(ThothVoiceLogic.errorMessage(7).contains("Didn't catch"))
        assertTrue(ThothVoiceLogic.errorMessage(9).contains("permission"))
        assertTrue(ThothVoiceLogic.errorMessage(999).contains("999"))
    }
}

class ThothNavGuardTest {
    @Test fun noPaddingWhenPanelIsAlreadyAboveTheNavBar() {
        assertEquals(0, ThothNavGuard.neededPadding(0, 2180, 2298))
    }

    @Test fun overlapBecomesPadding() {
        assertEquals(118, ThothNavGuard.neededPadding(0, 2298, 2180))
    }

    @Test fun stableOnceTheOverlapIsGone() {
        // after 118px padding the panel bottom moved up to the nav top: the padding must stay, not reset to 0
        assertEquals(118, ThothNavGuard.neededPadding(118, 2180, 2180))
    }

    @Test fun paddingShrinksWhenNavBarGetsSmaller() {
        // 42px padding was added, the panel now ends 48px above the nav bar top: 42 - 48 < 0, so back to 0
        assertEquals(0, ThothNavGuard.neededPadding(42, 2250, 2298))
    }
}
