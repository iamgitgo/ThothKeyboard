// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class BridgeMemStorage : ThothIdea.Storage {
    val files = LinkedHashMap<String, ByteArray>()
    override fun names() = files.keys.toList()
    override fun read(name: String) = files[name]
    override fun write(name: String, bytes: ByteArray) { files[name] = bytes }
    override fun delete(name: String) { files.remove(name) }
}

private object BridgeFakeCrypto : ThothIdea.Crypto {
    override fun seal(plain: ByteArray) = byteArrayOf(9) + ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }
    override fun open(sealed: ByteArray) = if (sealed.isNotEmpty() && sealed[0] == 9.toByte()) ByteArray(sealed.size - 1) { (sealed[it + 1].toInt() xor 0x5A).toByte() } else null
}

/** Diary D7: the ARK strip bridge (pure part): Mac answer parsing, source choice, local fallback, request checks, tick queue items. */
class ThothDiaryBridgeTest {
    private val mac = """{"ok":true,"day":"2026-12-03","minute":420,"chips":[
        {"name":"Warm water","kind":"drink","reason":"start slot","score":0.5,"qty":3,"unit":"glasses"},
        {"name":"Levothyroxine 100","kind":"med","reason":"start slot","score":0.5},
        {"name":"Mood","kind":"mood"},{"name":"","kind":"food"}]}"""

    @Test fun parsesTheMacAnswerAndDropsBadChips() {
        val c = ThothDiaryBridge.parseChips(mac)!!
        assertEquals(listOf("Warm water", "Levothyroxine 100"), c.map { it.name })
        assertEquals(3.0, c[0].qty); assertEquals("glasses", c[0].unit)
        assertNull(c[1].qty); assertNull(c[1].unit)
    }

    @Test fun garbageIsNotAnAnswer() {
        assertNull(ThothDiaryBridge.parseChips("not json"))
        assertNull(ThothDiaryBridge.parseChips("""{"ok":false,"chips":[]}"""))
        assertNull(ThothDiaryBridge.parseChips("""{"ok":true}"""))
    }

    private val chipA = ThothDiaryBridge.Chip("Tea", "drink")
    private val chipB = ThothDiaryBridge.Chip("Dal rice", "food")

    @Test fun sourceOrderMacThenFreshCacheThenLocalThenNone() {
        val now = 10_000_000L
        val cached = ThothDiaryBridge.Cached("2026-12-03", now - 60_000, listOf(chipA))
        assertEquals(ThothDiaryBridge.State.MAC to listOf(chipB), ThothDiaryBridge.choose(listOf(chipB), cached, listOf(chipA), now, "2026-12-03"))
        assertEquals(ThothDiaryBridge.State.CACHE to listOf(chipA), ThothDiaryBridge.choose(null, cached, listOf(chipB), now, "2026-12-03"))
        // an old cache, or one from yesterday, is not shown as if it were right now
        val old = cached.copy(atMs = now - ThothDiaryBridge.CACHE_MAX_AGE_MS - 1)
        assertEquals(ThothDiaryBridge.State.LOCAL to listOf(chipB), ThothDiaryBridge.choose(null, old, listOf(chipB), now, "2026-12-03"))
        assertEquals(ThothDiaryBridge.State.LOCAL to listOf(chipB), ThothDiaryBridge.choose(null, cached.copy(day = "2026-12-02"), listOf(chipB), now, "2026-12-03"))
        assertEquals(ThothDiaryBridge.State.NONE to emptyList(), ThothDiaryBridge.choose(null, null, emptyList(), now, "2026-12-03"))
        // an answer cached from another endpoint (settings changed) is never shown as "last known"
        assertEquals(ThothDiaryBridge.State.LOCAL to listOf(chipB), ThothDiaryBridge.choose(null, cached.copy(origin = "http://other:1"), listOf(chipB), now, "2026-12-03"))
        // offline with a tap still waiting: the local ranking wins over the (older) cached Mac answer, so the logged chip is gone
        assertEquals(ThothDiaryBridge.State.LOCAL to listOf(chipB), ThothDiaryBridge.choose(null, cached, listOf(chipB), now, "2026-12-03", waiting = 1))
        assertEquals(ThothDiaryBridge.State.CACHE to listOf(chipA), ThothDiaryBridge.choose(null, cached, emptyList(), now, "2026-12-03", waiting = 1))
        // a Mac answer with no open chips is still the Mac's answer (everything done today)
        assertEquals(ThothDiaryBridge.State.MAC to emptyList(), ThothDiaryBridge.choose(emptyList(), cached, listOf(chipB), now, "2026-12-03"))
    }

    @Test fun cacheRoundTrip() {
        val c = ThothDiaryBridge.Cached("2026-12-03", 123L, listOf(ThothDiaryBridge.Chip("Warm water", "drink", 3.0, "glasses"), chipA), "http://100.1.2.3:8651")
        assertEquals(c, ThothDiaryBridge.decodeCache(ThothDiaryBridge.encodeCache(c)))
        assertNull(ThothDiaryBridge.decodeCache("junk"))
    }

    @Test fun localChipsComeFromTheSameRankingAndSkipDoneToday() {
        val items = listOf(
            ThothDiaryRank.Item("Warm water", "drink", "Start", "glasses"), ThothDiaryRank.Item("Levothyroxine 100", "med", "Start"),
            ThothDiaryRank.Item("Dal rice", "food", "Day"), ThothDiaryRank.Item("Tea", "drink", "Always"))
        val hist = listOf(ThothDiaryRank.Log("2026-12-03", 410, "Levothyroxine 100"), ThothDiaryRank.Log("2026-12-02", 400, "Warm water", 3.0))
        val ranked = ThothDiaryRank.rank(items, hist, ThothDiaryRank.Now("2026-12-03", 420))
        val chips = ThothDiaryBridge.fromRank(ranked, items, hist, 3)
        assertEquals(3, chips.size)
        assertFalse(chips.any { it.name == "Levothyroxine 100" }, "done today is not offered again")
        assertEquals("Warm water", chips[0].name)
        assertEquals(3.0, chips[0].qty); assertEquals("glasses", chips[0].unit)
    }

    @Test fun logChecks() {
        assertNull(ThothDiaryBridge.checkLog("Tea", "drink", null))
        assertNull(ThothDiaryBridge.checkLog("Warm water", "drink", 3.0))
        assertEquals("empty name", ThothDiaryBridge.checkLog("  ", "drink", null))
        assertEquals("unknown kind", ThothDiaryBridge.checkLog("x", "mood", null))
        assertEquals("unknown kind", ThothDiaryBridge.checkLog("x", null, null))
        assertEquals("bad quantity", ThothDiaryBridge.checkLog("x", "food", -1.0))
        assertEquals("bad quantity", ThothDiaryBridge.checkLog("x", "food", Double.NaN))
    }

    @Test fun tickChecks() {
        assertNull(ThothDiaryBridge.checkTick("morning-meds", "Water", "2026-12-03", "07:42", 2))
        assertNull(ThothDiaryBridge.checkTick("morning-meds", "Water", "2026-12-03", "00:00", null))
        assertEquals("bad card", ThothDiaryBridge.checkTick("../x", "Water", "2026-12-03", "07:42", null))
        assertEquals("bad card", ThothDiaryBridge.checkTick(".hid", "Water", "2026-12-03", "07:42", null))
        assertEquals("bad card", ThothDiaryBridge.checkTick(null, "Water", "2026-12-03", "07:42", null))
        assertEquals("empty text", ThothDiaryBridge.checkTick("c", " ", "2026-12-03", "07:42", null))
        assertEquals("bad day", ThothDiaryBridge.checkTick("c", "w", "12/03", "07:42", null))
        assertEquals("bad time", ThothDiaryBridge.checkTick("c", "w", "2026-12-03", "7:42", null))
        assertEquals("bad time", ThothDiaryBridge.checkTick("c", "w", "2026-12-03", "24:00", null))
        assertEquals("bad points", ThothDiaryBridge.checkTick("c", "w", "2026-12-03", "07:42", -1))
    }

    @Test fun tickQueueItemIsSealedDurableAndRoundTrips() {
        val st = BridgeMemStorage(); val q = ThothDiaryQueue.Queue(st, BridgeFakeCrypto)
        val it = q.addTick("ark-aaaaaaaa-01", "2026-12-03", "07:42", "morning-meds", "Secret sub-task", true, 2, 1_000L)
        assertNotNull(it)
        assertEquals(1, st.files.size)
        assertFalse(String(st.files.values.first(), Charsets.ISO_8859_1).contains("Secret"), "no plain text on disk")
        val back = q.items().single()
        assertEquals(ThothDiaryQueue.Kind.TICK, back.kind)
        assertEquals("on", back.ekind); assertEquals(2.0, back.qty)
        assertEquals("morning-meds" to "Secret sub-task", ThothDiaryBridge.splitTick(back.text))
        assertEquals(1, q.counts().waiting)
        assertTrue(q.pendingEntries().isEmpty(), "a tick is not a chip entry: it never feeds the ranking")
    }

    @Test fun badTickIsNotQueued() {
        val st = BridgeMemStorage(); val q = ThothDiaryQueue.Queue(st, BridgeFakeCrypto)
        assertNull(q.addTick("ark-aaaaaaaa-02", "2026-12-03", "07:42", "a/b", "w", true, null, 1L))
        assertNull(q.addTick("ark-aaaaaaaa-02", "bad", "07:42", "card", "w", true, null, 1L))
        assertEquals(0, st.files.size)
    }

    @Test fun tickDrainsLikeAnythingElseAndKeepsIdOnRetry() {
        val st = BridgeMemStorage(); val q = ThothDiaryQueue.Queue(st, BridgeFakeCrypto)
        q.addTick("ark-aaaaaaaa-03", "2026-12-03", "07:42", "morning-meds", "Water", false, null, 1_000L)
        var seen: ThothDiaryQueue.Item? = null
        val r1 = q.drain({ 2_000L }, { seen = it; ThothDiaryQueue.Send.Retry }, { _, _ -> }, true)
        assertEquals(ThothIdea.Stop.UNREACHABLE, r1.stop); assertEquals(1, r1.left)
        assertEquals("ark-aaaaaaaa-03", seen!!.id)
        val r2 = q.drain({ 2_000L }, { ThothDiaryQueue.Send.Ok(null) }, { _, _ -> }, true)
        assertEquals(1, r2.sent); assertEquals(0, r2.left)
    }
}
