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
        val modes = HermesMode.entries
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, modes.map { it.label })
            setSelection(modes.indexOf(HermesSettings.defaultMode(context)))
        }
        col.addView(spinner)

        col.addView(label("Pinned modes \u2014 always on the main strip (the rest live under More)"))
        val pinSpinners = HermesSettings.pinned(this).map { cur ->
            Spinner(this).apply {
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, modes.map { it.label })
                setSelection(modes.indexOf(cur))
            }.also { col.addView(it) }
        }
        val preview = android.widget.CheckBox(this).apply {
            text = "Preview before replacing (show the result in a bar first)"
            isChecked = HermesSettings.previewBeforeReplace(context)
        }
        col.addView(preview)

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
            HermesSnippets.save(this, snippets.text.toString())
            HermesSettings.setPreviewBeforeReplace(this, preview.isChecked)
            HermesSettings.setPinned(this, pinSpinners.map { modes[it.selectedItemPosition] })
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
