// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.hermes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Build D: the real on-device storage (SharedPreferences "hermes_ai") for custom modes and pins. */
@RunWith(RobolectricTestRunner::class)
class CustomModesStorageTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun reset() = ctx.getSharedPreferences("hermes_ai", Context.MODE_PRIVATE).edit().clear().commit()

    @Test fun freshInstallHasSeedsAndDefaultPins() {
        reset()
        assertEquals(CustomModes.SEEDS, HermesSettings.customModes(ctx))
        assertEquals(HermesPins.DEFAULT.map { it.name }, HermesSettings.pinnedRefs(ctx).map { it.key })
    }

    @Test fun editsSurviveReload() {
        reset()
        var l = HermesSettings.customModes(ctx)
        l = CustomModes.add(l, "Haiku", "Rewrite as a haiku")
        l = CustomModes.move(l, "seed-telegram", -1)
        l = CustomModes.delete(l, "seed-supplier")
        HermesSettings.setCustomModes(ctx, l)
        assertEquals(l, HermesSettings.customModes(ctx))
        assertEquals(listOf("MON FRAGRANCE ad tone", "Short Telegram reply", "Haiku"), HermesSettings.customModes(ctx).map { it.name })
    }

    @Test fun deletingEverythingDoesNotReseed() {
        reset()
        HermesSettings.setCustomModes(ctx, emptyList())
        assertEquals(emptyList(), HermesSettings.customModes(ctx))
    }

    @Test fun pinnedCustomModesPersistAndDeletedOnesFallBack() {
        reset()
        val seeds = HermesSettings.customModes(ctx)
        HermesSettings.setPinnedRefs(ctx, HermesPins.parseRefs("c:seed-mon,FIX,c:seed-telegram", seeds))
        assertEquals(listOf("c:seed-mon", "FIX", "c:seed-telegram"), HermesSettings.pinnedRefs(ctx).map { it.key })
        HermesSettings.setCustomModes(ctx, CustomModes.delete(seeds, "seed-mon"))
        val after = HermesSettings.pinnedRefs(ctx).map { it.key }
        assertEquals(3, after.size); assertFalse("c:seed-mon" in after)
    }

    @Test fun storedValuesAreCappedOnWrite() {
        reset()
        HermesSettings.setCustomModes(ctx, listOf(CustomMode("a", "n".repeat(99), "i".repeat(3000))))
        val m = HermesSettings.customModes(ctx).single()
        assertEquals(CustomModes.MAX_NAME, m.name.length)
        assertEquals(CustomModes.MAX_INSTRUCTION, m.instruction.length)
    }

    @Test fun oldBuiltinOnlyPinsStillLoad() {
        reset()
        ctx.getSharedPreferences("hermes_ai", Context.MODE_PRIVATE).edit().putString("pinned_modes", "POLITE,TRANSLATE,REPLY").commit()
        assertEquals(listOf("POLITE", "TRANSLATE", "REPLY"), HermesSettings.pinnedRefs(ctx).map { it.key })
        assertEquals(HermesPins.parse("POLITE,TRANSLATE,REPLY"), HermesSettings.pinned(ctx))
    }
}
