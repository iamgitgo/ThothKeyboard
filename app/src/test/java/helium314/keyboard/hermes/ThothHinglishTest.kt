// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.hermes.ThothHinglish.Mode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Hinglish mode: switching, space bar label, suggestions from the real bundled assets, autocorrect / underline guards. */
class ThothHinglishTest {
    private fun asset(name: String): List<String> {
        val f = listOf("src/main/assets/$name", "app/src/main/assets/$name").map(::File).first { it.exists() }
        return f.readLines().map { it.substringBefore('\t').trim() }.filter { it.isNotEmpty() }
    }

    private fun lex(my: List<String> = emptyList()) =
        ThothHinglish.Lexicon(asset("hermes_hinglish_words.txt"), asset("hermes_hinglish_phrases.txt"), my)

    // ---- switching + space bar ----
    @Test fun toggleGoesEnglishHinglishEnglish() {
        assertEquals(Mode.HINGLISH, Mode.ENGLISH.toggled())
        assertEquals(Mode.ENGLISH, Mode.ENGLISH.toggled().toggled())
    }

    @Test fun spaceBarShowsCurrentLanguage() {
        assertEquals("English (US)", ThothHinglish.spaceLabel(Mode.ENGLISH, "English (US)"))
        assertEquals("Hinglish", ThothHinglish.spaceLabel(Mode.HINGLISH, "English (US)"))
        assertEquals("English", Mode.ENGLISH.spaceLabel)
    }

    @Test fun savedModeRoundTripsAndDefaultsToEnglish() {
        assertEquals(Mode.HINGLISH, Mode.fromPref(Mode.HINGLISH.name))
        assertEquals(Mode.ENGLISH, Mode.fromPref(null))
        assertEquals(Mode.ENGLISH, Mode.fromPref("garbage"))
    }

    // ---- key behaviour: the switch must not collide with other keys ----
    @Test fun switchIsNotAStripKeyAndEmojiStaysUntouched() {
        // The toggle lives on long-press of the space bar, so the build C strip is as before plus the permanent Idea icon (idea capture v2).
        assertEquals(listOf("tools", "emoji", "slot", "snippets", "send", "diary", "idea", "ai", "menu"), ThothLayout.ITEMS.map { it.id })
        assertEquals(ThothLayout.ITEMS.size, ThothLayout.ITEMS.map { it.code }.toSet().size)
    }

    // ---- the three required phrases ----
    @Test fun kyaHaalHai() {
        val l = lex()
        assertEquals("haal", l.nextWords(listOf("kya")).first())
        assertEquals("hai", l.nextWords(listOf("kya", "haal")).first())
        assertTrue("haal" in l.completions("ha") || "haal" in l.completions("haa"))
        listOf("kya", "haal", "hai").forEach { assertTrue(l.contains(it), it) }
    }

    @Test fun kalMilteHain() {
        val l = lex()
        assertTrue("milte" in l.nextWords(listOf("kal")))
        assertEquals("hain", l.nextWords(listOf("kal", "milte")).first())
        assertTrue("milte" in l.completions("mil", 5))
    }

    @Test fun mujhePataNahi() {
        val l = lex()
        assertTrue("pata" in l.nextWords(listOf("mujhe")))
        assertEquals("nahi", l.nextWords(listOf("mujhe", "pata")).first())
        assertTrue("pata" in l.completions("pa", 5))
    }

    // ---- sentence start, my words, engine mix ----
    @Test fun sentenceStartOffersCommonOpeners() {
        val s = lex().nextWords(emptyList())
        assertEquals(3, s.size)
        assertTrue(s.any { it in setOf("kya", "mujhe", "kal", "abhi", "theek", "kaise") })
    }

    @Test fun myWordsComeFirstInCompletions() {
        assertEquals("pataka", lex(listOf("Pataka")).completions("pata").first())
    }

    @Test fun suggestPutsHinglishBeforeEngineAndDedupes() {
        val r = ThothHinglish.suggest(lex(), "haa", emptyList(), listOf("haas", "haal", "haar"), limit = 5)
        assertEquals("haal", r.first())
        assertEquals(r.size, r.toSet().size)
        assertFalse(r.any { it.equals("haa", true) })
    }

    // ---- no autocorrect, no red underline ----
    @Test fun romanHindiIsNotAutocorrectedInHinglishMode() {
        val l = lex()
        listOf("hain", "nahi", "kya", "milte", "haal", "mujhe", "pata").forEach {
            assertTrue(ThothHinglish.keepAsTyped(Mode.HINGLISH, l, it), it)
            assertFalse(ThothHinglish.keepAsTyped(Mode.ENGLISH, l, it), it)
        }
        assertFalse(ThothHinglish.keepAsTyped(Mode.HINGLISH, l, "xqzvvk"))
    }

    @Test fun romanHindiIsNeverUnderlined() {
        val l = lex()
        listOf("kya", "haal", "hai", "kal", "milte", "hain", "mujhe", "pata", "nahi", "Nahi", "KYA").forEach {
            assertTrue(ThothHinglish.isAcceptedWord(l, it), it)
        }
        assertFalse(ThothHinglish.isAcceptedWord(l, "xqzvvk"))
    }

    // ---- assets sanity ----
    @Test fun phrasesAreCleanLowercaseRomanAndOnDevice() {
        val ph = asset("hermes_hinglish_phrases.txt")
        assertTrue(ph.size >= 100)
        ph.forEach { assertTrue(Regex("[a-z ]+").matches(it), it) }
        assertEquals(ph.size, ph.toSet().size)
    }
}
