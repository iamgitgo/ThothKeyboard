// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client for the Mac's speech route `POST /v1/stt` (Hinglish dictation). One call = one audio chunk (16 kHz mono PCM16
 * as a WAV body), the reply is `{"text": "..."}` in roman letters. Same Bearer token and Tailscale endpoint as the
 * rewrite route. Every call starts with [ThothPrivacy.begin] (kill switch + today's count), so it shows in the privacy
 * panel as "Voice (Hinglish)" with the Mac host only. Audio and text are never stored or logged; the chunk exists only
 * in memory and in the socket.
 */
object ThothStt {
    const val SAMPLE_RATE = 16_000
    /** Server refuses bodies over this (HTTP 413). A 12 s chunk is ~385 KB. */
    const val MAX_BODY_BYTES = 1_000_000
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 30_000

    /** One in-flight request; [cancel] cuts the socket (on a helper thread, never the UI thread). */
    class Handle {
        @Volatile var cancelled = false; private set
        @Volatile internal var conn: HttpURLConnection? = null
        fun cancel() {
            cancelled = true
            val c = conn
            if (c != null) Thread { try { c.disconnect() } catch (_: Exception) {} }.start()
        }
    }

    /** 44-byte WAV header + little-endian PCM16 mono. */
    fun wav(pcm: ShortArray, rate: Int = SAMPLE_RATE): ByteArray {
        val dataLen = pcm.size * 2
        val out = ByteArray(44 + dataLen)
        fun put32(at: Int, v: Int) { for (i in 0..3) out[at + i] = (v shr (8 * i) and 0xFF).toByte() }
        fun put16(at: Int, v: Int) { out[at] = (v and 0xFF).toByte(); out[at + 1] = (v shr 8 and 0xFF).toByte() }
        "RIFF".forEachIndexed { i, c -> out[i] = c.code.toByte() }
        put32(4, 36 + dataLen)
        "WAVEfmt ".forEachIndexed { i, c -> out[8 + i] = c.code.toByte() }
        put32(16, 16); put16(20, 1); put16(22, 1); put32(24, rate); put32(28, rate * 2); put16(32, 2); put16(34, 16)
        "data".forEachIndexed { i, c -> out[36 + i] = c.code.toByte() }
        put32(40, dataLen)
        for (i in pcm.indices) put16(44 + i * 2, pcm[i].toInt())
        return out
    }

    /** Pull `text` out of the JSON reply without a JSON library (the reply is one flat object). */
    fun parseText(body: String): String? = try {
        val el = kotlinx.serialization.json.Json.parseToJsonElement(body)
        (el as? kotlinx.serialization.json.JsonObject)?.get("text")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
    } catch (_: Exception) { null }

    /** HTTP status + body -> what the session should do. Pure, tested. */
    fun replyFromHttp(code: Int, body: String): ThothMacDictation.Reply = when (code) {
        200 -> ThothMacDictation.Reply.Text(parseText(body).orEmpty())
        401, 403 -> ThothMacDictation.Reply.BadToken
        400, 413 -> ThothMacDictation.Reply.Failed("Voice chunk was rejected \u2014 try again")
        else -> ThothMacDictation.Reply.Failed("The Mac could not turn that into text \u2014 try again")
    }

    /** Blocking: call OFF the main thread. Never throws; connection problems are [ThothMacDictation.Reply.Unreachable]. */
    fun transcribe(endpoint: String, token: String, pcm: ShortArray, handle: Handle,
                   feature: ThothPrivacy.Feature = ThothPrivacy.Feature.VOICE_HINGLISH): ThothMacDictation.Reply {
        if (endpoint.isBlank() || token.isBlank()) return ThothMacDictation.Reply.Failed("Set endpoint + token in the Thoth Keyboard app")
        val priv = try { ThothPrivacy.begin(feature) } catch (_: HermesException) { return ThothMacDictation.Reply.Offline }
        val conn = try { URL("$endpoint/v1/stt").openConnection() as HttpURLConnection } catch (_: Exception) {
            priv.end(); return ThothMacDictation.Reply.Failed("Bad endpoint URL")
        }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() }
            handle.conn = conn
            if (handle.cancelled) return ThothMacDictation.Reply.Offline
            val body = wav(pcm)
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "audio/wav")
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (ThothPrivacy.isOffline()) return ThothMacDictation.Reply.Offline
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (ThothPrivacy.isOffline()) return ThothMacDictation.Reply.Offline
            return replyFromHttp(code, text)
        } catch (e: IOException) {
            return if (ThothPrivacy.isOffline() || handle.cancelled) ThothMacDictation.Reply.Offline else ThothMacDictation.Reply.Unreachable
        } catch (e: Exception) {
            return if (ThothPrivacy.isOffline() || handle.cancelled) ThothMacDictation.Reply.Offline else ThothMacDictation.Reply.Failed("Voice failed")
        } finally { priv.end(); conn.disconnect() }
    }
}
