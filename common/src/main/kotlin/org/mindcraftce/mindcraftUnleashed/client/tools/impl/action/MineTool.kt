package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.world.invalidBlock
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.LiquidBlock
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import org.mindcraftce.mindcraftUnleashed.client.skills.CreativeSupply
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.FuelPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.ObsidianTier
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.PlacedBlocks
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg

object MineTool : TypedTool {
    override val name = "mine"
    override val description = "Mine blocks using Baritone: finds, paths to, and breaks them. Pass one " +
        "block, or a comma-separated list to mine any of several related types (like 'iron_ore,deepslate_iron_ore')"
    override val parameters = listOf(
        ToolParameter("block", "string", "Block type to mine, like 'diamond_ore', 'oak_log'; or a " +
            "comma-separated list, like 'iron_ore,deepslate_iron_ore'"),
        ToolParameter("count", "integer", "Number of blocks to mine"),
        ToolParameter("breakPlaced", "boolean", "Also break blocks you placed yourself this session (default false: " +
            "your own builds are left standing)", required = false),
    )
    override val isAction = true
    override val timeoutMs = 310_000L

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val asked = args.listArg("block") ?: return ToolResult.failed("No block type provided", ToolCodes.BAD_ARGS)
        val isBlock = { name: String -> runCatching { BuiltInRegistries.BLOCK.containsKey(Identifier.parse(name)) }.getOrDefault(false) }
        val blocks = sourceBlocks(asked, isBlock)
        blocks.firstNotNullOfOrNull { invalidBlock(it) }?.let { return ToolResult.failed(it, ToolCodes.BAD_ARGS) }
        val result = mine(agent, blocks, args.intArg("count") ?: 1, args.boolArg("breakPlaced"))
        val mapped = asked.filter { sourceBlocks(listOf(it), isBlock) != listOf(it) }
        return if (mapped.isEmpty()) result
            else result.mapText { "(${mapped.joinToString(", ")} comes from mining ${blocks.joinToString("/")}) $it" }
    }

    // Baritone can path to a liquid even though the block will never drop an item.
    internal fun fluidTarget(blocks: List<String>): String? =
        blocks.firstOrNull { name ->
            val id = Identifier.tryParse(name)
            id?.namespace == Identifier.DEFAULT_NAMESPACE && (id.path == "lava" || id.path == "water")
        }

    // A worker can fall back to direct mining after obtain refuses a lava trip.
    internal suspend fun obsidianBlocker(blocks: List<String>, check: suspend (Identifier) -> String?): ToolResult? {
        val obsidian = blocks.firstNotNullOfOrNull { name ->
            Identifier.tryParse(name)?.takeIf { it.namespace == Identifier.DEFAULT_NAMESPACE && it.path == "obsidian" }
        } ?: return null
        val reason = check(obsidian) ?: return null
        return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
    }

    internal fun logTargets(blocks: List<String>): Set<Identifier> {
        val targets = mutableSetOf<Identifier>()
        for (name in blocks) {
            val id = Identifier.tryParse(name) ?: return emptySet()
            if (id.namespace != "minecraft" || id.path !in FuelPolicy.burnableLogs) return emptySet()
            targets += id
        }
        return targets
    }

    internal fun logAdvice(
        logs: Set<Identifier>, hasRoom: (Identifier) -> Boolean, loose: () -> Boolean,
    ): String? {
        if (logs.isEmpty() || logs.any(hasRoom)) return null
        val next = if (loose()) " Then collect(radius=8) for the loose logs before mining again." else ""
        return "Inventory full. Stash spare blocks or use drop(junk=true) on safe open ground.$next"
    }

    private suspend fun logRoom(agent: Agent, logs: Set<Identifier>): String? = onMainThread {
        if (!agent.activeSurvivalHelper()) return@onMainThread null
        val player = agent.client.player ?: return@onMainThread null
        val world = agent.client.level ?: return@onMainThread null
        logAdvice(logs, { PickupRoutes.hasRoom(player, BuiltInRegistries.ITEM.getValue(it).defaultInstance) }) {
            world.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(DROP_RADIUS)).any {
                it.isAlive && agent.worldReader.canSee(it) && BuiltInRegistries.ITEM.getKey(it.item.item) in logs &&
                    it.distanceToSqr(player) <= DROP_RADIUS * DROP_RADIUS
            }
        }
    }

    internal fun diamondTargets(blocks: List<String>): Boolean = blocks.isNotEmpty() && blocks.all { name ->
        val id = Identifier.tryParse(name)
        id?.namespace == "minecraft" && (id.path == "diamond_ore" || id.path == "deepslate_diamond_ore")
    }

    internal fun diamondAdvice(loose: Boolean, roomForOre: Boolean, singleTable: Boolean): String? {
        // With Silk Touch an ore stack can accept a block even when gems would not fit.
        if (!loose && roomForOre) return null
        val reason = if (loose) "Loose diamonds nearby cannot fit. Free a slot and collect(radius=8) before mining again."
            else "Inventory full. Free a slot before mining diamonds."
        val advice = if (singleTable) " If safe, use placeBlock(block=crafting_table) beside you."
            else " Stash spare blocks or use drop(junk=true) on safe open ground."
        return reason + advice
    }

    private suspend fun diamondRoom(agent: Agent, blocks: List<String>): String? = onMainThread {
        if (!agent.activeSurvivalHelper()) return@onMainThread null
        val player = agent.client.player ?: return@onMainThread null
        val world = agent.client.level ?: return@onMainThread null
        if (PickupRoutes.hasRoom(player, Items.DIAMOND.defaultInstance)) return@onMainThread null
        val loose = world.getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(DROP_RADIUS)).any {
            it.isAlive && agent.worldReader.canSee(it) && it.item.item == Items.DIAMOND && it.distanceToSqr(player) <= DROP_RADIUS * DROP_RADIUS
        }
        val roomForOre = blocks.any {
            val ore = BuiltInRegistries.ITEM.getValue(Identifier.parse(it))
            PickupRoutes.hasRoom(player, ore.defaultInstance)
        }
        val table = (0..35).map { player.inventory.getItem(it) }.singleOrNull { it.item == Items.CRAFTING_TABLE }
        diamondAdvice(loose, roomForOre, table != null && table.count == 1 && table.componentsPatch.isEmpty)
    }

    // item drop name -> source blocks when it's not a block (or is its own source, like cobblestone)
    internal fun sourceBlocks(names: List<String>, isBlock: (String) -> Boolean): List<String> =
        names.flatMap { name ->
            val bare = name.removePrefix("minecraft:")
            val sources = AcquisitionRegistry.MINE_SOURCES[bare]?.blocks
            if (sources != null && (!isBlock(bare) || bare in sources)) sources else listOf(name)
        }.distinct()

    internal suspend fun mine(agent: Agent, blockNames: List<String>, count: Int, breakPlaced: Boolean = false): ToolResult {
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        if (!agent.navigation.isAvailable) return ToolResult.failed("Mining requires Baritone", ToolCodes.NO_BARITONE)
        if (CreativeSupply.available(agent.client)) return mineTargeted(agent, blockNames, count, breakPlaced, creative = true)

        fluidTarget(blockNames)?.let { fluid ->
            if (onMainThread { agent.activeSurvivalHelper() }) {
                val reason = "$fluid cannot be mined. Use a bucket for fluids. For obsidian use obtain with the total you need."
                return ToolResult.failed(reason, ToolCodes.BAD_ARGS)
            }
            // Single-stepping leaves the dashboard paused. A mixed request can list water first.
            for (name in blockNames) {
                val id = Identifier.tryParse(name) ?: continue
                if (id.path == "lava") ObtainTool.lavaTravelBlocker(agent, id)?.let { return it }
            }
        }
        obsidianBlocker(blockNames) { id ->
            ObtainTool.pickupBlocker(agent, id, helperOnly = true)
        }?.let { return it }
        val checks = blockNames.associateWith { MiningRequirements.check(agent, it) }
        val blocked = blockNames.filter { checks.getValue(it).requiredTool != null }
        if (blocked.size == 1 && blockNames.size == 1)
            return ToolResult.failed(checks.getValue(blocked.first()).hardMessage!!, ToolCodes.MISSING_TOOL)
        if (blocked.isNotEmpty()) {
            return ToolResult.failed("Mining cancelled: you don't have the tool to get drops from " +
                blocked.joinToString(", ") { "$it (needs ${checks.getValue(it).requiredTool})" } +
                ". Get or craft the right tool first.", ToolCodes.MISSING_TOOL)
        }
        val diamonds = diamondTargets(blockNames)
        val logs = logTargets(blockNames)
        suspend fun roomBlocker() = when {
            diamonds -> diamondRoom(agent, blockNames)
            logs.isNotEmpty() -> logRoom(agent, logs)
            else -> null
        }
        roomBlocker()?.let { reason ->
            return ToolResult.blocked(reason, reason, ToolCodes.NO_PROGRESS)
        }
        val dimension = agent.currentDimension()
        val guard = agent.navigation.hazardAborts
        guard.recentMineAbort(blockNames, dimension, player.blockPosition())?.let { abort ->
            if (!agent.fairPlay && guard.tryInPlaceOnce(abort, player.blockPosition())) {
                ReachableLog.harvest(agent, blockNames, count)?.let { return it }
            }
            val reason = "Mining ${blockNames.joinToString("/")} already stalled here. ${abort.forTools(agent.fairPlay).detail}"
            return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
        }
        // Obtain also enters here. Do not start a Baritone mine, even as a fallback.
        if (agent.fairPlay) return SightMining.mine(agent, blockNames, count, breakPlaced)

        if (!breakPlaced && count > 0 && blockNames.singleOrNull()?.let(Identifier::tryParse) == OBSIDIAN)
            mineObsidianFloor(agent, count)?.let { return it }

        // baritone picks targets itself, so if the bot's own blocks of this type are around break picked ones instead
        if (!breakPlaced && targetsNear(agent, blockNames, count).any { agent.blockInteraction.isOwnBlock(it) })
            return mineTargeted(agent, blockNames, count, breakPlaced = false, creative = false)
        // related ores use the same tool so the first type stands in for the durability guess
        val durabilityNote = MiningDurability.outlook(agent, blockNames.first(), count)

        MiningRequirements.preparePickaxe(agent, blockNames)
        val before = InventorySnapshot.take(player)
        val nav = if (blockNames.size == 1) agent.navigation.mineOutcome(blockNames.first(), count)
            else agent.navigation.mineMultipleOutcome(blockNames, count)
        val result = nav.result
        guard.recordMineOutcome(blockNames, dimension, player.blockPosition(), nav)
        val pickup = if (result != PathResult.CANCELLED && result != PathResult.NO_BARITONE)
            collectDrops(agent, MiningOutcome.dropsOf(blockNames)) else null
        val diff = InventorySnapshot.diff(before, InventorySnapshot.take(player))
        val label = blockNames.joinToString("/")

        // baritone tunnels through other stuff so gains don't mean any target got mined
        val got = MiningOutcome.targetGain(blockNames, diff)
        val gains = InventorySnapshot.formatGains(diff)
        MiningOutcome.pickupStop(label, got, gains, pickup)?.let { return it }
        val base = MiningOutcome.describe(
            label = label,
            result = result,
            got = got,
            knowsDrops = MiningOutcome.knowsDrops(blockNames),
            gains = gains,
            failure = { agent.navigation.failureResult(it, label, nav.cause) },
            hazard = nav.cause?.takeIf { it.kind == StopKind.HAZARD }?.detail,
        )
        // Tunneling can fill the last slot. The route watcher labels its idle timeout a hazard.
        if (got == 0 && base.blocker?.startsWith("No new ground") == true) {
            roomBlocker()?.let { hint ->
                return base.copy(text = "$hint ${base.text}", blocker = "$hint ${base.blocker}")
            }
        }
        val bridge = if (got == 0 && result in setOf(PathResult.SUCCESS, PathResult.FAILED))
            onMainThread { LavaBridge.plan(agent, blockNames) } else null
        val softHints = blockNames.mapNotNull { checks.getValue(it).softHint }.distinct()
        return base.mapText { text ->
            val route = if (bridge == null) text else "$text An exposed ${bridge.ore} is across lava. " +
                """Try bridge(block="${bridge.block}", direction="${bridge.span.dir.serializedName}", """ +
                """length=${bridge.span.length}, lavaOre="${bridge.ore}") from dry ground, then reassess."""
            val withSoft = if (softHints.isNotEmpty()) "$route. ${softHints.joinToString("; ")}" else route
            if (durabilityNote != null) "$durabilityNote\n$withSoft" else withSoft
        }
    }

    private val OBSIDIAN = Identifier.parse("obsidian")

    // On a sheet Baritone can keep choosing the next floor block as a path step instead of digging.
    internal fun besideObsidianFloor(feet: BlockPos, obsidian: (BlockPos) -> Boolean): Boolean {
        for (y in -1..0) {
            var found = 0
            for (x in -1..1) for (z in -1..1) {
                if (!obsidian(feet.offset(x, y, z))) continue
                found++
                if (found >= 2) return true
            }
        }
        return false
    }

    private suspend fun mineObsidianFloor(agent: Agent, count: Int): ToolResult? {
        val before = onMainThread {
            if (!agent.activeSurvivalHelper() || !agent.config.behavior.fastMacros) return@onMainThread null
            val world = agent.client.level ?: return@onMainThread null
            val feet = agent.client.player?.blockPosition() ?: return@onMainThread null
            if (!besideObsidianFloor(feet) { world.getBlockState(it).`is`(Blocks.OBSIDIAN) }) return@onMainThread null
            agent.inventoryOps.countItem(OBSIDIAN)
        } ?: return null

        // Plain mining must not pour water or cast new blocks.
        val stopped = ObsidianCasting.mineExistingSafe(
            agent, count, setOf(ObsidianTier.DRY_SOLID, ObsidianTier.SHALLOW_DROP, ObsidianTier.LAVA_CRUST_WET),
            mutableListOf(), avoidUnderfoot = true,
        )
        val after = onMainThread { agent.inventoryOps.countItem(OBSIDIAN) }
        val reason = stopped ?: if (after - before < count) ObtainTool.pickupBlocker(agent, OBSIDIAN) else null
        return obsidianFloorResult(before, after, count, reason)
    }

    internal fun obsidianFloorResult(before: Int, after: Int, count: Int, reason: String?): ToolResult {
        val gained = (after - before).coerceAtLeast(0)
        val progress = "Collected $gained of $count requested obsidian."
        if (gained >= count) return ToolResult.ok(progress)
        val target = ObtainTool.obsidianTarget(before, count)
        val hint = reason ?: "No more safe pickups here. Try obtain(item=obsidian,count=$target) instead of mining this floor again."
        if (gained > 0) return ToolResult.partial("$progress $hint", ToolCodes.INCOMPLETE)
        return ToolResult.blocked("$progress $hint", hint, ToolCodes.BLOCKED)
    }

    private suspend fun targetsNear(agent: Agent, blockNames: List<String>, count: Int): List<BlockPos> {
        val player = agent.client.player ?: return emptyList()
        return blockNames.mapNotNull(Identifier::tryParse)
            .flatMap { agent.worldReader.findBlocksFast(it, count * 2 + 4, CREATIVE_RADIUS) }
            .map { BlockPos(it.x, it.y, it.z) }.distinct()
            .sortedBy { it.distSqr(player.blockPosition()) }
    }

    // for creative (blocks drop nothing so baritone never finishes) and when avoiding the bot's own blocks
    private suspend fun mineTargeted(agent: Agent, blockNames: List<String>, count: Int, breakPlaced: Boolean, creative: Boolean): ToolResult {
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val label = blockNames.joinToString("/")
        val all = targetsNear(agent, blockNames, count)
        if (all.isEmpty()) return ToolResult.failed("No $label within $CREATIVE_RADIUS blocks", ToolCodes.NOT_FOUND)
        val level = agent.client.level ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        if (all.all { level.getBlockState(it).block is LiquidBlock }) return ToolResult.failed("$label is a fluid: it cannot be " +
            "mined; pick it up with an empty bucket (useItemOnBlock with 'bucket') or cover it with a block", ToolCodes.BAD_ARGS)
        val own = if (breakPlaced) emptyList() else all.filter { agent.blockInteraction.isOwnBlock(it) }
        val targets = all - own.toSet()
        if (targets.isEmpty()) {
            val p = own.first()
            val what = if (own.size == 1) "the $label at (${p.x}, ${p.y}, ${p.z}) was"
                else "the ${own.size} $label within $CREATIVE_RADIUS blocks (nearest at (${p.x}, ${p.y}, ${p.z})) were"
            return ToolResult.failed(PlacedBlocks.refusal(what), ToolCodes.OWN_BUILD)
        }
        val before = InventorySnapshot.take(player)
        var broken = 0
        for (pos in targets) {
            if (broken >= count) break
            val world = agent.client.level ?: break
            val state = world.getBlockState(pos)
            if (state.isAir || state.block is LiquidBlock) continue
            if (agent.navigation.recentBlockHazardAbort(pos, player.blockPosition()) != null) continue
            // goNearOutcome records failed and timed-out targets. A closer approach can make one usable again.
            if (agent.navigation.recentFailCount(pos) > 0 && !agent.navigation.isWithinReach(pos, 2.0)) continue
            val nav = agent.navigation.goNearOutcome(pos, 2)
            if (nav.result == PathResult.CANCELLED) {
                if (nav.cause?.kind == StopKind.HAZARD)
                    agent.navigation.recordBlockHazardAbort(pos, player.blockPosition(), nav.cause)
                val diff = InventorySnapshot.diff(before, InventorySnapshot.take(player))
                val gains = if (creative) "$broken $label broken" else InventorySnapshot.formatGains(diff)
                val got = if (creative) broken else MiningOutcome.targetGain(blockNames, diff)
                return MiningOutcome.interrupted(label, got, gains, nav.cause?.takeIf { it.kind == StopKind.HAZARD }?.detail)
            }
            if (nav.result != PathResult.SUCCESS) continue
            if (world.getBlockState(pos).block != state.block || (!breakPlaced && agent.blockInteraction.isOwnBlock(pos))) continue
            if (!creative) agent.inventoryOps.equipBestTool(state.block)
            if (agent.blockInteraction.dig(pos) && world.getBlockState(pos).isAir) {
                agent.blockInteraction.forgetPlaced(pos)
                broken++
            }
        }
        val spared = if (own.isEmpty()) "" else " (left ${own.size} $label you placed yourself standing)"
        val text = if (creative) "Broke $broken of $count $label$spared (creative mode: broken blocks drop nothing; take items with obtain)"
            else {
                val pickup = collectDrops(agent, MiningOutcome.dropsOf(blockNames))
                val diff = InventorySnapshot.diff(before, InventorySnapshot.take(player))
                val gains = InventorySnapshot.formatGains(diff)
                val got = MiningOutcome.targetGain(blockNames, diff)
                MiningOutcome.pickupStop(label, got, gains, pickup)?.let { return it }
                if (broken > 0 && got == 0 && MiningOutcome.knowsDrops(blockNames)) {
                    val reason = "Broke $broken $label but collected none. Check for drops or try another source."
                    return ToolResult.blocked(reason, reason, ToolCodes.NO_TARGET_DROPS)
                }
                "Mined $broken of $count $label$spared, gained $gains"
            }
        return when {
            broken >= count -> ToolResult.ok(text)
            broken > 0 -> ToolResult.partial(text, ToolCodes.INCOMPLETE)
            else -> ToolResult.failed(text, ToolCodes.UNREACHABLE)
        }
    }

    private const val CREATIVE_RADIUS = 32

    private suspend fun collectDrops(agent: Agent, drops: Set<Identifier>): ToolResult? {
        if (drops.isEmpty()) return null
        return DropPickup.afterSettling(agent, DROP_RADIUS, targets = drops).result
    }

    private const val DROP_RADIUS = 8.0
}
