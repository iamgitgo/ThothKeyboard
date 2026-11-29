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

    @Test fun languagesToggleBetweenEnglishIndiaAndHindi() {
        assertEquals(ThothVoiceLogic.Lang.HI_IN, ThothVoiceLogic.Lang.EN_IN.next())
        assertEquals(ThothVoiceLogic.Lang.EN_IN, ThothVoiceLogic.Lang.HI_IN.next())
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
        assertEquals(60_000L, ThothVoiceLogic.MAX_LISTEN_MS)
        assertTrue(ThothVoiceLogic.SILENCE_MS in 1_000L..5_000L)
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
