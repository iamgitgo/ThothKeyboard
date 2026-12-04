// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale

/**
 * Diary D3: Android glue around the pure pieces ([ThothDiaryRank], [ThothDiaryQueue], [ThothDiaryCache], [ThothDiaryLogic]).
 *
 * - Everything the owner taps goes into the sealed queue FIRST (`noBackupFilesDir/diary`, Keystore AES-GCM like the idea queue),
 *   then `POST /v1/diary` runs on a helper thread. With the kill switch on, the entry is still saved and waits.
 * - The phone ranks from its OWN sealed copy of the log (`GET /v1/diary/history?days=21`, pulled when the Diary row opens and
 *   at most once a minute) merged with its queue, so the chips work with no network.
 * - Both calls start with [ThothPrivacy.begin] (privacy row "Diary": host + a number). Nothing is ever logged; no text leaves
 *   the phone except to the owner's own Mac.
 * - Master switch: key `diary_on` in the privacy store (default ON). Gates (locked phone, password / banking field) are in [ThothDiaryLogic.gate].
 */
object ThothDiary {
    const val SWITCH_KEY = "diary_on"
    private const val DIR = "diary"
    private const val JOB_ID = 7312
    private const val PULL_DAYS = 21
    private const val PULL_MIN_GAP_MS = 60_000L

    private val drainLock = java.util.concurrent.locks.ReentrantLock()
    private val dataLock = Any()
    @Volatile private var queue: ThothDiaryQueue.Queue? = null
    @Volatile private var storage: ThothIdea.Storage? = null
    @Volatile private var data: ThothDiaryCache.Data? = null
    @Volatile private var lastPull = 0L

    private fun st(c: Context): ThothIdea.Storage = storage ?: synchronized(this) {
        storage ?: ThothIdeas.FileStorage(File(c.applicationContext.noBackupFilesDir, DIR).also { it.mkdirs() }).also { storage = it }
    }

    fun queue(c: Context): ThothDiaryQueue.Queue = queue ?: synchronized(this) {
        queue ?: ThothDiaryQueue.Queue(st(c), ThothIdeas.KeystoreCrypto).also { queue = it }
    }

    // ---------------------------------------------------------------- switch
    fun switchOn(): Boolean = ThothPrivacy.settings()?.get(SWITCH_KEY) != "0"
    fun setSwitch(on: Boolean) { ThothPrivacy.settings()?.put(mapOf(SWITCH_KEY to if (on) "1" else "0")) }

    // ---------------------------------------------------------------- the phone's own copy
    fun cache(c: Context): ThothDiaryCache.Data = data ?: synchronized(dataLock) {
        data ?: ThothDiaryCache.load(st(c), ThothIdeas.KeystoreCrypto).also { data = it }
    }

    private fun update(c: Context, f: (ThothDiaryCache.Data) -> ThothDiaryCache.Data) = synchronized(dataLock) {
        val d = f(cache(c)); data = d
        try { ThothDiaryCache.save(st(c), ThothIdeas.KeystoreCrypto, d) } catch (_: Exception) { /* the copy is a convenience; the queue is what must not lose data */ }
    }

    /** Local day + minute (the phone's own clock and time zone: the Mac never decides what "now" is). */
    fun now(cal: Calendar = Calendar.getInstance()): ThothDiaryRank.Now =
        ThothDiaryRank.Now(String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)),
            cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE))

    class View(val items: List<ThothDiaryRank.Item>, val chips: List<ThothDiaryRank.Chip>, val stack: Pair<String, List<String>>?, val same: List<String>, val slot: String?,
               val history: List<ThothDiaryRank.Log>, val loggedToday: Set<String>, val now: ThothDiaryRank.Now)

    /** Everything the chip rows draw, computed from the sealed copy + queue. Pure reads; no network. */
    fun view(c: Context): View {
        val d = cache(c); val now = now()
        val q = try { queue(c).pendingEntries() } catch (_: Exception) { emptyList() }
        val hist = ThothDiaryCache.history(d, q)
        val chips = ThothDiaryRank.rank(d.items, hist, now, d.overrides)
        val today = hist.filter { it.day == now.day }.map { it.item }.toSet()
        val stack = ThothDiaryLogic.stackThatFits(d.stacks, d.items, today, chips.firstOrNull { it.group == "main" }?.name)
        val slot = ThothDiaryRank.slotNow(now.minute)
        val same = if (slot == null) emptyList() else ThothDiaryRank.sameAsLast(d.items, hist, now, slot).filter { it !in today }
        return View(d.items, chips, stack, same, slot, hist, today, now)
    }

    /** Remembered quantity for a quantity item (last logged, else 1). */
    fun qtyFor(v: View, it: ThothDiaryRank.Item): Double? = if (it.unit == null) null else (ThothDiaryRank.lastQty(it.name, v.history) ?: 1.0)

    fun reasonFor(c: Context, name: String): String = view(c).chips.firstOrNull { it.name == name }?.reason ?: "hidden by you"

    fun setOverrides(c: Context, o: ThothDiaryRank.Overrides) = update(c) { ThothDiaryCache.withOverrides(it, o) }

    /** Settings: forget what the ranking has learned: pins / hides / always-show are cleared and history before today stops counting. */
    fun resetLearning(c: Context) = update(c) { it.copy(overrides = ThothDiaryCache.resetOverrides(), resetFrom = now().day) }

    // ---------------------------------------------------------------- logging (call from the main thread; the send is a helper thread)
    class Logged(val ids: List<String>, val names: List<String>, val minute: Int)

    /** Writes [entries] to the sealed queue (durable before this returns), updates nothing else, then tries to send in the background. */
    fun log(c: Context, entries: List<ThothDiaryLogic.Entry>, label: List<String> = entries.map { it.text }): Logged? {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        val q = queue(ctx)
        val now = System.currentTimeMillis()
        val ids = ArrayList<String>()
        for (e in entries) { if (q.addEntry(e, now) != null) ids.add(e.id) }
        if (ids.isEmpty()) return null
        syncSoon(ctx)
        return Logged(ids, label, ThothDiaryCache.minuteOf(entries.first().time))
    }

    fun newId(): String = ThothIdea.newId()

    fun entry(kind: String, text: String, qty: Double?, src: String = "kb", now: ThothDiaryRank.Now = now()) =
        ThothDiaryLogic.Entry(newId(), now.day, ThothDiaryLogic.minuteToTime(now.minute), kind, text, qty, src)

    /** Undo: an entry still in the queue is simply dropped; one that already synced gets an append-only `del` line queued. */
    fun undo(c: Context, ids: List<String>) {
        val ctx = c.applicationContext
        val q = queue(ctx); val now = System.currentTimeMillis(); val t = ThothDiaryLogic.minuteToTime(now().minute)
        for (id in ids) {
            if (q.cancel(id)) continue
            val m = cache(ctx).mine.firstOrNull { it.id == id } ?: continue
            val line = m.line
            if (line != null) q.addDel(m.day, t, line, now)
            update(ctx) { ThothDiaryCache.withoutMine(it, id) }
        }
        syncSoon(ctx)
    }

    fun counts(c: Context): ThothDiaryQueue.Counts = queue(c).counts()

    // ---------------------------------------------------------------- network
    private sealed class Reply {
        class Body(val text: String) : Reply()
        object Retry : Reply(); object Offline : Reply(); object BadToken : Reply(); object Rejected : Reply()
    }

    private fun http(endpoint: String, token: String, method: String, path: String, body: String?): Reply {
        if (endpoint.isBlank() || token.isBlank()) return Reply.BadToken
        val priv = try { ThothPrivacy.begin(ThothPrivacy.Feature.DIARY) } catch (_: HermesException) { return Reply.Offline }
        val conn = try { URL("$endpoint$path").openConnection() as HttpURLConnection } catch (_: Exception) { priv.end(); return Reply.Rejected }
        try {
            priv.abortWith { Thread { try { conn.disconnect() } catch (_: Exception) {} }.start() }
            conn.connectTimeout = 6_000; conn.readTimeout = 20_000
            conn.requestMethod = method
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val b = body.toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(b.size)
                conn.outputStream.use { it.write(b) }
            }
            val code = conn.responseCode
            if (ThothPrivacy.isOffline()) return Reply.Offline
            return when (code) {
                200 -> Reply.Body(conn.inputStream.bufferedReader().use { it.readText() })
                401, 403 -> Reply.BadToken
                400, 413 -> Reply.Rejected
                else -> Reply.Retry
            }
        } catch (_: Exception) {
            return if (ThothPrivacy.isOffline()) Reply.Offline else Reply.Retry
        } finally { priv.end(); conn.disconnect() }
    }

    internal fun sendItem(endpoint: String, token: String, i: ThothDiaryQueue.Item): ThothDiaryQueue.Send {
        val body = JSONObject()
        if (i.kind == ThothDiaryQueue.Kind.TICK) {  // D7 item c: an exact ARK tick -> POST /v1/diary/tick (append-only _Ticks line, src:ark)
            val (card, text) = ThothDiaryBridge.splitTick(i.text)
            val t = JSONObject().put("id", i.id).put("day", i.day).put("time", i.time).put("card", card).put("text", text).put("on", i.ekind == "on")
            i.qty?.let { t.put("pts", it.toInt()) }
            return when (http(endpoint, token, "POST", "/v1/diary/tick", body.put("ticks", JSONArray().put(t)).toString())) {
                is Reply.Body -> ThothDiaryQueue.Send.Ok(null)
                Reply.Retry -> ThothDiaryQueue.Send.Retry
                Reply.Offline -> ThothDiaryQueue.Send.Offline
                Reply.BadToken -> ThothDiaryQueue.Send.BadToken
                Reply.Rejected -> ThothDiaryQueue.Send.Rejected
            }
        }
        if (i.kind == ThothDiaryQueue.Kind.ENTRY) {
            val e = JSONObject().put("id", i.id).put("day", i.day).put("time", i.time).put("kind", i.ekind).put("text", i.text).put("src", i.src)
            ThothDiaryLogic.qtyText(i.qty)?.let { e.put("qty", it) }
            body.put("entries", JSONArray().put(e))
        } else body.put("del", JSONArray().put(JSONObject().put("day", i.day).put("time", i.time).put("line", i.line)))
        return when (val r = http(endpoint, token, "POST", "/v1/diary", body.toString())) {
            is Reply.Body -> ThothDiaryQueue.Send.Ok(parseLine(r.text, i.id))
            Reply.Retry -> ThothDiaryQueue.Send.Retry
            Reply.Offline -> ThothDiaryQueue.Send.Offline
            Reply.BadToken -> ThothDiaryQueue.Send.BadToken
            Reply.Rejected -> ThothDiaryQueue.Send.Rejected
        }
    }

    /** The Mac's line number for [id] from {"saved":[{id,line}],"duplicate":[{id,line}]}; null when absent (a del has none). */
    internal fun parseLine(text: String, id: String): Int? = try {
        val o = JSONObject(text)
        var line: Int? = null
        for (k in listOf("saved", "duplicate")) {
            val a = o.optJSONArray(k) ?: continue
            for (n in 0 until a.length()) { val x = a.optJSONObject(n) ?: continue; if (x.optString("id") == id && x.has("line") && !x.isNull("line")) line = x.optInt("line") }
        }
        line
    } catch (_: Exception) { null }

    /** One drain pass (single at a time). Blocking: helper thread only. */
    fun syncNow(c: Context, force: Boolean = false, fromJob: Boolean = false): ThothDiaryQueue.Drain? {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        if (!drainLock.tryLock()) return null
        try {
            val ep = HermesSettings.endpoint(ctx); val tk = HermesSettings.token(ctx).orEmpty()
            val r = queue(ctx).drain({ System.currentTimeMillis() }, { sendItem(ep, tk, it) }, { item, line ->
                if (item.kind == ThothDiaryQueue.Kind.ENTRY)
                    update(ctx) { ThothDiaryCache.withMine(it, ThothDiaryCache.Mine(item.id, item.day, ThothDiaryCache.minuteOf(item.time), item.ekind, item.text, item.qty, line, System.currentTimeMillis())) }
            }, force)
            if (fromJob) return r
            if (r.left > 0) scheduleJob(ctx, maxOf(r.nextDelayMs ?: 0L, if (r.stop == ThothIdea.Stop.NONE) 0L else 30_000L)) else cancelJob(ctx)
            return r
        } finally { drainLock.unlock() }
    }

    /** Try to send now on a helper thread (the tap never waits for the network); the retry job covers the rest. */
    fun syncSoon(c: Context) {
        val ctx = c.applicationContext
        Thread { try { syncNow(ctx) } catch (_: Exception) {} }.apply { isDaemon = true; name = "thoth-diary-sync" }.start()
    }

    /** Pulls the owner's items, stacks and 21 days of log into the sealed copy. Blocking; false when it could not (offline, no Mac, bad token). */
    fun pull(c: Context, force: Boolean = false): Boolean {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        val t = System.currentTimeMillis()
        if (!force && t - lastPull < PULL_MIN_GAP_MS) return true
        val ep = HermesSettings.endpoint(ctx); val tk = HermesSettings.token(ctx).orEmpty()
        val today = now().day
        val r = http(ep, tk, "GET", "/v1/diary/history?days=$PULL_DAYS&today=$today", null) as? Reply.Body ?: return false
        val parsed = parsePull(r.text) ?: return false
        update(ctx) { ThothDiaryCache.withPull(it, parsed.items, parsed.stacks, parsed.log, today, System.currentTimeMillis()) }
        lastPull = t
        // the Mac just answered: send whatever is waiting now instead of waiting for the retry job's back-off
        if (queue(ctx).counts().waiting > 0) try { syncNow(ctx, force = true) } catch (_: Exception) {}
        return true
    }

    internal class Pulled(val items: List<ThothDiaryRank.Item>, val stacks: List<Pair<String, List<String>>>, val log: List<ThothDiaryRank.Log>)

    internal fun parsePull(text: String): Pulled? = try {
        val o = JSONObject(text)
        val items = o.getJSONArray("items").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { x ->
            ThothDiaryRank.Item(x.getString("name"), x.getString("kind"), x.optString("slot", "Always"), x.optString("unit").ifEmpty { null },
                x.optJSONArray("aliases")?.let { al -> (0 until al.length()).map { n -> al.getString(n) } }.orEmpty()) } }
        val stacks = o.optJSONArray("stacks")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { x ->
            x.getString("name") to x.getJSONArray("items").let { m -> (0 until m.length()).map { n -> m.getString(n) } } } }.orEmpty()
        val log = o.getJSONArray("log").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { x ->
            ThothDiaryRank.Log(x.getString("day"), x.getInt("minute"), x.getString("item"), if (x.has("qty") && !x.isNull("qty")) x.getDouble("qty") else null) } }
        Pulled(items, stacks, log)
    } catch (_: Exception) { null }

    // ---------------------------------------------------------------- D7: the ARK home strip bridge (see ThothDiaryBridge)
    private const val CHIPS_FILE = "chips.dc"

    /** The Mac's ranked chips for right now (`GET /v1/diary/chips`), or null when it cannot answer. Blocking: helper thread only. */
    fun macChips(c: Context, n: Int): List<ThothDiaryBridge.Chip>? {
        val ctx = c.applicationContext
        ThothPrivacy.attach(ctx)
        val now = now()
        val r = http(HermesSettings.endpoint(ctx), HermesSettings.token(ctx).orEmpty(), "GET",
            "/v1/diary/chips?day=${now.day}&now=${ThothDiaryLogic.minuteToTime(now.minute)}&n=$n", null) as? Reply.Body ?: return null
        return ThothDiaryBridge.parseChips(r.text)
    }

    fun loadChipsCache(c: Context): ThothDiaryBridge.Cached? {
        val b = st(c).read(CHIPS_FILE) ?: return null
        val plain = (if (b.isNotEmpty() && b[0] == ThothIdea.PLAIN) b.copyOfRange(1, b.size) else ThothIdeas.KeystoreCrypto.open(b)) ?: return null
        return ThothDiaryBridge.decodeCache(String(plain, Charsets.UTF_8))
    }

    fun saveChipsCache(c: Context, cached: ThothDiaryBridge.Cached) {
        try { val plain = ThothDiaryBridge.encodeCache(cached).toByteArray(Charsets.UTF_8); st(c).write(CHIPS_FILE, ThothIdeas.KeystoreCrypto.seal(plain) ?: (byteArrayOf(ThothIdea.PLAIN) + plain)) } catch (_: Exception) { /* a convenience copy */ }
    }

    /** Waits (at most [maxMs]) until the queue has nothing left that can go now; true = the Mac took everything. */
    fun awaitSent(c: Context, maxMs: Long): Boolean {
        val end = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < end) { if (queue(c).counts().waiting == 0) return true; try { Thread.sleep(150) } catch (_: InterruptedException) { break } }
        return queue(c).counts().waiting == 0
    }

    fun pullAsync(c: Context, force: Boolean = false, done: (Boolean) -> Unit = {}) {
        val ctx = c.applicationContext
        Thread { val ok = try { pull(ctx, force) } catch (_: Exception) { false }; done(ok) }.apply { isDaemon = true; name = "thoth-diary-pull" }.start()
    }

    // ---------------------------------------------------------------- retry job
    fun scheduleJob(c: Context, minLatencyMs: Long) {
        try {
            val js = c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            js.schedule(JobInfo.Builder(JOB_ID, ComponentName(c, ThothDiarySyncService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(minLatencyMs.coerceAtLeast(1_000L))
                .setOverrideDeadline(3_600_000L + minLatencyMs)
                .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true).build())
        } catch (_: Exception) { /* logging never depends on the job; the next tap or open retries */ }
    }

    fun cancelJob(c: Context) { try { (c.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler).cancel(JOB_ID) } catch (_: Exception) {} }
}

/** Background retry: sends whatever is waiting, then re-arms itself while something is left. */
class ThothDiarySyncService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            var again = true
            try { val r = ThothDiary.syncNow(applicationContext, fromJob = true); again = r == null || r.left > 0 } finally { jobFinished(params, again) }
        }.start()
        return true
    }
    override fun onStopJob(params: JobParameters?): Boolean = true
}
