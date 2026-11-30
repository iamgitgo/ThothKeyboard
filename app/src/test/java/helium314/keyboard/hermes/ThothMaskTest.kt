// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import com.sun.net.httpserver.HttpServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class MaskStore : ThothPrivacy.Store {
    val map = HashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(pairs: Map<String, String>) { map.putAll(pairs) }
}

/** Thoth H (39): masking, round trip, edge cases, settings, count. All numbers below are invented / public test numbers. */
@RunWith(RobolectricTestRunner::class)
class ThothMaskTest {
    private val all = ThothMask.Cat.entries.toSet()
    private val dflt = ThothMask.Cat.entries.filter { it.defaultOn }.toSet()

    private fun untouched(s: String, cats: Set<ThothMask.Cat> = all) {
        val m = ThothMask.mask(s, cats)
        assertEquals(s, m.text, "should NOT be masked: $s")
        assertFalse(m.changed)
    }

    // ---------------- what IS masked ----------------
    @Test fun phones() {
        val t = "Call me on (212) 555-0147 or +1 415-555-0132 or +91 98765 43210 or 98765-43210 or 800-555-0199 today"
        val m = ThothMask.mask(t, dflt)
        assertFalse(m.text.contains("555"), m.text)
        assertFalse(m.text.contains("98765"), m.text)
        assertEquals(5, m.count, m.text)
        assertTrue(m.text.startsWith("Call me on [PHONE_1] or [PHONE_2]"), m.text)
    }

    @Test fun cardsNeedLuhn() {
        val m = ThothMask.mask("Visa 4111 1111 1111 1111 and mc 5555-5555-5555-4444 but 4111 1111 1111 1112 is not valid", dflt)
        assertEquals("Visa [CARD_1] and mc [CARD_2] but 4111 1111 1111 1112 is not valid", m.text)
        assertTrue(ThothMask.luhn("4111111111111111"))
        assertFalse(ThothMask.luhn("4111111111111112"))
    }

    @Test fun ibanAndAccount() {
        val m = ThothMask.mask("Pay to GB82 WEST 1234 5698 7654 32 please. Account number 000123456789, routing 021000021.", dflt)
        assertEquals("Pay to [BANK_1] please. Account number [BANK_2], routing [BANK_3].", m.text)
        untouched("Code GB12 ABCD 1234 5678 9012 34 here", dflt) // fails the IBAN check digits
    }

    @Test fun ssnAndOtp() {
        val m = ThothMask.mask("SSN 123-45-6789. Your verification code is 482915. OTP: 7731. 556677 is your OTP", dflt)
        assertEquals("SSN [SSN_1]. Your verification code is [CODE_1]. OTP: [CODE_2]. [CODE_3] is your OTP", m.text)
    }

    @Test fun emailOptionalAndOffByDefault() {
        val t = "write to amit.fake@example.com now"
        assertEquals(t, ThothMask.mask(t, dflt).text)
        assertEquals("write to [EMAIL_1] now", ThothMask.mask(t, all).text)
    }

    @Test fun samePlaceholderForSameValue() {
        val m = ThothMask.mask("Call (212) 555-0147, again (212) 555-0147 or 212-555-0147", dflt)
        assertEquals("Call [PHONE_1], again [PHONE_1] or [PHONE_1]", m.text)
        assertEquals(1, m.count)
    }

    // ---------------- what is NOT masked ----------------
    @Test fun urlsAreLeftAlone() {
        untouched("see https://shop.example.com/item/4111111111111111 and https://x.io/call/212-555-0147?id=482915", all)
        untouched("www.example.com/p/98765-43210")
    }

    @Test fun datesTimesYears() {
        untouched("Shipped 2026-11-29, due 11/29/2026, or 29.11.2026 at 10:30, in 2026 code 2026")
        untouched("Meeting 12-12-2026 and 1-800 hours")
    }

    @Test fun orderNumbersAreNotCards() {
        untouched("Order #4111111111111111 is ready")        // Luhn passes by chance, still an order number
        untouched("tracking 9400111899223100012345")          // too long
        untouched("Invoice 123-456-7890 attached")
        untouched("PO 20261129001234 confirmed")
        untouched("ORD-2026-11-29-000123 shipped")
        untouched("order number 1234567890")
    }

    @Test fun quantitiesAndPrices() {
        untouched("Need 500 pcs, 12 x 24 boxes, 10000 units, 2500 ml at \$1,234,567.89 or \$99.99 each")
        untouched("MOQ 3000, price 0.85 USD, 120 days, weight 18.5 kg, 5000 pcs per carton")
        untouched("1234 5678 is a short number and 12345 is a zip")
    }

    @Test fun yearIsNotAnOtpButRealCodeIs() {
        untouched("The code of 2026 rules applies")
        assertEquals("Your OTP is [CODE_1]", ThothMask.mask("Your OTP is 2026", dflt).text)
    }

    @Test fun disabledCategoriesAreSkipped() {
        val t = "Call (212) 555-0147 card 4111 1111 1111 1111"
        assertEquals("Call (212) 555-0147 card [CARD_1]", ThothMask.mask(t, setOf(ThothMask.Cat.CARD)).text)
        assertEquals(t, ThothMask.mask(t, emptySet()).text)
    }

    // ---------------- round trip ----------------
    @Test fun restoresOriginals() {
        val m = ThothMask.mask("Call (212) 555-0147 about card 4111 1111 1111 1111", dflt)
        val r = m.restore("Please call [PHONE_1] about card [CARD_1].")
        assertEquals(ThothMask.Restored.Ok("Please call (212) 555-0147 about card 4111 1111 1111 1111."), r)
    }

    @Test fun spanishAndChineseKeepPlaceholders() {
        val m = ThothMask.mask("Call (212) 555-0147 soon", dflt)
        assertEquals(ThothMask.Restored.Ok("Llame al (212) 555-0147 pronto"), m.restore("Llame al [PHONE_1] pronto"))
        assertEquals(ThothMask.Restored.Ok("\u8BF7\u5C3D\u5FEB\u62E8\u6253 (212) 555-0147"), m.restore("\u8BF7\u5C3D\u5FEB\u62E8\u6253 [PHONE_1]"))
        // full-width / lenticular brackets, lower case, a space: tidied back to the exact placeholder
        assertEquals(ThothMask.Restored.Ok("\u8BF7\u62E8\u6253(212) 555-0147"), m.restore("\u8BF7\u62E8\u6253\u3010PHONE_1\u3011"))
        assertEquals(ThothMask.Restored.Ok("a (212) 555-0147"), m.restore("a [phone 1]"))
    }

    @Test fun droppedAlteredOrInventedPlaceholderFails() {
        val m = ThothMask.mask("Call (212) 555-0147 or (415) 555-0132", dflt)
        assertTrue(m.restore("Call [PHONE_1] only") is ThothMask.Restored.Failed)          // dropped
        assertTrue(m.restore("Call [PHONE_1] or [PHONE_3]") is ThothMask.Restored.Failed)  // invented number
        assertTrue(m.restore("Call [PHONE_1] or [CARD_1]") is ThothMask.Restored.Failed)   // wrong tag
        assertTrue(m.restore("Call PHONE_1 or PHONE_2") is ThothMask.Restored.Failed)      // brackets gone
        assertTrue(m.restore("Call [PHONE_1] or [PHONE_2") is ThothMask.Restored.Failed)   // broken bracket
        assertTrue(m.restore("Call [PHONE_1] or [PHONE_2]") is ThothMask.Restored.Ok)
    }

    @Test fun summaryMayDropButNeverAlter() {
        val m = ThothMask.mask("Call (212) 555-0147 or (415) 555-0132", dflt)
        assertTrue(m.restore("Short: call [PHONE_1]", lenient = true) is ThothMask.Restored.Ok)
        assertTrue(m.restore("Short: call [PHONE_9]", lenient = true) is ThothMask.Restored.Failed)
        assertTrue(ThothMask.lenientFor(HermesMode.SUMMARIZE))
        assertFalse(ThothMask.lenientFor(HermesMode.TRANSLATE_ES))
    }

    @Test fun roundTripSendsOnlyMaskedText() {
        var seen = ""
        var counted = 0
        val out = ThothMask.roundTrip("Call (212) 555-0147 card 4111 1111 1111 1111", HermesMode.FIX, dflt, { counted += it }) { sent ->
            seen = sent; sent.replace("Call", "Please call")
        }
        assertEquals("Call [PHONE_1] card [CARD_1]", seen)
        assertEquals("Please call (212) 555-0147 card 4111 1111 1111 1111", out)
        assertEquals(2, counted)
    }

    @Test fun roundTripFailureThrowsWarning() {
        val e = assertFailsWith<HermesException> {
            ThothMask.roundTrip("Call (212) 555-0147", HermesMode.FIX, dflt, {}) { "Call me" }
        }
        assertEquals(ThothMask.WARNING, e.message)
    }

    @Test fun nothingToMaskIsPassedThroughUntouched() {
        var counted = 0
        assertEquals("ok", ThothMask.roundTrip("hello world", HermesMode.FIX, dflt, { counted += it }) { "ok" })
        assertEquals(0, counted)
    }

    // ---------------- settings + count ----------------
    @Test fun settingsDefaultsAndToggles() {
        val s = MaskStore()
        assertTrue(ThothMask.isOn(s))
        assertEquals(dflt, ThothMask.enabled(s))
        ThothMask.setCat(s, ThothMask.Cat.EMAIL, true); ThothMask.setCat(s, ThothMask.Cat.PHONE, false)
        assertTrue(ThothMask.Cat.EMAIL in ThothMask.enabled(s)); assertFalse(ThothMask.Cat.PHONE in ThothMask.enabled(s))
        ThothMask.setOn(s, false)
        assertEquals(emptySet(), ThothMask.enabled(s))
        assertTrue(ThothMask.isOn(null)) // before attach: safe default is ON
    }

    @Test fun maskedCountIsANumberPerDay() {
        val s = MaskStore(); var day = "2026-11-29"
        ThothPrivacy.today = { day }; ThothPrivacy.attachStore(s)
        try {
            assertEquals(0, ThothPrivacy.maskedToday())
            ThothPrivacy.addMasked(2); ThothPrivacy.addMasked(1)
            assertEquals(3, ThothPrivacy.maskedToday())
            assertEquals("Masked 3 items today", ThothPrivacy.maskedLine())
            day = "2026-11-30"
            assertEquals(0, ThothPrivacy.maskedToday())
            ThothPrivacy.addMasked(1)
            assertEquals("Masked 1 item today", ThothPrivacy.maskedLine())
            // the store holds numbers and a day only, never content
            assertTrue(s.map.values.all { v -> v.all { it.isDigit() || it == '-' } })
        } finally { ThothPrivacy.attachStore(null) }
    }

    // ---------------- wire level: the server only ever sees placeholders ----------------
    @Test fun httpCallCarriesOnlyMaskedText() {
        val body = AtomicReference("")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/rewrite") { ex ->
            val b = ex.requestBody.readBytes().toString(Charsets.UTF_8); body.set(b)
            val text = Regex("\"text\":\"([^\"]*)\"").find(b)!!.groupValues[1]
            val res = "{\"result\":\"" + text.replace("Call", "Please call") + "\"}"
            ex.sendResponseHeaders(200, res.length.toLong()); ex.responseBody.use { it.write(res.toByteArray()) }
        }
        server.start()
        val s = MaskStore(); ThothPrivacy.attachStore(s)
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val out = HermesClient.rewrite(base, "tok", "Call (212) 555-0147 card 4111 1111 1111 1111", HermesMode.FIX)
            assertEquals("Please call (212) 555-0147 card 4111 1111 1111 1111", out)
            assertTrue(body.get().contains("[PHONE_1]") && body.get().contains("[CARD_1]"), body.get())
            assertFalse(body.get().contains("555") || body.get().contains("4111"), body.get())
            assertEquals(2, ThothPrivacy.maskedToday())
            // masking off: text goes as typed
            ThothMask.setOn(s, false)
            HermesClient.rewrite(base, "tok", "Call (212) 555-0147", HermesMode.FIX)
            assertTrue(body.get().contains("555-0147"))
        } finally { server.stop(0); ThothPrivacy.attachStore(null) }
    }
}
