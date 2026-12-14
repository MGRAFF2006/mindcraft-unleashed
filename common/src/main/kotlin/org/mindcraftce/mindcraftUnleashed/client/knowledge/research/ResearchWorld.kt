package org.mindcraftce.mindcraftUnleashed.client.knowledge.research

import it.unimi.dsi.fastutil.booleans.BooleanConsumer
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.BackupConfirmScreen
import net.minecraft.client.gui.screens.ConfirmScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.world.Difficulty
import net.minecraft.world.level.GameType
import net.minecraft.world.level.LevelSettings
import net.minecraft.world.level.WorldDataConfiguration
import net.minecraft.world.level.levelgen.WorldOptions
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.flatWorldDimensions
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.slf4j.LoggerFactory

// opens or creates the local research world from the title screen and accepts load prompts
object ResearchWorld {
    private val logger = LoggerFactory.getLogger("MindcraftResearch")
    private var attempted = false
    private var wait = 0
    private var stuckTicks = 0
    private var freshDone = false

    private val PROMPTS = setOf(
        "selectWorld.warning.experimental.title",
        "selectWorld.warning.deprecated.title",
        "selectWorld.warning.lowDiskSpace.title",
    )

    fun inside(client: Minecraft, config: MindcraftConfig): Boolean =
        config.research.enabled &&
            client.level != null &&
            client.isLocalServer &&
            client.singleplayerServer?.worldData?.levelName == config.research.world

    fun tick(client: Minecraft, config: MindcraftConfig) {
        if (!config.research.enabled) return
        if (client.level != null) {
            attempted = false
            wait = 0
            stuckTicks = 0
            return
        }
        if (attempted) return answerPrompt(client)
        if (client.currentScreen() !is TitleScreen || ++wait < 60) return
        attempted = true
        val name = config.research.world
        try {
            val flows = client.createWorldOpenFlows()
            if (config.research.freshWorld && !freshDone && client.levelSource.levelExists(name)) {
                logger.info("Research world: deleting last session's '{}' for a fresh one", name)
                client.levelSource.createAccess(name).use { it.deleteLevel() }
            }
            freshDone = true
            if (client.levelSource.levelExists(name)) {
                logger.info("Opening the research world '{}'", name)
                flows.openWorld(name) {
                    attempted = false
                    wait = -200
                }
            } else {
                logger.info("Making the research world '{}' (flat, creative, peaceful, cheats on)", name)
                val settings = LevelSettings(
                    name,
                    GameType.CREATIVE,
                    LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                    true,
                    WorldDataConfiguration.DEFAULT,
                )
                flows.createFreshLevel(name, settings, WorldOptions(0L, false, false), { flatWorldDimensions(it) }, TitleScreen())
            }
        } catch (e: Exception) {
            logger.error("Could not open the research world: {}", e.toString())
            attempted = false
            wait = -600
        }
    }

    private fun answerPrompt(client: Minecraft) {
        val screen = client.currentScreen() ?: return
        val key = (screen.title.contents as? TranslatableContents)?.key
        try {
            when {
                screen is ConfirmScreen && key in PROMPTS -> {
                    logger.info("Research world: answering yes to '{}'", screen.title.string)
                    (field(ConfirmScreen::class.java, "callback").get(screen) as BooleanConsumer).accept(true)
                }
                screen is BackupConfirmScreen -> {
                    logger.info("Research world: opening without a backup ('{}')", screen.title.string)
                    (field(BackupConfirmScreen::class.java, "onProceed").get(screen) as BackupConfirmScreen.Listener).proceed(false, false)
                }
                screen !is TitleScreen && ++stuckTicks % 600 == 0 ->
                    logger.warn("Research world: still waiting on screen {} ('{}')", screen.javaClass.name, screen.title.string)
            }
        } catch (e: ReflectiveOperationException) {
            logger.error("Research world: could not answer '{}': {}", screen.title.string, e.toString())
        }
    }

    private fun field(cls: Class<out Screen>, name: String) = cls.getDeclaredField(name).apply { isAccessible = true }
}
