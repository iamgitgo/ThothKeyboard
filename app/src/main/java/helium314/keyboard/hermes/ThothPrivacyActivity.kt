// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Privacy screen: (1) master kill switch + one line per network feature (destination HOST and calls today),
 * (2) Thoth H: number masking before AI (switch, per-category list, "masked N items today"),
 * (3) Thoth H: AI-off app list (banking / payment apps; add, remove, mic override).
 * Shows no text, audio or full URLs, and stores nothing but switches, package names and counts ([ThothPrivacy]).
 */
class ThothPrivacyActivity : Activity() {
    private lateinit var banner: TextView
    private lateinit var rowsBox: LinearLayout
    private lateinit var maskBox: LinearLayout
    private lateinit var blockBox: LinearLayout
    private lateinit var diaryBox: LinearLayout
    private lateinit var kill: Switch
    private var updating = false

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThothPrivacy.attach(this)
        val pad = dp(16)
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
        col.addView(header("Hide numbers before AI"))
        maskBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(maskBox)
        col.addView(header("AI off in banking and payment apps"))
        blockBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(blockBox)
        col.addView(header("Diary (food, medicine, mood)"))
        diaryBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(diaryBox)
        setContentView(ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    private fun header(t: String) = TextView(this).apply { text = t; textSize = 20f; setPadding(0, dp(24), 0, dp(4)) }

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
        // Idea queue: count only, never any text. Shown only when something is waiting WITHOUT Keystore encryption.
        val unsealed = try { ThothIdeas.counts(this).unsealed } catch (_: Exception) { 0 }
        if (unsealed > 0) rowsBox.addView(TextView(this).apply { text = ThothIdea.unsealedPrivacyLine(unsealed); textSize = 16f; setPadding(0, 12, 0, 12); tag = "privacy_unsealed" })
        refreshMask()
        refreshBlock()
        refreshDiary()
    }

    // ---------------- Diary D3 ----------------
    private fun refreshDiary() {
        diaryBox.removeAllViews()
        if (ThothPrivacy.settings() == null) return
        diaryBox.addView(TextView(this).apply {
            text = "The strip's Diary icon logs what you tap or say (exact time) into your Mac's diary. Entries wait in a sealed queue on this phone " +
                "until the Mac is reachable. It never opens on a locked phone, in password fields or in banking apps. Offline mode keeps logging " +
                "on the phone and holds the sync; voice needs the network."
            setPadding(0, 0, 0, dp(8))
        })
        diaryBox.addView(sw("Diary on", ThothDiary.switchOn()) { ThothDiary.setSwitch(it) })
        val c = try { ThothDiary.counts(this) } catch (_: Exception) { null }
        val line = c?.let { ThothDiaryQueue.pendingLine(it) } // counts only, never any entry text
        diaryBox.addView(TextView(this).apply { text = line ?: "Nothing waiting to sync"; textSize = 15f; setPadding(0, dp(8), 0, 0) })
        c?.let { ThothDiaryQueue.unsealedWarning(it) }?.let { w -> diaryBox.addView(TextView(this).apply { text = w; textSize = 15f; setPadding(0, dp(4), 0, 0) }) }
        if ((c?.stuck ?: 0) > 0) diaryBox.addView(Button(this).apply {
            text = "Retry entries that need attention"; isAllCaps = false
            setOnClickListener { ThothDiary.queue(this@ThothPrivacyActivity).retryStuck(); ThothDiary.syncSoon(this@ThothPrivacyActivity); refreshDiary() }
        })
        diaryBox.addView(Button(this).apply {
            text = "Reset chip learning"; isAllCaps = false
            setOnClickListener {
                AlertDialog.Builder(this@ThothPrivacyActivity).setTitle("Reset chip learning?")
                    .setMessage("Pins, hidden chips and \"always show\" are cleared, and the ranking forgets everything logged before today. Your diary entries on the Mac are not touched.")
                    .setPositiveButton("Reset") { _, _ -> ThothDiary.resetLearning(this@ThothPrivacyActivity); refreshDiary() }
                    .setNegativeButton("Cancel", null).show()
            }
        })
    }

    // ---------------- masking ----------------
    private fun refreshMask() {
        maskBox.removeAllViews()
        val s = ThothPrivacy.settings() ?: return
        maskBox.addView(TextView(this).apply {
            text = "Phone, card, bank, SSN and code numbers are swapped for placeholders like [PHONE_1] before text goes to AI, " +
                "and put back in the answer. If the AI changes one, nothing is replaced and you see a warning."
            setPadding(0, 0, 0, dp(8))
        })
        maskBox.addView(sw("Hide numbers before AI", ThothMask.isOn(s)) { ThothMask.setOn(s, it); refreshMask() })
        if (ThothMask.isOn(s)) {
            val on = ThothMask.enabled(s)
            ThothMask.Cat.entries.forEach { c ->
                maskBox.addView(sw(c.label, c in on, indent = true) { ThothMask.setCat(s, c, it) })
            }
        }
        maskBox.addView(TextView(this).apply { text = ThothPrivacy.maskedLine(); textSize = 16f; setPadding(0, dp(8), 0, 0) }) // count only
    }

    private fun sw(label: String, on: Boolean, indent: Boolean = false, change: (Boolean) -> Unit) = Switch(this).apply {
        text = label; textSize = 16f; isChecked = on
        if (indent) setPadding(dp(24), dp(6), 0, dp(6))
        setOnCheckedChangeListener { _, v -> if (!updating) change(v) }
    }

    // ---------------- AI-off apps ----------------
    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    private fun refreshBlock() {
        blockBox.removeAllViews()
        val s = ThothPrivacy.settings() ?: return
        blockBox.addView(TextView(this).apply {
            text = "In these apps the AI key reads \u201CAI off\u201D and the mic stays off. Fields that declare a card, CVV, IBAN, account or PIN " +
                "hint are covered too, and password fields always are. Only the app's package name is used."
            setPadding(0, 0, 0, dp(8))
        })
        blockBox.addView(sw("Block AI in banking and payment apps", ThothAppBlock.featureOn(s)) { ThothAppBlock.setFeatureOn(s, it); refreshBlock() })
        if (!ThothAppBlock.featureOn(s)) return
        val mic = ThothAppBlock.micOverrides(s)
        ThothAppBlock.list(s).forEach { pkg ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
            val installed = appLabel(pkg) != pkg
            row.addView(TextView(this).apply {
                text = if (installed) "${appLabel(pkg)}\n$pkg" else pkg; textSize = if (installed) 15f else 13f
                alpha = if (installed) 1f else 0.7f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Button(this).apply {
                text = if (pkg in mic) "Mic: allowed" else "Mic: off"; textSize = 12f; isAllCaps = false
                setOnClickListener { ThothAppBlock.toggleMic(s, pkg); refreshBlock() }
            })
            row.addView(Button(this).apply {
                text = "Remove"; textSize = 12f; isAllCaps = false
                setOnClickListener { ThothAppBlock.remove(s, pkg); refreshBlock() }
            })
            blockBox.addView(row)
        }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        bar.addView(Button(this).apply { text = "Add app\u2026"; isAllCaps = false; setOnClickListener { pickApp(s) } })
        bar.addView(Button(this).apply {
            text = "Reset list"; isAllCaps = false
            setOnClickListener { ThothAppBlock.resetToDefaults(s); refreshBlock() }
        })
        blockBox.addView(bar)
        blockBox.addView(TextView(this).apply {
            text = "Tip: in any app, open the \u2026 menu on the keyboard and tap \u201CBlock AI in this app\u201D to add it."
            textSize = 13f; setPadding(0, dp(8), 0, 0)
        })
    }

    private fun pickApp(s: ThothPrivacy.Store) {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launch, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }.filter { it.first != packageName }
            .sortedBy { it.second.lowercase() }
        if (apps.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Block AI in which app?")
            .setItems(apps.map { "${it.second}\n${it.first}" }.toTypedArray()) { _, i -> ThothAppBlock.add(s, apps[i].first); refreshBlock() }
            .setNegativeButton("Cancel", null).show()
    }
}
