// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Settings > Hold actions (hold-menus 11-29). One switch per hold, with the items it opens, so any hold can be turned off.
 * A switch is saved the moment it is tapped. Off = the key behaves as before the hold menus existed.
 */
class ThothHoldActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, thothTopInset(), pad, pad) }
        col.addView(TextView(this).apply { text = "Hold actions"; textSize = 24f })
        col.addView(TextView(this).apply {
            text = "Tap does the one main thing. Hold opens a small menu above the key; slide to an item and let go to pick it. " +
                "A small dot in the corner of a key means it has a hold menu. Menus never open in password or banking fields, " +
                "and items that use the network are greyed while the offline switch is on."
            setPadding(0, 8, 0, 8)
        })
        for (key in HoldKey.entries) {
            col.addView(CheckBox(this).apply {
                text = key.title; textSize = 16f; isChecked = HermesSettings.holdOn(context, key)
                tag = "hold_switch_" + key.id
                setPadding(0, pad / 2, 0, 0)
                setOnCheckedChangeListener { _, on -> HermesSettings.setHoldOn(context, key, on); ThothHoldMenu.refreshSwitches(context) }
            })
            col.addView(TextView(this).apply { text = key.help; textSize = 13f; setPadding(pad + 8, 0, 0, 2) })
            col.addView(TextView(this).apply {
                text = "Items: " + ThothHold.items(key).joinToString(" / ") { it.label }
                textSize = 13f; setPadding(pad + 8, 0, 0, 4)
            })
        }
        col.addView(CheckBox(this).apply { // Amit 11-29: dots are OFF by default; this keeps the code path alive
            text = "Show hold hint dots"; textSize = 16f; isChecked = HermesSettings.holdDotsOn(context); tag = "hold_dots_switch"
            setPadding(0, pad, 0, 0)
            setOnCheckedChangeListener { _, on -> HermesSettings.setHoldDotsOn(context, on); ThothHoldMenu.refreshSwitches(context) }
        })
        col.addView(TextView(this).apply {
            text = "Off by default: a tiny corner dot on keys that have a hold menu. Use the Command layer and the cheat sheet to discover holds instead."
            textSize = 13f; setPadding(pad + 8, 0, 0, 4)
        })
        col.addView(android.widget.Button(this).apply {
            text = "Command layer (hold the Tools key)"; isAllCaps = false
            setOnClickListener { startActivity(android.content.Intent(context, ThothCommandActivity::class.java)) }
        })
        col.addView(android.widget.Button(this).apply {
            text = "Command cheat sheet"; isAllCaps = false
            setOnClickListener { startActivity(android.content.Intent(context, ThothCommandCheatActivity::class.java)) }
        })
        col.addView(TextView(this).apply {
            text = "?123 page: Date, Time, Date+time, Number row (shows ON or OFF), Daily note, Calculator, Currency and Unit converter chips sit at the top " +
                "of the symbols page. The Number row switch is HeliBoard's own Show number row setting: the ?123 hold, the chip, the Command layer N tile " +
                "and Settings > Preferences all change the same thing. Number row is a layout setting, so its hold also works in password and banking fields. " +
                "The emoji key has no hold menu."
            textSize = 13f; setPadding(0, pad, 0, 0)
        })
        setContentView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
    }
}
