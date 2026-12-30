package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.tags.ItemTags
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/** One stationary fight. Never postpone a charged swing to fish for a critical. */
internal class CounterJump {
    private var afterHit = false
    private var launchTick: Int? = null
    private var origin: Vec3? = null
    private var selected = -1
    private var weapon: Any? = null

    // Swapping away is manual takeover, not evidence that the landing spot is dangerous.
    fun stillArmed(slot: Int, item: Any): Boolean = slot == selected && item === weapon

    fun struck(grounded: Boolean, targetGrounded: Boolean, levelDifference: Double) {
        afterHit = grounded && targetGrounded && abs(levelDifference) <= 0.25
    }

    fun canLaunch(
        tick: Int, strength: Float, period: Float, type: String, distance: Double, levelDifference: Double,
        healthy: Boolean, isolated: Boolean, enabled: Boolean, targetGrounded: Boolean,
    ): Boolean {
        // A normal jump starts descending around tick 7 and lands near tick 12.
        // A normal hit lifts a level target for most of the sword window. Allow that
        // brief rise, but reject a target that actually stepped onto higher ground.
        val level = abs(levelDifference) <= 0.25 || (!targetGrounded && levelDifference in 0.0..1.05)
        return enabled && afterHit && origin == null && healthy && isolated &&
            (launchTick?.let { tick - it >= 16 } ?: true) &&
            (1f - strength) * period in 7f..9.5f &&
            (type == "zombie" || type == "husk" || type == "zombie_villager") &&
            distance in 1.7..2.9 && level
    }

    fun launched(tick: Int, pos: Vec3, slot: Int, item: Any) {
        selected = slot
        weapon = item
        origin = pos
        launchTick = tick
        afterHit = false
    }

    /** Only excuse being airborne over our own launch spot. Never excuse a shove off it. */
    fun airborneOrigin(tick: Int, pos: Vec3, grounded: Boolean): Vec3? {
        val start = origin ?: return null
        val age = tick - checkNotNull(launchTick)
        if (age !in 0..13 || (grounded && age > 0) || pos.y - start.y !in 0.0..1.35 ||
            (pos.x - start.x) * (pos.x - start.x) + (pos.z - start.z) * (pos.z - start.z) > 0.16) {
            origin = null
            return null
        }
        return start.takeUnless { grounded }
    }
}

internal fun LocalPlayer.safeJumpMotion(): Boolean =
    !isPassenger && !isMobilityRestricted && !onClimbable() &&
        !isInWater && !isInLava && !isOnFire && !isFallFlying && !abilities.flying &&
        !hasEffect(MobEffects.JUMP_BOOST) && !hasEffect(MobEffects.LEVITATION) &&
        !hasEffect(MobEffects.SLOW_FALLING) && hurtTime == 0

internal fun LocalPlayer.jumpWeapon() =
    mainHandItem.`is`(ItemTags.SWORDS) || mainHandItem.`is`(ItemTags.AXES)

internal fun clearLanding(safeColumn: (Int, Int) -> Boolean): Boolean {
    for (dx in -1..1) for (dz in -1..1) if (!safeColumn(dx, dz)) return false
    return true
}

private val unsafeFooting by lazy {
    setOf(Blocks.MAGMA_BLOCK, Blocks.SLIME_BLOCK, Blocks.ICE, Blocks.PACKED_ICE,
        Blocks.BLUE_ICE, Blocks.FROSTED_ICE, Blocks.HONEY_BLOCK, Blocks.SOUL_SAND)
}

internal fun ClientLevel.clearCounterSpace(origin: Vec3): Boolean {
    val feet = BlockPos.containing(origin)
    if (abs(origin.y - feet.y) > 0.01) return false
    return clearLanding { dx, dz ->
        val floor = feet.offset(dx, -1, dz)
        val state = getBlockState(floor)
        state.fluidState.isEmpty && state.isCollisionShapeFullBlock(this, floor) &&
            state.block !in unsafeFooting &&
            (1..4).all { getBlockState(floor.above(it)).isAir }
    }
}
