package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.objectweb.asm.Opcodes
import java.nio.file.Path

class ModMapTest {
    private fun cls(
        name: String,
        sup: String? = "java.lang.Object",
        ifs: List<String> = emptyList(),
        access: Int = Opcodes.ACC_PUBLIC,
        methods: List<MethodInfo> = emptyList(),
    ) = name to ClassInfo(name, sup, ifs, access, null, emptyList(), methods, Path.of("."), name.replace('.', '/') + ".class")

    private val iface = Opcodes.ACC_PUBLIC or Opcodes.ACC_INTERFACE or Opcodes.ACC_ABSTRACT
    private val index = CodeIndex("m", "1.0", mapOf(
        cls("m.api.GridHost", null, access = iface),
        cls("m.api.PoweredHost", null, listOf("m.api.GridHost"), access = iface),
        cls("m.block.BaseBlock", "net.minecraft.world.level.block.Block", access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT),
        cls("m.block.MachineBlock", "m.block.BaseBlock"),
        cls("m.block.CableBlock", "m.block.BaseBlock"),
        cls("m.block.LampBlock", "m.block.BaseBlock"),
        cls(
            "m.be.BaseBE",
            "net.minecraft.world.level.block.entity.BlockEntity",
            listOf("m.api.PoweredHost"),
            access = Opcodes.ACC_PUBLIC or Opcodes.ACC_ABSTRACT,
        ),
        cls("m.be.MachineBE", "m.be.BaseBE"),
        cls("m.be.CableBE", "m.be.BaseBE"),
        cls("m.be.ChargerBE", "m.be.BaseBE"),
        cls("m.recipe.PressRecipe", ifs = listOf("net.minecraft.world.item.crafting.Recipe")),
        cls("m.recipe.FastPressRecipe", "m.recipe.PressRecipe"),
        cls(
            "m.init.Caps",
            methods = listOf(
                MethodInfo(
                    "register",
                    "()V",
                    Opcodes.ACC_STATIC,
                    emptyList(),
                    listOf(
                        MemberRef("net.neoforged.neoforge.capabilities.Capabilities\$EnergyStorage", "BLOCK", "L;"),
                        MemberRef("net.neoforged.neoforge.capabilities.Capabilities\$ItemHandler", "BLOCK", "L;"),
                    ),
                    emptyList(),
                    emptyList(),
                ),
            ),
        ),
    ))

    private val blocks = listOf(
        ModMap.Thing("m:machine", "m.block.MachineBlock", "m:machine", "m.be.MachineBE"),
        ModMap.Thing("m:cable", "m.block.CableBlock", "m:cable", "m.be.CableBE"),
        ModMap.Thing("m:charger", "m.block.LampBlock", "m:charger", "m.be.ChargerBE"),
        ModMap.Thing("m:lamp", "m.block.LampBlock"),
    )

    @Test
    fun assembleFindsSharedSystemsAndApis() {
        val map = ModMap.assemble(index, blocks, emptyList(), emptyList(), emptyList())
        val byCls = map.systems.associateBy { it.cls }
        assertEquals(listOf("m:cable", "m:charger", "m:lamp", "m:machine"), byCls.getValue("m.block.BaseBlock").members)
        assertEquals("abstract class", byCls.getValue("m.block.BaseBlock").kind)
        assertEquals(listOf("be:m:cable", "be:m:charger", "be:m:machine"), byCls.getValue("m.be.BaseBE").members)
        assertTrue("m.api.PoweredHost" !in byCls && "m.api.GridHost" !in byCls, map.systems.toString())
        assertEquals(listOf("m.api.GridHost", "m.api.PoweredHost"), byCls.getValue("m.be.BaseBE").also)
        assertEquals(listOf("energy (NeoForge)", "item handler (NeoForge)"), map.apis.map { it.name })
        assertEquals(13, map.classes)
        assertEquals(listOf("m.recipe.FastPressRecipe", "m.recipe.PressRecipe"), map.recipeClasses)
    }

    @Test
    fun observedMenusFromBlockScreenOrItemUse() {
        val cards = listOf(
            Card(
                "m:press",
                "m",
                "Press",
                kind = "block",
                facts = mapOf(
                    "observed.menuClass" to "m.PressMenu",
                    "observed.screen" to "Menu m:press \"Press\", 2 slots: 0 Slot",
                ),
            ),
            Card(
                "m:wand",
                "m",
                "Wand",
                facts = mapOf(
                    "observed.menuClass" to "m.WandMenu",
                    "observed.use" to "opens menu m:wand; goes on cooldown",
                ),
            ),
            Card("m:rod", "m", "Rod", facts = mapOf("observed.use" to "nothing visible happens")),
        )
        assertEquals(mapOf("m.PressMenu" to setOf("m:press"), "m.WandMenu" to setOf("m:wand")), ModMap.observedMenus(cards))
    }

    @Test
    fun describeFormatsSystemsApisAndBlockEntities() {
        val menus = listOf(ModMap.Menu("m.menu.MachineMenu", listOf("m.client.MachineScreen"), true, listOf("m:machine")))
        val d = ModMap.assemble(index, blocks, emptyList(), menus, emptyList()).describe()
        assertTrue(d.startsWith("Code map of m 1.0: 13 classes in m.be (4), m.block (4), m.api (2), m.recipe (2), m.init (1)."), d)
        assertTrue(d.contains("- abstract class m.block.BaseBlock: 4 - m:cable, m:charger, m:lamp, m:machine"), d)
        assertTrue(d.contains("Loader APIs it uses: energy (NeoForge) (1), item handler (NeoForge) (1)"), d)
        assertTrue(d.contains("- m.menu.MachineMenu = m:machine (syncs data); screen m.client.MachineScreen"), d)
        assertTrue(d.contains("- m:machine MachineBlock -> m.be.MachineBE"), d)
    }
}
