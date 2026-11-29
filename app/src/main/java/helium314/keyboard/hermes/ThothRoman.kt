// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Amit's rule (11-29): NO Devanagari, ever. Dictation uses en-IN (roman output), but if any Devanagari still arrives
 * (a hi-IN alternative, a mixed result) it is turned into casual roman Hinglish here ("kal milte hain" style, no
 * diacritics, ASCII digits) or dropped. Pure Kotlin, on device, no network, unit-tested in ThothRomanTest.
 */
object ThothRoman {
    fun isDevanagari(c: Char) = c in '\u0900'..'\u097F'
    fun containsDevanagari(s: CharSequence?) = s != null && s.any { isDevanagari(it) }
    /** Letters of any non-Latin script (Urdu, CJK ...): never typed either. */
    fun hasForeignScript(s: CharSequence?) = s != null && s.any { it.isLetter() && Character.UnicodeScript.of(it.code) != Character.UnicodeScript.LATIN }

    /** Result of a conversion: [text] is roman only, or null when confidence is too low (caller shows "try again"). */
    data class Result(val text: String?, val changed: Boolean)

    /** Roman text for [s]: unchanged when it has no Devanagari; null when it cannot be converted with confidence. */
    fun toRoman(s: String): Result {
        if (!containsDevanagari(s)) return Result(s, false)
        val out = StringBuilder()
        var devWords = 0; var dictHits = 0; var algoWords = 0
        var i = 0
        while (i < s.length) {
            if (isDevanagari(s[i]) && s[i] != '\u0964' && s[i] != '\u0965' && s[i] !in '\u0966'..'\u096F') {
                var j = i
                while (j < s.length && isDevanagari(s[j]) && s[j] != '\u0964' && s[j] != '\u0965' && s[j] !in '\u0966'..'\u096F') j++
                val word = s.substring(i, j)
                devWords++
                val known = DICT[word]
                if (known != null) { dictHits++; out.append(known) }
                else {
                    val r = wordToRoman(word) ?: return Result(null, true)
                    algoWords++; out.append(r)
                }
                i = j
            } else {
                val c = s[i]
                when {
                    c in '\u0966'..'\u096F' -> out.append('0' + (c - '\u0966'))
                    c == '\u0964' || c == '\u0965' -> out.append('.') // danda
                    else -> out.append(c)
                }
                i++
            }
        }
        val text = out.toString()
        if (containsDevanagari(text)) return Result(null, true)
        // low confidence: mostly unknown long words -> do not guess
        if (devWords > 0 && dictHits.toDouble() / devWords < 0.4 && algoWords > 2) return Result(null, true)
        return Result(text, true)
    }

    // ---- generic word converter (schwa deletion, matras, conjuncts) ----

    private class Unit(var cons: String, var vowel: String?, var tail: String = "") // vowel: null = inherent a, "" = none (virama)

    private val CONS = mapOf(
        '\u0915' to "k", '\u0916' to "kh", '\u0917' to "g", '\u0918' to "gh", '\u0919' to "n",
        '\u091A' to "ch", '\u091B' to "chh", '\u091C' to "j", '\u091D' to "jh", '\u091E' to "n",
        '\u091F' to "t", '\u0920' to "th", '\u0921' to "d", '\u0922' to "dh", '\u0923' to "n",
        '\u0924' to "t", '\u0925' to "th", '\u0926' to "d", '\u0927' to "dh", '\u0928' to "n",
        '\u092A' to "p", '\u092B' to "ph", '\u092C' to "b", '\u092D' to "bh", '\u092E' to "m",
        '\u092F' to "y", '\u0930' to "r", '\u0932' to "l", '\u0933' to "l", '\u0935' to "v",
        '\u0936' to "sh", '\u0937' to "sh", '\u0938' to "s", '\u0939' to "h",
        '\u0958' to "q", '\u0959' to "kh", '\u095A' to "g", '\u095B' to "z", '\u095C' to "r", '\u095D' to "rh", '\u095E' to "f", '\u095F' to "y",
    )
    private val NUKTA = mapOf('\u0915' to "q", '\u0916' to "kh", '\u0917' to "g", '\u091C' to "z", '\u0921' to "r", '\u0922' to "rh", '\u092B' to "f")
    private val INDEP = mapOf(
        '\u0905' to "a", '\u0906' to "aa", '\u0907' to "i", '\u0908' to "ee", '\u0909' to "u", '\u090A' to "oo", '\u090B' to "ri",
        '\u090F' to "e", '\u0910' to "ai", '\u0913' to "o", '\u0914' to "au", '\u0911' to "o", '\u090D' to "e",
    )
    private val MATRA = mapOf(
        '\u093E' to "aa", '\u093F' to "i", '\u0940' to "ee", '\u0941' to "u", '\u0942' to "oo", '\u0943' to "ri",
        '\u0947' to "e", '\u0948' to "ai", '\u094B' to "o", '\u094C' to "au", '\u0949' to "o", '\u0945' to "e",
    )
    private const val VIRAMA = '\u094D'
    private const val NUKTA_C = '\u093C'
    private val LABIAL = setOf("p", "ph", "b", "bh", "m")

    /** Null if a character is not understood (then the whole text is dropped rather than guessed). */
    private fun wordToRoman(word: String): String? {
        val w = word.replace("\u091C\u094D\u091E", "\uE000") // private-use placeholder for the jn conjunct -> "gy"
        val units = ArrayList<Unit>()
        var pendingNasal = false
        var k = 0
        while (k < w.length) {
            val c = w[k]
            when {
                c == '\uE000' -> units.add(Unit("gy", null))
                c in CONS -> {
                    var cons = CONS.getValue(c)
                    if (k + 1 < w.length && w[k + 1] == NUKTA_C) { cons = NUKTA[c] ?: cons; k++ }
                    units.add(Unit(cons, null))
                }
                c in INDEP -> units.add(Unit("", INDEP.getValue(c)))
                c in MATRA -> { val u = units.lastOrNull() ?: return null; u.vowel = MATRA.getValue(c) }
                c == VIRAMA -> { val u = units.lastOrNull() ?: return null; u.vowel = "" }
                c == '\u0902' || c == '\u0901' -> { val u = units.lastOrNull() ?: return null; u.tail = "N" } // anusvara / chandrabindu
                c == '\u0903' -> { val u = units.lastOrNull() ?: return null; u.tail = "h" }
                c == NUKTA_C -> {}
                else -> return null
            }
            k++
        }
        if (units.isEmpty()) return null
        // schwa deletion, right to left: drop the inherent a of a medial consonant between two syllables that keep their vowel
        val keeps = BooleanArray(units.size) // does this unit end in an audible vowel?
        for (idx in units.indices.reversed()) {
            val u = units[idx]
            if (u.vowel != null) { keeps[idx] = u.vowel != ""; continue }
            val last = idx == units.size - 1
            if (last) { u.vowel = "" ; keeps[idx] = false; continue } // final inherent a is silent: kal, aap
            val first = idx == 0
            if (!first && prevHasVowelBefore(units, idx) && keeps[idx + 1] && units[idx + 1].cons.isNotEmpty()) {
                u.vowel = ""; keeps[idx] = false
            } else { keeps[idx] = true }
        }
        val sb = StringBuilder()
        for ((n, u) in units.withIndex()) {
            val v = when {
                u.vowel == null -> "a"
                u.vowel == "aa" && n == units.size - 1 && u.tail.isEmpty() -> "a" // word final aa-matra is short: kya, raha
                u.vowel == "ee" && n == units.size - 1 && u.tail.isEmpty() -> "i"
                u.vowel == "oo" && n == units.size - 1 && u.tail.isEmpty() && u.cons.isNotEmpty() -> "u"
                else -> u.vowel!!
            }
            sb.append(u.cons).append(v)
            when (u.tail) {
                "N" -> { val nextCons = units.getOrNull(n + 1)?.cons.orEmpty(); sb.append(if (nextCons in LABIAL) "m" else "n") }
                "h" -> sb.append("h")
            }
        }
        return sb.toString()
    }

    private fun prevHasVowelBefore(units: List<Unit>, idx: Int): Boolean {
        val p = units[idx - 1]
        // previous unit audible vowel: explicit vowel, or an inherent a that is itself kept (first syllable)
        return p.vowel == null || p.vowel != ""
    }

    /** High-frequency Hindi words with the spelling Amit would type himself. */
    private val DICT: Map<String, String> = mapOf(
        "\u092E\u0948\u0902" to "main", "\u092E\u0947\u0902" to "mein", "\u0939\u0948" to "hai", "\u0939\u0948\u0902" to "hain", "\u0939\u0942\u0901" to "hoon", "\u0939\u0942\u0902" to "hoon",
        "\u0939\u094B" to "ho", "\u0925\u093E" to "tha", "\u0925\u0940" to "thi", "\u0925\u0947" to "the",
        "\u0928\u0939\u0940\u0902" to "nahi", "\u0915\u094D\u092F\u093E" to "kya", "\u0915\u0948\u0938\u0947" to "kaise", "\u0915\u0948\u0938\u093E" to "kaisa", "\u0915\u0948\u0938\u0940" to "kaisi",
        "\u0915\u092C" to "kab", "\u0915\u0939\u093E\u0901" to "kahan", "\u0915\u0939\u093E\u0902" to "kahan", "\u0915\u094C\u0928" to "kaun", "\u0915\u094D\u092F\u094B\u0902" to "kyun",
        "\u0915\u093F" to "ki", "\u0915\u0932" to "kal", "\u0906\u091C" to "aaj", "\u0905\u092C" to "ab", "\u0905\u092D\u0940" to "abhi", "\u092B\u093F\u0930" to "phir",
        "\u0914\u0930" to "aur", "\u0932\u0947\u0915\u093F\u0928" to "lekin", "\u092A\u0930" to "par", "\u0938\u0947" to "se", "\u0915\u094B" to "ko", "\u0915\u093E" to "ka", "\u0915\u0940" to "ki", "\u0915\u0947" to "ke",
        "\u092D\u0940" to "bhi", "\u0939\u0940" to "hi", "\u0924\u094B" to "to", "\u092F\u0939" to "yeh", "\u092F\u0947" to "ye", "\u0935\u0939" to "woh", "\u0935\u094B" to "woh", "\u0935\u0947" to "woh",
        "\u0939\u092E" to "hum", "\u0924\u0941\u092E" to "tum", "\u0906\u092A" to "aap", "\u092E\u0948\u0902\u0928\u0947" to "maine", "\u0924\u0941\u092E\u0928\u0947" to "tumne", "\u0909\u0938\u0928\u0947" to "usne",
        "\u092E\u0941\u091D\u0947" to "mujhe", "\u0924\u0941\u092E\u094D\u0939\u0947\u0902" to "tumhein", "\u0939\u092E\u0947\u0902" to "humein", "\u092E\u0947\u0930\u093E" to "mera", "\u092E\u0947\u0930\u0940" to "meri", "\u092E\u0947\u0930\u0947" to "mere",
        "\u0924\u0941\u092E\u094D\u0939\u093E\u0930\u093E" to "tumhara", "\u0906\u092A\u0915\u093E" to "aapka", "\u0906\u092A\u0915\u0940" to "aapki", "\u0939\u092E\u093E\u0930\u093E" to "hamara", "\u0909\u0938\u0915\u093E" to "uska",
        "\u092C\u0939\u0941\u0924" to "bahut", "\u0925\u094B\u0921\u093C\u093E" to "thoda", "\u0920\u0940\u0915" to "theek", "\u0905\u091A\u094D\u091B\u093E" to "accha", "\u0905\u091A\u094D\u091B\u0940" to "achhi",
        "\u0938\u0939\u0940" to "sahi", "\u0917\u0932\u0924" to "galat", "\u0939\u093E\u0901" to "haan", "\u0939\u093E\u0902" to "haan", "\u091C\u0940" to "ji", "\u091A\u0932\u094B" to "chalo",
        "\u092E\u093F\u0932\u0924\u0947" to "milte", "\u092E\u093F\u0932\u0947\u0902\u0917\u0947" to "milenge", "\u092E\u093F\u0932\u0928\u093E" to "milna", "\u0915\u0930\u0928\u093E" to "karna", "\u0915\u0930\u094B" to "karo",
        "\u0915\u0930\u0924\u093E" to "karta", "\u0915\u0930\u0924\u0940" to "karti", "\u0915\u0930\u0924\u0947" to "karte", "\u0930\u0939\u093E" to "raha", "\u0930\u0939\u0940" to "rahi", "\u0930\u0939\u0947" to "rahe",
        "\u091C\u093E" to "ja", "\u091C\u093E\u0928\u093E" to "jaana", "\u0906\u0928\u093E" to "aana", "\u0906\u092F\u093E" to "aaya", "\u0917\u092F\u093E" to "gaya", "\u0917\u0908" to "gayi", "\u0917\u090F" to "gaye",
        "\u0926\u094B" to "do", "\u0926\u093F\u0928" to "din", "\u0930\u093E\u0924" to "raat", "\u0938\u0941\u092C\u0939" to "subah", "\u0936\u093E\u092E" to "shaam", "\u092A\u0948\u0938\u0947" to "paise",
        "\u0918\u0930" to "ghar", "\u0915\u093E\u092E" to "kaam", "\u092C\u093E\u0924" to "baat", "\u0932\u094B\u0917" to "log", "\u0915\u0941\u091B" to "kuchh", "\u0938\u092C" to "sab", "\u0915\u094B\u0908" to "koi",
        "\u0915\u093F\u0938\u0940" to "kisi", "\u091C\u092C" to "jab", "\u0924\u092C" to "tab", "\u092F\u0939\u093E\u0901" to "yahan", "\u092F\u0939\u093E\u0902" to "yahan", "\u0935\u0939\u093E\u0901" to "wahan", "\u0935\u0939\u093E\u0902" to "wahan",
        "\u0907\u0938" to "is", "\u0909\u0938" to "us", "\u092C\u093E\u0926" to "baad", "\u092A\u0939\u0932\u0947" to "pehle", "\u0938\u093E\u0925" to "saath", "\u0932\u093F\u090F" to "liye", "\u0935\u093E\u0932\u093E" to "wala",
        "\u0935\u093E\u0932\u0940" to "wali", "\u091A\u093E\u0939\u093F\u090F" to "chahiye", "\u0938\u0915\u0924\u093E" to "sakta", "\u0938\u0915\u0924\u0940" to "sakti", "\u0938\u0915\u0924\u0947" to "sakte",
        "\u0939\u094B\u0917\u093E" to "hoga", "\u0939\u094B\u0917\u0940" to "hogi", "\u0939\u094B\u0902\u0917\u0947" to "honge", "\u092C\u094B\u0932" to "bol", "\u092C\u094B\u0932\u094B" to "bolo", "\u092C\u0924\u093E\u0913" to "batao",
        "\u0926\u0947\u0916\u094B" to "dekho", "\u0938\u0941\u0928\u094B" to "suno", "\u092D\u0947\u091C" to "bhej", "\u092D\u0947\u091C\u094B" to "bhejo", "\u0927\u0928\u094D\u092F\u0935\u093E\u0926" to "dhanyavaad",
        "\u0928\u092E\u0938\u094D\u0924\u0947" to "namaste", "\u0936\u0941\u0915\u094D\u0930\u093F\u092F\u093E" to "shukriya", "\u092D\u093E\u0908" to "bhai", "\u0926\u094B\u0938\u094D\u0924" to "dost", "\u0928\u0902\u092C\u0930" to "number",
        "\u0938\u092E\u092F" to "samay", "\u0938\u092C\u0915\u094B" to "sabko", "\u0915\u093F\u0938" to "kis", "\u0907\u0928" to "in", "\u0909\u0928" to "un",
    )
}
