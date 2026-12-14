package org.mindcraftce.packagecli

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.mindcraftce.headlessmc.digest
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.writeText

@Serializable
data class LibraryMod(
    val loader: String,
    val modId: String,
    val name: String,
    val version: String,
    val source: String,
    val project: String? = null,
    val fileId: String? = null,
    val file: String,
    val sha1: String,
    val size: Long,
    val side: String = "both",
    val provides: List<String> = emptyList(),
    val depends: List<String> = emptyList(),
    // library keys the mod source says are required, even if the jar bundles them
    val requires: List<String> = emptyList(),
    // target id (bot name or @server) -> enabled
    val targets: Map<String, Boolean> = emptyMap(),
    // pulled in automatically as a dependency of another mod
    val dependency: Boolean = false,
    val url: String? = null,
    val summary: String? = null,
    val icon: String? = null,
    val added: Long = 0,
) {
    val key: String get() = "$loader:$modId"

    fun json(requiredBy: List<String>, target: ModTarget?, placed: Boolean) = buildJsonObject {
        put("key", key)
        put("loader", loader)
        put("modId", modId)
        put("name", name)
        put("version", version)
        put("source", source)
        put("project", project)
        put("fileId", fileId)
        put("file", file)
        put("size", size)
        put("side", side)
        put("dependency", dependency)
        put("url", url)
        put("summary", summary)
        put("icon", icon)
        put("usedBy", buildJsonArray { targets.filterValues { it }.keys.sorted().forEach { add(JsonPrimitive(it)) } })
        put("requiredBy", buildJsonArray { requiredBy.forEach { add(JsonPrimitive(it)) } })
        if (target != null) {
            put("here", target.id in targets)
            put("on", targets[target.id] == true)
            put("placed", placed)
        }
    }
}

@Serializable
data class LibraryFile(val format: Int = 2, val mods: List<LibraryMod> = emptyList())

sealed interface ModTarget {
    val id: String

    data class Bot(val name: String) : ModTarget { override val id get() = name }
    data object Server : ModTarget { override val id = SERVER }

    companion object {
        const val SERVER = "@server"
        fun of(id: String): ModTarget = if (id == SERVER) Server else Bot(id)
    }
}

class ModLibrary(
    private val layout: Layout,
    private val out: (String) -> Unit = {},
    private val sources: Map<String, ModSource> = defaultSources(layout),
) {
    private val dir = layout.mods
    private val file = dir.resolve("library.json")

    fun list(): List<LibraryMod> = synchronized(LOCK) {
        if (file.exists()) PkgJson.decodeFromString(LibraryFile.serializer(), file.readText()).mods else emptyList()
    }

    private fun save(mods: List<LibraryMod>) = writeAtomically(file, PkgJson.encodeToString(LibraryFile.serializer(),
        LibraryFile(mods = mods.sortedWith(compareBy({ it.loader }, { it.name.lowercase() })))))

    private fun modify(change: (List<LibraryMod>) -> List<LibraryMod>) = synchronized(LOCK) { save(change(list())) }

    fun get(key: String): LibraryMod = list().firstOrNull { it.key == key } ?: throw PackageException("no mod '$key' in the library")

    fun jar(m: LibraryMod): Path = dir.resolve(m.loader).resolve(m.file)

    fun source(id: String): ModSource = sources[id] ?: throw UsageException("mod sources are ${sources.keys.joinToString()}")

    private val minecraft by lazy { layout.manifest().minecraft }

    fun search(source: String, query: String, loader: String): List<ModHit> = source(source).search(query, loader, minecraft)

    fun files(source: String, project: String, loader: String): List<ModFile> = source(source).files(project, loader, minecraft)

    fun requiredBy(m: LibraryMod, all: List<LibraryMod> = list()): List<String> =
        all.filter { o -> o.loader == m.loader && o.key != m.key && (m.key in o.requires || o.depends.any { it in m.provides }) }.map { it.name }

    fun loaderOf(target: ModTarget): String? = when (target) {
        is ModTarget.Bot -> runCatching { layout.bot(target.name).meta().loader }.getOrNull()
        ModTarget.Server -> layout.state().server?.type?.takeIf { it != "vanilla" }
    }

    fun json(target: ModTarget? = null): JsonObject {
        val all = list()
        val rep = target?.let { t -> loaderOf(t)?.let { l -> report(l, t, all) } }
        val placed = rep?.first?.map { it.key }?.toSet().orEmpty()
        return buildJsonObject {
            put("mods", buildJsonArray {
                all.forEach { m ->
                    val extra = rep?.second?.get(m.key)?.let { mapOf("problem" to JsonPrimitive(it)) } ?: emptyMap()
                    add(JsonObject(m.json(requiredBy(m, all), target, m.key in placed) + extra))
                }
            })
            target?.let { t ->
                loaderOf(t)?.let { l ->
                    put("loaderVersion", loaderVersion(l, t))
                    put("packLoaderVersion", loaderVersion(l))
                }
            }
            target?.let { t ->
                put("jars", buildJsonArray {
                    handJars(t).forEach { h ->
                        add(buildJsonObject {
                            put("file", h.file)
                            put("on", h.on)
                            put("name", h.meta?.name)
                            put("version", h.meta?.version)
                            put("modId", h.meta?.id)
                            put("loaders", buildJsonArray { h.meta?.loaders?.forEach { add(JsonPrimitive(it)) } })
                            rep?.second?.get("jar:${h.file}")?.let { put("problem", it) }
                        })
                    }
                })
                put("problems", buildJsonArray { rep?.second?.values?.forEach { add(JsonPrimitive(it)) } })
            }
            put("minecraft", runCatching { minecraft }.getOrNull())
            put("curseforgeKey", curseForgeKey(layout) != null)
        }
    }

    fun install(source: String, project: String, loader: String, target: ModTarget? = null, fileId: String? = null): LibraryMod {
        loaderCheck(loader)
        target?.let { checkTarget(it, loader) }
        val existing = list().firstOrNull { it.loader == loader && it.source == source && it.project == project }
        val entry = if (existing != null && (fileId == null || fileId == existing.fileId)) existing.also { out("${it.name} ${it.version} is already in the package") }
            else installOne(source(source), project, loader, fileId, dependency = false, visited = HashSet()) ?: throw PackageException("nothing was installed")
        return if (target != null) assign(entry.key, target, true) else entry
    }

    private fun installOne(src: ModSource, project: String, loader: String, fileId: String?, dependency: Boolean, visited: MutableSet<String>,
                           accept: ((JarMod) -> String?)? = null): LibraryMod? {
        if (!visited.add("${src.id}:$project")) return null
        val existing = list().firstOrNull { it.loader == loader && it.source == src.id && it.project == project }
        if (dependency && existing != null && (accept == null || meta(existing)?.let(accept) == null)) return existing
        val hit = runCatching { src.project(project) }.getOrNull()
        val label = hit?.name ?: project
        val candidates = if (fileId != null) listOf(src.file(project, fileId))
            else src.files(project, loader, minecraft).let { fs -> (fs.filter { it.stable } + fs.filter { !it.stable }).take(TRIES) }
        if (candidates.isEmpty()) throw PackageException("$label has no $loader build for Minecraft $minecraft")
        val loaderDir = dir.resolve(loader)
        Files.createDirectories(loaderDir)
        var first: String? = null
        for (f in candidates) {
            val url = f.url
            if (url == null) {
                first = first ?: "the author of $label allows downloads only in CurseForge's app; download ${f.fileName} from ${hit?.url ?: "its CurseForge page"} and upload the jar here"
                continue
            }
            val tmp = Files.createTempFile(loaderDir, ".download-", ".tmp")
            try {
                src.download(url, tmp, MAX_JAR)
                f.sha512?.let { if (digest("SHA-512", tmp) != it) throw PackageException("${f.fileName}: sha512 does not match ${src.id}'s") }
                f.sha1?.let { if (digest("SHA-1", tmp) != it) throw PackageException("${f.fileName}: sha1 does not match ${src.id}'s") }
                val meta = JarMod.read(tmp)
                if (loader !in meta.loaders) throw PackageException("${f.fileName} is a ${meta.loaders.joinToString(" and ")} mod, not $loader")
                val problem = meta.problem(loader, loaderVersion(loader), minecraft) ?: accept?.invoke(meta)
                if (problem != null) {
                    first = first ?: problem
                    if (fileId == null) out("  ${f.name}: $problem; trying an older build")
                    continue
                }
                if (packProvides(loader).any { it in meta.own }) {
                    if (dependency) {
                        out("  ${meta.name} comes with the package")
                        return null
                    }
                    throw PackageException("the package already includes ${meta.name}")
                }
                out("${if (dependency) "  needs " else ""}$label ${f.name} (${src.id})")
                val side = meta.side.takeIf { it != "both" } ?: hit?.side ?: "both"
                val entry = place(tmp, safeName(f.fileName), meta, side) { same ->
                    LibraryMod(loader, meta.id, meta.name, meta.version.takeIf { it != "?" } ?: f.name, src.id, project, f.id, safeName(f.fileName),
                        digest("SHA-1", tmp), tmp.fileSize(), side, meta.provides.sorted(), meta.depends.sorted(),
                        targets = same?.targets ?: emptyMap(), dependency = same?.dependency ?: dependency,
                        url = hit?.url, summary = hit?.summary, icon = hit?.icon, added = same?.added ?: System.currentTimeMillis())
                }
                val requires = f.required.mapNotNull { d ->
                    runCatching { installOne(src, d.project, loader, d.file, dependency = true, visited, meta::rangeProblem) }
                        .onFailure { out("  could not add a dependency of ${meta.name}: ${it.message}") }.getOrNull()?.key
                }
                if (requires.isNotEmpty()) modify { all -> all.map { if (it.key == entry.key) it.copy(requires = requires.distinct()) else it } }
                resolveMissing(meta, loader, visited)
                return entry
            } finally {
                tmp.deleteIfExists()
            }
        }
        throw PackageException((first ?: "no build of $label fits") + if (fileId == null && candidates.size > 1) "; no older build fits either" else "")
    }

    private fun resolveMissing(meta: JarMod, loader: String, visited: MutableSet<String>) {
        for (id in meta.depends) {
            val have = list().filter { it.loader == loader }.flatMap { it.provides }.toSet() + packProvides(loader)
            if (id in have) continue
            val found = findById(id, loader)
            if (found == null) {
                out("  warning: ${meta.name} needs '$id', which was not found on Modrinth or CurseForge; add it yourself")
                continue
            }
            runCatching { installOne(found.first, found.second, loader, null, dependency = true, visited, meta::rangeProblem) }
                .onFailure { out("  warning: ${meta.name} needs '$id': ${it.message}") }
        }
    }

    private fun findById(id: String, loader: String): Pair<ModSource, String>? {
        val slugs = setOf(id, id.replace('_', '-'))
        sources["modrinth"]?.let { m ->
            for (slug in slugs) runCatching { m.project(slug) }.getOrNull()?.let { return m to it.project }
            runCatching { m.search(id, loader, minecraft, 10) }.getOrNull()?.firstOrNull { it.slug in slugs }?.let { return m to it.project }
        }
        sources["curseforge"]?.takeIf { curseForgeKey(layout) != null }?.let { c ->
            runCatching { c.search(id, loader, minecraft, 10) }.getOrNull()?.firstOrNull { it.slug in slugs }?.let { return c to it.project }
        }
        return null
    }

    fun addJar(jar: Path, fileName: String, loader: String? = null, target: ModTarget? = null): LibraryMod {
        if (!fileName.lowercase().endsWith(".jar")) throw PackageException("only .jar files can be added")
        val meta = JarMod.read(jar)
        val wanted = loader ?: target?.let(::loaderOf)
        val l = wanted?.also { if (it !in meta.loaders) throw PackageException("$fileName is a ${meta.loaders.joinToString(" and ")} mod, not $it") }
            ?: meta.loaders.singleOrNull() ?: throw PackageException("$fileName runs on ${meta.loaders.joinToString(" and ")}; choose a loader")
        loaderCheck(l)
        target?.let { checkTarget(it, l) }
        if (packProvides(l).any { it in meta.own }) throw PackageException("the package already includes ${meta.name}")
        meta.problem(l, loaderVersion(l, target), minecraft)?.let { throw PackageException(it) }
        Files.createDirectories(dir.resolve(l))
        val tmp = Files.createTempFile(dir.resolve(l), ".upload-", ".tmp")
        try {
            Files.copy(jar, tmp, StandardCopyOption.REPLACE_EXISTING)
            val entry = place(tmp, safeName(fileName), meta, meta.side) { same ->
                LibraryMod(l, meta.id, meta.name, meta.version, "upload", file = safeName(fileName), sha1 = digest("SHA-1", tmp), size = tmp.fileSize(),
                    side = meta.side, provides = meta.provides.sorted(), depends = meta.depends.sorted(),
                    targets = same?.targets ?: emptyMap(), added = same?.added ?: System.currentTimeMillis())
            }
            out("Added ${meta.name} ${meta.version} ($l)")
            resolveMissing(meta, l, HashSet())
            return if (target != null) assign(entry.key, target, true) else entry
        } finally {
            tmp.deleteIfExists()
        }
    }

    private fun place(tmp: Path, name: String, meta: JarMod, side: String, make: (LibraryMod?) -> LibraryMod): LibraryMod = synchronized(LOCK) {
        val loader = tmp.parent.name
        val all = list()
        val same = all.firstOrNull { it.loader == loader && it.modId == meta.id }
        val taken = all.firstOrNull { it.loader == loader && it.file == name && it.modId != meta.id }
        if (taken != null) throw PackageException("$name is already the file of ${taken.name}")
        val entry = make(same).copy(side = side)
        val target = dir.resolve(loader).resolve(name)
        val copy = target.resolveSibling("$name.new")
        Files.copy(tmp, copy, StandardCopyOption.REPLACE_EXISTING)
        moveReplacing(copy, target)
        if (same != null && same.file != name) dir.resolve(loader).resolve(same.file).deleteIfExists()
        save(all.filter { it.key != entry.key } + entry)
        entry
    }

    private fun checkTarget(target: ModTarget, loader: String) {
        val l = loaderOf(target) ?: throw PackageException(if (target == ModTarget.Server) "the local server is not a Fabric or NeoForge server" else "no bot named '${target.id}'")
        if (l != loader) throw PackageException("${if (target == ModTarget.Server) "the server" else target.id} runs $l, not $loader")
    }

    fun assign(key: String, target: ModTarget, on: Boolean): LibraryMod {
        val m = get(key)
        checkTarget(target, m.loader)
        if (on && !runsOn(m.side, target)) throw PackageException("${m.name} is a ${if (m.side == "client") "client" else "server"} mod; it cannot run on ${if (target == ModTarget.Server) "a server" else "a bot"}")
        var result: LibraryMod? = null
        modify { all -> all.map { if (it.key == key) it.copy(targets = it.targets + (target.id to on), dependency = it.dependency && !on).also { r -> result = r } else it } }
        renamePlaced(target, m.file, on)
        return result!!
    }

    private fun renamePlaced(target: ModTarget, file: String, on: Boolean) {
        val mods = gameDir(target).resolve("mods")
        val record = mods.resolve(PLACED)
        if (!record.exists()) return
        val (from, to) = if (on) "$file$DISABLED" to file else file to "$file$DISABLED"
        val names = record.readLines().filter { it.isNotBlank() }.toMutableSet()
        if (from !in names || !mods.resolve(from).exists() || mods.resolve(to).exists()) return
        Files.move(mods.resolve(from), mods.resolve(to))
        names.remove(from)
        names.add(to)
        record.writeText(names.sorted().joinToString("\n", postfix = "\n"))
    }

    fun unassign(key: String, target: ModTarget): List<String> = synchronized(LOCK) {
        val m = get(key)
        modify { all -> all.map { if (it.key == key) it.copy(targets = it.targets - target.id) else it } }
        gc().also { if (m.name !in it) out("${m.name} stays in the package for ${list().first { it.key == key }.targets.keys.joinToString().ifEmpty { "the mods that need it" }}") }
    }

    fun forget(target: ModTarget): List<String> = synchronized(LOCK) {
        if (list().none { target.id in it.targets }) return emptyList()
        modify { all -> all.map { it.copy(targets = it.targets - target.id) } }
        gc()
    }

    fun remove(key: String): List<String> = synchronized(LOCK) {
        val m = get(key)
        modify { all -> all.filter { it.key != key } }
        jar(m).deleteIfExists()
        listOf(m.name) + gc()
    }

    private fun gc(): List<String> = synchronized(LOCK) {
        val all = list()
        val kept = all.filter { m -> m.targets.values.any { it } || (!m.dependency && m.targets.isNotEmpty()) }.toMutableSet()
        while (true) {
            val needed = kept.flatMap { it.depends }.toSet()
            val keys = kept.flatMap { it.requires }.toSet()
            val add = all.filter { it !in kept && (it.key in keys || it.provides.any { p -> p in needed }) }
            if (!kept.addAll(add)) break
        }
        val gone = all.filter { it !in kept }
        if (gone.isEmpty()) return emptyList()
        gone.forEach { jar(it).deleteIfExists() }
        save(all - gone.toSet())
        gone.map { it.name }
    }

    fun updates(keys: List<String>? = null): Map<String, ModFile> = list()
        .filter { it.source != "upload" && it.project != null && (keys == null || it.key in keys) }
        .mapNotNull { m ->
            runCatching { files(m.source, m.project!!, m.loader) }.getOrNull()
                ?.let { fs -> fs.firstOrNull { it.stable } ?: fs.firstOrNull() }
                ?.takeIf { it.id != m.fileId }?.let { m.key to it }
        }.toMap()

    fun update(key: String): LibraryMod? {
        val m = get(key)
        if (m.source == "upload" || m.project == null) throw PackageException("${m.name} was uploaded; upload its new jar to update it")
        val newest = updates(listOf(key))[key]
        if (newest == null) {
            out("${m.name} is up to date")
            return null
        }
        out("Updating ${m.name} ${m.version} to ${newest.name}")
        return installOne(source(m.source), m.project, m.loader, newest.id, dependency = m.dependency, visited = HashSet())
    }

    fun selection(loader: String, target: ModTarget, all: List<LibraryMod> = list()): List<LibraryMod> = report(loader, target, all).first

    data class HandJar(val file: String, val on: Boolean, val meta: JarMod?)

    // returns runnable mods and a map of incompatible/missing-dep errors
    fun report(loader: String, target: ModTarget, all: List<LibraryMod> = list(), hand: List<HandJar> = handJars(target)): Pair<List<LibraryMod>, Map<String, String>> {
        val chosen = wanted(loader, target, all)
        val lv = loaderVersion(loader, target)
        val mc = runCatching { minecraft }.getOrNull()
        val out = LinkedHashMap<String, String>()
        val who = if (target == ModTarget.Server) "the server" else "this package"
        val handOn = hand.filter { it.on && it.meta != null }
        handOn.forEach { h -> h.meta!!.problem(loader, lv, mc, who)?.let { out["jar:${h.file}"] = "${h.file}: $it" } }
        val left = chosen.filter { m -> meta(m)?.problem(loader, lv, mc, who)?.also { out[m.key] = it } == null }.toMutableList()
        val base = packProvides(loader) + handOn.filter { "jar:${it.file}" !in out }.flatMap { it.meta!!.provides }
        while (true) {
            val provided = left.flatMap { it.provides }.toSet() + base
            val bad = left.mapNotNull { m ->
                val missingId = m.depends.firstOrNull { it !in provided }
                if (missingId != null) {
                    val cause = out.entries
                        .firstOrNull { (k, _) -> all.firstOrNull { it.key == k }?.provides?.contains(missingId) == true }
                        ?.let { " (${it.value})" }
                        ?: ", which is missing"
                    m to "${m.name} needs '$missingId'$cause"
                } else {
                    val rangeErr = meta(m)?.let { jm ->
                        left.filter { d -> d !== m && d.provides.any { it in m.depends } }
                            .firstNotNullOfOrNull { d -> meta(d)?.let(jm::rangeProblem) }
                    }
                    rangeErr?.let { m to it }
                }
            }
            if (bad.isEmpty()) break
            bad.forEach { (m, why) ->
                out[m.key] = why
                left.remove(m)
            }
        }
        return left.sortedBy { it.file } to out
    }

    private fun wanted(loader: String, target: ModTarget, all: List<LibraryMod>): List<LibraryMod> {
        val usable = all.filter { it.loader == loader && runsOn(it.side, target) && it.targets[target.id] != false }
        val research = target is ModTarget.Bot && runCatching { layout.bot(target.name).meta().research }.getOrDefault(false)
        val chosen = usable.filter { m ->
            if (research) m.targets.any { (t, on) -> on && t != ModTarget.SERVER } else m.targets[target.id] == true
        }.toMutableSet()
        while (true) {
            val provided = chosen.flatMap { it.provides }.toSet()
            val needed = chosen.flatMap { it.depends }.filter { it !in provided }.toSet()
            val keys = chosen.flatMap { it.requires }.toSet()
            val add = usable.filter { it !in chosen && (it.key in keys || it.provides.any { p -> p in needed }) }
            if (add.isEmpty()) break
            chosen += add
        }
        return chosen.sortedBy { it.file }
    }

    private fun runsOn(side: String, target: ModTarget) = when (target) {
        is ModTarget.Bot -> side != "server"
        ModTarget.Server -> side != "client"
    }

    fun missing(loader: String): List<String> {
        val all = list().filter { it.loader == loader }
        val provided = all.flatMap { it.provides }.toSet() + packProvides(loader)
        return all.flatMap { m -> m.depends.filter { it !in provided }.map { "${m.name} needs '$it', which is not in the package" } }
    }

    fun gameDir(target: ModTarget): Path = when (target) {
        is ModTarget.Bot -> layout.bot(target.name).dir
        ModTarget.Server -> layout.server
    }

    fun handJars(target: ModTarget): List<HandJar> {
        val mods = gameDir(target).resolve("mods")
        if (!mods.isDirectory()) return emptyList()
        val ours = listOf(PLACED, Launch.PACK_RECORD).flatMap { r -> mods.resolve(r).let { if (it.exists()) it.readLines() else emptyList() } }
            .map { it.removeSuffix(DISABLED) }.toSet()
        return mods.listDirectoryEntries().filter { it.isRegularFile() && (it.name.endsWith(".jar") || it.name.endsWith(".jar$DISABLED")) }
            .map { it.name.removeSuffix(DISABLED) to it }
            .filter { (n, _) -> n !in ours && !n.startsWith("mindcraft-unleashed") }
            .map { (n, p) -> HandJar(n, !p.name.endsWith(DISABLED), handMeta(p)) }
            .sortedBy { it.file.lowercase() }
    }

    private fun handMeta(p: Path): JarMod? {
        val key = "${p.toAbsolutePath()}|${p.fileSize()}|${Files.getLastModifiedTime(p).toMillis()}"
        return HAND_CACHE[key] ?: runCatching { JarMod.read(p) }.getOrNull()?.also { HAND_CACHE[key] = it }
    }

    fun setHandJar(target: ModTarget, file: String, on: Boolean) {
        val j = handJars(target).firstOrNull { it.file == file } ?: throw PackageException("no jar '$file' placed by hand in ${gameDir(target).resolve("mods")}")
        if (j.on == on) return
        val mods = gameDir(target).resolve("mods")
        val from = mods.resolve(if (on) "$file$DISABLED" else file)
        val to = mods.resolve(if (on) file else "$file$DISABLED")
        if (to.exists()) throw PackageException("$to already exists")
        Files.move(from, to)
    }

    fun problems(target: ModTarget): Map<String, String> = loaderOf(target)?.let { report(it, target).second }.orEmpty()

    fun disableProblems(target: ModTarget): List<String> {
        val p = problems(target)
        for (key in p.keys) {
            if (key.startsWith("jar:")) setHandJar(target, key.removePrefix("jar:"), false)
            else assign(key, target, false)
        }
        return p.keys.map { k -> if (k.startsWith("jar:")) k.removePrefix("jar:") else list().firstOrNull { it.key == k }?.name ?: k }
    }

    fun sync(gameDir: Path, loader: String, target: ModTarget) {
        val modsDir = gameDir.resolve("mods")
        Files.createDirectories(modsDir)
        val all = list()
        val (chosen, problems) = report(loader, target, all)
        if (problems.isNotEmpty()) {
            val who = if (target == ModTarget.Server) "The server" else target.id
            throw PackageException("$who was not started: ${problems.size} mod${if (problems.size == 1) "" else "s"} cannot load.\n" +
                problems.values.joinToString("\n") { "  - $it" } +
                "\nSwitch them off in ${if (target == ModTarget.Server) "the server's" else "$who's"} Mods (they stay in mods/ as .disabled)" +
                (if (target == ModTarget.Server) ", update the server's loader," else "") + " or remove them, then start again.")
        }
        val wanted = LinkedHashMap<String, Pair<Path, String?>>()
        chosen.forEach { wanted[it.file] = jar(it) to it.sha1 }
        all.filter { it.loader == loader && it.targets[target.id] == false }.forEach { wanted[it.file + DISABLED] = jar(it) to it.sha1 }
        if (target == ModTarget.Server && chosen.isNotEmpty()) packJarsFor(loader, chosen).forEach { wanted[it.fileName.toString()] = it to null }
        val record = modsDir.resolve(PLACED)
        val before = if (record.exists()) record.readLines().filter { it.isNotBlank() }.toSet() else emptySet()
        for ((name, src) in wanted) {
            if (!src.first.isRegularFile()) {
                out("warning: ${src.first} is missing; run the mod's update or add it again")
                continue
            }
            val target2 = modsDir.resolve(name)
            if (target2.isRegularFile() && target2.fileSize() == src.first.fileSize() && (src.second == null || digest("SHA-1", target2) == src.second)) continue
            val tmp = target2.resolveSibling("$name.tmp")
            Files.copy(src.first, tmp, StandardCopyOption.REPLACE_EXISTING)
            moveReplacing(tmp, target2)
        }
        (before - wanted.keys).forEach { modsDir.resolve(it).deleteIfExists() }
        record.writeText(wanted.keys.sorted().joinToString("\n", postfix = "\n"))
        ModConfigs(layout, this).applyPackage(gameDir)
    }

    // non-client pack jars needed by server mods (fabric api, kotlin adapter)
    private fun packJarsFor(loader: String, chosen: List<LibraryMod>): List<Path> {
        val pack = packMods(loader).filter { it.second.side != "client" }
        val provided = chosen.flatMap { it.provides }.toMutableSet()
        val needed = chosen.flatMap { it.depends }.toMutableSet()
        val picked = LinkedHashSet<Path>()
        while (true) {
            val add = pack.filter { (p, m) -> p !in picked && m.provides.any { it in needed && it !in provided } }
            if (add.isEmpty()) break
            add.forEach { (p, m) ->
                picked.add(p)
                provided.addAll(m.provides)
                needed.addAll(m.depends)
            }
        }
        return picked.toList()
    }

    private fun packMods(loader: String): List<Pair<Path, JarMod>> {
        val m = runCatching { layout.manifest() }.getOrNull() ?: return emptyList()
        val mods = m.loaders[loader]?.mods ?: return emptyList()
        return m.files.filter { it.path.startsWith("$mods/") && it.path.endsWith(".jar") }.mapNotNull { f ->
            val p = layout.pack.resolve(f.path)
            PACK_CACHE.getOrPut(f.sha256) { runCatching { JarMod.read(p) }.getOrNull() ?: return@mapNotNull null }.let { p to it }
        }
    }

    fun packProvides(loader: String): Set<String> = packMods(loader).flatMap { it.second.provides }.toSet()

    fun packOwn(loader: String): Set<String> = packMods(loader).flatMap { it.second.own }.toSet()

    private fun loaderCheck(loader: String) {
        val m = runCatching { layout.manifest() }.getOrNull()
        if (m != null && loader !in m.loaders) throw UsageException("this pack has no $loader loader (it has ${m.loaders.keys.joinToString()})")
    }

    fun loaderVersion(loader: String, target: ModTarget? = null): String? =
        (if (target == ModTarget.Server) layout.state().server?.takeIf { it.type == loader }?.loaderVersion(layout) else null)
            ?: runCatching { layout.manifest().loaders[loader]?.version }.getOrNull()

    fun meta(m: LibraryMod): JarMod? = JAR_CACHE[m.sha1] ?: runCatching { JarMod.read(jar(m)) }.getOrNull()?.also { JAR_CACHE[m.sha1] = it }

    companion object {
        const val PLACED = ".mindcraft-library"
        const val DISABLED = ".disabled"
        private val HAND_CACHE = ConcurrentHashMap<String, JarMod>()
        private const val TRIES = 8
        private val JAR_CACHE = ConcurrentHashMap<String, JarMod>()
        private val LOCK = Any()
        private val PACK_CACHE = ConcurrentHashMap<String, JarMod>()
        private const val MAX_JAR = 256L * 1024 * 1024

        fun safeName(name: String): String {
            val base = name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._+\\-]"), "_")
            if (!base.lowercase().endsWith(".jar") || base.length < 5 || base.startsWith(".")) throw PackageException("'$name' is not a jar file name")
            return base
        }

        fun curseForgeKey(layout: Layout): String? =
            (DotEnv.read(layout.envFile)["CURSEFORGE_API_KEY"] ?: System.getenv("CURSEFORGE_API_KEY"))?.ifBlank { null }

        fun defaultSources(layout: Layout): Map<String, ModSource> {
            val version = runCatching { layout.manifest().modVersion }.getOrDefault("dev")
            val http = JdkModHttp("Mindcraft-CE/mindcraft-unleashed/$version (https://git.mindcraft-ce.com/Mindcraft-CE/mindcraft-unleashed)")
            return mapOf("modrinth" to Modrinth(http), "curseforge" to CurseForge(http, curseForgeKey(layout)))
        }
    }
}

class ModConfigs(private val layout: Layout, private val library: ModLibrary) {
    data class Place(val scope: String, val bot: String?, val dir: Path) {
        val label
            get() = when (scope) {
                "package" -> "all bots and the server"
                "server" -> "the server"
                else -> bot!!
            }
    }

    private val packageDir = layout.mods.resolve("package")

    fun places(m: LibraryMod?): List<Place> = buildList {
        add(Place("package", null, packageDir))
        for (name in layout.botNames()) {
            val meta = runCatching { layout.bot(name).meta() }.getOrNull() ?: continue
            if (m != null && (meta.loader != m.loader || m !in library.selection(m.loader, ModTarget.Bot(name)))) continue
            add(Place("bot", name, layout.bot(name).dir))
        }
        val s = layout.state().server
        if (s != null && (m == null || (s.type == m.loader && m in library.selection(m.loader, ModTarget.Server)))) add(Place("server", null, layout.server))
    }

    fun place(scope: String, bot: String?): Place = when (scope) {
        "package" -> Place("package", null, packageDir)
        "server" -> layout.state().server?.let { Place("server", null, layout.server) } ?: throw PackageException("no local server")
        "bot" -> bot?.takeIf { Layout.NAME.matches(it) && layout.bot(it).exists() }?.let { Place("bot", it, layout.bot(it).dir) }
            ?: throw PackageException("no bot named '$bot'")
        else -> throw UsageException("config scope is package, bot or server")
    }

    fun files(m: LibraryMod): JsonObject {
        val tokens = setOf(m.modId, m.modId.replace('_', '-'), m.modId.replace('-', '_')).map { it.lowercase() }
        val found = sortedMapOf<String, MutableList<Place>>()
        val places = places(m)
        for (p in places) for (rel in configFiles(p)) {
            val first = rel.removePrefix("config/").removePrefix(serverConfigPrefix() ?: "\u0000").substringBefore('/').lowercase()
            val base = first.substringBefore('.')
            if (tokens.any { t -> base == t || first.startsWith("$t-") || first.startsWith("${t}_") || first.startsWith("$t.") })
                found.getOrPut(rel) { mutableListOf() } += p
        }
        return buildJsonObject {
            put("files", buildJsonArray {
                found.forEach { (path, ps) -> add(buildJsonObject {
                    put("path", path)
                    put("places", buildJsonArray { ps.forEach { p -> add(placeJson(p)) } })
                }) }
            })
            put("places", buildJsonArray { places.forEach { add(placeJson(it)) } })
        }
    }

    private fun placeJson(p: Place) = buildJsonObject {
        put("scope", p.scope)
        put("bot", p.bot)
        put("label", p.label)
        put("running", when (p.scope) {
            "bot" -> SupervisorLock.held(layout.bot(p.bot!!).lock)
            "server" -> SupervisorLock.held(layout.server.resolve("run/supervisor.lock"))
            else -> false
        })
    }

    fun read(p: Place, path: String): String {
        val f = resolve(p, path)
        if (!f.isRegularFile()) throw PackageException("$path does not exist for ${p.label}")
        if (f.fileSize() > MAX) throw PackageException("$path is larger than ${MAX / 1024} KB")
        return f.readText()
    }

    fun write(p: Place, path: String, text: String) {
        if (text.length > MAX) throw PackageException("config files are at most ${MAX / 1024} KB")
        writeAtomically(resolve(p, path), text)
    }

    fun delete(p: Place, path: String) { resolve(p, path).deleteIfExists() }

    fun applyPackage(gameDir: Path) {
        for (rel in configFiles(Place("package", null, packageDir))) {
            val src = packageDir.resolve(rel)
            val dst = gameDir.resolve(rel)
            val text = src.readText()
            if (dst.isRegularFile() && dst.readText() == text) continue
            writeAtomically(dst, text)
        }
    }

    private fun serverConfigPrefix(): String? {
        if (layout.state().server == null) return null
        val props = Properties().apply { layout.server.resolve("server.properties").takeIf { it.exists() }?.toFile()?.reader()?.use(::load) }
        return (props.getProperty("level-name")?.ifBlank { null } ?: "world") + "/serverconfig/"
    }

    private fun configFiles(p: Place): List<String> {
        val roots = listOfNotNull("config/", serverConfigPrefix()?.takeIf { p.scope == "server" })
        return roots.flatMap { r ->
            val root = p.dir.resolve(r)
            if (!root.isDirectory()) return@flatMap emptyList()
            Files.walk(root, 4).use { s -> s.filter { it.isRegularFile() }.toList() }
                .map { r + it.relativeTo(root).joinToString("/") }
                .filter { runCatching { check(p, it) }.isSuccess }
        }.sorted()
    }

    private fun check(p: Place, path: String): String {
        val norm = path.replace('\\', '/')
        val prefix = serverConfigPrefix()
        val allowed = norm.startsWith("config/") || (p.scope == "server" && prefix != null && norm.startsWith(prefix))
        if (!allowed || norm.split('/').any { it == ".." || it == "." || it.isEmpty() }) throw PackageException("'$path' is not a mod config path")
        if (norm == "config/mindcraft.json" || norm.startsWith("config/profiles/") || norm.startsWith("config/mindcraft/"))
            throw PackageException("$path is the bot's own config; edit it under Configure")
        if (norm.substringAfterLast('.', "").lowercase() !in EXTENSIONS) throw PackageException("$path is not a text config file")
        return norm
    }

    private fun resolve(p: Place, path: String): Path {
        val norm = check(p, path)
        val f = p.dir.resolve(norm).normalize()
        if (!f.startsWith(p.dir.normalize())) throw PackageException("'$path' is outside ${p.label}'s folder")
        return f
    }

    companion object {
        private const val MAX = 512 * 1024
        val EXTENSIONS = setOf("toml", "json", "json5", "jsonc", "properties", "cfg", "conf", "yml", "yaml", "txt", "ini", "snbt")
    }
}
