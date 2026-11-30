// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class BlockStore : ThothPrivacy.Store {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(pairs: Map<String, String>) { map.putAll(pairs) }
}

/** Thoth H (40): banking / payment app block list, payment-looking fields, mic override. */
class ThothAppBlockTest {
    private val mustHave = listOf(
        "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile", "com.citi.citimobile", "com.konylabs.capitalone",
        "com.paypal.android.p2pmobile", "com.venmo", "com.zellepay.zelle", "com.squareup.cash",
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp",
        "com.sbi.lotusintouch", "com.snapwork.hdfc", "com.csam.icici.bank.imobile", "com.axis.mobile",
    )

    @Test fun defaultListCoversTheNamedApps() {
        val s = BlockStore()
        mustHave.forEach { assertTrue(ThothAppBlock.isBankPackage(it, s), it) }
        assertEquals(ThothAppBlock.DEFAULTS.size, ThothAppBlock.DEFAULTS.toSet().size) // no duplicates
    }

    @Test fun otherAppsAreNotBlocked() {
        val s = BlockStore()
        listOf("com.whatsapp", "com.android.chrome", "org.thoth.keyboard.debug", "com.samsung.android.app.notes", null, "")
            .forEach { assertFalse(ThothAppBlock.isBankPackage(it, s), it.toString()) }
        assertFalse(ThothAppBlock.isBankPackage("com.chase.sig.android.fake", s)) // exact ids, not prefixes
    }

    @Test fun segmentHeuristicCatchesUnlistedBankApps() {
        val s = BlockStore()
        assertTrue(ThothAppBlock.isBankPackage("com.somebank.mobilebanking", s))
        assertTrue(ThothAppBlock.isBankPackage("in.co.localbank.netbanking.app", s))
        assertFalse(ThothAppBlock.isBankPackage("com.mobilebankingtips", s)) // part of a longer word, not a dotted segment
    }

    @Test fun addAndRemove() {
        val s = BlockStore()
        ThothAppBlock.add(s, "com.local.creditunion")
        assertTrue(ThothAppBlock.isBankPackage("com.local.creditunion", s))
        assertTrue("com.local.creditunion" in ThothAppBlock.list(s))
        ThothAppBlock.remove(s, "com.local.creditunion")
        assertFalse(ThothAppBlock.isBankPackage("com.local.creditunion", s))
        // removing a default works and add() brings it back
        ThothAppBlock.remove(s, "com.venmo")
        assertFalse(ThothAppBlock.isBankPackage("com.venmo", s)); assertFalse("com.venmo" in ThothAppBlock.list(s))
        ThothAppBlock.add(s, "com.venmo")
        assertTrue(ThothAppBlock.isBankPackage("com.venmo", s))
        assertEquals(1, ThothAppBlock.list(s).count { it == "com.venmo" })
        // reset
        ThothAppBlock.remove(s, "com.chase.sig.android"); ThothAppBlock.add(s, "x.y")
        ThothAppBlock.resetToDefaults(s)
        assertEquals(ThothAppBlock.DEFAULTS.sorted(), ThothAppBlock.list(s))
    }

    @Test fun addIgnoresJunk() {
        val s = BlockStore()
        ThothAppBlock.add(s, null); ThothAppBlock.add(s, "  "); ThothAppBlock.add(s, "a".repeat(200))
        assertEquals(ThothAppBlock.DEFAULTS.sorted(), ThothAppBlock.list(s))
    }

    @Test fun featureSwitchTurnsEverythingOff() {
        val s = BlockStore()
        ThothAppBlock.setFeatureOn(s, false)
        assertFalse(ThothAppBlock.isBankPackage("com.chase.sig.android", s))
        assertNull(ThothAppBlock.reason(s, "com.chase.sig.android", "Card number", null, null))
    }

    @Test fun paymentFieldsByHintOnly() {
        assertTrue(ThothAppBlock.isPaymentField("Card number", null, null))
        assertTrue(ThothAppBlock.isPaymentField(null, "CVV", null))
        assertTrue(ThothAppBlock.isPaymentField("Enter your UPI PIN", null, null))
        assertTrue(ThothAppBlock.isPaymentField("IBAN", null, null))
        assertTrue(ThothAppBlock.isPaymentField(null, null, "account number"))
        assertFalse(ThothAppBlock.isPaymentField("Type a message", null, null))
        assertFalse(ThothAppBlock.isPaymentField("Search", "Pinterest", null)) // \bpin\b only as a whole word
        assertFalse(ThothAppBlock.isPaymentField(null, null, null))
    }

    @Test fun reasonMessages() {
        val s = BlockStore()
        assertEquals("AI is off in this app", ThothAppBlock.reason(s, "com.venmo", null, null, null))
        assertEquals("AI is off in payment fields", ThothAppBlock.reason(s, "com.whatsapp", "Card number", null, null))
        assertNull(ThothAppBlock.reason(s, "com.whatsapp", "Message", null, null))
    }

    @Test fun micFollowsTheBlockUnlessOverridden() {
        val s = BlockStore()
        assertTrue(ThothAppBlock.micBlocked(s, "com.venmo", null, null, null))
        assertFalse(ThothAppBlock.micBlocked(s, "com.whatsapp", "Message", null, null))
        assertTrue(ThothAppBlock.toggleMic(s, "com.venmo"))
        assertFalse(ThothAppBlock.micBlocked(s, "com.venmo", null, null, null))
        assertTrue(ThothAppBlock.isBankPackage("com.venmo", s)) // the override is mic only, AI stays off
        assertFalse(ThothAppBlock.toggleMic(s, "com.venmo"))
        assertTrue(ThothAppBlock.micBlocked(s, "com.venmo", null, null, null))
        ThothAppBlock.toggleMic(s, "com.venmo"); ThothAppBlock.remove(s, "com.venmo")
        assertTrue(ThothAppBlock.micOverrides(s).isEmpty()) // removing the app drops its override
    }

    @Test fun nullStoreIsSafeAndBlocks() {
        assertTrue(ThothAppBlock.isBankPackage("com.venmo", null)) // before attach: defaults apply, fail closed
    }
}
