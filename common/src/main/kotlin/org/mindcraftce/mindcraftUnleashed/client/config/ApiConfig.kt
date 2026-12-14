package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class ApiConfig(
    val enabled: Boolean = false,
    val port: Int = 8081,
    val bindAddress: String = "127.0.0.1",
    val authKey: String = ""
)
