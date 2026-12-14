package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class FakeModrinthHttp : ModHttp {
    val jars = HashMap<String, ByteArray>()
    val versions = HashMap<String, MutableList<String>>()
    val projects = HashMap<String, String>()
    var badHash = false

    fun project(id: String, slug: String, side: Pair<String, String> = "required" to "required") {
        projects[id] = """{"id":"$id","slug":"$slug","title":"${slug.replaceFirstChar(Char::uppercase)}","description":"$slug mod","client_side":"${side.first}","server_side":"${side.second}"}"""
    }

    fun version(project: String, id: String, file: String, jar: ByteArray, deps: List<String> = emptyList(), date: String = "2026-11-0${versions[project].orEmpty().size + 1}") {
        jars["https://cdn.example/$file"] = jar
        val sha1 = MessageDigest.getInstance("SHA-1").digest(jar).joinToString("") { "%02x".format(it) }.let { if (badHash) "0$it".take(40) else it }
        val d = deps.joinToString(",") { """{"project_id":"$it","version_id":null,"dependency_type":"required"}""" }
        versions.getOrPut(project) { mutableListOf() } += """{"id":"$id","project_id":"$project","name":"$file","version_number":"${id}","date_published":"$date",
            "version_type":"release","files":[{"url":"https://cdn.example/$file","filename":"$file","primary":true,"size":${jar.size},"hashes":{"sha1":"$sha1"}}],
            "dependencies":[$d]}"""
    }

    override fun get(url: String, headers: Map<String, String>): String {
        val path = url.removePrefix("https://api.modrinth.com/v2").substringBefore('?')
        val parts = path.trim('/').split('/')
        return when {
            parts[0] == "project" && parts.size == 2 -> projects[parts[1]] ?: throw PackageException("not found")
            parts[0] == "project" && parts[2] == "version" -> "[" + versions[parts[1]].orEmpty().joinToString(",") + "]"
            parts[0] == "version" -> versions.values.flatten().first { it.contains("\"id\":\"${parts[1]}\"") }
            parts[0] == "search" -> """{"hits":[${projects.values.joinToString(",") { it.replace("\"id\"", "\"project_id\"") }}]}"""
            else -> throw PackageException("unexpected $url")
        }
    }

    override fun download(url: String, target: Path, maxBytes: Long) { target.writeBytes(jars[url] ?: throw PackageException("no $url")) }
}

object Jars {
    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    fun fabric(id: String, env: String = "*", depends: List<String> = emptyList(), nested: Map<String, ByteArray> = emptyMap(),
               loader: String = "*", version: String = "1.0", ranges: Map<String, String> = emptyMap()): ByteArray {
        val deps = (depends.map { it to (ranges[it] ?: "*") } + ("fabricloader" to loader) + ("minecraft" to "*")).joinToString(",") { "\"${it.first}\":\"${it.second}\"" }
        val json = """{"schemaVersion":1,"id":"$id","name":"${id.replaceFirstChar(Char::uppercase)}","version":"$version","environment":"$env","depends":{$deps}}"""
        return zip("fabric.mod.json" to json.toByteArray(), *nested.map { "META-INF/jars/${it.key}" to it.value }.toTypedArray())
    }

    fun neoforge(id: String, depends: List<String> = emptyList(), neoforge: String = "[26.3,)"): ByteArray {
        val deps = depends.joinToString("") { "[[dependencies.$id]]\n  modId=\"$it\"\n  type=\"required\"\n" }
        val toml = "modLoader=\"javafml\"\n[[mods]]\nmodId=\"$id\"\ndisplayName=\"$id mod\"\nversion=\"\${file.jarVersion}\"\n" +
            "[[dependencies.$id]]\n  modId=\"neoforge\"\n  type=\"required\"\n  versionRange=\"$neoforge\"\n$deps"
        return zip("META-INF/neoforge.mods.toml" to toml.toByteArray(), "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\nImplementation-Version: 2.5\n".toByteArray())
    }
}

class ModLibraryTest {
    @TempDir lateinit var tmp: Path

    private fun layout(): Layout {
        val layout = Layout(tmp.resolve("pkg"))
        val pack = layout.pack
        pack.resolve("mods").createDirectories()
        pack.resolve("neoforge-mods").createDirectories()
        val api = Jars.fabric("fabric-api", nested = mapOf("networking.jar" to Jars.fabric("fabric-networking-api-v1")))
        pack.resolve("mods/fabric-api.jar").writeBytes(api)
        pack.resolve("mods/mindcraft-unleashed-fabric-1.0.jar").writeBytes(Jars.fabric("mindcraft-unleashed", env = "client", depends = listOf("fabric-api")))
        pack.resolve("neoforge-mods/kotlinforforge.jar").writeBytes(Jars.neoforge("kotlinforforge"))
        val m = Manifest.build(pack, "1.0", "26.3", "26.3", mapOf(
            "fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods"), "neoforge" to Manifest.Loader("26.3.0.88", "0.88", "neoforge-mods")))
        writeAtomically(layout.manifestFile, PkgJson.encodeToString(Manifest.serializer(), m))
        layout.bot("bob").saveMeta(BotMeta("bob", "fabric"))
        layout.bot("alice").saveMeta(BotMeta("alice", "fabric"))
        layout.bot("neo").saveMeta(BotMeta("neo", "neoforge"))
        return layout
    }

    private val bob = ModTarget.Bot("bob")
    private val alice = ModTarget.Bot("alice")
    private val neo = ModTarget.Bot("neo")

    private fun lib(layout: Layout, http: FakeModrinthHttp, out: MutableList<String> = mutableListOf()) =
        ModLibrary(layout, { out += it }, mapOf("modrinth" to Modrinth(http), "curseforge" to CurseForge(http, null)))

    @Test
    fun readsFabricAndNeoforgeJarMetadata() {
        val f = JarMod.read(Jars.fabric("create", env = "*", depends = listOf("fabric-api", "java"),
            nested = mapOf("flywheel.jar" to Jars.fabric("flywheel"))).inputStream(), "create.jar")
        assertEquals(setOf("fabric"), f.loaders)
        assertEquals("both", f.side)
        assertEquals(setOf("create", "flywheel"), f.provides)
        assertEquals(setOf("fabric-api"), f.depends)

        val n = JarMod.read(Jars.neoforge("mekanism", depends = listOf("curios")).inputStream(), "mek.jar")
        assertEquals(setOf("neoforge"), n.loaders)
        assertEquals("2.5", n.version)
        assertEquals(setOf("curios"), n.depends)

        assertEquals("client", JarMod.read(Jars.fabric("sodium", env = "client").inputStream(), "s.jar").side)
        val forge = assertThrows<PackageException> { JarMod.read(Jars.zip("META-INF/mods.toml" to "x".toByteArray()).inputStream(), "old.jar") }
        assertTrue(forge.message!!.contains("Forge mod"))
        assertThrows<PackageException> { JarMod.read("not a zip".byteInputStream(), "x.jar") }
        assertThrows<PackageException> { JarMod.read(Jars.zip("readme.txt" to "hi".toByteArray()).inputStream(), "plain.jar") }
    }

    @Test
    fun installsDependenciesAndSkipsPackMods() {
        val layout = layout()
        val http = FakeModrinthHttp()
        http.project("P1", "create")
        http.project("P2", "flywheel")
        http.project("P3", "fabric-api")
        http.version("P3", "v3", "fabric-api-x.jar", Jars.fabric("fabric-api"))
        http.version("P2", "v2", "flywheel-1.jar", Jars.fabric("flywheel", depends = listOf("fabric-api")))
        http.version("P1", "v1", "create-1.jar", Jars.fabric("create", depends = listOf("flywheel", "fabric-networking-api-v1")), deps = listOf("P2", "P3"))
        val out = mutableListOf<String>()
        val lib = lib(layout, http, out)
        val create = lib.install("modrinth", "P1", "fabric", bob)
        assertEquals("fabric:create", create.key)
        assertEquals(mapOf("bob" to true), create.targets)
        assertEquals(listOf("fabric:create", "fabric:flywheel"), lib.list().map { it.key })
        val flywheel = lib.get("fabric:flywheel")
        assertTrue(flywheel.dependency)
        assertTrue(flywheel.targets.isEmpty())
        assertEquals(listOf("Create"), lib.requiredBy(flywheel))
        assertTrue(out.any { it.contains("comes with the package") }, out.toString())
        assertTrue(lib.missing("fabric").isEmpty(), lib.missing("fabric").toString())
        assertTrue(Files.exists(layout.mods.resolve("fabric/create-1.jar")))

        val again = assertThrows<PackageException> { lib.install("modrinth", "P3", "fabric", bob) }
        assertTrue(again.message!!.contains("already includes"))
    }

    @Test
    fun tracksDeclaredDependenciesEvenWhenNested() {
        val layout = layout()
        val http = FakeModrinthHttp()
        http.project("M", "modmenu")
        http.project("P", "placeholder")
        http.version("P", "p1", "placeholder-1.jar", Jars.fabric("placeholder-api"))
        http.version("M", "m1", "modmenu-1.jar", Jars.fabric("modmenu", depends = listOf("placeholder-api"),
            nested = mapOf("placeholder.jar" to Jars.fabric("placeholder-api"))), deps = listOf("P"))
        val lib = lib(layout, http)
        lib.install("modrinth", "M", "fabric", bob)
        assertEquals(listOf("fabric:placeholder-api"), lib.get("fabric:modmenu").requires)
        assertEquals(listOf("Modmenu"), lib.requiredBy(lib.get("fabric:placeholder-api")))
        lib.sync(layout.bot("bob").dir, "fabric", bob)
        assertTrue(layout.bot("bob").mods.resolve("placeholder-1.jar").exists())
        assertEquals(listOf("Modmenu", "Placeholder-api"), lib.remove("fabric:modmenu"))
    }

    @Test
    fun rejectsMismatchedDownloadHash() {
        val layout = layout()
        val http = FakeModrinthHttp().apply { badHash = true }
        http.project("P1", "create")
        http.version("P1", "v1", "create-1.jar", Jars.fabric("create"))
        val e = assertThrows<PackageException> { lib(layout, http).install("modrinth", "P1", "fabric", bob) }
        assertTrue(e.message!!.contains("sha1"))
        assertTrue(lib(layout, http).list().isEmpty())
        assertEquals(emptyList<Path>(), Files.list(layout.mods.resolve("fabric")).use { it.toList() })
    }

    @Test
    fun isolatesBotAndServerModsAndSyncsDependencies() {
        val layout = layout()
        layout.saveState(PackageState(server = ServerState("fabric", 25565)))
        val http = FakeModrinthHttp()
        http.project("C", "create")
        http.project("F", "flywheel")
        http.project("S", "sodium", "required" to "unsupported")
        http.version("F", "f1", "flywheel-1.jar", Jars.fabric("flywheel"))
        http.version("C", "c1", "create-1.jar", Jars.fabric("create", depends = listOf("flywheel", "fabric-networking-api-v1")), deps = listOf("F"))
        http.version("S", "s1", "sodium-1.jar", Jars.fabric("sodium", env = "client"))
        val out = mutableListOf<String>()
        val lib = lib(layout, http, out)
        lib.install("modrinth", "C", "fabric", bob)
        lib.install("modrinth", "S", "fabric", alice)
        lib.install("modrinth", "C", "fabric", ModTarget.Server)
        assertTrue(out.any { it.contains("already in the package") })
        assertTrue(assertThrows<PackageException> { lib.install("modrinth", "S", "fabric", ModTarget.Server) }.message!!.contains("client"))
        assertTrue(assertThrows<PackageException> { lib.install("modrinth", "C", "fabric", neo) }.message!!.contains("runs neoforge"))

        val bobDir = layout.bot("bob")
        bobDir.mods.createDirectories()
        bobDir.mods.resolve("by-hand.jar").writeText("mine")
        lib.sync(bobDir.dir, "fabric", bob)
        assertTrue(bobDir.mods.resolve("create-1.jar").exists() && bobDir.mods.resolve("flywheel-1.jar").exists())
        assertFalse(bobDir.mods.resolve("sodium-1.jar").exists())
        val aliceDir = layout.bot("alice")
        lib.sync(aliceDir.dir, "fabric", alice)
        assertTrue(aliceDir.mods.resolve("sodium-1.jar").exists())
        assertFalse(aliceDir.mods.resolve("create-1.jar").exists())

        lib.sync(layout.server, "fabric", ModTarget.Server)
        assertTrue(layout.server.resolve("mods/create-1.jar").exists())
        assertTrue(layout.server.resolve("mods/flywheel-1.jar").exists())
        assertTrue(layout.server.resolve("mods/fabric-api.jar").exists())
        assertFalse(layout.server.resolve("mods/mindcraft-unleashed-fabric-1.0.jar").exists())

        val research = layout.bot("research").also { it.saveMeta(BotMeta("research", "fabric", research = true)) }
        lib.sync(research.dir, "fabric", ModTarget.Bot("research"))
        assertTrue(research.mods.resolve("create-1.jar").exists() && research.mods.resolve("sodium-1.jar").exists())

        lib.assign("fabric:create", bob, false)
        assertTrue(bobDir.mods.resolve("create-1.jar.disabled").exists())
        lib.sync(bobDir.dir, "fabric", bob)
        assertFalse(bobDir.mods.resolve("create-1.jar").exists())
        assertTrue(bobDir.mods.resolve("create-1.jar.disabled").exists())
        assertFalse(bobDir.mods.resolve("flywheel-1.jar").exists())
        assertTrue(bobDir.mods.resolve("by-hand.jar").exists())
        assertTrue(lib.unassign("fabric:create", bob).isEmpty())

        assertEquals(listOf("Create", "Flywheel"), lib.forget(ModTarget.Server).sorted())
        assertEquals(listOf("fabric:sodium"), lib.list().map { it.key })
        lib.sync(layout.server, "fabric", ModTarget.Server)
        assertFalse(layout.server.resolve("mods/create-1.jar").exists())
        assertFalse(layout.server.resolve("mods/fabric-api.jar").exists())
    }

    @Test
    fun removesOrphanDependenciesAndPreservesTargetsOnUpdate() {
        val layout = layout()
        val http = FakeModrinthHttp()
        http.project("C", "create")
        http.project("F", "flywheel")
        http.version("F", "f1", "flywheel-1.jar", Jars.fabric("flywheel"))
        http.version("C", "c1", "create-1.jar", Jars.fabric("create", depends = listOf("flywheel")), deps = listOf("F"))
        val lib = lib(layout, http)
        lib.install("modrinth", "C", "fabric", bob)
        lib.install("modrinth", "C", "fabric", alice)
        lib.assign("fabric:create", alice, false)

        http.version("C", "c2", "create-2.jar", Jars.fabric("create", depends = listOf("flywheel")), deps = listOf("F"), date = "2026-12-01")
        assertEquals("c2", lib.updates()["fabric:create"]?.id)
        lib.update("fabric:create")
        val c = lib.get("fabric:create")
        assertEquals("create-2.jar", c.file)
        assertEquals(mapOf("bob" to true, "alice" to false), c.targets)
        assertFalse(layout.mods.resolve("fabric/create-1.jar").exists())
        assertNull(lib.update("fabric:create"))

        assertEquals(listOf("Create", "Flywheel"), lib.remove("fabric:create"))
        assertTrue(lib.list().isEmpty())
        assertFalse(layout.mods.resolve("fabric/flywheel-1.jar").exists())
    }

    @Test
    fun validatesUploadedModJarsAndLoaders() {
        val layout = layout()
        val lib = lib(layout, FakeModrinthHttp())
        val jar = tmp.resolve("up.jar")
        jar.writeBytes(Jars.neoforge("mekanism"))
        val m = lib.addJar(jar, "Mekanism 10.jar", target = neo)
        assertEquals("neoforge:mekanism", m.key)
        assertEquals(mapOf("neo" to true), m.targets)
        assertThrows<PackageException> { lib.addJar(jar, "Mekanism 10.jar", target = bob) }
        assertEquals("Mekanism_10.jar", m.file)
        assertEquals("upload", m.source)

        jar.writeBytes("hello".toByteArray())
        assertThrows<PackageException> { lib.addJar(jar, "x.jar") }
        assertThrows<PackageException> { lib.addJar(jar, "notes.zip") }
        jar.writeBytes(Jars.zip("fabric.mod.json" to """{"id":"both"}""".toByteArray(), "META-INF/neoforge.mods.toml" to "[[mods]]\nmodId=\"both\"\n".toByteArray()))
        assertTrue(assertThrows<PackageException> { lib.addJar(jar, "both.jar") }.message!!.contains("choose a loader"))
        assertEquals("fabric:both", lib.addJar(jar, "both.jar", "fabric").key)
        jar.writeBytes(Jars.fabric("modmenu", nested = mapOf("base.jar" to Jars.fabric("fabric-networking-api-v1"))))
        assertEquals("fabric:modmenu", lib.addJar(jar, "modmenu.jar").key)
        jar.writeBytes(Jars.neoforge("kotlinforforge"))
        assertTrue(assertThrows<PackageException> { lib.addJar(jar, "kff.jar") }.message!!.contains("already includes"))
    }

    @Test
    fun curseforgeRequiresApiKeyAndHandlesBlockedDownloads() {
        val layout = layout()
        val noKey = assertThrows<PackageException> { CurseForge(FakeModrinthHttp(), null).search("x", "fabric", "26.3") }
        assertTrue(noKey.message!!.contains("CURSEFORGE_API_KEY"))
        val http = object : ModHttp {
            override fun get(url: String, headers: Map<String, String>): String {
                assertEquals("k", headers["x-api-key"])
                return when {
                    url.contains("/files?") -> """{"data":[{"id":9,"modId":5,"displayName":"Big 1.0","fileName":"big-1.0.jar","fileDate":"2026-11-01","fileLength":3,"downloadUrl":null,"releaseType":1,"hashes":[],"dependencies":[]}]}"""
                    else -> """{"data":{"id":5,"name":"Big","slug":"big","summary":"","downloadCount":1,"links":{"websiteUrl":"https://www.curseforge.com/minecraft/mc-mods/big"}}}"""
                }
            }
            override fun download(url: String, target: Path, maxBytes: Long) = throw AssertionError("no download")
        }
        val lib = ModLibrary(layout, {}, mapOf("curseforge" to CurseForge(http, "k")))
        val e = assertThrows<PackageException> { lib.install("curseforge", "5", "fabric", bob) }
        assertTrue(e.message!!.contains("upload the jar"), e.message)
        assertTrue(e.message!!.contains("curseforge.com/minecraft/mc-mods/big"))
    }

    @Test
    fun discoversAndSyncsModConfigsAndRejectsBadPaths() {
        val layout = layout()
        val jar = tmp.resolve("c.jar").also { it.writeBytes(Jars.fabric("create")) }
        val lib = lib(layout, FakeModrinthHttp())
        val m = lib.addJar(jar, "create.jar", target = this.bob)
        val bob = layout.bot("bob")
        bob.dir.resolve("config").createDirectories()
        bob.dir.resolve("config/create-client.toml").writeText("a = 1\n")
        bob.dir.resolve("config/sodium-options.json").writeText("{}")
        bob.dir.resolve("config/mindcraft.json").writeText("{}")
        val c = ModConfigs(layout, lib)
        val files = c.files(m)
        assertTrue(files.toString().contains("config/create-client.toml"))
        assertFalse(files.toString().contains("sodium"))
        assertFalse(files.toString().contains("mindcraft.json"))

        val pkg = c.place("package", null)
        c.write(pkg, "config/create-client.toml", "a = 2\n")
        lib.sync(bob.dir, "fabric", this.bob)
        assertEquals("a = 2\n", bob.dir.resolve("config/create-client.toml").readText())

        val bobPlace = c.place("bot", "bob")
        assertThrows<PackageException> { c.write(bobPlace, "config/mindcraft.json", "{}") }
        assertThrows<PackageException> { c.write(bobPlace, "config/../../evil.toml", "x") }
        assertThrows<PackageException> { c.write(bobPlace, "mods/create.jar", "x") }
        assertThrows<PackageException> { c.write(bobPlace, "config/run.sh", "x") }
        assertThrows<PackageException> { c.place("bot", "../x") }
        assertEquals("{}", bob.dir.resolve("config/mindcraft.json").readText())
    }

    @Test
    fun restrictsJarUploadContentTypeAndOrigin() {
        val s = WebSecurity(null, setOf("127.0.0.1:8070"))
        fun req(path: String, type: String, vararg h: Pair<String, String>) =
            WebSecurity.Request("POST", path, mapOf("host" to "127.0.0.1:8070", "content-type" to type) + h)
        assertNull(s.check(req("/api/mods/upload", "application/java-archive")))
        assertEquals(415, s.check(req("/api/mods/remove", "application/java-archive"))?.status)
        assertEquals(403, s.check(req("/api/mods/upload", "application/java-archive", "origin" to "https://evil.example"))?.status)
        assertEquals(403, s.check(req("/api/mods/upload", "application/java-archive", "sec-fetch-site" to "cross-site"))?.status)
    }

    @Test
    fun readsModKnowledgeAndDeepResearchState() {
        val layout = layout()
        val k = ModKnowledge(layout)
        assertEquals("none", k.of("create")["status"]!!.toString().trim('"'))
        val dir = layout.library.resolve("skills/create/1.0").createDirectories()
        dir.resolve("cards.jsonl").writeText(
            """{"id":"create:a","mod":"create","name":"A","kind":"block"}""" + "\n" +
            """{"id":"create:b","mod":"create","name":"B","kind":"block","confidence":"observed"}""" + "\n" +
            """{"id":"create:c","mod":"create","name":"C"}""" + "\n")
        assertEquals("\"facts\"", k.of("create", "1.0")["status"].toString())
        dir.resolve("research.json").writeText("""{"done":["create:b"]}""")
        val st = k.of("create", "1.0")
        assertEquals("\"researching\"", st["status"].toString())
        assertEquals("3", st["cards"].toString())
        assertEquals("2", st["blocks"].toString())
        assertEquals("1", st["researched"].toString())
        dir.resolve("research.json").writeText("""{"done":["create:b"],"dangerous":["create:a"]}""")
        assertEquals("\"researching\"", k.of("create", "1.0")["status"].toString())
        dir.resolve("research.json").writeText("""{"done":["create:b"],"itemsDone":["create:c"],"dangerous":["create:a"]}""")
        val all = k.of("create", "1.0")
        assertEquals("\"researched\"", all["status"].toString())
        assertEquals("1", all["itemsTried"].toString())
        assertEquals("3", all["tried"].toString())
        layout.library.resolve("deep/create/1.0").createDirectories()
        layout.library.resolve("deep/create/1.0/coverage.json").writeText("""{"mod":"create","version":"1.0","entries":[
            {"id":"block:create:a","kind":"block","why":"x","state":"covered","by":"machines/a.json"},
            {"id":"item:create:c","kind":"item","why":"y"}]}""")
        val cov = k.of("create", "1.0")["coverage"]!!.jsonObject
        assertEquals("2", cov["entries"].toString())
        assertEquals("1", cov["pending"].toString())
        assertEquals("1", cov["covered"].toString())
        k.deep("create")
        assertEquals("\"requested\"", k.of("create", "1.0")["deep"]!!.jsonObject["phase"].toString())
        assertEquals(listOf("create"), k.wanted())
        layout.library.resolve("deep-requests.json").writeText("""{"requests":[]}""")
        layout.library.resolve("deep/create/1.0/state.json").writeText("""{"mod":"create","version":"1.0","phase":"working","rounds":2,"spentUsd":0.3,"budgetUsd":1.0,"current":"system Menu","log":[{"time":1,"text":"round 2: system Menu"}]}""")
        val deep = k.of("create", "1.0")["deep"]!!.jsonObject
        assertEquals("\"working\"", deep["phase"].toString())
        assertEquals("2", deep["rounds"].toString())
        assertEquals("\"system Menu\"", deep["current"].toString())
        layout.library.resolve("packs/create/tools").createDirectories()
        layout.library.resolve("packs/create/tools/press.js").writeText("pack.registerTool({ name: \"pressRun\" }, () => true);")
        layout.library.resolve("deep/create/1.0/coverage.json").writeText("""{"entries":[{"id":"system:m.Grid","kind":"system","why":"x"},
            {"id":"block:create:a","kind":"block","why":"y","systems":["m.Grid"],"state":"covered","by":"tools/press.js"}]}""")
        val detail = k.deepDetail("create")
        assertEquals("\"1.0\"", detail["version"].toString())
        assertEquals("\"working\"", detail["run"]!!.jsonObject["phase"].toString())
        val covList = detail["coverage"] as JsonArray
        assertEquals(listOf("pending", "covered"), covList.map { it.jsonObject["state"].toString().trim('"') })
        assertEquals("\"m.Grid\"", covList[1].jsonObject["system"].toString())
        val files = detail["files"] as JsonArray
        assertEquals("\"press.js\"", files.single().jsonObject["name"].toString())
        assertEquals(1, (detail["log"] as JsonArray).size)
        k.deep("create", stop = true)
        assertTrue(layout.library.resolve("deep-requests.json").readText().filterNot { it.isWhitespace() }.contains("\"stop\":true"))
        assertEquals("false", k.of("create", "2.0")["versionMatches"].toString())

        k.want("create")
        k.want("sodium")
        assertEquals(listOf("sodium", "create"), k.wanted())
        k.want("sodium", false)
        assertEquals(listOf("create"), k.wanted())
        assertEquals("false", k.researcher()["exists"].toString())

        layout.library.resolve("gaps.json").writeText("""[{"id":"x","mod":"create","kind":"design","subject":"design pass for create 1.0","status":"working","lastSeen":5}]""")
        assertEquals("\"working\"", k.of("create", "1.0")["design"].toString())
        layout.library.resolve("gaps.json").writeText("""[{"id":"x","mod":"create","kind":"design","subject":"design pass for create 1.0","status":"fixed","lastSeen":5}]""")
        layout.library.resolve("packs/create").createDirectories()
        layout.library.resolve("packs/create/VERSION").writeText("3\n")
        assertEquals("\"done\"", k.of("create", "1.0")["design"].toString())
        assertEquals("3", k.of("create", "1.0")["packVersion"].toString())
    }

    @Test
    fun evaluatesMavenAndFabricVersionRanges() {
        assertTrue(VersionRanges.compare("26.3.0.100", "26.3.0.88") > 0)
        assertTrue(VersionRanges.compare("26.4-", "26.3.0.101") > 0)
        assertTrue(VersionRanges.compare("26.4-alpha", "26.4") < 0)
        assertEquals(0, VersionRanges.compare("26.3", "26.3.0"))
        assertFalse(VersionRanges.mavenAccepts("[26.3.0.100,26.4-)", "26.3.0.88"))
        assertTrue(VersionRanges.mavenAccepts("[26.3.0.100,26.4-)", "26.3.0.101"))
        assertFalse(VersionRanges.mavenAccepts("[26.3.0.100,26.4-)", "26.4.0.1"))
        assertTrue(VersionRanges.mavenAccepts("26.3.0.88", "26.3.0.1"))
        assertTrue(VersionRanges.mavenAccepts("[1,2),[3,)", "3.5"))
        assertTrue(VersionRanges.fabricAccepts(listOf(">=0.19.2"), "0.19.5"))
        assertFalse(VersionRanges.fabricAccepts(listOf(">=0.20"), "0.19.5"))
        assertTrue(VersionRanges.fabricAccepts(listOf("~26.3"), "26.3.1"))
        assertFalse(VersionRanges.fabricAccepts(listOf("~26.3"), "26.4"))
        assertTrue(VersionRanges.fabricAccepts(listOf("26.3.x"), "26.3.2"))
        assertTrue(VersionRanges.fabricAccepts(listOf(">=27", "26.3"), "26.3"))
        assertTrue(VersionRanges.fabricAccepts(listOf(">=26.3- <26.4"), "26.3"))

        val j = JarMod.read(Jars.neoforge("guideme", neoforge = "[26.3.0.100,26.4-)").inputStream(), "g.jar")
        assertEquals("guideme mod needs NeoForge [26.3.0.100,26.4-) (this package has 26.3.0.88)", j.problem("neoforge", "26.3.0.88", "26.3"))
        assertNull(j.problem("neoforge", "26.3.0.101", "26.3"))
    }

    @Test
    fun picksNewestCompatibleBuildOrFails() {
        val layout = layout()
        val http = FakeModrinthHttp()
        http.project("G", "guide")
        http.version("G", "g1", "guide-1.jar", Jars.fabric("guide", version = "1.0"), date = "2026-10-01")
        http.version("G", "g2", "guide-2.jar", Jars.fabric("guide", version = "2.0", loader = ">=0.20"), date = "2026-11-01")
        val out = mutableListOf<String>()
        val m = lib(layout, http, out).install("modrinth", "G", "fabric", bob)
        assertEquals("1.0", m.version)
        assertTrue(out.any { it.contains("trying an older build") }, out.toString())

        http.project("N", "newonly")
        http.version("N", "n1", "newonly-1.jar", Jars.fabric("newonly", loader = ">=0.20"))
        val e = assertThrows<PackageException> { lib(layout, http).install("modrinth", "N", "fabric", bob) }
        assertTrue(e.message!!.contains("needs Fabric Loader >=0.20 (this package has 0.19.5)"), e.message)
    }

    @Test
    fun resolvesRequiredModDependencyWithinRange() {
        val layout = layout()
        val http = FakeModrinthHttp()
        http.project("A", "addon")
        http.project("L", "corelib")
        http.version("L", "l1", "corelib-1.jar", Jars.fabric("corelib", version = "1.0"), date = "2026-10-01")
        http.version("L", "l3", "corelib-3.jar", Jars.fabric("corelib", version = "3.0"), date = "2026-11-01")
        http.version("A", "a1", "addon-1.jar", Jars.fabric("addon", depends = listOf("corelib"), ranges = mapOf("corelib" to "<2")))
        val lib = lib(layout, http)
        lib.install("modrinth", "A", "fabric", bob)
        val core = lib.get("fabric:corelib")
        assertEquals("1.0", core.version)
        assertTrue(core.dependency)
        assertTrue(lib.missing("fabric").isEmpty())
    }

    @Test
    fun blocksStartOnIncompatibleModsUntilDisabled() {
        val layout = layout()
        val lib = lib(layout, FakeModrinthHttp())
        val jar = tmp.resolve("x.jar")
        jar.writeBytes(Jars.neoforge("guideme"))
        lib.addJar(jar, "guideme.jar", target = neo)
        jar.writeBytes(Jars.neoforge("ae2", depends = listOf("guideme"), neoforge = "*"))
        lib.addJar(jar, "ae2.jar", target = neo)
        jar.writeBytes(Jars.neoforge("other", neoforge = "*"))
        lib.addJar(jar, "other.jar", target = neo)
        assertEquals(3, lib.selection("neoforge", neo).size)

        layout.saveState(PackageState(server = ServerState("neoforge", 25565, version = "26.2.0.5")))
        lib.assign("neoforge:ae2", ModTarget.Server, true)
        lib.assign("neoforge:other", ModTarget.Server, true)
        val (placed, out) = lib.report("neoforge", ModTarget.Server)
        assertEquals(listOf("neoforge:other"), placed.map { it.key })
        assertEquals("guideme mod needs NeoForge [26.3,) (the server has 26.2.0.5)", out["neoforge:guideme"])
        assertTrue(out["neoforge:ae2"]!!.contains("needs 'guideme' (guideme mod needs NeoForge"), out.toString())

        val stop = assertThrows<PackageException> { lib.sync(layout.server, "neoforge", ModTarget.Server) }
        assertTrue(stop.message!!.contains("was not started: 2 mods cannot load"), stop.message)
        assertFalse(layout.server.resolve("mods/other.jar").exists())

        layout.server.resolve("mods/by-hand.jar").writeBytes(Jars.neoforge("byhand", neoforge = "[27,)"))
        assertTrue(lib.problems(ModTarget.Server).containsKey("jar:by-hand.jar"))
        assertEquals(setOf("guideme mod", "ae2 mod", "by-hand.jar"), lib.disableProblems(ModTarget.Server).toSet())
        assertTrue(lib.problems(ModTarget.Server).isEmpty())
        assertTrue(layout.server.resolve("mods/by-hand.jar.disabled").exists() && !layout.server.resolve("mods/by-hand.jar").exists())
        lib.sync(layout.server, "neoforge", ModTarget.Server)
        assertTrue(layout.server.resolve("mods/other.jar").exists())
        assertTrue(layout.server.resolve("mods/ae2.jar.disabled").exists())
        assertTrue(layout.server.resolve("mods/guideme.jar.disabled").exists())
        assertEquals(mapOf("neo" to true), lib.get("neoforge:guideme").targets.filterKeys { it != "@server" })
        lib.setHandJar(ModTarget.Server, "by-hand.jar", true)
        assertTrue(layout.server.resolve("mods/by-hand.jar").exists())

        jar.writeBytes(Jars.neoforge("late", neoforge = "[27,)"))
        assertTrue(assertThrows<PackageException> { lib.addJar(jar, "late.jar", target = neo) }.message!!.contains("needs NeoForge"))
    }

    @Test
    fun detectsLegacyServerLoaderVersionFromLibraries() {
        val layout = layout()
        val s = ServerState("neoforge", 25565)
        layout.server.resolve("libraries/net/neoforged/neoforge/26.3.0.88").createDirectories()
        layout.server.resolve("libraries/net/neoforged/neoforge/26.3.0.9").createDirectories()
        assertEquals("26.3.0.88", s.loaderVersion(layout))
        assertEquals("26.3.0.101", s.copy(version = "26.3.0.101").loaderVersion(layout))
    }

    @Test
    fun sanitizesUploadedJarNames() {
        assertEquals("Create_1.0.jar", ModLibrary.safeName("../Create 1.0.jar"))
        assertThrows<PackageException> { ModLibrary.safeName("x.zip") }
        assertThrows<PackageException> { ModLibrary.safeName(".jar") }
    }
}
