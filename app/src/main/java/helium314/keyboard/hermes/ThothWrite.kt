// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth E: AI writing helpers. Pure logic (no Android classes) + the multi-call Chinese helper, unit-tested.
 *
 * All helpers go through the existing token-locked /v1/rewrite route (new server modes), the result ALWAYS waits in the
 * preview bar (Replace / Copy / Try again / Dismiss, Undo kept), the kill switch gate sits in HermesClient. Text is held in
 * memory for one request and never logged.
 *
 *  - Write: Email draft, Continue, Reply same language, Tone slider (formal to casual, 5 steps)
 *  - Translate: English to Simplified Chinese for suppliers (+ English check line, pinyin only if the setting is on), Chinese to English
 *  - Explain: Summarize (2 lines), Explain simply, Ask AI
 *  - Dictation clean-up: option on the mic (see [ThothVoice] / [HermesController.onDictationFinished])
 */
object ThothWrite {
    // ---------------- limits (client side; the server enforces the same per mode, see api/write_modes.py) ----------------

    const val CONTINUE_CONTEXT = 1500   // how much text before the cursor Continue sends
    const val CLEAN_MAX = 3000          // dictation clean-up input cap (server MAX_IN dictate_clean)

    /** Max characters the server accepts for [mode]'s input. Keep in sync with MAX_IN in api/write_modes.py. */
    fun maxInput(mode: HermesMode): Int = when (mode) {
        HermesMode.ASK -> 1500
        HermesMode.CONTINUE -> 3000
        HermesMode.EMAIL, HermesMode.DICTATE_CLEAN, HermesMode.EXPLAIN, HermesMode.TEMPLATE_BLANKS, HermesMode.FOLLOWUP, HermesMode.TODO_LIST -> 3000
        else -> 6000
    }

    /** True for every Thoth E helper (grouped or hidden): these results ALWAYS go through the preview bar. */
    fun isHelper(mode: HermesMode?) = mode != null && (mode.group != null || mode.hidden)

    fun alwaysPreview(mode: HermesMode?) = ThothTranslate.alwaysPreview(mode) || isHelper(mode)

    // ---------------- tone slider: 5 steps, very formal (1) to very casual (5) ----------------

    object Tone {
        const val STEPS = 5
        const val DEFAULT = 2 // Neutral
        val MODES = listOf(HermesMode.TONE_1, HermesMode.TONE_2, HermesMode.TONE_3, HermesMode.TONE_4, HermesMode.TONE_5)
        val LABELS = listOf("Very formal", "Formal", "Neutral", "Casual", "Very casual")

        fun clamp(step: Int) = step.coerceIn(0, STEPS - 1)
        fun modeFor(step: Int): HermesMode = MODES[clamp(step)]
        fun label(step: Int): String = LABELS[clamp(step)]

        /** SeekBar progress 0..[STEPS]-1 to the step; anything else is clamped. */
        fun stepFromProgress(progress: Int) = clamp(progress)

        /** Step stored in preferences (garbage / missing = [DEFAULT]). */
        fun parseStep(raw: String?): Int = raw?.trim()?.toIntOrNull()?.let { if (it in 0 until STEPS) it else null } ?: DEFAULT
    }

    // ---------------- where the text comes from ----------------

    enum class SourceKind { SELECTION, CLIPBOARD, FIELD }
    class Source(val text: String, val kind: SourceKind)

    /** How the preview's first button applies the result. */
    enum class Apply {
        REPLACE,  // replaces the selection / the whole field text
        INSERT,   // adds at the cursor (Continue; text that came from the clipboard); never deletes
        TAIL,     // replaces the last dictated text before the cursor (dictation clean-up)
        AFTER,    // Ask AI: the typed question stays, the answer goes on a new line after it (Undo removes it)
    }

    /** Summarize / Explain / Reply same language / Chinese->English work on a message: selected text, else clipboard, else the field. */
    fun clipboardFirst(mode: HermesMode) = mode == HermesMode.SUMMARIZE || mode == HermesMode.EXPLAIN ||
        mode == HermesMode.FOLLOWUP || mode == HermesMode.TODO_LIST ||
        mode == HermesMode.REPLY_SAME || mode == HermesMode.TRANSLATE_ZH_EN

    /**
     * Picks the text to work on. [selection] / [clipboard] / [field] may be null or blank.
     * Clipboard-first modes: selection, else clipboard, else field. Other modes: selection, else field (clipboard is never read).
     */
    fun pickSource(mode: HermesMode, selection: String?, clipboard: String?, field: String?): Source? {
        if (!selection.isNullOrBlank()) return Source(selection, SourceKind.SELECTION)
        if (clipboardFirst(mode) && !clipboard.isNullOrBlank()) return Source(clipboard, SourceKind.CLIPBOARD)
        if (!field.isNullOrBlank()) return Source(field, SourceKind.FIELD)
        return null
    }

    fun applyFor(mode: HermesMode, kind: SourceKind): Apply = when {
        mode == HermesMode.CONTINUE -> Apply.INSERT
        mode == HermesMode.ASK -> Apply.AFTER // Amit 11-29: never swap the question for the answer
        kind == SourceKind.CLIPBOARD -> Apply.INSERT // never overwrite the field with something about copied text
        else -> Apply.REPLACE
    }

    /** Label of the preview's first button. */
    fun applyLabel(apply: Apply) = when (apply) { Apply.REPLACE, Apply.TAIL -> "Replace"; Apply.AFTER -> "Add below"; Apply.INSERT -> "Insert" }

    /** The text added for [Apply.AFTER]: a new line, then the answer. */
    fun afterText(answer: String): String = "\n" + answer.trim()

    fun emptyMessage(mode: HermesMode): String = when (mode) {
        HermesMode.SUMMARIZE, HermesMode.EXPLAIN, HermesMode.FOLLOWUP, HermesMode.TODO_LIST -> "Select or copy some text first"
        HermesMode.REPLY_SAME, HermesMode.TRANSLATE_ZH_EN -> "Select or copy the message first"
        HermesMode.ASK -> "Type your question first, then tap Ask AI"
        HermesMode.CONTINUE -> "Type a few words first, then tap Continue"
        HermesMode.EMAIL -> "Type the rough points first, then tap Email draft"
        else -> HermesErrors.EMPTY
    }

    fun tooLongMessage(mode: HermesMode) = "Too long (max ${maxInput(mode)} chars) \u2014 select a part"

    /** Text before the cursor for Continue: the last [CONTINUE_CONTEXT] chars, starting at a word boundary when it had to be cut. Blank = null. */
    fun cutContext(before: String): String? {
        if (before.isBlank()) return null
        if (before.length <= CONTINUE_CONTEXT) return before
        val tail = before.takeLast(CONTINUE_CONTEXT)
        val ws = tail.indexOfFirst { it.isWhitespace() }
        return (if (ws in 0..200) tail.substring(ws + 1) else tail).takeIf { it.isNotBlank() }
    }

    /** What gets typed for a continuation: one space before it unless the text ends with whitespace (or the model starts with punctuation). */
    fun joinContinuation(before: String, out: String): String {
        val o = out.trim()
        if (o.isEmpty()) return ""
        if (before.isEmpty() || before.last().isWhitespace()) return o
        if (o.first() in ".,;:!?)\u2026\u3002\uFF0C") return o
        return " $o"
    }

    // ---------------- Chinese (Simplified) for suppliers ----------------

    /** [text] Chinese; [back] English back-translation (check line); [pinyin] only when the setting is on. */
    class Result(val text: String, val back: String?, val pinyin: String?)

    /**
     * Blocking, OFF the main thread. English to Chinese, then (second call) the English back-translation so Amit can check the
     * meaning, and (third call, only when [showPinyin]) the pinyin. If a check call fails the Chinese is still returned;
     * a cancelled call or the kill switch aborts everything.
     */
    fun translateZh(endpoint: String, token: String, text: String, call: HermesCall? = null, showPinyin: Boolean = false,
                    rewrite: (String, HermesMode) -> String = { t, m -> HermesClient.rewrite(endpoint, token, t, m, call) }): Result {
        val zh = rewrite(text, HermesMode.TRANSLATE_ZH)
        fun tolerant(mode: HermesMode): String? = try { rewrite(zh, mode) } catch (e: HermesException) {
            if (call?.cancelled == true || e.message == ThothPrivacy.OFFLINE_MESSAGE) throw e else null
        }
        val back = tolerant(HermesMode.TRANSLATE_ZH_EN)
        val py = if (showPinyin) tolerant(HermesMode.PINYIN) else null
        return Result(zh, back, py)
    }

    /** Small line under the Chinese preview. */
    fun pinyinLine(p: String?): String? = p?.trim()?.takeIf { it.isNotEmpty() }?.let { "Pinyin: $it" }

    // ---------------- dictation clean-up ----------------

    /** The dictated text to clean: the session's typed text, capped at the server limit (the END of it, which is what sits before the cursor). */
    fun cleanTarget(typed: String): String? = typed.takeLast(CLEAN_MAX).takeIf { it.isNotBlank() }

    /** Dictation endings that may be cleaned (a normal stop); errors, kill switch and cancels are dropped. */
    fun cleanAfterDictation(normalEnd: Boolean, settingOn: Boolean, typed: String) = normalEnd && settingOn && cleanTarget(typed) != null
}
