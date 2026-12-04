// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * Diary D7: the door the ARK launcher's home-screen Diary strip uses (ARK has no network permission, Thoth has the Mac link).
 * Only `call()` is implemented; there is no table, nothing to query or insert. Guarded by a SAME-SIGNATURE permission in the
 * manifest ([PERMISSION]), so no other app can read chips or write a diary line.
 *
 *  - `chips`  (extras: n)                      -> {state mac|cache|local|none|off, names[], kinds[], qtys[], units[], waiting}
 *  - `log`    (extras: name, kind, qty?)       -> {ok, sent, waiting, time, error?}   the tap goes into the sealed queue FIRST
 *  - `tick`   (extras: id, card, text, on, pts, day, time) -> {ok, error?}              queued, sent to the Mac when it is reachable
 *
 * Blocking calls (network up to a few seconds): the caller must use a background thread. Never logs names or text.
 */
class ThothDiaryBridgeProvider : ContentProvider() {
    companion object {
        const val PERMISSION = "org.thoth.keyboard.permission.DIARY_BRIDGE"
        private const val SEND_WAIT_MS = 3_000L
        private val ID_RE = Regex("^[A-Za-z0-9_-]{8,64}$")
    }

    override fun onCreate(): Boolean = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val ctx = context?.applicationContext ?: return null
        return try {
            when (method) {
                "chips" -> chips(ctx, extras?.getInt("n", ThothDiaryBridge.DEFAULT_N) ?: ThothDiaryBridge.DEFAULT_N)
                "log" -> log(ctx, extras)
                "tick" -> tick(ctx, extras)
                else -> null
            }
        } catch (_: Exception) { Bundle().apply { putBoolean("ok", false); putString("error", "failed") } }
    }

    private fun fail(why: String) = Bundle().apply { putBoolean("ok", false); putString("error", why) }

    private fun chips(ctx: Context, n: Int): Bundle {
        val out = Bundle()
        if (!ThothDiary.switchOn()) return out.apply { putString("state", ThothDiaryBridge.State.OFF.name.lowercase()) }
        val now = ThothDiary.now(); val nowMs = System.currentTimeMillis()
        val k = n.coerceIn(1, 6)
        val origin = HermesSettings.endpoint(ctx)
        val mac = ThothDiary.macChips(ctx, k)?.take(k)
        if (mac != null) ThothDiary.saveChipsCache(ctx, ThothDiaryBridge.Cached(now.day, nowMs, mac, origin))
        // keeps the local copy (the offline fallback, and the ranking while the Mac has no chips route) fresh; rate limited inside
        ThothDiary.pullAsync(ctx)
        val v = ThothDiary.view(ctx)
        val local = ThothDiaryBridge.fromRank(v.chips, v.items, v.history, k)
        val (state, chips) = ThothDiaryBridge.choose(mac, ThothDiary.loadChipsCache(ctx), local, nowMs, now.day, ThothDiary.counts(ctx).waiting, origin)
        out.putString("state", state.name.lowercase())
        out.putStringArray("names", chips.map { it.name }.toTypedArray())
        out.putStringArray("kinds", chips.map { it.kind }.toTypedArray())
        out.putStringArray("qtys", chips.map { ThothDiaryLogic.qtyText(it.qty).orEmpty() }.toTypedArray())
        out.putStringArray("units", chips.map { it.unit.orEmpty() }.toTypedArray())
        out.putInt("waiting", ThothDiary.counts(ctx).waiting)
        return out
    }

    private fun log(ctx: Context, x: Bundle?): Bundle {
        val name = x?.getString("name"); val kind = x?.getString("kind")
        val qty = x?.getString("qty")?.toDoubleOrNull()
        ThothDiaryBridge.checkLog(name, kind, qty)?.let { return fail(it) }
        if (!ThothDiary.switchOn()) return fail("diary is switched off in the keyboard")
        val e = ThothDiary.entry(kind!!, ThothDiaryLogic.cleanField(name), qty, "kb")
        val logged = ThothDiary.log(ctx, listOf(e)) ?: return fail("not saved")
        val sent = ThothDiary.awaitSent(ctx, SEND_WAIT_MS)
        return Bundle().apply { putBoolean("ok", true); putBoolean("sent", sent); putInt("waiting", ThothDiary.counts(ctx).waiting); putString("time", e.time); putString("id", logged.ids.first()) }
    }

    private fun tick(ctx: Context, x: Bundle?): Bundle {
        if (x == null) return fail("no data")
        val id = x.getString("id")?.takeIf { ID_RE.matches(it) } ?: ThothDiary.newId()
        val card = x.getString("card"); val text = x.getString("text"); val day = x.getString("day"); val time = x.getString("time")
        val pts = x.getInt("pts", -1).takeIf { it >= 0 }
        ThothDiaryBridge.checkTick(card, text, day, time, pts)?.let { return fail(it) }
        ThothPrivacy.attach(ctx)
        val item = ThothDiary.queue(ctx).addTick(id, day!!, time!!, card!!, text!!, x.getBoolean("on", true), pts, System.currentTimeMillis()) ?: return fail("not saved")
        ThothDiary.syncSoon(ctx)
        return Bundle().apply { putBoolean("ok", true); putString("id", item.id) }
    }
}
