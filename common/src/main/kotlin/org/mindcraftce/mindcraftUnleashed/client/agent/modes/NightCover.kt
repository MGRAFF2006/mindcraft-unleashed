package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.core.BlockPos

/** Planning isn't protection. Take an idle gap to get under cover before the next attack. */
internal object NightCover {
    // Even a walls-only shelter needs a way out in the morning.
    fun canEnclose(allowPlace: Boolean, allowBreak: Boolean, canBreakOut: Boolean) =
        allowPlace && allowBreak && canBreakOut

    // A whole action can start and finish between two night-mode polls.
    fun idleGap(now: Long, since: Long?, lastActionEnd: Long) =
        since != null && now - maxOf(since, lastActionEnd) >= 2_000L

    fun vulnerable(ctx: NightContext, skyLight: Int, idle: Boolean): Boolean {
        // Leaves above the player's head don't turn an exposed forest into a safe building.
        val outside = ctx.openSky || skyLight >= 12
        return idle && NightSchedule.needsNightSafety(ctx.copy(openSky = outside)) &&
            !ctx.hostileNear && !ctx.safeOrHandling && !ctx.followingPlayer && !ctx.playerCompanionNear &&
            !NightSchedule.canStayOut(ctx.copy(busy = true))
    }

    fun canRetry(previous: BlockPos?, here: BlockPos, previousStock: Int, stock: Int): Boolean =
        previous == null || previous.distSqr(here) >= 16.0 || stock > previousStock
}
