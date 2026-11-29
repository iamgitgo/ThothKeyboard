// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import helium314.keyboard.hermes.ThothHinglish.Mode
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo

/**
 * Android glue for the English <-> Hinglish switch (logic lives in [ThothHinglish]).
 * Long-press on the space bar toggles the mode; the space bar shows "English" / "Hinglish".
 * The emoji key keeps its own long-press (keyboard/language picker) and the navigation-bar switcher is the system's,
 * so nothing here competes with them. The mode is one preference string; no typed text is stored or logged.
 */
object ThothLang {
    private const val PREFS = "hermes_lang"
    private const val KEY_MODE = "mode"
    private const val KEY_ENABLED = "space_toggle"

    @Volatile private var ctx: Context? = null
    @Volatile private var mode: Mode = Mode.ENGLISH
    @Volatile private var lexicon: ThothHinglish.Lexicon? = null
    @Volatile private var lexiconKey: String? = null

    /** Called whenever the mode changes so the space bar can redraw (set by KeyboardSwitcher/LatinIME). */
    @Volatile var onModeChanged: (() -> Unit)? = null

    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        mode = Mode.fromPref(prefs()?.getString(KEY_MODE, null))
    }

    private fun prefs() = ctx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(): Mode = mode

    fun isHinglish(): Boolean = mode == Mode.HINGLISH

    /** The long-press-on-space toggle (default on). Off falls back to the stock behaviour (input method picker). */
    fun spaceToggleEnabled(): Boolean = prefs()?.getBoolean(KEY_ENABLED, true) ?: false

    fun setSpaceToggleEnabled(on: Boolean) { prefs()?.edit()?.putBoolean(KEY_ENABLED, on)?.apply() }

    fun set(m: Mode) {
        if (m == mode) return
        mode = m
        prefs()?.edit()?.putString(KEY_MODE, m.name)?.apply()
        onModeChanged?.invoke()
    }

    /** One tap/long-press: English -> Hinglish -> English. Returns the new mode. */
    fun toggle(): Mode { set(mode.toggled()); return mode }

    fun spaceLabel(baseLabel: String): String = ThothHinglish.spaceLabel(mode, baseLabel)

    /** Rebuilt when "My words" changes; assets are read once. */
    private fun lex(): ThothHinglish.Lexicon? {
        val c = ctx ?: return null
        val mine = MyWords.raw(c, "prefer", MyWords.DEFAULT_PREFER)
        if (lexicon != null && lexiconKey == mine) return lexicon
        fun asset(name: String): List<String> = try {
            c.assets.open(name).bufferedReader().useLines { ls -> ls.map { it.substringBefore('\t') }.filter { it.isNotBlank() }.toList() }
        } catch (_: Exception) { emptyList() }
        val words = asset("hermes_hinglish_words.txt") + asset("hermes_seed_words.tsv")
        val l = ThothHinglish.Lexicon(words, asset("hermes_hinglish_phrases.txt"), mine.lines())
        lexicon = l; lexiconKey = mine
        return l
    }

    /** True if [typed] must not be autocorrected (Hinglish mode + known roman Hindi). */
    fun keepAsTyped(typed: String): Boolean {
        if (mode != Mode.HINGLISH) return false
        val l = lex() ?: return false
        // also while the user is still typing the start of a roman-Hindi word ("pa" -> pata): do not autocorrect to an English
        // word (which also skipped the Hinglish suggestions; found on the S26)
        return ThothHinglish.keepAsTyped(mode, l, typed) || (typed.length > 1 && l.completions(typed, 1).isNotEmpty())
    }

    /**
     * Hinglish mode: put roman-Hindi completions / next words in front of the engine's suggestions.
     * [list] is the final strip list (typed word first when typing). Returns the list to show; unchanged in English mode.
     */
    fun augment(list: MutableList<SuggestedWordInfo>, typed: String, prevWords: List<String>): ArrayList<SuggestedWordInfo> {
        if (mode != Mode.HINGLISH) return ArrayList(list)
        val l = lex() ?: return ArrayList(list)
        val typedItem = list.firstOrNull()?.takeIf { typed.isNotEmpty() && it.word == typed }
        val engine = list.filter { it !== typedItem }.map { it.word }
        val ours = ThothHinglish.suggest(l, typed, prevWords, engine, limit = 5)
        val byWord = list.associateBy { it.word }
        val upper = typed.firstOrNull()?.isUpperCase() == true || (typed.isEmpty() && prevWords.isEmpty())
        val out = ArrayList<SuggestedWordInfo>()
        typedItem?.let { out.add(it) }
        for (w in ours) {
            val shown = if (upper && w !in engine) w.replaceFirstChar { it.uppercase() } else w
            out.add(byWord[w] ?: SuggestedWordInfo(shown, "", 1, if (typed.isEmpty()) SuggestedWordInfo.KIND_PREDICTION else SuggestedWordInfo.KIND_COMPLETION,
                Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE))
        }
        return out
    }
}
