package org.mindcraftce.packagecli

import kotlinx.serialization.json.JsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.headlessmc.Platform
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories

class AcpAgentsTest {
    @TempDir lateinit var tmp: Path

    private val registry = """{"version": "1", "agents": [
        {"id": "antigravity-acp", "version": "1.4.5", "distribution": {"binary": {
            "linux-x86_64": {"archive": "https://dl.google.com/a-linux.zip", "cmd": "./agy_acp_server.par", "args": ["--uid="], "sha256": "ABC"},
            "windows-x86_64": {"archive": "https://dl.google.com/a-win.zip", "cmd": "./agy_acp_server.exe", "sha256": "def"}}}},
        {"id": "claude-acp", "version": "0.99.1", "distribution": {"npx": {"package": "@agentclientprotocol/claude-agent-acp@0.99.1"}}}]}"""

    @Test
    fun readsRegistryBuildAndPlatformArgs() {
        val build = AcpAgents.build(registry, "antigravity-acp", "linux-x86_64")
        assertEquals("1.4.5", build.version)
        assertEquals("abc", build.sha256)
        assertEquals("./agy_acp_server.par", build.cmd)
        assertEquals(listOf("--uid="), build.args)
        assertEquals(emptyList<String>(), AcpAgents.build(registry, "antigravity-acp", "windows-x86_64").args)
        assertTrue(assertThrows<PackageException> { AcpAgents.build(registry, "antigravity-acp", "darwin-aarch64") }.message!!.contains("no build"))
        assertTrue(assertThrows<PackageException> { AcpAgents.build(registry, "claude-acp", "linux-x86_64") }.message!!.contains("no binary"))
        assertEquals("darwin-aarch64", AcpAgents.registryPlatform(Platform("macos", "arm64")))
        assertEquals("linux-x86_64", AcpAgents.registryPlatform(Platform("linux", "x64")))
    }

    @Test
    fun prependsAgentBinToPath() {
        val layout = Layout(tmp)
        assertEquals(mapOf("PATH" to "/usr/bin"), AcpAgents.withPath(layout, mapOf("PATH" to "/usr/bin")))
        AcpAgents.bin(layout).createDirectories()
        val path = AcpAgents.withPath(layout, mapOf("Path" to "/usr/bin"))["Path"]!!
        assertEquals(AcpAgents.bin(layout).toString(), path.split(File.pathSeparator).first())
        assertTrue(path.endsWith("/usr/bin"))
    }

    @Test
    fun tokenizesCommands() {
        assertEquals(listOf("gemini", "--acp"), AcpAgents.tokenize(" gemini  --acp "))
        assertEquals(listOf("/opt/my agent/run", "-x"), AcpAgents.tokenize("\"/opt/my agent/run\" -x"))
    }
}

// run with: ACP_PROBE=<cmd> ./gradlew :package-cli:test --tests '*AcpProbeLive*'
@EnabledIfEnvironmentVariable(named = "ACP_PROBE", matches = ".+")
class AcpProbeLiveTest {
    @Test
    fun probe() {
        val result = AcpAgents.probe(AcpAgents.tokenize(System.getenv("ACP_PROBE")), System.getenv(), System.getenv("ACP_PROBE_AUTH"), 120_000)
        println("ACP probe: $result")
        assertTrue((result["models"] as? JsonArray) != null || result["authMethods"] != null)
    }
}

// run with: AGY_ZIP=<path> ./gradlew :package-cli:test --tests '*AcpInstallLive*'
@EnabledIfEnvironmentVariable(named = "AGY_ZIP", matches = ".+")
class AcpInstallLiveTest {
    @TempDir lateinit var tmp: Path

    @Test
    fun install() {
        val layout = Layout(tmp)
        val zip = Path.of(System.getenv("AGY_ZIP"))
        val downloads = layout.home.resolve("agents/downloads").createDirectories()
        Files.copy(zip, downloads.resolve("agy-acp-server-1.4.5-linux-x86_64.zip"))
        val version = AcpAgents.install(layout, "antigravity-acp", "agy_acp_server", ::println)
        println("installed $version")
        val vars = AcpAgents.withPath(layout, System.getenv())
        val exe = Checks.which("agy_acp_server", vars["PATH"])!!
        val result = AcpAgents.probe(listOf(exe.toString()), vars, null, 120_000)
        println("ACP probe via launcher: $result")
        assertTrue(result["authMethods"].toString().contains("oauth-personal"))
    }
}
