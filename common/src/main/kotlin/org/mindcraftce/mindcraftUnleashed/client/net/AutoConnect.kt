package org.mindcraftce.mindcraftUnleashed.client.net

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.config.MindcraftConfig
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchWorld
import org.mindcraftce.mindcraftUnleashed.client.persistence.ProfileLoader
import org.mindcraftce.mindcraftUnleashed.core.agent.BudgetGuard
import org.mindcraftce.mindcraftUnleashed.core.config.ConfigRefs
import org.slf4j.LoggerFactory

object AutoConnect {
    private val logger = LoggerFactory.getLogger("MindcraftConnect")
    private var connected = false
    private var connectAttempted = false
    // Spend limits follow the client session across world changes.
    private var budget: BudgetGuard? = null
    private var tickDelay = 0
    private var config: MindcraftConfig? = null
    private var configRefs = ConfigRefs.NONE
    private var onConnected: ((Agent) -> Unit)? = null

    fun init(config: MindcraftConfig, configRefs: ConfigRefs, onConnected: (Agent) -> Unit) {
        if (!config.server.autoConnect && !config.server.agentWithoutAutoConnect && !config.research.enabled) {
            logger.info("Auto-connect disabled")
            return
        }
        this.config = config
        this.configRefs = configRefs
        this.onConnected = onConnected
        if (config.server.autoConnect) logger.info("Will auto-connect to ${config.server.address}:${config.server.port}")
        else logger.info("Auto-connect disabled; the agent runs in whatever world is joined")
    }

    fun tick(client: Minecraft) {
        val config = config ?: return
        // research bot opens its own world, no server
        if (config.research.enabled) return ResearchWorld.tick(client, config)
        if (connected || !config.server.autoConnect) return
        if (connectAttempted) {
            // refused connection or login kick lands on DisconnectedScreen without a play phase disconnect
            if (config.server.autoReconnect && client.currentScreen() is DisconnectedScreen) scheduleReconnect(config)
            return
        }
        // ~2s for the client to init
        if (++tickDelay < 40) return
        if (client.player != null) {
            connected = true
            return
        }
        connectAttempted = true
        val address = "${config.server.address}:${config.server.port}"
        try {
            val serverAddress = ServerAddress.parseString(address)
            val serverInfo = ServerData("mindcraft", serverAddress.host, ServerData.Type.OTHER)
            serverInfo.ip = address
            logger.info("Connecting to $address...")
            ConnectScreen.startConnecting(client.currentScreen() ?: TitleScreen(), client, serverAddress, serverInfo, false, null)
        } catch (e: Exception) {
            logger.error("Failed to auto-connect: ${e.message}")
            connectAttempted = false
            tickDelay = 0
        }
    }

    fun onJoin(client: Minecraft) {
        val config = config ?: return
        logger.info("Connected to server")
        connected = true
        val gameDir = client.gameDirectory.toPath()
        val meter = budget ?: Agent.createBudget(config, gameDir).also { budget = it }
        val agent = Agent(config, ProfileLoader.load(gameDir, config.profile), client, configRefs, meter)
        agent.start()
        onConnected?.invoke(agent)
    }

    fun onDisconnect() {
        val config = config ?: return
        logger.info("Disconnected from server")
        connected = false
        if (config.server.autoConnect && config.server.autoReconnect) scheduleReconnect(config)
    }

    private fun scheduleReconnect(config: MindcraftConfig) {
        connected = false
        connectAttempted = false
        tickDelay = -config.server.reconnectDelaySeconds * 20
        logger.info("Will reconnect in ${config.server.reconnectDelaySeconds} seconds")
    }
}
