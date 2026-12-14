package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mindcraftce.mindcraftUnleashed.core.agent.PromptFiles
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.readText
import kotlin.io.path.writeText

class PromptFilesTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun bundledDefaultsMaterialize() {
        val prompts = PromptFiles(dir)
        for (name in PromptFiles.NAMES) {
            assertTrue(prompts.load(name).isNotBlank(), name)
            assertEquals(prompts.load(name) + "\n", dir.resolve("$name.txt").readText())
        }
        assertTrue("\$CHARACTER" in prompts.load("brain-system"))
        assertTrue("brain-helper" in PromptFiles.NAMES)
        assertTrue("social-agent" in PromptFiles.NAMES)
        assertTrue("reflector" in PromptFiles.NAMES)
        assertTrue("\$CHARACTER" !in prompts.load("brain-helper"))
        assertTrue("[ESCALATE]" in prompts.load("social-agent") && "[SILENT]" in prompts.load("social-agent"))
        assertTrue("trustUpdates" in prompts.load("reflector") && "projectIdea" in prompts.load("reflector"))
        val taskRules = prompts.load("task-rules")
        assertTrue("task-rules" in PromptFiles.NAMES)
        assertTrue("acknowledge it in chat" !in taskRules, taskRules)
        assertTrue("stay in character" !in taskRules, taskRules)
        assertTrue("ask for clarification" !in taskRules, taskRules)
        assertTrue("HOW TO CALL TOOLS" !in taskRules, taskRules)
        assertTrue("mods.findItems" !in taskRules, taskRules)
    }

    @Test
    fun userEditsPersistAndUntouchedDefaultsRefresh() {
        PromptFiles(dir)
        dir.resolve("character.txt").writeText("my own character\n")
        val manifest = dir.resolve(".prompt-default-hashes")
        dir.resolve("rules.txt").writeText("old default\n")
        manifest.writeText(manifest.readText().replace(Regex("rules=\\w+"), "rules=" + sha("old default\n")))

        val prompts = PromptFiles(dir)
        assertEquals("my own character", prompts.load("character"))
        assertTrue(prompts.load("rules").startsWith("Rules:"))
    }

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }
}
