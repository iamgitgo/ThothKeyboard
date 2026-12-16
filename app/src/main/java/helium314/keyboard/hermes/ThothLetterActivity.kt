// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/**
 * Settings > Letter holds (11-29). Hold ANY mapped letter in normal typing, slide to an item, release to run it. The map is the
 * Command layer's map (edit it there). Every change is saved at once and applied to the keyboard straight away.
 * 'Panic off' sits at the very top: one tap switches the whole thing off and the keyboard is plain HeliBoard again.
 * The master switch is OFF on the first build; Amit turns it on after he has looked at the cheat sheet.
 */
class ThothLetterActivity : Activity() {
    private lateinit var col: LinearLayout
    private var panicBtn: Button? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; val p = dp(16); setPadding(p, thothTopInset(), p, p) }
        setContentView(ScrollView(this).apply { addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) })
        render()
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun apply() { ThothLetterHold.refresh(this) }

    private fun text(s: String, size: Float = 14f, top: Int = 0) = TextView(this).apply { text = s; textSize = size; setPadding(0, top, 0, 0) }

    private fun render() {
        col.removeAllViews()
        val s = HermesSettings.letterSettings(this)
        // ---- Panic off: always the first thing on the page ----
        panicBtn = Button(this).apply {
            text = if (s.master) "PANIC OFF \u2014 stop letter holds now" else "Letter holds are OFF (nothing to switch off)"
            isAllCaps = false; textSize = 16f; tag = "letter_panic"; isEnabled = s.master
            setOnClickListener {
                HermesSettings.setLetterOn(context, ThothLetterLogic.panicOff(HermesSettings.letterSettings(context)).master)
                apply(); render()
            }
        }
        col.addView(panicBtn)
        col.addView(text("Letter holds", 24f, dp(8)))
        col.addView(text(
            "Hold a letter for about half a second: its feature menu opens above it. Slide onto an item and let go to run it. " +
                "Let go on the letter itself or outside the menu and the letter just types. " +
                "The map is the Command layer's map (change it there). Letters with nothing assigned (Q X Z) behave as before. Letters B C D G I J L M O P T also open app screens (Brands, Goals, Diary, Jump back ...). " +
                "Never in password or banking fields; items that send something still ask for one more tap.", 14f, dp(8)))
        col.addView(CheckBox(this).apply {
            text = "Feature holds on letters"; textSize = 16f; isChecked = s.master; tag = "letter_master"; setPadding(0, dp(10), 0, 0)
            setOnCheckedChangeListener { _, on -> HermesSettings.setLetterOn(context, on); apply(); render() }
        })
        col.addView(text("ON since the app-jumps build (one-time switch-on). This box is the master switch; PANIC OFF at the top also turns it off and it stays off until you tick it again.", 12.5f))

        // ---- hold time ----
        col.addView(slider("Letter hold time", "letter_hold_slider", s.holdMs, ThothLetterLogic.HOLD_MIN, ThothLetterLogic.HOLD_MAX,
            { v -> "$v ms (default ${ThothLetterLogic.HOLD_DEFAULT}). The letter lights up at ${ThothLetterLogic.CUE_PERCENT}% of this." }) { v ->
            HermesSettings.setLetterHoldMs(this, v); apply()
        })
        // ---- fast-typing guard ----
        col.addView(slider("Fast-typing guard", "letter_guard_slider", s.guardMs, ThothLetterLogic.GUARD_MIN, ThothLetterLogic.GUARD_MAX,
            { v -> "$v ms (default ${ThothLetterLogic.GUARD_DEFAULT}). If another key was pressed this recently, a hold is just a normal tap." }) { v ->
            HermesSettings.setLetterGuardMs(this, v); apply()
        })

        col.addView(CheckBox(this).apply {
            text = "Accents instead of features in Spanish mode"; textSize = 16f; isChecked = s.accentsInSpanish; tag = "letter_accents_switch"; setPadding(0, dp(12), 0, 0)
            setOnCheckedChangeListener { _, on -> HermesSettings.setLetterAccents(context, on); apply() }
        })
        col.addView(text("On: in an app where Spanish chat mode is ON, holding a letter shows its accents (\u00E1 \u00E9 \u00F1 ...) and the feature menu is off there.", 12.5f))

        // ---- per letter ----
        col.addView(text("Letters", 17f, dp(14)))
        col.addView(text("Tap a letter to switch its feature hold off (it gets its normal accent popup back); tap again to switch it on. Blue = on, grey = off, faint = nothing assigned.", 12.5f))
        val raw = HermesSettings.commandConfig(this)
        // one chip per letter: blue = feature hold ON, grey = switched off (normal accent hold), faint = nothing assigned
        ThothCommand.ROWS.forEach { letters ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, 0) }
            letters.forEach { ch ->
                val has = ThothCommand.isActive(raw, ch)
                val on = ch !in s.offLetters
                row.addView(TextView(this).apply {
                    text = ch.toString(); textSize = 17f; gravity = Gravity.CENTER; tag = "letter_$ch"
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(if (!has) 0x66FFFFFF else if (on) 0xFFFFFFFF.toInt() else 0xFFBBBBBB.toInt())
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(if (!has) 0x22888888 else if (on) 0xFF3B7DDD.toInt() else 0xFF4A4A4A.toInt())
                    }
                    contentDescription = "$ch: " + if (!has) "nothing assigned" else if (on) "feature hold on" else "feature hold off"
                    layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { setMargins(dp(2), 0, dp(2), 0) }
                    if (has) setOnClickListener {
                        val cur = HermesSettings.letterSettings(context).offLetters
                        HermesSettings.setLetterOff(context, if (ch in cur) cur - ch else cur + ch); apply(); render()
                    }
                })
            }
            col.addView(row)
        }

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(12), 0, 0); gravity = Gravity.START }
        bar.addView(Button(this).apply {
            text = "Cheat sheet"; isAllCaps = false
            setOnClickListener { startActivity(Intent(context, ThothCommandCheatActivity::class.java)) }
        })
        bar.addView(Button(this).apply {
            text = "Edit the map (Command layer)"; isAllCaps = false
            setOnClickListener { startActivity(Intent(context, ThothCommandActivity::class.java)) }
        })
        col.addView(bar)
    }

    private fun slider(title: String, tag: String, value: Int, min: Int, max: Int, caption: (Int) -> String, onSet: (Int) -> Unit): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, 0) }
        box.addView(text(title, 16f))
        val cap = text(caption(value), 12.5f)
        val bar = SeekBar(this).apply {
            this.tag = tag
            this.max = (max - min) / 10
            progress = (value - min) / 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p * 10; cap.text = caption(v); if (fromUser) onSet(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
        }
        box.addView(bar); box.addView(cap)
        return box
    }
}
