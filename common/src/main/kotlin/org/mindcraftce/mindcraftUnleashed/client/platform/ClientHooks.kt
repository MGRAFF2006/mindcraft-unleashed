package org.mindcraftce.mindcraftUnleashed.client.platform

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.api.ApiServer
import org.mindcraftce.mindcraftUnleashed.client.compat.KEYBOARD_INPUT
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.hud.HudManager
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchMessages
import org.mindcraftce.mindcraftUnleashed.client.net.AutoConnect
import org.mindcraftce.mindcraftUnleashed.core.config.forResearch
import org.mindcraftce.mindcraftUnleashed.core.llm.MindcraftClient
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

// called by both fabric and neoforge entrypoints
object ClientHooks {
    private val logger = LoggerFactory.getLogger("MindcraftUnleashed")

    // mod log prefixes that look like chat senders
    private val SYSTEM_SENDERS = setOf("baritone", "system", "server", "minecraft")

    private val LEGACY_CODES = Regex("§.")
    private val WHISPER_FORMATS = listOf(
        Regex("^(\\w+) whispers to you: (.+)$"),
        // custom server whisper formats like "✉ ★ Alice → you » hi" or "Alice -> you » hi"
        Regex("^(?:[^\\w\\s\\[]+\\s*)*(?:\\[[^\\]]+]\\s*)*(?:[^\\w\\s]+\\s*)*(\\w+)\\s*(?:→|->)\\s*you\\s*[»:]\\s*(.+)$"),
    )
    // vanilla "<Name> msg" directly, plugin/custom formats need a tab list match
    private val VANILLA_CHAT = Regex("^<(\\w+)>\\s+(.+)$")
    private val PLUGIN_CHAT = listOf(
        // matches "Name: msg", "★ Name » msg", "[World] ★ Name » msg", "[Rank] Name: msg"
        Regex("^(?:\\[[^\\]]+]\\s*)*(?:[^\\w\\s]+\\s*)*(\\w+)\\s*[»:]\\s+(.+)$"),
        Regex("^\\[(\\w+)]\\s+(.+)$"),
    )

    var agent: Agent? = null
        private set
    var apiServer: ApiServer? = null
        private set

    fun initialize() {
        val platform = Platform.INSTANCE
        logger.info("Mindcraft Unleashed $BuildInfo initializing (${platform.loaderName})...")
        fun version(prefix: String) = platform.loadedMods()
            .firstOrNull { it.id == prefix || it.id.startsWith("$prefix-") || it.id.startsWith("${prefix}_") }?.version.orEmpty()
        MindcraftClient.clientInfo = MindcraftClient.ClientInfo(version("mindcraft"), version("minecraft"), platform.loaderName)

        val gameDir = platform.gameDir
        val (config, configRefs) = MindcraftConfig.load(gameDir)
        if (config.research.enabled) config.behavior.forResearch()
        logger.info("Config file: ${MindcraftConfig.configFile(gameDir).toAbsolutePath()}")
        logger.info("Config loaded: server=${config.server.address}:${config.server.port}, " +
            "llm=${config.llm.provider}/${config.llm.model}, profile=${config.profile}")

        HudManager.register()

        AutoConnect.init(config, configRefs) { createdAgent ->
            agent = createdAgent
            logger.info("Agent '${createdAgent.profile.name}' created")

            if (config.api.enabled) apiServer = ApiServer(createdAgent, config.api).also { it.start() }
        }

        Runtime.getRuntime().addShutdownHook(Thread { stopAll() })

        logger.info("Mindcraft Unleashed initialized")
    }

    private val stopped = AtomicBoolean(false)
    @Volatile private var exitWatch: Thread? = null

    private fun stopAll() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { agent?.shutdown() }
        runCatching { apiServer?.stop() }
    }

    // other mods' worker threads can keep the jvm alive after Minecraft.stop()
    private fun watchForExit() {
        if (exitWatch != null) return
        val main = Thread.currentThread()
        exitWatch = Thread({
            runCatching { main.join() }
            stopAll()
            runCatching { Thread.sleep(5_000) }
            logger.info("The game has quit; ending the process")
            System.exit(0)
        }, "mindcraft-exit-watch").apply {
            isDaemon = true
            start()
        }
    }

    // Apply server-side item completion before vanilla processes held use this tick.
    fun onClientTickStart() {
        agent?.inventoryOps?.tickMeal()
        agent?.shieldRoutine?.tick()
    }

    fun onClientTickEnd(client: Minecraft) {
        watchForExit()
        agent?.tick()
        AutoConnect.tick(client)
    }

    fun onPlayerChat(raw: String, senderName: String?, signedContent: String?) {
        if (agent?.config?.research?.enabled == true) {
            ResearchMessages.add(raw)
            return
        }
        val cleanSender = senderName?.trim().orEmpty()
        val cleanContent = signedContent?.trim().orEmpty()
        if (cleanSender.isNotEmpty() && cleanContent.isNotEmpty()) {
            val self = setOfNotNull(agent?.profile?.name, Minecraft.getInstance().user.name)
            if (cleanSender in self || cleanSender.lowercase() in SYSTEM_SENDERS) return
            val cleaned = LEGACY_CODES.replace(raw, "").trim()
            val isWhisper = WHISPER_FORMATS.any { it.containsMatchIn(cleaned) }
            agent?.onChatMessage(cleanSender, cleanContent, whisper = isWhisper)
            return
        }
        onGameMessage(raw, false)
    }

    fun onGameMessage(raw: String, overlay: Boolean, system: Component? = null) {
        if (agent?.config?.research?.enabled == true) ResearchMessages.add(raw)
        if (overlay) return
        if (system != null) {
            agent?.deathWatcher?.onSystemMessage(raw, system)
            agent?.onWorldSystemMessage(raw, system)
        }
        if (agent?.config?.research?.enabled == true) return
        val online = runCatching { Minecraft.getInstance().connection?.onlinePlayers?.map { it.profile.name() } }.getOrNull().orEmpty()
        val parsed = parseChatLine(raw, online) ?: return
        // account name can differ from profile name
        val self = setOfNotNull(agent?.profile?.name, Minecraft.getInstance().user.name)
        if (parsed.sender in self || parsed.sender.lowercase() in SYSTEM_SENDERS) return
        agent?.onChatMessage(parsed.sender, parsed.content, whisper = parsed.whisper)
    }

    data class ParsedChat(val sender: String, val content: String, val whisper: Boolean)

    internal fun parseChatLine(raw: String, onlinePlayers: Collection<String>): ParsedChat? {
        val cleaned = LEGACY_CODES.replace(raw, "").trim()
        if (cleaned.isEmpty()) return null
        WHISPER_FORMATS.firstNotNullOfOrNull { it.find(cleaned) }?.let { m ->
            return ParsedChat(m.groupValues[1], m.groupValues[2], whisper = true)
        }
        VANILLA_CHAT.find(cleaned)?.let { m ->
            return ParsedChat(m.groupValues[1], m.groupValues[2], whisper = false)
        }
        val m = PLUGIN_CHAT.firstNotNullOfOrNull { it.find(cleaned) } ?: return null
        return m.takeIf { it.groupValues[1] in onlinePlayers }?.let {
            ParsedChat(it.groupValues[1], it.groupValues[2], whisper = false)
        }
    }

    fun onJoin(client: Minecraft) = AutoConnect.onJoin(client)

    fun onDisconnect() {
        // Retire the entire session, including its coroutine scopes and HTTP handlers.
        // Reconnecting creates a fresh agent and restores only the joined world's memory.
        val previous = agent
        previous?.inventoryOps?.releaseMeal()
        previous?.shieldRoutine?.release()
        agent = null
        apiServer?.stop()
        apiServer = null
        previous?.shutdown()
        HudManager.clearFeed()
        AutoConnect.onDisconnect()
    }

    val keyCategoryId: Identifier = Identifier.fromNamespaceAndPath("mindcraft-unleashed", "main")

    fun toggleHudKey(category: KeyMapping.Category) =
        KeyMapping("key.mindcraft-unleashed.toggle_hud", KEYBOARD_INPUT, InputConstants.KEY_F6, category)

    fun operatorKey(category: KeyMapping.Category) =
        KeyMapping("key.mindcraft-unleashed.operator", KEYBOARD_INPUT, InputConstants.KEY_F7, category)

    fun openOperator(client: Minecraft) = OperatorScreen.open(client, agent)

    fun onHudToggle() {
        HudManager.visible = !HudManager.visible
    }

    fun renderHud(ctx: GuiGraphicsExtractor) {
        OperatorScreen.onHudFrame()
        HudManager.render(ctx)
    }
}
