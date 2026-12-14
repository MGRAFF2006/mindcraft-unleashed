package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import org.mindcraftce.mindcraftUnleashed.client.scripting.readAuto
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ClassDecompiler
import org.mindcraftce.mindcraftUnleashed.client.knowledge.CodeIndex
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModCode
import org.mindcraftce.mindcraftUnleashed.client.knowledge.MemberCheck
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModData
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModMap
import org.mindcraftce.mindcraftUnleashed.client.knowledge.ModLinks
import org.mindcraftce.mindcraftUnleashed.client.platform.Platform
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

// inspects loaded mod bytecode, registries and decompiled source (also backs GET /api/modsource)
object ModSourceTool : Tool {
    override val name = "modSource"
    override val description = "Read a loaded mod's Java code to write its pack. Actions: mods (installed mods), " +
        "map (where things live: the class behind each block, block entity, item and menu, the systems its classes " +
        "share, the loader APIs it uses; start here), " +
        "search (classes/fields/methods by name or by strings they use: query), class (signatures of a class: name), " +
        "decompile (source of a class, or one method with member; long sources page with offset), refs (who calls a " +
        "member of a class: name + member), screens (the mod's menus with their screens, synced data and getters, and " +
        "its block entities), diff (what changed since an older version: from), reach (whether a bot-written script may " +
        "call a method through host: name + member; the member check refuses ones that reach files, the network, " +
        "processes or reflection), lang (the mod's English strings, filtered by query: names, tooltips, info lines), " +
        "registry (its items, blocks and menu types with display names), recipes (its recipe types, how many, and " +
        "whether anything runs them). Class names are full and dotted"
    override val parameters = listOf(
        ToolParameter("action", "string", "mods, map, search, class, decompile, refs, screens, diff, reach, lang, registry or recipes",
            enum = listOf("mods", "map", "search", "class", "decompile", "refs", "screens", "diff", "reach", "lang", "registry", "recipes")),
        ToolParameter("mod", "string", "Mod id (not needed for mods)", required = false),
        ToolParameter("query", "string", "search, lang: words to find", required = false),
        ToolParameter("name", "string", "class, decompile, refs: the full class name", required = false),
        ToolParameter("member", "string", "decompile: one method's name; refs, reach: the field or method name", required = false),
        ToolParameter("offset", "integer", "decompile: first line to show (pages of $PAGE lines)", required = false),
        ToolParameter("from", "string", "diff: the older version (default: the newest stored one)", required = false),
    )
    override val isAction = false

    const val PAGE = 250
    private const val MAX_LIST = 60

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String = run(args)

    fun run(args: Map<String, Any?>): String {
        val action = args.stringArg("action")?.lowercase() ?: return "No action given"
        if (action == "mods") return mods()
        val mod = args.stringArg("mod")?.trim()?.lowercase() ?: return "No mod given"
        when (action) {
            "lang" -> return ModData.lang(mod, args.stringArg("query"))
            "registry" -> return ModData.registry(mod)
            "recipes" -> return ModData.recipes(mod)
            // registries are frozen once the game runs and the map is cached after first build
            "map" -> return ModMap.of(mod)?.describe(maxChars = 16_000) ?: "No loaded mod with id '$mod'. modSource(action=mods) lists them."
        }
        val index = ModCode.index(mod) ?: return "No loaded mod with id '$mod'. modSource(action=mods) lists them."
        return when (action) {
            "search" -> search(index, args.stringArg("query") ?: return "search needs a query")
            "class" -> describe(index, args.stringArg("name") ?: return "class needs a name")
            "decompile" -> decompile(index, args.stringArg("name") ?: return "decompile needs a name", args.stringArg("member"), args.intArg("offset") ?: 0)
            "refs" -> refs(index, args.stringArg("name") ?: return "refs needs a name", args.stringArg("member") ?: return "refs needs a member")
            "screens" -> screens(index)
            "diff" -> diff(index, args.stringArg("from"))
            "reach" -> reach(index, args.stringArg("name") ?: return "reach needs a name", args.stringArg("member") ?: return "reach needs a member")
            else -> "Unknown action '$action'"
        }
    }

    private fun mods(): String = Platform.INSTANCE.loadedMods()
        .filter { it.id != "minecraft" && it.id != "java" }
        .sortedBy { it.id }
        .joinToString("\n", prefix = "Loaded mods:\n") { "  ${it.id} ${it.version} (${it.name})" }

    private fun search(index: CodeIndex, query: String): String {
        val hits = index.search(query, MAX_LIST)
        if (hits.isEmpty()) return "Nothing in ${index.modId} ${index.version} matches '$query'."
        return "${index.modId} ${index.version}, '$query' (${hits.size}${if (hits.size == MAX_LIST) "+" else ""}):\n" + hits.joinToString("\n") { "  $it" }
    }

    private fun describe(index: CodeIndex, name: String): String {
        val c = index.get(name) ?: return notFound(index, name)
        val lines = mutableListOf<String>()
        lines += "class ${c.name}" + (c.superName?.let { " extends $it" } ?: "") +
            (if (c.interfaces.isNotEmpty()) " implements ${c.interfaces.joinToString()}" else "")
        val supers = index.supers(c.name)
        if (supers.size > 1) lines += "superclasses: ${supers.joinToString(" -> ")}"
        c.signature?.let { lines += "generic signature: $it" }
        runCatching { ModLinks.registryClasses(index.modId)[c.name] }.getOrNull()?.let { lines += "is: ${it.joinToString()}" }
        val nested = index.withNested(c.name).map { it.name }.filter { it != c.name }
        if (nested.isNotEmpty()) lines += "nested: ${nested.joinToString()}"
        if (c.fields.isNotEmpty()) {
            lines += "fields:"
            c.fields.forEach { f -> lines += "  ${if (f.access and 0x0008 != 0) "static " else ""}${f.name}: ${CodeIndex.typeName(f.desc)}" }
        }
        lines += "methods:"
        c.methods.filter { it.name != "<clinit>" }.forEach { lines += "  ${CodeIndex.memberSig(it.name, it.desc, it.access)}" }
        return lines.joinToString("\n")
    }

    private fun decompile(index: CodeIndex, name: String, member: String?, offset: Int): String {
        val result = ClassDecompiler.source(index, name) ?: return notFound(index, name)
        val source = result.getOrElse { return "Could not decompile $name: ${it.message}" }
        val text = if (member != null) ClassDecompiler.method(source, member) ?: return "No method '$member' in the source of $name." else source
        val lines = text.lines()
        val from = offset.coerceIn(0, maxOf(0, lines.size - 1))
        val to = minOf(lines.size, from + PAGE)
        val page = lines.subList(from, to).joinToString("\n")
        val tail = if (to < lines.size) "\n... lines $from-$to of ${lines.size}; next page: offset=$to" else ""
        return "// ${index.modId} ${index.version}: decompiled, for reading only (never copy it into an export)\n$page$tail"
    }

    private fun refs(index: CodeIndex, name: String, member: String): String {
        val callers = index.callers(name, member)
        val own = index.get(name)?.methods?.filter { it.name == member }.orEmpty()
        val lines = mutableListOf<String>()
        if (own.isNotEmpty()) {
            own.forEach { m ->
                lines += "${CodeIndex.methodSig(m)} calls:"
                m.calls.filter { it.name != "<init>" || it.owner != "java.lang.Object" }.take(MAX_LIST).forEach { lines += "  ${it.owner}.${CodeIndex.memberSig(it.name, it.desc)}" }
                if (m.writes.isNotEmpty()) lines += "  writes: " + m.writes.joinToString { "${it.owner.substringAfterLast('.')}.${it.name}" }
                if (m.strings.isNotEmpty()) lines += "  strings: " + m.strings.joinToString { "\"$it\"" }
            }
        }
        lines += if (callers.isEmpty()) "Nothing in ${index.modId} calls or uses $name.$member." else "Used by (${callers.size}):"
        callers.take(MAX_LIST).forEach { lines += "  $it" }
        return lines.joinToString("\n")
    }

    private fun screens(index: CodeIndex): String {
        val menus = ModLinks.menus(index)
        val bes = ModLinks.blockEntities(index)
        val registry = runCatching { ModLinks.registryClasses(index.modId) }.getOrDefault(emptyMap())
        val menuIds = runCatching { ModLinks.menuTypes(index.modId) }.getOrDefault(emptyList())
        val lines = mutableListOf("${index.modId} ${index.version}: ${menus.size} menu class(es), ${bes.size} block entity class(es)")
        if (menuIds.isNotEmpty()) lines += "registered menu types: ${menuIds.joinToString()}"
        for (m in menus) {
            lines += "menu ${m.name}" + (if (m.syncsData) " (syncs extra data)" else "")
            if (m.screens.isNotEmpty()) lines += "  screen: ${m.screens.joinToString()}"
            if (m.getters.isNotEmpty()) lines += "  getters: ${m.getters.take(30).joinToString()}"
        }
        for (b in bes) {
            lines += "block entity ${b.name}" + (registry[b.name]?.let { " (${it.joinToString()})" } ?: "")
            if (b.getters.isNotEmpty()) lines += "  getters: ${b.getters.take(30).joinToString()}"
        }
        return lines.joinToString("\n")
    }

    private fun diff(index: CodeIndex, from: String?): String {
        val versions = ModCode.storedVersions(index.modId, index.version)
        val old = from ?: versions.lastOrNull() ?: return "No older version of ${index.modId} has been indexed here (loaded: ${index.version})."
        val before = ModCode.storedSignatures(index.modId, old) ?: return "No stored signatures for ${index.modId} $old. Stored: ${versions.joinToString().ifEmpty { "none" }}"
        val d = ModCode.diff(before, index.signatures())
        val lines = mutableListOf("${index.modId} $old -> ${index.version}: ${d.addedClasses.size} class(es) added, ${d.removedClasses.size} removed, ${d.changed.size} changed")
        d.removedClasses.take(MAX_LIST).forEach { lines += "  - $it" }
        d.changed.entries.take(MAX_LIST).forEach { (cls, change) ->
            lines += "  ~ $cls"
            change.first.forEach { lines += "      - $it" }
            change.second.forEach { lines += "      + $it" }
        }
        d.addedClasses.take(MAX_LIST).forEach { lines += "  + $it" }
        return lines.joinToString("\n")
    }

    private fun reach(index: CodeIndex, name: String, member: String): String {
        if (index.get(name) == null) return notFound(index, name)
        val approval = PackTrust.readAuto()[index.modId]
        val v = MemberCheck.check(name, member, null, { index.get(it) }, approval?.allow.orEmpty(), approval?.deny.orEmpty())
        return if (v.allowed) "$name.$member passes the member check (nothing within ${MemberCheck.DEPTH} calls reaches files, the network, processes or reflection)."
        else "$name.$member is refused for bot-written scripts: ${v.reason}"
    }

    private fun notFound(index: CodeIndex, name: String): String {
        val near = index.search(name.substringAfterLast('.'), 8).filter { it.startsWith("class ") }
        return "No class $name in ${index.modId}." + if (near.isNotEmpty()) " Similar: ${near.joinToString { it.removePrefix("class ") }}" else ""
    }
}
