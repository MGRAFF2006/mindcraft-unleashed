package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.BlockTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks

// checks isCorrectToolForDrops for gating, block tags are only for naming the tier in messages
object MiningRequirements {

    data class Result(val hardMessage: String?, val requiredTool: String?, val softHint: String?)

    private val ALLOW = Result(null, null, null)

    private class Lookup(val state: BlockState, val toolType: String?, val inventory: List<ItemStack>) {
        val hasSuitable get() = inventory.any { it.isCorrectToolForDrops(state) }
        val hasFaster get() = inventory.any { it.getDestroySpeed(state) > 1.0f }
        val requiredTool get() = requiredTool(state, toolType)
    }

    private fun lookup(agent: Agent, blockName: String): Lookup? {
        agent.client.level ?: return null
        val player = agent.client.player ?: return null
        val id = Identifier.tryParse(blockName) ?: return null
        val block = BuiltInRegistries.BLOCK.getValue(id)
        if (block === Blocks.AIR) return null
        val state = block.defaultBlockState()
        return Lookup(state, toolType(state), player.inventory.nonEmptyStacks().map { it.value })
    }

    fun check(agent: Agent, blockName: String): Result {
        val l = lookup(agent, blockName) ?: return ALLOW
        if (l.state.requiresCorrectToolForDrops()) {
            if (l.hasSuitable) return ALLOW // baritone equips it
            val req = l.requiredTool
            return Result(
                hardMessage = "Cannot mine $blockName: it needs ${aOrAn(req)} to drop anything, and yours isn't " +
                    "good enough. Mining it now would just destroy the block for no drops. Get or craft ${aOrAn(req)} first.",
                requiredTool = req,
                softHint = null
            )
        }
        if (l.toolType != null && !l.hasFaster) {
            return Result(null, null,
                "mining $blockName by hand is slow; ${aOrAn(l.toolType)} would be much faster (it still drops without one)")
        }
        return ALLOW
    }

    fun describeForSearch(agent: Agent, blockName: String): String? {
        val l = lookup(agent, blockName) ?: return null
        if (l.state.requiresCorrectToolForDrops()) {
            val req = l.requiredTool
            return if (l.hasSuitable) "needs ${aOrAn(req)} to drop anything (you have a suitable tool)"
            else "needs ${aOrAn(req)} to drop anything (you do NOT have one yet; mining it without one only destroys the block)"
        }
        val type = l.toolType ?: return null
        return if (l.hasFaster) "drops by hand; ${aOrAn(type)} (you have one) is faster"
        else "drops by hand, but slowly (${aOrAn(type)} would be much faster)"
    }

    private fun toolType(state: BlockState): String? = when {
        state.`is`(BlockTags.MINEABLE_WITH_PICKAXE) -> "pickaxe"
        state.`is`(BlockTags.MINEABLE_WITH_AXE) -> "axe"
        state.`is`(BlockTags.MINEABLE_WITH_SHOVEL) -> "shovel"
        state.`is`(BlockTags.MINEABLE_WITH_HOE) -> "hoe"
        else -> null
    }

    private fun requiredTool(state: BlockState, toolType: String?): String {
        val type = toolType ?: "tool"
        val tier = when {
            state.`is`(BlockTags.NEEDS_DIAMOND_TOOL) -> "diamond or netherite"
            state.`is`(BlockTags.NEEDS_IRON_TOOL) -> "iron, diamond or netherite"
            state.`is`(BlockTags.NEEDS_STONE_TOOL) -> "stone, iron, diamond or netherite"
            else -> null
        }
        return if (tier == null) type else "$tier $type"
    }

    private fun aOrAn(phrase: String): String =
        if (phrase.trimStart().firstOrNull()?.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "an $phrase" else "a $phrase"
}
