package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.TravelKit.Stack
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.BuildTool
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.PlannerGoalTool
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective

class ExpeditionPrepTest {
    @Test fun allProjectTransitionsUseThePlannerBoundary() {
        for (tool in listOf("pauseGoal", "resumeGoal", "setGoal", "goalComplete")) {
            val registered = org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry.get(tool)
            assertTrue(registered is PlannerGoalTool, tool)
        }
    }

    @Test fun delayedOpenOnlyClosesTheMatchingEmptyScreen() {
        assertTrue(TripMenu.matches(8, 8, true, true))
        assertFalse(TripMenu.matches(8, 9, true, true))
        assertFalse(TripMenu.matches(8, 8, false, true))
        assertFalse(TripMenu.matches(8, 8, true, false))
    }

    @Test fun guardOnlyLongDescentsAndAllowRecoveryTrips() {
        assertNull(ExpeditionPrep.descentBlocker(-50, 2, 4f, null))
        assertNull(ExpeditionPrep.descentBlocker(5, 6, 8f, null))
        assertNotNull(ExpeditionPrep.descentBlocker(60, 6, 20f, 200))
        assertNotNull(ExpeditionPrep.descentBlocker(60, 20, 6f, 200))
        assertNotNull(ExpeditionPrep.descentBlocker(60, 20, 20f, null))
        assertNotNull(ExpeditionPrep.descentBlocker(60, 20, 20f, 3))
        assertNull(ExpeditionPrep.descentBlocker(60, 18, 19f, 150))
    }

    @Test fun packAReadySpareAndKeepSelectedSlotWhenThePrimaryIsWorn() {
        val bag = listOf(Stack(2, "shield"), Stack(11, "iron_pickaxe", remaining = 20),
            Stack(12, "stone_pickaxe", remaining = 80), Stack(13, "iron_pickaxe", remaining = 2))
        val swaps = TravelKit.plan(bag, 8)
        assertEquals(setOf(11, 12), swaps.map { it.source }.toSet())
        assertTrue(swaps.all { it.hotbar != 8 && it.hotbar != 2 })
    }

    @Test fun onlyConstructionGetsTheGeneratedShapeShortcut() {
        val job = TaskDirective("Finish the 5x5 floor")
        val tools = CoreTools.survivalTools(emptySet(), job, paused = false)
        assertEquals(setOf("build"), tools)
        assertTrue(CoreTools.survivalTools(emptySet(), job, paused = true).isEmpty())
        assertTrue(CoreTools.survivalTools(emptySet(), TaskDirective("Obtain a diamond"), false).isEmpty())
        val previous = ToolRegistry.get("build")
        try {
            ToolRegistry.register(BuildTool)
            val shape = CoreTools.schemas(tools).single().function
            assertEquals("build", shape.name)
            assertFalse("file" in shape.parameters.toString())
            assertTrue("floor" in shape.parameters.toString())
        } finally {
            ToolRegistry.unregister("build")
            if (previous != null) ToolRegistry.register(previous)
        }
    }
}
