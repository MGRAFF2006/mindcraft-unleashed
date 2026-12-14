package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.HeadlessMcRelease
import org.mindcraftce.headlessmc.Platform
import org.mindcraftce.headlessmc.sha256
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PackageTest {
    private val release = HeadlessMcRelease.parse(Properties().apply {
        setProperty("version", "9.9")
        setProperty("linux-x64", "hmc-linux:" + sha256("linux".toByteArray()))
        setProperty("windows-x64", "hmc-win.exe:" + sha256("win".toByteArray()))
    })

    private fun pack(dir: Path): Path {
        dir.resolve("mods").createDirectories()
        dir.resolve("defaults/profiles").createDirectories()
        dir.resolve("mods/mindcraft-unleashed-fabric-1.0.jar").writeText("mod")
        dir.resolve("mods/fabric-api.jar").writeText("api")
        dir.resolve("defaults/profiles/default.json").writeText("{}")
        return dir
    }

    private fun manifest(dir: Path) = Manifest.build(dir, "1.0", "26.3", "26.3",
        mapOf("fabric" to Manifest.Loader("0.19.5", "0.19.5", "mods")), mapOf("mods/fabric-api.jar" to "maven:net.fabricmc.fabric-api:fabric-api:1"), release)

    @Test
    fun manifestVerifiesChecksumsAndFiles(@TempDir tmp: Path) {
        val dir = pack(tmp.resolve("pack"))
        val m = manifest(dir)
        assertEquals(listOf("defaults/profiles/default.json", "mods/fabric-api.jar", "mods/mindcraft-unleashed-fabric-1.0.jar"), m.files.map { it.path })
        assertEquals(sha256("api".toByteArray()), m.files[1].sha256)
        assertEquals(3L, m.files[1].size)
        assertEquals("maven:net.fabricmc.fabric-api:fabric-api:1", m.files[1].source)
        assertEquals(ConfigMigrations.CURRENT, m.configVersion)
        assertEquals(listOf("fabric", "26.3", "0.19.5"), m.loader("fabric").hmcVersion("fabric", m.minecraft))
        assertTrue(m.verify(dir).isEmpty())

        val text = PkgJson.encodeToString(Manifest.serializer(), m)
        assertEquals(m, PkgJson.decodeFromString(Manifest.serializer(), text))

        dir.resolve("mods/fabric-api.jar").writeText("apX")
        dir.resolve("defaults/profiles/default.json").toFile().delete()
        assertEquals(listOf("defaults/profiles/default.json: missing", "mods/fabric-api.jar: sha256 differs from the manifest"), m.verify(dir))
        dir.resolve("mods/fabric-api.jar").writeText("longer")
        assertTrue(m.verify(dir).any { it.startsWith("mods/fabric-api.jar: size 6") })
        assertThrows<PackageException> { m.loader("neoforge") }
    }

    @Test
    fun verifiesPinnedPlatformLauncher(@TempDir tmp: Path) {
        val m = manifest(pack(tmp.resolve("pack")))
        val f = tmp.resolve("headlessmc")
        val linux = Platform.parse("linux-x64")
        assertTrue(m.verifyLauncher(f, linux)!!.endsWith("is missing"))
        f.writeText("linux")
        assertNull(m.verifyLauncher(f, linux))
        f.writeText("win")
        assertTrue(m.verifyLauncher(f, linux)!!.contains("is the windows-x64 launcher"))
        f.writeText("tampered")
        assertTrue(m.verifyLauncher(f, linux)!!.contains("does not match"))
        assertTrue(m.verifyLauncher(f, Platform.parse("macos-arm64"))!!.contains("no launcher for macos-arm64"))
    }

    @Test
    fun formatsUsdWithDotAcrossLocales() {
        val saved = Locale.getDefault()
        try {
            for (tag in listOf("de-DE", "tr-TR", "ar-SA")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals("\$0.0123", usd(0.01234))
            }
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun parsesDotEnvFiles() {
        val env = DotEnv.parse("""
            # comment
            OPENROUTER_API_KEY=sk-or-123
            export MC_SERVER_HOST = play.example.org
            BARE=value # trailing comment
            HASH=a#b
            SINGLE='lit ${'$'}{x} \n'
            DOUBLE="line\nnext \"q\" \\ end"
            EMPTY=

        """.trimIndent())
        assertEquals("sk-or-123", env["OPENROUTER_API_KEY"])
        assertEquals("play.example.org", env["MC_SERVER_HOST"])
        assertEquals("value", env["BARE"])
        assertEquals("a#b", env["HASH"])
        assertEquals("lit \${x} \\n", env["SINGLE"])
        assertEquals("line\nnext \"q\" \\ end", env["DOUBLE"])
        assertEquals("", env["EMPTY"])
        assertThrows<IllegalArgumentException> { DotEnv.parse("NOEQUALS") }
        assertThrows<IllegalArgumentException> { DotEnv.parse("1BAD=x") }
        assertThrows<IllegalArgumentException> { DotEnv.parse("Q=\"open") }
    }

    @Test
    fun updatesDotEnvPreservingCommentsAndPermissions(@TempDir tmp: Path) {
        val f = tmp.resolve("bot/.env")
        DotEnv.update(f, linkedMapOf("A" to "1", "KEY" to "with space"), header = "Bot variables")
        assertEquals(mapOf("A" to "1", "KEY" to "with space"), DotEnv.read(f))
        assertTrue(f.readText().startsWith("# Bot variables\n"))
        f.toFile().appendText("# mine\nOTHER=keep\n")
        DotEnv.update(f, mapOf("A" to "2", "NEW" to "x\"y"))
        assertEquals(mapOf("A" to "2", "KEY" to "with space", "OTHER" to "keep", "NEW" to "x\"y"), DotEnv.read(f))
        assertTrue(f.readText().contains("# mine"))
        if (DotEnv.isPrivate(f) != null) {
            assertEquals(true, DotEnv.isPrivate(f))
            Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-r--r--"))
            assertEquals(false, DotEnv.isPrivate(f))
            DotEnv.restrict(f)
            assertEquals(true, DotEnv.isPrivate(f))
        }
    }

    @Test
    fun resolvesEnvAndFileReferences() {
        val env = mapOf("KEY" to "secret", "HOST" to "h", "EMPTY" to "")::get
        assertEquals("secret", EnvRefs.resolve("env:KEY", env))
        assertNull(EnvRefs.resolve("env:MISSING", env))
        assertEquals("d", EnvRefs.resolve("env:MISSING:-d", env))
        assertEquals("d", EnvRefs.resolve("env:EMPTY:-d", env))
        assertEquals("http://h:1/v1", EnvRefs.resolve("http://\${env:HOST}:\${env:PORT:-1}/v1", env))
        assertNull(EnvRefs.resolve("x\${env:MISSING}", env))
        assertEquals("env:KEY", EnvRefs.resolve("\\env:KEY", env))
        assertEquals("\\plain", EnvRefs.resolve("\\plain", env))
        assertEquals("plain", EnvRefs.resolve("plain", env))
        assertEquals("file-secret", EnvRefs.resolve("file:/run/secrets/k", env) { if (it == "/run/secrets/k") "file-secret\n" else null })
    }

    @Test
    fun rendersTemplateAndValidatesApiBind() {
        val template = PkgJson.parseToJsonElement(Path.of(System.getProperty("repo.root"), "package-cli/src/package/defaults/mindcraft.json").readText()).jsonObject
        val c = BotConfig.render(template, 8083, "127.0.0.1")
        val api = BotConfig.api(c, mapOf("MINDCRAFT_API_KEY" to "k")::get)
        assertEquals(BotConfig.Api(true, 8083, "127.0.0.1", "k"), api)
        val llm = c["llm"] as JsonObject
        assertEquals(JsonPrimitive("env:LLM_PROVIDER:-andy"), llm["provider"])
        assertEquals(JsonPrimitive("env:LLM_MODEL:-auto/mindcraft"), llm["model"])
        assertEquals(JsonPrimitive("env:ANDY_API_KEY"), llm["apiKey"])
        assertEquals(JsonPrimitive(ConfigMigrations.CURRENT), c["version"])
        assertNull(BotConfig.bindProblem(api))

        val open = BotConfig.api(BotConfig.render(template, 8084, "0.0.0.0"), emptyMap<String, String>()::get)
        assertEquals("", open.authKey)
        assertTrue(BotConfig.bindProblem(open)!!.contains("without api.authKey"))
        assertNull(BotConfig.bindProblem(open.copy(authKey = "k")))
        assertNull(BotConfig.bindProblem(open.copy(bind = "localhost")))
        assertNull(BotConfig.bindProblem(open.copy(bind = "::1")))
        assertTrue(BotConfig.isLoopback("127.0.0.2"))
        assertFalse(BotConfig.isLoopback("192.168.1.10"))
        assertFalse(BotConfig.isLoopback("example.org"))

        val fromEnv = PkgJson.parseToJsonElement("""{"api": {"enabled": "env:ON:-true", "port": "env:P", "bindAddress": "env:B:-127.0.0.1"}}""").jsonObject
        assertEquals(BotConfig.Api(true, 9000, "127.0.0.1", ""), BotConfig.api(fromEnv, mapOf("P" to "9000")::get))
        assertThrows<PackageException> { BotConfig.api(fromEnv, mapOf("P" to "nine")::get) }
    }

    @Test
    fun migratesLegacyConfigVersion() {
        val legacy = PkgJson.parseToJsonElement("""{"server": {"address": "a"}}""").jsonObject
        val r = ConfigMigrations.migrate(legacy)
        assertEquals(0, r.from)
        assertTrue(r.changed)
        assertEquals(JsonPrimitive(ConfigMigrations.CURRENT), r.config["version"])
        assertEquals(legacy["server"], r.config["server"])
        assertFalse(ConfigMigrations.migrate(r.config).changed)
        assertThrows<PackageException> { ConfigMigrations.migrate(PkgJson.parseToJsonElement("""{"version": 99}""").jsonObject) }
    }

    @Test
    fun configVersionMatchesMod() {
        val src = Path.of(System.getProperty("repo.root"), "common/src/main/kotlin/org/mindcraftce/mindcraftUnleashed/client/config/MindcraftConfig.kt").readText()
        val modVersion = Regex("const val CONFIG_VERSION = (\\d+)").find(src)!!.groupValues[1].toInt()
        assertEquals(modVersion, ConfigMigrations.CURRENT)
    }

    @Test
    fun allocatesApiPortsSkippingUsedAndBusy() {
        assertEquals(8081, Ports.next(emptySet(), { true }))
        assertEquals(8083, Ports.next(setOf(8081, 8082), { true }))
        assertEquals(8084, Ports.next(setOf(8081), { it != 8082 && it != 8083 }))
        val busy = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        busy.use { assertFalse(Ports.isFree(it.localPort)) }
    }

    @Test
    fun rotatesLogFilesKeepingFiveBackups(@TempDir tmp: Path) {
        val f = tmp.resolve("logs/console.log")
        RotatingLog(f, maxBytes = 10, keep = 5).use { log ->
            repeat(8) { i -> log.write("line-$i\n".toByteArray()) }
        }
        assertEquals("line-7\n", f.readText())
        assertEquals("line-6\n", tmp.resolve("logs/console.log.1").readText())
        assertEquals("line-2\n", tmp.resolve("logs/console.log.5").readText())
        assertFalse(tmp.resolve("logs/console.log.6").exists())
        RotatingLog(f, maxBytes = 10, keep = 5).use { it.write("x\n".toByteArray()) }
        assertEquals("line-7\nx\n", f.readText())
        RotatingLog(f, maxBytes = 10, keep = 5).use { it.write("y\n".toByteArray()) }
        assertEquals("y\n", f.readText())
        assertEquals("line-7\nx\n", tmp.resolve("logs/console.log.1").readText())
    }

    @Test
    fun parsesHeadlessMcFixedWidthTables() {
        val text = """
            name                version   home                                  current
            java-25             25        C:\Program Files\Java\jdk-25
            current             25        null                                  <------
        """.trimIndent()
        val rows = Hmc.table(text)
        assertEquals(listOf("java-25", "current"), rows.map { it["name"] })
        assertEquals("C:\\Program Files\\Java\\jdk-25", rows[0]["home"])
        assertEquals("null", rows[1]["home"])
        assertTrue(Hmc.table("name   uuid   type   provider\n-      -      -      -\n").isEmpty())
        assertEquals("Bot1", Hmc.table("name   uuid   type   provider\nBot1   1234   msa    default\n").single()["name"])
    }

    @Test
    fun parsesCliArgsAndHostPorts() {
        val a = Args(listOf("add", "bob", "--loader", "neoforge", "--server=play.example.org:25570", "--offline"))
        assertEquals(listOf("add", "bob"), a.positional)
        assertEquals("neoforge", a.value("--loader"))
        assertEquals("play.example.org:25570", a.value("--server"))
        assertTrue(a.has("--offline"))
        a.only("--loader", "--server", "--offline")
        assertThrows<UsageException> { a.only("--loader") }
        assertThrows<UsageException> { Args(listOf("--loader")) }
        assertEquals("play.example.org" to 25570, Commands.parseHostPort("play.example.org:25570"))
        assertEquals("localhost" to 25565, Commands.parseHostPort("localhost"))
        assertThrows<UsageException> { Commands.parseHostPort("h:99999") }
    }

    @Test
    fun syncsPackModsAndRemovesStaleJars(@TempDir tmp: Path) {
        val layout = Layout(tmp)
        pack(layout.pack)
        val m = manifest(layout.pack)
        val bot = layout.bot("bob")
        bot.mods.createDirectories()
        bot.mods.resolve("user-mod.jar").writeText("mine")
        bot.mods.resolve("mindcraft-unleashed-fabric-0.9.jar").writeText("old build")
        Launch.syncMods(layout, bot, m, "fabric")
        assertEquals("mod", bot.mods.resolve("mindcraft-unleashed-fabric-1.0.jar").readText())
        assertEquals("api", bot.mods.resolve("fabric-api.jar").readText())
        assertTrue(bot.mods.resolve("user-mod.jar").exists())
        assertFalse(bot.mods.resolve("mindcraft-unleashed-fabric-0.9.jar").exists())

        layout.pack.resolve("mods/fabric-api.jar").toFile().delete()
        layout.pack.resolve("mods/fabric-api-2.jar").writeText("api2")
        Launch.syncMods(layout, bot, manifest(layout.pack), "fabric")
        assertFalse(bot.mods.resolve("fabric-api.jar").exists())
        assertEquals("api2", bot.mods.resolve("fabric-api-2.jar").readText())
        assertTrue(bot.mods.resolve("user-mod.jar").exists())
    }

    @Test
    fun syncsPlayingBotModsToResearchBot(@TempDir tmp: Path) {
        val layout = Layout(tmp)
        pack(layout.pack)
        val m = manifest(layout.pack)
        val bob = layout.bot("bob").also { it.saveMeta(BotMeta("bob", "fabric")) }
        Launch.syncMods(layout, bob, m, "fabric")
        bob.mods.resolve("somemod-1.0.jar").writeText("content mod")
        layout.bot("neo").also {
            it.saveMeta(BotMeta("neo", "neoforge"))
            it.mods.createDirectories()
            it.mods.resolve("othermod.jar").writeText("x")
        }
        val research = layout.bot("research").also { it.saveMeta(BotMeta("research", "fabric", research = true)) }
        Launch.syncMods(layout, research, m, "fabric")
        Launch.syncPlayingMods(layout, research)
        assertEquals("content mod", research.mods.resolve("somemod-1.0.jar").readText())
        assertFalse(research.mods.resolve("othermod.jar").exists())
        assertEquals("api", research.mods.resolve("fabric-api.jar").readText())

        bob.mods.resolve("somemod-1.0.jar").toFile().delete()
        bob.mods.resolve("somemod-1.1.jar").writeText("updated")
        Launch.syncPlayingMods(layout, research)
        assertFalse(research.mods.resolve("somemod-1.0.jar").exists())
        assertEquals("updated", research.mods.resolve("somemod-1.1.jar").readText())
    }

    @Test
    fun buildsResearchBotConfig() {
        val c = BotConfig.research(PkgJson.parseToJsonElement("""{"server": {"address": "x", "autoConnect": true}, "behavior": {"brainEnabled": true}}""").jsonObject)
        val server = c["server"]!!.jsonObject
        assertEquals(JsonPrimitive(false), server["autoConnect"])
        assertEquals(JsonPrimitive(true), server["agentWithoutAutoConnect"])
        assertEquals(JsonPrimitive("x"), server["address"])
        assertEquals(JsonPrimitive(true), c["research"]!!.jsonObject["enabled"])
        assertEquals(JsonPrimitive(false), c["behavior"]!!.jsonObject["brainEnabled"])
        assertEquals(JsonPrimitive("research"), c["packDev"]!!.jsonObject["host"])
        val acp = BotConfig.research(PkgJson.parseToJsonElement("""{"packDev": {"host": "acp"}}""").jsonObject)
        assertEquals(JsonPrimitive("acp"), acp["packDev"]!!.jsonObject["host"])
    }

    @Test
    fun layersBotEnvOverPackageEnv(@TempDir tmp: Path) {
        val layout = Layout(tmp)
        DotEnv.update(layout.envFile, mapOf("OPENROUTER_API_KEY" to "shared", "MC_SERVER_HOST" to "a"))
        val bot = layout.bot("bob")
        DotEnv.update(bot.env, mapOf("MC_SERVER_HOST" to "b"))
        val vars = Launch.variables(layout, bot, mapOf("PATH" to "/bin", "MC_SERVER_HOST" to "process"))
        assertEquals("shared", vars["OPENROUTER_API_KEY"])
        assertEquals("b", vars["MC_SERVER_HOST"])
        assertEquals("/bin", vars["PATH"])
    }

    @Test
    fun unzipRejectsPathTraversal(@TempDir tmp: Path) {
        val zip = tmp.resolve("evil.zip")
        ZipOutputStream(Files.newOutputStream(zip)).use { z ->
            z.putNextEntry(ZipEntry("pkg/pack/manifest.json"))
            z.write("{}".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("../escape.txt"))
            z.write("x".toByteArray())
            z.closeEntry()
        }
        assertThrows<PackageException> { Commands.unzip(zip, tmp.resolve("out")) }
        assertFalse(tmp.resolve("escape.txt").exists())

        val good = tmp.resolve("good.zip")
        ZipOutputStream(Files.newOutputStream(good)).use { z ->
            z.putNextEntry(ZipEntry("pkg/pack/manifest.json"))
            z.write("{}".toByteArray())
            z.closeEntry()
        }
        Commands.unzip(good, tmp.resolve("ok"))
        assertEquals(tmp.resolve("ok/pkg"), Commands.packageRoot(tmp.resolve("ok")))
    }

    @Test
    fun supervisorLockIsExclusive(@TempDir tmp: Path) {
        val f = tmp.resolve("run/supervisor.lock")
        assertFalse(SupervisorLock.held(f))
        val lock = SupervisorLock.acquire(f)!!
        assertNull(SupervisorLock.acquire(f))
        lock.close()
        assertFalse(SupervisorLock.held(f))
    }

    @Test
    fun normalizesLocalhostToLoopbackIp() {
        assertEquals(mapOf("MC_SERVER_HOST" to "127.0.0.1"), Launch.loopbackHost(emptyMap()))
        assertEquals(mapOf("MC_SERVER_HOST" to "127.0.0.1"), Launch.loopbackHost(mapOf("MC_SERVER_HOST" to "LocalHost")))
        assertEquals(emptyMap<String, String>(), Launch.loopbackHost(mapOf("MC_SERVER_HOST" to "play.example.org")))
        assertEquals(emptyMap<String, String>(), Launch.loopbackHost(mapOf("MC_SERVER_HOST" to "::1")))
    }
}
