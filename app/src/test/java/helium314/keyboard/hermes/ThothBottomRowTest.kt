// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Layout tweak 11-29: the bottom row is `?123 , SPACE . MIC Enter` (no emoji key). Space is the widest key, Enter stays
 * small, the mic is 1.5x a letter key. Reads the real layout JSON so the numbers cannot drift from the constants.
 */
class ThothBottomRowTest {
    private val json = File("src/main/assets/layouts/functional/functional_keys.json").readText()
    private val bottom = json.substringAfter("\"label\": \"symbol_alpha\"")

    private fun widthOn(line: String): Double? = Regex("\"width\":\\s*([0-9.]+)").find(line)?.groupValues?.get(1)?.toDouble()
    private fun lineWith(s: String) = bottom.lines().first { it.contains(s) }

    @Test fun orderIsSymbolsCommaSpacePeriodMicEnter() {
        val comma = bottom.indexOf("\"label\": \"comma\"")
        val space = bottom.indexOf("\"label\": \"space\"")
        val period = bottom.indexOf("\"label\": \"period\"")
        val mic = bottom.indexOf("!code/-10065")
        val action = bottom.indexOf("\"label\": \"action\"")
        assertTrue(comma in 0 until space && space < period && period < mic && mic < action, "$comma $space $period $mic $action")
        assertEquals(-10065, helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode.HERMES_MIC)
    }

    @Test fun noEmojiKeyInTheBottomRow() {
        assertFalse(json.contains("\"label\": \"emoji\""), "emoji key must be gone from the bottom row")
        assertFalse(json.contains("emojiKeyEnabled"))
    }

    @Test fun micIsOnePointFiveLetterKeys() {
        val mic = widthOn(lineWith("-10065"))!!
        assertEquals(ThothLayout.BOTTOM_MIC_WIDTH, mic, 1e-9)
        assertEquals(1.5, mic / ThothLayout.LETTER_KEY_WIDTH, 1e-9)
    }

    @Test fun enterStaysSmallAndSmallerThanTheMic() {
        val enter = widthOn(lineWith("\"label\": \"action\""))!!
        assertEquals(ThothLayout.BOTTOM_ENTER_WIDTH, enter, 1e-9)
        assertTrue(enter <= 1.5 * ThothLayout.LETTER_KEY_WIDTH, "Enter at most 1.5 letter keys")
        assertTrue(enter < widthOn(lineWith("-10065"))!!)
    }

    @Test fun spaceBarIsByFarTheWidestKey() {
        val fixed = listOf(
            widthOn(bottom.lines().first())!!,
            widthOn(lineWith("\"label\": \"comma\""))!!, widthOn(lineWith("\"label\": \"period\""))!!,
            widthOn(lineWith("-10065"))!!, widthOn(lineWith("\"label\": \"action\""))!!,
        )
        val space = 1.0 - fixed.sum()
        assertEquals(ThothLayout.spaceWidth(), space, 1e-9)
        assertTrue(space > 0.3, "space $space")
        assertTrue(space > fixed.max() * 2, "space $space vs widest other ${fixed.max()}")
        // and it grew compared with the old row (space was 0.31 with the emoji key)
        assertTrue(space > 0.31)
    }

    @Test fun constantsMatchTheJson() {
        assertEquals(ThothLayout.BOTTOM_COMMA_WIDTH, widthOn(lineWith("\"label\": \"comma\""))!!, 1e-9)
        assertEquals(ThothLayout.BOTTOM_PERIOD_WIDTH, widthOn(lineWith("\"label\": \"period\""))!!, 1e-9)
    }
}
