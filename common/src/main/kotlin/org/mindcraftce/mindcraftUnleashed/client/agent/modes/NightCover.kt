package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

/** Planning isn't protection. Take an idle gap to get under cover before the next attack. */
internal object NightCover {
    // Even a walls-only shelter needs a way out in the morning.
    fun canEnclose(allowPlace: Boolean, allowBreak: Boolean, canBreakOut: Boolean) =
        allowPlace && allowBreak && canBreakOut

    class Options(val bed: Boolean, knownShelter: Boolean, canBuild: Boolean) {
        val available = bed || knownShelter || canBuild
    }

    data class Owner(val playerId: Int, val goalId: String, val generation: Int, val day: Long)

    // Dusk is raised once. A temporary deferral must not consume the night's attempt.
    class Fallback {
        @Volatile var pending = false
            private set

        @Volatile private var attemptedBy: Owner? = null

        fun arm() {
            attemptedBy = null
            pending = true
        }

        fun clear() {
            attemptedBy = null
            pending = false
        }

        // Combat can cancel travel before it returns a result. Only defer local
        // cover while the preferred route still has its first attempt available.
        fun deferLocalCover(owner: Owner) = attemptedBy != owner

        fun start(options: Options, canAct: Boolean, owner: Owner? = null, interrupt: () -> Unit): Boolean {
            if (!pending || !canAct || !options.available) return false
            attemptedBy = owner
            pending = false
            interrupt()
            return true
        }
    }

    // A null result means the bed or saved shelter failed and building was unavailable.
    fun fallbackFailure(result: ToolResult?): String? = when {
        result == null -> "No usable bed or safe shelter here."
        result.status == ToolStatus.CANCELLED -> null
        !result.succeeded || NightSchedule.shelterFailed(result.text) ||
            result.text.startsWith("Shelter not started:") || result.text.startsWith("Can't build a shelter") ->
            result.text.take(180)
        else -> null
    }

    // A whole action can start and finish between two night-mode polls.
    fun idleGap(now: Long, since: Long?, lastActionEnd: Long) =
        since != null && now - maxOf(since, lastActionEnd) >= 2_000L

    fun vulnerable(ctx: NightContext, idle: Boolean): Boolean {
        return idle && NightSchedule.needsNightSafety(ctx) &&
            !ctx.hostileNear && !ctx.safeOrHandling && !ctx.followingPlayer && !ctx.playerCompanionNear &&
            !NightSchedule.canStayOut(ctx.copy(busy = true))
    }

    fun canRetry(previous: BlockPos?, here: BlockPos, previousStock: Int, stock: Int): Boolean =
        previous == null || previous.distSqr(here) >= 16.0 || stock > previousStock
}
