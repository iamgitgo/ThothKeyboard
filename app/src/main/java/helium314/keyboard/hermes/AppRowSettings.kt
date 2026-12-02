// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.createPrefKeyForBooleanSettings
import helium314.keyboard.latin.utils.prefs

/**
 * Settings > App rows (12-02). One compact column, text buttons only:
 * master switch, keyboard height slider, then each app's row (on/off, order, hide, add) and the apps that get the generic row.
 * Every change is saved at once and the keyboard picks it up in the next field.
 */
class ThothAppRowsActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var cfg: AppRowProfiles.Config

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = dp(14); setPadding(p, thothTopInset(), p, p) }
        setContentView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        render()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun text(s: String, size: Float = 14f, top: Int = 0) = TextView(this).apply { text = s; textSize = size; setPadding(0, top, 0, 0) }
    private fun small(label: String, tag: String? = null, onTap: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 12f; minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
        setPadding(dp(8), dp(4), dp(8), dp(4)); this.tag = tag
        setOnClickListener { onTap() }
    }

    private fun change(next: AppRowProfiles.Config) { cfg = next; ThothAppRows.save(this, cfg); render() }

    // ---------------- height (HeliBoard's own "Keyboard height scale", portrait) ----------------
    private fun heightKey() = createPrefKeyForBooleanSettings(Settings.PREF_KEYBOARD_HEIGHT_SCALE_PREFIX, 0, 2)
    private fun heightNow() = prefs().getFloat(heightKey(), AppRowProfiles.DEFAULT_HEIGHT_SCALE)
    private fun setHeight(v: Float) {
        prefs().edit { putFloat(heightKey(), v) }
        KeyboardSwitcher.getInstance().setThemeNeedsReload()
    }

    private fun render() {
        cfg = ThothAppRows.config(this)
        col.removeAllViews()
        col.addView(text("App rows", 24f))
        col.addView(text("A thin row of buttons above the keys that changes with the app you type in. Buttons only work on text you selected or copied. " +
            "Nothing is read from the screen and nothing is sent without your tap. No row in banking and payment apps, password fields or on a locked phone.", 13f, dp(6)))
        col.addView(CheckBox(this).apply {
            text = "App rows (master switch)"; textSize = 16f; isChecked = cfg.master; tag = "approw_master"; setPadding(0, dp(10), 0, 0)
            setOnCheckedChangeListener { _, on -> change(cfg.copy(master = on)) }
        })
        col.addView(text("Off = no row anywhere and the keys are exactly the height set below.", 12f))

        // ---- height ----
        col.addView(text("Keyboard height", 17f, dp(14)))
        val now = heightNow()
        val cap = text(heightCaption(now), 12.5f)
        col.addView(SeekBar(this).apply {
            tag = "approw_height"
            max = Math.round((AppRowProfiles.SLIDER_MAX - AppRowProfiles.SLIDER_MIN) * 100)
            progress = Math.round((now - AppRowProfiles.SLIDER_MIN) * 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = AppRowProfiles.SLIDER_MIN + p / 100f
                    cap.text = heightCaption(v); if (fromUser) setHeight(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        })
        col.addView(cap)
        col.addView(small("Reset height to ${Math.round(AppRowProfiles.DEFAULT_HEIGHT_SCALE * 100)}%", "approw_height_reset") { setHeight(AppRowProfiles.DEFAULT_HEIGHT_SCALE); render() })
        col.addView(CheckBox(this).apply {
            text = "Row adds no height (keys give up the row's height)"; textSize = 14f; isChecked = cfg.keepTotalHeight; tag = "approw_keep"; setPadding(0, dp(6), 0, 0)
            setOnCheckedChangeListener { _, on -> change(cfg.copy(keepTotalHeight = on)) }
        })
        col.addView(text("Same setting as Appearance > Keyboard height scale (portrait). Off here: the row is extra height and the keys keep the slider size.", 12f))

        // ---- row position ----
        col.addView(text("Row position", 17f, dp(16)))
        col.addView(android.widget.RadioGroup(this).apply {
            tag = "approw_pos"
            listOf(true to "Above the icon bar (default)", false to "Below the icon bar").forEach { (above, label) ->
                addView(android.widget.RadioButton(context).apply {
                    id = View.generateViewId(); text = label; textSize = 14f; tag = if (above) "approw_pos_above" else "approw_pos_below"; isChecked = cfg.rowAbove == above
                    setOnClickListener { change(cfg.copy(rowAbove = above)) }
                })
            }
        })
        col.addView(text("Applies at the next field you tap. The height does not change either way.", 12f))

        // ---- profiles ----
        col.addView(text("Apps", 17f, dp(16)))
        AppRowProfiles.Profile.values().filter { it != AppRowProfiles.Profile.GENERIC }.forEach { profile(it) }

        // ---- generic row ----
        col.addView(text("Other apps", 17f, dp(16)))
        col.addView(text("Apps without a row of their own can get the generic row: " + AppRowProfiles.Profile.GENERIC.buttons.joinToString(", ") { it.label } + ".", 12.5f))
        cfg.genericApps.sorted().forEach { pkg ->
            col.addView(line(pkg) { addView(small("Remove") { change(AppRowProfiles.withGenericApp(cfg, pkg, false)) }) })
        }
        val seen = ThothAppRows.recent.filter { it !in cfg.genericApps }
        if (seen.isNotEmpty()) {
            col.addView(text("Seen while typing (names only):", 12.5f, dp(6)))
            seen.forEach { pkg -> col.addView(line(pkg) { addView(small("Add row") { change(AppRowProfiles.withGenericApp(cfg, pkg, true)) }) }) }
        }
        val pkgField = EditText(this).apply { hint = "package name, e.g. com.example.app"; setSingleLine(); tag = "approw_pkg"; textSize = 14f }
        col.addView(pkgField)
        col.addView(small("Add this app") { change(AppRowProfiles.withGenericApp(cfg, pkgField.text.toString(), true)) })
    }

    private fun heightCaption(v: Float) = "${Math.round(v * 100)}% (default ${Math.round(AppRowProfiles.DEFAULT_HEIGHT_SCALE * 100)}%, was 100%). " +
        "In an app with a row the keys are capped so the row adds no height."

    private fun line(label: String, extra: LinearLayout.() -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(2), 0, dp(2))
        addView(TextView(context).apply { text = label; textSize = 14f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
        extra()
    }

    private fun profile(p: AppRowProfiles.Profile) {
        col.addView(CheckBox(this).apply {
            text = p.label + if (!p.onByDefault) " (off by default)" else ""; textSize = 16f; isChecked = cfg.isOn(p); tag = "approw_on_${p.id}"; setPadding(0, dp(10), 0, 0)
            setOnCheckedChangeListener { _, on -> change(AppRowProfiles.withOn(cfg, p, on)) }
        })
        val pk = AppRowProfiles.PACKAGES[p]
        if (pk != null) col.addView(text(pk.sorted().joinToString("  "), 11f))
        if (p.custom) { col.addView(text("The Obsidian helper row from Phase 4, unchanged (same switch as Obsidian row + templates).", 12f)); return }
        val list = cfg.list(p)
        list.forEachIndexed { i, b ->
            val hidden = b in cfg.state(p).hidden
            col.addView(line((i + 1).toString() + ".  " + b.label + if (hidden) "  (hidden)" else "") {
                addView(small("Up", "approw_up_${p.id}_${b.id}") { change(AppRowProfiles.withMove(cfg, p, b, -1)) })
                addView(small("Down", "approw_down_${p.id}_${b.id}") { change(AppRowProfiles.withMove(cfg, p, b, +1)) })
                addView(small(if (hidden) "Show" else "Hide", "approw_hide_${p.id}_${b.id}") { change(AppRowProfiles.withHidden(cfg, p, b, !hidden)) })
                addView(small("Remove", "approw_rm_${p.id}_${b.id}") { change(AppRowProfiles.withRemove(cfg, p, b)) })
            })
        }
        val rest = AppRowProfiles.Btn.values().filter { it !in list }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(2), 0, 0) }
        if (rest.isNotEmpty() && list.size < AppRowProfiles.MAX_BUTTONS) bar.addView(small("Add button", "approw_add_${p.id}") {
            AlertDialog.Builder(this).setTitle("Add to ${p.label}")
                .setItems(rest.map { it.label + " \u2014 " + it.long }.toTypedArray()) { _, i -> change(AppRowProfiles.withAdd(cfg, p, rest[i])) }.show()
        })
        bar.addView(small("Reset", "approw_reset_${p.id}") { change(AppRowProfiles.withReset(cfg, p)) })
        col.addView(bar)
    }
}
