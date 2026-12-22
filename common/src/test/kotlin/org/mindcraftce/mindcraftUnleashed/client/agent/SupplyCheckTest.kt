package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ObtainTool
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call

class SupplyCheckTest {
    private val request = "Obtain full enchanted diamond equipment in survival."
    private val inputs = mapOf("iron_pickaxe" to 1, "stick" to 3, "coal" to 2)
    private val ready = SurvivalRoute.State(inputs, 68, prepareLight = true)

    @Test fun packsOneBatchAndRechecksBeforeDescent() {
        val route = requireNotNull(SurvivalRoute.parse(request))
        val torches = Call("craft", mapOf("item" to "torch", "count" to 4))
        assertEquals(torches, route.next(ready))
        val packed = ready.copy(inventory = inputs + ("torch" to 4))
        assertEquals("goToYLevel", (route.next(packed) as Call).name)
        assertEquals("mine", (route.next(ready.copy(y = -58)) as Call).name)
    }

    @Test fun respectsLightSettingsAndSupplyReserves() {
        for (s in listOf(ready.copy(prepareLight = false), ready.copy(inventory = inputs + ("stick" to 2)),
            ready.copy(inventory = inputs + ("coal" to 1)), ready.copy(inventory = inputs + ("torch" to 2)))) {
            assertEquals("goToYLevel", (requireNotNull(SurvivalRoute.parse(request)).next(s) as Call).name)
        }
    }

    @Test fun guardLavaAndObsidianRoutesWithoutBlockingWaterOrUnrelatedBlocks() {
        for (name in listOf("lava", ":lava", "minecraft:lava", "obsidian", "minecraft:obsidian")) {
            assertTrue(ObtainTool.lavaDestination(Identifier.parse(name)))
        }
        for (name in listOf("water", "mod:lava", "mod:obsidian", "crying_obsidian", "chest")) {
            assertFalse(ObtainTool.lavaDestination(Identifier.parse(name)))
        }
        val shelter = requireNotNull(ObtainTool.lavaTripBlocker(10, 5.29f, 61, canEat = false, full = true))
        assertTrue("open ground" in shelter && "fish" in shelter)
    }

    @Test fun prioritizesRecoveryWhenTableWouldStartAnotherLavaTrip() {
        val cave = requireNotNull(ObtainTool.lavaTripBlocker(6, 11f, -53, false, true))
        assertTrue("drop(junk=true" in cave && "goToYLevel" in cave && "eat" in cave)
        val shore = requireNotNull(ObtainTool.lavaTripBlocker(4, 17f, 62, false, false))
        assertTrue("livestock" in shore && "goToYLevel" !in shore && "drop" !in shore)
        assertTrue("Eat available" in ObtainTool.lavaTripBlocker(6, 11f, -53, true, true)!!)
        assertTrue("regenerate" in ObtainTool.lavaTripBlocker(18, 12f, -53, false, true)!!)
        assertNull(ObtainTool.lavaTripBlocker(8, 14f, -53, false, true))
    }
}
