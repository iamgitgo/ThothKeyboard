// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView

/** Plain settings page: endpoint URL, token (stored encrypted in Android Keystore), default mode, test button. */
class HermesSettingsActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var step1: TextView
    private lateinit var step2: TextView
    private lateinit var step3: TextView

    override fun onResume() {
        super.onResume()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val cur = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val active = cur.startsWith("$packageName/")
        fun tick(tv: TextView, done: Boolean, title: String) {
            tv.text = (if (done) "\u2714  " else "\u25CB  ") + title
            tv.setTextColor(if (done) 0xFF2E7D32.toInt() else 0xFF757575.toInt())
        }
        tick(step1, enabled, "Step 1 \u2014 Enable Thoth Keyboard")
        tick(step2, active, "Step 2 \u2014 Switch to Thoth Keyboard")
        tick(step3, HermesSettings.endpoint(this).isNotBlank() && HermesSettings.hasToken(this), "Step 3 \u2014 Connect to Hermes")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThothPrivacy.attach(this) // the test-connection button goes through the kill switch too
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, pad, 0, 4) }

        col.addView(TextView(this).apply { text = "Thoth Keyboard"; textSize = 24f })
        col.addView(TextView(this).apply {
            text = "Your keyboard with a built-in AI helper. Rewrites text only when you tap a mode, never in password or e-mail fields, and logs nothing."
            setPadding(0, 8, 0, 0)
        })

        // ---- first-run setup: 3 steps, green tick when done (updated in onResume) ----
        col.addView(label("Get started in 3 steps").apply { textSize = 18f })
        fun stepTitle() = TextView(this).apply { textSize = 16f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setPadding(0, pad / 2, 0, 0) }
        fun stepHelp(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(pad + 8, 0, 0, 4) }
        step1 = stepTitle(); col.addView(step1)
        col.addView(stepHelp("Turn Thoth Keyboard on in the keyboard list."))
        col.addView(Button(this).apply {
            text = "Open keyboard list"
            setOnClickListener { startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        step2 = stepTitle(); col.addView(step2)
        col.addView(stepHelp("Pick Thoth Keyboard as the keyboard you type with."))
        col.addView(Button(this).apply {
            text = "Choose keyboard"
            setOnClickListener { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker() }
        })
        step3 = stepTitle(); col.addView(step3)
        col.addView(stepHelp("Enter your Hermes address and token once, below, then tap Save + test connection. " +
            "After that, tap the sparkle key at the right end of the strip above the letters to Fix, shorten or translate what you wrote."))
        val tryField = EditText(this).apply { hint = "Try the keyboard here"; setSingleLine() }
        col.addView(tryField)

        col.addView(Button(this).apply { // Thoth G
            text = "Typing (folders, shortcuts, smart dates, slide, selection row, clipboard)"
            setOnClickListener { startActivity(android.content.Intent(context, ThothTypingActivity::class.java)) }
        })
        col.addView(Button(this).apply { // Idea System Phase 4
            text = "Obsidian row + templates"
            setOnClickListener { startActivity(android.content.Intent(context, ThothObsidianActivity::class.java)) }
        })
        col.addView(Button(this).apply { // App rows 12-02
            text = "App rows (thin row above the keys) + keyboard height"
            setOnClickListener { startActivity(android.content.Intent(context, ThothAppRowsActivity::class.java)) }
        })
        col.addView(Button(this).apply { // hold-menus 11-29
            text = "Hold actions (long-press menus on keys)"
            setOnClickListener { startActivity(android.content.Intent(context, ThothHoldActivity::class.java)) }
        })
        col.addView(Button(this).apply { // Command layer 11-29
            text = "Command layer (hold the Tools key) + cheat sheet"
            setOnClickListener { startActivity(android.content.Intent(context, ThothCommandActivity::class.java)) }
        })
        col.addView(Button(this).apply { // Letter holds 11-29 (master switch OFF on the first build)
            text = "Letter holds (hold any letter) + Panic off"
            setOnClickListener { startActivity(android.content.Intent(context, ThothLetterActivity::class.java)) }
        })
        col.addView(Button(this).apply { // Idea capture v2: ideas live in Obsidian
            text = "New idea (opens a new note in Obsidian)"
            setOnClickListener { ThothNewIdeaActivity.start(context, null) }
        })
        // Idea capture v2: the retired Thoth capture screen stays in the code behind this switch (default OFF). Nothing else reaches it.
        val legacyButton = Button(this).apply {
            text = "Open legacy capture screen"
            visibility = if (HermesSettings.legacyIdeaScreen(context)) android.view.View.VISIBLE else android.view.View.GONE
            setOnClickListener { startActivity(ThothIdeaActivity.intent(context, ThothIdea.Source.APP)) }
        }
        col.addView(android.widget.CheckBox(this).apply {
            text = "Legacy capture screen (retired; keeps the old private queue reachable)"
            isChecked = HermesSettings.legacyIdeaScreen(context)
            setOnCheckedChangeListener { _, on ->
                HermesSettings.setLegacyIdeaScreen(context, on)
                legacyButton.visibility = if (on) android.view.View.VISIBLE else android.view.View.GONE
            }
        })
        col.addView(legacyButton)
        col.addView(Button(this).apply {
            text = "Network privacy + offline switch"
            setOnClickListener { startActivity(android.content.Intent(context, ThothPrivacyActivity::class.java)) }
        })

        col.addView(label("Endpoint URL (Hermes keyboard route, Tailscale)"))
        val endpoint = EditText(this).apply {
            setText(HermesSettings.endpoint(context)); hint = "http://100.x.x.x:8651"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        col.addView(endpoint)

        col.addView(label(if (HermesSettings.hasToken(this)) "Token (saved \u2014 leave empty to keep)" else "Token"))
        val token = EditText(this).apply {
            hint = "paste token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        col.addView(token)

        col.addView(label("Default mode (highlighted in the strip)"))
        val modes = HermesMode.pinnable
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, modes.map { it.label })
            setSelection(modes.indexOf(HermesSettings.defaultMode(context)))
        }
        col.addView(spinner)

        // layout tweak 11-29: the second icon in the top strip (where the mic icon used to be)
        col.addView(label("Top strip slot (second icon after Emoji)"))
        val slots = ThothLayout.StripSlot.entries
        val slotSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, slots.map { it.title })
            setSelection(slots.indexOf(HermesSettings.stripSlot(context)))
        }
        col.addView(slotSpinner)

        // ---- build D: my rewrite modes (name + instruction), stored on this phone only ----
        var customs = HermesSettings.customModes(this)
        val nameFields = mutableMapOf<String, EditText>()
        val instrFields = mutableMapOf<String, EditText>()
        val pinBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        /** Copies what is typed in the rows back into [customs] (blank name / instruction keeps the old value). */
        fun syncCustoms() {
            customs.forEach { m ->
                val n = nameFields[m.id]?.text?.toString() ?: return@forEach
                val i = instrFields[m.id]?.text?.toString() ?: return@forEach
                customs = CustomModes.update(customs, m.id, n, i)
            }
        }
        var pinSpinners = listOf<Spinner>()
        fun rebuildPins(selectedKeys: List<String>) {
            pinBox.removeAllViews()
            val all = HermesPins.allRefs(customs)
            val picked = HermesPins.parseRefs(selectedKeys.joinToString(","), customs)
            pinSpinners = picked.map { cur ->
                Spinner(this).apply {
                    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, all.map { it.label })
                    setSelection(all.indexOfFirst { it.key == cur.key }.coerceAtLeast(0))
                }.also { pinBox.addView(it) }
            }
        }
        fun pickedKeys(): List<String> {
            val all = HermesPins.allRefs(customs)
            return pinSpinners.map { all.getOrNull(it.selectedItemPosition)?.key ?: "" }
        }
        fun rebuildList() {
            listBox.removeAllViews(); nameFields.clear(); instrFields.clear()
            customs.forEachIndexed { idx, m ->
                val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, pad / 2, 0, pad / 2) }
                val nf = EditText(this).apply { setText(m.name); hint = "Name (on the key)"; setSingleLine(); filters = arrayOf(android.text.InputFilter.LengthFilter(CustomModes.MAX_NAME)) }
                val inf = EditText(this).apply {
                    setText(m.instruction); hint = "Instruction: how Hermes should rewrite"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    minLines = 2; gravity = android.view.Gravity.TOP
                    filters = arrayOf(android.text.InputFilter.LengthFilter(CustomModes.MAX_INSTRUCTION))
                }
                nameFields[m.id] = nf; instrFields[m.id] = inf
                card.addView(nf); card.addView(inf)
                val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                // f may return new pinned keys (null = keep the current picks)
                fun act(t: String, enabled: Boolean = true, f: (List<String>) -> List<String>?) = Button(this).apply {
                    text = t; isEnabled = enabled
                    setOnClickListener { syncCustoms(); val k = pickedKeys(); val nk = f(k) ?: k; rebuildList(); rebuildPins(nk) }
                }.also { bar.addView(it) }
                act("\u25B2", idx > 0) { customs = CustomModes.move(customs, m.id, -1); null }
                act("\u25BC", idx < customs.size - 1) { customs = CustomModes.move(customs, m.id, +1); null }
                act("Pin") { k -> // pin = take the last pinned slot (change any slot in the pinned list below)
                    val key = CustomModes.PIN_PREFIX + m.id
                    if (key in k) k else k.dropLast(1) + key
                }
                act("Delete") { customs = CustomModes.delete(customs, m.id); null }
                card.addView(bar)
                listBox.addView(card)
            }
        }
        col.addView(label("My rewrite modes \u2014 name + instruction. Add, edit, reorder, delete; pin them below. Saved on this phone only. " +
            "The instruction is only guidance for the rewrite (max ${CustomModes.MAX_INSTRUCTION} characters); it can't make Hermes run anything."))
        col.addView(listBox)
        col.addView(Button(this).apply {
            text = "+ Add mode"
            isEnabled = true
            setOnClickListener {
                syncCustoms(); val k = pickedKeys()
                if (customs.size < CustomModes.MAX_COUNT) customs = customs + CustomMode(CustomModes.newId(customs), "New mode", "Rewrite this to ")
                rebuildList(); rebuildPins(k)
            }
        })

        col.addView(label("Pinned modes \u2014 always on the main strip (the rest live under More). Your own modes are in this list too."))
        col.addView(pinBox)
        rebuildList(); rebuildPins(HermesSettings.pinnedRefs(this).map { it.key })
        val preview = android.widget.CheckBox(this).apply {
            text = "Preview before replacing (show the result in a bar first)"
            isChecked = HermesSettings.previewBeforeReplace(context)
        }
        col.addView(preview)
        // Thoth E: writing helpers (More > Write / Translate / Explain; any of them can be pinned in the list above)
        val pinyin = android.widget.CheckBox(this).apply {
            text = "Show pinyin under Chinese translations (extra call; pinyin can contain mistakes)"
            isChecked = HermesSettings.showPinyin(context)
        }
        col.addView(pinyin)
        val clean = android.widget.CheckBox(this).apply {
            text = "Mic: clean up dictated text after I stop (removes ums, fixes punctuation; result waits in the preview bar)"
            isChecked = HermesSettings.dictateClean(context)
        }
        col.addView(clean)

        col.addView(label("Snippets \u2014 one per line: name | text. Blanks: {name} (tap Next blank on the keyboard)"))
        val snippets = EditText(this).apply {
            setText(HermesSnippets.raw(context))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4; gravity = android.view.Gravity.TOP
        }
        col.addView(snippets)

        col.addView(label("My words (swipe) \u2014 always prefer, one per line"))
        fun multi(t: String) = EditText(this).apply {
            setText(t); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3; gravity = android.view.Gravity.TOP
        }
        val prefer = multi(MyWords.raw(this, "prefer", MyWords.DEFAULT_PREFER)); col.addView(prefer)
        col.addView(label("Replace map \u2014 one per line: swiped word -> preferred spelling"))
        val replace = multi(MyWords.raw(this, "replace", MyWords.DEFAULT_REPLACE)); col.addView(replace)
        col.addView(label("Block list \u2014 words that never appear when swiping, one per line"))
        val block = multi(MyWords.raw(this, "block", MyWords.DEFAULT_BLOCK)); col.addView(block)

        status = TextView(this).apply { setPadding(0, pad, 0, 0) }
        fun save() {
            MyWords.save(this, prefer.text.toString(), replace.text.toString(), block.text.toString())
            HermesSettings.setEndpoint(this, endpoint.text.toString())
            if (token.text.isNotBlank()) { HermesSettings.setToken(this, token.text.toString()); token.setText("") }
            HermesSettings.setDefaultMode(this, modes[spinner.selectedItemPosition])
            HermesSettings.setStripSlot(this, slots[slotSpinner.selectedItemPosition])
            HermesSnippets.save(this, snippets.text.toString())
            HermesSettings.setPreviewBeforeReplace(this, preview.isChecked)
            HermesSettings.setShowPinyin(this, pinyin.isChecked)
            HermesSettings.setDictateClean(this, clean.isChecked)
            syncCustoms()
            HermesSettings.setCustomModes(this, customs)
            HermesSettings.setPinnedRefs(this, HermesPins.parseRefs(pickedKeys().joinToString(","), customs))
            onResume()
        }
        col.addView(Button(this).apply {
            text = "Save"
            setOnClickListener { save(); status.text = "Saved." }
        })
        col.addView(Button(this).apply {
            text = "Save + test connection"
            setOnClickListener {
                save()
                status.text = "Testing\u2026"
                val ep = HermesSettings.endpoint(context); val tk = HermesSettings.token(context) ?: ""
                Thread {
                    val msg = try { HermesClient.rewrite(ep, tk, "this is a tset", HermesMode.FIX); "Works \u2714" }
                    catch (e: HermesException) { "Failed: ${e.message}" }
                    runOnUiThread { status.text = msg }
                }.start()
            }
        })
        col.addView(status)
        setContentView(ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }
}
