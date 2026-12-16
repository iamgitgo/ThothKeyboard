// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.util.Calendar
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Thoth F pure logic: tags, search query, date chips, route bodies/replies, image sizing. */
class ThothVaultTest {
    private val tz = TimeZone.getTimeZone("America/Chicago")
    private fun cal(y: Int, m: Int, d: Int, h: Int = 15, min: Int = 45) =
        Calendar.getInstance(tz).apply { clear(); set(y, m - 1, d, h, min, 0) }

    // ---- tags ----
    @Test fun tagsFromChipsAndHashtagsInText() {
        assertEquals(listOf("idea", "buy"), ThothVault.cleanTags(listOf("idea"), "get ribbon #Buy #idea"))
        assertEquals(emptyList(), ThothVault.cleanTags(emptyList(), "no tags here, C# and a#b and ##x"))
        assertEquals(listOf("task"), ThothVault.cleanTags(listOf("#TASK", "9bad", "!!"), ""))
        assertEquals(ThothVault.MAX_TAGS, ThothVault.cleanTags((1..20).map { "t$it" }, "").size)
        assertEquals("no tags", ThothVault.tagLine(emptyList())); assertEquals("#idea #buy", ThothVault.tagLine(listOf("idea", "buy")))
    }

    @Test fun reminderHint() {
        assertTrue(ThothVault.looksLikeReminder("Remind me 5pm call X")); assertTrue(ThothVault.looksLikeReminder("  reminder: x"))
        assertFalse(ThothVault.looksLikeReminder("I will remind you")); assertFalse(ThothVault.looksLikeReminder("reminders are nice"))
    }

    // ---- search query ----
    @Test fun queryFromSelectionWins() {
        val q = ThothVault.queryFrom("  Film   Lab ", "ignored")!!
        assertEquals(ThothVault.Query("Film Lab", 0, true), q)
        assertNull(ThothVault.queryFrom("x", "film lab"))
    }

    @Test fun queryIsTheLastWordsOfTheLineAndKeepsTrailingSpace() {
        val q = ThothVault.queryFrom(null, "see also film lab ")!!
        assertEquals(" ", q.trailing)
        assertEquals("also film lab".length + 1, q.replaceChars)
        assertEquals(listOf("also film lab", "film lab", "lab"), ThothVault.queryCandidates(null, "see also film lab ").map { it.text })
    }

    @Test fun queryOnlyLooksAtTheCurrentLineAndCapsLength() {
        assertEquals(listOf("lab"), ThothVault.queryCandidates(null, "film\nlab").map { it.text })
        assertTrue(ThothVault.queryCandidates(null, "a").isEmpty()); assertTrue(ThothVault.queryCandidates(null, "   ").isEmpty())
        val long = "x".repeat(60) + " ok"
        assertTrue(ThothVault.queryCandidates(null, long).all { it.text.length <= ThothVault.QUERY_MAX })
    }

    @Test fun queryDropsBracketsSoALinkIsNotSearchedAgain() {
        assertEquals("Film Lab", ThothVault.queryFrom(null, "[[Film Lab")!!.text)
    }

    // ---- dates ----
    @Test fun dailyNoteLinks() {
        val now = cal(2026, 11, 29)
        assertEquals("[[2026-11-29]]", ThothVault.dailyLink(now, 0, tz)); assertEquals("[[2026-11-30]]", ThothVault.dailyLink(now, 1, tz))
        assertEquals("[[2026-11-28]]", ThothVault.dailyLink(now, -1, tz))
        assertEquals("[[2027-01-01]]", ThothVault.dailyLink(cal(2026, 12, 31), 1, tz))
        assertEquals(29, now.get(Calendar.DAY_OF_MONTH)) // the caller's calendar is not changed
    }

    @Test fun dateChipFormats() {
        val chips = ThothVault.dateChips(cal(2026, 11, 29), tz).associate { it.label to it.text }
        assertEquals("[[2026-11-29]]", chips["Daily note"]); assertEquals("[[2026-11-30]]", chips["Tomorrow note"]); assertEquals("[[2026-11-28]]", chips["Yesterday note"])
        assertEquals("2026-11-29", chips["2026-11-29"]); assertEquals("Nov 29, 2026", chips["Nov 29, 2026"]); assertEquals("Sun, Nov 29", chips["Sun, Nov 29"])
        assertEquals("11/29/2026", chips["11/29/2026"]); assertEquals("3:45 PM", chips["3:45 PM"])
        assertEquals("Sun, 29 Nov 2026 3:45 PM", chips["Date + time"]); assertEquals("2026-11-29 15:45", chips["Stamp"])
        assertEquals("- 3:45 PM ", chips["Time bullet"])
        assertEquals("2026-W48", chips["2026-W48"])
        assertTrue(ThothVault.dateChips(cal(2026, 11, 29), tz).none { c -> c.text.contains('<') || c.text.contains('>') || c.text.contains("%%") })
    }

    @Test fun isoWeekAtYearEdges() {
        assertEquals("2026-W53", ThothVault.isoWeek(cal(2026, 12, 31), tz)) // 2026 has 53 ISO weeks
        assertEquals("2027-W01", ThothVault.isoWeek(cal(2027, 1, 4), tz))
        assertEquals("2026-W53", ThothVault.isoWeek(cal(2027, 1, 1), tz))   // Jan 1 2027 is a Friday in week 53 of 2026
        assertEquals("2026-W01", ThothVault.isoWeek(cal(2025, 12, 29), tz)) // Mon Dec 29 2025 belongs to 2026-W01
    }

    // ---- bodies and replies ----
    @Test fun bodiesAreValidJsonWithEscapedText() {
        val b = ThothVault.captureBody("say \"hi\"\nline2 \\ <b>", listOf("idea", "buy"))
        val o = kotlinx.serialization.json.Json.parseToJsonElement(b) as kotlinx.serialization.json.JsonObject
        assertEquals("say \"hi\"\nline2 \\ <b>", (o["text"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(2, (o["tags"] as kotlinx.serialization.json.JsonArray).size)
        assertTrue(ThothVault.remindBody("remind me 5pm x", false).contains("\"confirm\":false")); assertTrue(ThothVault.remindBody("x", true).contains("\"confirm\":true"))
        assertTrue(ThothVault.projectNoteBody("Film Lab", "t").contains("\"id\":\"Film Lab\"")); assertTrue(ThothVault.searchBody("lens").contains("\"q\":\"lens\""))
    }

    @Test fun repliesAreParsedDefensively() {
        val hits = ThothVault.parseHits("""{"items":[{"title":"Film Lab","path":"Projects/Film Lab.md","link":"[[Film Lab]]","snippet":"AI short-film"},
            {"title":"Bad","path":"x","link":"no brackets","snippet":""},{"title":"","path":"y","link":"[[y]]","snippet":""}],"count":3}""")
        assertEquals(1, hits.size); assertEquals("[[Film Lab]]", ThothVault.linkFor(hits[0]))
        assertEquals("Projects/Film Lab \u2014 AI short-film", ThothVault.hitDetail(hits[0]))
        assertEquals("Projects/Film Lab", ThothVault.hitDetail(hits[0].copy(snippet = "")))
        assertTrue(ThothVault.parseHits("not json").isEmpty()); assertTrue(ThothVault.parseHits("""{"items":5}""").isEmpty())
        assertEquals(listOf(ThothVault.Project("Film Lab", "Film Lab")), ThothVault.parseProjects("""{"items":[{"id":"Film Lab","name":"Film Lab"},{"id":"","name":"x"}]}"""))
        assertEquals(ThothVault.Remind("call Rahul", "Today 5:00 PM", false), ThothVault.parseRemind("""{"what":"call Rahul","human":"Today 5:00 PM","created":false}"""))
        assertEquals(true, ThothVault.parseRemind("""{"result":"Reminder set: x","what":"call","human":"Tomorrow 9:00 AM","id":"abc"}""")!!.created)
        assertNull(ThothVault.parseRemind("""{"what":"","human":""}""")); assertNull(ThothVault.parseRemind("[]"))
        assertEquals("Saved to Obsidian inbox", ThothVault.parseResult("""{"result":"Saved to Obsidian inbox"}""")); assertEquals("", ThothVault.parseResult("x"))
        assertEquals("What should I remind you about?", ThothVault.parseError("""{"error":"What should I remind you about?"}"""))
    }

    // ---- OCR image sizing ----
    @Test fun imageSizing() {
        assertEquals(1, ThothVault.sampleSize(1080, 2340)); assertEquals(2, ThothVault.sampleSize(4608, 3456)); assertEquals(4, ThothVault.sampleSize(9000, 6000))
        assertEquals(1015 to 2200, ThothVault.scaledSize(1080, 2340)); assertEquals(2200 to 1650, ThothVault.scaledSize(4608, 3456))
        assertEquals(1 to 2200, ThothVault.scaledSize(1, 5000))
    }
}
