// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode

/**
 * v2 build B (Gboard-style layout): pure data + logic for the Thoth icon strip and the one-time layout migrations.
 * No Android classes here so it can be unit-tested (ThothLayoutTest).
 *
 * Layout tweak 11-29: the mic icon left the strip (the big bottom-row mic is the only mic key now); its place, second
 * after Emoji, is the configurable "Top strip slot" (default Clipboard).
 */
object ThothLayout {
    /** Set once the Gboard-style defaults have been written, so a user's later changes stick. */
    const val MIGRATION_FLAG = "thoth_layout_b_applied"
    /** Set once the top-strip slot default has been written (layout tweak 11-29). */
    const val SLOT_MIGRATION_FLAG = "thoth_slot_applied"
    /** Preference key (hermes_ai prefs) holding the chosen [StripSlot] id. */
    const val SLOT_PREF = "strip_slot"

    /** What the second strip icon does. [id] is stored, [title] is shown in Settings, [description] is the icon's TalkBack name. */
    enum class StripSlot(val id: String, val title: String, val description: String) {
        CLIPBOARD("clipboard", "Clipboard (pinned clips first)", "Clipboard"),
        CAPTURE("capture", "Quick capture", "Quick capture"),
        TRANSLATE("translate", "Translate copied", "Translate copied text"),
        SELECTION("selection", "Selection row", "Selection row"),
        REMIND("remind", "Remind me", "Remind me"),
        IDEA("idea", "Idea capture", "Save an idea");

        companion object {
            val DEFAULT = CLIPBOARD
            fun fromId(id: String?): StripSlot = entries.firstOrNull { it.id == id } ?: DEFAULT
        }
    }

    /** One icon in the top strip. [label] is only set for the labelled AI button. */
    data class StripItem(val id: String, val code: Int, val description: String, val label: String? = null)

    /** Order matters: Tools, Emoji, the configurable slot, Snippets, Send, then the labelled AI button, then the ... overflow menu. */
    val ITEMS = listOf(
        StripItem("tools", KeyCode.HERMES_TOOLS, "Tools"),
        StripItem("emoji", KeyCode.EMOJI, "Emoji"),
        StripItem("slot", KeyCode.HERMES_SLOT, StripSlot.DEFAULT.description),
        StripItem("snippets", KeyCode.HERMES_SNIPPETS, "Snippets"),
        StripItem("send", KeyCode.HERMES_SEND, "Send"),
        StripItem("ai", KeyCode.HERMES_AI, "AI", label = "AI"),
        StripItem("menu", KeyCode.HERMES_MENU, "More"),
    )

    /** Long-press tooltip text; same as the content description so TalkBack and the tooltip agree. */
    fun tooltip(item: StripItem) = item.description

    // preference keys written by the migration (same names as in Settings.java)
    private const val PREF_TOOLBAR_MODE = "toolbar_mode"
    private const val PREF_PINNED_TOOLBAR_KEYS = "pinned_toolbar_keys"
    private const val PREF_SHOW_EMOJI_KEY = "show_emoji_key"

    /**
     * What to write into the preferences on the first start of this build (fresh install or update):
     * suggestions row only (the icon strip is our own view), nothing pinned beside the suggestions, emoji key on.
     * Everything else (theme, number row, token, snippets...) is left alone. Empty when already applied.
     */
    fun migrationEdits(alreadyApplied: Boolean, pinnedDefault: String): Map<String, Any> =
        if (alreadyApplied) emptyMap()
        else mapOf(
            PREF_TOOLBAR_MODE to "SUGGESTION_STRIP",
            PREF_PINNED_TOOLBAR_KEYS to pinnedDefault,
            PREF_SHOW_EMOJI_KEY to true,
            MIGRATION_FLAG to true,
        )

    /**
     * One-time slot migration for installs that had the mic icon in the strip: Clipboard takes the place, once.
     * Only the slot key and its own flag are written; the toolbar mode, pinned keys, emoji flag and every other
     * strip choice stay as they are. An already chosen slot (a known id) is kept; the flag is still set.
     */
    fun slotMigrationEdits(alreadyApplied: Boolean, currentSlot: String?): Map<String, Any> =
        if (alreadyApplied) emptyMap()
        else buildMap {
            if (StripSlot.entries.none { it.id == currentSlot }) put(SLOT_PREF, StripSlot.DEFAULT.id)
            put(SLOT_MIGRATION_FLAG, true)
        }

    /** Overflow menu entries (page OVERFLOW in [HermesController]); kept here so the list is testable. */
    val OVERFLOW_LABELS = listOf("Ask Isha", "Mac clips", "Send to Mac", "Clipboard", "Settings", "Shortcuts")

    // ---- bottom row proportions (functional_keys.json, alphabet state); width = share of the keyboard width, letter key = 0.1 ----
    const val LETTER_KEY_WIDTH = 0.1
    const val BOTTOM_SYMBOLS_WIDTH = 0.15
    const val BOTTOM_COMMA_WIDTH = 0.1
    const val BOTTOM_PERIOD_WIDTH = 0.1
    const val BOTTOM_MIC_WIDTH = 0.15 // 1.5 x a letter key
    const val BOTTOM_ENTER_WIDTH = 0.12

    /** Width left for the space bar after the fixed keys. */
    fun spaceWidth() = 1.0 - (BOTTOM_SYMBOLS_WIDTH + BOTTOM_COMMA_WIDTH + BOTTOM_PERIOD_WIDTH + BOTTOM_MIC_WIDTH + BOTTOM_ENTER_WIDTH)
}
