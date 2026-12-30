package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.resources.Identifier
import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.world.invalidBlock
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object ExploreTool : TypedTool {
    override val name = "explore"
    override val description = "Explore in a direction from the current position: travels up to ~200 blocks on a straight heading (also across water). " +
        "Pass findBlock or findEntity to stop the moment that block/entity comes into view while walking, instead of walking the whole leg."
    override val parameters = listOf(
        ToolParameter("direction", "string", "Direction to explore",
            required = false, enum = listOf("north", "south", "east", "west", "random")),
        ToolParameter("findBlock", "string", "If set, stop as soon as this block is found nearby while walking, like 'diamond_ore'", required = false),
        ToolParameter("findEntity", "string", "Stop at any matching entity, e.g. 'cow,pig,sheep'", required = false)
    )
    override val isAction = true
    override val timeoutMs = 130_000L

    // mid walk scans run on the render thread ~once a sec so keep the radius small
    private const val SCAN_BLOCK_RADIUS = 32
    private const val SCAN_ENTITY_RADIUS = 48.0
    private const val MIN_PROGRESS_BLOCKS = 8.0

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        if (!agent.navigation.isAvailable) return ToolResult.failed("Exploring requires Baritone", ToolCodes.NO_BARITONE)

        val direction = args.stringArg("direction")?.lowercase()
            ?.takeIf { it in setOf("north", "south", "east", "west", "random") } ?: "random"
        val findBlock = args.stringArg("findBlock")?.takeIf { it.isNotBlank() }
        val targets = args.listArg("findEntity").orEmpty()
        if (targets.isEmpty() && args["findEntity"] != null && args.stringArg("findEntity")?.isBlank() != true)
            return ToolResult.failed("Provide an entity name or comma-separated names.", ToolCodes.BAD_ARGS)
        fun sightingAt(radius: Double) = entitySighting(targets) { name ->
            agent.worldReader.findNearestEntity(name, radius)?.blockPosition()
        }

        findBlock?.let { invalidBlock(it) }?.let { return ToolResult.failed(it, ToolCodes.BAD_ARGS) }
        val pos = player.blockPosition()
        if (findBlock != null && agent.inventoryOps.privateSurvivalHelper()) {
            airSearch(findBlock, pos.y)?.let { return it }
        }
        if (targets.isNotEmpty()) {
            onMainThread { sightingAt(SCAN_ENTITY_RADIUS) }?.let { return ToolResult.ok(sighting(it, pos, pos)) }
            if (findBlock == null) HuntEntityTool.surfaceHint(agent, targets)?.let { return it }
        }
        val offset = 200
        val (targetX, targetZ) = when (direction) {
            "north" -> pos.x to (pos.z - offset)
            "south" -> pos.x to (pos.z + offset)
            "east" -> (pos.x + offset) to pos.z
            "west" -> (pos.x - offset) to pos.z
            else -> (pos.x + (-offset..offset).random()) to (pos.z + (-offset..offset).random())
        }

        val startMs = System.currentTimeMillis()
        val blockId = findBlock?.let { Identifier.parse(it) }
        if (blockId != null) ObtainTool.lavaTravelBlocker(agent, blockId)?.let { return it }
        val nav = if (findBlock == null && targets.isEmpty()) agent.navigation.exploreOutcome(targetX, targetZ)
        else agent.navigation.exploreUntilFoundOutcome(targetX, targetZ) {
            sightingAt(SCAN_ENTITY_RADIUS) != null ||
                (blockId != null && agent.worldReader.findNearestBlock(blockId, SCAN_BLOCK_RADIUS) != null)
        }
        val result = nav.result
        if (result == PathResult.CANCELLED) {
            return agent.navigation.failureResult(result, "the $direction route", nav.cause)
        }
        if (result == PathResult.NO_BARITONE) return ToolResult.failed("Baritone not available", ToolCodes.NO_BARITONE)

        // ask again after the walk for the exact pos (the scan flag doesn't come back)
        val end = (agent.client.player ?: player).blockPosition()
        val found = onMainThread {
            val entity = sightingAt(SCAN_ENTITY_RADIUS + 16)
            when {
                entity != null -> entity
                blockId != null -> agent.worldReader.findNearestBlock(blockId, SCAN_BLOCK_RADIUS + 16)
                    ?.let { "$findBlock at (${it.toShortString()})" }
                else -> null
            }
        }
        if (found != null) return ToolResult.ok(sighting(found, pos, end))
        return outcome(direction, (listOfNotNull(findBlock) + targets).joinToString("/").ifEmpty { null }, result,
            pos.x to pos.z, end.x to end.z, targetX to targetZ, (System.currentTimeMillis() - startMs) / 1000,
            agent.navigation.maxTravelBlocks, "(${end.x}, ${end.y}, ${end.z})")
    }

    // Air beside the player immediately satisfies the block scan without moving.
    internal fun airSearch(name: String, y: Int): ToolResult? {
        if (name.removePrefix("minecraft:") !in setOf("air", "cave_air", "void_air")) return null
        val hint = if (y < 54) "To climb, try goToYLevel(y=${y + 8}) if safe and verify the new Y. " +
            "If blocked, report the obstruction with taskBlocked." else
            "To look for an exit, follow a visible passage or explore without findBlock."
        return ToolResult.blocked("Nearby air does not show a route out. $hint",
            "Air is not an exploration destination. $hint", ToolCodes.NO_PROGRESS)
    }

    internal fun entitySighting(names: List<String>, locate: (String) -> BlockPos?): String? =
        names.firstNotNullOfOrNull { name -> locate(name)?.let { "$name at (${it.toShortString()})" } }

    internal fun sighting(found: String, start: BlockPos, end: BlockPos): String {
        val moved = Math.hypot((end.x - start.x).toDouble(), (end.z - start.z).toDouble()).toInt()
        return "Found $found. You are at (${end.toShortString()}). Horizontal displacement: $moved blocks."
    }

    // judge a leg with nothing found by real progress toward the heading, not baritone's exit code
    internal fun outcome(
        direction: String, target: String?, result: PathResult,
        start: Pair<Int, Int>, end: Pair<Int, Int>, goal: Pair<Int, Int>,
        seconds: Long, travelLimit: Int, at: String
    ): ToolResult {
        fun dist(a: Pair<Int, Int>, b: Pair<Int, Int>) = Math.hypot((a.first - b.first).toDouble(), (a.second - b.second).toDouble())
        val gained = dist(start, goal) - dist(end, goal)
        val moved = dist(start, end).toInt()
        val none = target?.let { " but found no $it" } ?: ""
        if (gained < MIN_PROGRESS_BLOCKS) {
            val text = "Could not explore $direction: no progress from $at (moved $moved blocks in ${seconds}s). The way $direction is blocked " +
                "(walled in, enclosed water, or blocks I may not break). Exploring $direction again won't help: try another direction, " +
                "or dig, bridge or pillar out first."
            return ToolResult.blocked(text, "explore $direction makes no progress from $at", ToolCodes.NO_PROGRESS)
        }
        return when {
            result == PathResult.TOO_FAR -> ToolResult.ok("Explored $direction up to the $travelLimit-block travel limit, now at $at$none", ToolCodes.TOO_FAR)
            dist(end, goal) <= 4 -> ToolResult.ok("Explored $direction ${gained.toInt()} blocks to $at$none")
            else -> ToolResult.partial("Explored $direction ${gained.toInt()} blocks to $at$none, then stopped making progress " +
                "(blocked or no path further $direction)", if (result == PathResult.TIMEOUT) ToolCodes.NO_PROGRESS else ToolCodes.INCOMPLETE)
        }
    }
}
