// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

/**
 * Thoth "Go to an app screen" (J1). Pure logic, no Android classes (JVM tests in ThothAppsTest).
 *
 * Every place is ONE Command-layer item (id `go_...`, [Act.APP_GO]); the letter map lives in [ThothCommand.DEFAULTS], the ONE map
 * shared by the Command layer (hold Tools) and the letter holds. This file only knows WHERE a place is and HOW to open it.
 *
 * Launch method (phone test T0): an explicit ACTION_VIEW to the app's WebAPK launcher component with the URL. A plain VIEW gives a
 * chooser or the wrong app because all the WebAPKs share the same host filter. Nothing here reads text, logs, or uses the network.
 */
object ThothApps {
    const val WEBAPK_LAUNCHER = "org.chromium.webapk.shell_apk.h2o.H2OTransparentLauncherActivity"
    const val HOST = "https://mac-studio.tail06b7db.ts.net"

    enum class Kind { WEBAPK, NATIVE }

    /**
     * One place. [searchParam] = the URL query name that takes the selected text (null = the place has no search, the selection is ignored).
     * [url] is the full URL for a WebAPK; for a NATIVE app [cls] is the launcher activity.
     */
    data class Place(
        val id: String, val place: String, val app: String, val kind: Kind, val pkg: String,
        val url: String? = null, val cls: String? = null, val searchParam: String? = null,
    ) {
        /** The menu label: 'Place · App' (a single-word native app shows just its name). */
        val label: String get() = if (app.isEmpty()) place else "$place \u00B7 $app"
    }

    internal const val ASTRAL = "org.chromium.webapk.a7e05587cea2332ab_v2"
    internal const val CHITRAGUPT = "org.chromium.webapk.afcf8c9e1ce84e6fc_v2" // the briefing reader (:8445); My apps sends links to its /share
    private const val GGGP = "org.chromium.webapk.a683e10f22b116ba3_v2"
    private const val MAUJ = "org.chromium.webapk.a2a3a3af1fd97569c_v2"
    private const val LAJ = "org.chromium.webapk.a5f906cfda0e6d15f_v2"
    internal const val ASTRAL_URL = "$HOST:8446/"
    private const val GGGP_URL = "$HOST/"
    private const val MAUJ_URL = "$HOST:8447/index.html"
    private const val LAJ_URL = "$HOST:8448/"

    private fun astral(id: String, place: String, dest: String, search: Boolean = false) =
        Place(id, place, "Astral", Kind.WEBAPK, ASTRAL, "$ASTRAL_URL?destination=$dest", searchParam = if (search) "search" else null)
    private fun gggp(id: String, place: String, hash: String) = Place(id, place, "GGGP", Kind.WEBAPK, GGGP, "$GGGP_URL#$hash")

    /** Every place, in the order the pickers list them. Ids are stable (they are stored in the user's command config). */
    val PLACES: List<Place> = listOf(
        astral("go_brands_astral", "Brands", "brands"),
        gggp("go_brands_gggp", "Brands", "brands"),
        Place("go_calendar_mauj", "Calendar", "Mauj", Kind.WEBAPK, MAUJ, "$MAUJ_URL#/calendar"),
        Place("go_call_notes", "Call Notes", "", Kind.NATIVE, "com.iamgitgo.callnotes", cls = "com.iamgitgo.callnotes.ui.MainActivity"),
        Place("go_diary_mauj", "Diary", "Mauj", Kind.WEBAPK, MAUJ, "$MAUJ_URL#/diary?quick=1"),
        gggp("go_goals_gggp", "Goals", "goals"),
        astral("go_influencers_astral", "Influencers", "influencers"),
        Place("go_influencers_lajiiiwibe", "Influencers", "LAJIIIWIBE", Kind.WEBAPK, LAJ, "$LAJ_URL?go=creators"),
        astral("go_library_astral", "Library", "library", search = true),
        gggp("go_loops_gggp", "Loops", "loops"),
        astral("go_market_astral", "Market", "market"),
        astral("go_occasions_astral", "Occasions", "occasions"),
        astral("go_packaging_astral", "Packaging", "packaging_production"),
        astral("go_products_astral", "Products", "products"),
        gggp("go_projects_gggp", "Projects", "projects"),
        gggp("go_today_gggp", "Today", "today"),
    )

    private val BY_ID = PLACES.associateBy { it.id }
    fun place(id: String): Place? = BY_ID[id]
    fun isPlaceId(id: String) = BY_ID.containsKey(id)

    /** The three "Jump back" items on J (newest first). */
    val JUMP_IDS = listOf("jump_1", "jump_2", "jump_3")
    const val JUMP_KEEP = 3
    fun jumpIndex(id: String): Int = JUMP_IDS.indexOf(id)

    // ---- Jump back: the last places opened through the keyboard, place ids only (no text, no URL) -----------------

    fun parseRecent(raw: String?): List<String> =
        raw.orEmpty().split(',').map { it.trim() }.filter { isPlaceId(it) }.distinct().take(JUMP_KEEP)

    /** [id] goes to the front; an older copy of it is dropped; at most [JUMP_KEEP] stay. Unknown ids are ignored. */
    fun pushRecent(raw: String?, id: String): String {
        if (!isPlaceId(id)) return parseRecent(raw).joinToString(",")
        return (listOf(id) + parseRecent(raw).filter { it != id }).take(JUMP_KEEP).joinToString(",")
    }

    /** The place behind jump item [itemId] ("jump_1" = newest), or null when there is no such recent place yet. */
    fun jumpTarget(raw: String?, itemId: String): Place? {
        val i = jumpIndex(itemId); if (i < 0) return null
        return parseRecent(raw).getOrNull(i)?.let { place(it) }
    }

    // ---- the launch intent, as plain data (the glue turns it into an android Intent) -------------------------------

    /** [action] VIEW (WebAPK: [uri] set) or MAIN + LAUNCHER category (native: [uri] null). Always an explicit [pkg]/[cls] component. */
    data class Launch(val action: String, val pkg: String, val cls: String, val uri: String?, val categoryLauncher: Boolean)

    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_MAIN = "android.intent.action.MAIN"
    const val MAX_QUERY = 80

    /** One short line from the selection, or null when there is nothing usable. */
    fun cleanQuery(selection: String?): String? {
        val q = selection.orEmpty().replace(Regex("\\s+"), " ").trim().take(MAX_QUERY).trim()
        return q.ifEmpty { null }
    }

    /** Percent-encodes (spaces as %20, not +) so the URL is the same everywhere. */
    fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** The selected text rides along as the query only for places that have a search parameter; every other place ignores it. */
    fun urlFor(p: Place, selection: String?): String? {
        val base = p.url ?: return null
        val q = cleanQuery(selection)
        val sp = p.searchParam
        if (q == null || sp == null) return base
        val sep = if (base.contains('?')) "&" else "?"
        return "$base$sep$sp=${encode(q)}"
    }

    fun launchFor(p: Place, selection: String?): Launch? = when (p.kind) {
        Kind.WEBAPK -> urlFor(p, selection)?.let { Launch(ACTION_VIEW, p.pkg, WEBAPK_LAUNCHER, it, false) }
        Kind.NATIVE -> p.cls?.let { Launch(ACTION_MAIN, p.pkg, it, null, true) }
    }

    /** Catalog items for the Command layer (one per place and one per jump slot). */
    fun catalogItems(): List<CmdItem> =
        PLACES.map { p ->
            val where = if (p.kind == Kind.NATIVE) "Opens the ${p.place} app" else "Opens ${p.place} in ${p.app}" + if (p.searchParam != null) " (your selected text becomes the search)" else ""
            CmdItem(p.id, Act.APP_GO, p.label, where)
        } + JUMP_IDS.mapIndexed { i, id ->
            CmdItem(id, Act.APP_JUMP, "Jump back ${i + 1}", "Reopens a place you opened with the keyboard (newest first)")
        }
}
