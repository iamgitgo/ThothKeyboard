// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Idea System Phase 4: building and reading obsidian://open links for "Pin this note to home". */
class ThothPinNoteTest {
    @Test fun openUriIsEncodedWithoutMdAndWithEncodedSlashes() {
        assertEquals("obsidian://open?vault=MainSync&file=_Notes%20System%2FIdeas%20Dashboard",
            ThothPinNote.openUri("MainSync", "_Notes System/Ideas Dashboard.md"))
        assertEquals("obsidian://open?vault=Agent%20Log&file=TESTONLY%2FTest%20%231%20%26%20more",
            ThothPinNote.openUri("Agent Log", "/TESTONLY/Test #1 & more.md"))
    }

    @Test fun roundTripThroughParse() {
        for (path in listOf("A/B C/d e", "plain", "Ünï/çode ñote", "50% off + more", "x&y=z")) {
            val ref = ThothPinNote.parseOpenUrl(ThothPinNote.openUri("My Vault", path))
            assertEquals(ThothPinNote.NoteRef("My Vault", path), ref, path)
        }
    }

    @Test fun parseReadsACopiedLinkFromSurroundingText() {
        val ref = ThothPinNote.parseOpenUrl("see obsidian://open?vault=MainSync&file=Projects%2FIdea%20System.md thanks")
        assertEquals(ThothPinNote.NoteRef("MainSync", "Projects/Idea System"), ref)
        assertEquals("Idea System", ref!!.title)
    }

    @Test fun parseRefusesLinksWithoutVaultOrFile() {
        assertNull(ThothPinNote.parseOpenUrl(null))
        assertNull(ThothPinNote.parseOpenUrl("https://example.com"))
        assertNull(ThothPinNote.parseOpenUrl("obsidian://open?vault=MainSync"))
        assertNull(ThothPinNote.parseOpenUrl("obsidian://open?file=x"))
        assertNull(ThothPinNote.parseOpenUrl("obsidian://new?vault=A&file=B"))   // only open links are pinned
    }

    @Test fun onlyAPureLinkCountsAsACopiedLink() {
        assertTrue(ThothPinNote.looksLikeLink("obsidian://open?vault=A&file=B"))
        assertTrue(ThothPinNote.looksLikeLink("  obsidian://open?vault=A&file=B\n"))
        assertFalse(ThothPinNote.looksLikeLink("my shopping list obsidian://open?vault=A&file=B"))
        assertFalse(ThothPinNote.looksLikeLink("pasta recipe"))
        assertFalse(ThothPinNote.looksLikeLink(null))
    }

    @Test fun labelAndShortcutIdMatchArksScheme() {
        val ref = ThothPinNote.NoteRef("MainSync", "Folder/My Note")
        assertEquals("My Note", ThothPinNote.label(ref))
        assertEquals("note-v2:MainSync:Folder/My Note", ThothPinNote.shortcutId(ref))   // same id as ARK's NotePinner: no duplicates
        assertEquals("Note", ThothPinNote.label(ThothPinNote.NoteRef("V", "dir/")))
    }

    @Test fun arkHandOffNames() {
        assertEquals("org.arkikeskus.launcher.hermes", ThothPinNote.ARK_PACKAGE)
        assertEquals("org.arkikeskus.launcher.hermes.NOTE_PIN", ThothPinNote.ARK_ACTION)
    }
}
