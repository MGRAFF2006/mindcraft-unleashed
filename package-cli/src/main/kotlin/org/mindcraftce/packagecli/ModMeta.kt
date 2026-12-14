package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.Manifest as JarManifest
import java.util.zip.ZipInputStream

data class JarMod(
    val loaders: Set<String>,
    val id: String,
    val name: String,
    val version: String,
    // "client", "server" or "both" (neoforge doesn't declare side)
    val side: String,
    // own id, declared provides and jar-in-jar ids
    val provides: Set<String>,
    val depends: Set<String>,
    // own id and provides, no bundled jars
    val own: Set<String> = provides,
    val needs: List<Need> = emptyList(),
    val dependRanges: Map<String, Need> = emptyMap(),
) {
    fun rangeProblem(dep: JarMod): String? {
        for (id in dep.own) {
            val n = dependRanges[id] ?: continue
            if (!n.accepts(dep.version)) return "$name needs ${dep.name} ${n.spec.joinToString(" or ")} (this build is ${dep.version})"
        }
        return null
    }

    data class Need(val loader: String, val on: String, val spec: List<String>) {
        fun accepts(version: String) =
            if (loader == "neoforge") spec.all { VersionRanges.mavenAccepts(it, version) } else VersionRanges.fabricAccepts(spec, version)
    }

    fun problem(loader: String, loaderVersion: String?, minecraft: String?, who: String = "this package"): String? {
        val label = if (loader == "neoforge") "NeoForge" else "Fabric Loader"
        for (n in needs.filter { it.loader == loader }) {
            val have = (if (n.on == "loader") loaderVersion else minecraft) ?: continue
            if (!n.accepts(have)) return "$name needs ${if (n.on == "loader") label else "Minecraft"} ${n.spec.joinToString(" or ")} ($who has $have)"
        }
        return null
    }

    companion object {
        private val BUILT_IN = setOf("minecraft", "java", "fabricloader", "fabric-loader", "fabric", "neoforge", "forge", "javafml",
            "mixinextras", "mixin", "kotlin")
        private const val MAX_NESTED = 64L * 1024 * 1024

        fun read(jar: Path): JarMod = Files.newInputStream(jar).use { read(it, jar.fileName.toString()) }

        fun read(input: InputStream, label: String): JarMod {
            val entries = HashMap<String, ByteArray>()
            val nested = ArrayList<ByteArray>()
            var any = false
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    any = true
                    val n = e.name
                    when {
                        n == "fabric.mod.json" || n == "META-INF/neoforge.mods.toml" || n == "META-INF/mods.toml" || n == "META-INF/MANIFEST.MF" ->
                            entries[n] = zip.readNBytes(1 shl 20)
                        n.endsWith(".jar") && (n.startsWith("META-INF/jars/") || n.startsWith("META-INF/jarjar/")) && e.size <= MAX_NESTED ->
                            nested += zip.readNBytes(MAX_NESTED.toInt())
                    }
                }
            }
            if (!any) throw PackageException("$label is not a jar")
            val fabric = entries["fabric.mod.json"]?.let { parseFabric(it.toString(Charsets.UTF_8), label) }
            val neo = entries["META-INF/neoforge.mods.toml"]?.let { parseNeoForge(it.toString(Charsets.UTF_8), entries["META-INF/MANIFEST.MF"]) }
            if (fabric == null && neo == null) {
                if ("META-INF/mods.toml" in entries) throw PackageException("$label is a Forge mod; the package runs Fabric and NeoForge (look for its NeoForge build)")
                throw PackageException("$label is not a Fabric or NeoForge mod (no fabric.mod.json or META-INF/neoforge.mods.toml)")
            }
            val main = fabric ?: neo!!
            val bundled = nested.flatMap { bytes -> runCatching { read(ByteArrayInputStream(bytes), label).provides }.getOrDefault(emptySet()) }
            return main.copy(
                loaders = setOfNotNull(fabric?.let { "fabric" }, neo?.let { "neoforge" }),
                provides = main.provides + (neo?.provides.orEmpty()) + bundled,
                own = main.provides + neo?.provides.orEmpty(),
                needs = fabric?.needs.orEmpty() + neo?.needs.orEmpty(),
                dependRanges = fabric?.dependRanges.orEmpty() + neo?.dependRanges.orEmpty(),
                depends = (main.depends + neo?.depends.orEmpty()) - BUILT_IN - main.provides - bundled.toSet(),
            )
        }

        private fun parseFabric(text: String, label: String): JarMod {
            val o = runCatching { PkgJson.parseToJsonElement(text).jsonObject }.getOrElse { throw PackageException("$label: fabric.mod.json is not valid JSON") }
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            val id = s("id") ?: throw PackageException("$label: fabric.mod.json has no id")
            val provides = (o["provides"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val side = when (s("environment")) {
                "client" -> "client"
                "server" -> "server"
                else -> "both"
            }
            val depends = o["depends"] as? JsonObject
            fun spec(k: String) = when (val v = depends?.get(k)) {
                is JsonPrimitive -> listOfNotNull(v.contentOrNull)
                is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                else -> null
            }
            val needs = listOfNotNull(spec("fabricloader")?.let { Need("fabric", "loader", it) }, spec("minecraft")?.let { Need("fabric", "minecraft", it) })
            val ranges = depends?.keys.orEmpty().filter { it !in BUILT_IN }.mapNotNull { k -> spec(k)?.let { k to Need("fabric", "mod", it) } }.toMap()
            return JarMod(setOf("fabric"), id, s("name") ?: id, s("version") ?: "?", side, (provides + id).toSet(),
                depends?.keys.orEmpty(), needs = needs, dependRanges = ranges)
        }

        private fun parseNeoForge(text: String, manifest: ByteArray?): JarMod {
            var table = ""
            val mods = ArrayList<MutableMap<String, String>>()
            val deps = ArrayList<MutableMap<String, String>>()
            var current: MutableMap<String, String>? = null
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore(" #").trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                if (line.startsWith("[")) {
                    table = line.trim('[', ']', ' ')
                    current = when {
                        line.startsWith("[[") && table == "mods" -> HashMap<String, String>().also { mods += it }
                        line.startsWith("[[") && table.startsWith("dependencies.") -> HashMap<String, String>().also { deps += it }
                        else -> null
                    }
                    continue
                }
                val eq = line.indexOf('=').takeIf { it > 0 } ?: continue
                val key = line.substring(0, eq).trim()
                val value = line.substring(eq + 1).trim().removeSurrounding("\"").removeSurrounding("'")
                current?.put(key, value)
            }
            val m = mods.firstOrNull() ?: throw PackageException("neoforge.mods.toml has no [[mods]] entry")
            val id = m["modId"] ?: throw PackageException("neoforge.mods.toml has no modId")
            val jarVersion = manifest?.let { runCatching { JarManifest(ByteArrayInputStream(it)).mainAttributes.getValue("Implementation-Version") }.getOrNull() }
            val version = m["version"]?.let { if (it.contains("\${file.jarVersion}")) jarVersion ?: "?" else it } ?: "?"
            val required = deps.filter { d -> d["type"]?.lowercase() == "required" || d["mandatory"] == "true" }.mapNotNull { it["modId"] }
            val needs = deps.filter { d -> d["type"]?.lowercase() !in setOf("optional", "incompatible", "discouraged") && d["mandatory"] != "false" }
                .mapNotNull { d ->
                    val range = d["versionRange"]?.ifBlank { null } ?: return@mapNotNull null
                    when (d["modId"]) {
                        "neoforge" -> Need("neoforge", "loader", listOf(range))
                        "minecraft" -> Need("neoforge", "minecraft", listOf(range))
                        else -> null
                    }
                }
            val ranges = deps.filter { d -> d["modId"] in required && d["modId"] !in BUILT_IN }
                .mapNotNull { d -> d["versionRange"]?.ifBlank { null }?.let { d["modId"]!! to Need("neoforge", "mod", listOf(it)) } }.toMap()
            return JarMod(setOf("neoforge"), id, m["displayName"] ?: id, version, "both", mods.mapNotNull { it["modId"] }.toSet(), required.toSet(),
                needs = needs, dependRanges = ranges)
        }
    }
}
