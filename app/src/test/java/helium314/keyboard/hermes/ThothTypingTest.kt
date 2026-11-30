// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.util.Calendar
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Thoth G: shortcut expansion, snippet folders / variables, smart dates (English + Hinglish), cursor-slide thresholds, clipboard expiry. */
class ThothTypingTest {
    private fun day(y: Int, m: Int, d: Int): Calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, m - 1, d, 12, 0, 0) }
    private fun iso(c: Calendar) = ThothSmartDates.format(c, "yyyy-MM-dd")
    private val sunday = day(2026, 11, 29)    // Sunday
    private val wednesday = day(2026, 12, 2)  // Wednesday

    private fun find(text: String, today: Calendar = sunday) = ThothSmartDates.find(text, today)
    private fun dates(text: String, today: Calendar = sunday) = find(text, today).map { iso(it.date) }

    // ---------------- shortcuts ----------------

    @Test fun shortcutListParses() {
        val m = ThothShortcuts.parse("addr = 12 Main St\nOMW=On my way\\nsoon\nbad line\n = nokey\nspa ce = x\nlong; = semi\n")
        assertEquals("12 Main St", m["addr"])
        assertEquals("On my way\nsoon", m["omw"])          // key lower-cased, \n -> new line
        assertEquals("semi", m["long"])                    // trailing ';' in the key is ignored
        assertEquals(3, m.size)                            // bad line, empty key and key with a space dropped
    }

    @Test fun shortcutExpandsOnlyWholeWordCaseInsensitive() {
        val m = ThothShortcuts.parse("addr = 12 Main St")
        assertEquals("12 Main St", ThothShortcuts.lookup(m, "addr", blocked = false))
        assertEquals("12 Main St", ThothShortcuts.lookup(m, "ADDR", blocked = false))
        assertNull(ThothShortcuts.lookup(m, "addre", blocked = false))
        assertNull(ThothShortcuts.lookup(m, "dr", blocked = false))
        assertNull(ThothShortcuts.lookup(m, "", blocked = false))
    }

    @Test fun shortcutNeverExpandsInPasswordFields() {
        val m = ThothShortcuts.parse("addr = 12 Main St")
        assertNull(ThothShortcuts.lookup(m, "addr", blocked = true))
        // the same rule the keyboard uses (HermesClient.isBlockedInputType): password + e-mail field types are blocked
        val pwd = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertTrue(HermesClient.isBlockedInputType(pwd))
        assertTrue(HermesClient.isBlockedInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertFalse(HermesClient.isBlockedInputType(android.text.InputType.TYPE_CLASS_TEXT))
    }

    @Test fun triggersAreSemicolonAndSpaceOnly() {
        assertTrue(ThothShortcuts.isTrigger(';'.code)); assertTrue(ThothShortcuts.isTrigger(' '.code))
        assertFalse(ThothShortcuts.isTrigger(','.code)); assertFalse(ThothShortcuts.isTrigger('a'.code)); assertFalse(ThothShortcuts.isTrigger('\n'.code))
    }

    @Test fun wordBeforeTakesTheLastToken() {
        assertEquals("addr", ThothShortcuts.wordBefore("hello addr"))
        assertEquals("addr", ThothShortcuts.wordBefore("addr"))
        assertEquals("", ThothShortcuts.wordBefore("hello "))
        assertEquals("addr", ThothShortcuts.wordBefore("line one\naddr"))
    }

    // ---------------- snippets: folders and variables ----------------

    @Test fun snippetFoldersFollowHeaders() {
        val list = HermesSnippets.parse("Loose | no folder\n## Suppliers\nPrice | Hi {name} {qty}\nSample | s\n## Brand\nIntro | hello\n")
        assertEquals(listOf("", "Suppliers", "Suppliers", "Brand"), list.map { it.folder })
        assertEquals(listOf("Suppliers", "Brand"), HermesSnippets.folders(list))
        assertEquals(listOf("Price", "Sample"), list.filter { it.folder == "Suppliers" }.map { it.name })
    }

    @Test fun snippetDefaultsHaveThreeFolders() {
        assertEquals(listOf("Personal", "Suppliers", "Brand"), HermesSnippets.folders(HermesSnippets.parse(HermesSnippets.DEFAULT)))
    }

    @Test fun starterFoldersAreOnlyAddedOnce() {
        val plain = "A | one\n"
        val withFolders = HermesSnippets.withStarterFolders(plain)
        assertEquals(listOf("Suppliers", "Brand", "Personal"), HermesSnippets.folders(HermesSnippets.parse(withFolders)))
        assertEquals(withFolders, HermesSnippets.withStarterFolders(withFolders))
    }

    @Test fun dateAndTimeVariablesAreFilledNameAndQtyStayBlanks() {
        val (text, filled) = ThothSnippetText.prefill("Hi {name}, {qty} pcs by {DATE} at {time}.", "Fri, Dec 4, 2026", "3:05 PM")
        assertEquals("Hi {name}, {qty} pcs by Fri, Dec 4, 2026 at 3:05 PM.", text)
        assertEquals(listOf("Fri, Dec 4, 2026", "3:05 PM"), filled)      // tap-through order
        assertTrue(HermesSnippets.hasBlanks(text))                        // {name} and {qty} are still blanks
        assertEquals(IntRange(3, 8), HermesSnippets.nextBlank(text, 0))   // first blank = {name}
        assertEquals("qty", ThothSnippetText.blankLabel("{qty}"))
    }

    // ---------------- smart dates: English ----------------

    @Test fun englishBasics() {
        assertEquals(listOf("2026-11-30"), dates("see you tomorrow"))
        assertEquals(listOf("2026-11-29"), dates("today"))
        assertEquals(listOf("2026-11-28"), dates("yesterday"))
        assertEquals(listOf("2026-12-01"), dates("day after tomorrow"))     // longest phrase wins, no second chip for 'tomorrow'
        assertEquals(listOf("2026-11-27"), dates("the day before yesterday"))
    }

    @Test fun englishInNUnits() {
        assertEquals(listOf("2026-12-02"), dates("in 3 days"))
        assertEquals(listOf("2026-12-13"), dates("meet in 2 weeks"))
        assertEquals(listOf("2027-01-29"), dates("in 2 months"))
        assertEquals(listOf("2026-12-06"), dates("in a week"))
        assertEquals(listOf("2026-11-30"), dates("in one day"))
        assertTrue(find("in 0 days").isEmpty())
    }

    @Test fun englishWeekdays() {
        assertEquals(listOf("2026-12-04"), dates("Friday"))                  // coming Friday (strictly after today)
        assertEquals(listOf("2026-12-04"), dates("this friday"))
        assertEquals(listOf("2026-11-27"), dates("last friday"))
        assertEquals(listOf("2026-12-04"), dates("next Friday"))             // Sunday: next week's Friday is also the coming one -> one chip
        // Wednesday 2 Dec: next Friday = Friday of NEXT week (Dec 11); the coming Friday (Dec 4) is offered as a second chip
        assertEquals(listOf("2026-12-11", "2026-12-04"), dates("next Friday", wednesday))
        assertEquals(listOf("2026-12-07"), dates("Monday", wednesday))
        assertEquals(listOf("2026-12-09"), dates("Wednesday", wednesday))    // same weekday as today -> a week later
    }

    @Test fun englishNextWeekMonth() {
        assertEquals(listOf("2026-12-06"), dates("next week"))
        assertEquals(listOf("2026-12-29"), dates("next month"))
    }

    @Test fun phraseKeepsUserCasingAndTrailingSpace() {
        val h = find("Call me Tomorrow ").single()
        assertEquals("Tomorrow ", h.phrase)          // the space is part of what gets replaced and is put back after the date
        assertEquals("next Friday", find("ok next Friday").single().phrase)
        assertEquals("in 3 days", find("lunch in 3 days").single().phrase)
    }

    @Test fun noChipForOrdinaryText() {
        assertTrue(find("").isEmpty())
        assertTrue(find("hello world").isEmpty())
        assertTrue(find("xtomorrow").isEmpty())          // must be a whole word
        assertTrue(find("tomorrow is great").isEmpty())  // phrase must end at the cursor
        assertTrue(find("sun").isEmpty()); assertTrue(find("wed").isEmpty()); assertTrue(find("mon").isEmpty()) // 3-letter forms are ordinary words
        assertTrue(find("in days").isEmpty())
        assertTrue(find("tomorrow  ").isEmpty())         // two trailing spaces: no longer 'just typed'
    }

    // ---------------- smart dates: Hinglish ----------------

    @Test fun hinglishKalIsTomorrowFirstAndYesterdayToo() {
        val h = find("kal")
        assertEquals(listOf("2026-11-30", "2026-11-28"), h.map { iso(it.date) })
        assertEquals(listOf("tomorrow", "yesterday"), h.map { it.hint })
        assertEquals("2026-11-30 \u00B7 tomorrow", ThothSmartDates.label(h[0], h, "yyyy-MM-dd", sunday))
    }

    @Test fun hinglishParsoAaj() {
        assertEquals(listOf("2026-12-01", "2026-11-27"), dates("parso"))
        assertEquals(listOf("2026-12-01", "2026-11-27"), dates("Parson"))
        assertEquals(listOf("2026-11-29"), dates("aaj"))
        assertEquals(listOf("2026-11-29"), dates("bhai aaj"))
    }

    @Test fun hinglishDinBaadAndWeeks() {
        assertEquals(listOf("2026-12-02"), dates("3 din baad"))
        assertEquals(listOf("2026-11-26"), dates("3 din pehle"))
        assertEquals(listOf("2026-12-13"), dates("2 hafte baad"))
        assertEquals(listOf("2026-12-06"), dates("agle hafte"))
        assertEquals(listOf("2026-12-29"), dates("agle mahine"))
        assertEquals(listOf("2026-12-04"), dates("shukravar"))
        assertEquals(listOf("2026-11-30"), dates("somvar"))
    }

    @Test fun labelShowsFormatAndSingleHitHasNoHint() {
        val h = find("tomorrow")
        assertEquals("Mon, Nov 30, 2026", ThothSmartDates.label(h[0], h, ThothSmartDates.DEFAULT_FORMAT, sunday))
        assertEquals("30/11/2026", ThothSmartDates.format(h[0].date, "dd/MM/yyyy"))
        assertEquals("Mon, Nov 30, 2026", ThothSmartDates.format(h[0].date, "bad pattern ###"))   // broken pattern falls back to the default
    }

    // ---------------- cursor slide ----------------

    @Test fun slideNeedsMoreThanTheDeadZone() {
        val slop = ThothSlide.dpToPx(ThothSlide.SLOP_DP, 3f)       // 48 px at 3x density
        assertEquals(48, slop)
        assertFalse(ThothSlide.slideStarted(0, 0, slop))
        assertFalse(ThothSlide.slideStarted(slop - 1, 0, slop))     // wobble of a held finger
        assertFalse(ThothSlide.slideStarted(-(slop - 1), slop - 1, slop))
        assertTrue(ThothSlide.slideStarted(slop, 0, slop))
        assertTrue(ThothSlide.slideStarted(-slop, 0, slop))
        assertTrue(ThothSlide.slideStarted(0, slop, slop))
    }

    @Test fun longPressStillTogglesWhenFingerOnlyWobbles() {
        val slop = ThothSlide.dpToPx(ThothSlide.SLOP_DP, 3f)
        // held 450 ms with a 20 px wobble: no slide, long press allowed (language toggle)
        assertTrue(ThothSlide.longPressAllowed(ThothSlide.slideStarted(20, 5, slop), 450))
        // not held long enough yet
        assertFalse(ThothSlide.longPressAllowed(false, 200))
        // sliding finger never triggers the toggle
        assertFalse(ThothSlide.longPressAllowed(ThothSlide.slideStarted(100, 0, slop), 450))
    }

    @Test fun slideStepsAreOnePerTenDp() {
        val step = ThothSlide.dpToPx(ThothSlide.STEP_DP, 3f)        // 30 px
        assertEquals(0, ThothSlide.steps(29, step))
        assertEquals(1, ThothSlide.steps(30, step))
        assertEquals(5, ThothSlide.steps(155, step))
        assertEquals(-3, ThothSlide.steps(-95, step))
        assertEquals(0, ThothSlide.steps(100, 0))                   // broken step size never divides by zero
        assertTrue(ThothSlide.SLOP_DP > ThothSlide.STEP_DP)         // a slide always starts with at least one step
    }

    // ---------------- selection helper ----------------

    @Test fun lineAroundCursor() {
        assertEquals(-3 to 3, ThothSelect.lineAround("one\ntwo", "ish\nthree"))          // "twoish"
        assertEquals(0 to 0, ThothSelect.lineAround("abc\n", "\ndef"))
        assertEquals(-5 to 0, ThothSelect.lineAround("hello", ""))
    }

    // ---------------- clipboard rules ----------------

    @Test fun sensitiveByOsFlagPasswordManagerOrPasswordField() {
        assertTrue(ThothClipRules.isSensitive(true, null, false))                       // ClipDescription EXTRA_IS_SENSITIVE
        assertTrue(ThothClipRules.isSensitive(false, "com.x8bit.bitwarden", false))     // copied inside Bitwarden
        assertTrue(ThothClipRules.isSensitive(null, "com.agilebits.onepassword", false))
        assertTrue(ThothClipRules.isSensitive(null, "org.example.app", true))           // copied from a password field
        assertFalse(ThothClipRules.isSensitive(false, "com.whatsapp", false))
        assertFalse(ThothClipRules.isSensitive(null, null, false))
    }

    @Test fun sensitiveClipExpiresAfterSixtySeconds() {
        val t = ThothClipRules.Tracker()
        t.mark(7, now = 1_000)
        val none = { _: Long -> false }; val exists = { _: Long -> true }
        assertEquals(60_000L, ThothClipRules.SENSITIVE_TTL_MS)
        assertEquals(61_000L, t.nextDueAt())
        assertTrue(t.sweep(1_000, none, exists).isEmpty())
        assertTrue(t.sweep(60_999, none, exists).isEmpty())           // one ms early: still there
        assertEquals(listOf(7L), t.sweep(61_000, none, exists))       // exactly 60 s: wiped
        assertTrue(t.sweep(999_999, none, exists).isEmpty())          // only once
        assertEquals(0, t.size())
    }

    @Test fun pinnedClipSurvivesAndIsForgotten() {
        val t = ThothClipRules.Tracker()
        t.mark(1, 0); t.mark(2, 0)
        val pinned = { id: Long -> id == 1L }
        assertEquals(listOf(2L), t.sweep(60_000, pinned, { true }))   // pinned #1 is never wiped
        assertEquals(0, t.size())                                      // and no longer tracked
        // pinning during the 60 s keeps it too
        t.mark(3, 0)
        assertTrue(t.sweep(90_000, { it == 3L }, { true }).isEmpty())
    }

    @Test fun clipDeletedByHandIsDropped() {
        val t = ThothClipRules.Tracker()
        t.mark(5, 0)
        assertTrue(t.sweep(10, { false }, { false }).isEmpty())       // gone already: nothing to wipe, nothing tracked
        assertEquals(0, t.size())
    }

    @Test fun trackerSurvivesRestartAsIdsOnly() {
        val t = ThothClipRules.Tracker()
        t.mark(11, 100); t.mark(12, 200)
        val saved = t.encode()
        assertEquals("11:60100,12:60200", saved)                       // ids and times, never clip text
        val t2 = ThothClipRules.Tracker(); t2.load(saved)
        assertEquals(listOf(11L), t2.sweep(60_100, { false }, { true }))
        t2.load("garbage,,1:x,:5")
        assertEquals(0, t2.size())
    }
}
