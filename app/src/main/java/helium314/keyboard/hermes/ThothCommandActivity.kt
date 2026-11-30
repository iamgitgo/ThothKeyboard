// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Top padding that clears the (edge-to-edge) status bar and the action bar, so the first lines are not hidden under the title. */
internal fun Activity.thothTopInset(): Int {
    val tv = android.util.TypedValue()
    var h = 0
    if (theme.resolveAttribute(android.R.attr.actionBarSize, tv, true)) h = android.util.TypedValue.complexToDimensionPixelSize(tv.data, resources.displayMetrics)
    val id = resources.getIdentifier("status_bar_height", "dimen", "android")
    if (id > 0) h += resources.getDimensionPixelSize(id)
    return h + (8 * resources.displayMetrics.density).toInt()
}

/**
 * Settings > Command layer (11-29). Lists every tile with its items; simple pickers reassign, add or hide any item or tile;
 * Reset puts everything back; the cheat sheet opens from here. Every change is saved at once as ONE short string of overrides
 * (see [ThothCommand.parse]); spare letters (B G J Q X Z) are empty until an item is added to them.
 */
class ThothCommandActivity : Activity() {
    private lateinit var col: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = dp(16); setPadding(p, thothTopInset(), p, p) }
        setContentView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        render()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun cfg() = HermesSettings.commandConfig(this)
    private fun save(raw: String) { HermesSettings.setCommandConfig(this, raw); ThothLetterHold.refresh(this); render() } // letter holds share this map

    private fun text(s: String, size: Float = 14f, bold: Boolean = false, top: Int = 0) = TextView(this).apply {
        text = s; textSize = size; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, top, 0, 0)
    }

    private fun small(label: String, onTap: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 12f; minimumHeight = 0; minHeight = 0; setPadding(dp(10), dp(4), dp(10), dp(4))
        setOnClickListener { onTap() }
    }

    private fun render() {
        col.removeAllViews()
        col.addView(text("Command layer", 24f))
        col.addView(text(
            "Hold the wrench (Tools) key: the keyboard turns into letter tiles. Slide to a letter, a menu opens beside it, slide onto an item and let go to run it. " +
                "Letting go on the tile or on empty space cancels. If you lift your finger straight away the layer stays open: tap a letter, tap an item. " +
                "Back, the wrench or a tap outside closes it. It never opens in password or banking fields, and network items are greyed while the offline switch is on.", 14f, top = dp(8)))
        col.addView(CheckBox(this).apply {
            text = "Command layer on (hold the Tools key)"; textSize = 16f; isChecked = HermesSettings.commandOn(context); setPadding(0, dp(8), 0, 0)
            tag = "command_switch"
            setOnCheckedChangeListener { _, on -> HermesSettings.setCommandOn(context, on) }
        })
        col.addView(CheckBox(this).apply {
            text = "Show a short hint under each item"; textSize = 16f; isChecked = HermesSettings.commandHints(context)
            tag = "command_hints_switch"
            setOnCheckedChangeListener { _, on -> HermesSettings.setCommandHints(context, on) }
        })
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
        bar.addView(small("Cheat sheet") { startActivity(Intent(this, ThothCommandCheatActivity::class.java)) })
        bar.addView(small("Letter holds") { startActivity(Intent(this, ThothLetterActivity::class.java)) }) // same map, hold any letter
        bar.addView(small("Reset to default") {
            AlertDialog.Builder(this).setTitle("Reset the Command layer?").setMessage("Every tile and item goes back to the default map.")
                .setPositiveButton("Reset") { _, _ -> save(ThothCommand.reset()) }.setNegativeButton("Cancel", null).show()
        })
        col.addView(bar)

        val raw = cfg()
        for (letter in ThothCommand.LETTERS) {
            val items = ThothCommand.itemsFor(raw, letter)
            val changed = ThothCommand.isChanged(raw, letter)
            val title = when {
                items.isEmpty() && ThothCommand.defaultFor(letter) != null -> "$letter  \u2014  hidden"
                items.isEmpty() -> "$letter  \u2014  spare (empty)"
                else -> "$letter  \u2014  ${ThothCommand.tileLabel(raw, letter)}" + if (changed) "  (changed)" else ""
            }
            col.addView(text(title, 17f, bold = true, top = dp(14)).apply { tag = "tile_$letter" })
            items.forEachIndexed { i, it ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                row.addView(TextView(this).apply { text = "${i + 1}. ${it.label}"; textSize = 14f; layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) })
                row.addView(small("Change") { pick(letter, "Replace \"${it.label}\" with:") { id -> save(ThothCommand.replaceItem(cfg(), letter, i, id)) } })
                row.addView(small("Hide") { save(ThothCommand.removeItem(cfg(), letter, it.id)) })
                col.addView(row)
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (items.size < ThothCommand.MAX_ITEMS) actions.addView(small("+ Add item") { pick(letter, "Add to $letter:") { id -> save(ThothCommand.addItem(cfg(), letter, id)) } })
            if (items.isNotEmpty()) actions.addView(small("Hide tile") { save(ThothCommand.hideTile(cfg(), letter)) })
            if (changed) actions.addView(small("Default") { save(ThothCommand.setTile(cfg(), letter, ThothCommand.defaultFor(letter)?.items ?: emptyList())) })
            col.addView(actions)
        }
    }

    /** Single-choice picker over the whole catalog. */
    private fun pick(letter: Char, title: String, onPick: (String) -> Unit) {
        val cat = ThothCommand.CATALOG
        AlertDialog.Builder(this).setTitle(title)
            .setItems(cat.map { it.label + if (it.network) "  (network)" else "" }.toTypedArray()) { _, which -> onPick(cat[which].id) }
            .setNegativeButton("Cancel", null).show()
    }
}

/** One-screen cheat sheet with a search box: every letter with what its menu holds right now (shows the user's own changes). */
class ThothCommandCheatActivity : Activity() {
    private lateinit var list: LinearLayout
    private lateinit var note: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((14 * d).toInt(), thothTopInset(), (14 * d).toInt(), (10 * d).toInt()) }
        col.addView(TextView(this).apply { text = "Cheat sheet"; textSize = 20f })
        col.addView(TextView(this).apply {
            text = "Hold the wrench key (Command layer) or, with Letter holds on, hold a letter itself \u2192 slide to an item \u2192 let go. Let go anywhere else to cancel."
            textSize = 12f; setPadding(0, (4 * d).toInt(), 0, (6 * d).toInt())
        })
        val search = android.widget.EditText(this).apply { hint = "Search a letter or a feature"; setSingleLine(); tag = "cheat_search" }
        col.addView(search)
        note = TextView(this).apply { textSize = 12f; setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt()) }
        col.addView(note)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { fill(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        setContentView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        fill("")
    }

    private fun fill(query: String) {
        val d = resources.displayMetrics.density
        list.removeAllViews()
        val raw = HermesSettings.commandConfig(this)
        val ls = HermesSettings.letterSettings(this)
        val rows = ThothCommand.cheatRows(raw, CmdState(), query)
        for (r in rows) list.addView(TextView(this).apply {
            val off = ls.master && r.letter in ls.offLetters
            text = "${r.letter}  ${r.labels.joinToString(" \u00B7 ")}" + if (off) "   (letter hold off)" else ""
            textSize = 13f; setPadding(0, (3 * d).toInt(), 0, 0); tag = "cheat_${r.letter}"
        })
        if (rows.isEmpty()) list.addView(TextView(this).apply { text = "Nothing matches \"$query\"."; textSize = 13f })
        val spare = ThothCommand.LETTERS.sorted().filter { ThothCommand.itemsFor(raw, it).isEmpty() }
        note.text = (if (query.isBlank() && spare.isNotEmpty()) "Empty (normal typing): ${spare.joinToString(" ")} \u2014 add items in Settings > Command layer.\n" else "") +
            "Letter holds are " + (if (ls.master) "ON" else "OFF") + ". Items that send something (Hermes, Mac, Open Loops, Yoga, Nest Hub) always ask for one more tap."
    }
}
