// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HermesPinsTest {
    @Test fun defaultsAreFixHinglishShorter() {
        assertEquals(listOf(HermesMode.FIX, HermesMode.HINGLISH, HermesMode.SHORTER), HermesPins.parse(null))
        assertEquals(HermesPins.DEFAULT, HermesPins.parse("garbage,,FIX,FIX"))
    }

    @Test fun customPinsRoundTripAndAlwaysThree() {
        val picked = listOf(HermesMode.POLITE, HermesMode.TRANSLATE, HermesMode.REPLY)
        assertEquals(picked, HermesPins.parse(HermesPins.serialize(picked)))
        assertEquals(3, HermesPins.parse("POLITE").size)
        assertEquals(HermesMode.POLITE, HermesPins.parse("POLITE").first())
    }

    @Test fun duplicatesAreDropped() {
        val p = HermesPins.parse("FIX,FIX,FIX")
        assertEquals(3, p.distinct().size)
    }

    @Test fun moreHoldsEverythingNotOnMain() {
        val main = HermesPins.mainModes(HermesPins.DEFAULT, AppProfile.DEFAULT)
        val more = HermesPins.moreModes(main)
        assertTrue(HermesMode.TRANSLATE in more && HermesMode.REPLY in more && HermesMode.TELEGRAM in more)
        assertFalse(HermesMode.FIX in more)
        assertEquals(HermesMode.pinnable.size, main.size + more.size)
    }

    @Test fun chatAppsKeepReplyLeadChip() {
        assertEquals(HermesMode.REPLY, HermesPins.mainModes(HermesPins.DEFAULT, AppProfile.WHATSAPP).first())
        assertEquals(HermesPins.DEFAULT, HermesPins.mainModes(HermesPins.DEFAULT, AppProfile.BROWSER))
    }

    @Test fun errorMessagesAreClear() {
        assertEquals(HermesErrors.TOKEN, HermesErrors.fromHttp(401))
        assertEquals(HermesErrors.UNREACHABLE, HermesErrors.fromException(ConnectException("refused")))
        assertEquals(HermesErrors.UNREACHABLE, HermesErrors.fromException(UnknownHostException("x")))
        assertEquals(HermesErrors.UNREACHABLE, HermesErrors.fromException(SocketTimeoutException("connect timed out")))
        assertEquals(HermesErrors.TIMEOUT, HermesErrors.fromException(SocketTimeoutException("Read timed out")))
        assertTrue(HermesErrors.TIMEOUT.contains("30"))
    }
}
