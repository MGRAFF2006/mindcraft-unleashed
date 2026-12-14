package org.mindcraftce.mindcraftUnleashed.core.config

import kotlinx.serialization.Serializable

@Serializable
data class BehaviorConfig(
    var waterSafety: Boolean = true,
    var autoEat: Boolean = true,
    var selfDefense: Boolean = true,
    var dangerAvoidance: Boolean = true,
    var torchPlace: Boolean = false,
    var autoCollect: Boolean = false,
    var equipGear: Boolean = true,
    var nightSafety: Boolean = true,
    var idleLook: Boolean = true,
    var rpAgent: Boolean = true,
    var selfPrompter: Boolean = false,
    // false falls back to the old single loop
    var brainEnabled: Boolean = true,
    // 0 = off
    var brainCheckInSeconds: Int = 60,
    var autoRespawn: Boolean = true,
    var greetOnJoin: Boolean = true,
    val defaultGoal: String = "",
    // without a goal uses maxCommandsPerTurn, otherwise scales per goal up to maxCommandsHardCap
    val maxCommandsPerTurn: Int = 10,
    val maxCommandsPerGoal: Int = 20,
    val maxCommandsHardCap: Int = 80,
    val maxCommandsPerResponse: Int = 12,
    // nudges when a directive stops without taskDone/taskBlocked, 0 = off
    val maxSelfContinues: Int = 2,
    val actionTimeoutMs: Long = 60_000,
    // 0 = unlimited
    val maxTravelBlocks: Int = 256,
    // max 600s
    val scriptTimeoutMs: Long = 30_000,
    val modeCheckIntervalTicks: Int = 5,
    val modeCooldownMs: Long = 6_000,
    val historyWindowSize: Int = 20,
    val baritoneAllowSprint: Boolean = true,
    val baritoneAllowParkour: Boolean = true,
    val baritoneAllowBreak: Boolean = true,
    val baritoneAllowPlace: Boolean = true,
    // auto taskBlocked after N identical tool failures, 0 = off
    val maxRepeatedToolFailures: Int = 3,
    // auto taskBlocked after N stalled failed actions, 0 = off
    val maxConsecutiveFailedActions: Int = 5,
    var agentMode: AgentMode = AgentMode.RP,
    var proactiveness: Proactiveness = Proactiveness.BALANCED,
    var playstyle: PlaystylePreference = PlaystylePreference.AUTO,
    // lets brain run simple one-step quickActions directly
    var fastMacros: Boolean = true,
    var socialFrontEnd: Boolean = true,
    var autonomousDrives: Boolean = true,
    var reflectorEnabled: Boolean = true,
    // legacy RpAgent rewrite of brain say(), off so brain talks directly
    var rpRewrite: Boolean = false,
    var autoEscalateTaskModel: Boolean = false
) {
    val effectiveSocialFrontEnd: Boolean get() = agentMode == AgentMode.RP && socialFrontEnd
    val effectiveAutonomousDrives: Boolean
        get() = autonomousDrives && proactiveness.allowsIdleInitiative &&
            (agentMode == AgentMode.RP || proactiveness == Proactiveness.AUTONOMOUS)
    val effectiveReflector: Boolean get() = agentMode == AgentMode.RP && reflectorEnabled
    val effectiveRpRewrite: Boolean get() = agentMode == AgentMode.RP && rpRewrite
}

fun BehaviorConfig.forResearch() {
    waterSafety = false
    autoEat = false
    selfDefense = false
    dangerAvoidance = false
    torchPlace = false
    autoCollect = false
    equipGear = false
    nightSafety = false
    idleLook = false
    rpAgent = false
    selfPrompter = false
    brainEnabled = false
    greetOnJoin = false
    proactiveness = Proactiveness.PASSIVE
    fastMacros = false
    socialFrontEnd = false
    autonomousDrives = false
    reflectorEnabled = false
    rpRewrite = false
    autoEscalateTaskModel = false
}
