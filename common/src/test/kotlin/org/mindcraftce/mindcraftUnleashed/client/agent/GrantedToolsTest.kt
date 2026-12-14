package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackTool
import org.mindcraftce.mindcraftUnleashed.client.scripting.PackToolSpec
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionData
import org.mindcraftce.mindcraftUnleashed.client.tools.SavedActionTool
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.ToolGrants
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

class GrantedToolsTest {

    @Test
    fun frozenCoreSchemaContainsOnlySlimWorld() {
        ToolRegistry.registerDefaults()
        val base = CoreTools.frozenCoreTools(scriptAvailable = false, includeCaptureView = false)
        assertTrue(base.containsAll(CoreTools.DEFAULT_CORE_TOOLS))
        assertTrue(base.containsAll(CoreTools.CORE_DIRECTIVE_TOOLS))
        assertTrue("findTools" in base && "useTool" in base && "findBlocks" in base)
        assertFalse("runScript" in base || "scriptApi" in base || "captureView" in base)

        for (brainOwned in ToolGrants.BRAIN_OWNED) {
            assertFalse(brainOwned in base, "Brain-owned tool '$brainOwned' must not be in frozen core schema")
        }
        for (specialist in listOf("trade", "travelToDimension", "saveSkill", "barterPiglins", "smithNetherite", "requestTools", "build")) {
            assertFalse(specialist in base, "Specialist tool '$specialist' must not be in frozen core schema")
        }

        val withScripting = CoreTools.frozenCoreTools(scriptAvailable = true, includeCaptureView = false)
        assertTrue("runScript" in withScripting && "scriptApi" in withScripting)
        assertFalse("captureView" in withScripting)

        val withVision = CoreTools.frozenCoreTools(scriptAvailable = true, includeCaptureView = true)
        assertTrue("captureView" in withVision)

        val schemaNames = ToolRegistry.toSchemas(withVision).map { it.function.name }.toSet()
        assertEquals(withVision, schemaNames)
    }

    @Test
    fun frozenCoreSchemasStayByteIdentical() {
        ToolRegistry.registerDefaults()
        val coreSet = CoreTools.frozenCoreTools(scriptAvailable = true, includeCaptureView = false)
        val before = ToolRegistry.toSchemas(coreSet)

        val grants = ToolGrants()
        val directiveA = TaskDirective("mine iron", allowedTools = setOf("trade", "travelToDimension"))
        grants.request(directiveA, listOf("barterPiglins"), "need pearls", coreSet) { ToolRegistry.get(it) != null }
        val skill = SavedActionTool(SavedActionData("customWall", "Build a wall", emptyList(), "\"ok\""))
        val packTool = PackTool("sample_mod", PackToolSpec("sampleAction", "Sample pack tool", emptyList()))
        ToolRegistry.register(skill)
        ToolRegistry.register(packTool)
        try {
            val after = ToolRegistry.toSchemas(coreSet)
            assertEquals(before, after)
            assertFalse(after.any { it.function.name in setOf("trade", "travelToDimension", "barterPiglins", "customWall", "sampleAction") })
        } finally {
            ToolRegistry.unregister("customWall")
            ToolRegistry.unregister("sampleAction")
        }
    }

    @Test
    fun schemasAreSorted() {
        fun tool(n: String) = object : Tool {
            override val name = n
            override val description = n
            override val parameters = emptyList<ToolParameter>()
            override val isAction = false
            override suspend fun execute(agent: Agent, args: Map<String, Any?>) = ""
        }
        val names = ToolRegistry.schemasFor(listOf("smelt", "craft", "mine", "chat").map(::tool)).map { it.function.name }
        assertEquals(listOf("chat", "craft", "mine", "smelt"), names)
    }
}
