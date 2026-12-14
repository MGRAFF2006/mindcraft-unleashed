package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import kotlinx.coroutines.delay
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

internal class StayAfloat(private val graceMs: Long = 1_000L) {
    private var dryMs = -1L

    // null when done, otherwise if jump should be held
    fun tick(inWater: Boolean, onGround: Boolean, pathing: Boolean, nowMs: Long): Boolean? {
        if (pathing || onGround) return null
        if (inWater) {
            dryMs = -1L
            return true
        }
        if (dryMs < 0) dryMs = nowMs
        return if (nowMs - dryMs >= graceMs) null else false
    }

    companion object {
        fun needed(inWater: Boolean, onGround: Boolean, pathing: Boolean) = inWater && !onGround && !pathing
    }
}

class WaterSafetyMode : Mode {
    override val name = "waterSafety"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.waterSafety
    override val runsWhileBusy = true
    override val survivalOnly = true
    override val cooldownMs = 2_000L

    override fun shouldTrigger(agent: Agent): Boolean {
        val player = agent.client.player ?: return false
        return StayAfloat.needed(player.isInWater, player.onGround(), agent.navigation.isPathing)
    }

    override suspend fun execute(agent: Agent) {
        val player = agent.client.player ?: return
        val jump = agent.client.options.keyJump
        val afloat = StayAfloat()
        var held = false
        try {
            while (true) {
                onMainThread {
                    afloat.tick(player.isInWater, player.onGround(), agent.navigation.isPathing, System.currentTimeMillis())
                        ?.also {
                            jump.isDown = it
                            held = true
                        }
                } ?: break
                delay(50)
            }
        } finally {
            if (held) cleanup { onMainThread { jump.isDown = false } }
        }
    }
}
