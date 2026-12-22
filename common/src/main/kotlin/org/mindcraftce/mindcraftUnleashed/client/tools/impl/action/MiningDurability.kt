package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import kotlin.math.ceil

// warns when held tools can't last for the requested block count (tunneling not counted)
object MiningDurability {

    fun outlook(agent: Agent, blockName: String, count: Int): String? {
        if (count <= 0) return null
        val player = agent.client.player ?: return null
        agent.client.level ?: return null

        val id = Identifier.tryParse(blockName) ?: return null
        val block = BuiltInRegistries.BLOCK.getValue(id)
        if (block === Blocks.AIR && id.path != "air") return null
        val state = block.defaultBlockState()

        // soft blocks still drop by hand if the tool breaks
        if (!state.requiresCorrectToolForDrops()) return null

        val tools = MiningRequirements.selectable(player.inventory.nonEmptyStacks())
            .filter { it.isDamageableItem && it.isCorrectToolForDrops(state) && it.maxDamage > it.damageValue }
        if (tools.isEmpty()) return null
        val totalRemaining = tools.sumOf { it.maxDamage - it.damageValue }
        if (totalRemaining >= count) return null
        val best = tools.maxBy { it.maxDamage }
        val bestMax = best.maxDamage
        val toolCount = tools.size
        val bestToolName = best.itemId.path

        val shortfall = count - totalRemaining
        val moreNeeded = ceil(shortfall.toDouble() / bestMax).toInt()
        val plural = if (toolCount == 1) "tool" else "tools"
        return "Durability warning: your usable $plural have only ~$totalRemaining block-breaks left, " +
            "but you asked to mine $count $blockName. Craft about $moreNeeded more $bestToolName " +
            "(a fresh one lasts ~$bestMax blocks) first, or you'll run out after ~$totalRemaining."
    }
}
