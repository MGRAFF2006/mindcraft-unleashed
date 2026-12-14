package org.mindcraftce.mindcraftUnleashed.core.agent

object RecoveryPolicy {
    const val DESPAWN_MS = 300_000L
    const val REPEAT_WINDOW_MS = 600_000L
    const val SAME_SPOT_BLOCKS = 16.0
    // slow walking pace to cover path detours
    const val TRAVEL_BLOCKS_PER_S = 4.0
    const val PICKUP_MARGIN_MS = 30_000L

    sealed interface Decision {
        data class Recover(val deadlineAt: Long) : Decision
        data class Skip(val reason: String) : Decision
        data class Abandon(val reason: String) : Decision
    }

    fun decide(
        death: DeathRecord,
        earlier: List<DeathRecord>,
        recovering: DeathRecord?,
        now: Long,
        respawn: Triple<Int, Int, Int>,
        respawnDimension: String,
        isDay: Boolean,
    ): Decision {
        if (recovering != null) {
            val sameSpot = death.dimension == recovering.dimension &&
                death.distanceTo(recovering.x, recovering.y, recovering.z) <= SAME_SPOT_BLOCKS
            return Decision.Abandon(
                if (sameSpot) "recovery abandoned: died again at the same spot"
                else "recovery abandoned: died again on the way back"
            )
        }
        if (death.itemsLost.isEmpty()) return Decision.Skip("nothing was dropped (keepInventory, or the inventory was empty)")
        if (death.dimension != respawnDimension) {
            return Decision.Skip("the drops are in ${death.dimension} and you respawned in $respawnDimension")
        }
        val distance = death.distanceTo(respawn.first, respawn.second, respawn.third)
        val arriveAt = now + (distance / TRAVEL_BLOCKS_PER_S * 1000).toLong()
        val deadline = death.at + DESPAWN_MS
        if (arriveAt + PICKUP_MARGIN_MS > deadline) {
            return Decision.Skip("the drops are ~${distance.toInt()} blocks away and would despawn before you got there")
        }
        if (!isDay && death.killedByMob) {
            return Decision.Skip("it is night and ${death.killer ?: "a mob"} killed you there; it is still waiting")
        }
        val repeat = earlier.lastOrNull {
            death.at - it.at in 0..REPEAT_WINDOW_MS && it.dimension == death.dimension &&
                death.distanceTo(it.x, it.y, it.z) <= SAME_SPOT_BLOCKS
        }
        if (repeat != null) {
            return Decision.Skip("you already died there ${(death.at - repeat.at) / 60_000} min ago; the spot is not safe")
        }
        return Decision.Recover(deadline)
    }

    fun isDay(timeOfDay: Long): Boolean = Math.floorMod(timeOfDay, 24000L) < 12000L
}
