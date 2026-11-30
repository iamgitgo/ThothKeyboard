// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local (no AI) typing tools: calculator, currency, date/time stamps. Nothing here is logged. */
object HermesTools {
    // ---------- date / time ----------
    fun dateStamp(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    fun timeStamp(): String = SimpleDateFormat("h:mm a", Locale.US).format(Date())
    fun dateTimeStamp(): String = SimpleDateFormat("EEE, d MMM yyyy h:mm a", Locale.US).format(Date())

    // ---------- calculator ----------
    /** Evaluates + - * / ^ ( ) % and decimals. Returns null if [expr] is not a valid expression. */
    fun calc(expr: String): Double? = try {
        val p = Parser(expr.replace(',', '.').replace('x', '*').replace('\u00D7', '*').replace('\u00F7', '/').replace(" ", ""))
        val v = p.parseExpr()
        if (p.pos != p.s.length || v.isNaN() || v.isInfinite()) null else v
    } catch (_: Exception) { null }

    fun fmt(v: Double): String =
        if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString()
        else java.math.BigDecimal(v).setScale(6, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    private class Parser(val s: String) {
        var pos = 0
        fun peek() = if (pos < s.length) s[pos] else '\u0000'
        fun parseExpr(): Double {
            var v = parseTerm()
            while (peek() == '+' || peek() == '-') { val op = s[pos++]; val r = parseTerm(); v = if (op == '+') v + r else v - r }
            return v
        }
        fun parseTerm(): Double {
            var v = parsePow()
            while (peek() == '*' || peek() == '/') { val op = s[pos++]; val r = parsePow(); v = if (op == '*') v * r else v / r }
            return v
        }
        fun parsePow(): Double {
            val b = parseUnary()
            if (peek() == '^') { pos++; return Math.pow(b, parsePow()) }
            return b
        }
        fun parseUnary(): Double {
            if (peek() == '-') { pos++; return -parseUnary() }
            if (peek() == '+') { pos++; return parseUnary() }
            var v = parseAtom()
            while (peek() == '%') { pos++; v /= 100.0 }
            return v
        }
        fun parseAtom(): Double {
            if (peek() == '(') {
                pos++; val v = parseExpr()
                if (peek() != ')') throw IllegalArgumentException(); pos++; return v
            }
            val st = pos
            while (peek().isDigit() || peek() == '.') pos++
            if (st == pos) throw IllegalArgumentException()
            return s.substring(st, pos).toDouble()
        }
    }

    // ---------- currency ----------
    private val CUR = Regex("""^\s*([0-9]+(?:[.,][0-9]+)?)\s*([A-Za-z]{3})\s*(?:to|in|->|=|>)\s*([A-Za-z]{3})\s*$""")
    private val CALC_TAIL = Regex("""[0-9(][0-9+\-*/x\u00D7\u00F7^%.,() ]*$""")
    private val CUR_TAIL = Regex("""[0-9]+(?:[.,][0-9]+)?\s*[A-Za-z]{3}\s*(?:to|in|->|=|>)\s*[A-Za-z]{3}\s*$""")

    /** Pulls "100 usd to inr" off the end of [before]. Returns (matchedText, amount, from, to) or null. */
    fun findCurrency(before: String): Pair<String, Triple<Double, String, String>>? {
        val m = CUR_TAIL.find(before) ?: return null
        val g = CUR.find(m.value) ?: return null
        val amount = g.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        return m.value to Triple(amount, g.groupValues[2].uppercase(), g.groupValues[3].uppercase())
    }

    /** Pulls the arithmetic tail like "12*5+3" off the end of [before]. Strips a trailing "=". */
    fun findCalc(before: String): Pair<String, Double>? {
        val trimmed = before.trimEnd().removeSuffix("=").trimEnd()
        val m = CALC_TAIL.find(trimmed) ?: return null
        // try the longest tail first, then shrink from the left until it parses (skips leading words' digits)
        var t = m.value.trim()
        while (t.isNotEmpty()) {
            val v = calc(t)
            if (v != null && t.any { it in "+-*/x\u00D7\u00F7^%" }) return t to v
            t = t.drop(1).trimStart()
        }
        return null
    }

    /** Blocking, OFF main thread. Rates come from the Hermes route (it caches a public rates feed). */
    fun convert(endpoint: String, token: String, amount: Double, from: String, to: String): Double {
        if (endpoint.isBlank() || token.isBlank()) throw HermesException("Set endpoint + token in the Thoth Keyboard app")
        val priv = ThothPrivacy.begin(ThothPrivacy.Feature.RATES) // kill switch gate + today's count
        val conn = try { URL("$endpoint/v1/fx?base=$from").openConnection() as HttpURLConnection } catch (_: Exception) { priv.end(); throw HermesException("Bad endpoint URL") }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() }
            conn.connectTimeout = 10_000; conn.readTimeout = 10_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            val code = conn.responseCode
            priv.ensureOnline()
            if (code == 401) throw HermesException("Token rejected")
            if (code != 200) throw HermesException("Rates unavailable ($code)")
            val rates = JSONObject(conn.inputStream.bufferedReader().use { it.readText() }.also { priv.ensureOnline() }).getJSONObject("rates")
            if (!rates.has(to)) throw HermesException("Unknown currency $to")
            return amount * rates.getDouble(to)
        } catch (e: HermesException) { throw e
        } catch (e: Exception) {
            if (ThothPrivacy.isOffline()) throw HermesException(ThothPrivacy.OFFLINE_MESSAGE)
            if (e is java.io.IOException) throw HermesException("Can't reach Hermes for rates")
            throw HermesException("Rates failed")
        }
        finally { priv.end(); conn.disconnect() }
    }
}

/** Snippets: one per line, "name | text". Blanks are written {like this}; the strip walks you through them. */
object HermesSnippets {
    private const val PREFS = "hermes_snippets"
    private const val KEY = "text"
    const val DEFAULT = "## Personal\n" +
        "Thanks | Thanks so much, I really appreciate it!\n" +
        "On my way | On my way, will be there in {minutes} minutes.\n" +
        "Meeting | Hi {name}, can we meet on {day} at {time}? Let me know what works.\n" +
        "Sign off | Thanks and regards,\\n{name}\n" +
        "## Suppliers\n" +
        "Follow up | Hi {name}, just following up on {topic}. Any update?\n" +
        "Price request | Hi {name}, could you send your best price for {qty} pieces? Please include MOQ and lead time. Thanks, {date}.\n" +
        "Sample request | Hi {name}, we'd like a sample of this item before ordering {qty}. Please share cost and shipping time.\n" +
        "## Brand\n" +
        "Brand intro | Hi {name}, thanks for your interest. We'll get back to you by {date} {time}.\n"

    /** [folder] = the `## Name` header above the snippet in the list ("" = no folder). */
    data class Snippet(val name: String, val body: String, val folder: String = "")

    fun raw(c: Context): String = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, DEFAULT) ?: DEFAULT
    fun save(c: Context, text: String) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY, text) }

    fun list(c: Context): List<Snippet> = parse(raw(c))

    /** Thoth G: `## Suppliers` starts a folder; every snippet line below it belongs to that folder until the next header. */
    fun parse(text: String): List<Snippet> {
        var folder = ""
        val out = ArrayList<Snippet>()
        for (line in text.lines()) {
            ThothSnippetText.folderOf(line)?.let { folder = it; continue }
            val i = line.indexOf('|')
            if (i < 1) continue
            val s = Snippet(line.substring(0, i).trim(), line.substring(i + 1).trim().replace("\\n", "\n"), folder)
            if (s.name.isNotEmpty() && s.body.isNotEmpty()) out.add(s)
        }
        return out
    }

    /** Folder names in list order (empty when the list has no `##` headers). */
    fun folders(all: List<Snippet>): List<String> = all.map { it.folder }.filter { it.isNotEmpty() }.distinct()

    /** Adds Suppliers / Brand / Personal starter folders at the end, unless the list already has folders. */
    fun withStarterFolders(current: String): String =
        if (current.lines().any { ThothSnippetText.folderOf(it) != null }) current
        else current.trimEnd() + "\n" + ThothSnippetText.STARTER_FOLDERS

    private val BLANK = Regex("""\{[^{}\n]{1,30}\}""")

    fun hasBlanks(body: String) = BLANK.containsMatchIn(body)

    /** Finds the first blank at or after [from]; returns its range, or null. */
    fun nextBlank(text: String, from: Int): IntRange? = BLANK.find(text, from.coerceIn(0, text.length))?.range
}
