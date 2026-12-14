package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AcquisitionRegistryTest {

    private fun id(path: String) = Identifier.fromNamespaceAndPath("minecraft", path)

    private fun strategy(
        item: String,
        recipes: Set<String> = emptySet(),
        blocks: Set<String> = emptySet()
    ): AcquisitionStrategy = AcquisitionRegistry.strategyFor(
        id(item),
        hasRecipe = { it.path in recipes },
        blockExists = { it.path in blocks }
    )

    @Test
    fun waterBucketResolvesToInteract() {
        val s = strategy("water_bucket")
        assertTrue(s is AcquisitionStrategy.Interact)
    }

    @Test
    fun diamondResolvesToMiningOresDespiteDiamond() {
        val s = strategy("diamond", recipes = setOf("diamond"))
        assertTrue(s is AcquisitionStrategy.Mine)
        val mine = s as AcquisitionStrategy.Mine
        assertEquals(listOf("diamond_ore", "deepslate_diamond_ore"), mine.blocks)
        assertEquals(-59, mine.preferredY)
        assertEquals("iron_pickaxe", mine.requiredTier)
    }

    @Test
    fun testIronIngotResolvesToSmeltingRawIron() {
        val s = strategy("iron_ingot", recipes = setOf("iron_ingot"))
        assertEquals(AcquisitionStrategy.Smelt("raw_iron"), s)
    }

    @Test
    fun craftableItemResolvesToCraft() {
        val s = strategy("diamond_pickaxe", recipes = setOf("diamond_pickaxe"))
        assertTrue(s is AcquisitionStrategy.Craft)
    }

    @Test
    fun itemWithoutRecipe() {
        val s = strategy("diamond_pickaxe")
        assertTrue(s is AcquisitionStrategy.Unobtainable)
        assertTrue((s as AcquisitionStrategy.Unobtainable).reason.contains("diamond_pickaxe"))
    }

    @Test
    fun mobDropsResolveToHunting() {
        val s = strategy("string")
        assertTrue(s is AcquisitionStrategy.Hunt)
        assertEquals(listOf("spider", "cave_spider"), (s as AcquisitionStrategy.Hunt).entities)
    }

    @Test
    fun whiteWoolResolvesToShear() {
        val s = strategy("white_wool", recipes = setOf("white_wool"))
        assertTrue(s is AcquisitionStrategy.Hunt)
        val hunt = s as AcquisitionStrategy.Hunt
        assertEquals(listOf("sheep"), hunt.entities)
        assertTrue(hunt.preferShear)
    }

    @Test
    fun netherItemsCarryNetherDimensionRequirement() {
        val quartz = strategy("quartz")
        assertTrue(quartz is AcquisitionStrategy.Mine)
        assertEquals(RequiredDimension.NETHER, (quartz as AcquisitionStrategy.Mine).requiredDimension)

        val blazeRod = strategy("blaze_rod")
        assertTrue(blazeRod is AcquisitionStrategy.Hunt)
        assertEquals(RequiredDimension.NETHER, (blazeRod as AcquisitionStrategy.Hunt).requiredDimension)
    }

    @Test
    fun testOverworldStrategiesHaveNoDimensionRequirement() {
        val s = strategy("diamond")
        assertEquals(null, (s as AcquisitionStrategy.Mine).requiredDimension)
    }

    @Test
    fun wheatResolvesToFarmingDespiteHayBlock() {
        val s = strategy("wheat", recipes = setOf("wheat"))
        assertEquals(AcquisitionStrategy.Farm(listOf("wheat")), s)
    }

    @Test
    fun fieldCropsResolveToFarm() {
        assertEquals(listOf("carrots"), (strategy("carrot") as AcquisitionStrategy.Farm).blocks)
        assertEquals(listOf("potatoes"), (strategy("potato") as AcquisitionStrategy.Farm).blocks)
        assertEquals(listOf("beetroots"), (strategy("beetroot") as AcquisitionStrategy.Farm).blocks)
        assertEquals(listOf("melon"), (strategy("melon_slice") as AcquisitionStrategy.Mine).blocks)
        assertEquals(
            listOf("short_grass", "tall_grass"),
            (strategy("wheat_seeds") as AcquisitionStrategy.Mine).blocks
        )
    }

    @Test
    fun netherWartRequiresNetherDimension() {
        val s = strategy("nether_wart") as AcquisitionStrategy.Farm
        assertEquals(RequiredDimension.NETHER, s.requiredDimension)
    }

    @Test
    fun sameIdPlantsUseBlockExistsFallback() {
        for (plant in listOf("sugar_cane", "pumpkin", "cactus", "bamboo")) {
            val s = strategy(plant, blocks = setOf(plant))
            assertEquals(AcquisitionStrategy.Mine(listOf(plant)), s)
        }
    }

    @Test
    fun unobtainableLootItemsReportLootHint() {
        val s = strategy("saddle")
        assertTrue(s is AcquisitionStrategy.Unobtainable)
        assertTrue((s as AcquisitionStrategy.Unobtainable).reason.contains("loot"))
    }

    @Test
    fun netheriteScrapSmeltsFromAncientDebris() {
        assertEquals(AcquisitionStrategy.Smelt("ancient_debris"), strategy("netherite_scrap"))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("netherite_scrap")))
    }

    @Test
    fun netheriteGearPointsToSmithNetherite() {
        for (piece in listOf("netherite_pickaxe", "netherite_chestplate")) {
            val s = strategy(piece)
            assertTrue(s is AcquisitionStrategy.Unobtainable, piece)
            assertTrue((s as AcquisitionStrategy.Unobtainable).reason.contains("smithNetherite"), piece)
        }
        val template = strategy("netherite_upgrade_smithing_template")
        assertTrue((template as AcquisitionStrategy.Unobtainable).reason.contains("bastion"))
    }

    @Test
    fun testItemWithMatchingBlockIdFalls() {
        val s = strategy("oak_log", blocks = setOf("oak_log"))
        assertEquals(AcquisitionStrategy.Mine(listOf("oak_log")), s)
    }

    @Test
    fun testPlannerLeavesCoverSmeltMineHuntFarm() {
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("iron_ingot")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("diamond")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("water_bucket")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("string")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("white_wool")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("wheat")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("carrot")))
        assertFalse(AcquisitionRegistry.isPlannerLeaf(id("diamond_pickaxe")))
        assertFalse(AcquisitionRegistry.isPlannerLeaf(id("oak_planks")))
    }

    @Test
    fun cookedFoodSmeltsFromRawForm() {
        val s = AcquisitionRegistry.strategyFor(Identifier.parse("cooked_beef"), { true }, { false })
        assertEquals(AcquisitionStrategy.Smelt("beef"), s)
    }

    @Test
    fun rawFishResolveToFishing() {
        assertTrue(strategy("cod") is AcquisitionStrategy.Fish)
        assertTrue(strategy("salmon") is AcquisitionStrategy.Fish)
        assertEquals(AcquisitionStrategy.Smelt("cod"), strategy("cooked_cod"))
        assertEquals(AcquisitionStrategy.Smelt("salmon"), strategy("cooked_salmon"))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("cod")))
        assertFalse(AcquisitionRegistry.isPlannerLeaf(id("fishing_rod")))
    }
}
