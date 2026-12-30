package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

// target drops vs stuff dug while tunneling
object MiningOutcome {

    // non-silk-touch drops that aren't the block's own item
    private val EXTRA_DROPS: Map<String, List<String>> = mapOf(
        "stone" to listOf("cobblestone"),
        "deepslate" to listOf("cobbled_deepslate"),
        "grass_block" to listOf("dirt"),
        "coal_ore" to listOf("coal"),
        "deepslate_coal_ore" to listOf("coal"),
        "iron_ore" to listOf("raw_iron"),
        "deepslate_iron_ore" to listOf("raw_iron"),
        "copper_ore" to listOf("raw_copper"),
        "deepslate_copper_ore" to listOf("raw_copper"),
        "gold_ore" to listOf("raw_gold"),
        "deepslate_gold_ore" to listOf("raw_gold"),
        "nether_gold_ore" to listOf("gold_nugget"),
        "diamond_ore" to listOf("diamond"),
        "deepslate_diamond_ore" to listOf("diamond"),
        "emerald_ore" to listOf("emerald"),
        "deepslate_emerald_ore" to listOf("emerald"),
        "lapis_ore" to listOf("lapis_lazuli"),
        "deepslate_lapis_ore" to listOf("lapis_lazuli"),
        "redstone_ore" to listOf("redstone"),
        "deepslate_redstone_ore" to listOf("redstone"),
        "nether_quartz_ore" to listOf("quartz"),
        "gravel" to listOf("flint"),
        "clay" to listOf("clay_ball"),
        "glowstone" to listOf("glowstone_dust"),
        "sea_lantern" to listOf("prismarine_crystals"),
    )

    private fun expectedDrops(blockName: String): Set<Identifier> {
        val norm = blockName.removePrefix("minecraft:")
        // For these crops asItem() returns the seeds, which can drop before maturity.
        when (norm) {
            "wheat" -> return setOf(Identifier.parse("wheat"))
            "beetroots" -> return setOf(Identifier.parse("beetroot"))
        }
        val blockId = runCatching { Identifier.parse(norm) }.getOrNull() ?: return emptySet()
        val block = BuiltInRegistries.BLOCK.getValue(blockId)
        if (block === Blocks.AIR && norm != "air") return emptySet()

        val ids = mutableSetOf<Identifier>()
        block.asItem().takeIf { it !== Items.AIR }?.let { ids.add(BuiltInRegistries.ITEM.getKey(it)) }
        EXTRA_DROPS[norm]?.forEach { ids.add(Identifier.parse(it)) }
        return ids
    }

    fun dropsOf(blockNames: List<String>): Set<Identifier> = blockNames.flatMap { expectedDrops(it) }.toSet()

    fun knowsDrops(blockNames: List<String>): Boolean =
        blockNames.isNotEmpty() && blockNames.all { expectedDrops(it).isNotEmpty() }

    fun targetGain(blockNames: List<String>, diff: Map<Identifier, Int>): Int {
        val expected = dropsOf(blockNames)
        if (expected.isEmpty()) return 0
        return diff.entries.filter { it.value > 0 && it.key in expected }.sumOf { it.value }
    }

    fun zeroTargetMessage(label: String, collateral: String, timedOut: Boolean): String {
        val lead = if (timedOut)
            "Mining $label timed out and collected 0 of it"
        else
            "Finished mining $label but collected 0 of it"
        val base = "$lead: only broke collateral blocks ($collateral). The $label is unreachable from here " +
            "(across lava, walled off, or already destroyed). Do NOT repeat this same mine: pick a different " +
            "vein/location, approach from another side, or clear/bridge a route first."
        return if (label.removePrefix("minecraft:") == "obsidian")
            "$base Note: natural obsidian is a thin crust on a lava lake and usually can't be mined directly; " +
                "call obtain(item=\"obsidian\", count=...) to safely cast and mine obsidian in a mold instead of manually pouring water over a lava pool."
        else base
    }

    fun describe(
        label: String,
        result: PathResult,
        got: Int,
        knowsDrops: Boolean,
        gains: String,
        hazard: String? = null,
        failure: (PathResult) -> ToolResult,
    ): ToolResult = when (result) {
        PathResult.SUCCESS -> when {
            got > 0 -> ToolResult.ok("Mined from $label: $gains")
            gains == "nothing" -> failure(PathResult.FAILED)
            knowsDrops -> ToolResult.failed(zeroTargetMessage(label, gains, timedOut = false), ToolCodes.NO_TARGET_DROPS)
            else -> ToolResult.ok("Mined from $label: $gains")
        }
        PathResult.TIMEOUT -> when {
            got > 0 -> ToolResult.partial("Mining timed out ($gains so far)", ToolCodes.TIMEOUT)
            gains == "nothing" -> failure(PathResult.TIMEOUT)
            knowsDrops -> ToolResult.failed(zeroTargetMessage(label, gains, timedOut = true), ToolCodes.NO_TARGET_DROPS)
            else -> ToolResult.partial("Mining timed out ($gains so far)", ToolCodes.TIMEOUT)
        }
        PathResult.FAILED -> if (got > 0) ToolResult.partial("Mining route failed ($gains so far)", ToolCodes.INCOMPLETE)
            else failure(PathResult.FAILED)
        PathResult.CANCELLED -> interrupted(label, got, gains, hazard)
        PathResult.TOO_FAR -> if (got > 0) {
            val stop = failure(PathResult.TOO_FAR)
            ToolResult.partial("Mined $gains, then ${stop.text.replaceFirstChar { it.lowercase() }}", ToolCodes.TOO_FAR)
        } else failure(PathResult.TOO_FAR)
        PathResult.NO_BARITONE -> ToolResult.failed("Baritone not available", ToolCodes.NO_BARITONE)
    }

    internal fun pickupStop(label: String, got: Int, gains: String, pickup: ToolResult?): ToolResult? = when {
        pickup == null -> null
        pickup.status == ToolStatus.CANCELLED -> interrupted(label, got, gains, null)
        pickup.code == ToolCodes.BLOCKED -> interrupted(label, got, gains, pickup.blocker ?: pickup.text)
        pickup.status == ToolStatus.BLOCKED && got == 0 -> pickup
        else -> null
    }

    internal fun interrupted(label: String, got: Int, gains: String, hazard: String?): ToolResult = when {
        hazard == null -> ToolResult.cancelled("Mining cancelled ($gains so far)")
        got > 0 -> ToolResult.partial("Mining $label stopped ($gains so far). $hazard", ToolCodes.BLOCKED)
        else -> ToolResult.blocked("Mining $label blocked ($gains so far). $hazard", hazard, ToolCodes.BLOCKED)
    }
}
