package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent

interface Mode {
    val name: String
    fun isEnabled(behavior: BehaviorConfig): Boolean
    val runsWhileBusy: Boolean get() = false
    // negative uses config default
    val cooldownMs: Long get() = -1L
    val urgent: Boolean get() = false
    fun isUrgentCondition(agent: Agent): Boolean = false
    val isEscaping: Boolean get() = false
    // owns movement, camera or hands, can't overlap others
    val exclusive: Boolean get() = false
    val survivalOnly: Boolean get() = false
    fun shouldTrigger(agent: Agent): Boolean
    suspend fun execute(agent: Agent)
    fun reset() {}
}
