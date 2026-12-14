package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable

@Serializable
data class UnsafeConfig(
    val http: HttpAccessConfig = HttpAccessConfig(),
    val webSearch: WebSearchConfig = WebSearchConfig(),
    val workspace: WorkspaceConfig = WorkspaceConfig(),
)

@Serializable
data class HttpAccessConfig(
    val enabled: Boolean = false,
    val methods: List<String> = listOf("GET"),
    // allowed hosts (subdomains too), empty = any public host
    val allowHosts: List<String> = emptyList(),
    val allowPrivateNetwork: Boolean = false,
    val maxResponseKb: Int = 256,
    val timeoutSeconds: Int = 20,
)

@Serializable
data class WebSearchConfig(
    val enabled: Boolean = false,
    // "searxng" (needs url with json format), "brave" (needs apiKey) or "openrouter"
    val provider: String = "searxng",
    val url: String = "",
    val apiKey: String = "",
    val language: String = "",
    val maxResults: Int = 6,
    val timeoutSeconds: Int = 15,
    // openrouter model, bot's own model when blank
    val model: String = "",
)

@Serializable
data class WorkspaceConfig(
    val enabled: Boolean = false,
    // <gameDir>/mindcraft/workspace when blank
    val dir: String = "",
    val maxFileKb: Int = 512,
    val maxTotalMb: Int = 100,
    val allowRun: Boolean = true,
)
