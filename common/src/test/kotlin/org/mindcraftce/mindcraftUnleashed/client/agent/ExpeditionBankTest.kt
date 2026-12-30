package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.ExpeditionBank.Deposit
import org.mindcraftce.mindcraftUnleashed.client.agent.ExpeditionBank.Stack
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos

class ExpeditionBankTest {
    private val bank = ExpeditionBank()
    private val diamonds = Stack(31, "diamond", 8)
    private val gold = Stack(35, "gold_ingot", 5)
    private val emeralds = Stack(40, "emerald", 11)

    @Test fun ambiguousMissionsDoNotPermitBanking() {
        for (text in listOf("Craft powered rails", "make a clock", "Rüstung bauen", "Gather iron and gold"))
            assertFalse(bank.recognized(text))
        assertTrue(bank.recognized("Mine coal"))
        assertTrue(bank.recognized("Obtain full enchanted diamond equipment in survival."))
    }

    @Test fun onlyPlainMaterialsCanLeaveTheBagAndThePickaxeReserveStays() {
        val bag = listOf(diamonds, gold, emeralds, Stack(28, "diamond_pickaxe", 1),
            Stack(42, "golden_apple", 6), Stack(49, "mod:diamond", 9), Stack(52, "iron_ingot", 32))
        assertEquals(listOf(Deposit(diamonds, 3), Deposit(gold, 0), Deposit(emeralds, 0)),
            bank.plan(bag, "Explore a cave"))
        assertTrue(bank.plan(listOf(diamonds.copy(count = 3)), "Mine coal").isEmpty())
    }

    @Test fun countsSplitDiamondStacksWithoutMovingMoreThanOneStack() {
        val small = Stack(29, "diamond", 2)
        assertEquals(listOf(Deposit(diamonds, 1)), bank.plan(listOf(small, diamonds), "Mine coal"))
        val large = Stack(29, "diamond", 42)
        assertEquals(listOf(Deposit(large, 0)), bank.plan(listOf(large, diamonds), "Mine coal"))
    }

    @Test fun reservesGoalMaterialsAndTradingSupplies() {
        val bag = listOf(diamonds, gold, emeralds)
        assertEquals(listOf(Deposit(emeralds, 0)), bank.plan(bag, "Get a diamond_sword and barter with piglins"))
        assertEquals(listOf(Deposit(gold, 0)), bank.plan(bag, "Verzaubere die Diamantrüstung und sammle Smaragde"))
        assertTrue(bank.plan(bag, "Enchant a sword, trade with villagers and obtain gold_ingot").isEmpty())
    }

    @Test fun homeProximityAloneNeverAuthorizesAChest() {
        val world = WorldMemory()
        val here = WorldPos(5, 65, 1)
        world.setHome(pos = here)
        val chest = world.recordContainer(WorldPos(7, 65, 1), emptyMap())
        assertFalse(bank.eligible(chest, here, confirmed = false))
        assertTrue(bank.eligible(chest, here, confirmed = true))
        for (ownership in ContainerOwnership.entries - ContainerOwnership.OWN)
            assertFalse(bank.eligible(chest.copy(ownership = ownership), here, confirmed = true))
        assertFalse(bank.eligible(chest.copy(blockType = "trapped_chest"), here, confirmed = true))
        assertFalse(bank.eligible(chest, here.copy(y = 70), confirmed = true))
        assertFalse(bank.eligible(chest, here.copy(dimension = WorldPos.THE_NETHER), confirmed = true))
    }
}
