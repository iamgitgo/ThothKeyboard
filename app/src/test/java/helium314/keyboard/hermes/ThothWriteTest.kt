// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Thoth E: tone slider mapping, grouping + pin integration, text sources, continuation, Chinese helper, dictation clean gate. */
class ThothWriteTest {
    // ---------------- tone slider ----------------

    @Test fun toneSliderHasFiveStepsFormalToCasual() {
        assertEquals(5, ThothWrite.Tone.STEPS)
        assertEquals(listOf("tone_1", "tone_2", "tone_3", "tone_4", "tone_5"), (0 until 5).map { ThothWrite.Tone.modeFor(it).wire })
        assertEquals("Very formal", ThothWrite.Tone.label(0)); assertEquals("Neutral", ThothWrite.Tone.label(2)); assertEquals("Very casual", ThothWrite.Tone.label(4))
        assertEquals(2, ThothWrite.Tone.DEFAULT)
    }

    @Test fun toneStepsAreClampedAndParsed() {
        assertEquals(HermesMode.TONE_1, ThothWrite.Tone.modeFor(-3)); assertEquals(HermesMode.TONE_5, ThothWrite.Tone.modeFor(99))
        assertEquals(0, ThothWrite.Tone.stepFromProgress(-1)); assertEquals(4, ThothWrite.Tone.stepFromProgress(7))
        assertEquals(3, ThothWrite.Tone.parseStep("3")); assertEquals(2, ThothWrite.Tone.parseStep(null))
        assertEquals(2, ThothWrite.Tone.parseStep("9")); assertEquals(2, ThothWrite.Tone.parseStep("abc"))
    }

    @Test fun toneStepsAreHiddenButTheSliderChipIsPinnable() {
        (0 until 5).forEach { assertTrue(ThothWrite.Tone.modeFor(it).hidden) }
        assertEquals(ModeGroup.WRITE, HermesMode.TONE.group)
        assertFalse(HermesMode.TONE.hidden)
        assertTrue(ThothWrite.Tone.MODES.size == ThothWrite.Tone.STEPS && ThothWrite.Tone.MODES.distinct().size == 5)
    }

    // ---------------- grouping + pin integration (reuses the build D pin system) ----------------

    private val serverModes = setOf("translate_zh", "translate_zh_en", "pinyin", "summarize", "explain", "ask", "reply_same", "email", "continue",
        "tone_1", "tone_2", "tone_3", "tone_4", "tone_5", "dictate_clean", "template_blanks", "followup", "todo") // api/write_modes.py NEW_MODES

    @Test fun everyServerModeHasAnAppModeAndViceVersa() {
        val appWires = HermesMode.entries.map { it.wire }.toSet()
        serverModes.forEach { assertTrue(it in appWires, "missing in app: $it") }
        val thothE = HermesMode.entries.filter { it.group != null || it.hidden }.filter { it != HermesMode.TONE }
        assertEquals(serverModes, thothE.map { it.wire }.toSet())
    }

    @Test fun groupsHoldTheAnnouncedHelpers() {
        fun g(x: ModeGroup) = HermesPins.groupRefs(x).map { it.builtin }
        assertEquals(setOf(HermesMode.EMAIL, HermesMode.CONTINUE, HermesMode.REPLY_SAME, HermesMode.TONE), g(ModeGroup.WRITE).toSet())
        assertEquals(setOf(HermesMode.TRANSLATE_ZH, HermesMode.TRANSLATE_ZH_EN), g(ModeGroup.TRANSLATE).toSet())
        assertEquals(setOf(HermesMode.SUMMARIZE, HermesMode.EXPLAIN, HermesMode.ASK), g(ModeGroup.EXPLAIN).toSet())
        assertEquals(listOf("Write", "Translate", "Explain"), ModeGroup.entries.map { it.title })
    }

    @Test fun anyHelperCanBePinnedLikeABuiltInMode() {
        val customs = CustomModes.SEEDS
        val helpers = HermesMode.pinnable.filter { it.group != null }
        assertTrue(helpers.size >= 9)
        helpers.forEach { m ->
            val refs = HermesPins.parseRefs("${m.name},FIX,SHORTER", customs)
            assertEquals(listOf(m.name, "FIX", "SHORTER"), refs.map { it.key }, m.name)
            assertEquals(m, refs.first().builtin)
            // round trip through the stored string
            assertEquals(refs.map { it.key }, HermesPins.parseRefs(HermesPins.serializeRefs(refs), customs).map { it.key })
            // pinned: on the main strip, not in More's leftovers; the group page still lists it
            val more = HermesPins.moreRefs(HermesPins.mainRefs(refs, AppProfile.DEFAULT), customs)
            assertFalse(more.any { it.key == m.name }, m.name)
            assertTrue(HermesPins.groupRefs(m.group!!).any { it.key == m.name })
        }
    }

    @Test fun pinsMixHelpersAndCustomModes() {
        val customs = CustomModes.SEEDS
        val refs = HermesPins.parseRefs("TRANSLATE_ZH,c:seed-mon,SUMMARIZE", customs)
        assertEquals(listOf("TRANSLATE_ZH", "c:seed-mon", "SUMMARIZE"), refs.map { it.key })
        assertEquals(3, HermesPins.parseRefs("EMAIL", customs).size) // padded with the defaults
    }

    @Test fun hiddenStepsCannotBePinnedOrPicked() {
        val customs = CustomModes.SEEDS
        assertEquals(HermesPins.DEFAULT.map { it.name }, HermesPins.parseRefs("TONE_1,PINYIN,DICTATE_CLEAN", customs).map { it.key })
        assertEquals(HermesPins.DEFAULT, HermesPins.parse("TONE_5,PINYIN"))
        val all = HermesPins.allRefs(customs).map { it.key }
        listOf("TONE_1", "TONE_5", "PINYIN", "DICTATE_CLEAN").forEach { assertFalse(it in all, it) }
        assertTrue("TONE" in all && "ASK" in all)
    }

    @Test fun moreFlatPageHasNoGroupedHelpersButKeepsTheOldModesAndCustoms() {
        val customs = CustomModes.SEEDS
        val flat = HermesPins.moreFlatRefs(HermesPins.mainRefs(HermesPins.parseRefs(null, customs), AppProfile.DEFAULT), customs)
        assertTrue(flat.any { it.builtin == HermesMode.TELEGRAM } && flat.any { it.builtin == HermesMode.POLITE } && flat.any { it.key == "c:seed-supplier" })
        assertTrue(flat.none { it.builtin?.group != null })
        assertTrue(flat.none { it.builtin?.hidden == true })
    }

    @Test fun everyHelperAlwaysGoesThroughThePreviewBar() {
        HermesMode.entries.filter { it.group != null || it.hidden }.forEach { assertTrue(ThothWrite.alwaysPreview(it), it.name) }
        assertTrue(ThothWrite.alwaysPreview(HermesMode.TRANSLATE_ES)) // Spanish keeps its rule
        assertFalse(ThothWrite.alwaysPreview(HermesMode.FIX)); assertFalse(ThothWrite.alwaysPreview(null))
    }

    @Test fun requestBodyUsesTheNewWireNames() {
        val body = HermesClient.requestBody("hello", ModeRef.Builtin(HermesMode.SUMMARIZE))
        assertTrue("\"mode\":\"summarize\"" in body); assertFalse("custom_instruction" in body)
        assertTrue("\"mode\":\"tone_4\"" in HermesClient.requestBody("x", ModeRef.Builtin(ThothWrite.Tone.modeFor(3))))
    }

    @Test fun inputCapsMatchTheServer() {
        assertEquals(1500, ThothWrite.maxInput(HermesMode.ASK)); assertEquals(3000, ThothWrite.maxInput(HermesMode.EMAIL))
        assertEquals(3000, ThothWrite.maxInput(HermesMode.DICTATE_CLEAN)); assertEquals(6000, ThothWrite.maxInput(HermesMode.SUMMARIZE))
        assertEquals(6000, ThothWrite.maxInput(HermesMode.TRANSLATE_ZH))
        assertTrue(ThothWrite.tooLongMessage(HermesMode.ASK).contains("1500"))
    }

    // ---------------- where the text comes from ----------------

    @Test fun summarizeExplainAndReplyUseSelectionThenClipboardThenField() {
        for (m in listOf(HermesMode.SUMMARIZE, HermesMode.EXPLAIN, HermesMode.REPLY_SAME, HermesMode.TRANSLATE_ZH_EN)) {
            assertEquals("sel" to ThothWrite.SourceKind.SELECTION, ThothWrite.pickSource(m, "sel", "clip", "field")!!.let { it.text to it.kind }, m.name)
            assertEquals("clip" to ThothWrite.SourceKind.CLIPBOARD, ThothWrite.pickSource(m, null, "clip", "field")!!.let { it.text to it.kind }, m.name)
            assertEquals("clip" to ThothWrite.SourceKind.CLIPBOARD, ThothWrite.pickSource(m, "", "clip", "field")!!.let { it.text to it.kind }, m.name)
            assertEquals("field" to ThothWrite.SourceKind.FIELD, ThothWrite.pickSource(m, null, "  ", "field")!!.let { it.text to it.kind }, m.name)
            assertNull(ThothWrite.pickSource(m, null, null, "  "), m.name)
        }
    }

    @Test fun otherHelpersNeverUseTheClipboard() {
        for (m in listOf(HermesMode.EMAIL, HermesMode.ASK, HermesMode.TRANSLATE_ZH, HermesMode.TONE_1, HermesMode.DICTATE_CLEAN)) {
            assertEquals("field", ThothWrite.pickSource(m, null, "clip", "field")!!.text, m.name)
            assertEquals("sel", ThothWrite.pickSource(m, "sel", "clip", "field")!!.text, m.name)
            assertNull(ThothWrite.pickSource(m, null, "clip", ""), m.name)
        }
    }

    @Test fun applyRules() {
        assertEquals(ThothWrite.Apply.INSERT, ThothWrite.applyFor(HermesMode.CONTINUE, ThothWrite.SourceKind.FIELD))
        assertEquals(ThothWrite.Apply.INSERT, ThothWrite.applyFor(HermesMode.SUMMARIZE, ThothWrite.SourceKind.CLIPBOARD)) // never overwrite the field
        assertEquals(ThothWrite.Apply.REPLACE, ThothWrite.applyFor(HermesMode.SUMMARIZE, ThothWrite.SourceKind.SELECTION))
        assertEquals(ThothWrite.Apply.AFTER, ThothWrite.applyFor(HermesMode.ASK, ThothWrite.SourceKind.FIELD)); assertEquals(ThothWrite.Apply.AFTER, ThothWrite.applyFor(HermesMode.ASK, ThothWrite.SourceKind.SELECTION))
        assertEquals("Add below", ThothWrite.applyLabel(ThothWrite.Apply.AFTER)); assertEquals("\nThe answer", ThothWrite.afterText("  The answer \n"))
        assertEquals("Replace", ThothWrite.applyLabel(ThothWrite.Apply.REPLACE)); assertEquals("Replace", ThothWrite.applyLabel(ThothWrite.Apply.TAIL))
        assertEquals("Insert", ThothWrite.applyLabel(ThothWrite.Apply.INSERT))
    }

    @Test fun emptyMessagesAreSpecific() {
        assertTrue(ThothWrite.emptyMessage(HermesMode.SUMMARIZE).contains("copy"))
        assertTrue(ThothWrite.emptyMessage(HermesMode.ASK).contains("question"))
        assertEquals(HermesErrors.EMPTY, ThothWrite.emptyMessage(HermesMode.TRANSLATE_ZH))
    }

    // ---------------- continue ----------------

    @Test fun continuationSpacing() {
        assertEquals(" it looks fine.", ThothWrite.joinContinuation("We checked and", "it looks fine."))
        assertEquals("it looks fine.", ThothWrite.joinContinuation("We checked and ", "  it looks fine. "))
        assertEquals(", and we ship.", ThothWrite.joinContinuation("It is ready", ", and we ship."))
        assertEquals("hello", ThothWrite.joinContinuation("", "hello"))
        assertEquals("", ThothWrite.joinContinuation("abc", "   "))
    }

    @Test fun continueContextIsCapped() {
        assertNull(ThothWrite.cutContext("   "))
        assertEquals("short text", ThothWrite.cutContext("short text"))
        val long = "word ".repeat(1000)
        val cut = ThothWrite.cutContext(long)!!
        assertTrue(cut.length <= ThothWrite.CONTINUE_CONTEXT)
        assertTrue(cut.startsWith("word")) // starts at a word boundary, not mid-word
    }

    // ---------------- Chinese ----------------

    @Test fun chineseMakesThreeCallsOnlyWithPinyinOn() {
        val calls = mutableListOf<Pair<String, HermesMode>>()
        val rw: (String, HermesMode) -> String = { t, m -> calls += t to m; when (m) { HermesMode.TRANSLATE_ZH -> "你好"; HermesMode.TRANSLATE_ZH_EN -> "Hello"; else -> "nǐ hǎo" } }
        val off = ThothWrite.translateZh("e", "t", "Hi", null, false, rw)
        assertEquals("你好", off.text); assertEquals("Hello", off.back); assertNull(off.pinyin)
        assertEquals(listOf(HermesMode.TRANSLATE_ZH, HermesMode.TRANSLATE_ZH_EN), calls.map { it.second })
        assertEquals("你好", calls[1].first) // the check line translates the Chinese, not the original
        calls.clear()
        val on = ThothWrite.translateZh("e", "t", "Hi", null, true, rw)
        assertEquals("nǐ hǎo", on.pinyin)
        assertEquals(listOf(HermesMode.TRANSLATE_ZH, HermesMode.TRANSLATE_ZH_EN, HermesMode.PINYIN), calls.map { it.second })
    }

    @Test fun chineseSurvivesFailedCheckCallsButNotCancelOrKillSwitch() {
        val flaky: (String, HermesMode) -> String = { _, m -> if (m == HermesMode.TRANSLATE_ZH) "你好" else throw HermesException("Server error 502") }
        val r = ThothWrite.translateZh("e", "t", "Hi", null, true, flaky)
        assertEquals("你好", r.text); assertNull(r.back); assertNull(r.pinyin)
        val offline: (String, HermesMode) -> String = { _, m -> if (m == HermesMode.TRANSLATE_ZH) "你好" else throw HermesException(ThothPrivacy.OFFLINE_MESSAGE) }
        assertFailsWith<HermesException> { ThothWrite.translateZh("e", "t", "Hi", null, false, offline) }
        val firstFails: (String, HermesMode) -> String = { _, _ -> throw HermesException("Timed out") }
        assertFailsWith<HermesException> { ThothWrite.translateZh("e", "t", "Hi", null, false, firstFails) }
    }

    @Test fun pinyinLineOnlyWhenPresent() {
        assertNull(ThothWrite.pinyinLine(null)); assertNull(ThothWrite.pinyinLine("  "))
        assertEquals("Pinyin: nǐ hǎo", ThothWrite.pinyinLine(" nǐ hǎo "))
        assertEquals("EN: Hello", ThothTranslate.backLine("Hello"))
        assertEquals("\u4E2D\u6587\u2192EN", HermesMode.TRANSLATE_ZH_EN.label)
        assertEquals("EN\u2192\u4E2D\u6587", HermesMode.TRANSLATE_ZH.label)
    }

    // ---------------- dictation clean-up (mic option) ----------------

    @Test fun dictationCleanOnlyAfterANormalStopWithTheOptionOn() {
        assertTrue(ThothWrite.cleanAfterDictation(true, true, "um hello"))
        assertFalse(ThothWrite.cleanAfterDictation(false, true, "um hello")) // error / kill switch / cancel
        assertFalse(ThothWrite.cleanAfterDictation(true, false, "um hello")) // option off (default)
        assertFalse(ThothWrite.cleanAfterDictation(true, true, "   "))       // nothing dictated
    }

    @Test fun cleanTargetKeepsTheEndOfLongDictation() {
        val long = "a".repeat(ThothWrite.CLEAN_MAX) + "END"
        val t = assertNotNull(ThothWrite.cleanTarget(long))
        assertEquals(ThothWrite.CLEAN_MAX, t.length); assertTrue(t.endsWith("END"))
        assertNull(ThothWrite.cleanTarget(""))
    }
}
