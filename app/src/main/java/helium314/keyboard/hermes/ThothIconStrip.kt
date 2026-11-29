// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * v2 build B: the Gboard-style top icon strip (Tools, Emoji, Snippets, Send, labelled AI, ... menu).
 * Own view on its own row above the suggestions; every item has a content description and a long-press tooltip.
 * Taps go out as key codes through [onCode] (same path as toolbar keys), see [ThothLayout.ITEMS].
 */
class ThothIconStrip(context: Context, attrs: android.util.AttributeSet?) : LinearLayout(context, attrs) {
    var onCode: ((Int) -> Unit)? = null
    private val views = HashMap<String, View>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val colors = Settings.getValues().mColors
        ThothLayout.ITEMS.forEach { item ->
            val v = if (item.label != null) aiButton(item, colors) else iconButton(item, colors)
            v.contentDescription = item.description
            if (Build.VERSION.SDK_INT >= 26) v.tooltipText = ThothLayout.tooltip(item) // long-press name
            v.isClickable = true
            v.setOnClickListener { onCode?.invoke(item.code) }
            views[item.id] = v
            addView(v)
        }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun iconRes(id: String) = when (id) {
        "tools" -> helium314.keyboard.latin.R.drawable.thoth_ic_tools
        "emoji" -> helium314.keyboard.latin.R.drawable.thoth_ic_emoji
        "mic" -> helium314.keyboard.latin.R.drawable.thoth_ic_mic
        "snippets" -> helium314.keyboard.latin.R.drawable.thoth_ic_snippets
        "send" -> helium314.keyboard.latin.R.drawable.thoth_ic_send
        "menu" -> helium314.keyboard.latin.R.drawable.thoth_ic_more
        else -> helium314.keyboard.latin.R.drawable.ic_hermes_ai
    }

    private fun iconButton(item: ThothLayout.StripItem, colors: helium314.keyboard.latin.common.Colors): View =
        ImageView(context).apply {
            setImageResource(iconRes(item.id))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(10), dp(9), dp(10), dp(9))
            colors.setColor(this, ColorType.TOOL_BAR_KEY)
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            background = pressBackground()
        }

    /** Labelled pill: sparkle + "AI" in the accent colour so it is the obvious AI entry. */
    private fun aiButton(item: ThothLayout.StripItem, colors: helium314.keyboard.latin.common.Colors): View {
        val accent = colors.get(ColorType.ACTION_KEY_BACKGROUND)
        val onAccent = colors.get(ColorType.ACTION_KEY_ICON)
        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(accent) }
            setPadding(dp(12), 0, dp(14), 0)
            addView(ImageView(context).apply {
                setImageResource(iconRes(item.id)); setColorFilter(onAccent)
                layoutParams = LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(5) }
            })
            addView(TextView(context).apply {
                text = item.label; setTextColor(onAccent); textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
        }
        // wrapper keeps the pill 36dp tall inside the 44dp row and gives it a bit more width than the icons
        return LinearLayout(context).apply {
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1.5f)
            addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, dp(36)))
            // taps on the wrapper and on the pill both count
            pill.isClickable = false
        }
    }

    /** Press feedback clipped to a rounded box around the icon (an unmasked ripple draws a huge circle). */
    private fun pressBackground() = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x33888888), null,
        GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(android.graphics.Color.WHITE) }
    )

    /** AI (and the other net features) look dimmed in password / e-mail fields; taps still explain why. */
    fun setBlocked(blocked: Boolean) {
        views["ai"]?.alpha = if (blocked) 0.35f else 1f
    }

    fun itemView(id: String): View? = views[id]

    /** v2c: the mic turns red and pulses while dictation is listening. */
    private fun setListening(on: Boolean) {
        val mic = views["mic"] as? ImageView ?: return
        mic.animate().cancel()
        mic.alpha = 1f
        if (on) {
            mic.setColorFilter(0xFFE53935.toInt())
            mic.animate().alpha(0.35f).setDuration(600).withEndAction(object : Runnable {
                override fun run() { mic.animate().alpha(if (mic.alpha < 0.6f) 1f else 0.35f).setDuration(600).withEndAction(this) }
            }).start()
        } else {
            mic.clearColorFilter()
            Settings.getValues().mColors.setColor(mic, ColorType.TOOL_BAR_KEY) // back to the normal icon colour
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ThothVoice.stateListener = { post { setListening(it) } }
        setListening(ThothVoice.isListening)
    }

    override fun onDetachedFromWindow() {
        views["mic"]?.animate()?.cancel()
        ThothVoice.stateListener = null
        super.onDetachedFromWindow()
    }
}
