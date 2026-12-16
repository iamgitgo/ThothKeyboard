// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.app.KeyguardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Locked-device guard (fake KeyguardManager through Robolectric's shadow) + the "unsealed" storage rule. */
@RunWith(RobolectricTestRunner::class)
class ThothLockGuardTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private fun km() = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private fun fake(deviceLocked: Boolean, keyguardLocked: Boolean) {
        val s = Shadows.shadowOf(km()); s.setIsDeviceLocked(deviceLocked); s.setKeyguardLocked(keyguardLocked)
    }

    @Test fun lockedWhenEitherFlagIsTrue() {
        fake(false, false); assertFalse(ThothLockGuard.locked(ctx))
        fake(true, false); assertTrue(ThothLockGuard.locked(ctx))
        fake(false, true); assertTrue(ThothLockGuard.locked(ctx)) // Extend Unlock case: lock screen showing, deviceLocked=false
        fake(true, true); assertTrue(ThothLockGuard.locked(ctx))
    }

    @Test fun failsClosedWithoutAKeyguardManager() { assertTrue(ThothLockGuard.lockedFrom(null)) }

    @Test fun noCachingEveryCallAsksAgain() {
        fake(false, false); assertFalse(ThothLockGuard.locked(ctx))
        fake(false, true); assertTrue(ThothLockGuard.locked(ctx))
        fake(false, false); assertFalse(ThothLockGuard.locked(ctx))
    }

    @Test fun everyCatalogItemThatReadsOrSendsIsRefusedWhileLocked() {
        val readers = listOf(Act.PINNED, Act.SNIPPETS, Act.MAC_CLIPS, Act.FIND, Act.SELECTION, Act.TRANSLATE_COPIED, Act.REMIND, Act.NOTE_PROJECT,
            Act.SEND_MAC, Act.TO_HERMES, Act.TO_LOOPS, Act.QUICK_NOTE, Act.ASK, Act.FIX, Act.PHOTO, Act.VOICE_NOTE, Act.YOGA, Act.NEST)
        readers.forEach { assertEquals(ThothLockGuard.MESSAGE, ThothLockGuard.refuseAct(true, it), it.name) }
        // everything not on the small allow list is refused: no Act can slip through by being new
        val allowed = Act.entries.filter { ThothLockGuard.refuseAct(true, it) == null }.toSet()
        assertEquals(setOf(Act.IDEA, Act.IDEA_FIELD, Act.DATE, Act.TIME, Act.DATETIME, Act.DAILY, Act.HINGLISH, Act.LANG_SWITCH, Act.KILL, Act.UNDO, Act.REDO, Act.NUMBER_ROW, Act.HEIGHT, Act.CLEAN), allowed)
    }

    @Test fun unlockedPhoneRefusesNothing() {
        Act.entries.forEach { assertNull(ThothLockGuard.refuseAct(false, it)) }
        listOf(ThothHold.SNIP_FOLDERS, ThothHold.SHORTCUTS, ThothHold.SEND_MAC).forEach { assertNull(ThothLockGuard.refuseHold(false, it)) }
    }

    @Test fun holdMenuReadersAreRefusedWhileLocked() {
        listOf(ThothHold.SNIP_FOLDERS, ThothHold.SNIP_SAVE, ThothHold.SHORTCUTS, ThothHold.SEND_MAC, ThothHold.ASK, ThothHold.SUMMARIZE,
            ThothHold.EXPLAIN, ThothHold.VOICE_NOTE, ThothHold.PHOTO_TEXT).forEach { assertEquals(ThothLockGuard.MESSAGE, ThothLockGuard.refuseHold(true, it), it) }
        listOf(ThothHold.LANG_EN, ThothHold.LANG_HI, ThothHold.NUMBER_ROW, ThothHold.CLEAN_TOGGLE).forEach { assertNull(ThothLockGuard.refuseHold(true, it), it) }
    }

    // ------------------------------------------------------------ storage: no silent plaintext
    private class Mem : ThothIdea.Storage {
        val files = LinkedHashMap<String, ByteArray>()
        override fun names() = files.keys.toList()
        override fun read(name: String) = files[name]
        override fun write(name: String, bytes: ByteArray) { files[name] = bytes }
        override fun delete(name: String) { files.remove(name) }
    }
    private object RefusingCrypto : ThothIdea.Crypto {
        override fun seal(plain: ByteArray): ByteArray? = null
        override fun open(sealed: ByteArray): ByteArray? = null
    }
    private object GoodCrypto : ThothIdea.Crypto {
        override fun seal(plain: ByteArray): ByteArray? = byteArrayOf(9) + plain.reversedArray()
        override fun open(sealed: ByteArray): ByteArray? = if (sealed.isNotEmpty() && sealed[0] == 9.toByte()) sealed.copyOfRange(1, sealed.size).reversedArray() else null
    }

    @Test fun keystoreFailureKeepsTheIdeaButMarksItUnsealedAndCountsIt() {
        val st = Mem(); val q = ThothIdea.Queue(st, RefusingCrypto)
        val item = assertNotNull(q.addText("made up idea about blue lamps", ThothIdea.Source.APP, 1L))
        val back = assertNotNull(q.get(item.id)); assertEquals("made up idea about blue lamps", back.text); assertTrue(back.unsealed)
        assertEquals(1, q.counts().unsealed); assertEquals(1, q.counts().text)
        assertEquals(ThothIdea.PLAIN, st.files["${item.id}.q"]!![0])
        assertNotNull(ThothIdea.unsealedWarning(q.counts())); assertTrue(ThothIdea.unsealedWarning(q.counts())!!.contains("without encryption"))
        assertTrue(ThothIdea.unsealedPrivacyLine(1).contains("count only"))
    }

    @Test fun workingKeystoreNeverMarksUnsealedAndHealsOldPlainItems() {
        val st = Mem()
        val id = ThothIdea.Queue(st, RefusingCrypto).addText("made up idea about green boats", ThothIdea.Source.APP, 1L)!!.id
        val q = ThothIdea.Queue(st, GoodCrypto)
        assertEquals(1, q.counts().unsealed)
        assertNull(ThothIdea.unsealedWarning(ThothIdea.Counts(1, 0, 0, 0)))
        q.drain({ 5L }, { _, _, _ -> ThothIdea.Send.Retry }, { ThothIdea.Tr.Retry }, force = true) // a failed try rewrites the item: now sealed
        assertEquals(0, q.counts().unsealed); assertEquals("made up idea about green boats", q.get(id)!!.text)
        assertTrue(st.files["$id.q"]!![0] == 9.toByte())
    }

    @Test fun voiceHeldUnsealedIsCountedToo() {
        val st = Mem(); val q = ThothIdea.Queue(st, RefusingCrypto)
        val pcm = ByteArray(3200) { 1 }
        q.addVoice(pcm, 1L)
        assertEquals(1, q.counts().unsealed); assertEquals(1, q.counts().voice)
    }
}
