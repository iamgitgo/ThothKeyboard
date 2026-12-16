// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Android side of [ThothApps]: turns the pure launch data into an Intent and starts it. One explicit component per app (phone
 * test T0), so there is never a chooser and never the wrong WebAPK. The "Jump back" list (place ids only, no text) is stored here.
 * Returns a short message for a toast, or null when the app was started.
 */
object ThothAppsGlue {
    /** Opens [place]; the selection only matters for places with a search parameter. Records the place for "Jump back". */
    fun open(c: Context, place: ThothApps.Place, selection: String?): String? {
        val launch = ThothApps.launchFor(place, selection) ?: return "Nothing to open for ${place.label}"
        val intent = Intent(launch.action).setComponent(ComponentName(launch.pkg, launch.cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launch.uri?.let { intent.data = Uri.parse(it) }
        if (launch.categoryLauncher) intent.addCategory(Intent.CATEGORY_LAUNCHER)
        return try {
            c.startActivity(intent)
            HermesSettings.setJumpRaw(c, ThothApps.pushRecent(HermesSettings.jumpRaw(c), place.id))
            null
        } catch (_: Exception) { "${place.label}: that app is not installed" }
    }

    /**
     * My apps (M1): opens [url] in one WebAPK (explicit component, no chooser) WITHOUT touching the Jump back list.
     * The caller has already passed the confirm tap and the kill-switch gate. Returns a toast message on failure, null when started.
     */
    fun openUrlIn(c: Context, pkg: String, url: String, name: String): String? {
        val intent = Intent(ThothApps.ACTION_VIEW).setComponent(ComponentName(pkg, ThothApps.WEBAPK_LAUNCHER)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent.data = Uri.parse(url)
        return try { c.startActivity(intent); null } catch (_: Exception) { "$name: that app is not installed" }
    }

    fun openItem(c: Context, itemId: String, selection: String?): String? {
        val place = ThothApps.place(itemId) ?: return "Unknown place"
        return open(c, place, selection)
    }

    /** "Jump back" item: reopens the place at that slot of the recent list (no selection, no search). */
    fun jump(c: Context, itemId: String): String? {
        val place = ThothApps.jumpTarget(HermesSettings.jumpRaw(c), itemId) ?: return "Nothing to jump back to yet"
        return open(c, place, null)
    }
}
