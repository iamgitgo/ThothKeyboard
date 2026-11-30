// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.security.SecureRandom

/**
 * Idea System Phase 1 (B): pure logic of the capture queue. No Android classes, so it is unit-tested (ThothIdeaTest).
 *
 * The idea always lands in the private queue FIRST (offline-first); sending is a separate, retried step. WRITE-ONLY:
 * nothing here (or anywhere in the capture path) reads vault content. Never logs text or audio.
 *
 * Each queued idea is two sealed files: `<id>.q` (small JSON: kind, source, times, attempts + the text) and, for a voice
 * idea that is waiting to be turned into text, `<id>.pcm` (raw 16 kHz mono PCM16). The pcm file is deleted the moment
 * the Mac has returned the text (or the recording turns out to be empty); it is never kept and never logged.
 */
object ThothIdea {
    /** Same cap as the Mac route (idea_routes.MAX_TEXT). */
    const val MAX_CHARS = 20_000
    /** Longest voice recording: 28 s of 16 kHz PCM16 = 896 000 bytes, so the WAV (+44 bytes) stays under the Mac's 1 MB body cap. */
    const val MAX_RECORD_SECONDS = 28
    const val MAX_PCM_BYTES = MAX_RECORD_SECONDS * ThothStt.SAMPLE_RATE * 2

    enum class Source(val wire: String) { LOCK("lock"), KEYBOARD("keyboard"), SHARE("share"), VOICE("voice"), APP("app") }
    enum class Kind { TEXT, VOICE }

    private val rng = SecureRandom()

    /** Client id: letters/digits only, 33 chars; matches the Mac's `^[A-Za-z0-9_-]{8,64}$` and is never used as a file name there. */
    fun newId(): String {
        val b = ByteArray(16); rng.nextBytes(b)
        return "a" + b.joinToString("") { "%02x".format(it) }
    }

    enum class Check { OK, EMPTY, TOO_LONG }

    fun check(text: String?): Check = when {
        text == null || text.isBlank() -> Check.EMPTY
        text.length > MAX_CHARS -> Check.TOO_LONG
        text.indexOf('\u0000') >= 0 -> Check.EMPTY
        else -> Check.OK
    }

    /** Retry delay after [attempts] failed tries: 30 s, 1 m, 2 m, 4 m ... capped at 1 h. */
    fun backoffMs(attempts: Int): Long {
        val n = (attempts - 1).coerceIn(0, 7)
        return minOf(30_000L shl n, 3_600_000L)
    }

    /** Roman letters only, always (Devanagari is transliterated or dropped; other scripts dropped). Null = nothing usable. */
    fun romanOnly(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        var out: String? = t
        if (ThothRoman.containsDevanagari(t)) out = ThothRoman.toRoman(t).text?.trim()?.takeIf { it.isNotBlank() }
        if (out != null && (ThothRoman.containsDevanagari(out) || ThothRoman.hasForeignScript(out))) out = null
        return out
    }

    /** The Mac's speech route refuses a body over 15 s: a long recording goes in slices of at most [maxSeconds]. */
    const val SLICE_SECONDS = 12

    /**
     * Cuts raw PCM16 into slices of at most [maxSeconds]; each cut sits at the quietest 100 ms block in the last 2 s before the
     * limit so a word is rarely split. Pure.
     */
    fun splitPcm(pcm: ByteArray, maxSeconds: Int = SLICE_SECONDS): List<ByteArray> {
        val max = maxSeconds * ThothStt.SAMPLE_RATE * 2
        if (pcm.size <= max) return listOf(pcm)
        val block = ThothStt.SAMPLE_RATE / 10 * 2   // 100 ms in bytes
        val look = 2 * ThothStt.SAMPLE_RATE * 2     // search window: last 2 s
        val out = ArrayList<ByteArray>()
        var start = 0
        while (pcm.size - start > max) {
            val end = start + max
            var cut = end
            var best = Long.MAX_VALUE
            var p = end - block
            while (p >= end - look && p > start + block) {
                var e = 0L
                var i = p
                while (i < p + block) { e += Math.abs(((pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()); i += 2 }
                if (e < best) { best = e; cut = p + block / 2 - (p + block / 2) % 2 }
                p -= block
            }
            out.add(pcm.copyOfRange(start, cut)); start = cut
        }
        out.add(pcm.copyOfRange(start, pcm.size))
        return out
    }

    fun pcmToShorts(b: ByteArray): ShortArray = ShortArray(b.size / 2) { i -> ((b[2 * i].toInt() and 0xFF) or (b[2 * i + 1].toInt() shl 8)).toShort() }
    fun shortsToPcm(s: ShortArray): ByteArray {
        val out = ByteArray(s.size * 2)
        for (i in s.indices) { out[2 * i] = (s[i].toInt() and 0xFF).toByte(); out[2 * i + 1] = (s[i].toInt() shr 8 and 0xFF).toByte() }
        return out
    }

    // ---------------------------------------------------------------- what the screen says
    enum class SaveState { SYNCED, QUEUED_TEXT, QUEUED_OFFLINE, QUEUED_VOICE, TOO_LONG, EMPTY }

    fun saveMessage(s: SaveState) = when (s) {
        SaveState.SYNCED -> "Saved and synced \u2713"
        SaveState.QUEUED_TEXT -> "Saved, will sync when your Mac is reachable"
        SaveState.QUEUED_OFFLINE -> "Saved, will sync \u2014 offline mode is on"
        SaveState.QUEUED_VOICE -> "Voice saved privately, will turn into text when your Mac is reachable"
        SaveState.TOO_LONG -> "Too long \u2014 split it into two ideas (max ${MAX_CHARS / 1000}k characters)"
        SaveState.EMPTY -> "Nothing to save yet"
    }

    fun pendingLine(c: Counts): String? {
        val n = c.text + c.voice
        if (n == 0 && c.stuck == 0) return null
        val parts = ArrayList<String>()
        if (c.text > 0) parts.add("${c.text} idea${if (c.text == 1) "" else "s"} waiting to sync")
        if (c.voice > 0) parts.add("${c.voice} voice note${if (c.voice == 1) "" else "s"} waiting")
        if (c.stuck > 0) parts.add("${c.stuck} need${if (c.stuck == 1) "s" else ""} attention")
        return parts.joinToString(" \u00B7 ")
    }

    // ---------------------------------------------------------------- queue
    class Item(
        val id: String, val kind: Kind, val source: Source, val created: Long,
        val attempts: Int = 0, val nextAt: Long = 0L, val stuck: Boolean = false,
        val text: String? = null, val pcm: ByteArray? = null,
        /** Read back from the file: true when the Keystore could not seal it (stored behind [PLAIN]). */
        val unsealed: Boolean = false,
    )

    /** [unsealed] overlaps the other counts (an unsealed text idea is also in [text]). */
    data class Counts(val text: Int, val voice: Int, val stuck: Int, val unsealed: Int = 0)

    /** Plain files (app-private on the phone, a map in tests). */
    interface Storage {
        fun names(): List<String>
        fun read(name: String): ByteArray?
        fun write(name: String, bytes: ByteArray)
        fun delete(name: String)
    }

    /** Seals bytes at rest (Android Keystore AES-GCM on the phone). [open] returns null when it cannot be read. */
    interface Crypto {
        /** null = the Keystore refused. The queue then keeps the item anyway (never lose an idea) behind [PLAIN] and flags it "unsealed". */
        fun seal(plain: ByteArray): ByteArray?
        fun open(sealed: ByteArray): ByteArray?
    }

    /** Leading byte of a file the Keystore could not seal. Real sealed files never start with it (Keystore uses 1). */
    const val PLAIN: Byte = 0

    fun unsealedWarning(c: Counts): String? = if (c.unsealed <= 0) null
        else "\u26A0 ${c.unsealed} idea${if (c.unsealed == 1) "" else "s"} saved on the phone without encryption (secure storage unavailable)"

    fun unsealedPrivacyLine(n: Int) = "Ideas saved without encryption: $n (count only; the phone's secure storage was unavailable)"

    sealed class Send {
        object Ok : Send()
        object Retry : Send()          // Mac unreachable / timeout / 5xx
        object Offline : Send()        // kill switch: nothing leaves the phone, nothing is counted as a failed try
        object BadToken : Send()       // 401/403 or endpoint not set: retrying will not help until Amit fixes settings
        object Rejected : Send()       // 400/413: the Mac will never accept this text
    }

    sealed class Tr {
        data class Text(val text: String) : Tr()
        object Retry : Tr()
        object Offline : Tr()
        object BadToken : Tr()
        object Rejected : Tr()
    }

    fun interface Sender { fun send(id: String, text: String, source: String): Send }
    fun interface Transcriber { fun transcribe(pcm: ByteArray): Tr }

    enum class Stop { NONE, UNREACHABLE, OFFLINE, BAD_TOKEN }

    data class Drain(val sent: Int, val converted: Int, val left: Int, val stuck: Int, val stop: Stop, val nextDelayMs: Long?)

    class Queue(private val st: Storage, private val crypto: Crypto) {
        private val lock = Any()

        private fun qName(id: String) = "$id.q"
        private fun pName(id: String) = "$id.pcm"

        private fun encode(i: Item): ByteArray {
            val o = buildJsonObject {
                put("v", 1); put("kind", i.kind.name); put("source", i.source.name); put("created", i.created)
                put("attempts", i.attempts); put("nextAt", i.nextAt); put("stuck", i.stuck)
                if (i.text != null) put("text", i.text)
            }
            return seal(o.toString().toByteArray(Charsets.UTF_8))
        }

        /** Keystore seal, or (never losing the idea) the bytes behind the visible [PLAIN] marker. The marker is what [Item.unsealed] reads. */
        private fun seal(plain: ByteArray): ByteArray = crypto.seal(plain) ?: (byteArrayOf(PLAIN) + plain)
        private fun open(b: ByteArray): ByteArray? = if (b.isNotEmpty() && b[0] == PLAIN) b.copyOfRange(1, b.size) else crypto.open(b)

        private fun decode(id: String, bytes: ByteArray): Item? = try {
            val plain = open(bytes) ?: return null
            val o = Json.parseToJsonElement(String(plain, Charsets.UTF_8)) as JsonObject
            val kind = Kind.valueOf((o["kind"] as JsonPrimitive).content)
            val pcmBytes = if (kind == Kind.VOICE) st.read(pName(id)) else null
            val pcm = pcmBytes?.let { open(it) }
            val unsealed = bytes[0] == PLAIN || (pcmBytes != null && pcmBytes.isNotEmpty() && pcmBytes[0] == PLAIN)
            Item(id, kind, Source.valueOf((o["source"] as JsonPrimitive).content), (o["created"] as JsonPrimitive).long,
                (o["attempts"] as JsonPrimitive).long.toInt(), (o["nextAt"] as JsonPrimitive).long, (o["stuck"] as JsonPrimitive).boolean,
                (o["text"] as? JsonPrimitive)?.contentOrNull, pcm, unsealed)
        } catch (_: Exception) { null }

        private fun persist(i: Item) {
            if (i.pcm != null) st.write(pName(i.id), seal(i.pcm))
            st.write(qName(i.id), encode(i))
        }

        /** Durable BEFORE returning (the caller then tries to send). Null when the text is not acceptable. */
        fun addText(text: String, source: Source, now: Long, id: String = newId()): Item? {
            if (check(text) != Check.OK) return null
            return synchronized(lock) { Item(id, Kind.TEXT, source, now, text = text).also { persist(it) } }
        }

        fun addVoice(pcm: ByteArray, now: Long, id: String = newId()): Item? {
            if (pcm.isEmpty() || pcm.size > MAX_PCM_BYTES) return null
            return synchronized(lock) { Item(id, Kind.VOICE, Source.VOICE, now, pcm = pcm).also { persist(it) } }
        }

        /** Oldest first. Files that cannot be read are skipped, never deleted. */
        fun items(): List<Item> = synchronized(lock) {
            st.names().filter { it.endsWith(".q") }.mapNotNull { n -> val id = n.removeSuffix(".q"); st.read(n)?.let { decode(id, it) } }.sortedBy { it.created }
        }

        fun counts(): Counts = items().let { l -> Counts(l.count { it.kind == Kind.TEXT && !it.stuck }, l.count { it.kind == Kind.VOICE && !it.stuck }, l.count { it.stuck }, l.count { it.unsealed }) }

        fun get(id: String): Item? = synchronized(lock) { st.read(qName(id))?.let { decode(id, it) } }

        private fun remove(id: String) { synchronized(lock) { st.delete(pName(id)); st.delete(qName(id)) } }

        /** Clears a "needs attention" mark so the next sync tries again (user tapped Retry). */
        fun retryStuck() { synchronized(lock) { items().filter { it.stuck }.forEach { persist(Item(it.id, it.kind, it.source, it.created, 0, 0, false, it.text, it.pcm)) } } }

        /**
         * Sends everything that is due (or everything when [force]), oldest first. Voice items are turned into text first;
         * the audio file is deleted as soon as text exists (or the recording was empty). Stops at the first network failure
         * so a missing Mac is not hammered. Never throws for a bad item.
         */
        fun drain(now: () -> Long, sender: Sender, transcriber: Transcriber, force: Boolean = false): Drain {
            var sent = 0; var converted = 0; var stop = Stop.NONE
            val skip = HashSet<String>()
            while (stop == Stop.NONE) {
                val due = items().firstOrNull { !it.stuck && it.id !in skip && (force || it.nextAt <= now()) } ?: break
                skip.add(due.id)
                var item = due
                if (item.kind == Kind.VOICE) {
                    val pcm = item.pcm
                    if (pcm == null) { persist(mark(item, now(), stuck = true)); continue }
                    when (val r = transcriber.transcribe(pcm)) {
                        is Tr.Text -> {
                            val t = romanOnly(r.text)
                            if (t == null) { remove(item.id); continue }          // silence / not roman: nothing to keep, audio gone
                            val textItem = Item(item.id, Kind.TEXT, Source.VOICE, item.created, 0, 0, false, t.take(MAX_CHARS))
                            synchronized(lock) { persist(textItem); st.delete(pName(item.id)) } // text is durable BEFORE the audio goes
                            item = textItem; converted++
                        }
                        Tr.Offline -> { stop = Stop.OFFLINE; continue }
                        Tr.BadToken -> { stop = Stop.BAD_TOKEN; continue }
                        Tr.Retry -> { persist(mark(item, now())); stop = Stop.UNREACHABLE; continue }
                        Tr.Rejected -> { persist(mark(item, now(), stuck = true)); continue }
                    }
                }
                when (sender.send(item.id, item.text.orEmpty(), item.source.wire)) {
                    Send.Ok -> { remove(item.id); sent++ }
                    Send.Retry -> { persist(mark(item, now())); stop = Stop.UNREACHABLE }
                    Send.Offline -> stop = Stop.OFFLINE
                    Send.BadToken -> stop = Stop.BAD_TOKEN
                    Send.Rejected -> persist(mark(item, now(), stuck = true))
                }
            }
            val left = items()
            val waiting = left.filter { !it.stuck }
            val next = if (waiting.isEmpty()) null else waiting.minOf { (it.nextAt - now()).coerceAtLeast(0L) }
            return Drain(sent, converted, waiting.size, left.count { it.stuck }, stop, next)
        }

        private fun mark(i: Item, now: Long, stuck: Boolean = false): Item {
            val n = i.attempts + 1
            return Item(i.id, i.kind, i.source, i.created, n, now + backoffMs(n), stuck, i.text, i.pcm)
        }
    }
}
