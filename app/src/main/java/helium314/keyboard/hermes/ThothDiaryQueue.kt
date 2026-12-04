// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Diary D3: the offline sealed queue (same pattern as the idea-capture queue, same Storage / Crypto seams, so the Android
 * Keystore seal and the in-memory test storage are reused). Pure: no Android classes (ThothDiaryQueueTest).
 *
 * Every tap is written to the queue FIRST (one sealed file per item, durable before anything is shown), then sent to
 * `POST /v1/diary` when the Mac is reachable. Two kinds of item:
 *  - ENTRY: a line to append (carries its own client id, so a retry can never make a second line on the Mac).
 *  - DEL: an Undo of an entry that was already synced: appends a `del` correction line (append-only, nothing is ever deleted).
 * An Undo of an entry that is still queued simply drops it (nothing ever left the phone).
 * If the Keystore refuses, the item is STILL kept (never lost) behind the visible [ThothIdea.PLAIN] marker and counted as unsealed.
 */
object ThothDiaryQueue {
    /** TICK (D7): an exact tick event from ARK; [Item.text] = card + unit separator + sub-task ([ThothDiaryBridge.tickText]), [Item.ekind] = on|off, [Item.qty] = points. */
    enum class Kind { ENTRY, DEL, TICK }

    class Item(
        val id: String, val kind: Kind, val day: String, val time: String,
        val ekind: String = "", val text: String = "", val qty: Double? = null, val src: String = "kb", val line: Int = 0,
        val created: Long = 0L, val attempts: Int = 0, val nextAt: Long = 0L, val stuck: Boolean = false, val unsealed: Boolean = false,
    )

    data class Counts(val waiting: Int, val stuck: Int, val unsealed: Int)

    sealed class Send {
        data class Ok(val line: Int?) : Send()     // appended (or already there): the line number for a later Undo
        object Retry : Send()                      // Mac unreachable / 5xx
        object Offline : Send()                    // kill switch: nothing leaves the phone
        object BadToken : Send()                   // endpoint / token not set or wrong
        object Rejected : Send()                   // 400/413: the Mac will never take this item
    }

    fun interface Sender { fun send(item: Item): Send }

    data class Drain(val sent: Int, val left: Int, val stuck: Int, val stop: ThothIdea.Stop, val nextDelayMs: Long?)

    /** Called for each item the Mac accepted, so the phone's own log copy learns the line number (needed for an Undo after sync). */
    fun interface Synced { fun synced(item: Item, line: Int?) }

    fun pendingLine(c: Counts): String? {
        if (c.waiting == 0 && c.stuck == 0) return null
        val parts = ArrayList<String>()
        if (c.waiting > 0) parts.add("${c.waiting} diary ${if (c.waiting == 1) "entry" else "entries"} waiting to sync")
        if (c.stuck > 0) parts.add("${c.stuck} need${if (c.stuck == 1) "s" else ""} attention")
        return parts.joinToString(" \u00B7 ")
    }

    fun unsealedWarning(c: Counts): String? = if (c.unsealed <= 0) null
        else "\u26A0 ${c.unsealed} diary entr${if (c.unsealed == 1) "y" else "ies"} saved on the phone without encryption (secure storage unavailable)"

    class Queue(private val st: ThothIdea.Storage, private val crypto: ThothIdea.Crypto) {
        private val lock = Any()

        private fun name(id: String) = "$id.dq"

        private fun encode(i: Item): ByteArray {
            val o = buildJsonObject {
                put("v", 1); put("kind", i.kind.name); put("day", i.day); put("time", i.time); put("ekind", i.ekind); put("text", i.text)
                if (i.qty != null) put("qty", i.qty)
                put("src", i.src); put("line", i.line); put("created", i.created); put("attempts", i.attempts); put("nextAt", i.nextAt); put("stuck", i.stuck)
            }
            val plain = o.toString().toByteArray(Charsets.UTF_8)
            return crypto.seal(plain) ?: (byteArrayOf(ThothIdea.PLAIN) + plain)
        }

        private fun decode(id: String, bytes: ByteArray): Item? = try {
            val plain = (if (bytes.isNotEmpty() && bytes[0] == ThothIdea.PLAIN) bytes.copyOfRange(1, bytes.size) else crypto.open(bytes)) ?: return null
            val o = Json.parseToJsonElement(String(plain, Charsets.UTF_8)) as JsonObject
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            Item(id, Kind.valueOf(s("kind")), s("day"), s("time"), s("ekind"), s("text"), (o["qty"] as? JsonPrimitive)?.doubleOrNull, s("src").ifEmpty { "kb" },
                (o["line"] as? JsonPrimitive)?.int ?: 0, (o["created"] as JsonPrimitive).long, (o["attempts"] as JsonPrimitive).int,
                (o["nextAt"] as JsonPrimitive).long, (o["stuck"] as JsonPrimitive).boolean, bytes[0] == ThothIdea.PLAIN)
        } catch (_: Exception) { null }

        private fun persist(i: Item) { st.write(name(i.id), encode(i)) }

        /** Durable BEFORE returning. Null when the entry is not acceptable (same checks as the Mac route). */
        fun addEntry(e: ThothDiaryLogic.Entry, now: Long): Item? {
            if (e.kind !in ThothDiaryLogic.KINDS || e.src !in ThothDiaryLogic.SOURCES) return null
            if (ThothDiaryLogic.cleanField(e.text).isEmpty()) return null
            return synchronized(lock) {
                Item(e.id, Kind.ENTRY, e.day, e.time, e.kind, ThothDiaryLogic.cleanField(e.text), e.qty, e.src, 0, now).also { persist(it) }
            }
        }

        fun addDel(day: String, time: String, line: Int, now: Long, id: String = ThothIdea.newId()): Item? {
            if (line < 1) return null
            return synchronized(lock) { Item(id, Kind.DEL, day, time, line = line, created = now).also { persist(it) } }
        }

        /** D7: durable before returning. Null when the tick is not acceptable (same checks as the Mac route). The id is the Mac's idempotency key. */
        fun addTick(id: String, day: String, time: String, card: String, text: String, on: Boolean, pts: Int?, now: Long): Item? {
            if (ThothDiaryBridge.checkTick(card, text, day, time, pts) != null) return null
            return synchronized(lock) {
                Item(id, Kind.TICK, day, time, if (on) "on" else "off", ThothDiaryBridge.tickText(card, text), pts?.toDouble(), "ark", 0, now).also { persist(it) }
            }
        }

        /** Oldest first. Files that cannot be read are skipped, never deleted. */
        fun items(): List<Item> = synchronized(lock) {
            st.names().filter { it.endsWith(".dq") }.mapNotNull { n -> val id = n.removeSuffix(".dq"); st.read(n)?.let { decode(id, it) } }.sortedBy { it.created }
        }

        fun get(id: String): Item? = synchronized(lock) { st.read(name(id))?.let { decode(id, it) } }

        fun counts(): Counts = items().let { l -> Counts(l.count { !it.stuck }, l.count { it.stuck }, l.count { it.unsealed }) }

        /** Undo of a queued ENTRY: true when it was still here (it never left the phone). */
        fun cancel(id: String): Boolean = synchronized(lock) { if (st.read(name(id)) == null) false else { st.delete(name(id)); true } }

        /** Entries of [day] that are still waiting (they count for ranking and the "Done today" tick before they sync). */
        fun pendingEntries(): List<Item> = items().filter { it.kind == Kind.ENTRY }

        /** Clears every "needs attention" mark so the next sync tries again. */
        fun retryStuck() { synchronized(lock) { items().filter { it.stuck }.forEach { persist(Item(it.id, it.kind, it.day, it.time, it.ekind, it.text, it.qty, it.src, it.line, it.created)) } } }

        /** Sends everything that is due (all of it when [force]), oldest first; stops at the first network failure so a missing Mac is not hammered. */
        fun drain(now: () -> Long, sender: Sender, synced: Synced, force: Boolean = false): Drain {
            var sent = 0; var stop = ThothIdea.Stop.NONE
            val skip = HashSet<String>()
            while (stop == ThothIdea.Stop.NONE) {
                val due = items().firstOrNull { !it.stuck && it.id !in skip && (force || it.nextAt <= now()) } ?: break
                skip.add(due.id)
                when (val r = sender.send(due)) {
                    is Send.Ok -> { synchronized(lock) { st.delete(name(due.id)) }; synced.synced(due, r.line); sent++ }
                    Send.Retry -> { persist(mark(due, now())); stop = ThothIdea.Stop.UNREACHABLE }
                    Send.Offline -> stop = ThothIdea.Stop.OFFLINE
                    Send.BadToken -> stop = ThothIdea.Stop.BAD_TOKEN
                    Send.Rejected -> persist(mark(due, now(), stuck = true))
                }
            }
            val left = items()
            val waiting = left.filter { !it.stuck }
            val next = if (waiting.isEmpty()) null else waiting.minOf { (it.nextAt - now()).coerceAtLeast(0L) }
            return Drain(sent, waiting.size, left.count { it.stuck }, stop, next)
        }

        private fun mark(i: Item, now: Long, stuck: Boolean = false): Item {
            val n = i.attempts + 1
            return Item(i.id, i.kind, i.day, i.time, i.ekind, i.text, i.qty, i.src, i.line, i.created, n, now + ThothIdea.backoffMs(n), stuck)
        }
    }
}
