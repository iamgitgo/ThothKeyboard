// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Build D: custom rewrite modes (storage format, add/edit/delete/reorder, pins, request body). Plain JVM, no Android. */
class CustomModesTest {
    @Test fun firstRunSeedsTheThreeExamples() {
        val l = CustomModes.parse(null)
        assertEquals(listOf("MON FRAGRANCE ad tone", "Supplier message", "Short Telegram reply"), l.map { it.name })
        assertTrue(l.all { it.instruction.isNotBlank() && it.instruction.length <= CustomModes.MAX_INSTRUCTION })
    }

    @Test fun corruptStorageFallsBackToSeedsButEmptyListStaysEmpty() {
        assertEquals(CustomModes.SEEDS, CustomModes.parse("not json"))
        assertEquals(emptyList(), CustomModes.parse("[]")) // user deleted everything: do not re-seed
    }

    @Test fun roundTripKeepsOrderAndText() {
        val l = listOf(CustomMode("a", "Zed", "do z"), CustomMode("b", "Ann \u2728", "do a \"quoted\" {x}"))
        assertEquals(l, CustomModes.parse(CustomModes.serialize(l)))
    }

    @Test fun addEditDeleteReorder() {
        var l = CustomModes.add(CustomModes.SEEDS, "Haiku", "Rewrite as a haiku")
        assertEquals(4, l.size); assertEquals("Haiku", l.last().name)
        val id = l.last().id
        assertEquals(l.map { it.id }.distinct(), l.map { it.id }) // ids unique
        l = CustomModes.update(l, id, "Haiku 2", "Rewrite as two haiku")
        assertEquals("Haiku 2", l.last().name)
        l = CustomModes.update(l, id, "  ", "x") // blank name keeps old mode
        assertEquals("Haiku 2", l.last().name)
        l = CustomModes.move(l, id, -1)
        assertEquals(id, l[2].id)
        assertEquals(l, CustomModes.move(l, l.first().id, -1)) // already at top
        assertEquals(l, CustomModes.move(l, l.last().id, +1)) // already at bottom
        l = CustomModes.delete(l, id)
        assertEquals(3, l.size)
    }

    @Test fun blankInputIsRejectedAndListIsCapped() {
        assertEquals(CustomModes.SEEDS, CustomModes.add(CustomModes.SEEDS, "", "x"))
        assertEquals(CustomModes.SEEDS, CustomModes.add(CustomModes.SEEDS, "x", "   "))
        var l = emptyList<CustomMode>()
        repeat(CustomModes.MAX_COUNT + 5) { l = CustomModes.add(l, "m$it", "i$it") }
        assertEquals(CustomModes.MAX_COUNT, l.size)
    }

    @Test fun lengthsAreCappedAndControlCharsRemoved() {
        val m = CustomModes.sanitize(CustomMode("x", "n".repeat(100), "a\u0000b\u001b  " + "i".repeat(2000)))!!
        assertEquals(CustomModes.MAX_NAME, m.name.length)
        assertEquals(CustomModes.MAX_INSTRUCTION, m.instruction.length)
        assertFalse(m.instruction.any { it.isISOControl() })
        assertTrue(m.instruction.startsWith("a b i"))
        assertNull(CustomModes.sanitize(CustomMode("", "n", "i")))
    }

    @Test fun pinsAcceptCustomModesAndDropDeletedOnes() {
        val customs = CustomModes.SEEDS
        val raw = "FIX,c:seed-mon,c:seed-telegram"
        val refs = HermesPins.parseRefs(raw, customs)
        assertEquals(listOf("FIX", "c:seed-mon", "c:seed-telegram"), refs.map { it.key })
        assertEquals(raw, HermesPins.serializeRefs(refs))
        // deleting a pinned custom mode refills the slot from the defaults, still exactly 3
        val after = HermesPins.parseRefs(raw, CustomModes.delete(customs, "seed-mon"))
        assertEquals(3, after.size); assertFalse(after.any { it.key == "c:seed-mon" })
        // old stored value (built-in names only) still works
        assertEquals(listOf("FIX", "HINGLISH", "SHORTER"), HermesPins.parseRefs("FIX,HINGLISH,SHORTER", customs).map { it.key }) // stored picks are kept by the parser; the one-time migration swaps Shorter
        assertEquals(HermesPins.DEFAULT.map { it.name }, HermesPins.parseRefs(null, customs).map { it.key })
    }

    @Test fun deletingTheLeftoverPirateTestModeKeepsSeedsAndUnpinsIt() {
        val pirate = CustomMode("pirate1", "Pirate", "Rewrite like a pirate.")
        val customs = CustomModes.SEEDS + pirate
        val raw = "FIX,c:pirate1,c:seed-mon"
        assertEquals(listOf("FIX", "c:pirate1", "c:seed-mon"), HermesPins.parseRefs(raw, customs).map { it.key })
        val after = CustomModes.delete(customs, "pirate1")
        assertEquals(CustomModes.SEEDS, after) // the three default seeds are untouched
        assertFalse(after.any { it.name == "Pirate" })
        val pins = HermesPins.parseRefs(raw, after).map { it.key }
        assertFalse(pins.any { it == "c:pirate1" }, "pinned list must not keep Pirate: $pins")
        assertTrue("c:seed-mon" in pins)
        assertFalse(HermesPins.allRefs(after).any { it.label == "Pirate" })
        assertFalse(CustomModes.serialize(after).contains("Pirate"))
    }

    @Test fun moreHoldsEverythingNotOnMainIncludingCustoms() {
        val customs = CustomModes.SEEDS
        val main = HermesPins.mainRefs(HermesPins.parseRefs("FIX,c:seed-mon,SHORTER", customs), AppProfile.DEFAULT)
        val more = HermesPins.moreRefs(main, customs)
        assertEquals(HermesMode.pinnable.size + customs.size, main.size + more.size)
        assertTrue(more.any { it.key == "c:seed-supplier" })
        assertFalse(more.any { it.key == "c:seed-mon" })
        assertEquals(HermesMode.REPLY, HermesPins.mainRefs(HermesPins.parseRefs(null, customs), AppProfile.WHATSAPP).first().builtin)
    }

    @Test fun requestBodyForCustomUsesCustomModeAndCappedInstruction() {
        val m = CustomMode("z", "Long", "q".repeat(5000))
        val o = Json.parseToJsonElement(HermesClient.requestBody("hello", ModeRef.Custom(m))).jsonObject
        assertEquals("custom", o["mode"]!!.jsonPrimitive.content)
        assertEquals("hello", o["text"]!!.jsonPrimitive.content)
        assertEquals(CustomModes.MAX_INSTRUCTION, o["custom_instruction"]!!.jsonPrimitive.content.length)
    }

    @Test fun requestBodyForBuiltinHasNoInstruction() {
        val o = Json.parseToJsonElement(HermesClient.requestBody("hi", ModeRef.Builtin(HermesMode.FIX))).jsonObject
        assertEquals("fix", o["mode"]!!.jsonPrimitive.content)
        assertFalse("custom_instruction" in o)
    }
}
