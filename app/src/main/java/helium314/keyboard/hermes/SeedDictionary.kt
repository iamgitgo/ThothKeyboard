// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.ContentValues
import android.content.Context
import android.provider.UserDictionary
import androidx.core.content.edit

/**
 * One-time import of the personal seed word list (assets/hermes_seed_words.tsv, built on the Mac from Amit's own
 * writing, vocabulary only) into the system user dictionary that HeliBoard already reads. Words there are never
 * auto-corrected and the weight (60..250) boosts them in suggestions. Fully on-device; runs once per SEED_VERSION.
 */
object SeedDictionary {
    private const val SEED_VERSION = 1
    private const val PREF = "seed_version"
    private const val ASSET = "hermes_seed_words.tsv"

    fun importOnce(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("hermes_ai", Context.MODE_PRIVATE)
        if (prefs.getInt(PREF, 0) >= SEED_VERSION) return
        Thread {
            try {
                val words = app.assets.open(ASSET).bufferedReader().readLines()
                    .mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { it[0] to (it[1].toIntOrNull() ?: 100) } }
                val resolver = app.contentResolver
                val existing = HashSet<String>()
                resolver.query(UserDictionary.Words.CONTENT_URI, arrayOf(UserDictionary.Words.WORD), null, null, null)?.use {
                    while (it.moveToNext()) existing.add(it.getString(0))
                }
                var added = 0
                for ((word, weight) in words) {
                    if (word in existing) continue
                    val cv = ContentValues().apply {
                        put(UserDictionary.Words.WORD, word)
                        put(UserDictionary.Words.FREQUENCY, weight)
                        putNull(UserDictionary.Words.LOCALE) // all languages
                        put(UserDictionary.Words.APP_ID, 0)
                    }
                    if (resolver.insert(UserDictionary.Words.CONTENT_URI, cv) != null) added++
                }
                prefs.edit { putInt(PREF, SEED_VERSION).putInt("seed_added", added) }
            } catch (_: Exception) {
                // asset missing or provider unavailable: try again next start
            }
        }.start()
    }
}
