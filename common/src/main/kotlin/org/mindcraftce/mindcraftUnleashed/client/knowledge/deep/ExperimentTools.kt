package org.mindcraftce.mindcraftUnleashed.client.knowledge.deep

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModCode
import org.mindcraftce.mindcraftUnleashed.client.knowledge.research.ResearchMessages
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.ScriptSandbox
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import kotlin.io.path.readText

// research world tools: sandboxed experiment scripts and server-side block/block entity state
class ExperimentTools(private val mod: String, private val stage: Path, private val approved: () -> List<String>) {
    private var count = 0

    val tools: List<Tool> get() = listOf(Experiment(), Inspect())

    private fun own(): (String) -> Boolean {
        val classes = ModCode.index(mod)?.classes?.keys.orEmpty()
        return { name -> name.substringBefore('$') in classes || name in classes }
    }

    private suspend fun <T> onServer(agent: Agent, read: (ServerPlayer) -> T): T? {
        val server = agent.client.singleplayerServer ?: return null
        val uuid = agent.client.player?.uuid ?: return null
        val future = CompletableFuture.supplyAsync(Supplier { server.playerList.getPlayer(uuid)?.let(read) }, server)
        return withContext(Dispatchers.IO) { runCatching { future.get(5, TimeUnit.SECONDS) }.getOrNull() }
    }

    private suspend fun blockReport(agent: Agent, pos: BlockPos): String {
        val own = own()
        return onServer(agent) { p ->
            val level = p.level()
            val info = BlockStates.read(level, pos)
            val state = info.id.toString() + (info.properties.takeIf { it.isNotEmpty() }?.entries?.sortedBy { it.key }?.joinToString(",", "[", "]") { "${it.key}=${it.value}" } ?: "")
            val be = level.getBlockEntity(pos)
            "(${pos.x}, ${pos.y}, ${pos.z}) $state\n" + (be?.let { "block entity " + Observation.fields(it, own) } ?: "no block entity")
        } ?: "No world to read (the research world is not open)."
    }

    private inner class Experiment : Tool {
        override val name = "experiment"
        override val description = "Try something in the research world and see what changed. The bot is moved to a cleared area " +
            "(creative, empty inventory), the setup commands run (setblock ~2 ~ ~ $mod:thing, give @p $mod:item 4; ~ is the " +
            "bot), then your script runs as a function body with `area` ({x, y, z}: where the bot stands) and the whole script " +
            "API (tools.*, skills.*, menu.*, screen.*, world.*, bot.*, host.* for $mod's own classes, and the draft's own tools). " +
            "Returns what the script returned and logged, what changed around the area (blocks, entities, inventory, the open " +
            "screen with its slots) and what the game said. A screen left open is described with its server-side fields, then " +
            "closed. The area stays as it is until the next experiment, for inspect"
        override val parameters = listOf(
            ToolParameter("setup", "string", "Commands, one per line, without a slash", required = false),
            ToolParameter("script", "string", "JavaScript function body; `return` what you want to see", required = false),
            ToolParameter("waitTicks", "integer", "Wait this many game ticks after the script before looking (machines that take time; at most the configured limit)", required = false),
            ToolParameter("timeoutSeconds", "integer", "The script's time limit (default 60, at most 300)", required = false),
        )
        override val isAction = false

        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            val research = agent.research.takeIf { it.inWorld() } ?: return "No research world here: experiments run on the research bot."
            val setup = args.stringArg("setup").orEmpty().lines().map { it.trim().removePrefix("/") }.filter { it.isNotEmpty() }
            val body = args.stringArg("script")?.takeIf { it.isNotBlank() } ?: "return null;"
            ScriptSandbox.rejectionReason(body)?.let { return "script refused: $it" }
            val timeout = (args.intArg("timeoutSeconds") ?: 60).coerceIn(5, 300)
            val wait = (args.intArg("waitTicks") ?: 0).coerceIn(0, agent.config.research.deep.maxExperimentTicks)
            val test = "pack.registerTest({ name: \"$NAME\", setup: ${FileJson.encodeToString(ListSerializer(String.serializer()), setup)}, timeoutMs: ${timeout * 1000} }, (area) => {\n" +
                "const __r = ((area) => {\n$body\n})(area);\n" +
                "return (typeof __r === \"string\" || __r === undefined || __r === null) ? { status: \"ok\", text: String(__r) } : { status: \"ok\", text: JSON.stringify(__r) };\n});\n"
            val pack = ModPack(mod, stage, auto = true, staging = true)
            val sources = pack.scripts().filter { !pack.scriptName(it).startsWith("tests/") }
                .associate { pack.scriptName(it) to runCatching { it.readText() }.getOrDefault("") } + ("tests/$NAME.js" to test)
            val index = AREA_INDEX + count++ % 8
            var origin: BlockPos? = null
            var before: Observation? = null
            val started = System.currentTimeMillis()
            return research.worldLock.withLock {
                val ran = agent.scriptEngine.runPackTests(pack, sources, approved(), only = NAME) { t, _ ->
                    research.prepareTestArea(index, t.setup).also { a ->
                        val pos = BlockPos(a["x"] as Int, a["y"] as Int, a["z"] as Int)
                        origin = pos
                        before = onMainThread { Observation.take(agent, pos) }
                    }
                } ?: return@withLock "Scripting (GraalJS) is not installed here."
                val (loaded, results) = ran
                if (loaded.errors.isNotEmpty()) return@withLock "The draft does not load, so nothing ran:\n" + loaded.errors.joinToString("\n") { "  - $it" }
                val result = results.firstOrNull()?.second ?: return@withLock "The experiment did not run."
                if (wait > 0) delay(wait * 50L)
                val o = origin
                val own = own()
                buildString {
                    append("Script: ${result.status.wire}: ${result.text.take(2_000)}\n")
                    if (o != null && before != null) {
                        append("Area origin (${o.x}, ${o.y}, ${o.z}). Changed since the setup:\n")
                        append(Observation.diff(before!!, onMainThread { Observation.take(agent, o) })).append('\n')
                    }
                    ResearchMessages.since(started).take(4).takeIf { it.isNotEmpty() }?.let { m -> append("The game said: ").append(m.joinToString(" | ") { it.take(160) }).append('\n') }
                    // report an open server menu before closing it so it doesn't block the next steps
                    onServer(agent) { p -> p.containerMenu.takeIf { it !== p.inventoryMenu }?.let { "Open menu, server side: " + Observation.fields(it, own, maxChars = 1_500) } }?.let { append(it).append('\n') }
                    onMainThread {
                        val p = agent.client.player
                        if (p != null && p.containerMenu !== p.inventoryMenu) p.closeContainer() else if (agent.client.currentScreen() != null) agent.client.showScreen(null)
                    }
                }.trimEnd()
            }
        }
    }

    private inner class Inspect : Tool {
        override val name = "inspect"
        override val description = "Read a block in the research world as the world itself has it: its state and every field its " +
            "block entity's own classes declare (energy, progress, inventories, network links), with values. Use it after an " +
            "experiment, on the positions the experiment used"
        override val parameters = listOf(
            ToolParameter("x", "integer", "X coordinate"), ToolParameter("y", "integer", "Y coordinate"), ToolParameter("z", "integer", "Z coordinate"),
        )
        override val isAction = false

        override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
            if (!agent.research.inWorld()) return "No research world here: inspect runs on the research bot."
            val (x, y, z) = args.coordsArg() ?: return "Invalid coordinates (need integer x, y, z)"
            return blockReport(agent, BlockPos(x, y, z))
        }
    }

    companion object {
        private const val NAME = "__experiment"
        // past the area indices draft tests use
        private const val AREA_INDEX = 40
    }
}
