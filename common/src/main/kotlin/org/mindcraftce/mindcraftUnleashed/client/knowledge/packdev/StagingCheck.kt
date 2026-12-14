package org.mindcraftce.mindcraftUnleashed.client.knowledge.packdev

import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.knowledge.CodeIndex
import org.mindcraftce.mindcraftUnleashed.client.knowledge.MemberCheck
import org.mindcraftce.mindcraftUnleashed.client.knowledge.QuickResearch
import org.mindcraftce.mindcraftUnleashed.client.knowledge.SkillStore
import org.mindcraftce.mindcraftUnleashed.client.scripting.ModPack
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackLayers
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackRecipes
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackScriptResult
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTestSpec
import org.mindcraftce.mindcraftUnleashed.client.scripting.ScriptSandbox
import org.mindcraftce.mindcraftUnleashed.client.scripting.readAuto
import org.mindcraftce.mindcraftUnleashed.client.skills.GenericRecipeShape
import org.mindcraftce.mindcraftUnleashed.client.skills.MachineDef
import org.mindcraftce.mindcraftUnleashed.client.skills.RecipeTypeParsers
import org.mindcraftce.mindcraftUnleashed.core.packs.PackManifest
import org.mindcraftce.mindcraftUnleashed.core.packs.PackTrust
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import java.nio.file.Path
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText

class StagingCheck(
    private val mod: String,
    private val dir: Path,
    private val load: (ModPack, Map<String, String>) -> PackScriptResult?,
    private val toolTaken: (String) -> Boolean,
    private val index: () -> CodeIndex?,
    private val runTests: (suspend (ModPack, Map<String, String>) -> Pair<PackScriptResult, List<Pair<PackTestSpec, ToolResult>>>?)? = null,
    private val recipes: () -> List<RecipeDataCheck.Recipe> = { emptyList() },
    private val parseRecipes: ((ModPack, Map<String, String>, Map<String, List<String>>) -> Map<String, List<String?>>?)? = null,
    private val tags: (String) -> List<String> = { emptyList() },
    private val itemExists: (Identifier) -> Boolean = { true },
    private val otherMachines: () -> Map<String, MachineDef> = { emptyMap() },
    private val alsoCheck: (Path) -> List<String> = { emptyList() },
) {
    data class Report(val ok: Boolean, val errors: List<String>, val warnings: List<String>, val summary: List<String>) {
        fun text(): String = buildString {
            append(if (ok) "PASSED" else "FAILED")
            if (errors.isNotEmpty()) append("\nErrors (fix these):\n").append(errors.joinToString("\n") { "  - $it" })
            if (warnings.isNotEmpty()) append("\nWarnings:\n").append(warnings.joinToString("\n") { "  - $it" })
            if (summary.isNotEmpty()) append("\n").append(summary.joinToString("\n"))
        }
    }

    suspend fun run(): Report {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val summary = mutableListOf<String>()
        val files = PackLayers.contentFiles(dir)
        for (rel in files.keys) layoutProblem(rel)?.let { errors += it }

        val manifest = PackManifest.read(dir).getOrElse {
            errors += "${PackManifest.FILE}: ${it.message}"
            PackManifest()
        }
        manifest.javaAccess.forEach { p -> PackTrust.invalidReason(p)?.let { errors += "pack.json javaAccess: $it" } }
        val approved = PackTrust.readAuto()[mod]?.javaAccess.orEmpty()
        errors += alsoCheck(dir)
        val waiting = manifest.javaAccess.filter { PackTrust.invalidReason(it) == null && it !in approved }
        if (waiting.isNotEmpty()) warnings += "javaAccess $waiting is not approved yet: the user is asked when this is promoted, and host calls fail until then"

        val screens = runCatching { QuickResearch.version(mod) }.getOrNull()?.let { v ->
            SkillStore.cards(mod, v)
                .mapNotNull { c -> c.facts["observed.screen"]?.let { c.id to it } }
                .toMap()
        }.orEmpty()
        val defs = LinkedHashMap<String, MachineDef>()
        for (m in ModPack(mod, dir, auto = true).machineFiles()) {
            MachineDef.parse(runCatching { m.readText() }.getOrDefault(""), "$mod:${m.nameWithoutExtension}")
                .onSuccess { def ->
                    val path = "machines/${m.fileName}"
                    defs[path] = def
                    errors += MachineSlotCheck.problems(path, def, screens)
                }
                .onFailure { errors += "machines/${m.fileName}: ${it.message}" }
        }

        val pack = ModPack(mod, dir, auto = true, staging = true)
        val sources = pack.scripts().associate { pack.scriptName(it) to runCatching { it.readText() }.getOrDefault("") }
        sources.forEach { (name, code) -> ScriptSandbox.rejectionReason(code)?.let { errors += "$name: $it" } }
        val ran = if (sources.isNotEmpty() && runTests != null) runTests.invoke(pack, sources) else null
        val result = if (sources.isEmpty()) PackScriptResult() else ran?.first ?: load(pack, sources)
        ran?.second?.forEach { (t, r) ->
            val ok = r.status == ToolStatus.OK || r.status == ToolStatus.PARTIAL
            if (ok) summary += "Test ${t.name} passed: ${r.text.lineSequence().first().take(120)}"
            else errors += "test ${t.name} (${t.file}) failed in the research world: ${r.text.take(400)}"
        }
        if (result == null) {
            warnings += "scripting (GraalJS) is not installed here, so the scripts were not loaded; only their text was checked"
        } else {
            errors += result.errors
            val perFile = (
                result.tools.map { it.file to "tool ${it.name}" } +
                    result.providers.map { it.file to "provider ${it.key}" } +
                    result.recipeTypeFiles.map { (type, file) -> file to "parser $type" }
                ).groupBy({ it.first }, { it.second })
            perFile.forEach { (file, regs) -> if (regs.size > 1) errors += "$file registers ${regs.joinToString()}; keep one registration per file" }
            sources.keys.filter { it !in perFile.keys && !it.startsWith("tests/") }.forEach { warnings += "$it registers nothing" }
            if (result.tests.isNotEmpty() && ran == null) warnings += "${result.tests.size} test(s) not run: no research world here (they run on the research bot)"
            if (ran != null) {
                result.tools
                    .filter { tool -> result.tests.none { it.name.contains(tool.name, ignoreCase = true) } }
                    .forEach { warnings += "tool ${it.name} has no test (tests/${it.name}.js with pack.registerTest({ name: \"${it.name}\" ...}))" }
            }
            result.tools.filter { toolTaken(it.name) }.forEach { errors += "tool ${it.name} already exists (built in or in the human pack); pick another name" }
            val registered = (
                result.tools.map { "tool ${it.name}" } +
                    result.providers.map { "provider ${it.key}" } +
                    result.recipeTypes.map { "parser $it" }
                ).ifEmpty { listOf("nothing") }.joinToString()
            summary += "Registers: $registered"
        }

        realRecipes(pack, sources, result, defs, screens, errors, summary)

        val idx = index()
        if (idx != null) {
            for ((name, code) in sources) {
                hostProblems(name, code, idx, manifest.javaAccess, warnings, errors)
            }
        }

        val changes = PackLayers.diff(PackLayers.live(mod), dir)
        summary += if (changes.isEmpty()) "No changes against the live layer." else "Changes: " + changes.joinToString { "${it.kind} ${it.path}" }
        return Report(errors.isEmpty(), errors, warnings, summary)
    }

    private fun realRecipes(
        pack: ModPack,
        sources: Map<String, String>,
        result: PackScriptResult?,
        defs: Map<String, MachineDef>,
        screens: Map<String, String>,
        errors: MutableList<String>,
        summary: MutableList<String>,
    ) {
        val files = recipes()
        if (files.isEmpty()) return
        val machines = otherMachines() + defs.values.associateBy { it.id }
        val accepts = { m: MachineDef -> m.blocks.firstNotNullOfOrNull { screens[it] }?.let(MachineSlotCheck::parse).orEmpty() }
        fun report(r: RecipeDataCheck.Result) {
            errors += r.errors
            summary += r.summary
        }
        for ((file, m) in defs) {
            for (t in m.recipeTypes.map(RecipeTypeParsers::normalizeType)) {
                val generic = GenericRecipeShape.parserFor(m.id)
                report(RecipeDataCheck.check("$file (recipeTypes)", t, files, { generic.parse(it, tags) }, machines, accepts, itemExists))
            }
        }
        val types = result?.recipeTypes.orEmpty()
        if (types.isEmpty()) return
        val byType = types.associateWith { t -> files.filter { it.type == RecipeTypeParsers.normalizeType(t) }.map { it.json.toString() } }
        val parsed = parseRecipes?.invoke(pack, sources, byType) ?: return
        for (t in types) {
            val outs = byType[t].orEmpty().zip(parsed[t].orEmpty()).toMap()
            val file = result?.recipeTypeFiles?.get(t) ?: "parser"
            report(
                RecipeDataCheck.check(
                    "$file (parser $t)",
                    RecipeTypeParsers.normalizeType(t),
                    files,
                    { obj -> outs[obj.toString()]?.let { PackRecipes.fromScriptJson(it, null, "script", tags) }.orEmpty() },
                    machines,
                    accepts,
                    itemExists,
                )
            )
        }
    }

    private fun layoutProblem(rel: String): String? {
        val top = rel.substringBefore('/')
        val ext = rel.substringAfterLast('.', "")
        return when {
            rel == PackManifest.FILE -> null
            "/" !in rel -> "$rel: put files in tools/, providers/, recipes/, machines/, tests/ or knowledge/ (only pack.json sits at the top)"
            top !in LAYOUT -> "$rel: unknown folder '$top' (use ${LAYOUT.keys.joinToString()})"
            rel.count { it == '/' } > 1 -> "$rel: no nested folders"
            LAYOUT[top] != ext -> "$rel: files in $top/ are .${LAYOUT[top]}"
            else -> null
        }
    }

    private fun hostProblems(
        file: String,
        code: String,
        idx: CodeIndex,
        prefixes: List<String>,
        warnings: MutableList<String>,
        errors: MutableList<String>,
    ) {
        val classes = idx.classes.values.filter { c -> prefixes.isEmpty() || prefixes.any { c.name.startsWith(it) } }
        for (m in CONSTRUCT.findAll(code)) {
            val cls = m.groupValues[1]
            if (idx.get(cls) == null) warnings += "$file: construct(\"$cls\"): no such class in $mod"
        }
        for (m in MEMBER.findAll(code)) {
            val (kind, member) = m.destructured
            val owners = classes.filter { c -> if (kind == "get") c.fields.any { it.name == member } else c.methods.any { it.name == member } }
            if (owners.isEmpty()) {
                warnings += "$file: $kind(\"$member\"): no class under ${prefixes.ifEmpty { listOf("the mod") }} has a ${if (kind == "get") "field" else "method"} '$member' (check with modSource)"
                continue
            }
            if (kind == "call") {
                val verdicts = owners.map { MemberCheck.check(it.name, member, null, { n -> idx.get(n) }) }
                if (verdicts.none { it.allowed }) errors += "$file: call(\"$member\") is refused by the member check: ${verdicts.first().reason}"
            }
        }
    }

    companion object {
        private val LAYOUT = mapOf("tools" to "js", "providers" to "js", "recipes" to "js", "tests" to "js", "machines" to "json", "knowledge" to "md")
        // skip store.get(key), that's the pack key-value store
        private val MEMBER = Regex("""(?<!store)\.(call|get)\(\s*["']([A-Za-z_$][\w$]*)["']""")
        private val CONSTRUCT = Regex("""construct\(\s*["']([\w.$]+)["']""")
    }
}
