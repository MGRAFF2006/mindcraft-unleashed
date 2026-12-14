package org.mindcraftce.headlessmc

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class HeadlessMcTest {
    @Test
    fun pinnedReleaseCoversSupportedPlatforms() {
        val r = HeadlessMcRelease.pinned
        assertEquals(setOf("linux-arm64", "linux-x64", "macos-arm64", "macos-x64", "windows-x64"), r.assets.keys)
        val linux = r.asset(Platform.parse("linux-x64"))
        assertEquals("https://github.com/headlesshq/headlessmc/releases/download/${r.version}/headlessmc-launcher-linux-x64", linux.url)
        assertTrue(r.assets.values.all { it.sha256.matches(Regex("[0-9a-f]{64}")) })
        assertThrows<IllegalStateException> { r.asset(Platform("solaris", "sparc")) }
    }

    @Test
    fun platformDetection() {
        assertEquals("linux-x64", Platform.current("Linux", "amd64").id)
        assertEquals("macos-arm64", Platform.current("Mac OS X", "aarch64").id)
        assertEquals("windows-x64", Platform.current("Windows 11", "amd64").id)
        assertEquals("headlessmc.exe", Platform.parse("windows-x64").launcherName)
        assertEquals("headlessmc", Platform.parse("macos-arm64").launcherName)
    }

    @Test
    fun skipsDownloadWhenCachedChecksumMatches(@TempDir dir: Path) {
        val f = dir.resolve("x.bin")
        Files.write(f, byteArrayOf(1, 2, 3))
        assertEquals(f, Downloads.verified("http://127.0.0.1:9/never", sha256(byteArrayOf(1, 2, 3)), f))
        assertEquals(sha256(byteArrayOf(1, 2, 3)), sha256(f))
    }

    @Test
    fun buildsHMCDirectoryEnvironmentVariables() {
        val env = HeadlessMcEnv.of(Path.of("/p/hmc/bots/a"), Path.of("/p/hmc/minecraft"), javaHome = Path.of("/jdk"))
        assertEquals("/p/hmc/bots/a", env["HMC_FILES_LOCATION"])
        assertEquals("/p/hmc/minecraft", env["HMC_FILES_MC"])
        assertEquals("/jdk", env["HMC_JAVA_VERSIONS"])
        assertEquals("false", env["HMC_JLINE_ENABLED"])
        assertEquals(null, env["HMC_FILES_GAME"])
    }

    @Test
    fun escapesWindowsPathsForListProperties() {
        val env = HeadlessMcEnv.of(
            location = Path.of("C:\\Users\\Jane Doe\\mindcraft\\hmc\\bots\\a"),
            mcDir = Path.of("C:\\Users\\Jane Doe\\mindcraft\\hmc\\minecraft"),
            javaHome = Path.of("C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.1.8-hotspot"),
        )
        assertEquals("C:/Program Files/Eclipse Adoptium/jdk-25.0.1.8-hotspot", env["HMC_JAVA_VERSIONS"])
        assertEquals("C:\\Users\\Jane Doe\\mindcraft\\hmc\\bots\\a", env["HMC_FILES_LOCATION"])
        assertEquals("C:\\Users\\Jane Doe\\mindcraft\\hmc\\minecraft", env["HMC_FILES_MC"])
        assertEquals("D:/Smith, John/java/jdk-25+8-jre", HeadlessMcEnv.listItem("D:\\Smith, John\\java\\jdk-25+8-jre").replace("\\,", ","))
        assertEquals("D:/Smith\\, John/jre", HeadlessMcEnv.listItem("D:\\Smith, John\\jre"))
        assertEquals("/opt/java/jdk-25", HeadlessMcEnv.listItem("/opt/java/jdk-25"))
    }

    @Test
    fun testDetectsGraalVMJDKFromReleaseFile(@TempDir dir: Path) {
        val graal = dir.resolve("graalvm").also { Files.createDirectories(it) }
        Files.writeString(graal.resolve("release"), "JAVA_VERSION=\"25.0.2\"\nMODULES=\"java.base jdk.graal.compiler org.graalvm.collections org.graalvm.word\"\n")
        val temurin = dir.resolve("temurin").also { Files.createDirectories(it) }
        Files.writeString(temurin.resolve("release"), "JAVA_VERSION=\"25.0.1\"\nMODULES=\"java.base jdk.graal.compiler\"\n")
        assertTrue(JavaHomes.bundlesGraalSdk(graal))
        assertEquals(false, JavaHomes.bundlesGraalSdk(temurin))
        assertEquals(false, JavaHomes.bundlesGraalSdk(dir.resolve("missing")))
    }
}
