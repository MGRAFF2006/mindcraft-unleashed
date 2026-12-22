package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.CoreTools
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.FindToolsTool

class EnchantToolTest {
    private val costs = intArrayOf(5, 14, 30)
    private val clues = intArrayOf(0, 7, 9)

    @Test
    fun tasksCanDiscoverTheActionByStationName() {
        ToolRegistry.registerDefaults()
        val core = CoreTools.frozenCoreTools(scriptAvailable = false, includeCaptureView = false)
        val results = FindToolsTool.search(ToolRegistry.all(), core, query = "enchanting_table")
        assertTrue(results.contains("enchant(item: string, [tier: integer])"), results)
        assertTrue(ToolRegistry.get("enchant")?.isAction == true)
    }

    @Test
    fun defaultsToCheapestEvenWhenAllRowsAreAffordable() {
        assertEquals(1, EnchantTool.chooseTier(costs, clues, level = 30, lapis = 3, requested = null))
    }

    @Test
    fun skipsUnavailableRowsAndWaitsForServerClues() {
        assertNull(EnchantTool.chooseTier(costs, intArrayOf(-1, -1, -1), 30, 3, null))
        assertEquals(2, EnchantTool.chooseTier(costs, intArrayOf(-1, 7, 9), 14, 2, null))
        assertEquals(2, EnchantTool.chooseTier(intArrayOf(0, 14, 30), clues, 14, 2, null))
    }

    @Test
    fun respectsRequiredLevelAndLapisWithoutSilentlyBuyingAnotherTier() {
        assertNull(EnchantTool.chooseTier(costs, clues, level = 29, lapis = 3, requested = 3))
        assertNull(EnchantTool.chooseTier(costs, clues, level = 30, lapis = 2, requested = 3))
        assertNull(EnchantTool.chooseTier(costs, intArrayOf(0, 7, -1), 30, 3, 3))
        assertEquals(3, EnchantTool.chooseTier(costs, clues, level = 30, lapis = 3, requested = 3))
    }

    @Test
    fun insufficientResourcesLeaveAllOffersUnselected() {
        assertNull(EnchantTool.chooseTier(costs, clues, level = 4, lapis = 3, requested = null))
        assertNull(EnchantTool.chooseTier(costs, clues, level = 5, lapis = 0, requested = null))
        assertEquals(1, EnchantTool.chooseTier(costs, clues, level = 5, lapis = 1, requested = null))
    }
}
