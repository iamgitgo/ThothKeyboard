// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Hinglish (roman Hindi) mode: pure logic, no Android classes, so it is unit-tested (ThothHinglishTest).
 * Everything stays on the device; nothing here logs, stores or sends typed text.
 *
 * Data comes from three places, merged by [Lexicon]:
 *  - the bundled word list (assets/hermes_hinglish_words.txt) and curated phrase seed (assets/hermes_hinglish_phrases.txt)
 *  - the personal seed words (hermes_seed_words.tsv, git-ignored)
 *  - "My words" (MyWords prefer list)
 *
 * Mode state ([Mode]) is the English <-> Hinglish switch behind long-press on the space bar.
 */
object ThothHinglish {

    /** The two typing languages offered by the one-tap switch. */
    enum class Mode(val spaceLabel: String) {
        ENGLISH("English"),
        HINGLISH("Hinglish");

        fun toggled(): Mode = if (this == ENGLISH) HINGLISH else ENGLISH

        companion object {
            fun fromPref(value: String?): Mode = if (value == HINGLISH.name) HINGLISH else ENGLISH
        }
    }

    /**
     * Text drawn on the space bar (Gboard style: just the language name).
     * English mode keeps whatever the keyboard normally shows ([baseLabel], e.g. "English (US)").
     */
    fun spaceLabel(mode: Mode, baseLabel: String): String =
        if (mode == Mode.HINGLISH) "Hinglish" else baseLabel

    /** Words and phrases used for completions and next-word prediction. Built once, read-only afterwards. */
    class Lexicon(words: Collection<String>, phrases: Collection<String>, myWords: Collection<String> = emptyList()) {
        private val wordSet: Set<String>
        private val myWordSet: Set<String>
        /** word -> list of words that followed it in a curated phrase, in file order (first = most common). */
        private val followers = HashMap<String, MutableList<String>>()
        /** [prev, prev2] -> next, for 3-word context ("kya haal" -> "hai"). */
        private val followers2 = HashMap<String, MutableList<String>>()
        /** first words of phrases (what to offer at the start of a sentence), most frequent first. */
        private val starters: List<String>
        private val prefixIndex: List<String>

        init {
            val w = LinkedHashSet<String>()
            words.forEach { clean(it)?.let(w::add) }
            val mine = LinkedHashSet<String>()
            myWords.forEach { clean(it)?.let { m -> mine.add(m); w.add(m) } }
            val startCount = LinkedHashMap<String, Int>()
            for (p in phrases) {
                val t = p.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (t.size < 2) continue
                t.forEach { w.add(it) }
                startCount[t[0]] = (startCount[t[0]] ?: 0) + 1
                for (i in 0 until t.size - 1) {
                    followers.getOrPut(t[i]) { ArrayList() }.addIfAbsent(t[i + 1])
                    if (i >= 1) followers2.getOrPut(t[i - 1] + " " + t[i]) { ArrayList() }.addIfAbsent(t[i + 1])
                }
            }
            starters = startCount.entries.sortedByDescending { it.value }.map { it.key }
            wordSet = w
            myWordSet = mine
            prefixIndex = w.sorted()
        }

        fun contains(word: String): Boolean = word.lowercase() in wordSet

        /**
         * Roman-Hindi words that complete [prefix] (own words first, then shorter/common words).
         * Prefix must be at least 1 letter; the typed word itself is never returned.
         */
        fun completions(prefix: String, limit: Int = 3): List<String> {
            val p = prefix.lowercase()
            if (p.isEmpty() || !p.all { it.isLetter() }) return emptyList()
            return prefixIndex.asSequence()
                .filter { it.length > p.length && it.startsWith(p) }
                .sortedWith(compareBy({ it !in myWordSet }, { it.length }, { it }))
                .take(limit).toList()
        }

        /**
         * Next-word suggestions after the already typed words ([prev] = last words, oldest first).
         * Uses the two-word context first ("kya haal" -> hai), then one word ("kal" -> milte), then sentence starters.
         */
        fun nextWords(prev: List<String>, limit: Int = 3): List<String> {
            val ctx = prev.map { it.lowercase() }.filter { it.isNotEmpty() }
            val out = LinkedHashSet<String>()
            if (ctx.size >= 2) followers2[ctx[ctx.size - 2] + " " + ctx.last()]?.let { out.addAll(it) }
            if (ctx.isNotEmpty()) followers[ctx.last()]?.let { out.addAll(it) }
            if (ctx.isEmpty()) out.addAll(starters)
            return out.take(limit)
        }
    }

    private fun MutableList<String>.addIfAbsent(s: String) { if (s !in this) add(s) }

    private fun clean(raw: String): String? {
        val w = raw.trim().lowercase()
        return if (w.isNotEmpty() && w.all { it.isLetter() || it == '\'' }) w else null
    }

    /**
     * Suggestion strip for the word being typed or just finished in Hinglish mode.
     * [engine] is the normal list (best first, typed word NOT included); [typed] is the composing word ("" for prediction).
     * Rules: roman-Hindi words from the lexicon are offered, engine suggestions follow; duplicates dropped; max [limit].
     */
    fun suggest(lex: Lexicon, typed: String, prev: List<String>, engine: List<String>, limit: Int = 3): List<String> {
        val t = typed.lowercase()
        val ours = if (t.isEmpty()) lex.nextWords(prev, limit) else lex.completions(t, limit)
        val out = LinkedHashSet<String>()
        for (w in ours) out.add(w)
        for (w in engine) if (!w.equals(typed, true)) out.add(w)
        return out.take(limit)
    }

    /**
     * Autocorrect guard: in Hinglish mode a word we know is roman Hindi must be left as typed
     * (the English dictionary would otherwise turn "hain" into "chain" or "nahi" into "naughty").
     */
    fun keepAsTyped(mode: Mode, lex: Lexicon, typed: String): Boolean =
        mode == Mode.HINGLISH && typed.length > 1 && lex.contains(typed)

    /** Red-underline guard: known roman Hindi is never "misspelled", in either mode (matches MyWords.isOwn). */
    fun isAcceptedWord(lex: Lexicon, word: String): Boolean = lex.contains(word)
}
