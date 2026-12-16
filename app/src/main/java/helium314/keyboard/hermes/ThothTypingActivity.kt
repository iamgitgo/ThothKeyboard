// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar

/** Thoth G: the "Typing" settings page. Every typing-comfort feature has its own switch (saved the moment you tap it). */
class ThothTypingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, pad, 0, 4) }
        col.addView(TextView(this).apply { text = "Typing"; textSize = 24f })
        col.addView(TextView(this).apply {
            text = "Typing comfort. Everything here runs on the phone: no network, nothing typed is stored or logged."
            setPadding(0, 8, 0, 0)
        })

        // Key height (12-16): the same two sizes as the hold ?123 > Height bar: apps without a row, apps with a row. Steps of 5%.
        col.addView(label("Key height"))
        listOf(false to "Apps without a row", true to "Apps with a row").forEach { (withRow, title) ->
            val pct = TextView(this).apply { textSize = 16f; setPadding(pad, 0, pad, 0); tag = "height_pct_$withRow" }
            fun show() { pct.text = "${ThothHeight.percent(ThothHeightGlue.get(this@ThothTypingActivity, withRow))}%" }
            fun edit(f: () -> Unit) { f(); ThothAppRows.refresh(this); show() }
            show()
            col.addView(TextView(this).apply { text = title; textSize = 13f })
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                addView(Button(context).apply { text = "\u2212"; tag = "height_minus_$withRow"; setOnClickListener { edit { val c = ThothHeightGlue.get(context, withRow); if (ThothHeight.canStep(c, -1)) ThothHeightGlue.set(context, withRow, ThothHeight.step(c, -1)) } } })
                addView(pct)
                addView(Button(context).apply { text = "+"; tag = "height_plus_$withRow"; setOnClickListener { edit { val c = ThothHeightGlue.get(context, withRow); if (ThothHeight.canStep(c, 1)) ThothHeightGlue.set(context, withRow, ThothHeight.step(c, 1)) } } })
                addView(Button(context).apply { text = "Reset"; tag = "height_reset_$withRow"; setOnClickListener { edit { ThothHeightGlue.reset(context, withRow) } } })
            })
        }
        col.addView(TextView(this).apply {
            text = "Same bar as hold ?123 > Height. Taller keys help swipe typing. Row apps (Chrome, WhatsApp...) keep their own size; it follows the no-row size until you change it. Applies at the next field."
            textSize = 13f; setPadding(0, 4, 0, 0)
        })

        for (o in ThothTyping.Opt.entries) {
            col.addView(CheckBox(this).apply {
                text = o.title; textSize = 16f; isChecked = ThothTyping.isOn(context, o)
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, on -> ThothTyping.set(context, o, on) }
            })
            col.addView(TextView(this).apply { text = o.help; textSize = 13f; setPadding(pad + 8, 0, 0, 4) })
        }

        col.addView(label("Text shortcuts \u2014 one per line: key = text  (\\n = new line, {date} and {time} work). Type the key, then ; or space."))
        val shortcuts = EditText(this).apply {
            setText(ThothTyping.shortcutsRaw(context))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5; gravity = android.view.Gravity.TOP
        }
        col.addView(shortcuts)

        col.addView(label("Date format for smart dates and {date} (Java pattern, e.g. EEE, MMM d, yyyy  or  dd/MM/yyyy)"))
        val fmt = EditText(this).apply { setText(ThothTyping.dateFormat(context)); setSingleLine() }
        col.addView(fmt)
        val preview = TextView(this).apply { textSize = 13f }
        fun showPreview() { preview.text = "Today looks like: " + ThothSmartDates.format(Calendar.getInstance(), fmt.text.toString().ifBlank { ThothSmartDates.DEFAULT_FORMAT }) }
        showPreview(); col.addView(preview)

        col.addView(Button(this).apply {
            text = "Add starter snippet folders (Suppliers, Brand, Personal)"
            setOnClickListener {
                val now = HermesSnippets.raw(context); val next = HermesSnippets.withStarterFolders(now)
                status(if (next == now) "Your snippets already have folders." else { HermesSnippets.save(context, next); "Starter folders added to your snippets list." })
            }
        })
        col.addView(TextView(this).apply {
            text = "Snippet folders: put a line like  ## Suppliers  above the snippets that belong to it (edit snippets on the main Thoth Keyboard page). " +
                "Snippet variables: {date} and {time} fill in today's date / the time and are still tap-through stops; {name}, {qty} and any other {word} are blanks you type over."
            textSize = 13f; setPadding(0, 8, 0, 0)
        })

        col.addView(label("Clipboard"))
        col.addView(TextView(this).apply {
            text = "Pin a clip in the clipboard panel (pin icon) and it stays when you clear. Unpinned clips flagged sensitive (by Android, or copied in a password manager) are wiped after 60 seconds."
            textSize = 13f
        })
        col.addView(Button(this).apply {
            text = "Clear clipboard history (pinned stay)"
            setOnClickListener { ThothClip.clearAll(context, includePinned = false); status("Cleared. Pinned clips kept.") }
        })
        var armed = false
        col.addView(Button(this).apply {
            text = "Clear EVERYTHING incl. pinned"
            setOnClickListener {
                if (!armed) { armed = true; text = "Tap again to delete pinned clips too"; return@setOnClickListener }
                armed = false; text = "Clear EVERYTHING incl. pinned"
                ThothClip.clearAll(context, includePinned = true); status("Clipboard history and pins cleared.")
            }
        })

        statusView = TextView(this).apply { setPadding(0, pad, 0, 0) }
        col.addView(Button(this).apply {
            text = "Save"
            setOnClickListener {
                ThothTyping.setShortcutsRaw(context, shortcuts.text.toString())
                ThothTyping.setDateFormat(context, fmt.text.toString().ifBlank { ThothSmartDates.DEFAULT_FORMAT })
                showPreview()
                val n = ThothShortcuts.parse(shortcuts.text.toString()).size
                status("Saved. $n shortcut${if (n == 1) "" else "s"}.")
            }
        })
        col.addView(statusView)
        setContentView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
    }

    private lateinit var statusView: TextView
    private fun status(t: String) { statusView.text = t }
}
