// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pure parts of the Mac speech client: WAV framing, reply mapping, size budget. */
class ThothSttTest {
    @Test fun wavHeaderIsValid16kMono16bit() {
        val pcm = ShortArray(1600) { (it * 3 - 2000).toShort() }
        val w = ThothStt.wav(pcm)
        assertEquals(44 + 3200, w.size)
        assertEquals("RIFF", String(w, 0, 4)); assertEquals("WAVE", String(w, 8, 4)); assertEquals("fmt ", String(w, 12, 4)); assertEquals("data", String(w, 36, 4))
        fun le32(at: Int) = (w[at].toInt() and 0xFF) or ((w[at + 1].toInt() and 0xFF) shl 8) or ((w[at + 2].toInt() and 0xFF) shl 16) or ((w[at + 3].toInt() and 0xFF) shl 24)
        fun le16(at: Int) = (w[at].toInt() and 0xFF) or ((w[at + 1].toInt() and 0xFF) shl 8)
        assertEquals(36 + 3200, le32(4)); assertEquals(16, le32(16)); assertEquals(1, le16(20)); assertEquals(1, le16(22))
        assertEquals(16_000, le32(24)); assertEquals(32_000, le32(28)); assertEquals(2, le16(32)); assertEquals(16, le16(34)); assertEquals(3200, le32(40))
        assertEquals(pcm[0], le16(44).toShort()); assertEquals(pcm[1599], le16(44 + 1599 * 2).toShort())
    }

    @Test fun aTwelveSecondChunkFitsTheServerLimit() {
        val twelve = ThothStt.wav(ShortArray(16_000 * 12))
        assertTrue(twelve.size < ThothStt.MAX_BODY_BYTES / 2, "${twelve.size}")
    }

    @Test fun repliesMapToSessionActions() {
        assertEquals(ThothMacDictation.Reply.Text("kal milte hain"), ThothStt.replyFromHttp(200, """{"text":"kal milte hain"}"""))
        assertEquals(ThothMacDictation.Reply.Text(""), ThothStt.replyFromHttp(200, """{"text":""}"""))
        assertEquals(ThothMacDictation.Reply.BadToken, ThothStt.replyFromHttp(401, """{"error":"bad token"}"""))
        assertEquals(ThothMacDictation.Reply.BadToken, ThothStt.replyFromHttp(403, ""))
        for (c in listOf(400, 413, 502, 500)) assertTrue(ThothStt.replyFromHttp(c, "{}") is ThothMacDictation.Reply.Failed, "$c")
    }

    @Test fun parseTextIsTolerant() {
        assertEquals("a b", ThothStt.parseText("""{"text":"a b","x":1}"""))
        assertNull(ThothStt.parseText("not json")); assertNull(ThothStt.parseText("""{"other":"x"}""")); assertNull(ThothStt.parseText("[]"))
        assertEquals(ThothMacDictation.Reply.Text(""), ThothStt.replyFromHttp(200, "garbage"))
    }

    @Test fun errorMessageForAnUnreachableMacIsTheClearOne() {
        assertEquals("Hinglish needs your Mac, is Tailscale on?", ThothMacDictation.UNREACHABLE_MESSAGE)
    }
}
