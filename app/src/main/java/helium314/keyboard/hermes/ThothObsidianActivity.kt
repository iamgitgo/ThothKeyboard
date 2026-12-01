// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Idea System Phase 4: "Obsidian row + templates" page. The switch for the Obsidian helper row, your templates (rename, edit
 * blanks, delete), a waiting draft from "Save selection as template", and export / import as one plain text file.
 * Templates are sealed on the phone; an export is a PLAIN text file that Amit chooses the place for (said on the button).
 */
class ThothObsidianActivity : Activity() {
    private lateinit var col: LinearLayout
    private var editingId: String? = null     // a template being edited ("" = a new one from the draft)
    private var editName: EditText? = null
    private var editBody: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = pad(); setPadding(p, thothTopInset(), p, p) }
        setContentView(ScrollView(this).apply { addView(col) })
        // a draft from "Save selection as template > Edit in app" opens straight in the editor
        ThothTemplatesGlue.draft?.let { editingId = ""; draftName = it.name; draftBody = it.body }
        build()
    }

    private var draftName = ""
    private var draftBody = ""

    private fun pad() = (16 * resources.displayMetrics.density).toInt()
    private fun label(t: String, size: Float = 14f) = TextView(this).apply { text = t; textSize = size; setPadding(0, pad() / 2, 0, 4) }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun build() {
        col.removeAllViews()
        col.addView(TextView(this).apply { text = "Obsidian and templates"; textSize = 24f })

        col.addView(CheckBox(this).apply {
            text = "Obsidian helper row (shows only in Obsidian)"; textSize = 16f
            isChecked = ThothObsidian.rowOn(context)
            setOnCheckedChangeListener { _, on -> ThothObsidian.setRowOn(context, on) }
        })
        col.addView(label("One tap inserts [[ ]], #, a checkbox, headings, bold, italic, code, quote, callout; ticks a task, indents, moves, duplicates or deletes a line; " +
            "stamps today's daily note link or a time bullet; finds a note; inserts a template; pins the open note to the home screen. " +
            "It edits the note you are typing in, only when you tap, and writes nothing else to the vault.", 13f))

        if (editingId != null) { buildEditor(); return }

        col.addView(label("Your templates", 18f))
        val mine = ThothTemplatesGlue.user(this)
        if (mine.isEmpty()) col.addView(label("None yet. Select text in a note and tap Save as template on the Obsidian row (or the selection row), or import a file.", 13f))
        for (t in mine) {
            col.addView(TextView(this).apply { text = t.name + "  (${ThothTemplates.stops(t.body)} blanks)"; textSize = 16f; setPadding(0, pad() / 2, 0, 0) })
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(Button(context).apply { text = "Edit"; setOnClickListener { editingId = t.id; draftName = t.name; draftBody = t.body; build() } })
                var armed = false
                addView(Button(context).apply {
                    text = "Delete"
                    setOnClickListener {
                        if (!armed) { armed = true; text = "Tap again to delete"; return@setOnClickListener }
                        ThothTemplatesGlue.store(context).remove(t.id); build()
                    }
                })
            })
        }

        col.addView(label("Starter set (built in, always there)", 18f))
        col.addView(label(ThothTemplates.STARTERS.joinToString(" , ") { it.name }, 13f))
        col.addView(label("Blanks are written {like this}: the keyboard selects the first one after inserting, and Next blank walks through them. {date} and {time} fill in today's date and the time.", 13f))

        col.addView(label("Export / import", 18f))
        col.addView(Button(this).apply {
            text = "Export my templates to a file (plain text)"
            setOnClickListener {
                if (ThothTemplatesGlue.user(context).isEmpty()) { toast("No templates of your own to export"); return@setOnClickListener }
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_TITLE, "thoth-templates.txt"), REQ_EXPORT)
            }
        })
        col.addView(Button(this).apply {
            text = "Import templates from a file"
            setOnClickListener { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT) }
        })
        col.addView(label("The export is a plain text file in the place you choose (the phone's storage is sealed, the file is not). Import adds templates; a name that exists gets a number.", 13f))
    }

    private fun buildEditor() {
        col.addView(label(if (editingId == "") "New template" else "Edit template", 18f))
        col.addView(label("Name"))
        val n = EditText(this).apply { setText(draftName); setSingleLine() }; editName = n; col.addView(n)
        col.addView(label("Text. Put a blank in curly braces, like {supplier} or {qty}. Plain text and Markdown only."))
        val b = EditText(this).apply {
            setText(draftBody); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 10; gravity = android.view.Gravity.TOP
        }
        editBody = b; col.addView(b)
        val info = TextView(this).apply { textSize = 13f }
        fun refresh() { info.text = "${ThothTemplates.stops(b.text.toString())} blanks" }
        refresh()
        b.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, bf: Int, c: Int) {}
        })
        col.addView(info)
        col.addView(Button(this).apply {
            text = "Save"
            setOnClickListener {
                val name = n.text.toString(); val body = b.text.toString().replace("\r\n", "\n")
                if (ThothTemplates.userProblems(body).isNotEmpty()) { toast("The text is empty or too long"); return@setOnClickListener }
                val st = ThothTemplatesGlue.store(context)
                val ok = if (editingId == "") st.add(name, body) != null else st.update(editingId!!, name, body)
                if (!ok) { toast("Could not save (40 templates max, or secure storage is unavailable)"); return@setOnClickListener }
                ThothTemplatesGlue.draft = null; editingId = null; build()
            }
        })
        col.addView(Button(this).apply {
            text = "Cancel"
            setOnClickListener { ThothTemplatesGlue.draft = null; editingId = null; build() }
        })
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try {
            if (requestCode == REQ_EXPORT) {
                val text = ThothTemplates.exportText(ThothTemplatesGlue.user(this))
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                toast("Exported ${ThothTemplatesGlue.user(this).size} templates")
            } else if (requestCode == REQ_IMPORT) {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().take(400_000).toByteArray().toString(Charsets.UTF_8) } ?: ""
                val imp = ThothTemplates.parseImport(text)
                if (imp.templates.isEmpty()) { toast("No Thoth templates found in that file"); return }
                val added = ThothTemplates.importInto(ThothTemplatesGlue.store(this), imp)
                toast("Imported $added template${if (added == 1) "" else "s"}" + if (imp.skipped > 0) ", skipped ${imp.skipped}" else "")
                build()
            }
        } catch (_: Exception) { toast("That did not work") }
    }

    private companion object { const val REQ_EXPORT = 41; const val REQ_IMPORT = 42 }
}
