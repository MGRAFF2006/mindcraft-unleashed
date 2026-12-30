package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.runBlocking
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftStep
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeResolver
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult

class AcquisitionRunnerTest {
    @Test fun unseenContainerStopsWithdrawalBeforeForgettingTheChest() {
        val result = ContainerTool.sightBlocker()
        assertEquals(ToolCodes.BLOCKED, result.code)
        assertEquals(result.text, ObtainTool.chestStop(result, privateHelper = true))
    }

    private val iron = Identifier.parse("iron_ingot")
    private val diamond = Identifier.parse("diamond")
    private val stick = Identifier.parse("stick")
    private val log = Identifier.parse("oak_log")
    private val planks = Identifier.parse("oak_planks")
    private val ironPick = Identifier.parse("iron_pickaxe")
    private val diamondPick = Identifier.parse("diamond_pickaxe")

    private fun ingredient(item: Identifier, n: Int) = CraftPlanner.Ingredient(setOf(item), n)
    private fun pick(material: Identifier) = CraftPlanner.Recipe(1, listOf(ingredient(material, 3), ingredient(stick, 2)))

    private val recipes = mapOf(
        ironPick to pick(iron),
        diamondPick to pick(diamond),
        planks to CraftPlanner.Recipe(4, listOf(ingredient(log, 1))),
        stick to CraftPlanner.Recipe(4, listOf(ingredient(planks, 2)))
    )
    private val inventory = mutableMapOf<Identifier, Int>()
    private fun held(item: Identifier) = inventory[item] ?: 0
    private fun plan(target: Identifier, count: Int) =
        RecipeResolver.plan(recipes, inventory, AcquisitionRegistry::isPlannerLeaf, target, count)

    @Test
    fun distinguishAnAlreadyMetTargetFromAnAdditionalAmount() {
        val more = ObtainTool.alreadyHeldResult("obsidian", have = 3, count = 1)
        assertTrue(more.succeeded)
        assertEquals(ToolCodes.NO_PROGRESS, more.code)
        assertTrue("No obsidian gathered" in more.text && "Already holding 3" in more.text)
        assertTrue("""obtain(item="obsidian", count=4)""" in more.text)
        val exact = ObtainTool.alreadyHeldResult("diamond_pickaxe", have = 1, count = 1)
        assertTrue("Already holding 1" in exact.text && "obtain(" !in exact.text)
    }

    @Test
    fun doNotImmediatelyRetryFishingWhenAMealBlocksTheSecondCast() = runBlocking {
        val cod = Identifier.parse("cod")
        val blocker = runAcquisition(cod, 2, ::held, { plan(cod, it) }, { item, _, _ ->
            inventory[item] = held(item) + 1
            val timeout = requireNotNull(FishTool.awaitMeal(timeoutMs = 0) { true })
            val result = FishTool.stopped("Caught a cod.", 1, timeout)
            if (result.succeeded) null else result.firstLine()
        }, { error("cod is not crafted") })
        assertEquals(1, held(cod))
        assertTrue("auto-eat" in blocker.orEmpty())
    }

    @Test
    fun fullBagsOnlyStopGatheringWhenTheItemCannotStack() {
        assertNull(ObtainTool.pickupBlocker("leather", 0, -1))
        assertNull(ObtainTool.pickupBlocker("obsidian", -1, 0))
        val stop = ObtainTool.pickupBlocker("sugar_cane", -1, -1).orEmpty()
        assertTrue("Inventory full" in stop && "sugar_cane" in stop)
    }

    @Test
    fun partialObsidianRetriesKeepTheOriginalCastingTarget() = runBlocking {
        val obsidian = Identifier.parse("obsidian")
        for (start in listOf(0, 2, 3, 4)) {
            inventory[obsidian] = start
            val targets = mutableListOf<Int>()
            val blocker = runAcquisition(obsidian, 4, ::held, { plan(obsidian, it) }, { item, missing, _ ->
                val target = ObtainTool.obsidianTarget(held(item), missing)
                targets += target
                inventory[item] = target
                null
            }, { error("obsidian is not crafted") })
            assertNull(blocker)
            assertEquals(if (start == 4) emptyList() else listOf(4), targets)
            assertEquals(4, held(obsidian))
        }
        assertEquals(Int.MAX_VALUE, ObtainTool.obsidianTarget(2, Int.MAX_VALUE))
    }

    @Test
    fun keepsHandlesOutOfTheFurnaceAndOnlyRequestsMissingIron() = runBlocking {
        inventory[stick] = 2
        inventory[iron] = 1
        val blocker = runAcquisition(ironPick, 1, ::held, { plan(ironPick, it) }, { item, n, pending ->
            assertEquals(iron, item)
            assertEquals(2, n)
            assertEquals(2, CraftPlanner.ingredientReservations(pending, recipes::get)["stick"])
            inventory[iron] = held(iron) + n
            null
        }, {
            inventory[ironPick] = 1
            null
        })
        assertNull(blocker)
        assertEquals(1, held(ironPick))
    }

    @Test
    fun bringsWoodBeforeDescendingAndReplansWhenTheIronPickUsesIt() = runBlocking {
        val actions = mutableListOf<Identifier>()
        val blocker = runAcquisition(diamondPick, 1, ::held, { plan(diamondPick, it) }, { item, n, _ ->
            actions += item
            if (item == diamond) {
                inventory.remove(log)
                inventory[stick] = 2 // four sticks crafted, two consumed by the earlier pick
                inventory[ironPick] = 1
            }
            inventory[item] = held(item) + n
            null
        }, {
            actions += diamondPick
            inventory[diamondPick] = 1
            null
        })
        assertNull(blocker)
        assertEquals(listOf(log, diamond, diamondPick), actions)
    }

    @Test
    fun replenishesHandlesAfterTheIronPickBeforeMiningDiamonds() = runBlocking {
        inventory[stick] = 3
        val actions = mutableListOf<Identifier>()
        val blocker = runAcquisition(diamondPick, 1, ::held, { plan(diamondPick, it) }, { item, n, pending ->
            assertEquals(diamond, item)
            // The wooden, stone and iron picks left one stick and one plank.
            inventory[ironPick] = 1
            inventory[stick] = 1
            inventory[planks] = 1
            actions += ironPick
            prepareDiamondHandles(item, pending.lastOrNull(), ::plan) { wood, count ->
                assertEquals(1, count)
                inventory[wood] = count
                actions += wood
                null
            }?.let { return@runAcquisition it }
            actions += item
            inventory[item] = n
            null
        }, {
            actions += diamondPick
            inventory[diamondPick] = 1
            null
        })
        assertNull(blocker)
        assertEquals(listOf(ironPick, log, diamond, diamondPick), actions)
    }

    @Test
    fun skipsUnneededHandleTripsAndDirectDiamondRequests() = runBlocking {
        val pick = CraftStep(diamondPick, 1)
        suspend fun check(material: Identifier, target: CraftStep?) {
            assertNull(prepareDiamondHandles(material, target, ::plan) { _, _ -> error("unexpected wood trip") })
        }
        check(diamond, null)
        check(iron, pick)
        check(diamond, CraftStep(ironPick, 1))
        inventory[planks] = 2
        check(diamond, pick)
        inventory.clear()
        inventory[stick] = 2
        check(diamond, pick)
    }

    @Test
    fun cancelledChestNavigationEndsHandlePreparationButAnEmptyChestAllowsMining() = runBlocking {
        val pick = CraftStep(diamondPick, 1)
        val cancelled = ToolResult.cancelled("Navigation cancelled")
        val stop = prepareDiamondHandles(diamond, pick, ::plan) { _, _ ->
            ObtainTool.chestStop(cancelled, privateHelper = true)
        }
        assertEquals(cancelled.text, stop)
        val blocked = ToolResult.blocked("Stopped", "Avoid lava", ToolCodes.BLOCKED)
        assertEquals("Avoid lava", ObtainTool.chestStop(blocked, privateHelper = true))
        assertNull(ObtainTool.chestStop(ToolResult.failed("Empty", ToolCodes.MISSING_ITEM), privateHelper = true))
        assertNull(ObtainTool.chestStop(cancelled, privateHelper = false))
    }

    @Test
    fun woodTripMustClearTheRecipeShortfallBeforeDescending() = runBlocking {
        val pick = CraftStep(diamondPick, 1)
        val blocked = "Mining blocked by lava"
        assertEquals(blocked, prepareDiamondHandles(diamond, pick, ::plan) { _, _ -> blocked })
        val missing = prepareDiamondHandles(diamond, pick, ::plan) { _, _ -> null }
        assertTrue("oak_log" in requireNotNull(missing))
    }

    @Test
    fun keepsTheRouteBlockerEvenWhenMiningMadePartialProgress() = runBlocking {
        val reason = "Mining blocked by lava, approach from the other side"
        inventory[stick] = 2
        val blocker = runAcquisition(diamondPick, 1, ::held, { plan(diamondPick, it) }, { item, _, _ ->
            inventory[item] = held(item) + 1
            reason
        }, { error("must stop before crafting") })
        assertEquals(reason, blocker)
        assertEquals(1, held(diamond))
    }

    @Test
    fun apparentCraftSuccessWithoutInventoryGainStopsImmediately() = runBlocking {
        inventory[stick] = 2
        inventory[iron] = 3
        var calls = 0
        val blocker = runAcquisition(ironPick, 1, ::held, { plan(ironPick, it) }, { _, _, _ ->
            error("already have the ingredients")
        }, {
            calls++
            null
        })
        assertTrue(blocker.orEmpty().contains("inventory space"))
        assertEquals(1, calls)
    }
}
