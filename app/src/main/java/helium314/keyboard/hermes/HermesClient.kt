// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.text.InputType
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Modes sent to the Hermes route. [wire] is the server-side mode name. */
enum class HermesMode(val wire: String, val label: String, val more: Boolean = false) {
    FIX("fix", "Fix"),
    SHORTER("shorter", "Shorter"),
    HINGLISH("hinglish", "Hinglish"),
    TRANSLATE("translate", "EN\u2194HI"),
    POLITE("polite", "Polite", true),
    FIRM("firm", "Firm", true),
    CASUAL("casual", "Casual", true),
    EXPAND("expand", "Expand", true),
    FORMAL("formal", "Formal", true),
    FRIENDLY("friendly", "Friendly", true),
    CONFIDENT("confident", "Confident", true),
    APOLOGY("apology", "Apologetic", true),
    REPLY("reply", "Reply for me", true),
    TELEGRAM("telegram", "Telegram", true),
}

class HermesException(message: String) : Exception(message)

object HermesClient {
    const val TIMEOUT_MS = 30_000

    /** Blocking call: run OFF the main thread. Never logs text. */
    fun rewrite(endpoint: String, token: String, text: String, mode: HermesMode): String {
        if (endpoint.isBlank() || token.isBlank()) throw HermesException("Set endpoint + token in the Thoth Keyboard app")
        val conn = try {
            URL("$endpoint/v1/rewrite").openConnection() as HttpURLConnection
        } catch (_: Exception) { throw HermesException("Bad endpoint URL") }
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = JSONObject().put("text", text).put("mode", mode.wire).toString().toByteArray()
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code == 401) throw HermesException("Token rejected")
            if (code == 413) throw HermesException("Text too long")
            if (code != 200) throw HermesException("Server error $code")
            val res = conn.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(res).optString("result").ifBlank { throw HermesException("Empty reply") }
        } catch (e: HermesException) { throw e
        } catch (_: java.net.SocketTimeoutException) { throw HermesException("Timed out (30s)")
        } catch (_: java.io.IOException) { throw HermesException("Can't reach Hermes (offline / Tailscale off?)")
        } catch (_: Exception) { throw HermesException("Failed") }
        finally { conn.disconnect() }
    }

    /** Password, numeric-password, visible-password and e-mail fields: AI key stays disabled. */
    fun isBlockedInputType(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_NUMBER) return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        if (cls != InputType.TYPE_CLASS_TEXT) return false
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
            || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            || variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
    }
}
