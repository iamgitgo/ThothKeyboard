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

    private fun call(feature: ThothPrivacy.Feature, endpoint: String, token: String, method: String, path: String, body: JSONObject?, timeoutMs: Int = 30_000,
                      rawBody: String? = null, bytes: ByteArray? = null, contentType: String? = null, userErrors: Boolean = false): String {
        if (endpoint.isBlank() || token.isBlank()) throw HermesException("Set endpoint + token in the Thoth Keyboard app")
        val priv = ThothPrivacy.begin(feature) // kill switch gate + today's count (no text)
        val conn = try { URL("$endpoint$path").openConnection() as HttpURLConnection } catch (_: Exception) { priv.end(); throw HermesException("Bad endpoint URL") }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() }
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (bytes != null) { // Thoth F photo to text: image bytes, never stored
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                conn.outputStream.use { it.write(bytes) }
            } else if (body != null || rawBody != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write((rawBody ?: body.toString()).toByteArray()) }
            }
            val code = conn.responseCode
            priv.ensureOnline()
            if (code == 401) throw HermesException("Token rejected")
            if (code == 413) throw HermesException("Too big for the Mac route")
            if (code == 400) {
                // Thoth F routes answer 400 with a short, fixed sentence (never the text you sent): show it as is
                val msg = if (userErrors) ThothVault.parseError(conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()) else ""
                throw HermesException(msg.ifBlank { "Nothing to send" })
            }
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

    /** My apps (M1): one confirmed send to GGGP (task) or LAJIIIWIBE (lead). [jsonBody] comes from [ThothMyApps]; the answer holds no text. */
    fun appsSend(endpoint: String, token: String, jsonBody: String): String =
        call(ThothPrivacy.Feature.SEND, endpoint, token, "POST", "/v1/apps/send", null, rawBody = jsonBody, userErrors = true)

    fun send(endpoint: String, token: String, target: Target, text: String): String =
        JSONObject(call(ThothPrivacy.Feature.SEND, endpoint, token, "POST", "/v1/send", JSONObject().put("target", target.wire).put("text", text)))
            .optString("result").ifBlank { "Sent" }

    fun action(endpoint: String, token: String, s: Shortcut): String =
        JSONObject(call(ThothPrivacy.Feature.SEND, endpoint, token, "POST", "/v1/action", JSONObject().put("name", s.wire), 70_000))
            .optString("result").ifBlank { "Done" }

    fun sendToMac(endpoint: String, token: String, text: String): String =
        JSONObject(call(ThothPrivacy.Feature.MAC_CLIPS, endpoint, token, "POST", "/v1/clip", JSONObject().put("text", text)))
            .optString("result").ifBlank { "Sent to Mac" }

    // ---------------- Thoth F: Hermes + Obsidian routes (each call is gated by ThothPrivacy, shows in the panel) ----------------

    /** 12 / 18: new note in Obsidian > Keyboard Inbox (never overwrites). Returns the server's short message. */
    fun capture(endpoint: String, token: String, text: String, tags: List<String>): String =
        ThothVault.parseResult(call(ThothPrivacy.Feature.VAULT, endpoint, token, "POST", "/v1/capture", null, rawBody = ThothVault.captureBody(text, tags), userErrors = true))
            .ifBlank { "Saved to Obsidian inbox" }

    /** 13 step 1: the Mac reads the time and says what it would set. Creates NOTHING. */
    fun remindParse(endpoint: String, token: String, text: String): ThothVault.Remind =
        ThothVault.parseRemind(call(ThothPrivacy.Feature.VAULT, endpoint, token, "POST", "/v1/remind", null, rawBody = ThothVault.remindBody(text, false), userErrors = true))
            ?: throw HermesException("Could not read that reminder")

    /** 13 step 2: only after the user tapped \"Set reminder\". Hermes creates one Telegram reminder; the reply says what and when. */
    fun remindSet(endpoint: String, token: String, text: String): ThothVault.Remind =
        ThothVault.parseRemind(call(ThothPrivacy.Feature.VAULT, endpoint, token, "POST", "/v1/remind", null, timeoutMs = 60_000, rawBody = ThothVault.remindBody(text, true), userErrors = true))
            ?: throw HermesException("Reminder not confirmed")

    fun projects(endpoint: String, token: String): List<ThothVault.Project> =
        ThothVault.parseProjects(call(ThothPrivacy.Feature.VAULT, endpoint, token, "GET", "/v1/projects", null, userErrors = true))

    /** 14: one dated line appended under 'From keyboard' on the chosen project page. */
    fun projectNote(endpoint: String, token: String, id: String, text: String): String =
        ThothVault.parseResult(call(ThothPrivacy.Feature.VAULT, endpoint, token, "POST", "/v1/project_note", null, rawBody = ThothVault.projectNoteBody(id, text), userErrors = true))
            .ifBlank { "Added" }

    /** 15: read-only title + path + one-line snippet, max 8 rows. */
    fun search(endpoint: String, token: String, q: String): List<ThothVault.Hit> =
        ThothVault.parseHits(call(ThothPrivacy.Feature.VAULT, endpoint, token, "POST", "/v1/vault_search", null, rawBody = ThothVault.searchBody(q), userErrors = true))

    /** 17: picked image (JPEG/PNG bytes) to text with Apple Vision on the Mac. Not stored there. */
    fun ocr(endpoint: String, token: String, jpeg: ByteArray): String =
        ThothStt.parseText(call(ThothPrivacy.Feature.OCR, endpoint, token, "POST", "/v1/ocr", null, timeoutMs = 60_000, bytes = jpeg, contentType = "image/jpeg", userErrors = true)).orEmpty()

    // ---------------- Idea System Phase 3: Idea Bar + Ideas list (every call starts with ThothPrivacy.begin(IDEA_BAR), counts only) ----------------

    /** GET /v1/ideas: ids, titles, topics, state. Read-only, never a note body. */
    fun ideasList(endpoint: String, token: String, path: String): ThothIdeaBar.Listing =
        ThothIdeaBar.parseList(call(ThothPrivacy.Feature.IDEA_BAR, endpoint, token, "GET", path, null, userErrors = true)) ?: throw HermesException("Ideas unavailable")

    /** POST /v1/idea/{id}/state (Park / Done / Drop / Undo). Registry only. */
    fun ideaState(endpoint: String, token: String, id: String, body: String): String {
        if (!ThothIdeaBar.validId(id)) throw HermesException("Bad idea")
        return ThothIdeaBar.parseState(call(ThothPrivacy.Feature.IDEA_BAR, endpoint, token, "POST", ThothIdeaBar.statePath(id), null, rawBody = body, userErrors = true))
    }

    /** POST /v1/idea/{id}/assist: Title / Clarify / Related / Next step, local model on the Mac, text only, nothing applied. */
    fun ideaAssist(endpoint: String, token: String, id: String, kind: String): String {
        if (!ThothIdeaBar.validId(id)) throw HermesException("Bad idea")
        return ThothIdeaBar.parseText(call(ThothPrivacy.Feature.IDEA_BAR, endpoint, token, "POST", ThothIdeaBar.assistPath(id), null, timeoutMs = 90_000,
            rawBody = ThothIdeaBar.assistBody(kind), userErrors = true)).ifBlank { throw HermesException("No answer, try again") }
    }

    /** POST /v1/idea/{id}/promote: confirm=false previews the exact line; confirm=true (only after the confirm tap) writes it. */
    fun ideaPromote(endpoint: String, token: String, id: String, kind: String, bot: String?, whenText: String?, confirm: Boolean): ThothIdeaBar.Preview {
        if (!ThothIdeaBar.validId(id)) throw HermesException("Bad idea")
        return ThothIdeaBar.parsePromote(call(ThothPrivacy.Feature.IDEA_BAR, endpoint, token, "POST", ThothIdeaBar.promotePath(id), null, timeoutMs = 60_000,
            rawBody = ThothIdeaBar.promoteBody(kind, bot, whenText, confirm), userErrors = true)) ?: throw HermesException("Could not read the answer")
    }

    /** POST /v1/ideas/review: the 'Review this topic' hook (existing review flow on the Mac, answers text + the review note link). */
    fun ideasReview(endpoint: String, token: String, topic: String): ThothIdeaBar.Review =
        ThothIdeaBar.parseReview(call(ThothPrivacy.Feature.IDEA_BAR, endpoint, token, "POST", ThothIdeaBar.REVIEW_PATH, null, timeoutMs = 60_000,
            rawBody = ThothIdeaBar.reviewBody(topic), userErrors = true)) ?: throw HermesException("Could not read the review")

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
