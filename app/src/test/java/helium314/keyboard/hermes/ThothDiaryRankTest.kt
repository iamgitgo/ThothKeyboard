// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Diary D3: the Kotlin rank port must match Mauj's TypeScript `rankChips` on the SAME fixture.
 * Fixture = Mario World `tests/fixtures/diary-rank.json` (made by scripts/diary/make-fixtures.ts from rank.ts); a byte-identical
 * copy sits in src/test/resources. When the Mac copy exists the test also fails if the two files ever drift apart.
 */
class ThothDiaryRankTest {
    private val text: String = javaClass.classLoader!!.getResourceAsStream("diary-rank.json")!!.readBytes().toString(Charsets.UTF_8)
    private val root = Json.parseToJsonElement(text) as JsonObject

    private fun str(o: JsonObject, k: String) = (o[k] as JsonPrimitive).content
    private fun items(): List<ThothDiaryRank.Item> = (root["items"] as JsonArray).map {
        val o = it as JsonObject
        ThothDiaryRank.Item(str(o, "name"), str(o, "kind"), str(o, "slot"), (o["unit"] as? JsonPrimitive)?.content,
            (o["aliases"] as? JsonArray)?.map { a -> (a as JsonPrimitive).content }.orEmpty())
    }
    private fun log(o: JsonObject) = ThothDiaryRank.Log(str(o, "day"), (o["minute"] as JsonPrimitive).int, str(o, "item"), (o["qty"] as? JsonPrimitive)?.double)

    @Test fun fixtureCopyIsTheSameFileAsMauj() {
        val mac = File("/Users/krisai/Projects/Apps/Mario World/tests/fixtures/diary-rank.json")
        if (mac.isFile) assertEquals(mac.readText(), text, "diary-rank.json drifted: copy Mario World tests/fixtures/diary-rank.json into src/test/resources")
    }

    @Test fun everyCaseMatchesTheTypeScriptRankingExactly() {
        val its = items()
        val cases = root["cases"] as JsonArray
        assertTrue(cases.size >= 11, "fixture has the 11 Mauj cases")
        for (c in cases) {
            val o = c as JsonObject
            val name = str(o, "name")
            val now = (o["now"] as JsonObject).let { ThothDiaryRank.Now(str(it, "day"), (it["minute"] as JsonPrimitive).int) }
            val ov = (o["overrides"] as? JsonObject)?.let { x ->
                fun l(k: String) = (x[k] as? JsonArray)?.map { (it as JsonPrimitive).content }.orEmpty()
                ThothDiaryRank.Overrides(l("pin"), l("hide"), l("always"))
            } ?: ThothDiaryRank.Overrides()
            val got = ThothDiaryRank.rank(its, (o["history"] as JsonArray).map { log(it as JsonObject) }, now, ov)
            val want = o["expected"] as JsonArray
            assertEquals(want.size, got.size, "$name: number of chips")
            want.forEachIndexed { i, w ->
                val e = w as JsonObject
                val g = got[i]
                assertEquals(str(e, "name"), g.name, "$name #$i name")
                assertEquals((e["score"] as JsonPrimitive).double, g.score, "$name #$i score (${g.name})")
                assertEquals(str(e, "reason"), g.reason, "$name #$i reason (${g.name})")
                assertEquals(str(e, "group"), g.group, "$name #$i group (${g.name})")
                assertEquals((e["pinned"] as JsonPrimitive).boolean, g.pinned, "$name #$i pinned (${g.name})")
                assertEquals((e["doneAt"] as? JsonPrimitive)?.int, g.doneAt, "$name #$i doneAt (${g.name})")
            }
        }
    }

    // ---- the pieces the fixture cases do not name one by one ----
    @Test fun circularMedianSurvivesMidnight() {
        val m = ThothDiaryRank.circMedian(listOf(23 * 60 + 50, 23 * 60 + 55, 10, 5))
        assertTrue(m < 15 || m > 1425, "got $m")
        assertEquals(425.0, ThothDiaryRank.circMedian(listOf(425)))
    }

    @Test fun fmtMinRoundsLikeJavaScript() {
        assertEquals("7:05", ThothDiaryRank.fmtMin(425.0))
        assertEquals("7:06", ThothDiaryRank.fmtMin(425.5)) // JS Math.round(425.5) = 426
        assertEquals("0:00", ThothDiaryRank.fmtMin(0.0))
        assertEquals("0:00", ThothDiaryRank.fmtMin(1440.0))
    }

    @Test fun lastQtyAndSameAsLast() {
        val h = listOf(ThothDiaryRank.Log("2026-12-01", 410, "Warm water", 2.0), ThothDiaryRank.Log("2026-12-02", 412, "Warm water", 3.0),
            ThothDiaryRank.Log("2026-12-02", 8 * 60 + 40, "Oatmeal"), ThothDiaryRank.Log("2026-12-02", 9 * 60, "Tea"))
        assertEquals(3.0, ThothDiaryRank.lastQty("Warm water", h))
        assertEquals(null, ThothDiaryRank.lastQty("Tea", h))
        val its = items()
        assertEquals(listOf("Oatmeal"), ThothDiaryRank.sameAsLast(its, h, ThothDiaryRank.Now("2026-12-03", 9 * 60), "Breakfast"))
        assertEquals(emptyList(), ThothDiaryRank.sameAsLast(its, h, ThothDiaryRank.Now("2026-12-03", 9 * 60), "Night"))
    }

    @Test fun slots() {
        assertEquals("Breakfast", ThothDiaryRank.slotNow(8 * 60))
        assertEquals(null, ThothDiaryRank.slotNow(3 * 60))
        assertEquals("Start", ThothDiaryRank.medSlot(7 * 60))
        assertEquals("Day", ThothDiaryRank.medSlot(13 * 60))
        assertEquals("Night", ThothDiaryRank.medSlot(21 * 60))
        assertEquals("Start", ThothDiaryRank.medSlot(3 * 60), "the nearest slot when none holds the time")
    }
}
