package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.registries.Registries
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object EnvironmentTool : Tool {
    override val name = "environment"
    override val description = "Facts about where you are and what you can use: section=server (world or server, address, " +
        "brand such as Paper/Fabric, game mode, difficulty, players online), mods (loader, installed mods, which mods' " +
        "blocks/items exist, server data packs and plugins seen from the client), bot (your models, voice, vision, " +
        "scripting, saved skills, enabled extras), or all (default). Ask before guessing what a server has."
    override val parameters = listOf(
        ToolParameter("section", "string", "server, mods, bot or all", required = false, enum = listOf("all", "server", "mods", "bot"))
    )
    override val isAction = false

    private val PLATFORM_MODS = Regex("^(java|minecraft|mixinextras|fabricloader|neoforge|fml.*|fabric-.*|fabric|fabric-api.*|.*-api-.*|.*-api|kotlin.*)$")

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val section = args.stringArg("section")?.lowercase()?.takeIf { it in setOf("server", "mods", "bot") } ?: "all"
        return buildString {
            if (section == "all" || section == "server") appendLine(onMainThread { server(agent) })
            if (section == "all" || section == "mods") appendLine(onMainThread { mods(agent) })
            if (section == "all" || section == "bot") appendLine(bot(agent))
        }.trim()
    }

    private fun server(agent: Agent): String = buildString {
        val mc = agent.client
        val level = mc.level ?: return "Server: not in a world"
        val conn = mc.connection
        val data = mc.currentServer
        appendLine("== Server and world ==")
        appendLine(when {
            data != null -> "Multiplayer: ${data.name} (${data.ip})" + if (mc.isLocalServer) " (hosted by this client)" else ""
            mc.hasSingleplayerServer() -> "Singleplayer world (this client hosts it)"
            else -> "Multiplayer (address unknown)"
        })
        conn?.serverBrand()?.let { appendLine("Server software: $it") }
        val info = level.levelData
        val mode = mc.gameMode?.playerMode?.name?.lowercase() ?: "unknown"
        appendLine("Game mode: $mode | Difficulty: ${info.difficulty.name.lowercase()}" + (if (info.isHardcore) " (hardcore)" else ""))
        val day = agent.worldReader.getTimeOfDay()
        appendLine("Dimension: ${level.dimension().identifier()} | Biome: ${agent.worldReader.getBiome()} | " +
            "Time: ${agent.worldReader.getTimeOfDayName()} ($day) | Weather: ${agent.worldReader.getWeather()}")
        val players = conn?.onlinePlayers?.map { it.profile.name() }?.sorted().orEmpty()
        appendLine("Players online (${players.size}): ${players.take(40).joinToString().ifEmpty { "-" }}" + if (players.size > 40) ", ..." else "")
        // plugins register commands as "<plugin>:<command>", vanilla is "minecraft:..."
        val namespaces = conn?.commands?.root?.children?.mapNotNull { it.name.substringBefore(':', "").ifEmpty { null } }
            ?.filter { it != "minecraft" && it != "bukkit" }?.groupingBy { it }?.eachCount().orEmpty()
        if (namespaces.isNotEmpty()) appendLine("Server command groups (plugins or mods): " +
            namespaces.entries.sortedByDescending { it.value }.take(30).joinToString { "${it.key} (${it.value})" })
    }

    private fun mods(agent: Agent): String = buildString {
        val p = Platform.INSTANCE
        appendLine("== Mods and content ==")
        val mods = p.loadedMods()
        val content = mods.filterNot { PLATFORM_MODS.matches(it.id) }
        appendLine("Loader: ${p.loaderName} | Client mods: ${mods.size} (${content.size} besides libraries)")
        appendLine("Mods: " + content.sortedBy { it.id }.take(60).joinToString { "${it.id} ${it.version}" } + if (content.size > 60) ", ..." else "")
        fun spaces(ids: Sequence<String>) = ids.map { it.substringBefore(':') }.filter { it != "minecraft" }.groupingBy { it }.eachCount()
        val items = spaces(BuiltInRegistries.ITEM.keySet().asSequence().map { it.toString() })
        val blocks = spaces(BuiltInRegistries.BLOCK.keySet().asSequence().map { it.toString() })
        val entities = spaces(BuiltInRegistries.ENTITY_TYPE.keySet().asSequence().map { it.toString() })
        val all = (items.keys + blocks.keys + entities.keys).sorted()
        if (all.isEmpty()) appendLine("Content: vanilla only")
        else appendLine("Modded content (items/blocks/entities): " + all.joinToString { "$it ${items[it] ?: 0}/${blocks[it] ?: 0}/${entities[it] ?: 0}" })
        // server-synced registries (biomes, enchantments, structures) reveal datapacks and server mods
        val server = agent.client.connection?.registryAccess()
        if (server != null) {
            val fromServer = server.registries().toList()
                .filter { it.key() != Registries.ITEM && it.key() != Registries.BLOCK }
                .flatMap { e -> e.value().keySet().map { it.namespace } }
                .filter { it != "minecraft" && it !in all }.groupingBy { it }.eachCount()
            if (fromServer.isNotEmpty()) appendLine("Server data packs or server-side mods: " +
                fromServer.entries.sortedByDescending { it.value }.joinToString { "${it.key} (${it.value} entries)" })
        }
        appendLine("Find a mod's ids with a script: mods.findItems(\"<mod>:\"), registry.items(\"<mod>\").")
    }

    private fun bot(agent: Agent): String = buildString {
        val c = agent.config
        appendLine("== You ==")
        if (agent.fairPlay) appendLine("Fair play is on. Searches show what you can see. Explore to discover more.")
        appendLine("Brain: ${agent.llmConfig.provider}/${agent.llmConfig.model}" + (if (!c.behavior.brainEnabled) " (off)" else "") +
            " | Task: ${agent.taskModelLabelFor(agent.currentDirective)} | Chat: ${agent.rpLlmConfig.provider}/${agent.rpLlmConfig.model}")
        appendLine("Voice: " + if (!c.voice.enabled) "off" else agent.voice.status().let { s ->
            "listening ${s["listen"]}, speaking ${s["speak"]} (${s["speakingOn"] ?: "no voice-chat mod connected"}), answers by ${c.voice.reply}"
        })
        appendLine("Vision: " + if (c.vision.enabled) "on (${c.vision.resolution}, frames to the model: ${c.vision.llmAttach})" else "off")
        appendLine("Scripting: " + if (agent.scriptEngine.available) "available (runScript once, saveSkill permanent; default limit ${c.behavior.scriptTimeoutMs / 1000}s, up to 600s per call)" else "not installed")
        val skills = agent.savedActions.list().map { it.name }.sorted()
        appendLine("Saved skills (${skills.size}): ${skills.joinToString().ifEmpty { "none yet" }}")
        val packs = agent.packs.status()
        if (packs.isNotEmpty()) appendLine("Mod packs: " + packs.joinToString { s -> s.id + (if (s.actions.isNotEmpty()) " (${s.actions.size} skills)" else "") })
        val extras = listOfNotNull("http".takeIf { c.unsafe.http.enabled }, "webSearch".takeIf { c.unsafe.webSearch.enabled },
            "workspace".takeIf { c.unsafe.workspace.enabled })
        appendLine("Extras (unsafe, enabled by the owner): ${extras.joinToString().ifEmpty { "none" }}")
        appendLine("Tools registered: ${ToolRegistry.all().size}")
    }
}
