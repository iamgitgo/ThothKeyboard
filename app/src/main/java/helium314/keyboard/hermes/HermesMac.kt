// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Phase 3-4 calls to the token-locked Hermes route (Tailscale only): send text, capture, shortcut actions,
 * Mac clipboard. Blocking: always call OFF the main thread. Never logs any text.
 */
object HermesMac {
    enum class Target(val wire: String, val label: String) {
        HERMES("hermes", "To Hermes"),
        LOOP("loop", "Open Loops"),
        VAULT("vault", "Obsidian"),
    }

    enum class Shortcut(val wire: String, val label: String) {
        YOGA_TV("yoga_tv", "Yoga on TV"),
        TV_PAUSE("tv_pause", "Pause TV"),
        NEST_HUB("nest_hub", "Nest Hub"),
    }

    private fun call(feature: ThothPrivacy.Feature, endpoint: String, token: String, method: String, path: String, body: JSONObject?, timeoutMs: Int = 30_000): String {
        if (endpoint.isBlank() || token.isBlank()) throw HermesException("Set endpoint + token in the Thoth Keyboard app")
        val priv = ThothPrivacy.begin(feature) // kill switch gate + today's count (no text)
        val conn = try { URL("$endpoint$path").openConnection() as HttpURLConnection } catch (_: Exception) { priv.end(); throw HermesException("Bad endpoint URL") }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() }
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            priv.ensureOnline()
            if (code == 401) throw HermesException("Token rejected")
            if (code == 400) throw HermesException("Nothing to send")
            if (code != 200) throw HermesException("Failed (server $code)")
            return conn.inputStream.bufferedReader().use { it.readText() }.also { priv.ensureOnline() }
        } catch (e: HermesException) { throw e
        } catch (e: Exception) {
            if (ThothPrivacy.isOffline()) throw HermesException(ThothPrivacy.OFFLINE_MESSAGE)
            when (e) {
                is java.net.SocketTimeoutException -> throw HermesException("Timed out")
                is java.io.IOException -> throw HermesException("Can't reach Hermes (offline / Tailscale off?)")
                else -> throw HermesException("Failed")
            }
        }
        finally { priv.end(); conn.disconnect() }
    }

    fun send(endpoint: String, token: String, target: Target, text: String): String =
        JSONObject(call(ThothPrivacy.Feature.SEND, endpoint, token, "POST", "/v1/send", JSONObject().put("target", target.wire).put("text", text)))
            .optString("result").ifBlank { "Sent" }

    fun action(endpoint: String, token: String, s: Shortcut): String =
        JSONObject(call(ThothPrivacy.Feature.SEND, endpoint, token, "POST", "/v1/action", JSONObject().put("name", s.wire), 70_000))
            .optString("result").ifBlank { "Done" }

    fun sendToMac(endpoint: String, token: String, text: String): String =
        JSONObject(call(ThothPrivacy.Feature.MAC_CLIPS, endpoint, token, "POST", "/v1/clip", JSONObject().put("text", text)))
            .optString("result").ifBlank { "Sent to Mac" }

    fun macClips(endpoint: String, token: String): List<String> {
        val arr = JSONObject(call(ThothPrivacy.Feature.MAC_CLIPS, endpoint, token, "GET", "/v1/clip", null)).optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map { arr.getString(it) }
    }
}

/** Per-app strip profiles: which chips lead the main page, chosen from the foreground app's package. */
enum class AppProfile(val label: String, val modes: List<HermesMode>, val quick: List<HermesMac.Target>) {
    DEFAULT("Default", listOf(HermesMode.FIX, HermesMode.SHORTER, HermesMode.HINGLISH, HermesMode.TRANSLATE), emptyList()),
    WHATSAPP("WhatsApp", listOf(HermesMode.REPLY, HermesMode.FIX, HermesMode.HINGLISH, HermesMode.POLITE, HermesMode.SHORTER), emptyList()),
    TELEGRAM("Telegram", listOf(HermesMode.REPLY, HermesMode.TELEGRAM, HermesMode.FIX, HermesMode.HINGLISH, HermesMode.CASUAL), emptyList()),
    BROWSER("Browser", listOf(HermesMode.FIX, HermesMode.TRANSLATE, HermesMode.SHORTER), listOf(HermesMac.Target.VAULT, HermesMac.Target.HERMES));

    companion object {
        private val whatsapp = setOf("com.whatsapp", "com.whatsapp.w4b")
        private val telegram = setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus")
        private val browsers = setOf("com.android.chrome", "org.mozilla.firefox", "org.mozilla.fenix", "com.sec.android.app.sbrowser",
            "com.brave.browser", "com.microsoft.emmx", "com.opera.browser", "com.duckduckgo.mobile.android", "com.kiwibrowser.browser")

        fun forPackage(pkg: String?): AppProfile = when {
            pkg == null -> DEFAULT
            pkg in whatsapp -> WHATSAPP
            pkg in telegram -> TELEGRAM
            pkg in browsers -> BROWSER
            else -> DEFAULT
        }
    }
}
