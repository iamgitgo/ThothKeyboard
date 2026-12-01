// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Idea System Phase 4 addition: "Pin this note to home". PURE parts (link building / reading, labels, the ARK hand-off).
 *
 * The keyboard sees only the text field, never which note is open, so the note is learned from Obsidian's own files on the
 * LAUNCHER side (ARK Hermes reads `.obsidian/workspace-mobile.json` through its folder grant) or from a link Amit copied with
 * Obsidian's "Copy Obsidian URL". Thoth never reads or writes the vault.
 */
object ThothPinNote {
    const val ARK_PACKAGE = "org.arkikeskus.launcher.hermes"
    const val ARK_ACTION = "org.arkikeskus.launcher.hermes.NOTE_PIN"
    /** ARK's Pin note screen extras (see ArkLauncher NotePinActivity). */
    const val EXTRA_PRESELECT_OPEN = "preselect_open"
    const val EXTRA_ICON = "as_icon"
    const val EXTRA_SHARED_TEXT = "shared_text"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    private fun dec(s: String) = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { s }

    /** obsidian://open?vault=NAME&file=PATH (no .md, url-encoded; slashes are %2F as Obsidian writes them). */
    fun openUri(vault: String, path: String): String =
        "obsidian://open?vault=${enc(vault)}&file=${enc(path.removeSuffix(".md").trim('/'))}"

    data class NoteRef(val vault: String, val file: String) {
        val title: String get() = file.substringAfterLast('/')
    }

    private val URL = Regex("""obsidian://open\?\S+""")

    /** Reads an obsidian://open link out of [text] (the clipboard after "Copy Obsidian URL"). Null when there is none. */
    fun parseOpenUrl(text: String?): NoteRef? {
        val url = URL.find(text.orEmpty())?.value ?: return null
        val map = HashMap<String, String>()
        for (kv in url.substringAfter('?').split('&')) {
            val k = kv.substringBefore('=')
            if (k.isNotEmpty()) map[k] = dec(kv.substringAfter('=', ""))
        }
        val vault = map["vault"]?.takeIf { it.isNotBlank() } ?: return null
        val file = map["file"]?.takeIf { it.isNotBlank() }?.removeSuffix(".md")?.trim('/') ?: return null
        return NoteRef(vault, file)
    }

    /** Shortcut label = the note title (short label is cut to 24 chars by the system launcher, the long label keeps all). */
    fun label(ref: NoteRef) = ref.title.ifBlank { "Note" }

    /** Same id scheme ARK's NotePinner uses, so pinning the same note twice never makes two shortcuts. */
    fun shortcutId(ref: NoteRef) = "note-v2:${ref.vault}:${ref.file}"

    /** Is [text] only a link we can pin (nothing else around it)? Used to decide whether the clipboard counts as 'a copied link'. */
    fun looksLikeLink(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        return t.startsWith("obsidian://open?") && t.none { it.isWhitespace() } && parseOpenUrl(t) != null
    }
}
