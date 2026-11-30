// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * "Translate with Thoth": appears in the text-selection menu of other apps (ACTION_PROCESS_TEXT).
 * Read-only: it receives ONLY the text the user selected, after the user tapped the menu entry, shows the translation in a
 * small bottom sheet (Copy / Reply draft / flip direction / Close) and never writes back into the other app (we do not return
 * a result, so the selection stays untouched) and never sends anything. Text lives in memory for this screen only; no logging.
 * Every network call goes through [HermesClient.rewrite] which starts with [ThothPrivacy.begin] (kill switch + counter).
 */
class ThothTranslateActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var call: HermesCall? = null
    private var original = ""
    private var direction = ThothTranslate.Direction.TO_ENGLISH
    private var result: String? = null
    private var replyDraft: String? = null
    private var replyBack: String? = null
    private var busyText: String? = null
    private var error: String? = null
    private var spanishApp = false

    private lateinit var box: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThothPrivacy.attach(this) // no store = fail closed
        val text = if (intent?.action == Intent.ACTION_PROCESS_TEXT)
            ThothTranslate.extract(intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)) else null
        if (text == null) { finish(); return }
        original = text
        val pkg = ThothTranslate.packageFromReferrer(referrer?.toString())
        spanishApp = HermesSettings.spanishModeOn(this, pkg)
        direction = ThothTranslate.defaultDirection(text, spanishApp)

        // Full-screen transparent window with a light scrim (tap outside = close) and the sheet pinned to the bottom,
        // so the app the text was selected in stays visible behind it.
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(0x66000000); setOnClickListener { finish() } }
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; isClickable = true // taps inside the sheet must not reach the scrim
            setPadding(dp(16).toInt(), dp(14).toInt(), dp(16).toInt(), dp(14).toInt())
            background = GradientDrawable().apply { setColor(0xFF1C2B33.toInt()); cornerRadii = floatArrayOf(dp(18f), dp(18f), dp(18f), dp(18f), 0f, 0f, 0f, 0f) }
        }
        root.addView(box, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)
        translate()
    }

    override fun onDestroy() { call?.cancel(); call = null; super.onDestroy() }

    private fun dp(n: Int) = n * resources.displayMetrics.density
    private fun dp(n: Float) = n * resources.displayMetrics.density

    private fun translate() {
        result = null; replyDraft = null; replyBack = null; error = null
        // Thoth H: text selected inside a banking / payment app is never sent anywhere
        if (ThothAppBlock.isBankPackage(ThothTranslate.packageFromReferrer(referrer?.toString()), ThothPrivacy.settings())) { error = ThothAppBlock.OFF_MESSAGE; render(); return }
        if (ThothPrivacy.isOffline()) { error = ThothPrivacy.OFFLINE_MESSAGE; render(); return } // kill switch first: nothing opens
        val endpoint = HermesSettings.endpoint(this); val token = HermesSettings.token(this)
        if (endpoint.isBlank() || token.isNullOrBlank()) { error = "Set endpoint + token in the Thoth Keyboard app"; render(); return }
        val c = HermesCall(); call?.cancel(); call = c
        busyText = "Translating\u2026"; render()
        val text = original; val dir = direction
        Thread {
            val r = try { Result.success(ThothTranslate.translate(endpoint, token, text, dir.mode, c)) } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (isDestroyed || c !== call || c.cancelled) return@post
                busyText = null
                r.onSuccess { result = guard(it.text); } .onFailure { error = it.message ?: "Failed" }
                render()
            }
        }.start()
    }

    /** No Devanagari ever (Amit 11-29): the translations are Spanish/English, so a stray script means a bad answer. */
    private fun guard(s: String): String? = if (ThothRoman.containsDevanagari(s)) null else s

    private fun replyDraftNow() {
        val endpoint = HermesSettings.endpoint(this); val token = HermesSettings.token(this) ?: return
        if (ThothAppBlock.isBankPackage(ThothTranslate.packageFromReferrer(referrer?.toString()), ThothPrivacy.settings())) { error = ThothAppBlock.OFF_MESSAGE; render(); return }
        if (ThothPrivacy.isOffline()) { error = ThothPrivacy.OFFLINE_MESSAGE; render(); return }
        val c = HermesCall(); call?.cancel(); call = c
        busyText = "Writing a reply\u2026"; error = null; render()
        val text = original
        Thread {
            val r = try {
                val reply = HermesClient.rewrite(endpoint, token, text, HermesMode.REPLY, c) // replies in the message's own language
                val back = try { HermesClient.rewrite(endpoint, token, reply, HermesMode.TRANSLATE_EN, c) } catch (e: HermesException) {
                    if (c.cancelled || e.message == ThothPrivacy.OFFLINE_MESSAGE) throw e else null
                }
                Result.success(reply to back)
            } catch (e: HermesException) { Result.failure(e) }
            main.post {
                if (isDestroyed || c !== call || c.cancelled) return@post
                busyText = null
                r.onSuccess { replyDraft = guard(it.first); replyBack = it.second }.onFailure { error = it.message ?: "Failed" }
                render()
            }
        }.start()
    }

    private fun copy(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Thoth", text))
        android.widget.Toast.makeText(this, "Copied", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun chip(t: String, accent: Boolean = false, onTap: () -> Unit) = TextView(this).apply {
        text = t; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding(dp(12).toInt(), dp(8).toInt(), dp(12).toInt(), dp(8).toInt())
        background = GradientDrawable().apply { cornerRadius = dp(16f); setColor(if (accent) 0xFF1565C0.toInt() else 0xFF455A64.toInt()) }
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(3).toInt(), 0, dp(3).toInt(), 0) }
        setOnClickListener { onTap() }
    }

    private fun render() {
        box.removeAllViews()
        box.addView(label("Thoth \u00b7 ${direction.title}" + if (spanishApp) " \u00b7 Spanish mode" else "", 12f, 0xFF90A4AE.toInt()))
        busyText?.let {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10).toInt(), 0, dp(6).toInt()) }
            row.addView(ProgressBar(this).apply { isIndeterminate = true; layoutParams = LinearLayout.LayoutParams(dp(26).toInt(), dp(26).toInt()) })
            row.addView(label("  $it", 15f, Color.WHITE))
            box.addView(row)
        }
        error?.let { box.addView(label(it, 15f, 0xFFFFAB91.toInt()).apply { setPadding(0, dp(8).toInt(), 0, dp(4).toInt()) }) }
        result?.let { box.addView(label(it, 17f, Color.WHITE).apply { setPadding(0, dp(8).toInt(), 0, dp(4).toInt()); setTextIsSelectable(true) }) }
        if (busyText == null && result == null && error == null)
            box.addView(label("The AI answer was not usable \u2014 try again", 15f, 0xFFFFAB91.toInt()))
        replyDraft?.let { d ->
            box.addView(label("Reply draft", 12f, 0xFF90A4AE.toInt()).apply { setPadding(0, dp(8).toInt(), 0, 0) })
            box.addView(label(d, 16f, Color.WHITE).apply { setTextIsSelectable(true) })
            ThothTranslate.backLine(replyBack)?.let { box.addView(label(it, 13f, 0xFFB0BEC5.toInt())) }
        }
        val buttons = LinearLayout(this).apply { setPadding(0, dp(10).toInt(), 0, 0) }
        if (busyText != null) {
            buttons.addView(chip("Cancel") { call?.cancel(); call = null; finish() })
        } else {
            val shown = replyDraft ?: result
            buttons.addView(chip("Copy", accent = true) { shown?.let { copy(it) } }.also { it.isEnabled = shown != null; it.alpha = if (shown != null) 1f else 0.4f })
            if (direction == ThothTranslate.Direction.TO_ENGLISH && result != null && replyDraft == null)
                buttons.addView(chip("Reply draft") { replyDraftNow() })
            buttons.addView(chip(if (direction == ThothTranslate.Direction.TO_ENGLISH) "\u2192 Spanish" else "\u2192 English") { direction = direction.flipped(); translate() })
            buttons.addView(chip("Close") { finish() })
        }
        box.addView(buttons)
    }
}
