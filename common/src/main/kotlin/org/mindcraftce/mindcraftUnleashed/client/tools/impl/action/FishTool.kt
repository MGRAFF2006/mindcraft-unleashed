package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.FishingBite
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import kotlin.math.abs
import kotlin.math.sqrt

object FishTool : TypedTool {
    override val name = "fish"
    override val description = "Fish with a fishing rod at water within $WATER_RADIUS blocks: walks to it if needed, casts, " +
        "reels in on each bite and recasts. Catches are mostly cod and salmon (smelt them to cook), sometimes junk or treasure."
    override val parameters = listOf(
        ToolParameter("count", "integer", "How many catches (default 3, at most $MAX_CATCHES)", required = false)
    )
    override val isAction = true
    override val timeoutMs = 600_000L

    private val ROD = Identifier.parse("fishing_rod")
    private const val WATER_RADIUS = 24
    private const val MAX_CATCHES = 10

    internal const val MIN_CAST = 2.5
    internal const val MAX_CAST = 8.0
    private const val IDEAL_CAST = 4.0

    private const val SAMPLE_MS = 25L
    private const val LAND_MS = 3_000L
    // vanilla bites take 5-30s (plus swim in time)
    private const val BITE_WAIT_MS = 45_000L
    private const val PICKUP_MS = 2_500L
    private const val SESSION_MS = 540_000L

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult =
        fish(agent, (args.intArg("count") ?: 3).coerceIn(1, MAX_CATCHES))

    private sealed interface Cast {
        data object Caught : Cast
        data object Escaped : Cast
        data object NoBite : Cast
        data object MissedWater : Cast
        data object Lost : Cast
        data class Hooked(val entity: String) : Cast
    }

    internal fun catchBlocker(wanted: Identifier?, hasRoom: (Identifier) -> Boolean): ToolResult? {
        val room = if (wanted != null) hasRoom(wanted)
            else hasRoom(Identifier.parse("cod")) || hasRoom(Identifier.parse("salmon"))
        if (room) return null
        val reason = "No room for ${wanted?.path ?: "cod or salmon"}. Stash supplies or move to safe open ground " +
            "before drop(junk=true,count=5). Fish from a dry bank with a clear view of water."
        return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
    }

    internal suspend fun fish(
        agent: Agent, catches: Int, wanted: Identifier? = null, enough: () -> Boolean = { false }
    ): ToolResult {
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        suspend fun beforeCast(): ToolResult? {
            // A catch can trigger auto-eat, including after a lost bobber or between tool calls.
            // Taking back the rod mid-bite cancels the meal.
            awaitMeal {
                onMainThread { agent.activeSurvivalHelper() && agent.modeRunner.mealPending() }
            }?.let { return it }
            return onMainThread {
                if (!agent.activeSurvivalHelper()) null else catchBlocker(wanted) { id ->
                    PickupRoutes.hasRoom(player, BuiltInRegistries.ITEM.getValue(id).defaultInstance)
                }
            }
        }
        beforeCast()?.let { return it }
        if (!agent.inventoryOps.equip(ROD)) return ToolResult.failed(
            "No fishing_rod in inventory: craft one (3 stick + 2 string) or obtain(\"fishing_rod\") first.", ToolCodes.MISSING_ITEM)

        var target = findCastTarget(agent) ?: return noWater(agent)
        if (horizontal(onMainThread { player.blockPosition() }, target) > MAX_CAST) {
            val nav = agent.navigation.goNear(target, 3)
            target = findCastTarget(agent) ?: return noWater(agent)
            if (horizontal(onMainThread { player.blockPosition() }, target) > MAX_CAST)
                return ToolResult.ofPath(nav, "Couldn't get within casting range of the water at ${target.text()} " +
                    "(${agent.navigation.describeFailure(nav, "the water")}).")
        }

        val before = InventorySnapshot.take(player)
        val start = System.currentTimeMillis()
        var caught = 0
        var casts = 0
        var idle = 0
        var misses = 0
        var stop: ToolResult? = null
        try {
            while (caught < catches && !enough() && System.currentTimeMillis() - start < SESSION_MS) {
                stop = beforeCast()
                if (stop != null) break
                if (!holdingRod(agent) && !agent.inventoryOps.equip(ROD)) {
                    stop = ToolResult.failed("the fishing rod broke", ToolCodes.MISSING_ITEM)
                    break
                }
                casts++
                when (val cast = castAndWait(agent, aimAt(onMainThread { player.eyePosition }, target, MISS_OFFSETS[misses % MISS_OFFSETS.size]))) {
                    Cast.Caught -> {
                        caught++
                        idle = 0
                        misses = 0
                    }
                    Cast.Escaped -> idle = 0
                    Cast.NoBite -> if (++idle >= 2) {
                        stop = ToolResult.failed("no bite in ${BITE_WAIT_MS / 1000}s twice in a row. The water may be " +
                            "too small or covered; try open water under the sky", ToolCodes.NO_PROGRESS)
                    }
                    Cast.MissedWater, Cast.Lost -> if (++misses >= MISS_OFFSETS.size) {
                        stop = ToolResult.failed("the bobber kept missing the water at ${target.text()}: stand at the " +
                            "edge facing open water", ToolCodes.UNREACHABLE)
                    }
                    is Cast.Hooked -> stop = ToolResult.failed("hooked a ${cast.entity} instead of a fish and reeled it " +
                        "in. Move away from mobs and drops, then fish again", ToolCodes.HOOKED_ENTITY)
                }
                if (stop != null) break
            }
        } finally {
            cleanup { reelIn(agent) }
        }

        val (gains, hint) = onMainThread {
            val delta = InventorySnapshot.diff(before, InventorySnapshot.take(player))
            val hint = if (agent.activeSurvivalHelper() && agent.config.behavior.autoEat)
                mealHint(delta, player.foodData.foodLevel, player.health, player.maxHealth) else ""
            InventorySnapshot.formatGains(delta) to hint
        }
        // obtain forwards only the first line. Auto-eat can consume the catch during inference.
        val summary = "Fished at ${target.text()}: caught $caught in $casts cast${if (casts == 1) "" else "s"} ($gains).$hint"
        return when {
            stop == null && (caught >= catches || enough()) -> ToolResult.ok(summary)
            stop == null -> ToolResult.partial("$summary Stopped after ${SESSION_MS / 60_000} minutes.", ToolCodes.INCOMPLETE)
            else -> stopped(summary, caught, stop)
        }
    }

    // A partial success tells obtain to retry immediately. Preserve hand and inventory blockers.
    internal fun stopped(summary: String, caught: Int, stop: ToolResult): ToolResult =
        if (caught > 0 && stop.blocker == null) ToolResult.partial("$summary Stopped: ${stop.text}.", stop.code)
        else stop.mapText { "$summary Stopped: $it" }

    internal suspend fun awaitMeal(timeoutMs: Long = 4_500, pending: suspend () -> Boolean): ToolResult? {
        if (awaitUntil(timeoutMs, 100) { !pending() }) return null
        val reason = "Let auto-eat finish before fishing again."
        return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
    }

    internal fun mealHint(delta: Map<Identifier, Int>, food: Int, health: Float, maxHealth: Float): String {
        if (!FoodPolicy.shouldEat(food, health, maxHealth, hostileClose = false)) return ""
        if (delta.none { (id, count) ->
                count > 0 && id.namespace == Identifier.DEFAULT_NAMESPACE && (id.path == "cod" || id.path == "salmon")
            }) return ""
        return " Food $food/20. Auto-eat may use the catch immediately. Check food and remaining fish before smelting."
    }

    private val MISS_OFFSETS = listOf(0.0, 1.5, -1.0)

    private suspend fun noWater(agent: Agent): ToolResult {
        if (onMainThread { agent.activeSurvivalHelper() }) return ToolResult.failed(
            "No clear cast to open water within $WATER_RADIUS blocks. When safe, move to a dry bank " +
                "with a clear view of water before fishing again.", ToolCodes.NOT_FOUND)
        return ToolResult.failed("No open water within $WATER_RADIUS blocks to fish in. Find a lake, river or " +
            "the sea (explore), or pour a water_bucket into a hole to make a pond.", ToolCodes.NOT_FOUND)
    }

    private suspend fun castAndWait(agent: Agent, aim: Vec3): Cast {
        val player = agent.client.player ?: return Cast.Lost
        val held = onMainThread { player.inventory.nonEmptyTotal() }
        agent.blockInteraction.useHeldItemLookingAt(aim)
        if (!awaitUntil(1_000) { player.fishing != null }) return Cast.Lost
        val bite = FishingBite()
        val castAt = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            val s = onMainThread {
                player.fishing?.let { hook ->
                    val wet = hook.isInWater || hook.level().getFluidState(hook.blockPosition()).`is`(FluidTags.WATER)
                    Triple(wet, hook.deltaMovement.y, hook.hookedIn?.let { EntityType.getKey(it.type).path })
                }
            } ?: return Cast.Lost
            val (wet, dy, hooked) = s
            if (hooked != null) {
                reelIn(agent)
                return Cast.Hooked(hooked)
            }
            if (bite.sample(now, wet, dy)) {
                reelIn(agent)
                val got = awaitUntil(PICKUP_MS, 100) { player.inventory.nonEmptyTotal() > held }
                return if (got) Cast.Caught else Cast.Escaped
            }
            if (!bite.landed && now - castAt > LAND_MS) {
                reelIn(agent)
                return Cast.MissedWater
            }
            if (now - castAt > BITE_WAIT_MS) {
                reelIn(agent)
                return Cast.NoBite
            }
            delay(SAMPLE_MS)
        }
    }

    private suspend fun reelIn(agent: Agent) {
        val player = agent.client.player ?: return
        val bobber = onMainThread { player.fishing?.position() } ?: return
        if (!holdingRod(agent)) return
        agent.blockInteraction.useHeldItemLookingAt(bobber)
        awaitUntil(1_000) { player.fishing == null }
    }

    private suspend fun holdingRod(agent: Agent): Boolean =
        onMainThread { agent.client.player?.mainHandItem?.`is`(Items.FISHING_ROD) == true }

    private suspend fun findCastTarget(agent: Agent): BlockPos? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        val candidates = agent.worldReader.findBlocksFast(Identifier.parse("water"), 64, WATER_RADIUS)
        return onMainThread {
            val surface = candidates.filter { world.getFluidState(it).isSource && world.getBlockState(it.above()).isAir }
            val from = player.blockPosition()
            if (!agent.activeSurvivalHelper()) return@onMainThread castTarget(from, surface)
            val eye = player.eyePosition
            visibleTarget(from, surface) { pos ->
                val ray = ClipContext(eye, aimAt(eye, pos, 0.0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
                world.clip(ray).type == HitResult.Type.MISS
            }
        }
    }

    // Nearby water may be behind the shelter wall. Keep the existing approach for distant water.
    internal fun visibleTarget(from: BlockPos, water: List<BlockPos>, visible: (BlockPos) -> Boolean): BlockPos? {
        val nearby = water.filter { horizontal(from, it) <= MAX_CAST }
        return if (nearby.isEmpty()) castTarget(from, water) else castTarget(from, nearby.filter(visible))
    }

    internal fun castTarget(from: BlockPos, water: List<BlockPos>): BlockPos? =
        water.filter { horizontal(from, it) in MIN_CAST..MAX_CAST }.minByOrNull { abs(horizontal(from, it) - IDEAL_CAST) }
            ?: water.minByOrNull { horizontal(from, it) }

    internal fun aimAt(eye: Vec3, target: BlockPos, extra: Double): Vec3 {
        val surface = Vec3(target.x + 0.5, target.y + 0.9, target.z + 0.5)
        val dx = surface.x - eye.x
        val dz = surface.z - eye.z
        val len = sqrt(dx * dx + dz * dz)
        if (len < 1e-6 || extra == 0.0) return surface
        return Vec3(surface.x + dx / len * extra, surface.y, surface.z + dz / len * extra)
    }

    internal fun horizontal(a: BlockPos, b: BlockPos): Double {
        val dx = (a.x - b.x).toDouble()
        val dz = (a.z - b.z).toDouble()
        return sqrt(dx * dx + dz * dz)
    }

    private fun Inventory.nonEmptyTotal(): Int = nonEmptyStacks().sumOf { it.value.count }

    private fun BlockPos.text() = "($x, $y, $z)"
}
