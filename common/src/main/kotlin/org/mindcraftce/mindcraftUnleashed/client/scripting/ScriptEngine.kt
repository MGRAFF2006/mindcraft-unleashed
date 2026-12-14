package org.mindcraftce.mindcraftUnleashed.client.scripting

import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.voice.Intercepted
import org.slf4j.LoggerFactory

// keep all graaljs refs in GraalScripts/GraalPacks so this links without the scripting jar
class ScriptEngine(private val agent: Agent) {
    private val logger = LoggerFactory.getLogger("MindcraftScript")

    val available: Boolean = graalOnClasspath(javaClass.classLoader).also {
        if (!it) logger.info("GraalJS not installed; runScript, saveSkill and saved actions are off. Add the $SCRIPTING_JAR jar to the mods folder to enable scripting.")
    }

    suspend fun execute(code: String, args: Map<String, Any?> = emptyMap(), timeoutMs: Long? = null): String {
        if (!available) return NOT_INSTALLED
        ScriptSandbox.rejectionReason(code)?.let { return "Script rejected: $it" }
        return GraalScripts.run(agent, code, args, timeoutMs ?: agent.config.behavior.scriptTimeoutMs)
    }

    fun loadPack(pack: ModPack, sources: Map<String, String>, javaAccess: List<String> = emptyList(), voice: Set<String> = emptySet()): PackScriptResult =
        if (!available) PackScriptResult(errors = listOf(NOT_INSTALLED)) else GraalPacks.load({ agent }, pack, sources, javaAccess, voice)

    fun checkPack(pack: ModPack, sources: Map<String, String>, javaAccess: List<String>): PackScriptResult? =
        if (!available) null else GraalPacks.load({ agent }, pack, sources, javaAccess).also { GraalPacks.unload(pack.owner) }

    fun parseRecipes(pack: ModPack, sources: Map<String, String>, javaAccess: List<String>, byType: Map<String, List<String>>): Map<String, List<String?>>? {
        if (!available) return null
        GraalPacks.load({ agent }, pack, sources, javaAccess)
        try {
            return byType.mapValues { (type, jsons) -> jsons.map { GraalPacks.parseRecipe(pack.owner, type, it) } }
        } finally {
            GraalPacks.unload(pack.owner)
        }
    }

    suspend fun runPackTests(pack: ModPack, sources: Map<String, String>, javaAccess: List<String>, only: String? = null,
                             prepare: suspend (PackTestSpec, Int) -> Map<String, Any?>): Pair<PackScriptResult, List<Pair<PackTestSpec, ToolResult>>>? {
        if (!available) return null
        val loaded = GraalPacks.load({ agent }, pack, sources, javaAccess)
        try {
            if (loaded.errors.isNotEmpty()) return loaded to emptyList()
            val results = loaded.tests.filter { only == null || it.name == only }.mapIndexed { i, t ->
                val area = runCatching { prepare(t, i) }.getOrElse { e -> return@mapIndexed t to ToolResult.failed("setup failed: ${e.message}", ToolCodes.ERROR) }
                t to GraalPacks.callTest({ agent }, pack.owner, t, area)
            }
            return loaded to results
        } finally {
            GraalPacks.unload(pack.owner)
        }
    }

    fun unloadPacks() {
        if (available) GraalPacks.unloadAll()
    }

    suspend fun callPackTool(packId: String, spec: PackToolSpec, args: Map<String, Any?>): ToolResult =
        if (!available) ToolResult.failed(NOT_INSTALLED, ToolCodes.UNKNOWN_TOOL) else GraalPacks.callTool({ agent }, packId, spec, args)

    suspend fun callPackProvider(packId: String, key: String, item: String, count: Int, depth: Int): ToolResult =
        if (!available) ToolResult.failed(NOT_INSTALLED, ToolCodes.UNKNOWN_TOOL) else GraalPacks.callProvider({ agent }, packId, key, item, count, depth)

    fun parsePackRecipe(packId: String, type: String, json: String): String? =
        if (!available) null else GraalPacks.parseRecipe(packId, type, json)

    fun firePackEvent(name: String, data: Map<String, Any?>) {
        if (available) GraalPacks.fire(name, data)
    }

    fun interceptVoice(data: Map<String, Any?>): Intercepted? = if (available) GraalPacks.interceptVoice(data) else null

    companion object {
        const val SCRIPTING_JAR = "mindcraft-unleashed-scripting"
        const val NOT_INSTALLED = "Scripting not installed: the $SCRIPTING_JAR jar (GraalJS) is not in the mods folder."

        internal fun graalOnClasspath(loader: ClassLoader?): Boolean = try {
            Class.forName("org.graalvm.polyglot.Context", false, loader)
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }
}
