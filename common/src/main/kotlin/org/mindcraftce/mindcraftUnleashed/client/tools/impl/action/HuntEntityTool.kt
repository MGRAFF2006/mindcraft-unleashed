package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import kotlin.time.TimeSource
import net.minecraft.world.Difficulty
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.animal.Animal
import net.minecraft.resources.Identifier
import net.minecraft.world.level.GameType
import net.minecraft.world.level.Level
import net.minecraft.world.level.levelgen.Heightmap
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.agent.modes.NightSchedule
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Combat
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.LOST_SIGHT
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult

object HuntEntityTool : TypedTool {
    override val name = "huntEntity"
    override val description = "Find a mob, animal or player. Set attack=false to approach peacefully. " +
        "Defaults to attacking. Rescans while walking. Use maxLegs=0 to target only nearby entities."
    override val parameters = listOf(
        ToolParameter("entityType", "string", "Entity type to find, like 'zombie', 'cow', 'sheep', or a player name"),
        ToolParameter("count", "integer", "How many to kill when attack=true (default 1)", required = false),
        ToolParameter("attack", "boolean", "Kill the target (true, default) or just walk to it (false)", required = false),
        ToolParameter("ranged", "boolean", "Shoot with a bow/crossbow instead of meleeing (default false)", required = false),
        ToolParameter("weapon", "string", "Bow or crossbow to use when ranged=true (auto-picks if omitted)", required = false),
        ToolParameter("maxLegs", "integer", "How many ~80-block search legs before giving up (default 5)", required = false)
    )
    override val isAction = true
    override val timeoutMs = 300_000L

    private val LEG_DIRS = listOf(0 to -1, 1 to 0, 0 to 1, -1 to 0)
    private const val LEG_BLOCKS = 80
    private const val SEARCH_RADIUS = 48.0

    private val meat = mapOf("cow" to "beef", "pig" to "porkchop", "chicken" to "chicken",
        "sheep" to "mutton", "rabbit" to "rabbit")
    private val surfaceAnimals = meat.keys + "horse"

    // A list means alternative food sources, never a set of player or custom names.
    internal fun livestockTypes(query: String): List<String>? {
        if (',' !in query) return null
        val types = query.split(',').map { it.trim().lowercase().removePrefix("minecraft:") }
        return types.distinct().takeIf { it.all { type -> type in meat } }
    }

    internal fun livestockDrop(types: List<String>, id: Identifier, named: Boolean): String? =
        if (!named && id.namespace == Identifier.DEFAULT_NAMESPACE && id.path in types) meat[id.path] else null

    // A hunt owns combat controls, so self-defense cannot interrupt an unarmed search.
    internal fun livestockSafetyStop(
        types: List<String>, time: Long, thunder: Boolean, weaponScore: Int, progress: String?
    ): ToolResult? {
        if (weaponScore >= 100 || !NightSchedule.isDangerousTime(time, thunder)) return null
        if (types.isEmpty() || types.any { it.lowercase().removePrefix("minecraft:") !in meat }) return null
        val reason = "Unsafe to roam for livestock unarmed at night or in a thunderstorm. " +
            "Flee nearby threats first, then sleep or use shelter(stay=true). Retry in clear daylight."
        return if (progress == null) ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
        else ToolResult.partial("$progress $reason", ToolCodes.BLOCKED)
    }

    internal fun limitFoodSearch(types: List<String>, attack: Boolean, ranged: Boolean, fastHelper: Boolean) =
        fastHelper && attack && !ranged && types.isNotEmpty() &&
            types.all { it.lowercase().removePrefix("minecraft:") in meat }

    internal fun criticalSearchStop(health: Float, elapsedMs: Long, progress: String?): ToolResult? {
        if (health > FoodPolicy.CRITICAL_HEALTH || elapsedMs < 60_000L) return null
        val reason = "Health is critical. No target in range after a minute. Stop roaming and check for threats. " +
            "Eat if possible. For visible livestock use maxLegs=0."
        return if (progress == null) ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
        else ToolResult.partial("$progress $reason", ToolCodes.BLOCKED)
    }

    // A starving helper can still strike nearby prey. Never bypass a cancellation or start a search leg.
    internal fun emergencyMeal(stop: ToolResult?, food: Int, hasTarget: Boolean): Boolean =
        stop?.code == ToolCodes.BLOCKED && stop.status != ToolStatus.CANCELLED && food <= FoodPolicy.STARVING && hasTarget

    // Keep the existing path totals in hunt reports. Only recipe advice needs full identifiers.
    internal fun dropSummary(drops: Map<Identifier, Int>): String {
        if (drops.isEmpty()) return ""
        val totals = drops.entries.groupingBy { it.key.path }.fold(0) { count, entry -> count + entry.value }
        return " Picked up ${totals.entries.joinToString(", ") { "${it.value} ${it.key}" }}."
    }

    internal fun pickupStop(result: ToolResult): ToolResult? =
        result.takeIf { it.status == ToolStatus.CANCELLED || it.code == ToolCodes.BLOCKED }

    // Search legs aim at X/Z alone and can tunnel for hundreds of blocks below the herd.
    internal fun undergroundStop(entityType: String, y: Int, surfaceY: Int, progress: String?): ToolResult? {
        return undergroundStop(listOf(entityType), y, surfaceY, progress)
    }

    internal fun undergroundStop(types: List<String>, y: Int, surfaceY: Int?, progress: String?): ToolResult? {
        // With player sight, use sea level as a rough guide, never query the terrain overhead.
        if ((surfaceY ?: 63) - y <= SEARCH_RADIUS || types.isEmpty() ||
            types.any { it.lowercase().removePrefix("minecraft:") !in surfaceAnimals }) return null
        val hint = if (surfaceY == null) "Look for daylight and open ground." else "The surface above you is near Y=$surfaceY."
        val reason = "No ${types.joinToString("/")} in range at Y=$y. $hint " +
            "If safe, ascend in stages with goToYLevel and check for open ground before hunting again."
        return if (progress != null) ToolResult.partial("$progress $reason", ToolCodes.INCOMPLETE)
        else ToolResult.blocked(reason, reason, ToolCodes.NOT_FOUND)
    }

    internal suspend fun surfaceHint(agent: Agent, types: List<String>, progress: String? = null): ToolResult? =
        onMainThread {
            val world = agent.client.level ?: return@onMainThread null
            val player = agent.client.player ?: return@onMainThread null
            if (agent.client.singleplayerServer?.isPublished != false || world.dimension() != Level.OVERWORLD ||
                agent.client.gameMode?.playerMode != GameType.SURVIVAL) return@onMainThread null
            val feet = player.blockPosition()
            val surfaceY = if (agent.fairPlay) null else world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, feet.x, feet.z)
            undergroundStop(types, feet.y, surfaceY, progress)
        }

    // A long melee chase after a swimming fish can repeatedly fight water safety.
    internal fun fishingAlternative(
        type: String, attack: Boolean, ranged: Boolean, health: Float, hasRod: Boolean
    ): ToolResult? {
        if (!attack || ranged || !hasRod || health > FoodPolicy.CRITICAL_HEALTH) return null
        val id = Identifier.tryParse(type.lowercase()) ?: return null
        if (id.namespace != Identifier.DEFAULT_NAMESPACE || id.path !in setOf("salmon", "cod")) return null
        val reason = "Health is critical. Avoid chasing ${id.path} underwater. Reach dry ground and shelter if unsafe. " +
            "Use fish(count=3) with your rod from a safe bank in daylight."
        return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
    }

    internal fun meleeHunt(id: Identifier, named: Boolean, fastHelper: Boolean, leash: Int): Combat.Chase {
        val chase = Combat.Chase(SEARCH_RADIUS + 16, leash)
        if (!fastHelper || named || id != Identifier.parse("tropical_fish")) return chase
        return chase.copy(totalMs = 3_000, inReachOnly = true)
    }

    internal fun fishStop(outcome: String, progress: String?): ToolResult {
        val reason = "Tropical fish hunt stopped ($outcome). Stay on dry ground. " +
            "For food, look for livestock in daylight or fish from a safe bank if you have a rod."
        return if (progress == null) ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
        else ToolResult.partial("$progress $reason", ToolCodes.BLOCKED)
    }

    internal class HuntAttempts {
        val done = HashSet<Int>()
        private var lost = 0
        private var rescanUntilMs = 0L

        // Once combat releases its controls, wait briefly for a fresh sighting before walking on.
        // Count repeated disappearances even when the same animal keeps coming back into view.
        fun retryAfterLoss(id: Int, outcome: String, elapsedMs: Long): Boolean {
            rescanUntilMs = 0
            if (outcome == LOST_SIGHT) {
                if (++lost > MAX_LOST) return false
                rescanUntilMs = elapsedMs + 2_000
                return true
            }
            done += id
            return outcome.startsWith("Target gone") && ++lost <= MAX_LOST
        }

        fun waitingForSight(elapsedMs: Long) = elapsedMs < rescanUntilMs
    }

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val entityType = args.stringArg("entityType")?.takeIf { it.isNotBlank() }
            ?: return ToolResult.failed("No entity type provided", ToolCodes.BAD_ARGS)
        val count = (args.intArg("count") ?: 1).coerceAtLeast(1)
        val attack = args.boolArg("attack", default = true)
        val ranged = args.boolArg("ranged", default = false)
        val weapon = args.stringArg("weapon")?.takeIf { it.isNotBlank() }
        val maxLegs = (args.intArg("maxLegs") ?: 5).coerceIn(0, 12)

        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        val directive = agent.currentDirective
        onMainThread {
            if (!agent.activeSurvivalHelper()) null else fishingAlternative(entityType, attack, ranged,
                player.health, agent.inventoryOps.findItem(Identifier.parse("fishing_rod")) != null)
        }?.let { return it }
        val fastHelper = onMainThread {
            agent.inventoryOps.privateSurvivalHelper() && agent.config.behavior.fastMacros
        }
        val livestock = if (',' in entityType && fastHelper) {
            livestockTypes(entityType) ?: return ToolResult.failed(
                "Use one entity name or a comma-separated list of cow, pig, chicken, sheep or rabbit.", ToolCodes.BAD_ARGS)
        } else null
        fun canSearch() = livestock == null || (agent.activeSurvivalHelper() && agent.currentDirective === directive &&
            agent.client.player === player && agent.config.behavior.fastMacros && !agent.modeRunner.isRunning)
        val startPos = player.blockPosition()
        var killed = 0
        var leg = 0
        val attempts = HuntAttempts()
        val drops = LinkedHashMap<Identifier, Int>()
        fun killedText() = "Hunted $entityType: killed $killed/$count." + dropSummary(drops)

        val types = livestock ?: listOf(entityType)
        // Navigation's idle timeout resets on movement, even if a hunt never finds prey.
        val limited = limitFoodSearch(types, attack, ranged, fastHelper)
        val started = TimeSource.Monotonic.markNow()
        fun budgetStop(): ToolResult? {
            if (!limited || maxLegs == 0) return null
            return criticalSearchStop(player.health, started.elapsedNow().inWholeMilliseconds,
                if (killed > 0) killedText() else null)
        }

        fun searchStop(): ToolResult? {
            if (!canSearch()) return ToolResult.cancelled("Livestock search interrupted.")
            if (!attack || ranged || !agent.config.behavior.fastMacros || !agent.config.behavior.nightSafety ||
                !agent.inventoryOps.privateSurvivalHelper()) return null
            val world = agent.client.level ?: return null
            if (world.dimension() != Level.OVERWORLD || world.difficulty == Difficulty.PEACEFUL) return null
            return livestockSafetyStop(types, agent.worldReader.getTimeOfDay(), world.isThundering,
                agent.inventoryOps.bestWeaponScore(), if (killed > 0) killedText() else null)
        }

        fun scan() = huntTarget(agent, entityType, livestock, SEARCH_RADIUS, attempts.done, adultsOnly = attack)
        while (true) {
            val (stop, target, approach) = onMainThread {
                val reason = searchStop()
                if (reason == null) {
                    val prey = scan()
                    // Snapshot the destination in the same tick as the visibility check.
                    return@onMainThread Triple(if (prey == null) budgetStop() else null, prey,
                        if (attack) null else prey?.blockPosition())
                }
                // Reuse the livestock scan even for a single name so a named or modded mob cannot qualify.
                val prey = if (reason.code == ToolCodes.BLOCKED) {
                    val species = types.map { it.lowercase().removePrefix("minecraft:") }
                    huntTarget(agent, entityType, species, SEARCH_RADIUS, attempts.done, adultsOnly = true, inReachOnly = true)
                } else null
                val allow = emergencyMeal(reason, player.foodData.foodLevel, prey != null) &&
                    ShelterTool.nearestHostile(agent, LOOT_HOSTILE_CLEARANCE) == null
                Triple(reason, prey.takeIf { allow }, null)
            }
            if (stop != null && target == null) return stop
            if (target != null) {
                if (!attack) {
                    val tp = requireNotNull(approach)
                    val route = agent.navigation.goNearOutcome(tp, 2)
                    if (livestock != null && route.result == PathResult.CANCELLED)
                        return agent.navigation.failureResult(route.result, entityType, route.cause)
                    return if (route.result == PathResult.SUCCESS || agent.navigation.isWithinReach(tp, 4.0))
                        ToolResult.ok("Found $entityType at (${tp.x}, ${tp.y}, ${tp.z})")
                    else agent.navigation.failureResult(route.result, entityType).let { f ->
                        ToolResult.failed("Found $entityType nearby but couldn't reach it: ${f.text}", ToolCodes.UNREACHABLE)
                    }
                }
                if (livestock != null) {
                    val drop = meat.getValue(EntityType.getKey(target.type).path)
                    ObtainTool.pickupBlocker(agent, Identifier.parse(drop), helperOnly = true)?.let { reason ->
                        return if (killed > 0) ToolResult.partial("${killedText()} $reason", ToolCodes.INCOMPLETE)
                        else ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
                    }
                    if (!onMainThread { canSearch() && !target.hasCustomName() })
                        return ToolResult.cancelled("Livestock search interrupted.")
                }
                val res = if (ranged) {
                    rangedEngage(agent, target, weapon)
                } else {
                    val chase = if (stop != null) {
                        Combat.Chase(SEARCH_RADIUS + 16, agent.navigation.maxTravelBlocks, totalMs = 5_000, inReachOnly = true)
                    } else onMainThread {
                        meleeHunt(EntityType.getKey(target.type), target.hasCustomName(),
                            agent.config.behavior.fastMacros && agent.inventoryOps.privateSurvivalHelper(),
                            agent.navigation.maxTravelBlocks)
                    }
                    val outcome = agent.combat.attackUntilDead(target, chase)
                    if (chase.inReachOnly && (outcome.startsWith("Target out of reach") ||
                            outcome == "Attack timed out" || outcome == LOST_SIGHT))
                        return stop ?: fishStop(outcome, if (killed > 0) killedText() else null)
                    outcome
                }
                if (attempts.retryAfterLoss(target.id, res, started.elapsedNow().inWholeMilliseconds)) continue
                if (res.startsWith("Target killed")) {
                    killed++
                    val hostileClose = onMainThread { ShelterTool.nearestHostile(agent, LOOT_HOSTILE_CLEARANCE) != null }
                    if (!hostileClose) {
                        val before = InventorySnapshot.take(player)
                        val at = target.position()
                        val pickup = DropPickup.afterSettling(agent, DROP_RADIUS, at) { it.age < DROP_MAX_AGE_TICKS }
                        InventorySnapshot.diff(before, InventorySnapshot.take(player)).filter { it.value > 0 }
                            .forEach { (id, n) -> drops.merge(id, n, Int::plus) }
                        if (livestock != null || stop != null) pickupStop(pickup.result)?.let { stop ->
                            return stop.mapText { "${killedText()} $it" }
                        }
                    }
                    if (killed >= count) {
                        val hint = if (drops.isEmpty()) "" else onMainThread {
                            if (agent.client.player === player) SmeltTool.pickupHint(agent, drops) else ""
                        }
                        return ToolResult.ok(killedText() + hint)
                    }
                    continue
                }
                val text = "Found $entityType but couldn't kill it ($res)." +
                    (if (killed > 0) " Killed $killed/$count before this." else "") +
                    " It may be unreachable, fleeing, or you need a better weapon."
                return if (killed > 0) ToolResult.partial(text, ToolCodes.ENGAGE_FAILED) else ToolResult.failed(text, ToolCodes.ENGAGE_FAILED)
            }

            if (attempts.waitingForSight(started.elapsedNow().inWholeMilliseconds)) {
                delay(100)
                continue
            }
            if (leg >= maxLegs) break
            if (!agent.navigation.isAvailable)
                return ToolResult.failed("No $entityType nearby and searching for more requires Baritone.", ToolCodes.NOT_FOUND)

            surfaceHint(agent, types, if (killed > 0) killedText() else null)?.let { return it }

            onMainThread { searchStop() ?: budgetStop() }?.let { return it }
            leg++
            val pos = player.blockPosition()
            val (dx, dz) = LEG_DIRS[(leg - 1) % LEG_DIRS.size]
            val dist = LEG_BLOCKS * (1 + (leg - 1) / LEG_DIRS.size)
            val route = agent.navigation.exploreUntilFoundOutcome(pos.x + dx * dist, pos.z + dz * dist) {
                searchStop() != null || scan() != null || budgetStop() != null
            }
            if ((livestock != null || limited) && route.result == PathResult.CANCELLED)
                return agent.navigation.failureResult(route.result, entityType, route.cause)
        }

        val traveled = startPos.distManhattan(player.blockPosition())
        return if (attack && killed > 0)
            ToolResult.partial("Hunted $entityType: killed $killed/$count, then found no more within $maxLegs search legs " +
                "(~$traveled blocks). Stopping the hunt: fewer than requested are spawning nearby.", ToolCodes.INCOMPLETE)
        else
            searchFailure(entityType, types, maxLegs, traveled, onMainThread { agent.activeSurvivalHelper() })
    }

    internal fun daylightAdvice(types: List<String>, survivalHelper: Boolean): String? {
        if (!survivalHelper || types.isEmpty() ||
            types.any { it.lowercase().removePrefix("minecraft:") !in surfaceAnimals }) return null
        return "Try a suitable Overworld biome in clear daylight. At night, seek shelter."
    }

    internal fun searchFailure(
        query: String, types: List<String>, legs: Int, traveled: Int, survivalHelper: Boolean
    ): ToolResult {
        val advice = daylightAdvice(types, survivalHelper)
            ?: ("They may not spawn here (wrong biome, time of day, or light level) or are out of range. " +
                "Try at night, move to a fitting biome, or pick a different target.")
        return ToolResult.failed("No $query found after $legs search legs (~$traveled blocks traveled). $advice",
            ToolCodes.NOT_FOUND)
    }

    // main thread only, skips already engaged or dying entities (death anim ~1s) and babies when attacking
    private fun huntTarget(
        agent: Agent, entityType: String, livestock: List<String>?, radius: Double, done: Set<Int>,
        adultsOnly: Boolean, inReachOnly: Boolean = false
    ): Entity? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        return world.entitiesForRendering()
            .filter { it != player && it.id !in done && !it.isRemoved && it.distanceToSqr(player) <= radius * radius }
            .filter { it !is LivingEntity || (it.isAlive && !it.isDeadOrDying) }
            .filter { !(adultsOnly && it is Animal && it.isBaby) }
            .filter {
                if (livestock == null) agent.worldReader.matchesEntity(it, entityType)
                else it is Animal && agent.worldReader.canSee(it) &&
                    livestockDrop(livestock, EntityType.getKey(it.type), it.hasCustomName()) != null
            }
            .filter { !inReachOnly || agent.combat.withinMeleeReach(player, it) }
            .minByOrNull { it.distanceToSqr(player) }
    }

    private const val DROP_RADIUS = 5.0
    private const val DROP_MAX_AGE_TICKS = 200
    private const val LOOT_HOSTILE_CLEARANCE = 6.0
    private const val MAX_LOST = 3

    private suspend fun rangedEngage(agent: Agent, target: Entity, requested: String?): String {
        val weaponPath = when {
            requested != null -> requested
            agent.inventoryOps.findItem(Identifier.parse("bow")) != null -> "bow"
            agent.inventoryOps.findItem(Identifier.parse("crossbow")) != null -> "crossbow"
            else -> return "No bow or crossbow in inventory"
        }
        if (!agent.inventoryOps.equip(Identifier.parse(weaponPath))) return "No '$weaponPath' in inventory"
        return agent.combat.rangedAttack(target, weaponPath)
    }
}
