package org.mindcraftce.mindcraftUnleashed.client.persistence

import org.mindcraftce.mindcraftUnleashed.core.config.BotProfile
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText

object ProfileLoader {
    private val logger = LoggerFactory.getLogger("MindcraftConfig")

    fun load(gameDir: Path, profileName: String): BotProfile {
        val file = gameDir.resolve("config/profiles/$profileName.json")
        if (!file.exists()) return BotProfile()
        val (profile, refs) = ConfigRefs.decode(BotProfile.serializer(), file.readText())
        refs.warnings.forEach { logger.warn("Profile '{}': {}", profileName, it) }
        return profile
    }
}
