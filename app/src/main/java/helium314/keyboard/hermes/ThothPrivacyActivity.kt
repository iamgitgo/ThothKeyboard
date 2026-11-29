// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Network privacy screen: master kill switch + one line per network feature (destination HOST and calls today).
 * Shows no text, audio or full URLs, and stores nothing but the switch and the day's counts ([ThothPrivacy]).
 */
class ThothPrivacyActivity : Activity() {
    private lateinit var banner: TextView
    private lateinit var rowsBox: LinearLayout
    private lateinit var kill: Switch
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThothPrivacy.attach(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        col.addView(TextView(this).apply { text = "Network privacy"; textSize = 24f })
        col.addView(TextView(this).apply {
            text = "Every feature that can reach the network, where it goes, and how many calls it made today. " +
                "Only the address (host) and a number are shown or kept \u2014 never your text or audio."
            setPadding(0, 8, 0, pad)
        })
        kill = Switch(this).apply {
            text = "Offline mode (master kill switch)"; textSize = 17f
            setOnCheckedChangeListener { _, on -> if (!updating) { ThothPrivacy.setOffline(on); refresh() } }
        }
        col.addView(kill)
        banner = TextView(this).apply { textSize = 14f; setPadding(0, 8, 0, pad) }
        col.addView(banner)
        rowsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(rowsBox)
        setContentView(ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        val offline = ThothPrivacy.isOffline()
        updating = true; kill.isChecked = offline; updating = false
        banner.text = if (offline) "OFFLINE \u2014 all network features are off, including calls that were running. The AI key shows \u201CAI off\u201D."
                      else "Online \u2014 features only connect when you tap them."
        rowsBox.removeAllViews()
        ThothPrivacy.rows(HermesSettings.endpoint(this)).forEach { row ->
            rowsBox.addView(TextView(this).apply { text = row.text; textSize = 16f; setPadding(0, 12, 0, 12) })
        }
    }
}
