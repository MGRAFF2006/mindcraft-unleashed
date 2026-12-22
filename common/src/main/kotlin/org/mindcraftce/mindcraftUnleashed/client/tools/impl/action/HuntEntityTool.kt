package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.animal.Animal
import net.minecraft.resources.Identifier
import net.minecraft.world.level.GameType
import net.minecraft.world.level.Level
import net.minecraft.world.level.levelgen.Heightmap
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Combat
import org.mindcraftce.mindcraftUnleashed.client.skills.FoodPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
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

    private val surfaceAnimals = setOf("cow", "horse", "pig", "chicken", "sheep", "rabbit")

    // Search legs aim at X/Z alone and can tunnel for hundreds of blocks below the herd.
    internal fun undergroundStop(entityType: String, y: Int, surfaceY: Int, progress: String?): ToolResult? {
        return undergroundStop(listOf(entityType), y, surfaceY, progress)
    }

    internal fun undergroundStop(types: List<String>, y: Int, surfaceY: Int, progress: String?): ToolResult? {
        if (surfaceY - y <= SEARCH_RADIUS || types.isEmpty() ||
            types.any { it.lowercase().removePrefix("minecraft:") !in surfaceAnimals }) return null
        val reason = "No ${types.joinToString("/")} in range at Y=$y. The surface above you is near Y=$surfaceY. " +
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
            val surfaceY = world.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, feet.x, feet.z)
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

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val entityType = args.stringArg("entityType")?.takeIf { it.isNotBlank() }
            ?: return ToolResult.failed("No entity type provided", ToolCodes.BAD_ARGS)
        val count = (args.intArg("count") ?: 1).coerceAtLeast(1)
        val attack = args.boolArg("attack", default = true)
        val ranged = args.boolArg("ranged", default = false)
        val weapon = args.stringArg("weapon")?.takeIf { it.isNotBlank() }
        val maxLegs = (args.intArg("maxLegs") ?: 5).coerceIn(0, 12)

        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        onMainThread {
            if (!agent.activeSurvivalHelper()) null else fishingAlternative(entityType, attack, ranged,
                player.health, agent.inventoryOps.findItem(Identifier.parse("fishing_rod")) != null)
        }?.let { return it }
        val startPos = player.blockPosition()
        var killed = 0
        var leg = 0
        val done = HashSet<Int>()
        var lost = 0
        val drops = LinkedHashMap<String, Int>()
        fun killedText() = "Hunted $entityType: killed $killed/$count." +
            (if (drops.isEmpty()) "" else " Picked up ${drops.entries.joinToString(", ") { "${it.value} ${it.key}" }}.")

        while (true) {
            val target = onMainThread { huntTarget(agent, entityType, SEARCH_RADIUS, done, adultsOnly = attack) }
            if (target != null) {
                if (!attack) {
                    val tp = target.blockPosition()
                    val r = agent.navigation.goNear(tp, 2)
                    return if (r == PathResult.SUCCESS || agent.navigation.isWithinReach(tp, 4.0))
                        ToolResult.ok("Found $entityType at (${tp.x}, ${tp.y}, ${tp.z})")
                    else agent.navigation.failureResult(r, entityType).let { f ->
                        ToolResult.failed("Found $entityType nearby but couldn't reach it: ${f.text}", ToolCodes.UNREACHABLE)
                    }
                }
                done += target.id
                val res = if (ranged) {
                    rangedEngage(agent, target, weapon)
                } else {
                    agent.combat.attackUntilDead(target, Combat.Chase(SEARCH_RADIUS + 16, agent.navigation.maxTravelBlocks))
                }
                if (res.startsWith("Target killed")) {
                    killed++
                    val hostileClose = onMainThread { ShelterTool.nearestHostile(agent, LOOT_HOSTILE_CLEARANCE) != null }
                    if (!hostileClose) {
                        val before = InventorySnapshot.take(player)
                        val at = target.position()
                        DropPickup.collect(agent, DROP_RADIUS, at) { it.age < DROP_MAX_AGE_TICKS }
                        InventorySnapshot.diff(before, InventorySnapshot.take(player)).filter { it.value > 0 }
                            .forEach { (id, n) -> drops.merge(id.path, n, Int::plus) }
                    }
                    if (killed >= count) return ToolResult.ok(killedText())
                    continue
                }
                if (res.startsWith("Target gone") && ++lost <= MAX_LOST) continue
                val text = "Found $entityType but couldn't kill it ($res)." +
                    (if (killed > 0) " Killed $killed/$count before this." else "") +
                    " It may be unreachable, fleeing, or you need a better weapon."
                return if (killed > 0) ToolResult.partial(text, ToolCodes.ENGAGE_FAILED) else ToolResult.failed(text, ToolCodes.ENGAGE_FAILED)
            }

            if (leg >= maxLegs) break
            if (!agent.navigation.isAvailable)
                return ToolResult.failed("No $entityType nearby and searching for more requires Baritone.", ToolCodes.NOT_FOUND)

            surfaceHint(agent, listOf(entityType), if (killed > 0) killedText() else null)?.let { return it }

            leg++
            val pos = player.blockPosition()
            val (dx, dz) = LEG_DIRS[(leg - 1) % LEG_DIRS.size]
            val dist = LEG_BLOCKS * (1 + (leg - 1) / LEG_DIRS.size)
            agent.navigation.exploreUntilFound(pos.x + dx * dist, pos.z + dz * dist) {
                huntTarget(agent, entityType, SEARCH_RADIUS, done, adultsOnly = attack) != null
            }
        }

        val traveled = startPos.distManhattan(player.blockPosition())
        return if (attack && killed > 0)
            ToolResult.partial("Hunted $entityType: killed $killed/$count, then found no more within $maxLegs search legs " +
                "(~$traveled blocks). Stopping the hunt: fewer than requested are spawning nearby.", ToolCodes.INCOMPLETE)
        else
            ToolResult.failed("No $entityType found after $maxLegs search legs (~$traveled blocks traveled). They may not " +
                "spawn here (wrong biome, time of day, or light level) or are out of range. Try at night, " +
                "move to a fitting biome, or pick a different target.", ToolCodes.NOT_FOUND)
    }

    // main thread only, skips already engaged or dying entities (death anim ~1s) and babies when attacking
    private fun huntTarget(agent: Agent, entityType: String, radius: Double, done: Set<Int>, adultsOnly: Boolean): Entity? {
        val player = agent.client.player ?: return null
        val world = agent.client.level ?: return null
        return world.entitiesForRendering()
            .filter { it != player && it.id !in done && !it.isRemoved && it.distanceToSqr(player) <= radius * radius }
            .filter { it !is LivingEntity || (it.isAlive && !it.isDeadOrDying) }
            .filter { !(adultsOnly && it is Animal && it.isBaby) }
            .filter { agent.worldReader.matchesEntity(it, entityType) }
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
