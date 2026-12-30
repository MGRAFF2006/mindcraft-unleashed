package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InventoryGoalsTest {
    private val diamond = "minecraft:diamond"
    private val sword = "minecraft:diamond_sword"
    private var bag = mapOf(diamond to 3, sword to 1)
    private var gear = EnchantedGear(emptyMap(), emptySet(), true)
    private val items = InventoryGoals({ it == diamond || it == sword }, { bag[it] ?: 0 })
    private val goals = GoalManager({ gear }, items)

    @Test fun onlyExplicitPossessionRequestsAreCounted() {
        assertEquals(GoalTarget.InventoryItem(sword, 1), items.target("Get a diamond sword."))
        assertEquals(GoalTarget.InventoryItem(diamond, 3), items.target("Obtain 3 diamonds"))
        assertEquals(GoalTarget.InventoryItem(sword, 1), items.target("Keep minecraft:diamond_sword"))
        for (text in listOf("Get ready", "Get a diamond sword then sleep", "Mine 5 diamonds", "Craft a diamond sword"))
            assertNull(items.target(text))
    }

    @Test fun losingGearUpdatesBothProofAndDisplayedCounts() {
        val goal = goals.addGoal("Obtain full enchanted diamond equipment in survival. Equip all nine pieces.")
        gear = gear.copy(carried = setOf(sword))
        val owned = setOf(sword, "minecraft:diamond_helmet", "other:diamond_axe", diamond)
        assertEquals("2/9 held · 1/9 enchanted & ready", goals.inventoryProgress(goal, owned))
        assertTrue(goals.beginDeathCheck())
        gear = gear.copy(carried = emptySet())
        goals.afterDeath(owned)
        assertEquals("0/9 held · 0/9 enchanted & ready", goals.inventoryProgress(goal, emptySet()))
        assertFalse(goals.completeCurrentGoal())
        assertEquals(GoalStatus.ACTIVE, goal.status)
        assertTrue("lost on death" in goal.progressLog.last())
    }

    @Test fun failedMilestoneBlocksParentUntilInventoryActuallyRecovers() {
        val parent = goals.addGoal("Prepare for the expedition")
        val item = goals.addSubGoal(parent.id, "Get a diamond sword")!!
        val location = goals.addSubGoal(parent.id, "Reach Y=10")!!
        assertTrue(goals.completeGoal(item.id))
        assertTrue(goals.completeGoal(location.id))
        goals.beginDeathCheck()
        assertFalse(goals.completeIfActive(parent.id, parent.id))
        bag = emptyMap()
        goals.afterDeath(setOf(sword))
        assertEquals(GoalStatus.COMPLETED, location.status)
        assertEquals(GoalStatus.FAILED, item.status)
        assertFalse(goals.completeCurrentGoal())
        assertFalse(goals.completeGoal(item.id))
        assertTrue(goals.checkAutomaticGoals { true }.isEmpty())
        goals.updateProgress(item.id, "Looking for replacement")
        bag = mapOf(sword to 1)
        assertEquals(listOf(item.description), goals.checkAutomaticGoals { true })
        assertEquals(GoalStatus.COMPLETED, item.status)
        assertTrue(goals.completeCurrentGoal())
    }

    @Test fun latestCompletedDeliveryCanFailAndRecoverWithoutRestarting() {
        val delivery = goals.addGoal("Obtain 3 diamonds")
        assertTrue(goals.completeCurrentGoal())
        goals.beginDeathCheck()
        bag = mapOf(diamond to 1)
        goals.afterDeath(setOf(diamond))
        assertEquals(GoalStatus.FAILED, delivery.status)
        assertEquals(delivery.id, goals.failedDelivery()?.id)
        assertNull(goals.getActiveGoal())
        assertFalse(goals.completeGoal(delivery.id))
        bag = mapOf(diamond to 3)
        assertTrue(goals.checkAutomaticGoals { true }.isEmpty())
        assertEquals(GoalStatus.COMPLETED, delivery.status)
        assertNull(goals.getActiveGoal())
        assertNull(goals.failedDelivery())
    }

    @Test fun keepsCompletedHistoryWhenItemsWereBankedSpentOrRetained() {
        val root = goals.addGoal("Travel to camp")
        val step = goals.addSubGoal(root.id, "Obtain 3 diamonds")!!
        assertTrue(goals.completeGoal(step.id))
        goals.beginDeathCheck()
        goals.afterDeath(setOf(diamond))
        assertEquals(GoalStatus.COMPLETED, step.status)
        bag = emptyMap()
        goals.beginDeathCheck()
        goals.afterDeath(setOf(sword))
        assertEquals(GoalStatus.COMPLETED, step.status)
        assertTrue(goals.completeCurrentGoal())
    }

    @Test fun delayedDeathCannotChangePausedOrReplacementGoals() {
        val root = goals.addGoal("Prepare the kit")
        val step = goals.addSubGoal(root.id, "Collect 3 diamonds")!!
        assertTrue(goals.completeGoal(step.id))
        goals.beginDeathCheck()
        goals.pauseGoal(root.id)
        val next = goals.addGoal("Get a diamond sword")
        bag = emptyMap()
        goals.afterDeath(setOf(sword, diamond))
        assertEquals(GoalStatus.PAUSED, root.status)
        assertEquals(GoalStatus.COMPLETED, step.status)
        assertEquals(GoalStatus.ACTIVE, next.status)
        assertFalse(goals.completeCurrentGoal())
    }
}
