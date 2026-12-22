package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.BlockTags
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.skills.playerHandlerSlot

// checks isCorrectToolForDrops for gating, block tags are only for naming the tier in messages
object MiningRequirements {

    data class Result(val hardMessage: String?, val requiredTool: String?, val softHint: String?)

    private val ALLOW = Result(null, null, null)

    private class Lookup(val state: BlockState, val toolType: String?, val inventory: List<ItemStack>) {
        val hasSuitable get() = inventory.any { it.isCorrectToolForDrops(state) }
        val hasFaster get() = inventory.any { it.getDestroySpeed(state) > 1.0f }
        val requiredTool get() = requiredTool(state, toolType)
    }

    // Equipped and offhand items still count towards goals, but Baritone cannot select them.
    internal fun <T> selectable(stacks: List<IndexedValue<T>>): List<T> =
        stacks.filter { it.index in 0..35 }.map { it.value }

    private fun lookup(agent: Agent, blockName: String): Lookup? {
        agent.client.level ?: return null
        val player = agent.client.player ?: return null
        val id = Identifier.tryParse(blockName) ?: return null
        val block = BuiltInRegistries.BLOCK.getValue(id)
        if (block === Blocks.AIR) return null
        val state = block.defaultBlockState()
        return Lookup(state, toolType(state), selectable(player.inventory.nonEmptyStacks()))
    }

    // Baritone can select a hotbar tool, but may have inventory management disabled.
    internal fun backpackTool(speeds: Map<Int, Float>): Int? {
        if (speeds.keys.any { it in 0..8 }) return null
        return speeds.keys.filter { it in 9..35 }.maxByOrNull { speeds.getValue(it) }
    }

    internal suspend fun preparePickaxe(agent: Agent, targets: List<String> = emptyList()) {
        val client = agent.client
        val player = client.player ?: return
        onMainThread {
            val mode = client.gameMode ?: return@onMainThread
            if (client.singleplayerServer?.isPublished != false || mode.playerMode != GameType.SURVIVAL ||
                client.player !== player || !player.isAlive || player.containerMenu !== player.inventoryMenu ||
                !player.inventoryMenu.carried.isEmpty) return@onMainThread
            val rocks = targets.mapNotNull(Identifier::tryParse)
                .map { BuiltInRegistries.BLOCK.getValue(it).defaultBlockState() }
                .filter { it.`is`(BlockTags.MINEABLE_WITH_PICKAXE) }
                .ifEmpty { listOf(Blocks.STONE.defaultBlockState()) }
            val candidates = player.inventory.nonEmptyStacks()
                .filter { (_, stack) -> rocks.all { stack.isCorrectToolForDrops(it) } }
                .associate { (slot, stack) -> slot to stack.getDestroySpeed(rocks.first()) }
            val source = backpackTool(candidates) ?: return@onMainThread
            val slot = agent.inventoryOps.tempHotbarSlot(avoidSlot = player.inventory.selectedSlot)
            mode.handleContainerInput(player.inventoryMenu.containerId, playerHandlerSlot(source), slot, ContainerInput.SWAP, player)
        }
    }

    fun check(agent: Agent, blockName: String): Result {
        val l = lookup(agent, blockName) ?: return ALLOW
        if (l.state.requiresCorrectToolForDrops()) {
            if (l.hasSuitable) return ALLOW
            val req = l.requiredTool
            return Result(
                hardMessage = "Cannot mine $blockName: it needs ${aOrAn(req)} in the hotbar or main inventory " +
                    "to drop anything. Move one there or craft it first.",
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
