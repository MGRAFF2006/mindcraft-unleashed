package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AcquisitionChainTest {
    private fun id(s: String) = Identifier.parse(s)
    private val smoker = MachineDef(id = "minecraft:smoker", blocks = listOf("minecraft:smoker"), recipeTypes = listOf("minecraft:smoking"))

    private fun recipe(vararg ingredients: String, count: Int = 1) =
        CraftPlanner.Recipe(count, ingredients.map { CraftPlanner.Ingredient(setOf(id(it)), 1) })

    private class FakeView(
        val crafts: Map<Identifier, CraftPlanner.Recipe> = emptyMap(),
        val cooks: Map<Identifier, List<CookRecipe>> = emptyMap(),
        val procs: Map<Identifier, List<ProcessRecipe>> = emptyMap(),
        val tags: Map<Identifier, Set<Identifier>> = emptyMap(),
        val unrun: Map<Identifier, List<String>> = emptyMap(),
    ) : RecipeView {
        override fun craft(id: Identifier) = crafts[id]
        override fun cooking(id: Identifier) = cooks[id].orEmpty()
        override fun processes(id: Identifier) = procs[id].orEmpty()
        override fun tagsOf(id: Identifier) = tags[id].orEmpty()
        override fun unhandled(id: Identifier) = unrun[id].orEmpty()
    }

    private fun ctx(view: RecipeView, blocks: Set<String> = emptySet(), machines: List<MachineDef> = listOf(smoker)) =
        AcquisitionContext(view, { it.toString() in blocks }, { m -> machines.firstOrNull { it.id == m } })

    @AfterEach
    fun clear() {
        AcquisitionRegistry.unregisterOwner("test-own")
        AcquisitionRegistry.unregisterOwner("test-other")
        AcquisitionRegistry.unregisterOwner("test-tag")
    }

    @Test
    fun moddedIronIngot() {
        val s = AcquisitionRegistry.strategyFor(id("othermod:iron_ingot"), ctx(FakeView()))
        assertTrue(s is AcquisitionStrategy.Unobtainable, s.toString())
        assertTrue((s as AcquisitionStrategy.Unobtainable).reason.startsWith("othermod:iron_ingot"))
        assertEquals(AcquisitionStrategy.Smelt("raw_iron"), AcquisitionRegistry.strategyFor(id("minecraft:iron_ingot"), ctx(FakeView())))
        assertFalse(AcquisitionRegistry.isPlannerLeaf(id("othermod:diamond")))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(id("minecraft:diamond")))
    }

    @Test
    fun moddedBlockFallsBackToMining() {
        val s = AcquisitionRegistry.strategyFor(id("othermod:tin_ore"), ctx(FakeView(), blocks = setOf("othermod:tin_ore")))
        assertEquals(AcquisitionStrategy.Mine(listOf("othermod:tin_ore")), s)
    }

    @Test
    fun furnaceRecipeBeatsStorageReversingCraft() {
        val tin = id("othermod:tin_ingot")
        val nugget = id("othermod:tin_nugget")
        val view = FakeView(
            crafts = mapOf(tin to recipe("othermod:tin_nugget"), nugget to recipe("othermod:tin_ingot", count = 9)),
            cooks = mapOf(tin to listOf(CookRecipe(tin, 1, setOf(id("othermod:raw_tin")), "minecraft:smelting")))
        )
        assertEquals(AcquisitionStrategy.Smelt("othermod:raw_tin"), AcquisitionRegistry.strategyFor(tin, ctx(view)))
        assertTrue(AcquisitionRegistry.isPlannerLeaf(tin, ctx(view)))
        val gear = id("othermod:tin_gear")
        val view2 = FakeView(crafts = mapOf(gear to recipe("othermod:tin_ingot", "minecraft:stick")),
            cooks = mapOf(gear to listOf(CookRecipe(gear, 1, setOf(id("othermod:raw_tin")), "minecraft:smelting"))))
        assertEquals(AcquisitionStrategy.Craft, AcquisitionRegistry.strategyFor(gear, ctx(view2)))
    }

    @Test
    fun charcoalUsesTheLargestHeldFurnaceInputAndRefreshesBetweenPasses() {
        val charcoal = id("charcoal")
        val logs = setOf(id("oak_log"), id("birch_log"), id("mangrove_log"), id("stripped_spruce_wood"))
        val view = FakeView(cooks = mapOf(charcoal to listOf(
            CookRecipe(charcoal, 1, logs, "minecraft:smelting"),
            CookRecipe(charcoal, 1, setOf(id("jungle_log")), "minecraft:smoking")
        )))
        val inventory = mutableMapOf(id("oak_log") to 1, id("mangrove_log") to 8, id("jungle_log") to 24)
        val context = AcquisitionContext(view, { false }, inventory = { inventory })
        fun input() = AcquisitionRegistry.resolve(charcoal, context).strategy

        assertEquals(AcquisitionStrategy.Smelt("mangrove_log"), input())
        inventory.clear()
        inventory[id("stripped_spruce_wood")] = 2
        assertEquals(AcquisitionStrategy.Smelt("stripped_spruce_wood"), input())
        inventory.clear()
        assertEquals(AcquisitionStrategy.Smelt("oak_log"), input())
    }

    @Test
    fun charcoalWithoutRecipeDataUsesVanillaLogsButNeverNetherWood() {
        val inventory = mutableMapOf(id("crimson_stem") to 20, id("warped_hyphae") to 12, id("othermod:fake_log") to 4)
        val context = AcquisitionContext(FakeView(), { false }, inventory = { inventory })
        assertEquals(AcquisitionStrategy.Smelt("oak_log"), AcquisitionRegistry.strategyFor(id("charcoal"), context))
        inventory[id("mangrove_log")] = 1
        assertEquals(AcquisitionStrategy.Smelt("mangrove_log"), AcquisitionRegistry.strategyFor(id("charcoal"), context))
    }

    @Test
    fun ignoresToolRecyclingSmeltRecipes() {
        val nugget = id("minecraft:iron_nugget")
        val ingot = id("minecraft:iron_ingot")
        val recycling = CookRecipe(nugget, 1, (1..8).map { id("minecraft:iron_tool$it") }.toSet(), "minecraft:smelting")
        val view = FakeView(crafts = mapOf(nugget to recipe("minecraft:iron_ingot", count = 9), ingot to recipe("minecraft:iron_nugget")),
            cooks = mapOf(nugget to listOf(recycling)))
        assertEquals(AcquisitionStrategy.Craft, AcquisitionRegistry.strategyFor(nugget, ctx(view)))
    }

    @Test
    fun unhandledMachineRecipeReportsMissingMachineType() {
        val printed = id("ae2:printed_silicon")
        val s = AcquisitionRegistry.strategyFor(printed, ctx(FakeView(unrun = mapOf(printed to listOf("ae2:inscriber")))))
        val reason = (s as AcquisitionStrategy.Unobtainable).reason
        assertTrue("made by ae2:inscriber recipes" in reason, reason)
        assertTrue("mindcraft/mods/ae2/machines/" in reason, reason)
        assertFalse("chest loot" in reason, reason)
    }

    @Test
    fun machineRecipeResolvesToProcess() {
        val beef = id("othermod:smoked_thing")
        val proc = ProcessRecipe(beef, 1, listOf(ProcessInput(setOf(id("othermod:thing")), 1)), "minecraft:smoker", "minecraft:smoking")
        val s = AcquisitionRegistry.strategyFor(beef, ctx(FakeView(procs = mapOf(beef to listOf(proc)))))
        assertEquals(AcquisitionStrategy.Process(proc, smoker), s)
        val none = AcquisitionRegistry.strategyFor(beef, ctx(FakeView(procs = mapOf(beef to listOf(proc))), machines = emptyList()))
        assertTrue(none is AcquisitionStrategy.Unobtainable)
    }

    @Test
    fun testOwnNamespaceProvidersBeatBuiltIns() {
        val proc = ProcessRecipe(id("minecraft:cooked_beef"), 1, listOf(ProcessInput(setOf(id("minecraft:beef")), 1)), "minecraft:smoker", "machine minecraft:smoker", explicit = true)
        val view = FakeView(procs = mapOf(id("minecraft:cooked_beef") to listOf(proc)))
        AcquisitionRegistry.register(MachineRecipeProvider("test-other", null, setOf("minecraft:smoker")))
        assertEquals(AcquisitionStrategy.Smelt("beef"), AcquisitionRegistry.strategyFor(id("minecraft:cooked_beef"), ctx(view)))
        val other = AcquisitionRegistry.resolve(id("minecraft:saddle"), ctx(view))
        assertEquals("none", other.source)
        AcquisitionRegistry.register(MachineRecipeProvider("test-own", "minecraft", setOf("minecraft:smoker")))
        val r = AcquisitionRegistry.resolve(id("minecraft:cooked_beef"), ctx(view))
        assertEquals(AcquisitionStrategy.Process(proc, smoker), r.strategy)
        assertEquals("test-own", r.source)
    }

    @Test
    fun keyedTagProviderOverridesRecipeIndexUntil() {
        val brass = id("create:brass_ingot")
        val view = FakeView(crafts = mapOf(brass to recipe("create:brass_nugget", "minecraft:stick")),
            tags = mapOf(brass to setOf(id("c:ingots/brass"))))
        assertEquals(AcquisitionStrategy.Craft, AcquisitionRegistry.strategyFor(brass, ctx(view)))
        val hint = AcquisitionStrategy.Unobtainable("ask the pack")
        AcquisitionRegistry.register(KeyedProvider("test-tag", null, emptyMap(), mapOf(id("c:ingots/brass") to { _ -> hint })))
        val r = AcquisitionRegistry.resolve(brass, ctx(view))
        assertEquals(hint, r.strategy)
        assertEquals("test-tag", r.source)
        AcquisitionRegistry.unregisterOwner("test-tag")
        assertEquals(AcquisitionStrategy.Craft, AcquisitionRegistry.strategyFor(brass, ctx(view)))
    }
}
