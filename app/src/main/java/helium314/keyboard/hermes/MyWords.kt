// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import helium314.keyboard.latin.suggestions.SuggestedWordInfo

/**
 * "My words first" layer for swipe typing. Google's glide library stays a closed binary; this only post-processes
 * the candidate list it returns. Everything is on-device, no network, no logging of any text.
 *
 * Order after [rerank]: replace-map swaps -> blocked words dropped -> Amit's own words first
 * (1: always-prefer list + brand names, 2: seed vocabulary incl. Hinglish) -> everything else, each group keeping the
 * engine's own order. Lists are edited in the Thoth Keyboard app (HermesSettingsActivity).
 *
 * Hooks (the only touch points in HeliBoard code): Suggest.getSuggestedWordsForBatchInput (rerank),
 * AndroidSpellCheckerService.isValidWord (isOwn, so own words are never red-underlined), LatinIME (init).
 */
object MyWords {
    private const val PREFS = "hermes_words"
    const val DEFAULT_PREFER = "MON FRAGRANCE\nAstral\nIsha\nTailscale\nHermes\nThoth\nDeva\nObsidian\nKeyboardHermes"
    const val DEFAULT_REPLACE = ""
    const val DEFAULT_BLOCK = ""

    @Volatile private var ctx: Context? = null
    @Volatile private var cache: Parsed? = null
    @Volatile private var seed: Set<String>? = null

    private class Parsed(val key: String, val prefer: Map<String, String>, val replace: Map<String, String>, val block: Set<String>)

    fun init(c: Context) { if (ctx == null) ctx = c.applicationContext }

    fun raw(c: Context, which: String, default: String): String =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(which, default) ?: default

    fun save(c: Context, prefer: String, replace: String, block: String) {
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("prefer", prefer).putString("replace", replace).putString("block", block).apply()
        cache = null
    }

    private fun parsed(): Parsed? {
        val c = ctx ?: return null
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pr = p.getString("prefer", DEFAULT_PREFER) ?: ""
        val rp = p.getString("replace", DEFAULT_REPLACE) ?: ""
        val bl = p.getString("block", DEFAULT_BLOCK) ?: ""
        val key = "$pr\u0000$rp\u0000$bl"
        cache?.let { if (it.key == key) return it }
        val prefer = HashMap<String, String>()
        pr.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { prefer[it.lowercase()] = it }
        val replace = HashMap<String, String>()
        rp.lines().forEach { l ->
            val i = l.indexOf("->").takeIf { it > 0 } ?: l.indexOf('=')
            if (i > 0) {
                val from = l.substring(0, i).trim().lowercase()
                val to = l.substring(i + (if (l.startsWith("->", i)) 2 else 1)).trim()
                if (from.isNotEmpty() && to.isNotEmpty()) replace[from] = to
            }
        }
        val block = bl.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        return Parsed(key, prefer, replace, block).also { cache = it }
    }

    private fun seedWords(): Set<String> = seed ?: run {
        val s = HashSet<String>()
        // seed vocabulary (tsv: word<TAB>weight) + bundled Hinglish roman words (one per line)
        for (f in listOf("hermes_seed_words.tsv", "hermes_hinglish_words.txt")) try {
            ctx?.assets?.open(f)?.bufferedReader()?.useLines { ls ->
                ls.forEach { l -> l.substringBefore('\t').trim().lowercase().takeIf { it.isNotEmpty() }?.let { s.add(it) } }
            }
        } catch (_: Exception) { }
        seed = s
        s
    }

    /** True for words that must never be underlined as misspelled: my list, replace targets, seed vocabulary (Hinglish). */
    fun isOwn(word: String): Boolean {
        val p = parsed() ?: return false
        val w = word.lowercase()
        return w in p.prefer || p.replace.values.any { it.equals(word, true) } || w in seedWords()
    }

    /** Re-ranks the glide candidates in place. Safe no-op when not initialised or the list is empty. */
    fun rerank(list: ArrayList<SuggestedWordInfo>) {
        val p = parsed() ?: return
        if (list.isEmpty()) return
        val seedSet = seedWords()
        // 1. replace map + canonical spelling of preferred words
        for (i in list.indices) {
            val info = list[i]
            val w = info.word.lowercase()
            val target = p.replace[w] ?: p.prefer[w]
            if (target != null && target != info.word) list[i] = info.copy(word = target)
        }
        // 2. blocked words disappear
        list.removeAll { it.word.lowercase() in p.block }
        // 3. stable partition: tier 0 = my list, tier 1 = seed vocabulary, tier 2 = rest
        val replaced = p.replace.values.map { it.lowercase() }.toSet()
        fun tier(i: SuggestedWordInfo): Int {
            val w = i.word.lowercase()
            return when {
                w in p.prefer || w in replaced -> 0
                w.length >= 3 && w in seedSet -> 1 // 1-2 letter words are too ambiguous to promote
                else -> 2
            }
        }
        val sorted = list.withIndex().sortedWith(compareBy({ tier(it.value) }, { it.index })).map { it.value }
        list.clear(); list.addAll(sorted)
    }
}
