package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.delay
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.Hazards
import org.mindcraftce.mindcraftUnleashed.client.skills.StopCause
import org.mindcraftce.mindcraftUnleashed.client.skills.StopKind
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.releaseMovementKeys
import org.mindcraftce.mindcraftUnleashed.client.skills.yawToward
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

class DangerAvoidanceMode : Mode {
    override val name = "dangerAvoidance"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.dangerAvoidance

    override val runsWhileBusy = true
    override val urgent = true
    override val exclusive = true
    override val survivalOnly = true
    override val cooldownMs = EMERGENCY_COOLDOWN_MS

    @Volatile private var escaping = false
    override val isEscaping: Boolean get() = escaping

    private var lastProximityMs = 0L
    private var lastLavaAheadMs = 0L
    private var lastLowHealthMs = 0L

    private companion object {
        const val MOVING_SQ = 0.01 * 0.01
        const val EMERGENCY_COOLDOWN_MS = 1_000L
        const val PROXIMITY_COOLDOWN_MS = 3_000L
        const val LAVA_AHEAD_COOLDOWN_MS = 1_000L
        const val CLIMB_OUT_MS = 1_200L
        const val HOSTILE_CLEARANCE = 14.0
        val WATER_BUCKET = Identifier.parse("minecraft:water_bucket")
        val EMPTY_BUCKET = Identifier.parse("minecraft:bucket")
    }

    override fun reset() {
        escaping = false
        lastProximityMs = 0L
        lastLavaAheadMs = 0L
        lastLowHealthMs = 0L
    }

    override fun isUrgentCondition(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        val pos = player.blockPosition()
        return player.isInLava || player.isOnFire || Hazards.isFire(world, pos) || Hazards.isFire(world, pos.above())
    }

    override fun shouldTrigger(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        val now = System.currentTimeMillis()
        if (isUrgentCondition(agent)) return true
        if (lavaAhead(agent) && now - lastLavaAheadMs >= LAVA_AHEAD_COOLDOWN_MS) return true
        if (findAdjacentLava(agent, player.blockPosition()) != null && now - lastProximityMs >= PROXIMITY_COOLDOWN_MS) return true
        // low hp retreat under attack is SelfDefenseMode's job so baritone doesn't fight the combat keys
        return player.health <= 8.0f && !agent.sheltered &&
            ShelterTool.nearestHostile(agent, HOSTILE_CLEARANCE) == null &&
            retreatTarget(agent) != null &&
            now - lastLowHealthMs >= agent.config.behavior.modeCooldownMs
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return

        if (onMainThread { isUrgentCondition(agent) }) {
            handleBurnEmergency(agent)
            return
        }

        if (onMainThread { lavaAhead(agent) }) {
            lastLavaAheadMs = System.currentTimeMillis()
            val pos = onMainThread { player.blockPosition() }
            onMainThread { agent.client.options.releaseMovementKeys() }
            BrainEventBus.emit("hazard", mapOf("kind" to "lava ahead", "x" to pos.x.toString(), "y" to pos.y.toString(), "z" to pos.z.toString()))
            return
        }

        val adjacentLava = onMainThread { findAdjacentLava(agent, player.blockPosition()) }
        if (adjacentLava != null) {
            lastProximityMs = System.currentTimeMillis()
            escaping = true
            try {
                agent.navigation.stop(StopCause(
                    StopKind.HAZARD,
                    "hazard: lava near (${adjacentLava.x}, ${adjacentLava.y}, ${adjacentLava.z})",
                    adjacentLava,
                    lava = true
                ))
                BrainEventBus.emit("hazard", mapOf(
                    "kind" to "near lava",
                    "x" to adjacentLava.x.toString(),
                    "y" to adjacentLava.y.toString(),
                    "z" to adjacentLava.z.toString()
                ))
                retreatFromDanger(agent, preferWater = false)
            } finally {
                escaping = false
            }
            return
        }

        if (onMainThread { player.health <= 8.0f && ShelterTool.nearestHostile(agent, HOSTILE_CLEARANCE) == null }) {
            val target = retreatTarget(agent) ?: return
            lastLowHealthMs = System.currentTimeMillis()
            escaping = true
            try {
                agent.navigation.goTo(target, 15_000)
            } finally {
                escaping = false
            }
        }
    }

    private suspend fun handleBurnEmergency(agent: Agent) {
        escaping = true
        try {
            val snap = onMainThread {
                val p = agent.client.player ?: return@onMainThread null
                val w = agent.client.level ?: return@onMainThread null
                val pos = p.blockPosition()
                val inFire = Hazards.isFire(w, pos) || Hazards.isFire(w, pos.above())
                val lavaNear = findAdjacentLava(agent, pos)
                BurnState(
                    pos = pos,
                    inLava = p.isInLava,
                    onFire = p.isOnFire,
                    inFire = inFire,
                    isNether = w.dimension() == Level.NETHER,
                    hazardPos = lavaNear ?: pos,
                )
            } ?: return

            val kind = when {
                snap.inLava -> "in lava"
                snap.inFire -> "in fire"
                else -> "on fire"
            }
            val at = "(${snap.hazardPos.x}, ${snap.hazardPos.y}, ${snap.hazardPos.z})"
            agent.navigation.stop(StopCause(StopKind.HAZARD, "hazard: $kind at $at", snap.hazardPos, lava = snap.inLava))
            BrainEventBus.emit("hazard", mapOf(
                "kind" to kind,
                "x" to snap.pos.x.toString(),
                "y" to snap.pos.y.toString(),
                "z" to snap.pos.z.toString()
            ))

            if (!snap.isNether) {
                tryWaterDouse(agent)
            }

            val after = onMainThread {
                val p = agent.client.player ?: return@onMainThread null
                val w = agent.client.level ?: return@onMainThread null
                val pos = p.blockPosition()
                val inFire = Hazards.isFire(w, pos) || Hazards.isFire(w, pos.above())
                Triple(p.isInLava, p.isOnFire || inFire, findAdjacentLava(agent, pos) != null)
            } ?: return

            val (stillInLava, stillBurning, stillNearLava) = after
            if (stillInLava || stillBurning || stillNearLava) {
                retreatFromDanger(agent, preferWater = stillBurning && !stillInLava, climbOutIfInLava = stillInLava)
            }
        } finally {
            escaping = false
        }
    }

    private suspend fun tryWaterDouse(agent: Agent) {
        val player = agent.client.player ?: return
        val world = agent.client.level ?: return
        val slot = onMainThread {
            (0..8).firstOrNull { player.inventory.getItem(it).let { s -> !s.isEmpty && s.itemId == WATER_BUCKET } }
                ?: agent.inventoryOps.findItem(WATER_BUCKET)
        } ?: return

        val douse = onMainThread {
            Hazards.waterDouseAim(player.blockPosition(), solid = { Hazards.isSolid(world, it) })
        } ?: return

        val previousSlot = onMainThread { player.inventory.selectedSlot }
        try {
            if (!agent.inventoryOps.selectInHotbar(slot)) return
            agent.blockInteraction.useHeldItemLookingAt(douse.aim)
            awaitUntil(700, 50) {
                val p = agent.client.player ?: return@awaitUntil true
                !p.isOnFire || p.isInWater
            }
            val shouldScoop = onMainThread {
                val p = agent.client.player ?: return@onMainThread false
                val w = agent.client.level ?: return@onMainThread false
                p.mainHandItem.itemId == EMPTY_BUCKET && !p.isInLava && !p.isOnFire &&
                    findAdjacentLava(agent, p.blockPosition()) == null &&
                    w.getFluidState(douse.waterCell).isSource && Hazards.isWater(w, douse.waterCell)
            }
            if (shouldScoop) {
                agent.blockInteraction.useHeldItemLookingAt(Vec3.atCenterOf(douse.waterCell))
                awaitUntil(400, 50) { agent.client.player?.mainHandItem?.itemId == WATER_BUCKET }
            }
        } finally {
            cleanup { onMainThread { agent.client.player?.inventory?.selectedSlot = previousSlot } }
        }
    }

    // ignores lava under feet so bucket/obsidian work doesn't trigger a retreat
    private fun findAdjacentLava(agent: Agent, center: BlockPos): BlockPos? {
        val world = agent.client.level ?: return null
        return BlockPos.betweenClosed(center.offset(-1, 0, -1), center.offset(1, 1, 1))
            .firstOrNull { world.getBlockState(it).`is`(Blocks.LAVA) }
            ?.immutable()
    }

    // baritone avoids lava itself, only check when moving by hand
    private fun lavaAhead(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        val world = agent.client.level ?: return false
        if (agent.navigation.isPathing) return false
        val v = player.deltaMovement
        if (v.x * v.x + v.z * v.z < MOVING_SQ) return false
        val cell = Hazards.cellAhead(player.x, player.blockPosition().y, player.z, v.x, v.z) ?: return false
        return listOf(cell, cell.above(), cell.below()).any { Hazards.isLava(world, it) }
    }

    private fun retreatTarget(agent: Agent): BlockPos? {
        val dim = agent.currentDimension()
        agent.memoryBank.world.home()?.takeIf { it.pos.dimension == dim }?.pos?.let { return BlockPos(it.x, it.y, it.z) }
        agent.memoryBank.recallInDimension("home", dim)?.let { return it }
        if (!agent.navigation.isAvailable) return null
        val wp = agent.navigation.getWaypoints().find { it.name.equals("home", ignoreCase = true) } ?: return null
        val loc = wp.location
        return BlockPos(loc.x, loc.y, loc.z)
    }

    private suspend fun retreatFromDanger(
        agent: Agent,
        preferWater: Boolean,
        climbOutIfInLava: Boolean = false,
    ) {
        val plan = onMainThread {
            val player = agent.client.player ?: return@onMainThread null
            val world = agent.client.level ?: return@onMainThread null
            Hazards.findSafeRetreat(
                origin = player.blockPosition(),
                maxRadius = 8,
                preferWater = preferWater,
                passable = { Hazards.isPassable(world, it) },
                holds = { Hazards.holds(world, it) },
                isHazard = { Hazards.isBurnHazard(world, it) },
                isWater = { Hazards.isWater(world, it) },
            )
        }

        if (plan == null) {
            val pos = onMainThread { agent.client.player?.blockPosition() }
            if (climbOutIfInLava) holdJumpBriefly(agent)
            if (pos != null) {
                BrainEventBus.emit("hazard", mapOf(
                    "kind" to "no verified safe retreat cell",
                    "x" to pos.x.toString(),
                    "y" to pos.y.toString(),
                    "z" to pos.z.toString()
                ))
            }
            return
        }

        if (climbOutIfInLava && plan.immediateStep != null) {
            stepOutOfLava(agent, plan.immediateStep)
        }

        val current = onMainThread { agent.client.player?.blockPosition() }
        if (current != null && current != plan.target) {
            agent.navigation.goTo(plan.target, 5_000)
        }
        if (plan.extinguishInWater) {
            awaitUntil(1_000, 100) { agent.client.player?.isOnFire != true }
        }
    }

    private suspend fun stepOutOfLava(agent: Agent, dryStep: BlockPos) {
        val target = Vec3.atBottomCenterOf(dryStep)
        val deadline = System.currentTimeMillis() + CLIMB_OUT_MS
        try {
            while (System.currentTimeMillis() < deadline) {
                val done = onMainThread {
                    val p = agent.client.player ?: return@onMainThread true
                    if (!p.isInLava) return@onMainThread true
                    p.yRot = yawToward(target.x - p.x, target.z - p.z)
                    agent.client.options.keyUp.isDown = true
                    agent.client.options.keyJump.isDown = true
                    false
                }
                if (done) break
                delay(50)
            }
        } finally {
            cleanup { onMainThread { agent.client.options.releaseMovementKeys() } }
        }
    }

    private suspend fun holdJumpBriefly(agent: Agent) {
        val deadline = System.currentTimeMillis() + 600L
        try {
            while (System.currentTimeMillis() < deadline) {
                val done = onMainThread {
                    val p = agent.client.player ?: return@onMainThread true
                    if (!p.isInLava) return@onMainThread true
                    agent.client.options.keyJump.isDown = true
                    false
                }
                if (done) break
                delay(50)
            }
        } finally {
            cleanup { onMainThread { agent.client.options.keyJump.isDown = false } }
        }
    }

    private data class BurnState(
        val pos: BlockPos,
        val inLava: Boolean,
        val onFire: Boolean,
        val inFire: Boolean,
        val isNether: Boolean,
        val hazardPos: BlockPos,
    )
}
