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

/** Handle for one in-flight request: [cancel] really aborts the socket (closed on a helper thread, never the UI thread). */
class HermesCall {
    @Volatile var cancelled = false; private set
    @Volatile internal var conn: HttpURLConnection? = null
    fun cancel() {
        cancelled = true
        val c = conn
        if (c != null) Thread { try { c.disconnect() } catch (_: Exception) {} }.start()
    }
}

object HermesClient {
    const val TIMEOUT_MS = 30_000
    private const val CONNECT_TIMEOUT_MS = 8_000

    /** Blocking call: run OFF the main thread. Never logs text. Throws [HermesException] ("Cancelled" if [call] was cancelled). */
    fun rewrite(endpoint: String, token: String, text: String, mode: HermesMode, call: HermesCall? = null): String {
        if (endpoint.isBlank() || token.isBlank()) throw HermesException("Set endpoint + token in the Thoth Keyboard app")
        val conn = try {
            URL("$endpoint/v1/rewrite").openConnection() as HttpURLConnection
        } catch (_: Exception) { throw HermesException("Bad endpoint URL") }
        try {
            call?.conn = conn
            if (call?.cancelled == true) throw HermesException(HermesErrors.CANCELLED)
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = JSONObject().put("text", text).put("mode", mode.wire).toString().toByteArray()
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code != 200) throw HermesException(HermesErrors.fromHttp(code))
            val res = conn.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(res).optString("result").ifBlank { throw HermesException("Empty reply") }
        } catch (e: HermesException) { throw e
        } catch (e: Exception) {
            if (call?.cancelled == true) throw HermesException(HermesErrors.CANCELLED)
            throw HermesException(HermesErrors.fromException(e))
        }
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
