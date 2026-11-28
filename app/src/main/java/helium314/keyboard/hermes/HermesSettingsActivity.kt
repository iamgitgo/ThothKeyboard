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
    private lateinit var setupStatus: TextView

    override fun onResume() {
        super.onResume()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val cur = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val active = cur.startsWith("$packageName/")
        setupStatus.text = (if (enabled) "\u2714 Enabled" else "\u2716 Not enabled yet") + "\n" +
            (if (active) "\u2714 Active keyboard" else "\u2716 Not the active keyboard")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, pad, 0, 4) }

        col.addView(TextView(this).apply { text = "Thoth Keyboard"; textSize = 24f })
        col.addView(TextView(this).apply {
            text = "Tap the sparkle AI key at the RIGHT end of the suggestion strip (above the letters) to rewrite text. Nothing is sent unless you tap a mode. " +
                "Disabled in password and e-mail fields. No text is logged."
            setPadding(0, 8, 0, 0)
        })

        // ---- first-run setup: steps with live status ----
        col.addView(label("Setup (3 steps)").apply { textSize = 18f })
        setupStatus = TextView(this).apply { textSize = 15f; setPadding(0, 4, 0, 8) }
        col.addView(setupStatus)
        col.addView(Button(this).apply {
            text = "1. Enable Thoth Keyboard"
            setOnClickListener { startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        col.addView(Button(this).apply {
            text = "2. Switch to Thoth Keyboard"
            setOnClickListener { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showInputMethodPicker() }
        })
        col.addView(TextView(this).apply {
            text = "3. Open any text field. The sparkle AI key sits at the right end of the suggestion strip (right side, not left); tap it for Fix / Shorter / Hinglish / EN\u2194HI, plus Send, Tools and Mac pages. " +
                "Then fill the endpoint + token below once."
            setPadding(0, 8, 0, 0)
        })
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
