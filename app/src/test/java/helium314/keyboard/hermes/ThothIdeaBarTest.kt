// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.KeyguardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.util.Calendar
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import helium314.keyboard.hermes.ThothIdeaBar as B

/** Idea System Phase 3: the Idea Bar + Ideas list logic (pure). */
class ThothIdeaBarTest {
    private fun idea(id: String = "idea-0001", title: String = "Lavender candle", state: String = "triaged", topics: List<String> = listOf("Packaging"),
                     until: String? = null, wake: String? = null) =
        B.Idea(id, title, topics, "Business", state, 10, until, wake, "2026-11-30T10:00", "_New%20Notes%20Inbox%2FIdea%202026-11-30%201000")

    private fun body(vararg rows: String, counts: String = """{"inbox":2,"decide":3,"active":1,"parked":4}""") =
        """{"items":[${rows.joinToString(",")}],"total":${rows.size},"counts":$counts}"""

    private fun row(id: String = "idea-0001", title: String = "Lavender candle", state: String = "triaged", file: String = "_New%20Notes%20Inbox%2FIdea%201", extra: String = "") =
        """{"id":"$id","title":"$title","topics":["Packaging","Sourcing"],"area":"Business","state":"$state","score":10,"parked_until":null,"wake_condition":null,"created":"2026-11-30T10:00","file":"$file"$extra}"""

    // ---------------- parsing: only the whitelisted fields, bad rows dropped, no body anywhere ----------------
    @Test fun parsesTheListRowsAndCounts() {
        val l = B.parseList(body(row(), row("idea-0002", "Reel script", "parked")))!!
        assertEquals(2, l.items.size)
        assertEquals("Lavender candle", l.items[0].title)
        assertEquals(listOf("Packaging", "Sourcing"), l.items[0].topics)
        assertEquals(B.Counts(2, 3, 1, 4), l.counts)
        assertEquals(B.Tab.DECIDE, l.items[0].tab); assertEquals(B.Tab.PARKED, l.items[1].tab)
    }

    @Test fun badRowsAreDroppedAndGarbageIsNull() {
        val l = B.parseList(body(row(), row(id = "x"), row(id = "ok-id-0003", file = "a&b=c"), row(id = "has space", title = "x"), row(id = "ok-id-0004", file = "")))!!
        assertEquals(listOf("idea-0001"), l.items.map { it.id })
        assertNull(B.parseList("not json")); assertNull(B.parseList("""{"nope":1}""")); assertNull(B.parseList("[]"))
    }

    @Test fun aRowCannotCarryANoteBodyIntoTheModel() {
        // even if a server (wrongly) sent body fields they are never read: the Idea class has no such property
        val extra = ",\"text\":\"SECRET BODY\",\"body\":\"SECRET BODY\",\"path\":\"/Users/x/Obsidian/MainSync/a.md\""
        val l = B.parseList(body(row(extra = extra)))!!
        assertFalse(l.items.single().toString().contains("SECRET"))
        assertFalse(l.items.single().detail.contains("SECRET"))
        assertEquals(setOf("id", "title", "topics", "area", "state", "score", "parkedUntil", "wake", "created", "file", "constellation"), B.Idea::class.java.declaredFields.map { it.name }.filter { !it.startsWith("$") }.toSet())
    }

    // ---------------- P3: read-only constellation line ----------------
    private fun cons(hint: Boolean, title: String = "Candle packaging") =
        ",\"constellation\":{\"id\":\"th-1\",\"title\":\"$title\",\"hint\":$hint}"

    @Test fun constellationHintAndMemberLines() {
        val l = B.parseList(body(row(extra = cons(true)), row("idea-0002", extra = cons(false)), row("idea-0003")))!!
        assertEquals("May belong to: Candle packaging", l.items[0].constellationLine)
        assertEquals("In: Candle packaging", l.items[1].constellationLine)
        assertNull(l.items[2].constellationLine); assertNull(l.items[2].constellation)
    }

    @Test fun constellationHiddenTitleAndBadShapes() {
        val l = B.parseList(body(row(extra = cons(true, "a constellation")), row("idea-0002", extra = ",\"constellation\":\"x\""),
            row("idea-0003", extra = ",\"constellation\":{\"id\":\"t\",\"title\":\"  \",\"hint\":true}"),
            row("idea-0004", extra = ",\"constellation\":{\"id\":\"t\",\"title\":\"A\\nB\",\"hint\":true}")))!!
        assertEquals("May belong to: a constellation", l.items[0].constellationLine)
        assertNull(l.items[1].constellation); assertNull(l.items[2].constellation)
        assertEquals("May belong to: A B", l.items[3].constellationLine)
        assertFalse(l.items[0].detail.contains("constellation"))     // second line unchanged; the hint is its own line
    }

    @Test fun noteLinkIsTheObsidianOpenUrlAndNothingElse() {
        assertEquals("obsidian://open?vault=MainSync&file=_New%20Notes%20Inbox%2FIdea%202026-11-30%201000", B.noteUrl(idea()))
        assertNull(B.noteUrl(idea().copy(file = "x&vault=Other")))
        assertNull(B.noteUrl(idea().copy(file = "../../etc")))
        assertNull(B.noteUrl(idea().copy(file = "a b")))
    }

    @Test fun listPathCapsAtOneHundred() {
        assertEquals("/v1/ideas?state=all&limit=100", B.listPath())
        assertEquals("/v1/ideas?state=decide&limit=100", B.listPath(B.Tab.DECIDE, 5000))
        assertEquals("/v1/ideas?state=inbox&limit=1", B.listPath(B.Tab.INBOX, -4))
    }

    // ---------------- tabs / search / topic chip ----------------
    private val sample = listOf(
        idea("idea-0001", "Lavender candle", "triaged", listOf("Packaging")), idea("idea-0002", "Reel script", "inbox", listOf("Content and Film")),
        idea("idea-0003", "Gift box lid", "triaged", listOf("Packaging", "Sourcing")), idea("idea-0004", "Old thing", "parked", listOf("Other"), until = "2027-03-01"),
        idea("idea-0005", "Launch plan", "active", listOf("Mon Fragrance")))

    @Test fun tabsFilterByStateAndDecideMeansTriaged() {
        assertEquals(listOf("idea-0001", "idea-0003"), B.filter(sample, B.Tab.DECIDE, "", null).map { it.id })
        assertEquals(listOf("idea-0002"), B.filter(sample, B.Tab.INBOX, "", null).map { it.id })
        assertEquals(listOf("idea-0005"), B.filter(sample, B.Tab.ACTIVE, "", null).map { it.id })
        assertEquals(listOf("idea-0004"), B.filter(sample, B.Tab.PARKED, "", null).map { it.id })
    }

    @Test fun searchIsLocalCaseInsensitiveOnTitleTopicArea() {
        assertEquals(listOf("idea-0001"), B.filter(sample, B.Tab.DECIDE, "LAVEN", null).map { it.id })
        assertEquals(listOf("idea-0003"), B.filter(sample, B.Tab.DECIDE, "sourcing", null).map { it.id })
        assertEquals(2, B.filter(sample, B.Tab.DECIDE, "business", null).size)
        assertEquals(emptyList(), B.filter(sample, B.Tab.DECIDE, "zzz", null))
        assertEquals(listOf("idea-0003"), B.filter(sample, B.Tab.DECIDE, "", "Sourcing").map { it.id })
        assertEquals(listOf("Packaging", "Sourcing"), B.topicsOf(sample, B.Tab.DECIDE))
    }

    @Test fun fieldTextBecomesAOneLineCappedQuery() {
        assertEquals("a b c", B.cleanQuery("  a\n\tb\u0000 c  "))
        assertEquals(B.MAX_QUERY, B.cleanQuery("x".repeat(500)).length)
        assertEquals("", B.cleanQuery(null))
        assertNull(B.cleanWake("   \n "))
        assertEquals(B.MAX_WAKE, B.cleanWake("w".repeat(300))!!.length)
    }

    @Test fun detailLineShowsTopicStateAndParkInfoNeverBody() {
        assertEquals("Packaging  \u00B7  decide", idea().detail)
        assertEquals("Other  \u00B7  parked  \u00B7  until 2027-03-01  \u00B7  when: after launch", idea(state = "parked", topics = listOf("Other"), until = "2027-03-01", wake = "after launch").detail)
    }

    // ---------------- gates: locked, offline, blocked ----------------
    @Test fun gateOrderAndMessages() {
        assertEquals(B.Gate.OPEN, B.gate(false, false, false))
        assertEquals(B.Gate.LOCKED, B.gate(true, true, true))          // locked beats everything
        assertEquals(B.Gate.OFFLINE, B.gate(false, true, true))        // kill switch beats a blocked field
        assertEquals(B.Gate.BLOCKED, B.gate(false, false, true))
        assertEquals(ThothLockGuard.MESSAGE, B.gateMessage(B.Gate.LOCKED))
        assertEquals("Offline mode is on \u2014 nothing leaves this phone", B.gateMessage(B.Gate.OFFLINE))
        assertEquals(HermesErrors.BLOCKED, B.gateMessage(B.Gate.BLOCKED))
        assertNull(B.gateMessage(B.Gate.OPEN))
    }

    @Test fun aBlockedGateNeverPlansANetworkCallOrAList() {
        val now = longArrayOf(0)
        val cache = B.Cache { now[0] }
        cache.put(B.Listing(listOf(idea()), B.Counts(), 1))
        for (g in listOf(B.Gate.LOCKED, B.Gate.OFFLINE, B.Gate.BLOCKED)) {
            assertIs<B.Plan.Blocked>(B.plan(g, cache, force = false), g.name)   // even with a warm cache the list is not handed out
            assertIs<B.Plan.Blocked>(B.plan(g, cache, force = true), g.name)
        }
        assertIs<B.Plan.FromCache>(B.plan(B.Gate.OPEN, cache, false))
        assertIs<B.Plan.Fetch>(B.plan(B.Gate.OPEN, cache, true))
    }

    // ---------------- 60 s memory cache ----------------
    @Test fun cacheLivesSixtySecondsAndOnlyInMemory() {
        val now = longArrayOf(1_000)
        val cache = B.Cache { now[0] }
        assertNull(cache.get()); assertTrue(cache.isEmpty())
        cache.put(B.Listing(listOf(idea()), B.Counts(), 1))
        now[0] += 59_999; assertNotNull(cache.get())
        now[0] += 1; assertNull(cache.get(), "expired at exactly 60 s"); assertTrue(cache.isEmpty())
        cache.put(B.Listing(emptyList(), B.Counts(), 0)); cache.clear(); assertNull(cache.get())
        assertEquals(60_000L, B.CACHE_MS)
        // never on disk: the class has no file / prefs members
        val names = B.Cache::class.java.declaredFields.map { it.type.name }
        assertTrue(names.none { it.contains("File") || it.contains("SharedPreferences") }, names.toString())
    }

    @Test fun wipeDropsCacheListAndContext() {
        val cache = B.Cache(); val model = B.ListModel(); val flow = B.Flow()
        val l = B.Listing(listOf(idea()), B.Counts(decide = 1), 1)
        cache.put(l); model.load(l); model.setQuery("x"); flow.select(idea())
        B.wipe(cache, model, flow)
        assertNull(cache.get()); assertTrue(model.all().isEmpty()); assertEquals("", model.query); assertNull(flow.idea)
    }

    // ---------------- list model ----------------
    @Test fun optimisticRemoveAndPutBackKeepCounts() {
        val m = B.ListModel(); m.load(B.Listing(sample, B.Counts(inbox = 1, decide = 2, active = 1, parked = 1), 5))
        m.remove("idea-0001"); assertEquals(1, m.counts.decide); assertEquals(listOf("idea-0003"), m.visible().map { it.id })
        m.putBack(sample[0]); assertEquals(2, m.counts.decide); m.putBack(sample[0]); assertEquals(2, m.counts.decide, "no double restore")
        m.remove("nope"); assertEquals(2, m.counts.decide)
        m.selectTab(B.Tab.PARKED); m.toggleTopic("Other"); assertEquals(listOf("idea-0004"), m.visible().map { it.id })
        m.toggleTopic("Other"); assertNull(m.topic)
        m.toggleTopic("Other"); m.selectTab(B.Tab.INBOX); assertNull(m.topic, "topic chip resets with the tab")
    }

    // ---------------- flow: bar chips ----------------
    @Test fun barActionsNeedAnIdeaFirst() {
        val f = B.Flow()
        B.BarAction.entries.forEach { a -> assertEquals(B.Cmd.NeedIdea(a), f.bar(a), a.name) }
        assertEquals(setOf("Title", "Clarify", "Related", "Next step", "Remind me", "Make task", "Send to a bot", "Park", "Done", "Drop"), B.BarAction.entries.map { it.label }.toSet())
    }

    @Test fun assistActionsAskTheMacForText() {
        val f = B.Flow(); val i = idea(); f.select(i)
        assertEquals(B.Cmd.Assist(i, "title"), f.bar(B.BarAction.TITLE))
        assertEquals(B.Cmd.Assist(i, "clarify"), f.bar(B.BarAction.CLARIFY))
        assertEquals(B.Cmd.Assist(i, "related"), f.bar(B.BarAction.RELATED))
        assertEquals(B.Cmd.Assist(i, "next"), f.bar(B.BarAction.NEXT))
        assertEquals(B.Flow.Step.NONE, f.step)
    }

    @Test fun parkVariantsGoThroughTheStateRoute() {
        val f = B.Flow(); val i = idea(); f.select(i)
        assertNull(f.bar(B.BarAction.PARK)); assertEquals(B.Flow.Step.PARK, f.step)
        assertEquals(B.Cmd.SetState(i, "parked", null, null, null, "Parked"), f.parkPlain())
        f.select(i)
        assertEquals(B.Cmd.SetState(i, "parked", "2027-01-05", null, null, "Parked until 2027-01-05"), f.parkUntil("2027-01-05"))
        f.select(i)
        val c = f.parkWhen("After the India trip") as B.Cmd.SetState
        assertEquals("After the India trip", c.wake); assertNull(c.until)
        assertNull(f.parkWhen("   ")); assertEquals(B.MAX_WAKE, (f.parkWhen("w".repeat(500)) as B.Cmd.SetState).wake!!.length)
        assertEquals(B.Flow.Step.NONE, f.step)
    }

    @Test fun doneUsesPromotedWithTheDoneMark() {
        val f = B.Flow(); val i = idea(); f.select(i)
        assertEquals(B.Cmd.SetState(i, "promoted", null, null, "done", "Marked done"), f.bar(B.BarAction.DONE))
        assertEquals("""{"state":"promoted","promoted_to":"done"}""", B.stateBody("promoted", null, null, "done"))
    }

    @Test fun dropNeedsOneConfirmTap() {
        val f = B.Flow(); val i = idea(); f.select(i)
        assertNull(f.confirmDrop(), "no confirm without asking first")
        assertNull(f.bar(B.BarAction.DROP)); assertEquals(B.Flow.Step.DROP_CONFIRM, f.step)
        f.cancel(); assertNull(f.confirmDrop(), "cancelled")
        f.bar(B.BarAction.DROP)
        assertEquals(B.Cmd.SetState(i, "dropped", null, null, null, "Dropped"), f.confirmDrop())
        assertNull(f.confirmDrop(), "one tap, one drop")
        f.openMenu(i); f.menuDrop(); assertEquals(B.Flow.Step.DROP_CONFIRM, f.step)   // the row menu asks too
    }

    // ---------------- undo (8 s) ----------------
    @Test fun undoWorksForEightSecondsThenIsGone() {
        val now = longArrayOf(100_000)
        val f = B.Flow { now[0] }; val i = idea(state = "triaged"); f.select(i)
        val park = f.parkPlain() as B.Cmd.SetState
        f.stateApplied(park)
        assertTrue(f.undoAvailable()); assertNull(f.idea, "the parked idea leaves the Bar context")
        now[0] += 7_999
        val u = f.undoCmd()!!
        assertEquals(B.Cmd.SetState(i, "triaged", null, null, null, "Undone", isUndo = true), u)
        assertNull(f.undoCmd(), "one undo only")
        // too late
        f.select(i); val p2 = f.parkPlain() as B.Cmd.SetState; f.stateApplied(p2)
        now[0] += 8_000
        assertFalse(f.undoAvailable()); assertNull(f.undoCmd())
        assertEquals(8_000L, B.UNDO_MS)
    }

    @Test fun undoOfAParkedIdeaRestoresItsOldDateAndNeverRestoresIntoPromotedOrDropped() {
        val f = B.Flow { 0 }; val parked = idea(state = "parked", until = "2027-02-02", wake = "when ready")
        f.select(parked); f.stateApplied(f.menuDone() as B.Cmd.SetState)
        val u = f.undoCmd()!!
        assertEquals(Triple("parked", "2027-02-02", "when ready"), Triple(u.state, u.until, u.wake))
        f.stateApplied(u); assertNull(f.undoCmd(), "an undo cannot be undone")
        val odd = idea(state = "promoted"); f.select(odd); f.stateApplied(f.parkPlain() as B.Cmd.SetState); assertNull(f.undoCmd())
    }

    // ---------------- promote: preview first, one confirm, then exactly one write command ----------------
    @Test fun promoteCreatesNothingBeforeTheConfirmRow() {
        val f = B.Flow(); val i = idea(); f.select(i)
        assertEquals(B.Cmd.PromotePreview(i, "loop", null, null), f.bar(B.BarAction.MAKE_TASK))
        assertNull(f.confirmPromote(), "no write command without a preview")
        f.previewReady("| **Idea: Lavender candle** | x | y |")
        assertEquals(B.Flow.Step.PROMOTE_CONFIRM, f.step); assertEquals("| **Idea: Lavender candle** | x | y |", f.preview)
        assertEquals(B.Cmd.PromoteDo(i, "loop", null, null), f.confirmPromote())
        assertNull(f.confirmPromote(), "second tap does nothing")
    }

    @Test fun botTaskAndReminderChoices() {
        val f = B.Flow(); val i = idea(); f.select(i)
        assertNull(f.bar(B.BarAction.SEND_BOT)); assertEquals(B.Flow.Step.PROMOTE_BOT, f.step)
        assertNull(f.promoteBot("Moni")); assertNull(f.promoteBot("../Deva")); assertNull(f.promoteBot("deva"))
        B.BOTS.forEach { assertEquals(B.Cmd.PromotePreview(i, "bot", it, null), f.promoteBot(it)) }
        assertEquals(listOf("Mark", "Rada", "Deva", "Mary", "Desi", "Loki", "Krishna"), B.BOTS)
        f.previewReady("- [ ] Q x"); assertEquals(B.Cmd.PromoteDo(i, "bot", "Krishna", null), f.confirmPromote())
        f.select(i); assertNull(f.bar(B.BarAction.REMIND)); assertEquals(B.Flow.Step.PROMOTE_WHEN, f.step)
        assertEquals(B.Cmd.PromotePreview(i, "remind", null, "in 3 days"), f.promoteWhen("in 3 days"))
        f.previewReady("In 3 days - look at idea"); assertEquals(B.Cmd.PromoteDo(i, "remind", null, "in 3 days"), f.confirmPromote())
    }

    @Test fun cancelAtTheConfirmRowWritesNothing() {
        val f = B.Flow(); f.select(idea()); f.promoteKind("loop"); f.previewReady("x"); f.cancel()
        assertNull(f.confirmPromote()); assertEquals(B.Flow.Step.NONE, f.step)
    }

    // ---------------- bodies / replies ----------------
    @Test fun requestBodiesAndPaths() {
        assertEquals("/v1/idea/idea-0001/state", B.statePath("idea-0001"))
        assertEquals("""{"state":"parked","until":"2027-01-05"}""", B.stateBody("parked", until = "2027-01-05"))
        assertEquals("""{"state":"parked","when":"after launch"}""", B.stateBody("parked", wake = "after launch"))
        assertEquals("""{"kind":"bot","confirm":false,"bot":"Deva"}""", B.promoteBody("bot", "Deva", null, false))
        assertEquals("""{"kind":"remind","confirm":true,"when":"in 3 days"}""", B.promoteBody("remind", null, "in 3 days", true))
        assertEquals("""{"kind":"title"}""", B.assistBody("title")); assertEquals("""{"topic":"Packaging"}""", B.reviewBody("Packaging"))
        assertTrue(B.validId("idea-0001")); assertFalse(B.validId("a/b")); assertFalse(B.validId("ab")); assertFalse(B.validId("../x1234"))
    }

    @Test fun repliesParseAndRejectBadLinks() {
        val p = B.parsePromote("""{"ok":true,"created":false,"target":"Open Loops","preview":"| a |"}""")!!
        assertEquals(false, p.created); assertEquals("Open Loops", p.target); assertEquals("| a |", p.text)
        assertEquals("Created", "Created".takeIf { B.parsePromote("""{"created":true,"promoted_to":"x"}""")!!.created })
        val r = B.parseReview("""{"topic":"Packaging","text":"Packaging is starting: 3 ideas.","url":"obsidian://open?vault=MainSync&file=_Notes%20System%2FIdea%20Reviews%2FPackaging"}""")!!
        assertEquals("Packaging", r.topic)
        assertNull(B.parseReview("""{"topic":"x","text":"t","url":"https://evil.example/x"}"""))
        assertNull(B.parseReview("""{"topic":"x","text":"","url":"obsidian://open?vault=MainSync&file=a"}"""))
        assertNull(B.parseReview("""{"topic":"x","text":"t","url":"obsidian://open?vault=Other&file=a"}"""))
        assertEquals("no such idea", B.parseError("""{"error":"no such idea"}"""))
        assertEquals("parked", B.parseState("""{"ok":true,"state":"parked"}"""))
        assertEquals("a b", B.parseText("""{"text":"a b"}"""))
    }

    @Test fun parkPresetsAreDatesFromToday() {
        val c = Calendar.getInstance(TimeZone.getTimeZone("America/Chicago")).apply { clear(); set(2026, Calendar.DECEMBER, 1, 10, 0) }
        assertEquals(listOf("2026-12-08", "2027-01-01", "2027-03-01", "2027-06-01"), B.untilPresets(c).map { it.value })
        assertEquals(listOf("1 week", "1 month", "3 months", "6 months"), B.untilPresets(c).map { it.label })
        assertTrue(B.WAKE_PRESETS.all { it.length <= B.MAX_WAKE })
    }

    // ---------------- hold menu / command layer / privacy rows ----------------
    @Test fun bulbHoldMenuHasIdeaBarFirstAndTheOldFieldSaveSecond() {
        assertEquals(listOf("Idea Bar", "Save field text as idea"), ThothHold.items(HoldKey.IDEA).map { it.label })
        assertEquals(ThothHold.IDEA_BAR, ThothHold.items(HoldKey.IDEA).first().id)
        assertTrue(ThothHold.items(HoldKey.IDEA).first().network, "greyed with 'Offline mode is on' while the kill switch is on")
        assertFalse(ThothHold.itemUsable(ThothHold.items(HoldKey.IDEA).first(), offline = true))
        assertTrue(ThothHold.itemUsable(ThothHold.items(HoldKey.IDEA)[1], offline = true))
        assertEquals("hold_idea", ThothHold.prefKey(HoldKey.IDEA))
        assertEquals(300L, ThothHold.holdMs(HoldKey.IDEA, 300))
    }

    @Test fun lockedBulbMenuDoesNotOfferTheIdeaBar() {
        val all = ThothHold.items(HoldKey.IDEA)
        assertEquals(listOf(ThothHold.IDEA_FIELD), ThothHold.itemsWhenLocked(HoldKey.IDEA, all, locked = true).map { it.id })
        assertEquals(all, ThothHold.itemsWhenLocked(HoldKey.IDEA, all, locked = false))
        val ai = ThothHold.items(HoldKey.AI)
        assertEquals(ai, ThothHold.itemsWhenLocked(HoldKey.AI, ai, locked = true), "other keys keep their menus")
    }

    @Test fun commandLayerIHasIdeaBarAndNewIdeaStaysTheFirstTap() {
        val t = ThothCommand.defaultFor('I')!!
        assertEquals("idea", t.items.first()); assertTrue("idea_bar" in t.items)
        val item = ThothCommand.item("idea_bar")!!
        assertEquals(Act.IDEA_BAR, item.act); assertTrue(item.network); assertFalse(item.confirm)
        assertFalse(ThothCommand.itemUsable(item, offline = true))
    }

    @Test fun lockedDeviceRefusesIdeaBarEverywhere() {
        assertEquals(ThothLockGuard.MESSAGE, ThothLockGuard.refuseAct(true, Act.IDEA_BAR))
        assertEquals(ThothLockGuard.MESSAGE, ThothLockGuard.refuseHold(true, ThothHold.IDEA_BAR))
        assertNull(ThothLockGuard.refuseHold(true, ThothHold.IDEA_FIELD), "saving the field text as an idea stays possible (capture)")
        assertNull(ThothLockGuard.refuseAct(true, Act.IDEA)); assertNull(ThothLockGuard.refuseAct(false, Act.IDEA_BAR))
    }

    @Test fun privacyPanelListsTheIdeaBarAsACountOnlyRow() {
        val rows = ThothPrivacy.rows("http://100.64.1.2:8651")
        val r = rows.first { it.feature == ThothPrivacy.Feature.IDEA_BAR }
        assertEquals("Idea Bar", r.feature.label); assertEquals("100.64.1.2", r.host)
        assertTrue(r.text.matches(Regex("""Idea Bar\n\u2192 100\.64\.1\.2 \u00B7 \d+ calls? today""")), r.text) // name, host, number: nothing else
    }
}

/** The lock-screen block with a FAKE KeyguardManager (a real secure lock cannot be driven without a PIN). */
@RunWith(RobolectricTestRunner::class)
class ThothIdeaBarLockTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun fake(deviceLocked: Boolean, keyguardLocked: Boolean) {
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        Shadows.shadowOf(km).setIsDeviceLocked(deviceLocked); Shadows.shadowOf(km).setKeyguardLocked(keyguardLocked)
    }
    private fun gateNow(offline: Boolean = false, blocked: Boolean = false) = B.gate(ThothLockGuard.locked(ctx), offline, blocked)

    @Test fun lockedDeviceMeansNoNetworkCallAndNoList() {
        val cache = B.Cache(); val model = B.ListModel(); val flow = B.Flow()
        val l = B.Listing(listOf(B.Idea("idea-0001", "Lavender", listOf("Packaging"), "Business", "triaged", 3, null, null, null, "f")), B.Counts(decide = 1), 1)
        cache.put(l); model.load(l)
        var fetches = 0
        for ((dl, kg) in listOf(true to false, false to true, true to true)) {
            fake(dl, kg)
            val plan = B.plan(gateNow(), cache, force = true)
            if (plan is B.Plan.Fetch) fetches++
            assertIs<B.Plan.Blocked>(plan, "deviceLocked=$dl keyguardLocked=$kg")
            assertEquals(B.Gate.LOCKED, (plan as B.Plan.Blocked).gate)
            assertEquals(ThothLockGuard.MESSAGE, plan.message)
            B.wipe(cache, model, flow)                               // what the keyboard does on start/open while locked
            assertTrue(model.visible().isEmpty()); assertNull(cache.get())
            cache.put(l); model.load(l)
        }
        assertEquals(0, fetches, "a locked device never reaches the fetch step")
    }

    @Test fun everyPanelOpenAsksTheSystemAgain() {
        val cache = B.Cache()
        fake(false, false); assertIs<B.Plan.Fetch>(B.plan(gateNow(), cache, true))
        fake(false, true); assertIs<B.Plan.Blocked>(B.plan(gateNow(), cache, true))       // locked a moment later: blocked at once, nothing cached about the lock state
        fake(false, false); assertIs<B.Plan.Fetch>(B.plan(gateNow(), cache, true))
    }

    @Test fun killSwitchShowsOfflineModeAndBlockedFieldsShowTheBlockedMessage() {
        fake(false, false)
        val off = B.plan(gateNow(offline = true), B.Cache(), true) as B.Plan.Blocked
        assertEquals("Offline mode is on \u2014 nothing leaves this phone", off.message)
        val blocked = B.plan(gateNow(blocked = true), B.Cache(), true) as B.Plan.Blocked
        assertEquals(B.Gate.BLOCKED, blocked.gate)
    }
}
