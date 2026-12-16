// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Endpoint, default mode and the API token. The token is AES-GCM encrypted with an Android Keystore key. */
object HermesSettings {
    private const val PREFS = "hermes_ai"
    private const val KEY_ENDPOINT = "endpoint"
    private const val KEY_TOKEN = "token_enc"
    private const val KEY_MODE = "default_mode"
    private const val KS_ALIAS = "hermes_ai_token_key"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun endpoint(c: Context): String = prefs(c).getString(KEY_ENDPOINT, "") ?: ""
    fun setEndpoint(c: Context, url: String) = prefs(c).edit { putString(KEY_ENDPOINT, url.trim().trimEnd('/')) }

    fun defaultMode(c: Context): HermesMode =
        HermesMode.entries.firstOrNull { it.name == prefs(c).getString(KEY_MODE, null) } ?: HermesMode.FIX
    fun setDefaultMode(c: Context, m: HermesMode) = prefs(c).edit { putString(KEY_MODE, m.name) }

    /** 'Preview before replacing' (default on). Off = rewrite replaces the text at once, as before. */
    fun previewBeforeReplace(c: Context) = prefs(c).getBoolean("preview_before_replace", true)
    fun setPreviewBeforeReplace(c: Context, on: Boolean) = prefs(c).edit { putBoolean("preview_before_replace", on) }

    /** The 3 modes pinned on the main strip. */
    fun pinned(c: Context): List<HermesMode> = HermesPins.parse(prefs(c).getString("pinned_modes", null))
    fun setPinned(c: Context, modes: List<HermesMode>) = prefs(c).edit { putString("pinned_modes", HermesPins.serialize(HermesPins.parse(HermesPins.serialize(modes)))) }

    /** Build D: user-defined rewrite modes, stored on the device only (JSON in these private prefs). First run = the 3 seeds. */
    fun customModes(c: Context): List<CustomMode> = CustomModes.parse(prefs(c).getString("custom_modes", null))
    fun setCustomModes(c: Context, list: List<CustomMode>) = prefs(c).edit { putString("custom_modes", CustomModes.serialize(list)) }

    /** Layout tweak 11-29: what the second strip icon does ("Top strip slot" setting). Runs the one-time migration first. */
    fun stripSlot(c: Context): ThothLayout.StripSlot {
        val p = prefs(c)
        val edits = ThothLayout.slotMigrationEdits(p.getBoolean(ThothLayout.SLOT_MIGRATION_FLAG, false), p.getString(ThothLayout.SLOT_PREF, null))
        if (edits.isNotEmpty()) p.edit { edits.forEach { (k, v) -> when (v) { is Boolean -> putBoolean(k, v); is String -> putString(k, v) } } }
        return ThothLayout.StripSlot.fromId(p.getString(ThothLayout.SLOT_PREF, null))
    }
    fun setStripSlot(c: Context, s: ThothLayout.StripSlot) = prefs(c).edit { putString(ThothLayout.SLOT_PREF, s.id); putBoolean(ThothLayout.SLOT_MIGRATION_FLAG, true) }

    /** Idea capture v2 (11-30): hidden "Legacy capture screen" switch, default OFF. The old Thoth capture screen is only reachable from Settings while it is ON. */
    fun legacyIdeaScreen(c: Context): Boolean = prefs(c).getBoolean("legacy_idea_screen", false)
    fun setLegacyIdeaScreen(c: Context, on: Boolean) = prefs(c).edit { putBoolean("legacy_idea_screen", on) }

    /** Pinned strip entries (built-in or custom). Same preference as [pinned]; old values keep working. */
    fun pinnedRefs(c: Context): List<ModeRef> {
        val p = prefs(c)
        if (!p.getBoolean("pin_zh_migrated", false)) { // Thoth F step 1: English to Chinese pinned by default, once, keeping the user's picks
            HermesPins.migrateZh(p.getString("pinned_modes", null))?.let { p.edit { putString("pinned_modes", it) } }
            p.edit { putBoolean("pin_zh_migrated", true) }
        }
        return HermesPins.parseRefs(p.getString("pinned_modes", null), customModes(c))
    }
    fun setPinnedRefs(c: Context, refs: List<ModeRef>) {
        val customs = customModes(c)
        prefs(c).edit { putString("pinned_modes", HermesPins.serializeRefs(HermesPins.parseRefs(HermesPins.serializeRefs(refs), customs))) }
    }

    /** Thoth S: apps (package names only, never content) where the AI key opens the Spanish preview. Device-only. */
    fun spanishModeOn(c: Context, pkg: String?): Boolean = ThothTranslate.isOn(prefs(c).getString("spanish_apps", null), pkg)
    /** Flips Spanish mode for [pkg]; returns the new state. */
    fun toggleSpanishMode(c: Context, pkg: String?): Boolean {
        val next = ThothTranslate.toggle(prefs(c).getString("spanish_apps", null), pkg)
        val on = ThothTranslate.isOn(next, pkg)
        prefs(c).edit {
            putString("spanish_apps", next)
            // exclusive with Chinese supplier mode in the same app
            if (on && chineseModeOn(c, pkg)) putString("chinese_apps", ThothTranslate.toggle(prefs(c).getString("chinese_apps", null), pkg))
        }
        return on
    }

    /**
     * Hold-menus (11-29): apps (package names only) where the AI key opens the English -> Chinese preview (supplier chats).
     * Same storage shape as Spanish mode; the two are exclusive per app (turning one on turns the other off).
     */
    fun chineseModeOn(c: Context, pkg: String?): Boolean = ThothTranslate.isOn(prefs(c).getString("chinese_apps", null), pkg)
    /** Flips Chinese supplier mode for [pkg] (and clears Spanish mode there when turning it on); returns the new state. */
    fun toggleChineseMode(c: Context, pkg: String?): Boolean {
        val next = ThothTranslate.toggle(prefs(c).getString("chinese_apps", null), pkg)
        val on = ThothTranslate.isOn(next, pkg)
        prefs(c).edit {
            putString("chinese_apps", next)
            if (on && spanishModeOn(c, pkg)) putString("spanish_apps", ThothTranslate.toggle(prefs(c).getString("spanish_apps", null), pkg))
        }
        return on
    }

    /** Hold actions switches (Settings > Hold actions): default ON. */
    fun holdOn(c: Context, key: HoldKey): Boolean = ThothHold.isOn({ k -> prefs(c).takeIf { it.contains(k) }?.getBoolean(k, true) }, key)
    fun setHoldOn(c: Context, key: HoldKey, on: Boolean) = ThothHold.setOn({ k, v -> prefs(c).edit { putBoolean(k, v) } }, key, on)

    /** Hold hint dots (Amit 11-29: off by default, nothing draws unless this is switched on). */
    fun holdDotsOn(c: Context): Boolean = ThothHold.dotsOn { k -> prefs(c).takeIf { it.contains(k) }?.getBoolean(k, false) }
    fun setHoldDotsOn(c: Context, on: Boolean) = prefs(c).edit { putBoolean(ThothHold.DOTS_PREF, on) }

    /** Command layer (hold the Tools key): master switch (default on), the tile overrides string, and the item hints switch (default on). */
    fun commandOn(c: Context): Boolean = prefs(c).getBoolean("command_on", true)
    fun setCommandOn(c: Context, on: Boolean) = prefs(c).edit { putBoolean("command_on", on) }
    fun commandConfig(c: Context): String = prefs(c).getString("command_config", "") ?: ""
    fun setCommandConfig(c: Context, raw: String) = prefs(c).edit { putString("command_config", raw) }
    fun commandHints(c: Context): Boolean = prefs(c).getBoolean("command_hints", true)
    fun setCommandHints(c: Context, on: Boolean) = prefs(c).edit { putBoolean("command_hints", on) }

    /** J1 "Jump back": the last 3 places opened through the keyboard (place ids only, newest first). Local only, never sent anywhere. */
    fun jumpRaw(c: Context): String = prefs(c).getString("jump_recent", "") ?: ""
    fun setJumpRaw(c: Context, raw: String) = prefs(c).edit { putString("jump_recent", raw) }

    /**
     * One-time migration (J1, Amit's request): letter holds go ON by default. Runs once per install (flag `letter_on_migr_apps1`);
     * after that the switch is his: Panic off or the checkbox stay as he sets them.
     */
    private fun migrateLetterOn(c: Context) {
        val p = prefs(c)
        if (p.getBoolean("letter_on_migr_apps1", false)) return
        p.edit { putBoolean("letter_on", true); putBoolean("letter_on_migr_apps1", true) }
    }

    /** Letter holds (hold ANY mapped letter, slide to an item). Master switch: ON after the J1 one-time migration; Panic off sets it to off and it stays off. */
    fun letterSettings(c: Context): ThothLetterLogic.Settings = migrateLetterOn(c).let { ThothLetterLogic.Settings(
        master = prefs(c).getBoolean("letter_on", false),
        holdMs = ThothLetterLogic.clampHold(prefs(c).getInt("letter_hold_ms", ThothLetterLogic.HOLD_DEFAULT)),
        guardMs = ThothLetterLogic.clampGuard(prefs(c).getInt("letter_guard_ms", ThothLetterLogic.GUARD_DEFAULT)),
        offLetters = ThothLetterLogic.parseOff(prefs(c).getString("letter_off", "")),
        accentsInSpanish = prefs(c).getBoolean("letter_accents_es", true),
    ) }
    fun setLetterOn(c: Context, on: Boolean) = prefs(c).edit { putBoolean("letter_on", on) }
    fun setLetterHoldMs(c: Context, ms: Int) = prefs(c).edit { putInt("letter_hold_ms", ThothLetterLogic.clampHold(ms)) }
    fun setLetterGuardMs(c: Context, ms: Int) = prefs(c).edit { putInt("letter_guard_ms", ThothLetterLogic.clampGuard(ms)) }
    fun setLetterOff(c: Context, off: Set<Char>) = prefs(c).edit { putString("letter_off", ThothLetterLogic.serializeOff(off)) }
    fun setLetterAccents(c: Context, on: Boolean) = prefs(c).edit { putBoolean("letter_accents_es", on) }
    /** Raw per-app Spanish list (package names only); the letter glue compares it by reference so a keystroke costs nothing. */
    fun spanishAppsRaw(c: Context): String? = prefs(c).getString("spanish_apps", null)

    /** Thoth E: show a pinyin line under the Chinese preview (off by default; costs one more call). */
    fun showPinyin(c: Context) = prefs(c).getBoolean("show_pinyin", false)
    fun setShowPinyin(c: Context, on: Boolean) = prefs(c).edit { putBoolean("show_pinyin", on) }

    /** Thoth E: clean up dictated text (remove ums, fix punctuation) after the mic stops; the result waits in the preview bar. Off by default. */
    fun dictateClean(c: Context) = prefs(c).getBoolean("dictate_clean", false)
    fun setDictateClean(c: Context, on: Boolean) = prefs(c).edit { putBoolean("dictate_clean", on) }

    /** Thoth E: last position of the formal-to-casual slider (0..4). */
    fun toneStep(c: Context): Int = ThothWrite.Tone.parseStep(prefs(c).getString("tone_step", null))
    fun setToneStep(c: Context, step: Int) = prefs(c).edit { putString("tone_step", ThothWrite.Tone.clamp(step).toString()) }

    fun hasToken(c: Context) = prefs(c).contains(KEY_TOKEN)

    fun setToken(c: Context, token: String) {
        if (token.isBlank()) return
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val enc = cipher.doFinal(token.trim().toByteArray())
        val blob = cipher.iv + enc
        prefs(c).edit { putString(KEY_TOKEN, Base64.encodeToString(blob, Base64.NO_WRAP)) }
    }

    fun token(c: Context): String? {
        val s = prefs(c).getString(KEY_TOKEN, null) ?: return null
        return try {
            val blob = Base64.decode(s, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
            String(cipher.doFinal(blob, 12, blob.size - 12))
        } catch (_: Exception) { null }
    }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KS_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(KS_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return gen.generateKey()
    }
}
