package org.mindcraftce.packagecli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class WindowsTest {
    @Test
    fun detectsWindowsJavaPaths() {
        assertTrue(Processes.isJava("C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.1.8-hotspot\\bin\\java.exe"))
        assertTrue(Processes.isJava("C:\\Users\\test user\\mindcraft\\java\\jdk-25+8-jre\\bin\\javaw.exe"))
        assertTrue(Processes.isJava("C:\\JAVA\\BIN\\JAVA.EXE"))
        assertTrue(Processes.isJava("/usr/lib/jvm/java-25/bin/java"))
        assertFalse(Processes.isJava("C:\\Users\\test user\\mindcraft\\bin\\headlessmc.exe"))
        assertFalse(Processes.isJava(""))
    }

    @Test
    fun parsesCrlfTablesAndDotEnv() {
        val rows = Hmc.table("name      version   home\r\njdk-25    25        C:\\Program Files\\Java\\jdk-25\r\n")
        assertEquals("C:\\Program Files\\Java\\jdk-25", rows.single()["home"])
        val env = DotEnv.parse("# notepad\r\nOPENROUTER_API_KEY=sk-or-v1-abc\r\nMC_SERVER_HOST=\"10.0.0.5\"\r\n")
        assertEquals("sk-or-v1-abc", env["OPENROUTER_API_KEY"])
        assertEquals("10.0.0.5", env["MC_SERVER_HOST"])
    }

    @Test
    fun launchesHeadlessWithRaycastVision() {
        assertEquals(listOf("profile", "launch", "--headless", "steve"), Launch.hmcArgs("steve", offline = false))
        assertEquals(listOf("profile", "launch", "--headless", "--offline", "ci"), Launch.hmcArgs("ci", offline = true))
        val vision = File("src/package/defaults/mindcraft.json").readText()
        assertTrue(Regex("\"source\"\\s*:\\s*\"raycast\"").containsMatchIn(vision))
    }

    @Test
    fun launcherScriptsKeepExpectedLineEndings() {
        val cmd = File("src/package/mindcraft.cmd").readText()
        assertTrue(cmd.split('\n').dropLast(1).all { it.endsWith("\r") }, "mindcraft.cmd must use CRLF")
        assertFalse(File("src/package/mindcraft").readText().contains('\r'), "mindcraft must use LF")
    }
}
