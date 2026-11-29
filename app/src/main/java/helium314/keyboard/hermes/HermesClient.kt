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
    TRANSLATE_ES("translate_es", "ES", true),        // Thoth S: English -> friendly business Spanish (+ back-translation)
    TRANSLATE_EN("translate_en", "ES\u2192EN", true), // Spanish -> English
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
    fun rewrite(endpoint: String, token: String, text: String, mode: HermesMode, call: HermesCall? = null): String =
        rewrite(endpoint, token, text, ModeRef.Builtin(mode), call)

    /** JSON body for /v1/rewrite. Custom modes send mode "custom" + a length-capped custom_instruction; built-ins send no instruction. */
    fun requestBody(text: String, mode: ModeRef): String {
        // kotlinx json (not org.json) so this stays unit-testable on the plain JVM
        val m = linkedMapOf<String, kotlinx.serialization.json.JsonElement>("text" to kotlinx.serialization.json.JsonPrimitive(text))
        when (mode) {
            is ModeRef.Builtin -> m["mode"] = kotlinx.serialization.json.JsonPrimitive(mode.mode.wire)
            is ModeRef.Custom -> {
                m["mode"] = kotlinx.serialization.json.JsonPrimitive(CustomModes.WIRE)
                m["custom_instruction"] = kotlinx.serialization.json.JsonPrimitive(CustomModes.clean(mode.mode.instruction, CustomModes.MAX_INSTRUCTION))
            }
        }
        return kotlinx.serialization.json.JsonObject(m).toString()
    }

    fun rewrite(endpoint: String, token: String, text: String, mode: ModeRef, call: HermesCall? = null): String {
        if (endpoint.isBlank() || token.isBlank()) throw HermesException("Set endpoint + token in the Thoth Keyboard app")
        val priv = ThothPrivacy.begin(ThothPrivacy.Feature.AI_REWRITE) // kill switch gate + today's count (no text)
        val conn = try {
            URL("$endpoint/v1/rewrite").openConnection() as HttpURLConnection
        } catch (_: Exception) { priv.end(); throw HermesException("Bad endpoint URL") }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() } // kill switch cuts the socket
            call?.conn = conn
            if (call?.cancelled == true) throw HermesException(HermesErrors.CANCELLED)
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = requestBody(text, mode).toByteArray()
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            priv.ensureOnline()
            if (code != 200) throw HermesException(HermesErrors.fromHttp(code))
            val res = conn.inputStream.bufferedReader().use { it.readText() }
            priv.ensureOnline()
            return JSONObject(res).optString("result").ifBlank { throw HermesException("Empty reply") }
        } catch (e: HermesException) { throw e
        } catch (e: Exception) {
            if (ThothPrivacy.isOffline()) throw HermesException(ThothPrivacy.OFFLINE_MESSAGE)
            if (call?.cancelled == true) throw HermesException(HermesErrors.CANCELLED)
            throw HermesException(HermesErrors.fromException(e))
        }
        finally { priv.end(); conn.disconnect() }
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
