// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThothRomanTest {
    private fun roman(s: String) = ThothRoman.toRoman(s).text

    @Test fun romanTextPassesThroughUntouched() {
        val r = ThothRoman.toRoman("kal milte hain, 5 baje")
        assertEquals("kal milte hain, 5 baje", r.text); assertFalse(r.changed)
    }

    @Test fun commonPhrasesBecomeCasualHinglish() {
        assertEquals("kal milte hain", roman("\u0915\u0932 \u092E\u093F\u0932\u0924\u0947 \u0939\u0948\u0902"))
        assertEquals("aap kaise hain", roman("\u0906\u092A \u0915\u0948\u0938\u0947 \u0939\u0948\u0902"))
        assertEquals("main theek hoon", roman("\u092E\u0948\u0902 \u0920\u0940\u0915 \u0939\u0942\u0901"))
        assertEquals("mujhe paise bhej do", roman("\u092E\u0941\u091D\u0947 \u092A\u0948\u0938\u0947 \u092D\u0947\u091C \u0926\u094B"))
        assertEquals("yeh bahut accha hai.", roman("\u092F\u0939 \u092C\u0939\u0941\u0924 \u0905\u091A\u094D\u091B\u093E \u0939\u0948\u0964"))
    }

    @Test fun unknownWordsUseTheGenericConverterWithSchwaDeletion() {
        assertEquals("samajh", roman("\u0938\u092E\u091D"))          // final a silent
        assertEquals("samajhna", roman("\u0938\u092E\u091D\u0928\u093E"))
        assertEquals("kitaab", roman("\u0915\u093F\u0924\u093E\u092C"))
        assertEquals("dukaan", roman("\u0926\u0941\u0915\u093E\u0928"))
    }

    @Test fun devanagariDigitsBecomeAsciiAndDandaBecomesDot() {
        assertEquals("1234", roman("\u0967\u0968\u0969\u096A"))
        assertEquals("kal 5 baje milte hain", roman("\u0915\u0932 \u096B baje \u092E\u093F\u0932\u0924\u0947 \u0939\u0948\u0902"))
    }

    @Test fun mixedTextKeepsTheEnglishWords() {
        assertEquals("meeting kal hai", roman("meeting \u0915\u0932 \u0939\u0948"))
    }

    @Test fun lowConfidenceIsDroppedNotGuessed() {
        // three long words none of which is a known everyday word
        assertNull(roman("\u0938\u0902\u0938\u094D\u0915\u0943\u0924\u093F\u0915 \u0935\u093F\u0935\u093F\u0927\u0924\u093E \u0905\u0928\u0941\u092D\u0935"))
    }

    @Test fun outputNeverContainsDevanagari() {
        val samples = listOf(
            "\u0915\u0932 \u092E\u093F\u0932\u0924\u0947 \u0939\u0948\u0902", "\u0906\u092A \u0915\u0948\u0938\u0947 \u0939\u0948\u0902",
            "\u092E\u0941\u091D\u0947 \u092A\u0948\u0938\u0947 \u092D\u0947\u091C \u0926\u094B", "\u0938\u092E\u091D\u0928\u093E \u0926\u0941\u0915\u093E\u0928 \u0939\u0948",
            "\u0967\u0968\u0969 \u0939\u0948\u0964",
        )
        for (s in samples) { val r = roman(s); assertTrue(r != null && !ThothRoman.containsDevanagari(r), s) }
    }

    @Test fun detection() {
        assertTrue(ThothRoman.containsDevanagari("a \u0915 b"))
        assertFalse(ThothRoman.containsDevanagari("kal milte hain"))
        assertFalse(ThothRoman.containsDevanagari(null))
    }
}
