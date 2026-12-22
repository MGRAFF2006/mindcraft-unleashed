package org.mindcraftce.mindcraftUnleashed.client.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.io.path.createDirectories
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.mindcraftce.mindcraftUnleashed.core.config.DecisionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.LlmConfig
import org.mindcraftce.mindcraftUnleashed.core.config.ModelSelectionConfig
import org.mindcraftce.mindcraftUnleashed.core.config.VoiceConfig

@Serializable
data class MindcraftConfig(
    val version: Int = CONFIG_VERSION,
    val server: ServerConfig = ServerConfig(),
    // main endpoint for the brain, fallback for task and rp when unset
    @Volatile var llm: LlmConfig = LlmConfig(),
    @Volatile var taskLlm: LlmConfig? = null,
    @Volatile var rpLlm: LlmConfig? = null,
    @Volatile var modelSelection: ModelSelectionConfig = ModelSelectionConfig(),
    @Volatile var brainModelSelection: ModelSelectionConfig = ModelSelectionConfig(),
    @Volatile var rpModelSelection: ModelSelectionConfig = ModelSelectionConfig(),
    val api: ApiConfig = ApiConfig(),
    @Volatile var behavior: BehaviorConfig = BehaviorConfig(),
    val vision: VisionConfig = VisionConfig(),
    @Volatile var voice: VoiceConfig = VoiceConfig(),
    val unsafe: UnsafeConfig = UnsafeConfig(),
    @Volatile var decisions: DecisionConfig = DecisionConfig(),
    @Volatile var training: TrainingConfig = TrainingConfig(),
    @Volatile var packDev: PackDevConfig = PackDevConfig(),
    @Volatile var knowledge: KnowledgeConfig = KnowledgeConfig(),
    val research: ResearchConfig = ResearchConfig(),
    val profile: String = "default"
) {
    // Keep references alongside the resolved settings for the lifetime of the client.
    // Rejoining must never save a resolved environment value in place of its reference.
    @Transient @Volatile internal var references = ConfigRefs.NONE

    internal fun applySettings(update: SettingsUpdate.Result) {
        val next = update.config
        llm = next.llm
        taskLlm = next.taskLlm
        rpLlm = next.rpLlm
        modelSelection = next.modelSelection
        brainModelSelection = next.brainModelSelection
        rpModelSelection = next.rpModelSelection
        decisions = next.decisions
        voice = next.voice
        behavior = next.behavior
        references = update.refs
    }

    fun save(gameDir: Path, refs: ConfigRefs = references) {
        val file = configFile(gameDir)
        file.parent.createDirectories()
        file.writeText(ConfigRefs.encode(serializer(), this, refs) { path, raw ->
            logger.info("{} was set from {}; the dashboard edit replaced the reference", path, if (ConfigRefs.isSecret(path)) "***" else raw)
        })
    }

    companion object {
        private val logger = LoggerFactory.getLogger("MindcraftConfig")

        const val CONFIG_VERSION = 1

        fun configFile(gameDir: Path): Path = gameDir.resolve("config/mindcraft.json")

        fun load(
            gameDir: Path,
            env: (String) -> String? = System::getenv,
            readFile: (String) -> String? = ConfigRefs.readFileOrNull
        ): Pair<MindcraftConfig, ConfigRefs> {
            val file = configFile(gameDir)
            if (file.exists()) return ConfigRefs.decode(serializer(), file.readText(), env, readFile)
            return MindcraftConfig().also { it.save(gameDir) } to ConfigRefs.NONE
        }
    }
}
