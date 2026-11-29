// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth S (Spanish chats). Pure logic (no Android classes) + the two-call network helper, unit-tested.
 *
 *  - incoming: select a message in another app -> "Translate with Thoth" ([ThothTranslateActivity]) -> English
 *  - outgoing: AI strip "ES" -> Spanish preview with an English back-translation line
 *  - per-app Spanish mode: only a set of package names; it changes what the AI key does, never reads the screen, never sends.
 * Text is held in memory for one request. Nothing here logs or stores text.
 */
object ThothTranslate {
    const val MAX_CHARS = 6000 // same cap as the server (MAX_CHARS in keyboard_api.py)
    const val MENU_LABEL = "Translate with Thoth"

    // ---------------- selected text coming from the selection menu ----------------

    /** The text Android hands to a PROCESS_TEXT activity: trimmed, capped, null when blank. */
    fun extract(raw: CharSequence?): String? {
        val t = raw?.toString()?.trim().orEmpty()
        if (t.isEmpty()) return null
        return if (t.length > MAX_CHARS) t.take(MAX_CHARS) else t
    }

    /** The package that started the activity (Activity.referrer, android-app://pkg), or null. */
    fun packageFromReferrer(referrer: String?): String? {
        val r = referrer ?: return null
        val p = r.removePrefix("android-app://").substringBefore('/').trim()
        return p.takeIf { r.startsWith("android-app://") && it.isNotEmpty() }
    }

    // ---------------- direction ----------------

    enum class Direction(val mode: HermesMode, val title: String) {
        TO_ENGLISH(HermesMode.TRANSLATE_EN, "Spanish \u2192 English"),
        TO_SPANISH(HermesMode.TRANSLATE_ES, "English \u2192 Spanish");
        fun flipped() = if (this == TO_ENGLISH) TO_SPANISH else TO_ENGLISH
    }

    private val SPANISH_WORDS = setOf("el", "la", "los", "las", "un", "una", "de", "del", "que", "y", "en", "es", "por", "para", "con", "no",
        "se", "me", "te", "mi", "tu", "su", "lo", "al", "muy", "pero", "como", "qué", "cuánto", "hola", "gracias", "puedo", "puedes", "podemos",
        "tengo", "tienes", "estoy", "está", "están", "quiero", "necesito", "mañana", "hoy", "ayer", "envío", "paquete", "precio", "saludos",
        "buenos", "buenas", "días", "tardes", "noches", "favor", "claro", "bueno", "sí", "ya", "más", "también", "porque", "cuando", "donde")
    private val ENGLISH_WORDS = setOf("the", "and", "you", "your", "is", "are", "was", "to", "of", "for", "with", "this", "that", "it", "we",
        "have", "has", "can", "could", "would", "will", "please", "thanks", "thank", "hello", "hi", "not", "but", "my", "me", "our", "when",
        "what", "how", "just", "so", "be", "on", "at", "in", "from", "if", "do", "does", "let", "know", "ok", "okay")

    /** Rough language guess for a short chat message. Only used to choose a default direction; the user can flip it. */
    fun looksSpanish(text: String): Boolean = score(text).let { (es, en) -> es > en }
    fun looksEnglish(text: String): Boolean = score(text).let { (es, en) -> en > es && en >= 2 }

    private fun score(text: String): Pair<Int, Int> {
        val words = text.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        var es = words.count { it in SPANISH_WORDS }
        val en = words.count { it in ENGLISH_WORDS }
        if (text.any { it in "\u00bf\u00a1\u00f1\u00e1\u00e9\u00ed\u00f3\u00fa" || it in "\u00d1\u00c1\u00c9\u00cd\u00d3\u00da" }) es += 2
        return es to en
    }

    /**
     * Default direction for select-to-translate. Spanish mode ON for the source app forces English (the incoming message is
     * Spanish, Amit reads English). Otherwise: clearly English text goes to Spanish, everything else to English.
     */
    fun defaultDirection(text: String, spanishModeOn: Boolean): Direction = when {
        spanishModeOn -> Direction.TO_ENGLISH
        looksEnglish(text) && !looksSpanish(text) -> Direction.TO_SPANISH
        else -> Direction.TO_ENGLISH
    }

    // ---------------- per-app Spanish mode (set of package names, stored comma separated) ----------------

    const val MAX_APPS = 60

    fun parseApps(raw: String?): Set<String> =
        (raw ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() && it.length <= 120 }.take(MAX_APPS).toCollection(LinkedHashSet())

    fun serializeApps(apps: Collection<String>): String = apps.joinToString(",")

    fun isOn(raw: String?, pkg: String?): Boolean = pkg != null && pkg in parseApps(raw)

    /** Returns the new stored string with [pkg] flipped. A null / blank package changes nothing. */
    fun toggle(raw: String?, pkg: String?): String {
        val set = parseApps(raw).toMutableSet()
        if (pkg.isNullOrBlank()) return serializeApps(set)
        if (!set.remove(pkg)) set.add(pkg)
        return serializeApps(set)
    }

    // ---------------- keyboard preview helpers ----------------

    /** What the ES chip does to the field text; the preview is always shown (never auto-replace). */
    fun alwaysPreview(mode: HermesMode?) = mode == HermesMode.TRANSLATE_ES || mode == HermesMode.TRANSLATE_EN

    /** Small line under the Spanish preview. */
    fun backLine(back: String?): String? = back?.trim()?.takeIf { it.isNotEmpty() }?.let { "EN: $it" }

    // ---------------- network: Spanish + English back-translation ----------------

    class Result(val text: String, val back: String?)

    /**
     * Blocking, run OFF the main thread. [mode] TRANSLATE_ES also fetches an English back-translation of the Spanish result
     * (second call, same gates). If the back-translation fails the Spanish result is still returned (back = null).
     * A cancelled call or the kill switch aborts everything (HermesException).
     */
    fun translate(endpoint: String, token: String, text: String, mode: HermesMode, call: HermesCall? = null,
                  rewrite: (String, HermesMode) -> String = { t, m -> HermesClient.rewrite(endpoint, token, t, m, call) }): Result {
        val out = rewrite(text, mode)
        if (mode != HermesMode.TRANSLATE_ES) return Result(out, null)
        val back = try { rewrite(out, HermesMode.TRANSLATE_EN) } catch (e: HermesException) {
            if (call?.cancelled == true || e.message == ThothPrivacy.OFFLINE_MESSAGE) throw e else null
        }
        return Result(out, back)
    }
}
