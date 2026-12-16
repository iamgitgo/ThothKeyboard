// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Diary D3: pure logic that is not ranking: voice splitter + fuzzy matcher (port of Mauj `src/diary/voice.ts`), the entry
 * model, clock text, mood / belly values, hold-menu helpers and the Hinglish roman guard. No Android classes (ThothDiaryLogicTest).
 * Nothing here logs; nothing here reads the vault.
 */
object ThothDiaryLogic {
    val MOODS = listOf("\uD83D\uDE1E", "\uD83D\uDE15", "\uD83D\uDE10", "\uD83D\uDE42", "\uD83D\uDE0A")
    val BELLY = listOf("calm", "gassy", "cramp", "urgent")
    val KINDS = listOf("food", "drink", "med", "supp", "mood", "body", "note",
        // Mauj Diary category buttons (AMENDMENT 6): the keyboard does not write them, but a sealed queue / cache line that carries one must not be dropped.
        "mind", "emotion", "symptom", "sleep", "move", "sadhana", "arth", "kaam")
    /** Only these kinds ever become chips / ranking history (same as the Mac side). Every other kind is tolerated and ignored by the ranking. */
    val CHIP_KINDS = listOf("food", "drink", "med", "supp", "note")
    val SOURCES = listOf("kb", "mauj", "voice")

    /** Same cap as the Mac route (clean_field default). */
    const val MAX_TEXT = 200
    const val UNDO_MS = 8_000L

    /** One thing to log. [id] is the idempotency key the Mac keeps in its ledger (so an offline retry never doubles a line). */
    data class Entry(val id: String, val day: String, val time: String, val kind: String, val text: String, val qty: Double? = null, val src: String = "kb")

    /** Same as Mauj cleanField: one line, no pipes, collapsed spaces, at most [mx] chars. */
    fun cleanField(s: String?, mx: Int = MAX_TEXT): String =
        (s ?: "").replace(Regex("[\\r\\n\\u0000-\\u001f]+"), " ").replace("|", "/").replace(Regex("\\s+"), " ").trim().take(mx)

    fun minuteToTime(m: Int): String = "%02d:%02d".format((m / 60) % 24, m % 60)

    fun clock12(minute: Int): String { val h = (minute / 60) % 24; val m = minute % 60; return "${if (h % 12 == 0) 12 else h % 12}:${m.toString().padStart(2, '0')} ${if (h < 12) "AM" else "PM"}" }

    /** Quantity as the line stores it: 3.0 -> "3", 1.5 -> "1.5". */
    fun qtyText(q: Double?): String? = q?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() }

    /** "dal rice, tea (1:20 PM)" style line for the Undo bar; at most [max] names then "+N". */
    fun loggedLine(names: List<String>, minute: Int, max: Int = 4): String {
        val shown = names.take(max).joinToString(", ")
        val more = if (names.size > max) " +${names.size - max}" else ""
        return "Logged: $shown$more \u00B7 ${clock12(minute)}"
    }

    // ------------------------------------------------------------------------------------------ voice (port of voice.ts)

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD).replace(Regex("[\\u0300-\\u036f]"), "").replace(Regex("[^a-z0-9 ]+"), " ").replace(Regex("\\s+"), " ").trim()

    /** Split on commas, "and", "aur", "&", ";" and "phir". Empty pieces are dropped. */
    fun splitSpoken(text: String?): List<String> =
        (text ?: "").split(Regex("\\s*(?:,|;|&|\\band\\b|\\baur\\b|\\bphir\\b)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim().replace(Regex("^[.\\s]+|[.\\s]+$"), "") }.filter { it.isNotEmpty() }

    private fun lev(a: String, b: String): Int {
        val dp = Array(a.length + 1) { i -> IntArray(b.length + 1).also { it[0] = i } }
        for (j in 1..b.length) dp[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length)
            dp[i][j] = min(min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + (if (a[i - 1] == b[j - 1]) 0 else 1))
        return dp[a.length][b.length]
    }

    private fun sim(a: String, b: String): Double = if (a.isNotEmpty() || b.isNotEmpty()) 1 - lev(a, b).toDouble() / max(a.length, b.length) else 0.0

    /** Similarity 0..1 between a spoken piece and an item name or alias (whole string and word by word). */
    fun matchScore(piece: String, label: String): Double {
        val p = norm(piece); val l = norm(label)
        if (p.isEmpty() || l.isEmpty()) return 0.0
        if (p == l) return 1.0
        var best = sim(p, l)
        val pw = p.split(' '); val lw = l.split(' ')
        val heard = lw.count { w -> pw.any { x -> sim(x, w) >= 0.75 } }.toDouble() / lw.size
        if (heard == 1.0) best = max(best, 0.9)
        else if (pw.size == 1 && lw.size > 1 && lw.any { w -> sim(pw[0], w) >= 0.8 }) best = max(best, 0.75)
        return best
    }

    data class VoiceMatch(val piece: String, val item: ThothDiaryRank.Item?, val score: Double, val qty: Double? = null)

    private val NUMWORDS = mapOf("one" to 1, "ek" to 1, "two" to 2, "do" to 2, "three" to 3, "teen" to 3, "four" to 4, "char" to 4, "five" to 5, "paanch" to 5)
    private val QTY_RE = Regex("\\b(\\d+|one|two|three|four|five|ek|do|teen|char|paanch)\\b", RegexOption.IGNORE_CASE)
    private val UNIT_RE = Regex("\\b(glass(es)?|glasses|cups?)\\b", RegexOption.IGNORE_CASE)

    /** Match each spoken piece. Below [threshold] the piece is kept as free text (never a wrong guess). */
    fun matchSpoken(text: String?, items: List<ThothDiaryRank.Item>, threshold: Double = 0.72): List<VoiceMatch> =
        splitSpoken(text).map { piece ->
            var qty: Double? = null; var rest = piece
            val q = QTY_RE.find(piece)
            if (q != null) {
                qty = (q.groupValues[1].toIntOrNull() ?: NUMWORDS[q.groupValues[1].lowercase()])?.toDouble()
                rest = UNIT_RE.replaceFirst(piece.replaceFirst(q.value, " "), " ").trim()
            }
            var best: ThothDiaryRank.Item? = null; var bestScore = 0.0
            for (it in items) for (label in listOf(it.name) + it.aliases) {
                val s = matchScore(rest.ifEmpty { piece }, label)
                if (s > bestScore) { bestScore = s; best = it }
            }
            val b = best
            if (b != null && bestScore >= threshold) VoiceMatch(piece, b, Math.round(bestScore * 100) / 100.0, if (b.unit != null) qty else null)
            else VoiceMatch(piece, null, Math.round(bestScore * 100) / 100.0)
        }

    /** Voice / typed text -> entries. A matched piece becomes its item (kind + remembered unit); an unmatched piece is a free-text `note`. */
    fun entriesFor(matches: List<VoiceMatch>, day: String, minute: Int, src: String, newId: () -> String, qtyFor: (ThothDiaryRank.Item) -> Double? = { null }): List<Entry> =
        matches.mapNotNull { m ->
            val it = m.item
            if (it != null) Entry(newId(), day, minuteToTime(minute), it.kind, it.name, if (it.unit != null) (m.qty ?: qtyFor(it)) else null, src)
            else cleanField(m.piece).takeIf { t -> t.isNotEmpty() }?.let { t -> Entry(newId(), day, minuteToTime(minute), "note", t, null, src) }
        }

    // ------------------------------------------------------------------------------------------ hold menu

    /** "Took my meds": the med items of the slot, minus the ones already logged today (shown only after a confirm tap). */
    fun medsForSlot(items: List<ThothDiaryRank.Item>, slot: String, loggedToday: Set<String>): List<ThothDiaryRank.Item> =
        items.filter { it.kind == "med" && it.slot == slot && it.name !in loggedToday }

    /** Stack member "Warm water x3" -> name + qty (same as Mauj splitQty). */
    fun splitQty(s: String): Pair<String, Double?> {
        val m = Regex("^(.*?)\\s+x(\\d+)$", RegexOption.IGNORE_CASE).find(s.trim())
        return if (m != null) m.groupValues[1] to m.groupValues[2].toDouble() else s.trim() to null
    }

    /** The stack chip fits when none of its items was logged today and the top ranked chip is one of its members (same rule as Mauj stackChip). */
    fun stackThatFits(stacks: List<Pair<String, List<String>>>, items: List<ThothDiaryRank.Item>, loggedToday: Set<String>, top: String?): Pair<String, List<String>>? {
        for ((name, members) in stacks) {
            val names = members.map { splitQty(it).first }
            if (!names.all { n -> items.any { it.name == n } }) continue
            if (names.any { it in loggedToday }) continue
            if (top != null && top in names) return name to members
        }
        return null
    }

    // ------------------------------------------------------------------------------------------ gates

    enum class Gate { OPEN, LOCKED, BLOCKED_FIELD, SWITCH_OFF }

    /** Locked phone, blocked field (password / banking) and the master switch all refuse; the kill switch does NOT (logging stays local, sync waits). */
    fun gate(locked: Boolean, fieldBlocked: Boolean, switchOn: Boolean): Gate = when {
        locked -> Gate.LOCKED
        !switchOn -> Gate.SWITCH_OFF
        fieldBlocked -> Gate.BLOCKED_FIELD
        else -> Gate.OPEN
    }

    fun gateMessage(g: Gate, blockedMsg: String): String? = when (g) {
        Gate.OPEN -> null
        Gate.LOCKED -> ThothLockGuard.MESSAGE
        Gate.BLOCKED_FIELD -> blockedMsg
        Gate.SWITCH_OFF -> "Diary is off \u2014 switch it on in Thoth Keyboard > Privacy"
    }

    /** Kill switch on: voice and sync are network paths and wait; chips still log into the sealed phone queue. */
    fun voiceAllowed(offline: Boolean): Boolean = !offline
}
