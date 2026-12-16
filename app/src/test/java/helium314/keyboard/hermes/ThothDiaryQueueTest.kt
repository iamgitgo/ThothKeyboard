// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class DiaryMemStorage : ThothIdea.Storage {
    val files = LinkedHashMap<String, ByteArray>()
    override fun names() = files.keys.toList()
    override fun read(name: String) = files[name]
    override fun write(name: String, bytes: ByteArray) { files[name] = bytes }
    override fun delete(name: String) { files.remove(name) }
}

/** Not real crypto: XOR + marker; enough to prove nothing plain reaches the Storage. */
private object DiaryFakeCrypto : ThothIdea.Crypto {
    override fun seal(plain: ByteArray) = byteArrayOf(9) + ByteArray(plain.size) { (plain[it].toInt() xor 0x5A).toByte() }
    override fun open(sealed: ByteArray) = if (sealed.isNotEmpty() && sealed[0] == 9.toByte()) ByteArray(sealed.size - 1) { (sealed[it + 1].toInt() xor 0x5A).toByte() } else null
}

private object DiaryBrokenCrypto : ThothIdea.Crypto {
    override fun seal(plain: ByteArray): ByteArray? = null
    override fun open(sealed: ByteArray): ByteArray? = null
}

/** Diary D3: offline sealed queue (add / send / retry / idempotent id / undo before and after sync), phone cache, pin-hide overrides. */
class ThothDiaryQueueTest {
    private var now = 1_000_000L
    private val st = DiaryMemStorage()
    private val q = ThothDiaryQueue.Queue(st, DiaryFakeCrypto)

    private fun e(i: Int, text: String = "Levothyroxine 100", kind: String = "med", qty: Double? = null) =
        ThothDiaryLogic.Entry("kb-aaaaaaaa-%02d".format(i), "2026-12-03", "07:05", kind, text, qty)

    private fun drain(send: (ThothDiaryQueue.Item) -> ThothDiaryQueue.Send, synced: MutableList<Pair<String, Int?>> = ArrayList(), force: Boolean = false) =
        q.drain({ now }, { send(it) }, { item, line -> synced.add(item.id to line) }, force)

    @Test fun addIsDurableAndSealedBeforeAnythingIsSent() {
        val it = q.addEntry(e(1, "Secret sauce", "note"), now)
        assertNotNull(it)
        assertEquals(1, st.files.size)
        val raw = st.files.values.first()
        assertEquals(9.toByte(), raw[0])
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("sauce"), "no plain text on disk")
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("2026-12-03"))
        assertEquals(1, q.counts().waiting)
    }

    @Test fun invalidEntriesAreRefused() {
        assertNull(q.addEntry(e(1, "   "), now))
        assertNull(q.addEntry(ThothDiaryLogic.Entry("kb-aaaaaaaa-01", "2026-12-03", "07:05", "weird", "x"), now))
        assertNull(q.addEntry(ThothDiaryLogic.Entry("kb-aaaaaaaa-01", "2026-12-03", "07:05", "med", "x", src = "hacker"), now))
        assertNull(q.addDel("2026-12-03", "07:06", 0, now))
        assertEquals(0, st.files.size)
    }

    @Test fun textIsCleanedBeforeItIsStored() {
        q.addEntry(e(1, "a | b\nc", "note"), now)
        assertEquals("a / b c", q.items().single().text)
    }

    @Test fun drainSendsOldestFirstAndRemovesWhatTheMacTook() {
        now = 10; q.addEntry(e(1, "A", "note"), now); now = 20; q.addEntry(e(2, "B", "note"), now)
        val order = ArrayList<String>(); val synced = ArrayList<Pair<String, Int?>>()
        now = 1000
        val r = drain({ order.add(it.text); ThothDiaryQueue.Send.Ok(order.size) }, synced)
        assertEquals(listOf("A", "B"), order)
        assertEquals(2, r.sent); assertEquals(0, r.left); assertEquals(0, st.files.size)
        assertEquals(listOf<Pair<String, Int?>>("kb-aaaaaaaa-01" to 1, "kb-aaaaaaaa-02" to 2), synced.toList(), "the line number comes back for a later Undo")
    }

    @Test fun macUnreachableKeepsItemsAndBacksOff() {
        q.addEntry(e(1), now); q.addEntry(e(2, "Tea", "drink"), now + 1)
        var calls = 0
        val r = drain({ calls++; ThothDiaryQueue.Send.Retry })
        assertEquals(1, calls, "stops at the first failure: the Mac is not hammered")
        assertEquals(ThothIdea.Stop.UNREACHABLE, r.stop); assertEquals(2, r.left)
        assertEquals(0L, r.nextDelayMs, "the second item is still due, so the next pass may start at once")
        assertEquals(ThothIdea.backoffMs(1), q.items().first { it.attempts == 1 }.nextAt - now)
        calls = 0
        drain({ calls++; ThothDiaryQueue.Send.Ok(1) })
        assertEquals(1, calls, "the failed one waits for its back-off; the other one is due")
        now += ThothIdea.backoffMs(1) + 1
        drain({ calls++; ThothDiaryQueue.Send.Ok(1) })
        assertEquals(0, q.items().size)
    }

    @Test fun killSwitchSendsNothingAndKeepsEverything() {
        q.addEntry(e(1), now)
        var calls = 0
        val r = drain({ calls++; ThothDiaryQueue.Send.Offline })
        assertEquals(ThothIdea.Stop.OFFLINE, r.stop); assertEquals(1, q.items().size)
        assertEquals(0, q.items().single().attempts, "offline is not a failed try")
    }

    @Test fun badTokenStopsWithoutBurningAttempts() {
        q.addEntry(e(1), now)
        val r = drain({ ThothDiaryQueue.Send.BadToken })
        assertEquals(ThothIdea.Stop.BAD_TOKEN, r.stop); assertEquals(0, q.items().single().attempts)
    }

    @Test fun rejectedItemGetsStuckAndRetryClearsIt() {
        q.addEntry(e(1), now)
        val r = drain({ ThothDiaryQueue.Send.Rejected })
        assertEquals(1, r.stuck); assertEquals(0, r.left)
        assertEquals(ThothDiaryQueue.Counts(0, 1, 0), q.counts())
        assertEquals("1 needs attention", ThothDiaryQueue.pendingLine(q.counts()))
        q.retryStuck()
        assertEquals(ThothDiaryQueue.Counts(1, 0, 0), q.counts())
        assertEquals("1 diary entry waiting to sync", ThothDiaryQueue.pendingLine(q.counts()))
    }

    @Test fun theIdStaysTheSameOnEveryRetryAndMatchesTheMacRule() {
        q.addEntry(e(7), now)
        val seen = ArrayList<String>()
        drain({ seen.add(it.id); ThothDiaryQueue.Send.Retry })
        now += 10_000_000
        drain({ seen.add(it.id); ThothDiaryQueue.Send.Retry })
        assertEquals(listOf("kb-aaaaaaaa-07", "kb-aaaaaaaa-07"), seen)
        assertTrue(Regex("^[A-Za-z0-9_-]{8,64}$").matches(seen[0]))
        assertTrue(Regex("^[A-Za-z0-9_-]{8,64}$").matches(q.addDel("2026-12-03", "07:06", 3, now)!!.id), "del ids follow the same rule")
    }

    @Test fun undoBeforeSyncJustDropsIt_undoAfterSyncQueuesAnAppendOnlyDel() {
        q.addEntry(e(1), now)
        assertTrue(q.cancel("kb-aaaaaaaa-01"), "still queued: nothing ever left the phone")
        assertEquals(0, q.items().size)
        assertFalse(q.cancel("kb-aaaaaaaa-01"), "already synced or gone: caller must queue a del")
        val d = q.addDel("2026-12-03", "07:06", 4, now)!!
        assertEquals(ThothDiaryQueue.Kind.DEL, q.get(d.id)!!.kind)
        var sent: ThothDiaryQueue.Item? = null
        drain({ sent = it; ThothDiaryQueue.Send.Ok(null) })
        assertEquals(4, sent!!.line); assertEquals("07:06", sent!!.time); assertEquals(0, q.items().size)
    }

    @Test fun keystoreRefusalKeepsTheEntryBehindAVisibleMarker() {
        val q2 = ThothDiaryQueue.Queue(st, DiaryBrokenCrypto)
        q2.addEntry(e(1, "Tea", "drink"), now)
        assertEquals(ThothIdea.PLAIN, st.files.values.first()[0])
        val c = q2.counts()
        assertEquals(1, c.unsealed)
        assertTrue(ThothDiaryQueue.unsealedWarning(c)!!.contains("without encryption"))
        assertEquals("Tea", q2.items().single().text, "never lost")
    }

    @Test fun anUnreadableFileIsSkippedNeverDeleted() {
        q.addEntry(e(1), now)
        st.files["junk.dq"] = byteArrayOf(1, 2, 3)
        assertEquals(1, q.items().size)
        assertTrue(st.files.containsKey("junk.dq"))
    }

    @Test fun pendingEntriesCountForTheTickBeforeTheyAreSynced() {
        q.addEntry(e(1), now); q.addDel("2026-12-03", "07:06", 2, now)
        assertEquals(1, q.pendingEntries().size)
    }

    // ---------------------------------------------------------------- phone cache
    private val its = listOf(ThothDiaryRank.Item("Warm water", "drink", "Start", "glasses"), ThothDiaryRank.Item("Levothyroxine 100", "med", "Start", null, listOf("thyroid")))

    @Test fun cacheRoundTripIsSealed() {
        val d = ThothDiaryCache.Data(its, listOf("Morning start" to listOf("Warm water x3", "Levothyroxine 100")),
            listOf(ThothDiaryRank.Log("2026-12-02", 425, "Levothyroxine 100", null), ThothDiaryRank.Log("2026-12-02", 410, "Warm water", 3.0)),
            listOf(ThothDiaryCache.Mine("id-aaaaaaaa", "2026-12-03", 425, "med", "Levothyroxine 100", null, 4, 99L)),
            ThothDiaryRank.Overrides(listOf("Tea"), listOf("Giloy"), listOf("Oatmeal")), "2026-12-03")
        ThothDiaryCache.save(st, DiaryFakeCrypto, d)
        assertFalse(String(st.files["cache.dc"]!!, Charsets.ISO_8859_1).contains("Levothyroxine"))
        assertEquals(d, ThothDiaryCache.load(st, DiaryFakeCrypto))
    }

    @Test fun missingOrUnreadableCacheIsJustEmpty() {
        assertEquals(ThothDiaryCache.Data(), ThothDiaryCache.load(st, DiaryFakeCrypto))
        st.files["cache.dc"] = byteArrayOf(1, 2, 3)
        assertEquals(ThothDiaryCache.Data(), ThothDiaryCache.load(st, DiaryFakeCrypto))
        assertTrue(st.files.containsKey("cache.dc"), "not deleted")
    }

    @Test fun historyMergesPulledOwnSentAndQueued_withoutMoodOrBelly() {
        val d = ThothDiaryCache.Data(its, log = listOf(ThothDiaryRank.Log("2026-12-02", 425, "Levothyroxine 100")),
            mine = listOf(ThothDiaryCache.Mine("a-aaaaaaaa", "2026-12-03", 410, "drink", "Warm water", 3.0, 2, 1L),
                ThothDiaryCache.Mine("b-aaaaaaaa", "2026-12-03", 411, "mood", "\uD83D\uDE0A", null, 3, 1L)))
        q.addEntry(e(1, "Tea", "drink"), now); q.addEntry(e(2, "belly:calm", "body"), now)
        val h = ThothDiaryCache.history(d, q.items())
        assertEquals(listOf("Levothyroxine 100", "Warm water", "Tea"), h.map { it.item })
    }

    @Test fun categoryKindsAreToleratedAndNeverCountForTheRanking() {
        // Mauj Diary AMENDMENT 6: kinds written by the page's category buttons. Not chips; a queue / cache line that carries one is kept, not dropped.
        val kinds = listOf("mind", "emotion", "symptom", "sleep", "move", "sadhana", "arth", "kaam")
        val d = ThothDiaryCache.Data(its, log = listOf(ThothDiaryRank.Log("2026-12-02", 425, "Levothyroxine 100")),
            mine = kinds.mapIndexed { i, k -> ThothDiaryCache.Mine("c$i-aaaaaaaa", "2026-12-03", 400 + i, k, "x$i", null, i + 1, 1L) })
        kinds.forEachIndexed { i, k -> assertNotNull(q.addEntry(e(10 + i, "x$i", k), now), "$k is a known kind") }
        val h = ThothDiaryCache.history(d, q.items())
        assertEquals(listOf("Levothyroxine 100"), h.map { it.item }, "only chip kinds reach the ranking")
    }

    @Test fun pullReplacesTheCopyButKeepsFreshOwnEntriesForUndo() {
        var d = ThothDiaryCache.Data(its, mine = listOf(ThothDiaryCache.Mine("old-aaaaaaaa", "2026-12-03", 1, "med", "x", null, 1, 100L), ThothDiaryCache.Mine("new-aaaaaaaa", "2026-12-03", 2, "med", "y", null, 2, 990_000L)))
        d = ThothDiaryCache.withPull(d, emptyList(), emptyList(), listOf(ThothDiaryRank.Log("2026-12-01", 1, "Z")), "2026-12-03", now = 1_000_000L)
        assertEquals(listOf("new-aaaaaaaa"), d.mine.map { it.id })
        assertEquals(1, d.log.size); assertEquals("2026-12-03", d.pulledDay)
    }

    @Test fun overridesPinHideAlwaysAreExclusiveWhereTheyMustBe() {
        var o = ThothDiaryCache.togglePin(ThothDiaryRank.Overrides(hide = listOf("Tea")), "Tea")
        assertEquals(listOf("Tea"), o.pin); assertEquals(emptyList(), o.hide, "pinning un-hides")
        o = ThothDiaryCache.hide(o, "Tea")
        assertEquals(emptyList(), o.pin); assertEquals(listOf("Tea"), o.hide)
        o = ThothDiaryCache.toggleAlways(o, "Tea")
        assertEquals(listOf("Tea"), o.always); assertEquals(emptyList(), o.hide)
        assertEquals(emptyList(), ThothDiaryCache.toggleAlways(o, "Tea").always)
        assertEquals(ThothDiaryRank.Overrides(), ThothDiaryCache.resetOverrides())
    }

    @Test fun withMineKeepsThreeWeeksAndReplacesSameId() {
        var d = ThothDiaryCache.Data()
        d = ThothDiaryCache.withMine(d, ThothDiaryCache.Mine("a-aaaaaaaa", "2026-11-01", 1, "med", "old", null, 1, 1L))
        d = ThothDiaryCache.withMine(d, ThothDiaryCache.Mine("b-aaaaaaaa", "2026-12-03", 1, "med", "new", null, 2, 2L))
        d = ThothDiaryCache.withMine(d, ThothDiaryCache.Mine("b-aaaaaaaa", "2026-12-03", 1, "med", "new", null, 5, 3L))
        assertEquals(listOf("b-aaaaaaaa"), d.mine.map { it.id }); assertEquals(5, d.mine.single().line)
        assertEquals(7, ThothDiaryCache.withLine(d, "b-aaaaaaaa", 7).mine.single().line)
        assertEquals(0, ThothDiaryCache.withoutMine(d, "b-aaaaaaaa").mine.size)
    }
}
