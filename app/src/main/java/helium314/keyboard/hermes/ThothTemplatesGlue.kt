// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import java.io.File

/**
 * Idea System Phase 4: where your own templates live on the phone. One sealed file (Android Keystore AES-GCM, the same
 * sealing the idea queue uses) in app-private no-backup storage. If the Keystore refuses, nothing is written (never plain text).
 */
object ThothTemplatesGlue {
    @Volatile private var store: ThothTemplates.Store? = null

    fun store(c: Context): ThothTemplates.Store {
        store?.let { return it }
        synchronized(this) {
            store?.let { return it }
            val dir = File(c.applicationContext.noBackupFilesDir, "templates").also { it.mkdirs() }
            return ThothTemplates.Store(ThothIdeas.FileStorage(dir), ThothIdeas.KeystoreCrypto).also { store = it }
        }
    }

    fun user(c: Context): List<ThothTemplates.Template> = store(c).read()
    fun all(c: Context): List<ThothTemplates.Template> = ThothTemplates.all(user(c))

    /** A proposal waiting for Amit to name / edit it in the app (memory only; gone when the process ends). */
    data class Draft(val name: String, val body: String)
    @Volatile var draft: Draft? = null

    const val ISO_DATE = "yyyy-MM-dd"
}
