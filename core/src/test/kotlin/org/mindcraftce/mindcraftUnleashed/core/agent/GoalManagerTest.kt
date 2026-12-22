package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GoalManagerTest {

    @Test
    fun activeGoalPicksHighestPriority() {
        val gm = GoalManager()
        gm.addGoal("low", priority = 1)
        val high = gm.addGoal("high", priority = 5)
        assertEquals(high.id, gm.getActiveGoal()?.id)
    }

    @Test
    fun testCompletingGoalCompletesActiveSubGoals() {
        val gm = GoalManager()
        val goal = gm.addGoal("build a base")
        val sub1 = gm.addSubGoal(goal.id, "gather wood")!!
        val sub2 = gm.addSubGoal(goal.id, "gather stone")!!
        sub2.status = GoalStatus.FAILED

        assertTrue(gm.completeGoal(goal.id))
        assertEquals(GoalStatus.COMPLETED, gm.getGoal(sub1.id)?.status)
        assertEquals(GoalStatus.FAILED, gm.getGoal(sub2.id)?.status)
    }

    @Test
    fun testGetGoalFindsSubGoals() {
        val gm = GoalManager()
        val goal = gm.addGoal("explore")
        val sub = gm.addSubGoal(goal.id, "find a village")!!
        assertEquals("find a village", gm.getGoal(sub.id)?.description)
    }

    @Test
    fun pausedGoalsAreNeverActive() {
        val gm = GoalManager()
        gm.addGoal("farm wheat").status = GoalStatus.PAUSED
        assertNull(gm.getActiveGoal())
    }

    @Test
    fun progressLogIsCappedAt20Entries() {
        val gm = GoalManager()
        val goal = gm.addGoal("dig down")
        repeat(25) { gm.updateProgress(goal.id, "note $it") }
        val log = gm.getGoal(goal.id)!!.progressLog
        assertEquals(20, log.size)
        assertEquals("note 5", log.first())
        assertEquals("note 24", log.last())
    }

    @Test
    fun completeCurrentGoalIsNoOpWithoutActiveGoal() {
        val gm = GoalManager()
        assertFalse(gm.completeCurrentGoal())
        val goal = gm.addGoal("hunt")
        assertTrue(gm.completeCurrentGoal())
        assertEquals(GoalStatus.COMPLETED, gm.getGoal(goal.id)?.status)
    }

    @Test
    fun loadFromReplacesState() {
        val gm = GoalManager()
        gm.addGoal("stale")
        gm.loadFrom(listOf(
            Goal(description = "minor", priority = 1),
            Goal(description = "major", priority = 9)
        ))
        assertEquals(listOf("major", "minor"), gm.getAllGoals().map { it.description })
    }

    @Test
    fun toTextFormatsActive() {
        val gm = GoalManager()
        val goal = gm.addGoal("build shelter", priority = 2)
        val sub = gm.addSubGoal(goal.id, "collect wood")!!
        gm.completeGoal(sub.id)
        gm.updateProgress(goal.id, "walls up")
        val paused = gm.addGoal("tame wolves").apply { status = GoalStatus.PAUSED }

        val text = gm.toText()
        assertTrue("[${goal.id}] (priority 2) build shelter" in text)
        assertTrue("[x] collect wood" in text)
        assertTrue("Progress: walls up" in text)
        assertTrue("Paused goals:" in text)
        assertTrue("[${paused.id}] tame wolves" in text)
    }

    @Test
    fun emptyManagerRendersToEmptyText() {
        assertEquals("", GoalManager().toText())
    }

    @Test
    fun parsesItemGoalsWithCount() {
        assertEquals(
            GoalTarget.InventoryItem("minecraft:iron_ingot", 3),
            GoalManager.parseTarget("obtain 3 iron_ingot")
        )
        assertEquals(
            GoalTarget.InventoryItem("minecraft:furnace", 1),
            GoalManager.parseTarget("craft a furnace")
        )
        assertEquals(
            GoalTarget.InventoryItem("minecraft:oak_log", 1),
            GoalManager.parseTarget("get wood")
        )
    }

    @Test
    fun testParsesXyz() {
        assertEquals(GoalTarget.LocationReached(10, 64, -20), GoalManager.parseTarget("go to 10, 64, -20"))
        assertEquals(GoalTarget.LocationReached(null, 12, null), GoalManager.parseTarget("dig to y=12"))
    }

    @Test
    fun oversizedCoordinatesAndItemCountsDoNotMatchAutomaticGoals() {
        assertNull(GoalManager.parseTarget("go to 2147483648, 64, -20"))
        assertNull(GoalManager.parseTarget("go to 10, -2147483649, -20"))
        assertNull(GoalManager.parseTarget("go to 10, 64, 2147483648"))
        assertNull(GoalManager.parseTarget("dig to y=-2147483649"))
        assertNull(GoalManager.parseTarget("obtain 99999999999999999 iron_ingot"))
    }

    @Test
    fun compoundAndOpenEndedGoalsReturnNull() {
        assertNull(GoalManager.parseTarget("mine 10 iron_ore and build a house"))
        assertNull(GoalManager.parseTarget("explore the nether"))
        assertNull(GoalManager.parseTarget("defend the base from zombies"))
        assertNull(GoalManager.parseTarget("build a shelter"))
    }

    @Test
    fun clearRemovesGoals() {
        val gm = GoalManager()
        gm.addGoal("collect 5 oak_log").also { gm.updateProgress(it.id, "got 2") }
        gm.clear()
        assertNull(gm.getActiveGoal())
        assertTrue(gm.getAllGoals().isEmpty())
        assertEquals(0L, gm.lastProgressAtMs)
    }
}
