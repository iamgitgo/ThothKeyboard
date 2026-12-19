// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * App rows (12-02): the thin context row above the keys. Pure logic only (no Android): which package gets which profile,
 * which buttons it shows, the saved per-app choices, and the height rule. Tested in AppRowProfilesTest.
 *
 * Rules (Amit's approved design):
 *  - the row is picked by the foreground app's PACKAGE NAME only; nothing on screen is read;
 *  - apps without a profile get no row; banking/payment apps (the privacy blocklist), password/payment fields and a locked phone get no row;
 *  - a master switch turns the whole feature off; per-app on/off, hide, reorder and add live in Settings > App rows;
 *  - every button reuses an existing Thoth feature (see [Btn]); the dispatcher is in HermesController.runAppRow.
 */
object AppRowProfiles {
    /** Every button the row can show. [id] is what is saved; [label] is what is drawn (text only, no icons). */
    enum class Btn(val id: String, val label: String, val long: String, val folder: String? = null) {
        REPLY_SAME("reply_same", "Reply", "Reply in the same language (selected or copied message)"),
        EN_ES("en_es", "EN\u2192ES", "English to Spanish with preview (selected text)"),
        ES_EN("es_en", "ES\u2192EN", "Spanish to English with preview (selected text)"),
        EN_ZH("en_zh", "EN\u2192\u4E2D\u6587", "English to Chinese with preview (selected text)"),
        SUMMARIZE("summarize", "Summarize", "Summarize the selected or copied text"),
        ASK_AI("ask_ai", "Ask AI", "Ask AI about the selected or copied text"),
        EMAIL("email", "Email draft", "Turn the selected notes into an email draft"),
        TONE("tone", "Tone", "Formal to casual slider on the selected text"),
        SNIPPET("snippet", "Snippet", "Open your snippets"),
        SIGNATURE("signature", "Signature", "Insert your signature snippet"),
        VOICE("voice", "Voice note", "Record a voice note to text"),
        IDEA("idea", "Idea", "New idea note in Obsidian (selected text goes in)"),
        PASTE_GO("paste_go", "Paste & go", "Paste the copied text and press Go"),
        COPY_URL("copy_url", "Copy URL", "Copy the address bar text"),
        SEND_MAC("send_mac", "To Mac", "Send the selected or copied text to your Mac"),
        PASTE("paste", "Paste", "Paste the copied text"),
        COPY("copy", "Copy", "Copy the selected text"),
        BUY("buy", "Buy capture", "Save the selected or copied text as a #buy note"),
        REMIND("remind", "Remind me", "Reminder from the copied text (asks before it sets anything)"),
        FOLLOWUP("followup", "Follow-up draft", "Friendly follow-up message from the selected or copied call notes (preview first)"),
        TODO_LIST("todo_list", "To-do list", "Turn the selected or copied call notes into a to-do list (preview first)"),
        TO_TASK("to_task", "\u2192 Task", "Send the selected or copied text to GGGP as one task (asks first)"),

        // ---- W1 (12-18): buttons of the web-app rows (Astral, GGGP, Mauj, LAJIIIWIBE, Chitragupt). Each reuses an existing feature. ----
        SEARCH_ASTRAL("search_astral", "Search Astral", "Search Astral's Library for the selected text"),
        BRAND_NAMES("brand_names", "Brand names", "Your 'Brand names' snippets", folder = "Brand names"),
        AI_STAR("ai_star", "AI \u2728", "Open the AI row (fix, translate, rewrite)"),
        NEW_TASK("new_task", "+ Task", "Send the selected or copied text to GGGP as one task (asks first)"),
        TODAY("today", "Today's date", "Type today's date"),
        DIARY("diary", "Diary", "Open the diary chips"),
        DATE_TIME("date_time", "Date/time", "Type the date and time"),
        OUTREACH("outreach", "Outreach", "Your 'Outreach' snippets", folder = "Outreach"),
        ES_EN_AUTO("es_en_auto", "ES\u2194EN", "Translate the selected text: English goes to Spanish, Spanish to English (preview first)"),
        CREATOR_BRIEF("creator_brief", "Creator brief", "Your 'Creator brief' snippets", folder = "Creator brief"),
        EXPLAIN("explain", "Explain", "Explain the selected or copied text in simple words"),
        TO_OBSIDIAN("to_obsidian", "\u2192 Obsidian", "Save your text to Obsidian's Keyboard Inbox (you tap Save)"),
        TO_IDEA("to_idea", "\u2192 Idea", "New idea note in Obsidian (selected text goes in; asks first)");

        companion object {
            fun byId(id: String): Btn? = values().firstOrNull { it.id == id }
        }
    }

    /** A profile. [custom] = Obsidian: its chips are the Phase 4 row (unchanged); [buttons] is empty for it. */
    enum class Profile(val id: String, val label: String, val onByDefault: Boolean, val buttons: List<Btn>,
                       val custom: Boolean = false, val snippetFolder: String? = null, val webId: String? = null) {
        OBSIDIAN("obsidian", "Obsidian", true, emptyList(), custom = true),
        WHATSAPP("whatsapp", "WhatsApp", true, listOf(Btn.REPLY_SAME, Btn.EN_ES, Btn.SUMMARIZE, Btn.SNIPPET, Btn.VOICE, Btn.IDEA)),
        TELEGRAM("telegram", "Telegram", true, listOf(Btn.REPLY_SAME, Btn.EN_ES, Btn.SUMMARIZE, Btn.SNIPPET, Btn.VOICE, Btn.IDEA)),
        BROWSER("browser", "Firefox / Chrome", true, listOf(Btn.PASTE_GO, Btn.COPY_URL, Btn.SEND_MAC, Btn.ASK_AI, Btn.IDEA, Btn.SNIPPET)),
        EMAIL("email", "Gmail / Thunderbird", true, listOf(Btn.EMAIL, Btn.TONE, Btn.EN_ZH, Btn.SIGNATURE, Btn.SNIPPET, Btn.IDEA)),
        INSTAGRAM("instagram", "Instagram", true, listOf(Btn.REPLY_SAME, Btn.EN_ES, Btn.ES_EN, Btn.SNIPPET, Btn.IDEA, Btn.VOICE), snippetFolder = "Outreach"),
        YOUTUBE("youtube", "YouTube", false, listOf(Btn.PASTE, Btn.IDEA, Btn.SEND_MAC, Btn.SUMMARIZE, Btn.SNIPPET)),
        AMAZON("amazon", "Amazon", false, listOf(Btn.PASTE, Btn.COPY, Btn.EN_ZH, Btn.BUY)),
        /** R1: Call Notes (native app). The web apps (Astral, GGGP, Mauj, LAJIIIWIBE, Chitragupt) get no row yet: they all report com.android.chrome (see docs). */
        CALLNOTES("callnotes", "Call Notes", true, listOf(Btn.FOLLOWUP, Btn.TODO_LIST, Btn.REMIND, Btn.TO_TASK)),
        /**
         * W1: the five web apps (WebAPKs). They all report com.android.chrome, so the row is chosen by [webId], the one value the
         * separate Thoth Window helper hands over (see [ThothWindowClient]). No helper / service off = no value = these rows never show.
         * Prompts (Astral) is NOT here: Astral has no Prompts screen to open (gap listed in docs). "My apps" is added to every row by AppRowView.
         */
        ASTRAL("astral", "Astral (web app)", true, listOf(Btn.SEARCH_ASTRAL, Btn.BRAND_NAMES, Btn.AI_STAR), webId = "astral"),
        GGGP_WEB("gggp", "GGGP (web app)", true, listOf(Btn.NEW_TASK, Btn.TODAY, Btn.SNIPPET, Btn.AI_STAR), webId = "gggp"),
        MAUJ("mauj", "Mauj (web app)", true, listOf(Btn.DIARY, Btn.DATE_TIME, Btn.REMIND), webId = "mauj"),
        LAJIIIWIBE("lajiiiwibe", "LAJIIIWIBE (web app)", true, listOf(Btn.OUTREACH, Btn.ES_EN_AUTO, Btn.CREATOR_BRIEF, Btn.SIGNATURE), webId = "lajiiiwibe"),
        CHITRAGUPT("chitragupt", "Chitragupt (web app)", true, listOf(Btn.SUMMARIZE, Btn.EXPLAIN, Btn.TO_OBSIDIAN, Btn.TO_IDEA), webId = "chitragupt"),
        /** The generic row: no package of its own; shown only for apps the user adds in Settings > App rows. */
        GENERIC("generic", "Other apps", false, listOf(Btn.IDEA, Btn.SNIPPET, Btn.REMIND));

        companion object { fun byId(id: String): Profile? = values().firstOrNull { it.id == id } }
    }

    /** Package ids (verified on the S26 on 12-02: org.mozilla.fenix is Firefox Nightly 163.0a1). */
    val PACKAGES: Map<Profile, Set<String>> = mapOf(
        Profile.OBSIDIAN to setOf("md.obsidian"),
        Profile.WHATSAPP to setOf("com.whatsapp", "com.whatsapp.w4b"),
        Profile.TELEGRAM to setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus"),
        Profile.BROWSER to setOf("org.mozilla.fenix", "org.mozilla.firefox", "org.mozilla.firefox_beta", "com.android.chrome"),
        Profile.EMAIL to setOf("com.google.android.gm", "net.thunderbird.android", "net.thunderbird.android.beta", "com.fsck.k9"),
        Profile.INSTAGRAM to setOf("com.instagram.android"),
        Profile.YOUTUBE to setOf("com.google.android.youtube"),
        Profile.CALLNOTES to setOf("com.iamgitgo.callnotes"),
        Profile.AMAZON to setOf("com.amazon.mShop.android.shopping", "in.amazon.mShop.android.shopping", "com.amazon.mShop.android"),
    )

    const val ROW_DP = 38 // 36-40 dp by the design
    const val MAX_BUTTONS = 8 // 6 by default; Add can take it to 8 (the row scrolls sideways)
    const val MAX_GENERIC_APPS = 40

    /** The packages a web app can report (WebAPKs run inside Chrome). The helper's value is only trusted for these. */
    val WEB_HOSTS = setOf("com.android.chrome")

    /** The web-app profile for [webApp] ("astral" ...), only while the field belongs to Chrome/WebAPK ([WEB_HOSTS]); anything else is null. */
    fun webProfileOf(pkg: String?, webApp: String?): Profile? {
        if (pkg == null || pkg !in WEB_HOSTS || webApp.isNullOrBlank()) return null
        return Profile.values().firstOrNull { it.webId != null && it.webId == webApp }
    }

    /** The built-in profile of a package, or null. The generic row is not here (see [resolve]). */
    fun profileOf(pkg: String?): Profile? {
        if (pkg.isNullOrBlank()) return null
        return PACKAGES.entries.firstOrNull { pkg in it.value }?.key
    }

    // ---------------- saved choices ----------------

    /** One profile's saved choices: [on] null = use the default; [order] null = the default list; [hidden] are skipped when drawing. */
    data class PState(val on: Boolean? = null, val order: List<Btn>? = null, val hidden: Set<Btn> = emptySet())

    data class Config(val master: Boolean = true, val states: Map<String, PState> = emptyMap(), val genericApps: Set<String> = emptySet(),
                      val keepTotalHeight: Boolean = false, val rowAbove: Boolean = true,
                      val rowScale: Float? = null) { // keepTotalHeight default OFF (12-16): keys keep full size, the row adds height. rowScale = remembered key height for apps WITH a row (null = same as the no-row size) // rowAbove: row over the icon bar (default) or below it (old order)
        fun state(p: Profile) = states[p.id] ?: PState()
        fun isOn(p: Profile) = state(p).on ?: p.onByDefault
        /** The full list in the user's order (hidden ones included, so Settings can show and un-hide them). */
        fun list(p: Profile): List<Btn> = state(p).order ?: p.buttons
        /** What the row draws: the ordered list minus hidden, capped. */
        fun shown(p: Profile): List<Btn> = list(p).filter { it !in state(p).hidden }.take(MAX_BUTTONS)
    }

    fun withOn(c: Config, p: Profile, on: Boolean) = c.copy(states = c.states + (p.id to c.state(p).copy(on = on)))
    fun withHidden(c: Config, p: Profile, b: Btn, hide: Boolean): Config {
        val s = c.state(p)
        return c.copy(states = c.states + (p.id to s.copy(order = c.list(p), hidden = if (hide) s.hidden + b else s.hidden - b)))
    }
    fun withMove(c: Config, p: Profile, b: Btn, delta: Int): Config {
        val l = c.list(p).toMutableList(); val i = l.indexOf(b)
        if (i < 0) return c
        val j = (i + delta).coerceIn(0, l.size - 1)
        if (j == i) return c
        l.removeAt(i); l.add(j, b)
        return c.copy(states = c.states + (p.id to c.state(p).copy(order = l)))
    }
    fun withAdd(c: Config, p: Profile, b: Btn): Config {
        val l = c.list(p)
        if (b in l || l.size >= MAX_BUTTONS) return c
        return c.copy(states = c.states + (p.id to c.state(p).copy(order = l + b)))
    }
    /** Removes a button the user added (or any button) from the list; defaults can be brought back with [withReset]. */
    fun withRemove(c: Config, p: Profile, b: Btn): Config {
        val s = c.state(p)
        return c.copy(states = c.states + (p.id to s.copy(order = c.list(p) - b, hidden = s.hidden - b)))
    }
    fun withReset(c: Config, p: Profile) = c.copy(states = c.states - p.id)
    fun withGenericApp(c: Config, pkg: String, add: Boolean): Config {
        val clean = pkg.trim()
        if (clean.isEmpty() || clean.length > 120 || !clean.matches(Regex("[A-Za-z0-9_.]+"))) return c
        return c.copy(genericApps = if (add) (c.genericApps + clean).take(MAX_GENERIC_APPS).toSet() else c.genericApps - clean)
    }

    // ---------------- save format: plain text, one line per item (no JSON dependency, easy to test) ----------------
    // master=1
    // keep=1
    // p|<profile>|<on:1|0|->|<order csv or ->|<hidden csv or ->
    // g|<package>

    fun serialize(c: Config): String = buildString {
        append("master=").append(if (c.master) 1 else 0).append('\n')
        append("keep=").append(if (c.keepTotalHeight) 1 else 0).append('\n')
        append("pos=").append(if (c.rowAbove) "above" else "below").append('\n') // missing line = above
        c.rowScale?.let { append("rowscale=").append(ThothHeight.percent(it)).append('\n') } // whole percent, e.g. rowscale=90
        c.states.forEach { (id, s) ->
            append("p|").append(id).append('|').append(when (s.on) { true -> "1"; false -> "0"; null -> "-" }).append('|')
                .append(s.order?.joinToString(",") { it.id } ?: "-").append('|')
                .append(if (s.hidden.isEmpty()) "-" else s.hidden.joinToString(",") { it.id }).append('\n')
        }
        c.genericApps.forEach { append("g|").append(it).append('\n') }
    }

    fun parse(raw: String?): Config {
        if (raw.isNullOrBlank()) return Config()
        var master = true; var keep = false; var above = true; var rowScale: Float? = null
        val states = LinkedHashMap<String, PState>(); val generic = LinkedHashSet<String>()
        raw.lineSequence().forEach { line ->
            when {
                line.startsWith("master=") -> master = line.substringAfter('=') != "0"
                line.startsWith("keep=") -> keep = line.substringAfter('=') != "0"
                line.startsWith("rowscale=") -> rowScale = line.substringAfter('=').trim().toIntOrNull()?.let { ThothHeight.clamp(it / 100f) }
                line.startsWith("pos=") -> above = line.substringAfter('=').trim() != "below"
                line.startsWith("g|") -> line.substringAfter('|').trim().takeIf { it.isNotEmpty() && it.length <= 120 }?.let { if (generic.size < MAX_GENERIC_APPS) generic += it }
                line.startsWith("p|") -> {
                    val f = line.split('|')
                    val p = f.getOrNull(1)?.let { Profile.byId(it) } ?: return@forEach
                    val on = when (f.getOrNull(2)) { "1" -> true; "0" -> false; else -> null }
                    val order = f.getOrNull(3)?.takeIf { it != "-" }?.split(',')?.mapNotNull { Btn.byId(it) }?.distinct()?.take(MAX_BUTTONS)
                    val hidden = f.getOrNull(4)?.takeIf { it != "-" }?.split(',')?.mapNotNull { Btn.byId(it) }?.toSet().orEmpty()
                    states[p.id] = PState(on, order, hidden)
                }
            }
        }
        return Config(master, states, generic, keep, above, rowScale)
    }

    // ---------------- resolution ----------------

    class Resolved(val profile: Profile, val buttons: List<Btn>)

    /**
     * Which row (if any) shows for [pkg]. [hiddenHere] = the field/app/phone says no row: banking/payment app, password or payment field, locked phone
     * (see [hideReason]). Order of checks: master switch, hidden, profile, per-app on/off. Unknown apps get a row only when the user added them (generic).
     */
    fun resolve(pkg: String?, cfg: Config, hiddenHere: Boolean, webApp: String? = null): Resolved? {
        if (!cfg.master || hiddenHere || pkg.isNullOrBlank()) return null
        val p = webProfileOf(pkg, webApp) ?: profileOf(pkg)
        if (p != null) {
            if (!cfg.isOn(p)) return null
            return Resolved(p, if (p.custom) emptyList() else cfg.shown(p)).takeIf { p.custom || it.buttons.isNotEmpty() }
        }
        if (pkg in cfg.genericApps) { // an app the user added in Settings > App rows: the generic row (Idea, Snippet, Remind me)
            val b = cfg.shown(Profile.GENERIC)
            return if (b.isEmpty()) null else Resolved(Profile.GENERIC, b)
        }
        return null
    }

    /**
     * The "no row here" gate, reusing the privacy rules: the banking/payment app list + payment-looking fields ([ThothAppBlock]),
     * password / secret input types, and a locked phone. Returns a short reason or null (row allowed).
     */
    fun hideReason(store: ThothPrivacy.Store?, pkg: String?, inputType: Int, hint: CharSequence?, label: CharSequence?, privateOptions: String?, locked: Boolean): String? = when {
        locked -> "locked"
        HermesClient.isBlockedInputType(inputType) -> "password field"
        ThothAppBlock.reason(store, pkg, hint, label, privateOptions) != null -> "banking or payment"
        else -> null
    }

    // ---------------- confirm gating (12-16) ----------------

    /**
     * Row buttons with a real side effect (send to the Mac, write a note) never fire on the first tap: they open the same
     * "Send?" confirm row the Command layer uses and run only on the second tap. [hasSelection] matters for Idea only:
     * no selection = an empty new note (same as the Command layer's New idea, no confirm); selected text going into a note = confirm.
     * Everything else is local (paste, copy, snippets) or already ends in its own preview / Apply / Set reminder tap (AI, Tone, Remind me)
     * or a visible Stop (Voice note).
     */
    fun needsConfirm(b: Btn, hasSelection: Boolean): Boolean = when (b) {
        Btn.SEND_MAC, Btn.BUY, Btn.TO_TASK, Btn.NEW_TASK -> true
        Btn.IDEA, Btn.TO_IDEA -> hasSelection
        else -> false
    }

    // ---------------- height rule ----------------

    /** New default keyboard-height scale: about 6% smaller than the old 100%. */
    const val DEFAULT_HEIGHT_SCALE = 0.94f
    const val SLIDER_MIN = 0.70f
    const val SLIDER_MAX = 1.10f
    /** Lowest the keys may shrink to when a row is shown (never below this share of the default height). */
    const val FLOOR_SCALE = 0.70f

    /**
     * Key area height in px. Without a row: default * scale. With a row and [keepTotal]: the keys are capped at (old 100% height - row),
     * so strip + row + keys is never taller than the keyboard was before the rows existed (the row adds no net height); floor at [FLOOR_SCALE].
     */
    fun keysHeightPx(defaultPx: Int, scale: Float, rowPx: Int, keepTotal: Boolean): Int {
        val plain = (defaultPx * scale).toInt()
        if (rowPx <= 0 || !keepTotal) return plain
        return minOf(plain, (defaultPx - rowPx).coerceAtLeast((defaultPx * FLOOR_SCALE).toInt()))
    }
}

/** Short name for the app-row button enum (used by the dispatcher in HermesController). */
typealias RowBtn = AppRowProfiles.Btn
