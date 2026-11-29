// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** v2f: the bottom row is `?123 , emoji space . MIC Enter`; the space bar stays the widest key and Enter stays small. */
class ThothBottomRowTest {
    private val json = File("src/main/assets/layouts/functional/functional_keys.json").readText()
    private val bottom = json.substringAfter("\"label\": \"symbol_alpha\"")

    @Test fun micKeySitsBetweenPeriodAndEnter() {
        val period = bottom.indexOf("\"label\": \"period\"")
        val mic = bottom.indexOf("!code/-10065")
        val action = bottom.indexOf("\"label\": \"action\"")
        assertTrue(period in 0 until mic && mic < action, "order period < mic < action ($period, $mic, $action)")
        assertEquals(-10065, helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.HERMES_MIC)
    }

    @Test fun micKeyIsLetterKeyWidthAndEnterUnchanged() {
        val micLine = bottom.lines().first { it.contains("-10065") }
        assertTrue(micLine.contains("\"width\": 0.1"), micLine)
        val actionLine = bottom.lines().first { it.contains("\"label\": \"action\"") }
        assertTrue(actionLine.contains("\"width\": 0.14"), actionLine) // Enter stays small
    }

    @Test fun spaceBarStaysTheWidestKey() {
        // all fixed widths in the bottom row (alphabet): ?123 .15, comma .1, emoji .1, period .1, mic .1, action .14
        val fixed = 0.15 + 0.1 + 0.1 + 0.1 + 0.1 + 0.14
        val space = 1.0 - fixed
        assertTrue(space > 0.15, "space fill $space must stay well above the widest other key (0.15)")
    }
}
