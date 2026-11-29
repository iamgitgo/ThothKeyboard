// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode

/**
 * v2 build B (Gboard-style layout): pure data + logic for the Thoth icon strip and the one-time layout migration.
 * No Android classes here so it can be unit-tested (ThothLayoutTest).
 */
object ThothLayout {
    /** Set once the Gboard-style defaults have been written, so a user's later changes stick. */
    const val MIGRATION_FLAG = "thoth_layout_b_applied"

    /** One icon in the top strip. [label] is only set for the labelled AI button. */
    data class StripItem(val id: String, val code: Int, val description: String, val label: String? = null)

    /** Order matters: Tools, Emoji, Mic (v2c), Snippets, Send, then the labelled AI button, then the ... overflow menu. */
    val ITEMS = listOf(
        StripItem("tools", KeyCode.HERMES_TOOLS, "Tools"),
        StripItem("emoji", KeyCode.EMOJI, "Emoji"),
        StripItem("mic", KeyCode.HERMES_MIC, "Voice typing (dictate)"),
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

    /** Overflow menu entries (page OVERFLOW in [HermesController]); kept here so the list is testable. */
    val OVERFLOW_LABELS = listOf("Ask Isha", "Mac clips", "Send to Mac", "Clipboard", "Settings", "Shortcuts")
}
