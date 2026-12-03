// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Network privacy panel + master kill switch.
 *
 * Stores ONLY: the kill-switch state ("offline") and, per feature, one number (calls today) plus the day those
 * numbers belong to. Never text, audio, URLs, paths or tokens. The panel shows each feature's destination HOST only.
 *
 * Every network path goes through [begin]: it throws [HermesException] while offline (so nothing is opened),
 * otherwise counts one call and returns a [Call] that [setOffline] can abort while it is still running.
 * No store attached = fail closed (treated as offline).
 */
object ThothPrivacy {
    const val OFFLINE_MESSAGE = "Offline mode is on \u2014 nothing leaves this phone"
    const val NOT_READY_MESSAGE = "Privacy switch not ready \u2014 open the Thoth Keyboard app once"
    /** Voice is recognised by the phone's own speech service; Thoth does not choose or see its address. */
    const val VOICE_DESTINATION = "Google speech service (set by Android)" // English mic only; the Hinglish mic goes to the Mac (VOICE_HINGLISH row)
    const val NOT_SET = "not set"

    enum class Feature(val label: String, val id: String) {
        AI_REWRITE("AI rewrite", "ai"),
        SEND("Send", "send"),
        MAC_CLIPS("Mac clips", "clips"),
        VOICE("Voice", "voice"),
        VOICE_HINGLISH("Voice (Hinglish)", "voice_hi"), // Hinglish mic: audio chunks go to YOUR Mac (Whisper), host = the Mac only
        VOICE_NOTE("Voice note", "voice_note"),         // Thoth F: voice note to text: audio chunks go to YOUR Mac (Whisper), nothing is kept
        VAULT("Obsidian & reminders", "vault"),         // Thoth F: capture, project note, vault search, remind me: all to YOUR Mac
        OCR("Photo to text", "ocr"),                    // Thoth F: the picked image goes to YOUR Mac (Apple Vision) and is not kept
        IDEAS("Ideas", "ideas"),                        // Idea System: POST /v1/idea (write-only, text only) + queued voice to /v1/stt, both to YOUR Mac
        IDEA_BAR("Idea Bar", "idea_bar"),               // Idea System Phase 3: list / park / promote / review / assist routes, all to YOUR Mac (counts only here)
        DIARY("Diary", "diary"),                        // Diary D3: POST /v1/diary + GET /v1/diary/history, both to YOUR Mac (counts only here; voice uses its own rows)
        RATES("Currency rates", "rates"), // Tools > Calc: not in the original list, but it is a network path so it is covered too
    }

    /** Tiny key/value store (SharedPreferences in the app, a map in tests). */
    interface Store {
        fun get(key: String): String?
        fun put(pairs: Map<String, String>)
    }

    private const val KEY_OFFLINE = "offline"
    private const val KEY_DAY = "count_day"
    private fun countKey(f: Feature) = "count_${f.id}"

    private val lock = Any()
    @Volatile private var store: Store? = null
    @Volatile var today: () -> String = { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
    private val active = HashSet<Call>()
    /** The AI key (and the panel) repaint through this when the switch flips. Called on any thread. */
    @Volatile var stateListener: (() -> Unit)? = null

    /** One in-flight network call; [abortWith] registers how to cut it. */
    class Call internal constructor() {
        @Volatile private var abort: (() -> Unit)? = null
        @Volatile private var aborted = false

        fun abortWith(f: () -> Unit) {
            abort = f
            if (aborted) f()
        }

        /** Call after the response arrives, before using it: drops the result if the switch went on meanwhile. */
        fun ensureOnline() { if (isOffline()) throw HermesException(OFFLINE_MESSAGE) }

        internal fun cut() { aborted = true; try { abort?.invoke() } catch (_: Exception) {} }

        fun end() { synchronized(lock) { active.remove(this) } }
    }

    fun attach(c: Context) {
        if (store == null) synchronized(lock) { if (store == null) store = PrefsStore(c.applicationContext) }
    }

    /** Tests: pass a fake store (or null to detach). */
    fun attachStore(s: Store?) { synchronized(lock) { store = s; active.clear() } }

    fun isOffline(): Boolean {
        val s = store ?: return true
        return s.get(KEY_OFFLINE) == "1"
    }

    /** Flip the kill switch. Turning it ON also cuts every call that is running right now. */
    fun setOffline(on: Boolean) {
        val s = store ?: return
        val toCut: List<Call>
        synchronized(lock) {
            s.put(mapOf(KEY_OFFLINE to if (on) "1" else "0"))
            toCut = if (on) active.toList() else emptyList()
            if (on) active.clear()
        }
        toCut.forEach { it.cut() }
        stateListener?.invoke()
    }

    /** Gate for every network call: throws while offline, else counts the call (today) and registers it. */
    fun begin(feature: Feature): Call {
        val s = store ?: throw HermesException(NOT_READY_MESSAGE)
        synchronized(lock) {
            if (s.get(KEY_OFFLINE) == "1") throw HermesException(OFFLINE_MESSAGE)
            val day = today()
            val updates = HashMap<String, String>()
            if (s.get(KEY_DAY) != day) {
                Feature.entries.forEach { updates[countKey(it)] = "0" }
                updates[KEY_DAY] = day
            }
            val current = if (updates.isNotEmpty()) 0 else (s.get(countKey(feature))?.toIntOrNull() ?: 0)
            updates[countKey(feature)] = (current + 1).toString()
            s.put(updates)
            return Call().also { active.add(it) }
        }
    }

    /** Calls made today (0 after midnight even if nothing ran yet). */
    fun callsToday(feature: Feature): Int {
        val s = store ?: return 0
        synchronized(lock) {
            if (s.get(KEY_DAY) != today()) return 0
            return s.get(countKey(feature))?.toIntOrNull() ?: 0
        }
    }

    // ---- Thoth H: privacy extras. Settings live in the same store; the count is ONE number per day, never content ----
    /** The store for masking / app-block settings (null before [attach]: callers then use safe defaults). */
    fun settings(): Store? = store

    private const val KEY_MASK_DAY = "mask_day"
    private const val KEY_MASK_COUNT = "mask_count"

    /** Adds [n] to today's "masked items" count (a number only). */
    fun addMasked(n: Int) {
        val s = store ?: return
        if (n <= 0) return
        synchronized(lock) {
            val day = today()
            val cur = if (s.get(KEY_MASK_DAY) == day) s.get(KEY_MASK_COUNT)?.toIntOrNull() ?: 0 else 0
            s.put(mapOf(KEY_MASK_DAY to day, KEY_MASK_COUNT to (cur + n).toString()))
        }
    }

    fun maskedToday(): Int {
        val s = store ?: return 0
        synchronized(lock) {
            if (s.get(KEY_MASK_DAY) != today()) return 0
            return s.get(KEY_MASK_COUNT)?.toIntOrNull() ?: 0
        }
    }

    fun maskedLine(): String = "Masked ${maskedToday()} ${if (maskedToday() == 1) "item" else "items"} today"

    /** Host only: no scheme, port, path, query or credentials. Blank / unparsable = [NOT_SET]. */
    fun hostOf(endpoint: String): String {
        val e = endpoint.trim()
        if (e.isEmpty()) return NOT_SET
        val withScheme = if ("://" in e) e else "http://$e"
        return try { URI(withScheme).host?.takeIf { it.isNotBlank() } ?: NOT_SET } catch (_: Exception) { NOT_SET }
    }

    /** One line of the panel. Contains the feature name, a host and a number: nothing else. */
    data class Row(val feature: Feature, val host: String, val callsToday: Int) {
        val text: String get() = "${feature.label}\n\u2192 $host \u00B7 $callsToday ${if (callsToday == 1) "call" else "calls"} today"
    }

    fun rows(endpoint: String): List<Row> {
        val host = hostOf(endpoint)
        return Feature.entries.map { f ->
            Row(f, if (f == Feature.VOICE) VOICE_DESTINATION else host, callsToday(f))
        }
    }

    // ---- what the AI key shows ----
    const val AI_LABEL_ONLINE = "AI"
    const val AI_LABEL_OFFLINE = "AI off"
    const val AI_DESCRIPTION_OFFLINE = "AI \u2014 offline mode is on, network features are off"
    fun aiLabel(offline: Boolean) = if (offline) AI_LABEL_OFFLINE else AI_LABEL_ONLINE
    fun aiDescription(offline: Boolean) = if (offline) AI_DESCRIPTION_OFFLINE else "AI"

    private class PrefsStore(c: Context) : Store {
        private val p = c.getSharedPreferences("thoth_privacy", Context.MODE_PRIVATE)
        override fun get(key: String): String? = p.getString(key, null)
        override fun put(pairs: Map<String, String>) {
            val e = p.edit(); pairs.forEach { (k, v) -> e.putString(k, v) }; e.commit() // commit: switch must be durable at once
        }
    }
}
