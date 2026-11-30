// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth H (39): hides sensitive-looking numbers before any text goes to an AI route, and puts them back in the answer.
 *
 * Pure logic (no Android): [mask] swaps each hit for a stable placeholder like [PHONE_1] (same original = same
 * placeholder), [Masked.restore] swaps them back and REFUSES (returns [Restored.Failed]) when the model dropped, altered
 * or invented a placeholder, so the caller keeps the original text untouched. Nothing here stores or logs text.
 */
object ThothMask {
    enum class Cat(val id: String, val label: String, val tag: String, val defaultOn: Boolean) {
        PHONE("phone", "Phone numbers", "PHONE", true),
        CARD("card", "Card numbers (Luhn)", "CARD", true),
        IBAN("iban", "IBAN / bank accounts", "BANK", true),
        SSN("ssn", "SSN-like numbers", "SSN", true),
        OTP("otp", "OTP / verification codes", "CODE", true),
        EMAIL("email", "E-mail addresses", "EMAIL", false), // optional: off until Amit turns it on
    }

    /** Placeholders carry the tag and a number, e.g. [PHONE_1]. */
    private val PLACEHOLDER = Regex("""\[([A-Z]{3,6})_(\d{1,3})]""")
    /** Loose spelling a model may produce instead: brackets of other widths, spaces, lower case. */
    private val LOOSE = Regex("""[\[\u3010\uFF3B(]\s*([A-Za-z]{3,6})[_ \-]?(\d{1,3})\s*[]\u3011\uFF3D)]""")
    private val TAGS = Cat.entries.map { it.tag }.toSet()

    class Masked(val text: String, private val map: Map<String, String>, val counts: Map<Cat, Int>) {
        val count get() = map.size
        val changed get() = map.isNotEmpty()
        fun placeholders(): Set<String> = map.keys
        fun originalOf(ph: String): String? = map[ph]
        /** Test helper: placeholders in the order they were created. */
        fun keysInOrder(): List<String> = map.keys.toList()

        /** [lenient] = the model may legitimately leave some out (summaries). Altered or invented ones always fail. */
        fun restore(answer: String, lenient: Boolean = false): Restored {
            if (map.isEmpty()) return Restored.Ok(answer)
            // 1) tidy loose spellings of OUR placeholders into the exact form; unknown tag/number = altered
            var bad = false
            val tidy = LOOSE.replace(answer) { m ->
                val tag = m.groupValues[1].uppercase()
                val ph = "[${tag}_${m.groupValues[2]}]"
                if (tag in TAGS) { if (ph in map) ph else { bad = true; m.value } } else m.value
            }
            if (bad) return Restored.Failed(WARNING)
            // 2) any exact placeholder-looking token that we never issued = invented
            for (m in PLACEHOLDER.findAll(tidy)) if (m.value !in map) return Restored.Failed(WARNING)
            // 3) each issued placeholder must come back (unless lenient)
            if (!lenient && map.keys.any { it !in tidy }) return Restored.Failed(WARNING)
            // 4) restore in one pass (placeholders are bracketed, so one never contains another)
            val out = PLACEHOLDER.replace(tidy) { m -> map[m.value] ?: m.value }
            return Restored.Ok(out)
        }
    }

    sealed class Restored {
        data class Ok(val text: String) : Restored()
        data class Failed(val warning: String) : Restored()
    }

    const val WARNING = "AI changed a protected number \u2014 nothing was replaced. Try again or turn masking off."

    // ---------------- patterns ----------------
    private val URL = Regex("""(?i)\b(?:https?://|www\.)\S+""")
    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")
    private val IBAN = Regex("""\b[A-Z]{2}\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,4})?\b""")
    private val SSN = Regex("""(?<![\d-])\d{3}-\d{2}-\d{4}(?![\d-])""")
    private val CARD = Regex("""(?<![\d-])\d(?:[ -]?\d){12,18}(?![\d-])""")
    // phone: +CC groups, US (xxx) xxx-xxxx / xxx-xxx-xxxx, India 10 digits starting 6-9 (optionally +91 / 0 / split 5+5)
    private val PHONE_PLUS = Regex("""(?<![\w+])\+\d{1,3}[ .-]?(?:\(\d{1,4}\)[ .-]?)?\d{1,5}(?:[ .-]?\d{2,5}){1,4}(?!\d)""")
    private val PHONE_US = Regex("""(?<![\w.$/-])(?:1[ .-]?)?(?:\(\d{3}\)[ .-]?|\d{3}[ .-])\d{3}[ .-]\d{4}(?![\w-])""")
    private val PHONE_IN = Regex("""(?<![\w.$/+-])(?:0|91[ -]?)?[6-9]\d{4}[ -]?\d{5}(?![\w-])""")
    private val OTP_CTX = Regex("""(?i)(?:otp|one[- ]?time|verification|verify|security|login|auth(?:entication)?|passcode|pin|code)\b[^\d\n]{0,25}(?<![\d-])(\d{4,8})(?![\d-])""")
    private val OTP_TAIL = Regex("""(?i)(?<![\d-])(\d{4,8})(?![\d-])\s*(?:is|=)?\s*(?:your|the)?\s*(?:otp|one[- ]?time|verification|security|login)\b""")
    private val ACCOUNT_CTX = Regex("""(?i)(?:account|acct|a/c|routing|aba|ifsc|swift)\b[^\d\n]{0,20}(?<![\d-])(\d{8,17})(?![\d-])""")
    private val ORDERISH = Regex("""(?i)(?:order|invoice|tracking|track|ticket|ref(?:erence)?|confirmation|shipment|awb|sku|po|item|id|no|number|#)\W{0,4}$""")

    private fun digits(s: String) = s.filter { it.isDigit() }

    fun luhn(d: String): Boolean {
        if (d.length !in 13..19 || d.any { !it.isDigit() }) return false
        var sum = 0
        var dbl = false
        for (i in d.length - 1 downTo 0) {
            var n = d[i] - '0'
            if (dbl) { n *= 2; if (n > 9) n -= 9 }
            sum += n; dbl = !dbl
        }
        return sum % 10 == 0
    }

    /** IBAN mod-97 check (keeps random words like 'GB12 ABCD ...' from matching). */
    fun ibanOk(raw: String): Boolean {
        val s = raw.replace(" ", "")
        if (s.length !in 15..34) return false
        val r = s.substring(4) + s.substring(0, 4)
        var rem = 0
        for (ch in r) {
            val v = when { ch.isDigit() -> ch - '0'; ch in 'A'..'Z' -> ch - 'A' + 10; else -> return false }
            rem = if (v >= 10) (rem * 100 + v) % 97 else (rem * 10 + v) % 97
        }
        return rem == 1
    }

    private class Hit(val start: Int, val end: Int, val cat: Cat)

    /** [enabled] = categories that are on. Returns the masked text plus the placeholder map. */
    fun mask(text: String, enabled: Set<Cat> = Cat.entries.filter { it.defaultOn }.toSet()): Masked {
        if (text.isEmpty() || enabled.isEmpty()) return Masked(text, emptyMap(), emptyMap())
        val hits = ArrayList<Hit>()
        // URLs are never touched (ids and numbers in links are not private numbers); e-mail inside is skipped too
        val urls = URL.findAll(text).map { it.range }.toList()
        fun inUrl(s: Int, e: Int) = urls.any { s >= it.first && e - 1 <= it.last }
        fun overlaps(s: Int, e: Int) = hits.any { s < it.end && e > it.start }
        fun add(s: Int, e: Int, c: Cat) { if (c in enabled && !inUrl(s, e) && !overlaps(s, e)) hits.add(Hit(s, e, c)) }
        fun orderish(s: Int) = ORDERISH.containsMatchIn(text.substring(maxOf(0, s - 14), s))

        // strongest evidence first, so overlaps resolve in its favour
        for (m in IBAN.findAll(text)) if (ibanOk(m.value)) add(m.range.first, m.range.last + 1, Cat.IBAN)
        for (m in EMAIL.findAll(text)) add(m.range.first, m.range.last + 1, Cat.EMAIL)
        for (m in SSN.findAll(text)) add(m.range.first, m.range.last + 1, Cat.SSN)
        for (m in CARD.findAll(text)) {
            val d = digits(m.value)
            // plain unbroken digits right after "order #" etc. are order numbers, not cards, even when Luhn passes by luck
            if (luhn(d) && !(m.value.none { !it.isDigit() } && orderish(m.range.first))) add(m.range.first, m.range.last + 1, Cat.CARD)
        }
        for (rx in listOf(OTP_CTX, OTP_TAIL)) for (m in rx.findAll(text)) {
            val g = m.groups[1] ?: continue
            if (g.value.length == 4 && g.value.toInt() in 1900..2100 && !m.value.lowercase().let { "otp" in it || "one" in it || "verif" in it }) continue // a year, not a code
            add(g.range.first, g.range.last + 1, Cat.OTP)
        }
        for (m in ACCOUNT_CTX.findAll(text)) { val g = m.groups[1] ?: continue; add(g.range.first, g.range.last + 1, Cat.IBAN) }
        for (m in PHONE_PLUS.findAll(text)) if (digits(m.value).length in 8..15) add(m.range.first, m.range.last + 1, Cat.PHONE)
        for (m in PHONE_US.findAll(text)) if (!orderish(m.range.first)) add(m.range.first, m.range.last + 1, Cat.PHONE)
        for (m in PHONE_IN.findAll(text)) if (!orderish(m.range.first)) add(m.range.first, m.range.last + 1, Cat.PHONE)

        if (hits.isEmpty()) return Masked(text, emptyMap(), emptyMap())
        hits.sortBy { it.start }
        val map = LinkedHashMap<String, String>()
        val byOriginal = HashMap<String, String>()
        val perCat = HashMap<Cat, Int>()
        val sb = StringBuilder()
        var pos = 0
        for (h in hits) {
            sb.append(text, pos, h.start)
            val original = text.substring(h.start, h.end)
            val key = h.cat.tag + "|" + (if (h.cat == Cat.EMAIL) original.lowercase() else digits(original).ifEmpty { original })
            val ph = byOriginal.getOrPut(key) {
                val n = (perCat[h.cat] ?: 0) + 1
                perCat[h.cat] = n
                "[${h.cat.tag}_$n]".also { map[it] = original }
            }
            sb.append(ph)
            pos = h.end
        }
        sb.append(text, pos, text.length)
        return Masked(sb.toString(), map, perCat)
    }

    /**
     * The whole round trip around one AI call. [send] gets ONLY the masked text. A broken placeholder becomes a
     * [HermesException] with the warning, so callers show it and leave the field alone.
     */
    fun roundTrip(text: String, mode: HermesMode?, enabled: Set<Cat>, counted: (Int) -> Unit, send: (String) -> String): String {
        val m = mask(text, enabled)
        if (!m.changed) return send(text)
        counted(m.count)
        val answer = send(m.text)
        return when (val r = m.restore(answer, lenientFor(mode))) {
            is Restored.Ok -> r.text
            is Restored.Failed -> throw HermesException(r.warning)
        }
    }

    /** Modes where dropping a placeholder is normal (the answer is shorter than the text). */
    fun lenientFor(mode: HermesMode?) = mode == HermesMode.SUMMARIZE || mode == HermesMode.EXPLAIN || mode == HermesMode.ASK

    // ---------------- settings (stored in the privacy store; never any text) ----------------
    const val KEY_ON = "mask_on"
    private fun catKey(c: Cat) = "mask_cat_${c.id}"

    fun isOn(s: ThothPrivacy.Store?): Boolean = s?.get(KEY_ON) != "0"
    fun enabled(s: ThothPrivacy.Store?): Set<Cat> {
        if (!isOn(s)) return emptySet()
        return Cat.entries.filter { c -> when (s?.get(catKey(c))) { "1" -> true; "0" -> false; else -> c.defaultOn } }.toSet()
    }
    fun setOn(s: ThothPrivacy.Store, on: Boolean) = s.put(mapOf(KEY_ON to if (on) "1" else "0"))
    fun setCat(s: ThothPrivacy.Store, c: Cat, on: Boolean) = s.put(mapOf(catKey(c) to if (on) "1" else "0"))
}
