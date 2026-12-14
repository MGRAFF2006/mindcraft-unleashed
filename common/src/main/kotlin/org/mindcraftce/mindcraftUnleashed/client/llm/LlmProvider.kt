package org.mindcraftce.mindcraftUnleashed.client.llm

import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.client.llm.acp.AcpClient
import org.mindcraftce.mindcraftUnleashed.core.llm.ClaudeClient
import org.mindcraftce.mindcraftUnleashed.core.llm.GeminiClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmClient
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmProviders
import org.mindcraftce.mindcraftUnleashed.core.llm.LlmTuning
import org.mindcraftce.mindcraftUnleashed.core.llm.OpenAiClient
import org.mindcraftce.mindcraftUnleashed.core.llm.MindcraftClient

object LlmProvider {
    // same config instance so dashboard edits to maxTokens/temperature apply live
    fun create(config: LlmConfig, tuning: LlmTuning = LlmTuning.NONE): LlmClient = when (LlmProviders.kindOf(config.provider)) {
        LlmProviders.Kind.CLAUDE -> ClaudeClient(config)
        LlmProviders.Kind.GEMINI -> GeminiClient(config)
        LlmProviders.Kind.OPENAI -> OpenAiClient(config, tuning)
        LlmProviders.Kind.ACP -> AcpClient(config, lane = tuning.loop ?: "main")
        LlmProviders.Kind.MINDCRAFT -> MindcraftClient(config, tuning)
        LlmProviders.Kind.REPLAY -> ReplayLlmClient(LlmTranscripts.replay(config.replay), "brain")
    }

    // providers that need a client per role (openai cache key or acp process per lane)
    fun usesTuning(config: LlmConfig): Boolean {
        val kind = LlmProviders.kindOf(config.provider)
        return kind == LlmProviders.Kind.OPENAI || kind == LlmProviders.Kind.ACP
    }
}
