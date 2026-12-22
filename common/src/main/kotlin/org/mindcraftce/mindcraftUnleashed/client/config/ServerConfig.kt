package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class ServerConfig(
    val address: String = "localhost",
    val port: Int = 25565,
    val autoConnect: Boolean = true,
    val autoReconnect: Boolean = true,
    val reconnectDelaySeconds: Int = 5,
    val agentWithoutAutoConnect: Boolean = false,
    val persistAgentState: Boolean = true
)
