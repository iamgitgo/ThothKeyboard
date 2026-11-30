// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth H (40): AI features (rewrite, translate, Send, Vault... and the mic) are off in banking, payment and wallet apps,
 * and in fields that look like payment inputs. Pure logic; the lists are package names only and live in the privacy store.
 * No screen content is read: only the app's package name and the field's declared type/hint are looked at.
 */
object ThothAppBlock {
    const val OFF_MESSAGE = "AI is off in this app"
    const val OFF_FIELD_MESSAGE = "AI is off in payment fields"
    const val MIC_OFF_MESSAGE = "AI is off in this app \u2014 voice typing too"
    const val MAX_APPS = 200

    /** Ids as published on Google Play (from memory except where the S26 listed them: Chase, Capital One, Google Wallet, Samsung Pay). */
    val DEFAULTS: List<String> = listOf(
        // US banks
        "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile", "com.citi.citimobile", "com.konylabs.capitalone",
        "com.usaa.mobile.android.usaa", "com.usbank.mobilebanking", "com.pnc.ecommerce.mobile", "com.regions.mobbanking",
        "com.td", "com.ally.MobileBanking", "com.clairmail.fth", "com.huntington.m", "com.schwab.mobile", "com.fidelity.android",
        "com.sofi.mobile", "com.onedebit.chime", "com.americanexpress.android.acctsvcs.us", "com.discoverfinancial.mobile",
        // US payments / wallets / crypto
        "com.paypal.android.p2pmobile", "com.venmo", "com.zellepay.zelle", "com.squareup.cash", "com.google.android.apps.walletnfcrel",
        "com.samsung.android.spay", "com.robinhood.android", "com.coinbase.android",
        // India payments
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp", "com.dreamplug.androidapp",
        "com.freecharge.android", "com.mobikwik_new",
        // India banks
        "com.sbi.lotusintouch", "com.sbi.SBIFreedomPlus", "com.snapwork.hdfc", "com.hdfcbank.payzapp", "com.csam.icici.bank.imobile",
        "com.icicibank.pockets", "com.axis.mobile", "com.upi.axispay", "com.msf.kbank.mobile", "com.canarabank.mobility",
        "com.bankofbaroda.mconnect", "com.pnb.onestop", "com.idfcfirstbank.optimus", "com.yesbank", "com.unionbank.ecommerce.mobile.android",
    )

    /** Anything whose package has a dotted part named like these is treated as a bank app even if it is not in the list. */
    private val SEGMENT_WORDS = setOf("mobilebanking", "netbanking", "mbanking", "onlinebanking", "bankingapp")

    private val FIELD_HINT = Regex("""(?i)\b(card ?(?:number|no)|credit card|debit card|cvv|cvc|csc|security code|expir(?:y|ation)|iban|routing(?: number)?|account ?(?:number|no)|sort code|upi ?(?:id|pin)?|mpin|\bpin\b|card holder|name on card)\b""")

    // ---------------- store keys ----------------
    private const val KEY_ADDED = "block_added"
    private const val KEY_REMOVED = "block_removed"
    private const val KEY_MIC_OK = "block_mic_ok"
    private const val KEY_OFF = "block_off" // master switch for the whole feature; default on

    fun parse(raw: String?): Set<String> =
        (raw ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() && it.length <= 120 }.take(MAX_APPS).toCollection(LinkedHashSet())

    private fun ser(s: Collection<String>) = s.joinToString(",")

    fun featureOn(s: ThothPrivacy.Store?): Boolean = s?.get(KEY_OFF) != "1"
    fun setFeatureOn(s: ThothPrivacy.Store, on: Boolean) = s.put(mapOf(KEY_OFF to if (on) "0" else "1"))

    fun added(s: ThothPrivacy.Store?): Set<String> = parse(s?.get(KEY_ADDED))
    fun removed(s: ThothPrivacy.Store?): Set<String> = parse(s?.get(KEY_REMOVED))

    /** Effective list: defaults minus the ones Amit removed, plus the ones he added. Sorted for display. */
    fun list(s: ThothPrivacy.Store?): List<String> =
        ((DEFAULTS.toSet() - removed(s)) + added(s)).sorted()

    fun isBankPackage(pkg: String?, s: ThothPrivacy.Store?): Boolean {
        if (pkg.isNullOrBlank() || !featureOn(s)) return false
        if (pkg in removed(s)) return false
        if (pkg in added(s) || pkg in DEFAULTS) return true
        return pkg.split('.').any { it.lowercase() in SEGMENT_WORDS }
    }

    /** Add the package (also un-removes a default). */
    fun add(s: ThothPrivacy.Store, pkg: String?) {
        if (pkg.isNullOrBlank() || pkg.length > 120) return
        val rem = removed(s) - pkg
        val add = if (pkg in DEFAULTS) added(s) else added(s) + pkg
        s.put(mapOf(KEY_REMOVED to ser(rem), KEY_ADDED to ser(add.take(MAX_APPS))))
    }

    /** Remove: a default goes on the removed list, a user-added one is dropped. Its mic override goes too. */
    fun remove(s: ThothPrivacy.Store, pkg: String?) {
        if (pkg.isNullOrBlank()) return
        val add = added(s) - pkg
        val rem = if (pkg in DEFAULTS) removed(s) + pkg else removed(s)
        s.put(mapOf(KEY_REMOVED to ser(rem), KEY_ADDED to ser(add), KEY_MIC_OK to ser(micOverrides(s) - pkg)))
    }

    fun resetToDefaults(s: ThothPrivacy.Store) = s.put(mapOf(KEY_REMOVED to "", KEY_ADDED to "", KEY_MIC_OK to ""))

    // ---------------- mic override (per app) ----------------
    fun micOverrides(s: ThothPrivacy.Store?): Set<String> = parse(s?.get(KEY_MIC_OK))
    fun micAllowed(s: ThothPrivacy.Store?, pkg: String?): Boolean = pkg != null && pkg in micOverrides(s)
    fun toggleMic(s: ThothPrivacy.Store, pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val cur = micOverrides(s)
        val next = if (pkg in cur) cur - pkg else cur + pkg
        s.put(mapOf(KEY_MIC_OK to ser(next)))
        return pkg in next
    }

    // ---------------- fields ----------------
    /** Payment-looking field from its declared label / hint / private options only (the typed text is never read). */
    fun isPaymentField(hint: CharSequence?, label: CharSequence?, privateOptions: String?): Boolean {
        val s = listOfNotNull(hint?.toString(), label?.toString(), privateOptions).joinToString(" ").take(300)
        return s.isNotBlank() && FIELD_HINT.containsMatchIn(s)
    }

    /** Why AI is off here, or null when it is allowed. App list wins over the field heuristic for the message. */
    fun reason(s: ThothPrivacy.Store?, pkg: String?, hint: CharSequence?, label: CharSequence?, privateOptions: String?): String? = when {
        isBankPackage(pkg, s) -> OFF_MESSAGE
        featureOn(s) && isPaymentField(hint, label, privateOptions) -> OFF_FIELD_MESSAGE
        else -> null
    }

    /** Mic: blocked in listed apps and payment fields unless Amit overrode this one app. */
    fun micBlocked(s: ThothPrivacy.Store?, pkg: String?, hint: CharSequence?, label: CharSequence?, privateOptions: String?): Boolean =
        reason(s, pkg, hint, label, privateOptions) != null && !micAllowed(s, pkg)
}
