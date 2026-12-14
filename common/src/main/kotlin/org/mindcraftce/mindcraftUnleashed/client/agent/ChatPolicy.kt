package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.core.agent.ChatAddressing
import org.mindcraftce.mindcraftUnleashed.core.agent.Chattiness
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.decision.DecisionService

internal enum class PreemptReason { NONE, STOP, NEW_TASK }

internal object ChatPolicy {
    private val EXPLICIT_STOP_PHRASES = setOf(
        "stop", "stop it", "stop that", "cancel", "cancel that",
        "abort", "halt", "nevermind", "never mind", "stop please", "please stop"
    )

    fun effectiveChattiness(mode: AgentMode, profileChattiness: Chattiness): Chattiness =
        if (mode == AgentMode.HELPER && profileChattiness != Chattiness.CHATTY) Chattiness.QUIET
        else profileChattiness

    fun shouldRewriteWithRp(behavior: BehaviorConfig, fromTask: Boolean, rpAgentEnabled: Boolean): Boolean {
        if (behavior.agentMode == AgentMode.HELPER) return false
        if (!fromTask) return behavior.effectiveRpRewrite && rpAgentEnabled
        return rpAgentEnabled
    }

    fun shouldPreemptOnChat(
        mode: AgentMode,
        route: ChatAddressing.Route,
        intent: String?,
        message: String,
        busy: Boolean,
        botNames: Set<String> = emptySet()
    ): PreemptReason {
        if (!busy || route != ChatAddressing.Route.BRAIN) return PreemptReason.NONE
        if (intent == DecisionService.INTENT_STOP) return PreemptReason.STOP
        if (intent == null && isExplicitStopMessage(message, botNames)) {
            return PreemptReason.STOP
        }
        if (mode == AgentMode.HELPER && intent == DecisionService.INTENT_TASK) {
            return PreemptReason.NEW_TASK
        }
        return PreemptReason.NONE
    }

    fun isExplicitStopMessage(message: String, botNames: Set<String> = emptySet()): Boolean {
        var cleaned = message.trim()
        if (cleaned.startsWith("(voice)", ignoreCase = true)) {
            cleaned = cleaned.substring(7).trim()
        }
        val names = botNames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.sortedByDescending { it.length }
        for (name in names) {
            val stripped = cleaned.removePrefix("@").trimStart()
            if (stripped.lowercase().startsWith(name) &&
                (stripped.length == name.length || !stripped[name.length].isLetterOrDigit())
            ) {
                cleaned = stripped.substring(name.length).trimStart(',', ':', ' ', '!', '-')
                break
            }
        }
        val normalized = cleaned.trimEnd('!', '.', '?', ' ')
            .replace(Regex("\\s+"), " ")
            .lowercase()
        return normalized in EXPLICIT_STOP_PHRASES
    }
}
