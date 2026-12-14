package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionStrategy
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.Machines
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeIndex
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.client.world.idString

object RecipeTool : Tool {
    override val name = "recipe"
    override val description = "Look up how an item is made: its crafting recipe, furnace recipes, machine recipes " +
        "(from mod data and machine definitions), and the strategy obtain would use. Works with vanilla and modded items"
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to look up, like 'iron_pickaxe', 'crafting_table'")
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val itemName = args.stringArg("item") ?: return "No item specified"
        val itemId = ItemNames.resolve(itemName) ?: return "No item named '$itemName'"
        val data = RecipeIndex.data()
        val lines = mutableListOf<String>()
        if (CraftPlanner(agent.client).recipeFor(itemId) != null) lines += "Craft: " + agent.crafting.getRecipeInfo(itemId)
        data.cooking[itemId].orEmpty().forEach { c ->
            lines += "${c.type.substringAfter(':').replaceFirstChar { it.uppercase() }}: ${c.input.joinToString("/") { idString(it) }} -> x${c.count}"
        }
        data.processes[itemId].orEmpty().forEach { p ->
            val machine = Machines.get(p.machine)
            val blocks = machine?.let { " (${it.blocks.joinToString("/") { b -> idString(Identifier.parse(b)) }})" } ?: " (not loaded)"
            val inputs = p.inputs.joinToString(" + ") { "${it.count}x ${it.accepted.joinToString("/") { a -> idString(a) }}" }
            lines += "Machine ${p.machine}$blocks: $inputs -> x${p.count} [${p.source}]"
        }
        data.unhandled[itemId]?.let { types ->
            lines += "Made by ${types.joinToString(" / ")} recipes that no machine file or recipe parser makes usable, so obtain cannot run them"
        }
        val r = CraftPlanner(agent.client).resolve(itemId)
        val strategy = when (val s = r.strategy) {
            is AcquisitionStrategy.Craft -> "craft"
            is AcquisitionStrategy.Smelt -> "smelt ${s.input}"
            is AcquisitionStrategy.Process -> "process in ${s.machine.id}"
            is AcquisitionStrategy.Mine -> "mine ${s.blocks.joinToString("/")}"
            is AcquisitionStrategy.Hunt -> "hunt ${s.entities.joinToString("/")}"
            is AcquisitionStrategy.Farm -> "farm ${s.blocks.joinToString("/")}"
            is AcquisitionStrategy.Fish -> "fish"
            is AcquisitionStrategy.Interact -> s.description
            is AcquisitionStrategy.Scripted -> "run pack ${s.pack}'s script (${s.description})"
            is AcquisitionStrategy.Unobtainable -> s.reason
        }
        if (lines.isEmpty()) lines += "No recipe found for '${idString(itemId)}'"
        lines += "obtain would: $strategy [${r.source}]"
        return lines.joinToString("\n")
    }
}
