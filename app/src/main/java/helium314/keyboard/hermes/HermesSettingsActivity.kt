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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setPadding(0, pad, 0, 4) }

        col.addView(TextView(this).apply { text = "KeyboardHermes AI"; textSize = 22f })
        col.addView(TextView(this).apply {
            text = "Tap the AI key in the keyboard toolbar to rewrite text. Nothing is sent unless you tap a mode. " +
                "Disabled in password and e-mail fields. No text is logged."
            setPadding(0, 8, 0, 0)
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
        val modes = HermesMode.entries
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, modes.map { it.label })
            setSelection(modes.indexOf(HermesSettings.defaultMode(context)))
        }
        col.addView(spinner)

        status = TextView(this).apply { setPadding(0, pad, 0, 0) }
        fun save() {
            HermesSettings.setEndpoint(this, endpoint.text.toString())
            if (token.text.isNotBlank()) { HermesSettings.setToken(this, token.text.toString()); token.setText("") }
            HermesSettings.setDefaultMode(this, modes[spinner.selectedItemPosition])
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
