// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Idea System Phase 4: the starter set, blank parsing, proposals, the sealed store and export / import. */
class ThothTemplatesTest {
    // ---------------------------------------------------------------- starter set

    @Test fun nineStartersWithTheRequestedNames() {
        assertEquals(
            listOf("Idea card", "Meeting notes", "Supplier quote comparison", "Product concept", "Decision (why and next)",
                "Sample review", "Influencer brief", "Content or ad script", "Daily check-in"),
            ThothTemplates.STARTERS.map { it.name })
        assertEquals(9, ThothTemplates.STARTERS.map { it.id }.toSet().size)
        assertTrue(ThothTemplates.STARTERS.all { it.builtin })
    }

    @Test fun startersAreCleanPlainMarkdown() {
        for (t in ThothTemplates.STARTERS) {
            assertEquals(emptyList(), ThothTemplates.problems(t.body), t.name) // no angle brackets, no %% blocks
            assertTrue(t.body.startsWith("# "), "${t.name} starts with a heading")
            assertTrue(t.body.length < 1200, "${t.name} is short")
            assertTrue(ThothTemplates.stops(t.body) >= 4, "${t.name} has tap-through blanks")
            assertFalse(t.body.contains("\t"), t.name)
        }
    }

    @Test fun everyBlankIsAValidSnippetBlank() {
        // the snippet fill-in system finds a blank with {1..30 chars}: a label that is longer would silently not be a stop
        for (t in ThothTemplates.STARTERS) {
            val braces = Regex("""\{[^{}\n]*\}""").findAll(t.body).map { it.value }.toList()
            for (b in braces) assertTrue(b.length in 3..32, "${t.name}: $b")
            assertEquals(braces.size, ThothTemplates.stops(t.body), t.name)
            assertEquals(braces.size, braces.count { HermesSnippets.hasBlanks(it) })
        }
    }

    @Test fun startersUseAmitsRealContext() {
        val all = ThothTemplates.STARTERS.joinToString("\n") { it.body }
        assertTrue("MON FRAGRANCE" in all)
        assertTrue("100ml" in all)
        assertTrue("Beauty Influencers" in ThothTemplates.STARTERS.first { it.name == "Influencer brief" }.body)
        assertTrue("- [ ]" in ThothTemplates.STARTERS.first { it.name == "Sample review" }.body)
    }

    @Test fun dateAndTimeBlanksArePrefilledLikeSnippets() {
        val t = ThothTemplates.STARTERS.first { it.name == "Meeting notes" }
        val (body, filled) = ThothSnippetText.prefill(t.body, "2026-12-01", "2:05 PM")
        assertEquals(listOf("2026-12-01", "2:05 PM"), filled)
        assertTrue("{date}" !in body && "{time}" !in body)
        assertTrue("Date: 2026-12-01 2:05 PM" in body)
    }

    @Test fun blankParsing() {
        assertEquals(listOf("x", "y z"), ThothTemplates.blanks("a {x} b {y z}"))
        assertEquals(0, ThothTemplates.stops("no braces { open"))
        assertEquals(0, ThothTemplates.stops("{" + "a".repeat(31) + "}"))      // too long to be a blank
        assertEquals(1, ThothTemplates.stops("{" + "a".repeat(30) + "}"))
        assertEquals(0, ThothTemplates.stops("{}"))                           // empty is not a blank
        assertEquals(0, ThothTemplates.stops("{multi\nline}"))
    }

    // ---------------------------------------------------------------- names

    @Test fun nameSuggestionAndUniqueness() {
        assertEquals("Meeting notes", ThothTemplates.suggestName("# Meeting notes\nbody"))
        assertEquals("buy samples from Ruchi", ThothTemplates.suggestName("- [ ] buy samples from Ruchi today please"))
        assertEquals("xylophone order for friday", ThothTemplates.suggestName("xylophone order for friday now")) // a leading x is not a checkbox
        assertEquals("New template", ThothTemplates.suggestName("   \n\n"))
        assertEquals("Idea card 2", ThothTemplates.uniqueName("Idea card", listOf("Idea card")))
        assertEquals("idea card 3", ThothTemplates.uniqueName("idea card", listOf("Idea card", "Idea card 2")))
        assertEquals(ThothTemplates.MAX_NAME, ThothTemplates.cleanName("x".repeat(100)).length)
    }

    // ---------------------------------------------------------------- proposing blanks

    @Test fun rulesTurnDatesTimesAmountsQuantitiesAndNamesIntoBlanks() {
        val text = "Hi Sam, call at 10:30 AM on 2026-12-01 for 500 pcs at \$45.50 each, mail sam@acme.com"
        val p = ThothTemplates.proposeByRules(text)
        for (label in listOf("{name}", "{time}", "{date}", "{qty}", "{amount}", "{email}")) assertTrue(label in p, "$label in $p")
        assertTrue(ThothTemplates.verifyProposal(text, p), p) // the proposal is the text with spans swapped, nothing else
    }

    @Test fun rulesLeaveATextWithNothingToReplaceAlone() = assertEquals("just words here", ThothTemplates.proposeByRules("just words here"))

    @Test fun repeatedLabelsGetNumbers() {
        val p = ThothTemplates.proposeByRules("on 2026-12-01 and 2026-12-05")
        assertEquals("on {date} and {date 2}", p)
    }

    @Test fun verifyAcceptsOnlyBlankSwapsNeverRewording() {
        val o = "Hi Sam, price 100 USD."
        assertTrue(ThothTemplates.verifyProposal(o, "Hi {name}, price {amount}."))
        assertTrue(ThothTemplates.verifyProposal(o, "{greeting} Sam, price 100 USD."))
        assertTrue(ThothTemplates.verifyProposal(o, "Hi Sam, price 100 {currency}."))
        assertFalse(ThothTemplates.verifyProposal(o, "Hello {name}, price {amount}."))        // reworded
        assertFalse(ThothTemplates.verifyProposal(o, "Hi {name}, the price {amount}."))       // added a word
        assertFalse(ThothTemplates.verifyProposal(o, "Hi Sam, price 100 USD."))               // no blank at all
        assertFalse(ThothTemplates.verifyProposal(o, "Hi {a}{b}, price 100 USD."))            // blanks touching = empty span
        assertFalse(ThothTemplates.verifyProposal(o, "{name}"))                               // swallowed the text
        assertFalse(ThothTemplates.verifyProposal(o, "Hi {name}, price {amount}. Thanks!"))   // added text at the end
        assertFalse(ThothTemplates.verifyProposal(o, "Hi {name}, price {amount}.<b>"))        // angle brackets
        assertFalse(ThothTemplates.verifyProposal(o, "Hi {this label is way too long to be a blank at all}, price 100 USD."))
        assertFalse(ThothTemplates.verifyProposal(o, "price {amount}, Hi Sam."))              // reordered
    }

    @Test fun verifyKeepsLineBreaksAndHeadings() {
        val o = "# Call with Ruchi\n- [ ] send 200 pcs\n"
        assertTrue(ThothTemplates.verifyProposal(o, "# Call with {person}\n- [ ] send {qty}\n"))
        assertFalse(ThothTemplates.verifyProposal(o, "# Call with {person} - [ ] send {qty}\n"))
    }

    @Test fun cleanProposalStripsCodeFences() = assertEquals("a {b}", ThothTemplates.cleanProposal("```\na {b}\n```"))

    // ---------------------------------------------------------------- sealed store

    private class Mem : ThothIdea.Storage {
        val files = LinkedHashMap<String, ByteArray>()
        override fun names() = files.keys.toList()
        override fun read(name: String) = files[name]
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes }
        override fun delete(name: String) { files.remove(name) }
    }

    private class Xor(var refuse: Boolean = false) : ThothIdea.Crypto {
        override fun seal(plain: ByteArray): ByteArray? = if (refuse) null else byteArrayOf(1) + plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun open(sealed: ByteArray): ByteArray? = if (sealed.isEmpty() || sealed[0] != 1.toByte()) null else sealed.drop(1).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    private var n = 0
    private fun id() = "id${n++}"

    @Test fun storeIsSealedAndRoundTrips() {
        val mem = Mem(); val s = ThothTemplates.Store(mem, Xor())
        assertEquals(emptyList(), s.read())
        val a = assertNotNull(s.add("Supplier call", "# Call {supplier}\n- [ ] ask {price}", { id() }))
        assertEquals("Supplier call", a.name)
        assertEquals(listOf(a), s.read())
        val raw = String(mem.files.values.single(), Charsets.ISO_8859_1)
        assertFalse("Supplier" in raw || "supplier" in raw, "the file on disk holds no readable template text")
    }

    @Test fun storeRefusesToWriteWhenTheKeystoreRefuses() {
        val mem = Mem(); val s = ThothTemplates.Store(mem, Xor(refuse = true))
        assertNull(s.add("x", "a {b}", { id() }))
        assertTrue(mem.files.isEmpty(), "never plain text")
    }

    @Test fun storeNamesStayUniqueAndCapped() {
        val s = ThothTemplates.Store(Mem(), Xor())
        val a = assertNotNull(s.add("Idea card", "a {b}", { id() }))       // clashes with a starter name
        assertEquals("Idea card 2", a.name)
        val b = assertNotNull(s.add("Mine", "x {y}", { id() })); val c = assertNotNull(s.add("Mine", "x {y}", { id() }))
        assertEquals(listOf("Mine", "Mine 2"), listOf(b.name, c.name))
        repeat(ThothTemplates.MAX_USER) { s.add("T$it", "t", { id() }) }
        assertEquals(ThothTemplates.MAX_USER, s.read().size)
        assertNull(s.add("one too many", "t", { id() }))
    }

    @Test fun storeUpdateAndRemove() {
        val s = ThothTemplates.Store(Mem(), Xor())
        val a = assertNotNull(s.add("A", "one {x}", { id() }))
        assertTrue(s.update(a.id, "A renamed", "two {y}"))
        assertEquals("A renamed", s.read().single().name)
        assertFalse(s.update("nope", "x", "y"))
        assertFalse(s.update(a.id, "A", "   "))                       // empty text refused
        assertTrue(s.remove(a.id)); assertFalse(s.remove(a.id))
        assertEquals(emptyList(), s.read())
    }

    @Test fun userTemplatesMayHoldQuotesAndCallouts() {
        val s = ThothTemplates.Store(Mem(), Xor())
        assertNotNull(s.add("Quote", "> [!note] {title}\n> {body}", { id() }))
    }

    @Test fun aDamagedFileReadsAsEmptyNotACrash() {
        val mem = Mem(); val s = ThothTemplates.Store(mem, Xor())
        mem.files["templates.v1"] = byteArrayOf(9, 9, 9)
        assertEquals(emptyList(), s.read())
        assertEquals(emptyList(), ThothTemplates.parse("not json"))
    }

    // ---------------------------------------------------------------- export / import

    @Test fun exportImportRoundTrip() {
        val list = listOf(ThothTemplates.Template("1", "Supplier call", "# Call {supplier}\n- [ ] ask {price}"), ThothTemplates.Template("2", "Two", "x {y}\n\nz"))
        val text = ThothTemplates.exportText(list)
        assertTrue(text.startsWith("THOTH TEMPLATES v1\n"))
        val imp = ThothTemplates.parseImport(text)
        assertEquals(0, imp.skipped)
        assertEquals(listOf("Supplier call" to "# Call {supplier}\n- [ ] ask {price}", "Two" to "x {y}\n\nz"), imp.templates)
    }

    @Test fun importIgnoresForeignFilesAndSkipsEmptyBodies() {
        assertEquals(0, ThothTemplates.parseImport("hello\n=== A\nbody").templates.size) // no header = not ours
        val imp = ThothTemplates.parseImport("THOTH TEMPLATES v1\n=== Empty\n\n=== Good\nbody {x}\n")
        assertEquals(1, imp.skipped)
        assertEquals(listOf("Good" to "body {x}"), imp.templates)
    }

    @Test fun importAddsAndRenamesClashes() {
        val s = ThothTemplates.Store(Mem(), Xor())
        s.add("Same", "one {a}", { id() })
        val added = ThothTemplates.importInto(s, ThothTemplates.Imported(listOf("Same" to "two {b}", "New" to "three {c}"), 0))
        assertEquals(2, added)
        assertEquals(listOf("Same", "Same 2", "New"), s.read().map { it.name })
    }

    @Test fun panelListsMineFirstThenStarters() {
        val mine = listOf(ThothTemplates.Template("u1", "Mine", "x {y}"))
        assertEquals("Mine", ThothTemplates.all(mine).first().name)
        assertEquals(10, ThothTemplates.all(mine).size)
    }
}
