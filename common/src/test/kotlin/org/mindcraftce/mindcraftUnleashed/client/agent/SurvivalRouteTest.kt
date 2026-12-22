package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalRoute.State
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call

class SurvivalRouteTest {
    private val request = "Obtain full enchanted diamond equipment in survival. " +
        "Equip an enchanted diamond helmet, chestplate, leggings and boots. " +
        "Keep an enchanted diamond sword, pickaxe, axe, shovel and hoe. " +
        "Each of the nine pieces must have at least one enchantment."

    @Test fun miningNeedsSpaceAtApprovalAsWellAsProposal() {
        assertNull(SurvivalRoutine.checkSpace("mine", 0))
        assertTrue(SurvivalRoutine.checkSpace("mine", -1)!!.contains("full"))
        assertNull(SurvivalRoutine.checkSpace("equip", -1))
    }

    @Test fun onlyUnambiguousGoalsCanStart() {
        assertTrue(SurvivalRoute.parse(request)!!.fullSet)
        assertTrue(SurvivalRoute.parse("Get fully enchanted diamond gear")!!.fullSet)
        for (text in listOf("$request Do not mine.", "Get full enchanted diamond gear without crafting",
            "Get full enchanted diamond gear. Equip an enchanted diamond sword.",
            "Get full enchanted diamond gear. Carry an enchanted diamond helmet.",
            "Get 0 diamonds", "Obtain 65 diamonds", "Get iron_pickaxe from my chest",
            "Mine iron_ingot", "Get netherite_pickaxe", "Get a diamond_pickaxe and build a base"))
            assertNull(SurvivalRoute.parse(text), text)
    }

    @Test fun freshSpawnToIronWithOneCommandPerTransition() {
        val plan = SurvivalRoute.parse("Obtain an iron_pickaxe")!!
        val inv = mutableMapOf<String, Int>()
        fun act(y: Int = 76) = plan.next(State(inv.toMap(), y, "mangrove_log")) as Call
        assertEquals("mangrove_log", act().args["block"])
        inv["mangrove_log"] = 6
        assertEquals("wooden_pickaxe", act().args["item"])
        inv["wooden_pickaxe"] = 1
        assertEquals(11, act().args["count"])
        inv["cobblestone"] = 11
        assertEquals("stone_pickaxe", act().args["item"])
        inv["stone_pickaxe"] = 1
        inv["cobblestone"] = 8
        assertEquals(16, act(48).args["y"])
        assertEquals(3, act(16).args["count"])
        inv["raw_iron"] = 3
        assertEquals("iron_pickaxe", act(17).args["item"])
        inv["iron_pickaxe"] = 1
        assertTrue(plan.next(State(inv, 17)) is RoutineStep.Done)
    }

    @Test fun longSmeltsStayWithinOneActionTimeout() {
        val plan = SurvivalRoute.parse("Get 64 iron")!!
        val inventory = mapOf("raw_iron" to 64, "coal" to 8)
        assertEquals(32, (plan.next(State(inventory, 20)) as Call).args["count"])
        val second = inventory + mapOf("iron_ingot" to 32, "raw_iron" to 32)
        assertEquals(64, (plan.next(State(second, 20)) as Call).args["count"])
    }

    @Test fun mineFromAnExistingDeepTunnelInsteadOfForcingAnotherDescent() {
        val plan = SurvivalRoute.parse(request)!!
        val s = State(mapOf("diamond_pickaxe" to 1, "diamond" to 1), -45)
        val call = plan.next(s) as Call
        assertEquals("mine", call.name)
        assertEquals("deepslate_diamond_ore", call.args["block"])
        assertEquals(3, call.args["count"])
    }

    @Test fun unrelatedGainsCannotTriggerAnotherMine() {
        val plan = SurvivalRoute.parse(request)!!
        val s = State(mapOf("iron_pickaxe" to 1, "diamond" to 1), -54)
        assertEquals(2, (plan.next(s) as Call).args["count"])
        assertTrue(plan.next(s.copy(inventory = s.inventory + ("tuff" to 6))) is RoutineStep.Blocked)
    }

    @Test fun existingToolsAndMaterialsBypassEarlierStages() {
        val plan = SurvivalRoute.parse(request)!!
        val s = State(mapOf("diamond_pickaxe" to 1, "diamond" to 8), -59)
        assertEquals("diamond_chestplate", (plan.next(s) as Call).args["item"])
        assertEquals(3, (plan.next(State(mapOf("diamond_pickaxe" to 1, "diamond_chestplate" to 1), -59)) as Call).args["count"])
        val iron = SurvivalRoute.parse("get iron_pickaxe")!!
        assertEquals("iron_pickaxe", (iron.next(State(mapOf("iron_ingot" to 3, "stick" to 2), 80, "oak_log")) as Call).args["item"])
    }

    @Test fun gearIsWornBeforeEnchantingAndTheTableIsRequired() {
        val armor = setOf("diamond_boots", "diamond_helmet", "diamond_chestplate", "diamond_leggings")
        val tools = setOf("diamond_pickaxe", "diamond_sword", "diamond_axe", "diamond_shovel", "diamond_hoe")
        val s = State((armor + tools + "lapis_lazuli").associateWith { 1 }, -59, level = 5)
        val route = SurvivalRoute.parse(request)!!
        assertEquals("equip", (route.next(s) as Call).name)
        val equipped = s.copy(worn = armor)
        assertTrue(route.next(equipped) is RoutineStep.Blocked)
        val ready = equipped.copy(tableNearby = true, enchanted = armor + tools - "diamond_axe")
        val call = SurvivalRoute.parse(request)!!.next(ready) as Call
        assertEquals("enchant", call.name)
        assertEquals("diamond_axe", call.args["item"])
    }
}
