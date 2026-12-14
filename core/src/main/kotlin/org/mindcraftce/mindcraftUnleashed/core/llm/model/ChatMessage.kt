package org.mindcraftce.mindcraftUnleashed.core.llm.model

import kotlinx.serialization.Serializable

@Serializable
data class ImageAttachment(
    val base64: String,
    val mimeType: String = "image/jpeg"
)

@Serializable
data class ChatMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: List<ToolCall>? = null,
    val toolCallId: String? = null,
    val name: String? = null,
    val images: List<ImageAttachment>? = null
)

fun List<ChatMessage>.systemText(): String? =
    filter { it.role == "system" }.mapNotNull { it.content }.ifEmpty { null }?.joinToString("\n\n")
