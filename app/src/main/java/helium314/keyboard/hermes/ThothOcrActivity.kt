// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast

/**
 * Thoth F: "Photo to text". A keyboard cannot open a picker itself, so this transparent screen opens the system picker
 * (Android photo picker; document picker on older Android), shrinks the chosen image in memory, sends it to the Mac's
 * `/v1/ocr` (Apple Vision) and parks the text in [ThothOcr] for the keyboard's preview bar. Only started by the user's tap,
 * only reads the ONE image that was picked, writes nothing to disk, logs nothing, and does nothing while offline mode is on.
 */
class ThothOcrActivity : Activity() {
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThothPrivacy.attach(this)
        if (ThothPrivacy.isOffline()) { toast(ThothPrivacy.OFFLINE_MESSAGE); finish(); return }
        started = savedInstanceState?.getBoolean(KEY_STARTED) == true
        if (!started) { started = true; pick() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_STARTED, started)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun pick() {
        val intents = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= 33) intents.add(Intent(MediaStore.ACTION_PICK_IMAGES))
        intents.add(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"))
        for (i in intents) {
            try { startActivityForResult(i, REQ); return } catch (_: Exception) { /* try the next picker */ }
        }
        toast("No picture picker found"); finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri: Uri? = if (requestCode == REQ && resultCode == RESULT_OK) data?.data else null
        if (uri == null) { finish(); return }
        val app = applicationContext
        val endpoint = HermesSettings.endpoint(app)
        val token = HermesSettings.token(app)
        if (endpoint.isBlank() || token.isNullOrBlank()) { toast("Set endpoint + token in the Thoth Keyboard app"); finish(); return }
        toast("Reading the text\u2026")
        val cr = contentResolver
        Thread {
            val res = try {
                val jpeg = ThothOcr.prepare(cr, uri)
                Result.success(HermesMac.ocr(endpoint, token, jpeg))
            } catch (e: HermesException) { Result.failure(e) } catch (e: Exception) { Result.failure(HermesException("Could not read that image")) }
            runOnUiThread {
                val text = res.getOrNull()
                when {
                    text == null -> toast(res.exceptionOrNull()?.message ?: "Failed")
                    text.isBlank() -> toast("No text found in that picture")
                    else -> { ThothOcr.store(text); toast("Text ready \u2014 shown above the keyboard"); HermesController.onScanReady() }
                }
                finish()
            }
        }.start()
    }

    companion object {
        private const val REQ = 4711
        private const val KEY_STARTED = "started"
    }
}
