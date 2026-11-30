// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.widget.Toast
import java.util.Calendar

/**
 * Idea capture v2 (11-30): the INVISIBLE trampoline. Theme.NoDisplay, finishes at once, shows nothing of its own.
 * It asks Obsidian to create a NEW note in MainSync/_New Notes Inbox/ (obsidian://new, see [ThothObsidianIdea]) and Amit
 * types or dictates there with the Thoth keyboard. Entry points: the strip Idea icon, Command layer I, the share sheet
 * "Add to Ideas" (alias, SEND text/plain), and the launcher / lock-screen shortcut "New idea" (alias, MAIN).
 *
 * The phone never writes into the vault itself. No text is logged or stored: only the file NAMES handed out recently are
 * remembered (to add seconds when two ideas fall in the same minute). On a secure lock screen the phone asks for the
 * unlock first and then Obsidian opens; this activity needs no special handling for that.
 */
class ThothNewIdeaActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val text = when (intent?.action) {
                Intent.ACTION_SEND -> intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                else -> intent?.getStringExtra(EXTRA_TEXT)
            }
            launch(this, text)
        } catch (_: Exception) { /* nothing to show; never log */ }
        finish() // NoDisplay requires finishing before onResume
        if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        else @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    companion object {
        const val EXTRA_TEXT = "org.thoth.keyboard.extra.IDEA_TEXT"
        private const val PREFS = "thoth_idea_obsidian"
        private const val KEY_NAMES = "recent_names"

        /** Intent that starts the trampoline from the keyboard (a service context needs NEW_TASK). [text] null = empty note. */
        fun intent(ctx: Context, text: String? = null): Intent =
            Intent(ctx, ThothNewIdeaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .apply { if (text != null) putExtra(EXTRA_TEXT, text) }

        /** Starts the trampoline; any failure is swallowed (the keyboard must never crash because of this). */
        fun start(ctx: Context, text: String? = null): Boolean = try { ctx.startActivity(intent(ctx, text)); true } catch (_: Exception) { false }

        /** Builds the plan, puts long text on the clipboard first, and opens Obsidian. Returns the plan used, or null when Obsidian could not be opened. */
        fun launch(ctx: Context, text: String?, now: Calendar = Calendar.getInstance()): ThothObsidianIdea.Plan? {
            val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stored = p.getString(KEY_NAMES, null)
            val plan = ThothObsidianIdea.plan(now, text, ThothObsidianIdea.recentNames(stored))
            if (plan.via == ThothObsidianIdea.Via.CLIPBOARD) {
                // the previous clipboard content is NOT restored (documented); marked sensitive so Android hides the preview
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("idea", plan.clipboardText)
                if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                cm.setPrimaryClip(clip)
            }
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(plan.uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val ok = try { ctx.startActivity(Intent(view).setPackage(ThothObsidianIdea.PACKAGE)); true }
            catch (_: ActivityNotFoundException) {
                try { ctx.startActivity(view); true } catch (_: ActivityNotFoundException) { false }
            }
            if (!ok) { Toast.makeText(ctx.applicationContext, "Obsidian is not installed", Toast.LENGTH_LONG).show(); return null }
            p.edit().putString(KEY_NAMES, ThothObsidianIdea.rememberName(stored, plan.name)).apply()
            return plan
        }
    }
}
