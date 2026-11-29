// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThothLayoutTest {
    @Test fun stripOrderIsToolsEmojiMicSnippetsSendAiMenu() {
        assertEquals(listOf("tools", "emoji", "mic", "snippets", "send", "ai", "menu"), ThothLayout.ITEMS.map { it.id })
    }

    @Test fun onlyAiIsLabelled() {
        val labelled = ThothLayout.ITEMS.filter { it.label != null }
        assertEquals(listOf("ai"), labelled.map { it.id })
        assertEquals("AI", labelled.single().label)
    }

    @Test fun everyItemHasDescriptionAndTooltip() {
        ThothLayout.ITEMS.forEach {
            assertTrue(it.description.isNotBlank(), it.id)
            assertEquals(it.description, ThothLayout.tooltip(it))
        }
    }

    @Test fun emojiIconUsesTheBuiltInEmojiCode() {
        assertEquals(KeyCode.EMOJI, ThothLayout.ITEMS.first { it.id == "emoji" }.code)
        assertEquals(KeyCode.HERMES_AI, ThothLayout.ITEMS.first { it.id == "ai" }.code)
    }

    @Test fun codesAreUnique() {
        assertEquals(ThothLayout.ITEMS.size, ThothLayout.ITEMS.map { it.code }.toSet().size)
    }

    @Test fun migrationWritesStripDefaultsOnce() {
        val first = ThothLayout.migrationEdits(false, "AI,false")
        assertEquals("SUGGESTION_STRIP", first["toolbar_mode"])
        assertEquals("AI,false", first["pinned_toolbar_keys"])
        assertEquals(true, first["show_emoji_key"])
        assertEquals(true, first[ThothLayout.MIGRATION_FLAG])
        assertTrue(ThothLayout.migrationEdits(true, "x").isEmpty())
    }

    @Test fun migrationNeverTouchesTokenOrOtherSettings() {
        val keys = ThothLayout.migrationEdits(false, "x").keys
        assertEquals(setOf("toolbar_mode", "pinned_toolbar_keys", "show_emoji_key", ThothLayout.MIGRATION_FLAG), keys)
    }

    @Test fun overflowHasTheDocumentedEntries() {
        assertEquals(listOf("Ask Isha", "Mac clips", "Send to Mac", "Clipboard", "Settings", "Shortcuts"), ThothLayout.OVERFLOW_LABELS)
    }
}

class ThothMicPlacementTest {
    @Test fun micIsRightAfterEmojiAndHasItsOwnCode() {
        val ids = ThothLayout.ITEMS.map { it.id }
        assertEquals(ids.indexOf("emoji") + 1, ids.indexOf("mic"))
        assertEquals(KeyCode.HERMES_MIC, ThothLayout.ITEMS.first { it.id == "mic" }.code)
    }

    @Test fun micIsNeverConfusedWithAskIsha() {
        assertTrue(ThothLayout.ITEMS.none { it.description.contains("Isha", ignoreCase = true) })
        assertTrue(ThothLayout.OVERFLOW_LABELS.contains("Ask Isha"))
    }
}
