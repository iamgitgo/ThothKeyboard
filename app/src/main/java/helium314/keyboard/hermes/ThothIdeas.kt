// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties

/**
 * Idea System Phase 1 (B/C): Android glue around [ThothIdea.Queue].
 *
 * - Queue lives in `noBackupFilesDir/ideas` (app-private, never in Google backup), every file sealed with an
 *   Android Keystore AES-GCM key. If the Keystore refuses, the idea is STILL kept (never lost) but marked "unsealed":
 *   the capture screen warns "saved on the phone without encryption", the privacy panel counts them (count only), and the
 *   next rewrite of the item seals it again when the Keystore works.
 * - The ONLY network call is `POST /v1/idea` (+ `/v1/stt` for queued voice), both behind [ThothPrivacy.begin] so they show in
 *   the privacy panel (row "Ideas": Mac host only) and obey the kill switch. With the switch on the idea is still saved
 *   locally and sent later. WRITE-ONLY: no route that reads the vault exists, and nothing is ever logged.
 * - Retry: a [JobScheduler] job (needs a network, exponential back-off) plus an immediate try after every Save.
 */
object ThothIdeas {
    private const val DIR = "ideas"
    private const val JOB_ID = 7311
    private val main = Handler(Looper.getMainLooper())
    private val drainLock = java.util.concurrent.locks.ReentrantLock()
    @Volatile private var queue: ThothIdea.Queue? = null

    fun queue(c: Context): ThothIdea.Queue {
        queue?.let { return it }
        synchronized(this) {
            queue?.let { return it }
            val dir = File(c.applicationContext.noBackupFilesDir, DIR).also { it.mkdirs() }
            return ThothIdea.Queue(FileStorage(dir), KeystoreCrypto).also { queue = it }
        }
    }

    internal class FileStorage(private val dir: File) : ThothIdea.Storage {
        override fun names(): List<String> = dir.list()?.filter { !it.endsWith(".tmp") }.orEmpty()
        override fun read(name: String): ByteArray? = try { File(dir, name).takeIf { it.isFile }?.readBytes() } catch (_: Exception) { null }
        override fun write(name: String, bytes: ByteArray) {
            val tmp = File(dir, "$name.tmp")
            tmp.outputStream().use { it.write(bytes); it.fd.sync() }
            if (!tmp.renameTo(File(dir, name))) { tmp.delete(); throw java.io.IOException("rename") }
        }
        override fun delete(name: String) { File(dir, name).delete() }
    }

    /** Leading byte: 1 = Keystore AES-GCM (12-byte iv follows), 0 = plain (only when the Keystore is unusable). */
    internal object KeystoreCrypto : ThothIdea.Crypto {
        private const val ALIAS = "thoth_idea_queue_v1"
        private fun key(): SecretKey? = try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            }.generateKey()
        } catch (_: Exception) { null }

        /** null = the Keystore refused: the QUEUE then stores the item with its own visible "unsealed" marker and flags it (count + warning). Never silent. */
        override fun seal(plain: ByteArray): ByteArray? {
            val k = key() ?: return null
            return try {
                val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, k) }
                byteArrayOf(1) + c.iv + c.doFinal(plain)
            } catch (_: Exception) { null }
        }

        override fun open(sealed: ByteArray): ByteArray? {
            if (sealed.isEmpty() || sealed[0] != 1.toByte()) return null
            val k = key() ?: return null
            return try {
                val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, sealed, 1, 12)) }
                c.doFinal(sealed, 13, sealed.size - 13)
            } catch (_: Exception) { null }
        }
    }

    // ---------------------------------------------------------------- network (every call starts with ThothPrivacy.begin)

    /** POST /v1/idea. Never logs; the answer holds no vault content. */
    internal fun sendIdea(endpoint: String, token: String, id: String, text: String, source: String): ThothIdea.Send {
        if (endpoint.isBlank() || token.isBlank()) return ThothIdea.Send.BadToken
        val priv = try { ThothPrivacy.begin(ThothPrivacy.Feature.IDEAS) } catch (_: HermesException) { return ThothIdea.Send.Offline }
        val conn = try { URL("$endpoint/v1/idea").openConnection() as HttpURLConnection } catch (_: Exception) { priv.end(); return ThothIdea.Send.Rejected }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() }
            conn.connectTimeout = 6_000; conn.readTimeout = 20_000
            conn.requestMethod = "POST"; conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = JSONObject().put("id", id).put("text", text).put("source", source).toString().toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (ThothPrivacy.isOffline()) return ThothIdea.Send.Offline
            return when (code) {
                200 -> ThothIdea.Send.Ok
                401, 403 -> ThothIdea.Send.BadToken
                400, 413 -> ThothIdea.Send.Rejected
                else -> ThothIdea.Send.Retry
            }
        } catch (_: Exception) {
            return if (ThothPrivacy.isOffline()) ThothIdea.Send.Offline else ThothIdea.Send.Retry
        } finally { priv.end(); conn.disconnect() }
    }

    /** One slice (<= 12 s) per Mac call, in order; all-or-nothing: any slice that fails means "try the whole recording again later". */
    internal fun transcribe(endpoint: String, token: String, pcm: ByteArray, one: (ShortArray) -> ThothMacDictation.Reply = { s ->
        ThothStt.transcribe(endpoint, token, s, ThothStt.Handle(), ThothPrivacy.Feature.IDEAS) }): ThothIdea.Tr {
        val parts = ArrayList<String>()
        for (slice in ThothIdea.splitPcm(pcm)) {
            when (val r = one(ThothIdea.pcmToShorts(slice))) {
                is ThothMacDictation.Reply.Text -> if (r.text.isNotBlank()) parts.add(r.text.trim())
                ThothMacDictation.Reply.Offline -> return ThothIdea.Tr.Offline
                ThothMacDictation.Reply.BadToken -> return ThothIdea.Tr.BadToken
                ThothMacDictation.Reply.Unreachable -> return ThothIdea.Tr.Retry
                is ThothMacDictation.Reply.Failed -> return when {
                    r.message.contains("Set endpoint") -> ThothIdea.Tr.BadToken
                    r.message.contains("rejected") -> ThothIdea.Tr.Rejected   // 400/413: the Mac will never take this audio, so do not retry forever
                    else -> ThothIdea.Tr.Retry
                }
            }
        }
        return ThothIdea.Tr.Text(parts.joinToString(" "))
    }

    // ---------------------------------------------------------------- public API (call OFF the main thread unless noted)

    /** Saves [text] to the private queue FIRST, then tries to send it now. Blocking (network): call on a helper thread. */
    fun saveText(c: Context, text: String, source: ThothIdea.Source): ThothIdea.SaveState {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        when (ThothIdea.check(text)) { ThothIdea.Check.EMPTY -> return ThothIdea.SaveState.EMPTY; ThothIdea.Check.TOO_LONG -> return ThothIdea.SaveState.TOO_LONG; else -> {} }
        val item = queue(ctx).addText(text, source, System.currentTimeMillis()) ?: return ThothIdea.SaveState.EMPTY
        return afterAdd(ctx, item.id, voice = false)
    }

    /** Raw 16 kHz PCM16 recording that could not be turned into text now: held privately, sealed, until it can. */
    fun saveVoice(c: Context, pcm: ByteArray): ThothIdea.SaveState {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        val item = queue(ctx).addVoice(pcm, System.currentTimeMillis()) ?: return ThothIdea.SaveState.EMPTY
        scheduleJob(ctx, 5_000)
        return if (ThothPrivacy.isOffline()) ThothIdea.SaveState.QUEUED_OFFLINE else { syncNow(ctx); stateFor(ctx, item.id, voice = true) }
    }

    private fun afterAdd(ctx: Context, id: String, voice: Boolean): ThothIdea.SaveState {
        if (ThothPrivacy.isOffline()) { scheduleJob(ctx, 5_000); return ThothIdea.SaveState.QUEUED_OFFLINE }
        syncNow(ctx)
        return stateFor(ctx, id, voice)
    }

    private fun stateFor(ctx: Context, id: String, voice: Boolean): ThothIdea.SaveState =
        if (queue(ctx).get(id) == null) ThothIdea.SaveState.SYNCED else if (voice) ThothIdea.SaveState.QUEUED_VOICE else ThothIdea.SaveState.QUEUED_TEXT

    /** One drain pass (single at a time). Blocking. Schedules the retry job when something is left. */
    /** [fromJob]: the retry job calls this and re-arms itself through jobFinished(needsReschedule), never by scheduling its own id. */
    fun syncNow(c: Context, force: Boolean = false, fromJob: Boolean = false): ThothIdea.Drain? {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        if (!drainLock.tryLock()) return null // another pass is running; it re-scans the queue before it ends
        try {
            val ep = HermesSettings.endpoint(ctx)
            val tk = HermesSettings.token(ctx).orEmpty()
            val r = queue(ctx).drain({ System.currentTimeMillis() }, { id, text, src -> sendIdea(ep, tk, id, text, src) }, { pcm -> transcribe(ep, tk, pcm) }, force)
            if (fromJob) return r
            if (r.left > 0) scheduleJob(ctx, maxOf(r.nextDelayMs ?: 0L, if (r.stop == ThothIdea.Stop.NONE) 0L else 30_000L))
            else cancelJob(ctx)
            return r
        } finally { drainLock.unlock() }
    }

    fun counts(c: Context): ThothIdea.Counts = queue(c).counts()

    /** Mac speech route for the capture screen's Hinglish mic (memory only; the caller decides what to do on failure). */
    fun transcribeNow(c: Context, pcm: ByteArray): ThothIdea.Tr {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        return transcribe(HermesSettings.endpoint(ctx), HermesSettings.token(ctx).orEmpty(), pcm)
    }

    // ---- unsaved draft: if the screen is left before Save, the text waits (sealed, app-private) and comes back next time ----
    private fun draftFile(c: Context) = File(c.applicationContext.noBackupFilesDir, "idea-draft.bin")

    fun draftSave(c: Context, text: String) {
        try {
            if (text.isBlank()) { draftFile(c).delete(); return }
            // a draft is only a convenience: if the Keystore refuses, no draft is written at all (never plain text on disk)
            val sealed = KeystoreCrypto.seal(text.take(ThothIdea.MAX_CHARS).toByteArray(Charsets.UTF_8)) ?: run { draftFile(c).delete(); return }
            draftFile(c).writeBytes(sealed)
        } catch (_: Exception) {}
    }

    fun draftLoad(c: Context): String? = try {
        draftFile(c).takeIf { it.isFile }?.readBytes()?.let { KeystoreCrypto.open(it) }?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    fun draftClear(c: Context) { try { draftFile(c).delete() } catch (_: Exception) {} }

    fun scheduleJob(c: Context, minLatencyMs: Long) {
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            val info = JobInfo.Builder(JOB_ID, ComponentName(c, ThothIdeaSyncService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(minLatencyMs.coerceAtLeast(1_000L))
                .setOverrideDeadline(3_600_000L + minLatencyMs)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true).build()
            js.schedule(info) // needs ACCESS_NETWORK_STATE in the manifest (a job with a network constraint throws SecurityException without it)
        } catch (_: Exception) { /* capture never depends on the job; the next open of the app retries */ }
    }

    fun cancelJob(c: Context) { try { (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(JOB_ID) } catch (_: Exception) {} }

    fun runOnMain(r: () -> Unit) { main.post(r) }
}

/** Background retry: sends whatever is waiting, then re-schedules itself while something is left. */
class ThothIdeaSyncService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            var again = true // anything left (or another pass busy) = ask Android to run this job again with its exponential back-off
            try { val r = ThothIdeas.syncNow(applicationContext, fromJob = true); again = r == null || r.left > 0 } finally { jobFinished(params, again) }
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters?): Boolean = true
}
