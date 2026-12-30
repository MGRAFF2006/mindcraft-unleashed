package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalRoute.State
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.SightMining
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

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

    @Test fun checkSelectablePickaxeBeforeStartingADescent() {
        val inv = mapOf("stone_pickaxe" to 1, "iron_pickaxe" to 1)
        val state = State(inv, 72, offhand = "iron_pickaxe")
        fun begin(s: State) = SurvivalRoute.parse("Get 3 diamonds")!!.next(s)
        assertTrue(begin(state) is RoutineStep.Blocked)
        assertEquals("goToYLevel", (begin(state.copy(inventory = inv + ("iron_pickaxe" to 2))) as Call).name)
        assertEquals("goToYLevel", (begin(state.copy(offhand = "stone_pickaxe")) as Call).name)
        assertTrue(SurvivalRoute.parse("Get iron_pickaxe")!!.next(state) is RoutineStep.Done)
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

    private val armor = setOf("diamond_boots", "diamond_helmet", "diamond_chestplate", "diamond_leggings")
    private val tools = setOf("diamond_pickaxe", "diamond_sword", "diamond_axe", "diamond_shovel", "diamond_hoe")
    private val gear = (armor + tools).associateWith { 1 }
    private val equipped = State(gear, -41, worn = armor, level = 12)

    @Test fun hungryWorkerKeepsTheVerifiedShoppingListAndPrioritizesFood() {
        val state = equipped.copy(y = -54, inventory = gear + mapOf(
            "diamond" to 4, "lapis_lazuli" to 19, "leather" to 2, "obsidian" to 3
        ))
        val step = SurvivalRoute.parse(request)!!.next(state) as RoutineStep.ContinueWithWorker
        fun handoff(y: Int, canEat: Boolean) =
            (SurvivalRoutine.checkSupplies(step, 7, canEat, y) as RoutineStep.ContinueWithWorker).briefing
        val hungry = handoff(state.y, false)
        assertTrue(hungry.startsWith("At handoff, food was 7/20"))
        assertTrue("goToYLevel" in hungry && "1 obsidian" in hungry && "3 sugar_cane" in hungry)
        assertTrue(hungry.endsWith(step.briefing))
        assertTrue("eat available food" in handoff(state.y, true))
        assertTrue("goToYLevel" !in handoff(70, false))
        assertEquals(step, SurvivalRoutine.checkSupplies(step, 8, false, state.y))
        assertTrue(SurvivalRoutine.checkSupplies(step, 0, false, state.y) is RoutineStep.Blocked)
    }

    @Test fun lowFoodStillStopsAutomaticWorkAtProposalAndApproval() {
        val mine = Call("mine", mapOf("block" to "diamond_ore", "count" to 1))
        assertTrue(SurvivalRoutine.checkSupplies(mine, 7, true, -54) is RoutineStep.Blocked)
        assertTrue(SurvivalRoutine.foodBlocker(7) != null)
        assertNull(SurvivalRoutine.foodBlocker(8))
        val blocked = RoutineStep.Blocked("No progress")
        assertEquals(blocked, SurvivalRoutine.checkSupplies(blocked, 6, false, -54))
    }

    @Test fun gearIsWornBeforeEnchantingAndTheTableIsRequired() {
        val s = State(gear + ("lapis_lazuli" to 1), 65, level = 5)
        val route = SurvivalRoute.parse(request)!!
        assertEquals("equip", (route.next(s) as Call).name)
        val worn = s.copy(worn = armor)
        assertTrue(route.next(worn) is RoutineStep.ContinueWithWorker)
        val ready = worn.copy(nearbyTable = "1, 65, 2", enchanted = armor + tools - "diamond_axe")
        val call = SurvivalRoute.parse(request)!!.next(ready) as Call
        assertEquals("enchant", call.name)
        assertEquals("diamond_axe", call.args["item"])
    }

    @Test fun gatherOnlyMissingEnchantingSuppliesBeforeLeavingTheMine() {
        val route = SurvivalRoute.parse(request)!!
        fun next(diamonds: Int, lapis: Int) = route.next(equipped.copy(
            inventory = gear + mapOf("diamond" to diamonds, "lapis_lazuli" to lapis, "obsidian" to 1, "sugar_cane" to 2)
        ))
        assertEquals(Call("mine", mapOf("block" to "deepslate_diamond_ore", "count" to 1)), next(1, 0))
        assertEquals(Call("mine", mapOf("block" to "deepslate_lapis_ore", "count" to 3)), next(2, 0))
        assertEquals(Call("mine", mapOf("block" to "deepslate_lapis_ore", "count" to 2)), next(2, 7))
        val handoff = (next(2, 12) as RoutineStep.ContinueWithWorker).briefing
        for (detail in listOf("3 obsidian", "1 leather", "1 sugar_cane", "surface", "4 obsidian", "3 sugar_cane"))
            assertTrue(detail in handoff, handoff)
    }

    @Test fun surfaceSuppliesGoToWorkerWithoutReplanningHeldMaterials() {
        val s = equipped.copy(y = 64, inventory = gear + mapOf("diamond" to 4, "lapis_lazuli" to 19, "leather" to 2))
        val next = SurvivalRoute.parse(request)!!.next(s) as RoutineStep.ContinueWithWorker
        assertTrue("4 obsidian, 3 sugar_cane" in next.briefing)
        assertTrue("leather" !in next.briefing && "lapis" !in next.briefing)
    }

    @Test fun rememberAPlacedTableWhenMiningTakesUsOutOfRange() {
        val route = SurvivalRoute.parse(request)!!
        val s = equipped.copy(nearbyTable = "2, -41, 5", enchanted = gear.keys - "diamond_hoe")
        val lapis = route.next(s) as Call
        assertEquals("deepslate_lapis_ore", lapis.args["block"])
        assertEquals(1, lapis.args["count"])
        val handoff = route.next(s.copy(nearbyTable = null, inventory = gear + ("lapis_lazuli" to 6)))
        assertTrue("2, -41, 5" in (handoff as RoutineStep.Blocked).reason)
    }

    @Test fun noLapisCreditForSilkTouchOreAndNoFurtherMiningForFinishedGear() {
        val route = SurvivalRoute.parse(request)!!
        val s = equipped.copy(inventory = gear + ("enchanting_table" to 1))
        assertEquals("deepslate_lapis_ore", (route.next(s) as Call).args["block"])
        assertTrue(route.next(s.copy(inventory = s.inventory + ("deepslate_lapis_ore" to 1))) is RoutineStep.Blocked)
        assertTrue(SurvivalRoute.parse(request)!!.next(equipped.copy(enchanted = gear.keys)) is RoutineStep.Done)
    }

    @Test fun compressedMaterialsAreHandedOffInsteadOfMiningDuplicates() {
        val s = equipped.copy(inventory = gear + mapOf("diamond_block" to 1, "lapis_block" to 1))
        val handoff = SurvivalRoute.parse(request)!!.next(s) as RoutineStep.ContinueWithWorker
        assertTrue("diamond_block" in handoff.briefing && "lapis_block" in handoff.briefing)
    }

    @Test fun craftTableWithBookOrItsIngredientsThenUseIt() {
        for (book in listOf(mapOf("book" to 1), mapOf("leather" to 1, "paper" to 3),
            mapOf("leather" to 1, "sugar_cane" to 3))) {
            val route = SurvivalRoute.parse(request)!!
            val ready = gear + mapOf("diamond" to 2, "obsidian" to 4, "lapis_lazuli" to 9) + book
            assertEquals(Call("obtain", mapOf("item" to "enchanting_table", "count" to 1)),
                route.next(equipped.copy(inventory = ready)))
            val crafted = gear + mapOf("enchanting_table" to 1, "lapis_lazuli" to 9)
            assertEquals("enchant", (route.next(equipped.copy(inventory = crafted)) as Call).name)
        }
    }

    @Test fun waitForIngredientPacketsEvenAfterTheOutputArrives() {
        val helmet = "diamond_helmet"
        assertTrue(!EquipmentBatch.recipeReady(helmet, helmet, emptyList()))
        assertTrue(!EquipmentBatch.recipeReady(helmet, helmet, List(4) { "diamond" }))
        assertTrue(EquipmentBatch.recipeReady(helmet, helmet, List(5) { "diamond" }))
        assertTrue(!EquipmentBatch.recipeReady(helmet, "diamond_boots", List(5) { "diamond" }))
    }

    @Test fun sixConsecutiveCraftsCanUseOneTableAndOnlyNeedSevenSticks() {
        val route = SurvivalRoute.parse(request)!!
        val held = mapOf("diamond_pickaxe" to 1, "diamond_chestplate" to 1, "diamond_leggings" to 1,
            "diamond" to 20, "crafting_table" to 1, "stick" to 2, "mangrove_log" to 11)
        val state = State(held, -37, freeSlots = 10)
        val wanted = "diamond_helmet,diamond_boots,diamond_sword,diamond_axe,diamond_shovel,diamond_hoe"
        assertEquals(Call("craft", mapOf("item" to "stick", "count" to 5)), route.next(state))
        val stocked = state.copy(inventory = held + ("stick" to 10))
        assertEquals(Call("obtain", mapOf("item" to wanted, "count" to 6)), route.next(stocked))
        val batch = SurvivalRoute.equipmentList(wanted, 6)!!
        assertEquals(17, SurvivalRoute.diamondsFor(batch))
        assertEquals(7, SurvivalRoute.sticksFor(batch))
        val complete = state.copy(inventory = held + batch.associateWith { 1 } + ("diamond" to 3), worn = armor)
        assertEquals("deepslate_lapis_ore", (route.next(complete) as Call).args["block"])
    }

    @Test fun aPartialBatchCannotClaimProgressForTheWholeSet() {
        val route = SurvivalRoute.parse(request)!!
        val held = mapOf("diamond_pickaxe" to 1, "diamond" to 15, "crafting_table" to 1)
        val state = State(held, -40, freeSlots = 3)
        assertEquals("diamond_chestplate,diamond_leggings", (route.next(state) as Call).args["item"])
        assertTrue(route.next(state.copy(inventory = held + ("diamond_chestplate" to 1))) is RoutineStep.Blocked)
    }

    @Test fun previewReservesSpaceAndCannotBroadenSingleOrMalformedRequests() {
        val held = mapOf("diamond_pickaxe" to 1, "diamond" to 32, "crafting_table" to 1)
        val state = State(held, -40, freeSlots = 3)
        fun next(s: State) = (SurvivalRoute.parse(request)!!.next(s) as Call).args["item"]
        assertEquals("diamond_chestplate,diamond_leggings", next(state))
        assertEquals("diamond_chestplate", next(state.copy(freeSlots = 2)))
        assertEquals("diamond_chestplate", next(state.copy(inventory = held - "crafting_table")))
        assertEquals("diamond_helmet", (SurvivalRoute.parse("Get diamond_helmet")!!.next(state) as Call).args["item"])
        for (invalid in listOf("diamond_axe,diamond_axe", "diamond_axe,iron_sword", "diamond_hoe,", "other:diamond_hoe,diamond_axe"))
            assertNull(SurvivalRoute.equipmentList(invalid, 2))
        assertNull(SurvivalRoute.equipmentList("diamond_axe,diamond_hoe", 1))
    }

    @Test fun deepTunnelLookaheadUsesRemainingCostsAndCanFinishWithinTheTwentyCallBudget() {
        val route = SurvivalRoute.parse(request)!!
        val held = mutableMapOf("diamond_pickaxe" to 1, "crafting_table" to 1, "stick" to 8, "diamond" to 0)
        var visits = 0
        repeat(13) {
            val call = route.next(State(held.toMap(), -37, worn = armor.intersect(held.keys), freeSlots = 10)) as Call
            when (call.name) {
                "mine" -> {
                    if (call.args["block"] == "deepslate_lapis_ore") {
                        assertEquals(0, held["diamond"])
                        assertTrue(held.keys.containsAll(gear.keys))
                        assertTrue(visits < 8)
                        return
                    }
                    assertEquals("deepslate_diamond_ore", call.args["block"])
                    val n = call.args["count"] as Int
                    assertTrue(n in 1..8)
                    held["diamond"] = held.getValue("diamond") + n
                }
                "obtain" -> {
                    val items = (call.args["item"] as String).split(',')
                    visits++
                    for (id in items) assertNull(held.put(id, 1))
                    held["diamond"] = held.getValue("diamond") - SurvivalRoute.diamondsFor(items)
                    held["stick"] = held.getValue("stick") - SurvivalRoute.sticksFor(items)
                    assertTrue(held.getValue("diamond") >= 0 && held.getValue("stick") >= 0)
                }
                else -> error("Unnecessary detour ${call.name}")
            }
        }
        error("Spent the 13 calls remaining after the first seven tool upgrades and mining actions")
    }

    @Test fun sightMiningRetriesFullBranchesAndRecountsPartialVeins() {
        val pick = mapOf("stone_pickaxe" to 1)
        val state = State(pick, 16, fairPlay = true)
        val route = SurvivalRoute.parse("Get 3 raw_iron")!!
        val empty = ToolResult.failed("Full branch", SightMining.EMPTY_BRANCH)
        val partial = ToolResult.partial("Small vein", ToolCodes.INCOMPLETE)
        assertEquals("mine", (route.next(state) as Call).name)
        assertTrue(route.canContinue(empty))
        assertEquals("mine", (route.next(state) as Call).name)
        assertTrue(route.canContinue(partial))
        val richer = state.copy(inventory = pick + ("raw_iron" to 2))
        repeat(2) {
            assertEquals(1, (route.next(richer) as Call).args["count"])
            assertTrue(route.canContinue(empty))
        }
        assertEquals(1, (route.next(richer) as Call).args["count"])
        assertTrue(!route.canContinue(empty))
        assertTrue(!route.canContinue(ToolResult.cancelled("Stop")))
        assertTrue(!route.canContinue(ToolResult.failed("Short branch", ToolCodes.NOT_FOUND)))
        assertTrue(route.canContinue(partial))
        assertTrue(route.next(richer) is RoutineStep.Blocked)
        val ordinary = SurvivalRoute.parse("Get 3 raw_iron")!!
        ordinary.next(state.copy(fairPlay = false))
        assertTrue(!ordinary.canContinue(partial))
        assertTrue(!ordinary.canContinue(empty))
    }

    @Test fun sightMiningUsesOreBandsRatherThanLookingThroughRock() {
        val pick = mapOf("diamond_pickaxe" to 1)
        val route = SurvivalRoute.parse(request)!!
        assertEquals(Call("goToYLevel", mapOf("y" to -58)), route.next(State(pick, -42, fairPlay = true)))
        assertEquals("deepslate_diamond_ore", (route.next(State(pick, -58, fairPlay = true)) as Call).args["block"])
        val lapis = SurvivalRoute.parse(request)!!
        val stocked = equipped.copy(inventory = gear + ("enchanting_table" to 1), y = -58, fairPlay = true)
        assertEquals(Call("goToYLevel", mapOf("y" to 0)), lapis.next(stocked))
        assertEquals(Call("mine", mapOf("block" to "lapis_ore,deepslate_lapis_ore", "count" to 1)),
            lapis.next(stocked.copy(y = 0)))
        val gained = stocked.copy(y = 0, inventory = stocked.inventory + ("lapis_lazuli" to 4))
        assertEquals("enchant", (lapis.next(gained) as Call).name)
        val iron = SurvivalRoute.parse("Get 3 raw_iron")!!
        assertEquals(Call("goToYLevel", mapOf("y" to 16)), iron.next(State(pick, 26, fairPlay = true)))
    }
}
