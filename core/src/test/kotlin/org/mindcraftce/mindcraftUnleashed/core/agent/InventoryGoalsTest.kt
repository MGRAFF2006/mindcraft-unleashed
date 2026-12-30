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
    private val items = InventoryGoals({ it == diamond || it == sword || it == "minecraft:iron_ingot" || it == "minecraft:oak_log" || it == "minecraft:torch" }, { bag[it] ?: 0 })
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
        assertTrue(goals.beginDeathCheck(owned.associateWith { 1 }, gear))
        gear = gear.copy(carried = emptySet())
        goals.afterDeath(emptyMap())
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
        goals.beginDeathCheck(bag, gear)
        assertFalse(goals.completeIfActive(parent.id, parent.id))
        bag = emptyMap()
        goals.afterDeath(bag)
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
        val child = goals.addSubGoal(delivery.id, "Get 3 diamonds")!!
        assertTrue(goals.completeCurrentGoal())
        goals.beginDeathCheck(bag, gear)
        bag = mapOf(diamond to 1)
        goals.afterDeath(bag)
        assertEquals(GoalStatus.FAILED, delivery.status)
        assertEquals(delivery.id, goals.failedDelivery()?.id)
        assertNull(goals.getActiveGoal())
        assertFalse(goals.completeGoal(delivery.id))
        bag = mapOf(diamond to 3)
        assertTrue(goals.checkAutomaticGoals { true }.isEmpty())
        assertEquals(GoalStatus.COMPLETED, delivery.status)
        assertEquals(GoalStatus.COMPLETED, child.status)
        assertNull(goals.getActiveGoal())
        assertNull(goals.failedDelivery())
    }

    @Test fun keepsCompletedHistoryWhenItemsWereBankedSpentOrRetained() {
        val root = goals.addGoal("Travel to camp")
        val step = goals.addSubGoal(root.id, "Obtain 3 diamonds")!!
        assertTrue(goals.completeGoal(step.id))
        goals.beginDeathCheck(bag, gear)
        goals.afterDeath(bag)
        assertEquals(GoalStatus.COMPLETED, step.status)
        bag = emptyMap()
        goals.beginDeathCheck(bag, gear)
        goals.afterDeath(bag)
        assertEquals(GoalStatus.COMPLETED, step.status)
        assertTrue(goals.completeCurrentGoal())
    }

    @Test fun partialRemainderCannotUndoAnAlreadySpentOrStoredDelivery() {
        val delivery = goals.addGoal("Obtain 3 diamonds")
        assertTrue(goals.completeCurrentGoal())
        bag = mapOf(diamond to 1)
        goals.beginDeathCheck(bag, gear)
        bag = emptyMap()
        goals.afterDeath(bag)
        assertEquals(GoalStatus.COMPLETED, delivery.status)
    }

    private fun fullSet() = EnchantedGear(listOf("helmet", "boots", "chestplate", "leggings").associateWith { "minecraft:diamond_$it" },
            setOf(sword, "minecraft:diamond_hoe", "minecraft:diamond_pickaxe", "minecraft:diamond_axe",
                "minecraft:diamond_shovel"), true)

    @Test fun plainReplacementCannotConcealALostEnchantment() {
        val delivery = goals.addGoal("Obtain full enchanted diamond equipment")
        gear = fullSet()
        bag = (gear.worn.values + gear.carried).associateWith { 1 }
        assertTrue(goals.completeCurrentGoal())
        goals.beginDeathCheck(bag, gear)
        gear = gear.copy(carried = gear.carried - sword)
        goals.afterDeath(bag)
        assertEquals(GoalStatus.FAILED, delivery.status)
        goals.checkAutomaticGoals { true }
        assertEquals(GoalStatus.FAILED, delivery.status)
        gear = fullSet()
        goals.checkAutomaticGoals { true }
        assertEquals(GoalStatus.COMPLETED, delivery.status)
    }

    @Test fun nestedLossNeverMakesThePlayerRepeatTravel() {
        val expedition = goals.addGoal("Prepare the kit")
        val travel = goals.addSubGoal(expedition.id, "Reach Y=10")!!
        val tool = goals.addSubGoal(travel.id, "Get a diamond sword")!!
        assertTrue(goals.completeGoal(travel.id))
        goals.beginDeathCheck(bag, gear)
        bag = emptyMap()
        goals.afterDeath(bag)
        assertEquals(GoalStatus.COMPLETED, travel.status)
        assertEquals(GoalStatus.FAILED, tool.status)
        assertEquals(listOf(travel.id, tool.id), goals.summarySteps(goals.getAllGoals().single()).map { it.id })
        assertTrue("[!] Get a diamond sword" in goals.toText())
        assertFalse(goals.completeCurrentGoal())
        bag = mapOf(sword to 1)
        assertEquals(listOf(tool.description), goals.checkAutomaticGoals { false })
        assertEquals(GoalStatus.COMPLETED, travel.status)
        assertEquals(GoalStatus.COMPLETED, tool.status)
        assertEquals(listOf(travel.id), goals.summarySteps(expedition).map { it.id })
        assertFalse("[!] Get a diamond sword" in goals.toText())
        assertEquals(GoalStatus.ACTIVE, expedition.status)
    }

    @Test fun losingRecoveredChildAgainWhileItsParentIsStillMissing() {
        for (rootDelivery in listOf(true, false)) {
            goals.clear()
            bag = mapOf(sword to 1, diamond to 3)
            val kit = if (rootDelivery) goals.addGoal("Get a diamond sword")
                else goals.addSubGoal(goals.addGoal("Prepare for a trip").id, "Get a diamond sword")!!
            val supplies = goals.addSubGoal(kit.id, "Get 3 diamonds")!!
            assertTrue(goals.completeGoal(kit.id))
            fun dieWithRemaining(items: Map<String, Int>) {
                assertTrue(goals.beginDeathCheck(bag, gear))
                bag = items
                goals.afterDeath(bag)
                goals.checkAutomaticGoals { false }
            }
            dieWithRemaining(emptyMap())
            bag = mapOf(diamond to 3)
            goals.checkAutomaticGoals { false }
            assertEquals(GoalStatus.COMPLETED, supplies.status)
            assertEquals(GoalStatus.FAILED, kit.status)
            dieWithRemaining(emptyMap())
            bag = mapOf(sword to 1)
            goals.checkAutomaticGoals { false }
            assertEquals(GoalStatus.FAILED, supplies.status)
            assertEquals(GoalStatus.FAILED, kit.status)
            bag = bag + (diamond to 3)
            goals.checkAutomaticGoals { false }
            assertEquals(GoalStatus.COMPLETED, kit.status)
            assertEquals(GoalStatus.COMPLETED, supplies.status)
        }
    }

    @Test fun losingASpareAfterStoringTheEnchantedSetDoesNotFailTheSet() {
        val delivery = goals.addGoal("Obtain full enchanted diamond equipment")
        gear = fullSet()
        assertTrue(goals.completeCurrentGoal())
        gear = EnchantedGear(emptyMap(), emptySet(), true)
        goals.beginDeathCheck(mapOf(sword to 1), gear)
        goals.afterDeath(emptyMap())
        assertEquals(GoalStatus.COMPLETED, delivery.status)
    }

    @Test fun repeatDeathBeforeFirstRespawnSettlesRetainsTheOriginalInventory() {
        val delivery = goals.addGoal("Obtain 3 diamonds")
        assertTrue(goals.completeCurrentGoal())
        goals.beginDeathCheck(bag, gear)
        bag = emptyMap()
        goals.beginDeathCheck(bag, gear)
        goals.afterDeath(bag)
        assertEquals(GoalStatus.FAILED, delivery.status)
    }

    @Test fun genericWoodAndSpentIngredientsDoNotBlockAnUnrelatedCompletedProject() {
        assertNull(items.target("gather wood"))
        assertNull(items.target("get logs"))
        assertEquals(GoalTarget.InventoryItem("minecraft:torch", 8), items.target("get 8 torches"))
        assertEquals(GoalTarget.InventoryItem("minecraft:iron_ingot", 3), items.target("get 3 iron ingots"))
        val parent = goals.addGoal("Build a shelter")
        goals.addSubGoal(parent.id, "Gather 64 diamonds")
        bag = emptyMap()
        assertTrue(goals.completeCurrentGoal())
    }

    @Test fun aSecondDeathDuringAnotherGoalKeepsBothInventoryChecks() {
        val expedition = goals.addGoal("Prepare the kit")
        val tool = goals.addSubGoal(expedition.id, "Get a diamond sword")!!
        assertTrue(goals.completeGoal(tool.id))
        goals.beginDeathCheck(bag, gear)
        goals.pauseGoal(expedition.id)
        val next = goals.addGoal("Prepare for the night")
        val supplies = goals.addSubGoal(next.id, "Get 3 diamonds")!!
        bag = mapOf(diamond to 3)
        assertTrue(goals.completeGoal(supplies.id))
        goals.beginDeathCheck(bag, gear)
        assertTrue(goals.checkingInventory(expedition))
        assertTrue(goals.checkingInventory(next))
        bag = emptyMap()
        goals.afterDeath(bag)
        assertEquals(GoalStatus.FAILED, supplies.status)
        assertEquals(GoalStatus.FAILED, tool.status)
        assertEquals(GoalStatus.PAUSED, expedition.status)
        goals.pauseGoal(next.id)
        goals.resumeGoal(expedition.id)
        assertFalse(goals.completeCurrentGoal())
    }

    @Test fun delayedLossPreservesPauseAndDoesNotTouchReplacementGoals() {
        val root = goals.addGoal("Prepare the kit")
        val step = goals.addSubGoal(root.id, "Collect 3 diamonds")!!
        assertTrue(goals.completeGoal(step.id))
        goals.beginDeathCheck(bag, gear)
        goals.pauseGoal(root.id)
        val next = goals.addGoal("Get a diamond sword")
        bag = emptyMap()
        goals.afterDeath(bag)
        assertEquals(GoalStatus.PAUSED, root.status)
        assertEquals(GoalStatus.FAILED, step.status)
        assertEquals(GoalStatus.ACTIVE, next.status)
        assertFalse(goals.completeCurrentGoal())
        goals.pauseGoal(next.id)
        goals.resumeGoal(root.id)
        assertFalse(goals.completeCurrentGoal())
    }
}
