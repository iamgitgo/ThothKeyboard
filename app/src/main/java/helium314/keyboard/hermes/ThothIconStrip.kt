// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
    // AI pill parts, kept so the kill switch can repaint it in place (same size, no layout change)
    private var aiText: TextView? = null
    private var aiIcon: ImageView? = null
    private var aiBackground: GradientDrawable? = null
    private var aiAccent = 0
    private var aiOnAccent = 0
    /** Layout tweak 11-29: what the second icon does (Settings > Top strip slot); read again every time the strip attaches. */
    private var slot = ThothLayout.StripSlot.DEFAULT
    private val holdDots = HashMap<String, ThothHoldMenu.DotDrawable>() // hold-menu corner dots (declared before init)

    private fun slotIcon(s: ThothLayout.StripSlot) = when (s) {
        ThothLayout.StripSlot.CLIPBOARD -> helium314.keyboard.latin.R.drawable.thoth_ic_clipboard
        ThothLayout.StripSlot.CAPTURE -> helium314.keyboard.latin.R.drawable.thoth_ic_capture
        ThothLayout.StripSlot.TRANSLATE -> helium314.keyboard.latin.R.drawable.thoth_ic_translate
        ThothLayout.StripSlot.SELECTION -> helium314.keyboard.latin.R.drawable.thoth_ic_selection
        ThothLayout.StripSlot.REMIND -> helium314.keyboard.latin.R.drawable.thoth_ic_remind
        ThothLayout.StripSlot.IDEA -> helium314.keyboard.latin.R.drawable.thoth_ic_idea
    }

    /** Repaints the slot icon + names for [s] in place (same size, no layout change). */
    fun applySlot(s: ThothLayout.StripSlot) {
        slot = s
        (views["slot"] as? ImageView)?.setImageResource(slotIcon(s))
        views["slot"]?.contentDescription = s.description
        if (Build.VERSION.SDK_INT >= 26) views["slot"]?.tooltipText = s.description
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val colors = Settings.getValues().mColors
        ThothLayout.ITEMS.forEach { item ->
            val v = if (item.label != null) aiButton(item, colors) else iconButton(item, colors)
            v.contentDescription = item.description
            // keys with a hold menu do not show the long-press name tooltip (the hold opens their menu instead)
            if (Build.VERSION.SDK_INT >= 26 && item.id !in HOLD_IDS) v.tooltipText = ThothLayout.tooltip(item) // long-press name
            v.isClickable = true
            v.setOnClickListener { onCode?.invoke(item.code) }
            views[item.id] = v
            addView(v)
        }
        // Idea capture v2: permanent Idea icon. TAP = new idea note in Obsidian (unchanged). Idea Bar Phase 3: HOLD = small menu
        // (Idea Bar first, then "Save field text as idea" = what the old long press did) through the hold-menu framework.
        ThothHoldMenu.attachStrip(views["idea"]!!) { HoldKey.IDEA }
        ThothHoldMenu.attachStrip(views["diary"]!!) { HoldKey.DIARY } // Diary D3: hold = Took my meds / Same as last meal / Feeling / Open Diary
        // hold-menus (11-29): AI, the Clipboard slot and Snippets open a small menu on a hold; a tap is unchanged
        ThothHoldMenu.attachStrip(views["ai"]!!) { HoldKey.AI }
        ThothHoldMenu.attachStrip(views["slot"]!!) { when (slot) { ThothLayout.StripSlot.CLIPBOARD -> HoldKey.CLIPBOARD; ThothLayout.StripSlot.IDEA -> HoldKey.IDEA; else -> null } }
        ThothHoldMenu.attachStrip(views["snippets"]!!) { HoldKey.SNIPPETS }
        // Command layer 11-29: hold the Tools key = the whole keyboard becomes labelled tiles; a tap still opens Tools as before. No hint dot (Amit).
        ThothCommandLayer.attachTools(views["tools"]!!)
        if (Build.VERSION.SDK_INT >= 23) {
            holdDots["ai"] = ThothHoldMenu.DotDrawable(resources.displayMetrics.density, 0).also { (views["ai"] as ViewGroup).getChildAt(0).foreground = it }
            holdDots["slot"] = ThothHoldMenu.DotDrawable(resources.displayMetrics.density, 0).also { views["slot"]!!.foreground = it }
            holdDots["snippets"] = ThothHoldMenu.DotDrawable(resources.displayMetrics.density, 0).also { views["snippets"]!!.foreground = it }
        }
        refreshHoldDots()
    }


    /** Corner dot on every strip key that has a hold menu (and whose Hold actions switch is on). Re-read on every field start. */
    fun refreshHoldDots() {
        ThothHoldMenu.refreshSwitches(context)
        val base = ThothHoldMenu.dotColor()
        val dots = ThothHoldMenu.dotsShown() // Amit 11-29: dots off by default; the Tools key never gets one
        holdDots["ai"]?.apply { shown = dots && ThothHoldMenu.switchOn(HoldKey.AI); setDotColor(((aiText?.currentTextColor ?: base) and 0x00FFFFFF) or 0xB0000000.toInt()) }
        holdDots["slot"]?.apply { shown = dots && ThothHoldMenu.switchOn(HoldKey.CLIPBOARD) && slot == ThothLayout.StripSlot.CLIPBOARD; setDotColor(base) }
        holdDots["snippets"]?.apply { shown = dots && ThothHoldMenu.switchOn(HoldKey.SNIPPETS); setDotColor(base) }
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun iconRes(id: String) = when (id) {
        "tools" -> helium314.keyboard.latin.R.drawable.thoth_ic_tools
        "emoji" -> helium314.keyboard.latin.R.drawable.thoth_ic_emoji
        "slot" -> slotIcon(slot)
        "snippets" -> helium314.keyboard.latin.R.drawable.thoth_ic_snippets
        "send" -> helium314.keyboard.latin.R.drawable.thoth_ic_send
        "menu" -> helium314.keyboard.latin.R.drawable.thoth_ic_more
        "idea" -> helium314.keyboard.latin.R.drawable.thoth_ic_idea
        "diary" -> helium314.keyboard.latin.R.drawable.thoth_ic_diary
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
        aiAccent = accent; aiOnAccent = onAccent
        val pillBg = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(accent) }
        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            background = pillBg
            setPadding(dp(8), 0, dp(8), 0)
            addView(ImageView(context).apply {
                setImageResource(iconRes(item.id)); setColorFilter(onAccent)
                layoutParams = LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(5) }
            }.also { aiIcon = it })
            addView(TextView(context).apply {
                text = item.label; setTextColor(onAccent); textSize = 15f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }.also { aiText = it })
        }
        aiBackground = pillBg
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
    fun setBlocked(blocked: Boolean, appOff: Boolean = false, micOff: Boolean = false) {
        views["ai"]?.alpha = if (blocked) 0.35f else 1f
        applySlot(HermesSettings.stripSlot(context)) // runs on every field start, so a changed Top strip slot shows at once
        refreshHoldDots()
        if (appOff != this.appOff) { this.appOff = appOff; setOffline(ThothPrivacy.isOffline()) }
    }

    /** Thoth H: this app (or field) is on the banking / payment list: the AI pill reads "AI off" like the kill switch. */
    private var appOff = false

    fun itemView(id: String): View? = views[id]

    /** Kill switch state on the AI key: grey pill reading "AI off" + a slash-style dim icon while offline (or in a blocked app). */
    fun setOffline(offlineSwitch: Boolean) {
        val offline = offlineSwitch || appOff
        aiText?.text = ThothPrivacy.aiLabel(offline)
        aiBackground?.setColor(if (offline) OFFLINE_GREY else aiAccent)
        aiText?.setTextColor(if (offline) OFFLINE_TEXT else aiOnAccent)
        aiIcon?.setColorFilter(if (offline) OFFLINE_TEXT else aiOnAccent)
        aiIcon?.alpha = if (offline) 0.6f else 1f
        // S26 check: "AI off" wrapped onto two lines. One line, no sparkle while offline, slightly smaller text.
        aiIcon?.visibility = if (offline) View.GONE else View.VISIBLE
        aiText?.apply { setSingleLine(true); maxLines = 1; textSize = if (offline) 13f else 15f }
        views["ai"]?.contentDescription = if (appOff && !offlineSwitch) ThothAppBlock.OFF_MESSAGE else ThothPrivacy.aiDescription(offline)
    }

    // (the dictation mic now lives only in the bottom row; its red active state is drawn by KeyboardView)

    /** Idea capture v2: when the strip is too narrow for every icon, "Send" leaves the strip and appears in the ... menu (see [ThothLayout.visibleItems]). */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0) return
        val keep = ThothLayout.visibleItems(w / resources.displayMetrics.density.toDouble()).map { it.id }.toSet()
        val hideSend = "send" !in keep
        ThothLayout.sendInOverflow = hideSend
        val want = if (hideSend) View.GONE else View.VISIBLE
        if (views["send"]?.visibility != want) post { views["send"]?.visibility = want }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applySlot(HermesSettings.stripSlot(context))
        ThothPrivacy.attach(context)
        ThothPrivacy.stateListener = { post { setOffline(ThothPrivacy.isOffline()) } }
        setOffline(ThothPrivacy.isOffline())
    }

    private companion object {
        val HOLD_IDS = setOf("ai", "slot", "snippets", "tools", "idea", "diary")
        const val OFFLINE_GREY = 0xFF5F6368.toInt()
        const val OFFLINE_TEXT = 0xFFE8EAED.toInt()
    }

    override fun onDetachedFromWindow() {
        ThothPrivacy.stateListener = null
        super.onDetachedFromWindow()
    }
}
