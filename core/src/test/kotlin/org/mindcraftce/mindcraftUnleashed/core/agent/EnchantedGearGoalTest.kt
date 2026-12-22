package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.GoalTools
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

class EnchantedGearGoalTest {
    private val request = "Obtain full enchanted diamond equipment in survival. " +
        "Equip an enchanted diamond helmet, chestplate, leggings and boots. " +
        "Keep an enchanted diamond sword, pickaxe, axe, shovel and hoe. " +
        "Each of the nine pieces must have at least one enchantment."

    private val full = EnchantedGear(
        worn = mapOf(
            "helmet" to "minecraft:diamond_helmet", "chestplate" to "minecraft:diamond_chestplate",
            "leggings" to "minecraft:diamond_leggings", "boots" to "minecraft:diamond_boots"
        ),
        carried = setOf(
            "minecraft:diamond_sword", "minecraft:diamond_pickaxe", "minecraft:diamond_axe",
            "minecraft:diamond_shovel", "minecraft:diamond_hoe"
        ),
        survival = true
    )

    @Test
    fun modelAndExplicitCompletionNeedLiveProofEvenWithProgressNotes() {
        var gear: EnchantedGear? = null
        val goals = GoalManager { gear }
        val goal = goals.addGoal(request)
        goals.updateProgress(goal.id, "I already have everything")
        assertFalse(goals.completeCurrentGoal())
        assertFalse(goals.needsModelCheck(goal))
        gear = full
        assertTrue(goals.needsModelCheck(goal))
        // The hoe is lost while the model considers the goal.
        gear = full.copy(carried = full.carried - "minecraft:diamond_hoe")
        assertFalse(goals.completeIfActive(goal.id, goal.id))
        var changes = 0
        fun complete(args: Map<String, Any?>) = GoalTools.run("goalComplete", goals, args) { changes++ }!!
        for (args in listOf(emptyMap(), mapOf("id" to goal.id))) {
            val result = ToolResult.fromText(complete(args))
            assertFalse(result.succeeded)
            assertTrue("hoe" in result.text && "sword" !in result.text)
        }
        assertEquals(0, changes)
        assertEquals(GoalStatus.ACTIVE, goal.status)
        gear = full
        assertTrue(ToolResult.fromText(complete(emptyMap())).succeeded)
        assertEquals(1, changes)
        assertEquals(GoalStatus.COMPLETED, goal.status)
    }

    @Test
    fun fullUnenchantedInventoryNeedsEnchantingWithoutMakingAnotherPickaxe() {
        val target = EnchantedGearGoal.parse(request)!!
        val owned = full.carried + full.worn.values
        val plain = EnchantedGear(emptyMap(), emptySet(), survival = true)
        val note = target.briefing(plain, owned)
        assertTrue("All nine diamond pieces owned" in note)
        assertTrue("Equip enchanted" in note)
        assertFalse("Reserve three" in note)
        assertTrue("Reserve three" in target.briefing(plain, owned - "minecraft:diamond_pickaxe"))
        assertEquals("All nine enchanted pieces verified.", target.briefing(full, owned))
    }

    @Test
    fun eachEnchantedPieceIsRequiredAndArmorMustBeInItsSlot() {
        val target = EnchantedGearGoal.parse(request)!!
        assertNull(target.missing(full))
        assertTrue(target.missing(full.copy(survival = false))!!.contains("survival"))
        for ((slot, id) in full.worn) {
            val inBackpack = full.copy(worn = full.worn - slot, carried = full.carried + id)
            assertTrue(slot in target.missing(inBackpack)!!)
        }
        for (id in full.carried) {
            val missing = full.copy(carried = full.carried - id + id.replace("minecraft:", "mod:"))
            assertTrue(id.substringAfter('_') in target.missing(missing)!!)
        }
    }

    @Test
    fun compoundGoalCannotBeRetiredWithWoodenToolsOrAutoCompletedWithGearAlone() {
        var gear = EnchantedGear(emptyMap(), emptySet(), survival = true)
        val goals = GoalManager { gear }
        val goal = goals.addGoal("Establish safe camp with basics, then progress to full enchanted netherite gear")
        assertFalse(goals.completeGoal(goal.id))
        gear = full
        assertFalse(goals.completeGoal(goal.id))
        gear = full.copy(
            worn = full.worn.mapValues { it.value.replace("diamond", "netherite") },
            carried = full.carried.mapTo(mutableSetOf()) { it.replace("diamond", "netherite") }
        )
        assertTrue(goals.checkAutomaticGoals { true }.isEmpty())
        assertTrue(goals.completeIfActive(goal.id, goal.id))
    }

    @Test
    fun onlyCurrentStandaloneRequestAutoCompletes() {
        val goals = GoalManager { full }
        val previous = goals.addGoal("Get fully enchanted diamond gear")
        goals.pauseGoal(previous.id)
        val active = goals.addGoal("Obtain full enchanted diamond equipment in survival.")
        val later = goals.addGoal("Obtain full enchanted diamond gear.")
        assertFalse(goals.needsModelCheck(active))
        assertFalse(goals.completeIfActive(previous.id, previous.id))
        assertFalse(goals.completeIfActive(later.id, later.id))
        assertEquals(listOf(active.description), goals.checkAutomaticGoals { false })
        assertEquals(GoalStatus.PAUSED, previous.status)
        assertEquals(GoalStatus.ACTIVE, later.status)
    }

    @Test
    fun automaticParentCannotBypassAnUnverifiedChild() {
        val goals = GoalManager { null }
        val parent = goals.addGoal("get wood")
        val child = goals.addSubGoal(parent.id, request)!!
        assertTrue(goals.checkAutomaticGoals { true }.isEmpty())
        assertEquals(GoalStatus.ACTIVE, parent.status)
        assertEquals(GoalStatus.ACTIVE, child.status)
    }

    @Test
    fun hostsWithoutTheMinecraftAdapterKeepManualCompletion() {
        val goals = GoalManager()
        val goal = goals.addGoal("Get full enchanted diamond equipment")
        assertTrue(goals.checkAutomaticGoals { false }.isEmpty())
        assertTrue(goals.completeGoal(goal.id))
    }

    @Test
    fun separateEquipmentOrPlanningGoalsStayUnchanged() {
        assertNull(EnchantedGearGoal.parse("Get full enchanted diamond armor"))
        assertNull(EnchantedGearGoal.parse("Get full diamond equipment"))
        assertNull(EnchantedGearGoal.parse("Plan how to obtain full enchanted diamond gear"))
        assertNull(EnchantedGearGoal.parse("Build a chest for full enchanted diamond equipment"))
    }
}
