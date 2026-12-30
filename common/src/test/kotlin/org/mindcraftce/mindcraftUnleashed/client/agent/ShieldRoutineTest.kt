package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.blockBeforeRetreat
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats.Seen
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective

class ShieldRoutineTest {
    @Test fun reservePickMaterialsAndRespectBothGoalAndDirective() {
        val goal = "Get fully enchanted diamond gear"
        val task = TaskDirective("Assemble enchanted diamond equipment", goal)
        assertTrue(ShieldRoutine.spare(goal, task, 4, 8))
        assertTrue(ShieldRoutine.spare(goal, task, 1, 8, readyPick = true))
        assertFalse(ShieldRoutine.spare(goal, task, 0, 8, readyPick = true))
        assertFalse(ShieldRoutine.spare(goal, task, 3, 8))
        assertFalse(ShieldRoutine.spare(goal, task, 4, 7))
        assertFalse(ShieldRoutine.spare("Get 24 iron", task, 24, 8))
        assertFalse(ShieldRoutine.spare(goal, task.copy(objective = "Gather 8 planks"), 4, 8))
        assertFalse(ShieldRoutine.spare(goal, task.copy(directive = "Save iron for a bucket"), 4, 8))
        assertTrue(ShieldRoutine.spare("Get 3 diamonds", TaskDirective("Obtain 3 diamond", "Get 3 diamonds"), 4, 8))
    }

    @Test fun rejectUnexpectedRecipeEvenIfItWouldProduceAShield() {
        val wood = "oak_planks"
        val grid = listOf(wood, "iron_ingot", wood, wood, "spruce_planks", wood, null, wood, null)
        assertTrue(ShieldRoutine.shieldGrid(grid))
        assertFalse(ShieldRoutine.shieldGrid(grid.toMutableList().apply { set(1, "diamond") }))
        assertFalse(ShieldRoutine.shieldGrid(grid.toMutableList().apply { set(6, wood) }))
        assertFalse(ShieldRoutine.shieldGrid(grid.toMutableList().apply { set(7, null) }))
    }

    @Test fun onlyASingleDistantArcherCanDelayEscape() {
        val archer = Seen("skeleton", 8.0)
        for (type in listOf("skeleton", "stray", "bogged", "pillager"))
            assertTrue(blockBeforeRetreat(listOf(archer.copy(type = type)), 20f))
        assertFalse(blockBeforeRetreat(listOf(archer, Seen("creeper", 4.0, fusing = true)), 20f))
        assertFalse(blockBeforeRetreat(listOf(archer.copy(distance = 4.0)), 20f))
        assertFalse(blockBeforeRetreat(listOf(archer.copy(type = "witch")), 20f))
        assertFalse(blockBeforeRetreat(listOf(archer), 6f))
    }

    @Test fun losingTheShieldReleasesUseBeforeAnotherTickAndCleanupIsIdempotent() {
        val routine = ShieldRoutine()
        val inputs = mutableListOf<Boolean>()
        var blocking = true
        routine.hold({ inputs += it }, { blocking })
        routine.tick()
        assertEquals(listOf(true), inputs)
        blocking = false
        routine.tick()
        assertEquals(listOf(true, false), inputs)
        routine.release()
        routine.hold({ inputs += it }, { false })
        routine.release()
        assertEquals(listOf(true, false), inputs)
    }
}
