// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.InputConnection

/**
 * Idea System Phase 4: the thin Android glue for the Obsidian helper row. All the thinking is in [ThothObsidianEdit] (pure).
 * Everything goes through the InputConnection of the focused note, on a tap; nothing is read from or written to the vault.
 */
object ThothObsidian {
    private const val PREF = "obsidian_row"
    private val main = Handler(Looper.getMainLooper())

    /** Setting "Obsidian helper row" (default ON). The row only ever shows when the focused app is md.obsidian. */
    fun rowOn(c: Context): Boolean = c.applicationContext.getSharedPreferences("hermes_ai", Context.MODE_PRIVATE).getBoolean(PREF, true)
    fun setRowOn(c: Context, on: Boolean) = c.applicationContext.getSharedPreferences("hermes_ai", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()

    /** Text around the cursor as the editor reports it; null when the field gives nothing back. */
    fun readCtx(ic: InputConnection): ObsCtx? = try {
        val w = ThothObsidianEdit.WINDOW
        val before = ic.getTextBeforeCursor(w, 0)?.toString() ?: return null
        val sel = ic.getSelectedText(0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(w, 0)?.toString() ?: ""
        ObsCtx(before, sel, after, w)
    } catch (_: Exception) { null }

    /**
     * Applies one edit. When the edit opens a pair, Obsidian's own auto-close is detected a moment later and the closer is
     * only typed if Obsidian did not already add it (so `[[ ]]` never grows extra brackets).
     * [done] gets a short status line.
     */
    fun apply(ic: InputConnection, c: ObsCtx, e: ObsEdit, done: (String) -> Unit) {
        try { ic.finishComposingText() } catch (_: Exception) {} // HeliBoard re-composes the word at the cursor after every move; a commit would replace it
        e.prefix?.let { applyPrefix(ic, it, done); return }
        if (e.delBefore > 0 || e.delAfter > 0) { applyRewrite(ic, c, e, done); return }
        ic.beginBatchEdit()
        try {
            ic.commitText(e.left, 1)
            if (e.right.isNotEmpty() && e.autoCloser == null) ic.commitText(e.right, 0)
        } finally { ic.endBatchEdit() }
        val closer = e.autoCloser
        if (closer == null) { done("Done"); return }
        // Obsidian (CodeMirror) closes brackets after the DOM change, so look again after a short moment.
        main.postDelayed({
            val w = ThothObsidianEdit.WINDOW
            val afterNow = try { ic.getTextAfterCursor(w, 0)?.toString() } catch (_: Exception) { null }
            if (afterNow == null) { done("Done"); return@postDelayed }
            if (ThothObsidianEdit.needsCloser(c.after, afterNow, closer)) {
                try { ic.finishComposingText(); ic.commitText(e.right, 0) } catch (_: Exception) {}
                done("Done")
            } else done("Done (Obsidian had closed it)")
        }, CLOSE_CHECK_MS)
    }

    const val CLOSE_CHECK_MS = 140L

    /**
     * An edit that removes existing text (line tools, task / quote / indent). Obsidian's editor does not always count characters
     * the way deleteSurroundingText expects (tab indents, widgets), so the range is SELECTED with the editor's own absolute
     * offsets, checked against the text we read, and only then replaced. If the text at those offsets is not exactly what we
     * read, nothing is changed.
     */
    private fun applyRewrite(ic: InputConnection, c: ObsCtx, e: ObsEdit, done: (String) -> Unit) {
        val ex = try { ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) } catch (_: Exception) { null }
        val txt = ex?.text?.toString()
        if (ex == null || txt == null) { done("This field can't do line edits"); return }
        val a = ex.startOffset + minOf(ex.selectionStart, ex.selectionEnd)
        val b = ex.startOffset + maxOf(ex.selectionStart, ex.selectionEnd)
        val from = a - e.delBefore; val to = b + e.delAfter
        val expected = c.before.takeLast(e.delBefore) + c.sel + c.after.take(e.delAfter)
        val lo = from - ex.startOffset; val hi = to - ex.startOffset
        if (lo < 0 || hi > txt.length || txt.substring(lo, hi) != expected) { done("Obsidian's text did not line up: nothing was changed"); return }
        ic.beginBatchEdit()
        try {
            ic.setSelection(from, to)
            // ONE commit; the cursor lands before the right part (newCursorPosition counts from the end of the text when > 0)
            ic.commitText(e.left + e.right, 1 - e.right.length)
        } finally { ic.endBatchEdit() }
        done("Done")
    }

    /** In-place change at the line start through the editor's own offsets (extracted text), then the cursor goes back where it was. */
    private fun applyPrefix(ic: InputConnection, p: ObsPrefix, done: (String) -> Unit) {
        val ex = try { ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) } catch (_: Exception) { null }
        if (ex == null) { done("This field can't place the cursor"); return }
        val cursor = ex.startOffset + ex.selectionStart
        val at = cursor - p.headLen + p.skip
        val lo = at - ex.startOffset
        if (at < 0 || lo < 0 || lo + p.oldLen > (ex.text?.length ?: 0) || ex.text!!.substring(lo, lo + p.oldLen) != p.old) { done("Obsidian's text did not line up: nothing was changed"); return }
        ic.beginBatchEdit()
        try {
            ic.setSelection(at, at + p.oldLen)
            ic.commitText(p.new, 1)
            val back = cursor + p.new.length - p.oldLen
            ic.setSelection(back, back)
        } finally { ic.endBatchEdit() }
        done("Done")
    }

    /**
     * setSelection with a check. A rendered Obsidian note counts hidden marks (heading #, checkbox, link brackets) in its own
     * index space, so the extracted-text offsets can be a character or two off (seen on the S26: the blank "{idea title}" came
     * back as U+FFFC + "{idea title"). The wanted text is compared with what the field says is selected and the range is
     * nudged by a few characters until they match. Plain fields match on the first try and never move.
     */
    fun selectChecked(ic: InputConnection, from: Int, to: Int, want: String) {
        ic.setSelection(from, to)
        fun selected() = ic.getSelectedText(0)?.toString()
        if (selected() == want) return
        for (d in intArrayOf(1, -1, 2, -2, 3, -3, 4, -4)) {
            if (from + d < 0) continue
            ic.setSelection(from + d, to + d)
            if (selected() == want) return
        }
        ic.setSelection(from, to) // nothing matched: leave the plain range (the status line still names the blank)
    }

    /**
     * Selects [len] chars that start [offset] chars after the cursor, with no absolute position (a WebView editor does not
     * always report one): arrow key presses. Used for the template blanks when the field gives no extracted text.
     */
    fun selectAhead(ic: InputConnection, offset: Int, len: Int, hadSelection: Boolean = false) {
        fun key(code: Int, down: Boolean, meta: Int = 0) =
            ic.sendKeyEvent(KeyEvent(0, 0, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0, meta))
        ic.beginBatchEdit()
        try {
            // with a selection the first arrow press only collapses it to its end (no step)
            repeat(offset + if (hadSelection) 1 else 0) { key(KeyEvent.KEYCODE_DPAD_RIGHT, true); key(KeyEvent.KEYCODE_DPAD_RIGHT, false) }
            key(KeyEvent.KEYCODE_SHIFT_LEFT, true, KeyEvent.META_SHIFT_ON)
            repeat(len) { key(KeyEvent.KEYCODE_DPAD_RIGHT, true, KeyEvent.META_SHIFT_ON); key(KeyEvent.KEYCODE_DPAD_RIGHT, false, KeyEvent.META_SHIFT_ON) }
            key(KeyEvent.KEYCODE_SHIFT_LEFT, false)
        } finally { ic.endBatchEdit() }
    }
}
