package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import org.mindcraftce.mindcraftUnleashed.core.LenientJson
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.Workspace
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.unsafe.WorkspaceTool
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.core.tools.toPrimitiveArg
import java.util.Locale
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText

private val nameRegex = Regex("[a-zA-Z][a-zA-Z0-9_]*")
private val modRegex = Regex("[a-z0-9_.-]+")

const val MAX_SCRIPT_SECONDS = 600

fun scriptTimeoutMs(agent: Agent, seconds: Int?): Long =
    seconds?.coerceIn(1, MAX_SCRIPT_SECONDS)?.let { it * 1000L } ?: agent.config.behavior.scriptTimeoutMs

object RunScriptTool : Tool {
    override val name = "runScript"
    override val description =
        "Run JavaScript ONCE, now (option 1: one-time code). Use it to do many steps in one go: call tools as functions in " +
        "loops and branches, like for (...) tools.placeBlock({block: \"stone\", x, y, z}); each call returns " +
        "{ok, status, text, code}. log(...) output and the last expression's value come back to you. Default limit " +
        "30s; set timeoutSeconds (max 600) for long jobs like builds. Stopping the bot stops the script. " +
        "To keep code for later, use saveSkill instead. With the workspace on, file= runs a .js file saved there."
    override val parameters = listOf(
        ToolParameter("code", "string", "the JavaScript to run (leave out when running a file)", required = false),
        ToolParameter("timeoutSeconds", "integer", "time limit in seconds, 1-600 (default 30)", required = false),
        ToolParameter("file", "string", "a .js file in your workspace instead of code, like scripts/wall.js", required = false),
        ToolParameter("scope", "string", "with file: server (default) or global workspace", required = false, enum = listOf("server", "global")),
        ToolParameter("args", "string", "JSON object the script reads as args.<name>", required = false),
    )
    override val isAction = true

    override fun timeoutFor(agent: Agent, args: Map<String, Any?>): Long = scriptTimeoutMs(agent, args.intArg("timeoutSeconds")) + 5_000

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val scriptArgs = args.stringArg("args")?.takeIf { it.isNotBlank() }?.let { a ->
            runCatching { (LenientJson.parseToJsonElement(a) as JsonObject).mapValues { it.value.toPrimitiveArg() } }
                .getOrElse { return "args must be a JSON object" }
        }.orEmpty()
        val timeout = scriptTimeoutMs(agent, args.intArg("timeoutSeconds"))
        val file = args.stringArg("file")?.trim()?.ifEmpty { null }
        val code = if (file != null) {
            if (!agent.config.unsafe.workspace.enabled) return "file= needs the workspace (unsafe.workspace.enabled)"
            if (!agent.config.unsafe.workspace.allowRun) return "running workspace scripts is off (unsafe.workspace.allowRun)"
            val ws = WorkspaceTool.workspace(agent)
            val f = try {
                ws.resolve(ws.space(args.stringArg("scope") ?: "server", WorkspaceTool.serverKey(agent)), file)
            } catch (e: Workspace.Refused) {
                return "Refused: ${e.message}"
            }
            if (!f.name.endsWith(".js") || !f.isRegularFile()) return "No .js file $file in the workspace"
            f.readText()
        } else args.stringArg("code")?.takeIf { it.isNotBlank() } ?: return "Give code, or file= for a workspace script"
        return agent.scriptEngine.execute(code, scriptArgs, timeout)
    }
}

object SaveSkillTool : Tool {
    override val name = "saveSkill"
    override val description =
        "Save JavaScript as a PERMANENT new tool (option 2: a skill). It is stored on disk and from then on callable like " +
        "any tool, also in later sessions and from scripts (tools.<name>({...})). Give name (camelCase), description, " +
        "parameters (JSON list) and code that reads args.<param>. Saving the same name again replaces it. Try the code " +
        "with runScript first. mod=<modid> files it under that mod's pack (loads only with the mod)."
    override val parameters = listOf(
        ToolParameter("name", "string", "camelCase tool name"),
        ToolParameter("description", "string", "what it does and returns, for you later"),
        ToolParameter("code", "string", "the JavaScript; read arguments as args.<paramName>"),
        ToolParameter("parameters", "string",
            "JSON list, like [{\"name\":\"count\",\"type\":\"integer\",\"description\":\"how many\"}]", required = false),
        ToolParameter("timeoutSeconds", "integer", "its time limit per run, 1-600 (default 30)", required = false),
        ToolParameter("tags", "string", "Optional comma-separated discovery tags, like 'mining,torches,automation'", required = false),
        ToolParameter("mod", "string", "file it under this mod's pack (mindcraft/mods/<mod>/)", required = false),
    )
    override val isAction = false

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val code = args.stringArg("code")?.takeIf { it.isNotBlank() } ?: return "No code provided"
        val toolName = args.stringArg("name")?.trim()
        if (toolName.isNullOrBlank()) return "saveSkill needs a name"
        if (!toolName.matches(nameRegex)) return "Invalid name '$toolName': letters, digits and underscores, starting with a letter"
        if (ToolRegistry.get(toolName) != null && !agent.savedActions.has(toolName) && !agent.packs.hasPackAction(toolName)) {
            return "A built-in tool named '$toolName' already exists. Choose a different name."
        }
        val params = parseParams(args["parameters"]) ?: return "Invalid 'parameters': expected a JSON array of {name, type, description}"
        val description = args.stringArg("description")?.trim()?.takeIf { it.isNotBlank() } ?: "Custom action: $toolName"
        val seconds = args.intArg("timeoutSeconds")?.coerceIn(1, MAX_SCRIPT_SECONDS) ?: 0
        val mod = args.stringArg("mod")?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        if (mod != null && !mod.matches(modRegex)) return "Invalid mod id '$mod'"
        val existing = agent.savedActions.get(toolName)
            ?: agent.packs.getAction(toolName)
            ?: (ToolRegistry.get(toolName) as? SavedActionTool)?.data
        val tags = if (args["tags"] != null) parseTagsArg(args) else existing?.tags.orEmpty()
        val data = SavedActionData(
            name = toolName,
            description = description,
            parameters = params,
            code = code,
            timeoutSeconds = seconds,
            tags = tags,
            mod = mod,
            successCount = existing?.successCount ?: 0,
            failCount = existing?.failCount ?: 0,
            consecutiveFailures = 0,
            lastError = null,
            lastUsedAt = existing?.lastUsedAt ?: 0L
        )
        val where = if (mod == null) {
            // remove the old pack copy so outcome tracking never hits a stale one
            agent.packs.removeAction(toolName)
            agent.savedActions.save(data)
            null
        } else {
            // remove the old global copy so outcome tracking never puts ToolRegistry back to old code
            agent.savedActions.remove(toolName)
            agent.packs.saveAction(mod, data)
        }
        val paramDesc = if (params.isEmpty()) "no parameters" else params.joinToString(", ") { "${it.name}: ${it.type}" }
        val tagDesc = if (tags.isEmpty()) "" else ", tags: ${tags.joinToString(", ")}"
        val callable = mod == null || agent.packs.hasPackAction(toolName)
        return "Saved skill '$toolName' ($paramDesc$tagDesc)${where?.let { ", $it" } ?: ""}." +
            if (callable) " Call it like any tool: $toolName(...), or tools.$toolName({...}) in a script." else ""
    }

    internal fun parseTagsArg(args: Map<String, Any?>): List<String> =
        args.listArg("tags")
            ?.map { it.trim().lowercase(Locale.ROOT) }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?: parseTags(args.stringArg("tags"))

    internal fun parseTags(raw: String?): List<String> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()
        val unwrapped = if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed.substring(1, trimmed.length - 1)
        } else trimmed
        return unwrapped.split(',')
            .map { it.trim().trim('"', '\'').lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun parseParams(raw: Any?): List<ToolParameter>? {
        val str = raw?.toString()?.trim()
        if (str.isNullOrBlank() || str == "[]") return emptyList()
        return runCatching { LenientJson.decodeFromString(ListSerializer(ToolParameter.serializer()), str) }.getOrNull()
    }
}
