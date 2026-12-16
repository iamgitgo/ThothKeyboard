// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThothCommandTest {
    // ---------------- tile map ----------------

    @Test fun everyDefaultItemResolvesToACatalogItemWithARealAction() {
        for (t in ThothCommand.DEFAULTS) for (id in t.items) {
            val item = assertNotNull(ThothCommand.item(id), "tile ${t.letter} item $id missing in catalog")
            assertNotNull(item.act)
        }
        // every Act has at least one catalog item (nothing implemented but unreachable)
        assertEquals(Act.entries.toSet(), ThothCommand.CATALOG.map { it.act }.toSet())
    }

    @Test fun catalogIdsAreUniqueAndHaveHints() {
        assertEquals(ThothCommand.CATALOG.size, ThothCommand.CATALOG.map { it.id }.toSet().size)
        assertTrue(ThothCommand.CATALOG.all { it.hint.isNotBlank() && it.label.isNotBlank() })
    }

    @Test fun noDuplicateLettersAndLettersAreRealQwertyKeys() {
        val letters = ThothCommand.DEFAULTS.map { it.letter }
        assertEquals(letters.size, letters.toSet().size)
        assertTrue(letters.all { it in ThothCommand.LETTERS })
        assertEquals(26, ThothCommand.LETTERS.size)
    }

    @Test fun spareLettersAreEmptyByDefaultAndAllOthersHaveAMenu() {
        for (c in ThothCommand.SPARE) assertTrue(ThothCommand.itemsFor("", c).isEmpty(), "spare $c must be empty")
        for (t in ThothCommand.DEFAULTS) assertTrue(ThothCommand.itemsFor("", t.letter).isNotEmpty())
        assertEquals(ThothCommand.LETTERS.toSet(), (ThothCommand.DEFAULTS.map { it.letter } + ThothCommand.SPARE.toList()).toSet())
    }

    @Test fun letterIsFirstLetterOfTheFeatureOrTheTileName() {
        // the tile name starts with its letter, except the documented ones (OCR=Photo to text, Hinglsh typo-safe H)
        for (t in ThothCommand.DEFAULTS) assertEquals(t.letter, t.label.first().uppercaseChar(), "tile ${t.letter} label ${t.label}")
    }

    @Test fun menusHaveAtMostSixItemsAndFirstItemIsTheMostUsed() {
        assertTrue(ThothCommand.DEFAULTS.all { it.items.size <= ThothCommand.MAX_ITEMS })
        assertEquals("summarize", ThothCommand.idsFor("", 'S').first())
        assertEquals("date", ThothCommand.idsFor("", 'D').first())
        assertEquals("undo", ThothCommand.idsFor("", 'U').first())
        assertEquals(listOf("kill"), ThothCommand.idsFor("", 'K'))
    }

    @Test fun sideEffectItemsAreMarkedConfirm() {
        for (id in listOf("to_hermes", "loops", "send_mac", "yoga", "nest", "remind", "note_project", "project_note"))
            assertTrue(ThothCommand.item(id)!!.confirm, id)
        assertFalse(ThothCommand.item("date")!!.confirm)
    }

    @Test fun gridPutsTilesInQwertyPositions() {
        val g = ThothCommand.grid(HoldBox(0f, 1000f, 1000f, 1300f), 30f)
        assertEquals(26, g.size)
        assertTrue(g.getValue('Q').l < g.getValue('W').l)
        assertTrue(g.getValue('Q').t == g.getValue('P').t)
        assertTrue(g.getValue('A').t > g.getValue('Q').t)
        assertTrue(g.getValue('Z').t > g.getValue('A').t)
        assertEquals(g.getValue('Q').l + 50f, g.getValue('A').l) // row 2 inset half a tile (tile = 100)
        assertEquals(g.getValue('Q').l + 150f, g.getValue('Z').l) // row 3 inset one and a half
        assertTrue(g.values.all { it.b <= 1270f }) // bottom band kept free
    }

    // ---------------- gating ----------------

    @Test fun gatingPasswordBankingAndSwitch() {
        assertEquals(ThothHold.Gate.OPEN, ThothCommand.gate(true, false))
        assertEquals(ThothHold.Gate.BLOCKED_FIELD, ThothCommand.gate(true, true)) // password / banking / payment
        assertEquals(ThothHold.Gate.SWITCH_OFF, ThothCommand.gate(false, false))
        assertEquals(ThothHold.Gate.SWITCH_OFF, ThothCommand.gate(false, true))
    }

    @Test fun killSwitchGreysNetworkItemsAndTiles() {
        val ask = ThothCommand.item("ask")!!; val date = ThothCommand.item("date")!!; val kill = ThothCommand.item("kill")!!
        assertFalse(ThothCommand.itemUsable(ask, offline = true))
        assertTrue(ThothCommand.itemUsable(ask, offline = false))
        assertTrue(ThothCommand.itemUsable(date, offline = true))
        assertTrue(ThothCommand.itemUsable(kill, offline = true)) // the switch itself must stay reachable
        assertFalse(ThothCommand.tileUsable(ThothCommand.itemsFor("", 'A'), true))
        assertTrue(ThothCommand.tileUsable(ThothCommand.itemsFor("", 'U'), true)) // local tile
        assertTrue(ThothCommand.tileUsable(ThothCommand.itemsFor("", 'S'), true))  // Snippets + Selection are local
        assertTrue(ThothCommand.OFFLINE_NOTE.contains("Offline mode is on"))
    }

    @Test fun stateShowsInLabels() {
        val kill = ThothCommand.item("kill")!!
        assertEquals("Offline mode: OFF", ThothCommand.labelFor(kill, CmdState(offline = false)))
        assertEquals("Offline mode: ON", ThothCommand.labelFor(kill, CmdState(offline = true)))
        assertEquals("Kill ON", ThothCommand.tileLabelWithState("", 'K', CmdState(offline = true)))
        assertEquals("Kill", ThothCommand.tileLabelWithState("", 'K', CmdState(offline = false)))
        assertEquals("Spanish chat mode: ON", ThothCommand.labelFor(ThothCommand.item("spanish")!!, CmdState(spanish = true)))
    }

    // ---------------- config: reassign, hide, add on a spare letter, reset ----------------

    @Test fun reassignOneItem() {
        val raw = ThothCommand.replaceItem("", 'D', 1, "undo")
        assertEquals(listOf("date", "undo", "datetime", "daily", "go_diary_mauj"), ThothCommand.idsFor(raw, 'D'))
        assertTrue(ThothCommand.isChanged(raw, 'D'))
        assertEquals(ThothCommand.idsFor("", 'S'), ThothCommand.idsFor(raw, 'S'))
    }

    @Test fun hideAnItemAndHideATile() {
        val raw = ThothCommand.removeItem("", 'S', "spanish")
        assertEquals(listOf("summarize", "snippets", "selection"), ThothCommand.idsFor(raw, 'S'))
        val hidden = ThothCommand.hideTile(raw, 'K')
        assertTrue(ThothCommand.itemsFor(hidden, 'K').isEmpty())
        assertFalse(ThothCommand.isActive(hidden, 'K'))
        assertEquals("", ThothCommand.tileLabel(hidden, 'K'))
    }

    @Test fun addAnItemToASpareLetter() {
        val raw = ThothCommand.addItem("", 'Q', "summarize")
        assertEquals(listOf("summarize"), ThothCommand.idsFor(raw, 'Q'))
        assertTrue(ThothCommand.isActive(raw, 'Q'))
        assertEquals("Summarize", ThothCommand.tileLabel(raw, 'Q')) // spare tile named after its first item
    }

    @Test fun addIsCappedAndNeverDuplicates() {
        var raw = ""
        for (id in listOf("ask", "fix", "date", "time", "undo", "redo", "calc", "explain", "zh")) raw = ThothCommand.addItem(raw, 'Q', id)
        assertEquals(ThothCommand.MAX_ITEMS, ThothCommand.idsFor(raw, 'Q').size)
        assertEquals(raw, ThothCommand.addItem(raw, 'Q', "ask"))
    }

    @Test fun resetGivesTheDefaultMapBack() {
        var raw = ThothCommand.hideTile("", 'S')
        raw = ThothCommand.addItem(raw, 'Q', "ask")
        raw = ThothCommand.replaceItem(raw, 'D', 0, "redo")
        assertTrue(raw.isNotEmpty())
        assertEquals("", ThothCommand.reset())
        for (t in ThothCommand.DEFAULTS) assertEquals(t.items, ThothCommand.idsFor(ThothCommand.reset(), t.letter))
        for (c in ThothCommand.SPARE) assertTrue(ThothCommand.itemsFor(ThothCommand.reset(), c).isEmpty())
    }

    @Test fun settingATileBackToItsDefaultDropsTheOverride() {
        val raw = ThothCommand.removeItem("", 'U', "redo")
        assertEquals("U=undo", raw)
        assertEquals("", ThothCommand.setTile(raw, 'U', ThothCommand.defaultFor('U')!!.items))
    }

    @Test fun configRoundTripAndGarbageIsIgnored() {
        val raw = "S=summarize,snippets;K=;B=ask;Z=nonsense;9=ask;U"
        val p = ThothCommand.parse(raw)
        assertEquals(listOf("summarize", "snippets"), p['S'])
        assertEquals(emptyList(), p['K'])
        assertEquals(listOf("ask"), p['B'])
        assertEquals(emptyList(), p['Z']) // unknown ids dropped
        assertNull(p['9'])
        assertEquals(p, ThothCommand.parse(ThothCommand.serialize(p)))
        assertEquals(emptyMap(), ThothCommand.parse(null))
        assertEquals(emptyMap(), ThothCommand.parse("  "))
    }

    // ---------------- placement ----------------

    private val screen = 1000f
    private val tileW = 100f
    private fun tile(col: Int, row: Int) = HoldBox(col * tileW, 1000f + row * 80f, (col + 1) * tileW, 1080f + row * 80f)
    private fun place(t: HoldBox, n: Int, top: Float = 0f) = ThothCommand.placeMenu(t, n, 300f, 60f, 8f, screen, top, 8f)

    @Test fun menuSitsAboveTheTileWithTheFirstItemNextToIt() {
        val t = tile(2, 1)
        val p = place(t, 3)
        assertTrue(p.up)
        assertTrue(p.box.b <= t.t, "menu must not cover the tile (the finger)")
        assertEquals(t.t, p.items[0].b) // first item reaches down to the tile
        assertTrue(p.items[0].b > p.items[1].b && p.items[1].b > p.items[2].b) // grows upward
        assertTrue(p.items[0].t > p.items[1].t)
    }

    @Test fun menuFlipsLeftAndRightTowardTheCentre() {
        val left = place(tile(0, 1), 2) // Q side: extends right
        assertTrue(left.toRight); assertEquals(8f, left.box.l)
        val right = place(tile(9, 1), 2) // P side: extends left
        assertFalse(right.toRight); assertEquals(screen - 8f, right.box.r)
        val mid = place(tile(4, 1), 2) // near the middle: centred on the tile
        assertEquals((tile(4, 1).l + tile(4, 1).r) / 2, (mid.box.l + mid.box.r) / 2)
        assertTrue(left.box.l >= 8f && right.box.r <= screen - 8f && mid.box.l >= 8f && mid.box.r <= screen - 8f)
    }

    @Test fun menuFlipsBelowWhenThereIsNoRoomAbove() {
        val t = HoldBox(300f, 40f, 400f, 120f) // near the top of the screen
        val p = place(t, 4)
        assertFalse(p.up)
        assertTrue(p.box.t >= t.b)
        assertEquals(t.b, p.items[0].t) // first item reaches the tile from below
        assertTrue(p.items[0].t < p.items[1].t)
    }

    // ---------------- gesture state machine ----------------

    private val tiles: Map<Char, HoldBox> = mapOf('S' to tile(1, 1), 'D' to tile(3, 1), 'K' to tile(5, 1), 'U' to tile(7, 1))
    private val dim = listOf(tile(8, 1)) // a spare tile
    private fun machine(): CommandMachine {
        val sizes = mapOf('S' to 4, 'D' to 4, 'K' to 1, 'U' to 2)
        return CommandMachine(tiles, dim, { c -> ThothCommand.placeMenu(tiles.getValue(c), sizes.getValue(c), 300f, 60f, 8f, screen, 0f, 8f).items }, 10f, 12f, 10f)
    }
    private fun centre(b: HoldBox) = (b.l + b.r) / 2 to (b.t + b.b) / 2
    private fun itemCentre(m: CommandMachine, i: Int) = centre(m.items[i])
    private val toolsX = 20f; private val toolsY = 900f

    @Test fun holdSlideToTileSlideToItemReleaseRunsIt() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        assertEquals(CommandMachine.Phase.HOLD, m.phase)
        val (sx, sy) = centre(tiles.getValue('S'))
        assertEquals(CommandMachine.Out.Changed, m.move(sx, sy))
        assertEquals('S', m.openTile)
        val (ix, iy) = itemCentre(m, 0)
        m.move(ix, iy)
        assertEquals(0, m.hoverItem)
        assertEquals(CommandMachine.Out.Run('S', 0), m.up(ix, iy))
        assertEquals(CommandMachine.Phase.CLOSED, m.phase)
    }

    @Test fun releaseOnASecondItem() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        m.move(centre(tiles.getValue('S')).first, centre(tiles.getValue('S')).second)
        val (ix, iy) = itemCentre(m, 1)
        assertEquals(CommandMachine.Out.Run('S', 1), m.up(ix, iy))
    }

    @Test fun singleItemMenuOpensAndRunsOnlyOnItemRelease() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        val (kx, ky) = centre(tiles.getValue('K'))
        assertEquals(CommandMachine.Out.Changed, m.move(kx, ky))
        assertEquals('K', m.openTile) // a plain tile still opens a menu
        assertEquals(1, m.items.size)
        assertEquals(CommandMachine.Out.Close, m.up(kx, ky)) // release on the tile itself cancels: nothing runs
        assertEquals(CommandMachine.Phase.CLOSED, m.phase)

        val m2 = machine()
        m2.openLayer(toolsX, toolsY)
        m2.move(kx, ky)
        val (ix, iy) = itemCentre(m2, 0)
        assertEquals(CommandMachine.Out.Run('K', 0), m2.up(ix, iy))
    }

    @Test fun releaseOnEmptySpaceAfterSlidingCancels() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        m.move(centre(tiles.getValue('D')).first, centre(tiles.getValue('D')).second)
        assertEquals(CommandMachine.Out.Close, m.up(950f, 1250f))
        assertEquals(CommandMachine.Phase.CLOSED, m.phase)
    }

    @Test fun slidingAwayWithoutATileAndReleasingCancels() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        m.move(toolsX + 200f, toolsY + 5f) // over nothing
        assertEquals(CommandMachine.Out.Close, m.up(toolsX + 200f, toolsY + 5f))
    }

    @Test fun releaseOnADimSpareTileCancels() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        val (x, y) = centre(dim[0])
        assertEquals(CommandMachine.Out.None, m.move(x, y))
        assertNull(m.openTile)
        assertEquals(CommandMachine.Out.Close, m.up(x, y))
    }

    @Test fun releaseWithoutAnySlideKeepsTheLayerOpenForTapMode() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        m.move(toolsX + 3f, toolsY + 2f) // wobble inside the slop
        assertEquals(CommandMachine.Out.Stay, m.up(toolsX + 3f, toolsY + 2f))
        assertEquals(CommandMachine.Phase.OPEN, m.phase)
    }

    @Test fun fallbackLiftThenTapTileThenTapItem() {
        val m = machine()
        m.openLayer(toolsX, toolsY); m.up(toolsX, toolsY)
        val (dx, dy) = centre(tiles.getValue('D'))
        m.down(dx, dy)
        assertEquals(CommandMachine.Out.Stay, m.up(dx, dy)) // tap on the tile: its menu opens and stays
        assertEquals('D', m.openTile)
        assertEquals(CommandMachine.Phase.OPEN, m.phase)
        val (ix, iy) = itemCentre(m, 2)
        m.down(ix, iy)
        assertEquals(CommandMachine.Out.Run('D', 2), m.up(ix, iy)) // tap on an item runs it
    }

    @Test fun tapAnOpenTileAgainClosesItsMenuOnly() {
        val m = machine()
        m.openLayer(toolsX, toolsY); m.up(toolsX, toolsY)
        val (dx, dy) = centre(tiles.getValue('D'))
        m.down(dx, dy); m.up(dx, dy)
        m.down(dx, dy)
        assertEquals(CommandMachine.Out.Changed, m.up(dx, dy))
        assertNull(m.openTile)
        assertEquals(CommandMachine.Phase.OPEN, m.phase)
    }

    @Test fun tapOutsideClosesTheLayer() {
        val m = machine()
        m.openLayer(toolsX, toolsY); m.up(toolsX, toolsY)
        m.down(500f, 300f) // way above the keys
        assertEquals(CommandMachine.Out.Close, m.up(500f, 300f))
        assertEquals(CommandMachine.Phase.CLOSED, m.phase)
    }

    @Test fun tapOnADimTileDoesNothing() {
        val m = machine()
        m.openLayer(toolsX, toolsY); m.up(toolsX, toolsY)
        val (x, y) = centre(dim[0])
        m.down(x, y)
        assertEquals(CommandMachine.Out.Stay, m.up(x, y))
        assertEquals(CommandMachine.Phase.OPEN, m.phase)
    }

    @Test fun pressSlideReleaseAlsoWorksInTapMode() {
        val m = machine()
        m.openLayer(toolsX, toolsY); m.up(toolsX, toolsY)
        val (ux, uy) = centre(tiles.getValue('U'))
        m.down(ux, uy)
        val (ix, iy) = itemCentre(m, 1)
        m.move(ix, iy)
        assertEquals(CommandMachine.Out.Run('U', 1), m.up(ix, iy))
    }

    @Test fun backAndSecondToolsTapClose() {
        val m = machine()
        m.openLayer(toolsX, toolsY); m.up(toolsX, toolsY)
        assertEquals(CommandMachine.Out.Close, m.close())
        assertEquals(CommandMachine.Phase.CLOSED, m.phase)
    }

    @Test fun cancelledTouchWhileHoldingClosesButAnOpenLayerStays() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        assertEquals(CommandMachine.Out.Close, m.cancelTouch())
        val m2 = machine()
        m2.openLayer(toolsX, toolsY); m2.up(toolsX, toolsY)
        m2.down(500f, 300f)
        assertEquals(CommandMachine.Out.None, m2.cancelTouch())
        assertEquals(CommandMachine.Phase.OPEN, m2.phase)
    }

    @Test fun movingBetweenTileAndMenuNeverClosesAndADiagonalDoesNotFlipTheMenu() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        val s = tiles.getValue('S')
        m.move(centre(s).first, centre(s).second)
        // drift over the very edge of the neighbouring tile D on the way to the menu: stays on S
        val d = tiles.getValue('D')
        m.move(d.l + 3f, centre(d).second)
        assertEquals('S', m.openTile)
        // a gap between tile and menu keeps the menu open, nothing hovered
        m.move(centre(s).first, s.t - 2f)
        assertEquals('S', m.openTile)
        // slightly outside the item sideways still counts (tolerance)
        val first = m.items[0]
        m.move(first.l - 6f, centre(first).second)
        assertEquals(0, m.hoverItem)
        // a clear move deep into another tile switches the menu
        m.move(centre(tiles.getValue('U')).first, centre(tiles.getValue('U')).second)
        assertEquals('U', m.openTile)
        assertEquals(2, m.items.size)
    }

    @Test fun anItemAlwaysBeatsATileUnderneathIt() {
        val m = machine()
        m.openLayer(toolsX, toolsY)
        val u = tiles.getValue('U')
        m.move(centre(u).first, centre(u).second)
        // menu of U extends over tiles above/left; item hit wins over any tile hit
        val (ix, iy) = itemCentre(m, 0)
        m.move(ix, iy)
        assertEquals('U', m.openTile)
        assertEquals(0, m.hoverItem)
    }

    // ---------------- hint dots: OFF by default ----------------

    @Test fun hintDotsAreOffByDefaultAndTheSettingRoundTrips() {
        val store = HashMap<String, Boolean>()
        assertFalse(ThothHold.dotsOn { store[it] })
        store[ThothHold.DOTS_PREF] = true
        assertTrue(ThothHold.dotsOn { store[it] })
        store[ThothHold.DOTS_PREF] = false
        assertFalse(ThothHold.dotsOn { store[it] })
        assertEquals("hold_dots", ThothHold.DOTS_PREF)
    }
}
