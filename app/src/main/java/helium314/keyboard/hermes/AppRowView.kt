// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import java.lang.ref.WeakReference

/**
 * App rows (12-02): the thin row between the icon strip and the keys. This is the Android glue; all decisions are in [AppRowProfiles].
 *  - [AppRowView] is the row itself: a fixed-height (38 dp) horizontal strip of text buttons, GONE when the app has no row.
 *  - [ThothAppRows] picks the row when a field starts (package name + field type only, nothing on screen is read),
 *    keeps the saved choices, and turns the keyboard height into the number the keys get (the row adds no net height).
 * The Obsidian profile keeps its Phase 4 chips: they are drawn by HermesController (a popup laid exactly over this row), this view
 * only holds the place and shows one "Obsidian" chip that reopens the row after the user closed it.
 */
class AppRowView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(strip) }

    init {
        visibility = GONE
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); ThothAppRows.attach(this) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); ThothAppRows.detach(this) }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    /** Draws the row for [r] (or hides the view when null). Colours follow the keyboard theme, so dark and light both read well. */
    fun show(r: AppRowProfiles.Resolved?) {
        strip.removeAllViews()
        if (r == null) { visibility = GONE; return }
        val colors = Settings.getValues().mColors
        setBackgroundColor(colors.get(ColorType.STRIP_BACKGROUND))
        strip.setPadding(dp(4), 0, dp(4), 0)
        if (r.profile.custom) strip.addView(chip(colors, r.profile.label) { HermesController.reopenObsidianRow() }) // the Phase 4 chips are a popup over this row
        else r.buttons.forEach { b ->
            strip.addView(chip(colors, b.label) { HermesController.runAppRow(b, r.profile.snippetFolder) }.also { it.contentDescription = b.long })
        }
        // M1: 'My apps' sits last on every row (Obsidian's included): send the selected / copied text to one of your apps, after a confirm tap
        strip.addView(chip(colors, "My apps") { HermesController.myAppsFromRow() }.also { it.contentDescription = "Send the selected or copied text to one of your apps (asks first)" })
        scroll.scrollTo(0, 0)
        visibility = VISIBLE
    }

    /** Row position (live): above = first child of the keyboard frame (over the icon bar), below = right after the icon bar (old order). */
    fun place(above: Boolean) {
        val p = parent as? ViewGroup ?: return
        val strip = p.findViewById<View>(R.id.strip_container) ?: return
        val i = p.indexOfChild(this); val s = p.indexOfChild(strip)
        if (above && i == 0 || !above && i == s + 1) return
        val lp = layoutParams
        p.removeView(this)
        p.addView(this, if (above) 0 else p.indexOfChild(strip) + 1, lp)
    }

    private var restore: Runnable? = null

    /** Shows a short message in the row itself for 2.5 s (Android toasts can be switched off for the app, and then nothing would show). */
    fun flash(msg: String) {
        if (visibility != VISIBLE) return
        val colors = Settings.getValues().mColors
        restore?.let { removeCallbacks(it) }
        strip.removeAllViews()
        strip.addView(TextView(context).apply {
            text = msg; textSize = 13f; maxLines = 1; setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(colors.get(ColorType.KEY_TEXT)); setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
            gravity = Gravity.CENTER_VERTICAL
        })
        scroll.scrollTo(0, 0)
        restore = Runnable { show(ThothAppRows.current) }.also { postDelayed(it, 2500) }
    }

    private fun chip(colors: helium314.keyboard.latin.common.Colors, label: String, onTap: () -> Unit) = TextView(context).apply {
        text = label; textSize = 13f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; maxLines = 1
        setTextColor(colors.get(ColorType.KEY_TEXT))
        setPadding(dp(11), 0, dp(11), 0)
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)) }
        isClickable = true
        setOnClickListener { onTap() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30)).apply { setMargins(dp(3), 0, dp(3), 0) }
    }
}

object ThothAppRows {
    private const val PREFS = "hermes_ai"
    private const val KEY_CFG = "app_rows_cfg"
    private const val KEY_KEEP_MIGRATED = "approw_keep_off_migrated" // flag: the keep-height-OFF migration has run once
    private var host: WeakReference<AppRowView>? = null

    /** The row for the field in front of you (null = no row). Memory only. */
    @Volatile var current: AppRowProfiles.Resolved? = null
        private set

    /** Apps seen without a profile, newest first (names only, memory only): the picker in Settings > App rows. */
    val recent = ArrayDeque<String>()

    fun attach(v: AppRowView) { host = WeakReference(v); v.show(current) }
    fun detach(v: AppRowView) { if (host?.get() === v) host = null }
    fun view(): AppRowView? = host?.get()?.takeIf { it.visibility == View.VISIBLE && it.width > 0 }

    fun isActive(p: AppRowProfiles.Profile) = current?.profile == p

    /** A one-line message in the row (for the row's own refusals: "Select the text first"). */
    fun flash(msg: String) { host?.get()?.flash(msg) }

    // ---------------- saved choices ----------------

    fun config(c: Context): AppRowProfiles.Config {
        val ctx = c.applicationContext
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var base = AppRowProfiles.parse(sp.getString(KEY_CFG, null))
        if (!sp.getBoolean(KEY_KEEP_MIGRATED, false)) { // 12-16: one-time, "Row adds no height" goes OFF so letter keys stay full size; the setting stays in Settings > App rows
            base = ThothHeight.migrateKeepOff(base, false)
            sp.edit().putString(KEY_CFG, AppRowProfiles.serialize(base)).putBoolean(KEY_KEEP_MIGRATED, true).apply()
        }
        // One switch for Obsidian: the Phase 4 "Obsidian helper row" setting, so the old screen and the new list always agree
        return AppRowProfiles.withOn(base, AppRowProfiles.Profile.OBSIDIAN, ThothObsidian.rowOn(ctx))
    }

    fun save(c: Context, cfg: AppRowProfiles.Config) {
        val ctx = c.applicationContext
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CFG, AppRowProfiles.serialize(cfg)).apply()
        ThothObsidian.setRowOn(ctx, cfg.isOn(AppRowProfiles.Profile.OBSIDIAN))
        keep = cfg.keepTotalHeight; rowScale = cfg.rowScale // cached values follow the save (height bar, Settings)
    }

    /** Master switch off = nothing of this feature draws and the keys are exactly as the slider says. */
    fun masterOn(c: Context) = config(c).master

    // ---------------- when a field starts ----------------

    /** Picks the row for this field (package + declared field type only) and shows or hides it. Cheap; safe to call twice. */
    fun prepare(c: Context, info: EditorInfo?) {
        if (info == null) return
        try {
            val ctx = c.applicationContext ?: return
            val pkg = info.packageName
            val cfg = config(ctx)
            val hide = AppRowProfiles.hideReason(ThothPrivacy.settings(), pkg, info.inputType, info.hintText, info.label, info.privateImeOptions, ThothLockGuard.locked(ctx))
            // W1: web apps all say com.android.chrome; the Thoth Window helper (if installed + switched on) names the one in front
            val web = if (pkg != null && pkg in AppRowProfiles.WEB_HOSTS && hide == null) ThothWindowClient.current(ctx) else null
            val r = AppRowProfiles.resolve(pkg, cfg, hide != null, web)
            if (r == null && !pkg.isNullOrBlank() && hide == null && AppRowProfiles.profileOf(pkg) == null && pkg != ctx.packageName) {
                recent.remove(pkg); recent.addFirst(pkg); while (recent.size > 8) recent.removeLast()
            }
            current = r; keep = cfg.keepTotalHeight; lastAbove = cfg.rowAbove; rowScale = cfg.rowScale
            host?.get()?.place(cfg.rowAbove) // live: the order follows the setting at the next field
            host?.get()?.show(r)
        } catch (_: Exception) { // a problem in the row must never stop typing: no row, keys at the slider height
            current = null
            try { host?.get()?.show(null) } catch (_: Exception) {}
        }
    }

    // ---------------- height ----------------

    private fun rowPx(res: Resources) = if (current != null) Math.ceil((AppRowProfiles.ROW_DP * res.displayMetrics.density).toDouble()).toInt() else 0 // rounded UP so the row never adds a pixel

    /** Core hook (ResourceUtils.getKeyboardHeight): the key area height. With a row the keys give up the row's height. */
    @JvmStatic fun keyHeight(res: Resources, defaultPx: Int, scale: Float): Int =
        AppRowProfiles.keysHeightPx(defaultPx, effectiveScale(scale), rowPx(res), keep)

    /** Core hook (ResourceUtils, KeyboardView): the height scale in force. [plain] = HeliBoard's own pref; with a row the remembered row size wins. */
    @JvmStatic fun effectiveScale(plain: Float): Float = ThothHeight.scaleFor(current != null, plain, rowScale)

    /** The saved config changed from outside prepare() (the height bar): refresh the cached row size / keep flag. */
    fun refresh(c: Context) { val cfg = config(c); keep = cfg.keepTotalHeight; rowScale = cfg.rowScale }

    @Volatile private var lastAbove = true
    @Volatile private var keep = false // cached from the saved choices in prepare()
    @Volatile private var rowScale: Float? = null // remembered key height for apps with a row (null = same as the plain size)

    /** Core hook (KeyboardSwitcher.updateInsets): the row sits above the keys, so the visible top moves up by its height. */
    @JvmStatic fun shownHeightPx(): Int = host?.get()?.takeIf { it.visibility == View.VISIBLE }?.height ?: 0
}
