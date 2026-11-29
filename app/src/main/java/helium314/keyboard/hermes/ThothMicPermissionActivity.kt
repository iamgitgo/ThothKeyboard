// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings

/**
 * v2 build C: first-run microphone permission for the dictation key. A keyboard cannot show the Android permission
 * dialog itself, so this transparent screen explains what the mic does, then asks. Nothing records here.
 */
class ThothMicPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            finish(); return
        }
        AlertDialog.Builder(this)
            .setTitle("Allow voice typing?")
            .setMessage("The mic key types what you say. Thoth Keyboard listens only after you tap the mic, shows a red " +
                "\u201CListening\u201D bar while it does, and stops by itself. Audio and text are not saved or logged, and the mic " +
                "never works in password fields.")
            .setPositiveButton("Allow") { _, _ -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }
            .setNegativeButton("Not now") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (!granted && Build.VERSION.SDK_INT >= 23 && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            // "Don't ask again" was chosen: only the app settings page can fix it
            AlertDialog.Builder(this)
                .setTitle("Microphone is off")
                .setMessage("Turn on Microphone for Thoth Keyboard in the app settings, then tap the mic key again.")
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    finish()
                }
                .setNegativeButton("Close") { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            return
        }
        finish()
    }
}
