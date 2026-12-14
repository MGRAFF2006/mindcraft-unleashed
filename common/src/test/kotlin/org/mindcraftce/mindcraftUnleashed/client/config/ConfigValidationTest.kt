package org.mindcraftce.mindcraftUnleashed.client.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelChoiceConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig

class ConfigValidationTest {

    private fun warnings(config: MindcraftConfig) = ConfigValidation.warningsFor(config)

    @Test
    fun defaultConfigHasNoWarnings() {
        assertEquals(emptyList<String>(), warnings(MindcraftConfig()))
    }

    @Test
    fun unknownProviderRequiresBaseUrl() {
        val missingUrl = MindcraftConfig(llm = LlmConfig(provider = "my-custom-thing"))
        assertTrue(warnings(missingUrl).any { "unknown provider" in it && it.startsWith("llm:") })

        val withUrl = MindcraftConfig(llm = LlmConfig(provider = "my-custom-thing", baseUrl = "http://host:9/v1"))
        assertTrue(warnings(withUrl).none { "unknown provider" in it })
    }

    @Test
    fun cloudProvidersRequireApiKey() {
        val openRouter = MindcraftConfig(llm = LlmConfig(provider = "openrouter"))
        assertTrue(warnings(openRouter).any { "requires an apiKey" in it })

        val lmStudio = MindcraftConfig(llm = LlmConfig(provider = "lmstudio"))
        assertTrue(warnings(lmStudio).none { "requires an apiKey" in it })
    }

    @Test
    fun blankModelFlaggedWithPath() {
        val config = MindcraftConfig(
            llm = LlmConfig(model = "qwen3"),
            taskLlm = LlmConfig(model = "")
        )
        val w = warnings(config)
        assertTrue(w.any { it.startsWith("taskLlm:") && "model is blank" in it })
        assertTrue(w.none { it.startsWith("llm:") })
    }

    @Test
    fun modelSelectionErrorsFlagged() {
        val noModels = MindcraftConfig(modelSelection = ModelSelectionConfig(enabled = true))
        assertTrue(warnings(noModels).any { "no enabled models" in it })

        val badDefault = MindcraftConfig(modelSelection = ModelSelectionConfig(
            enabled = true, defaultTaskModel = "smart",
            models = listOf(ModelChoiceConfig(id = "fast", llm = LlmConfig()))
        ))
        assertTrue(warnings(badDefault).any { "defaultTaskModel 'smart'" in it })

        val dupes = MindcraftConfig(modelSelection = ModelSelectionConfig(
            enabled = true,
            models = listOf(
                ModelChoiceConfig(id = "fast", llm = LlmConfig()),
                ModelChoiceConfig(id = "fast", llm = LlmConfig())
            )
        ))
        assertTrue(warnings(dupes).any { "duplicate model ids" in it })

        val badRosterEndpoint = MindcraftConfig(modelSelection = ModelSelectionConfig(
            enabled = true,
            models = listOf(ModelChoiceConfig(id = "smart", llm = LlmConfig(provider = "openai")))
        ))
        assertTrue(warnings(badRosterEndpoint).any {
            it.startsWith("modelSelection.models['smart']") && "requires an apiKey" in it
        })
    }

    @Test
    fun exposedApiRequiresAuthKey() {
        val openAll = MindcraftConfig(api = ApiConfig(enabled = true, bindAddress = "0.0.0.0"))
        assertTrue(warnings(openAll).any { it.startsWith("api:") })

        val localOnly = MindcraftConfig(api = ApiConfig(enabled = true))
        assertTrue(warnings(localOnly).none { it.startsWith("api:") })

        val withKey = MindcraftConfig(api = ApiConfig(enabled = true, bindAddress = "0.0.0.0", authKey = "s3cret"))
        assertTrue(warnings(withKey).none { it.startsWith("api:") })

        val disabled = MindcraftConfig(api = ApiConfig(enabled = false, bindAddress = "0.0.0.0"))
        assertTrue(warnings(disabled).none { it.startsWith("api:") })
    }

    @Test
    fun visionWarningsGatedByEnabled() {
        val invalid = VisionConfig(
            enabled = false, resolution = "1080p", jpegQuality = 0, threads = 0,
            maxDistance = 8, captureIntervalMs = 100, source = "webgl", llmAttach = "always"
        )
        assertTrue(warnings(MindcraftConfig(vision = invalid)).none { it.startsWith("vision:") })

        val w = warnings(MindcraftConfig(vision = invalid.copy(enabled = true)))
        assertTrue(w.any { "unknown resolution '1080p'" in it })
        assertTrue(w.any { "jpegQuality 0 out of range" in it })
        assertTrue(w.any { "threads must be >= 1" in it })
        assertTrue(w.any { "maxDistance 8 is below 16" in it })
        assertTrue(w.any { "captureIntervalMs 100 is very aggressive" in it })
        assertTrue(w.any { "unknown source 'webgl'" in it })
        assertTrue(w.any { "unknown llmAttach 'always'" in it })
    }

    @Test
    fun llmAttachRequiresVisionCapableTaskEndpoint() {
        val withoutVision = MindcraftConfig(vision = VisionConfig(enabled = true, llmAttach = "auto"))
        assertTrue(warnings(withoutVision).any { "supportsVision" in it })

        val withVision = MindcraftConfig(
            vision = VisionConfig(enabled = true, llmAttach = "auto"),
            taskLlm = LlmConfig(supportsVision = true)
        )
        assertTrue(warnings(withVision).none { "supportsVision" in it })
    }
}
