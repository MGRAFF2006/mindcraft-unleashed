package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.skills.Threats.Seen
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.SurvivalAssistTool

class SurvivalAssistsTest {
    private var now = 0L
    private val assists = SurvivalAssists { now }

    @Test fun separatePausesExpireAndDoNotSurviveReset() {
        assists.update(Feature.COMBAT, "pause")
        assertTrue(assists.localDefense(hasGoal = false))
        now = 119_999
        assertTrue(assists.paused(Feature.COMBAT))
        assertFalse(assists.paused(Feature.REFILL))
        assists.update(Feature.COMBAT, "status")
        assertNull(assists.update(Feature.COMBAT, "disable"))
        now++
        assertFalse(assists.localDefense(hasGoal = false))
        assertFalse(assists.paused(Feature.COMBAT))
        assists.update(Feature.REFILL, "pause")
        assists.update(Feature.COMBAT, "pause")
        assists.update(Feature.COMBAT, "resume")
        assertFalse(assists.paused(Feature.COMBAT))
        assertTrue(assists.paused(Feature.REFILL))
        assists.reset()
        assertFalse(assists.paused(Feature.REFILL))
    }

    @Test fun suppressOnlyIsolatedHealthyRetreats() {
        val ordinary = listOf(Seen("zombie", 3.0))
        assertTrue(assists.noteOnly(20f, 18, ordinary, true))
        now += 8_000
        assertFalse(assists.noteOnly(20f, 18, ordinary, true))
        now += 31_000
        for (type in listOf("creeper", "warden", "ravager", "skeleton", "witch", "unknown")) {
            assertFalse(assists.noteOnly(20f, 18, listOf(Seen(type, 3.0)), true))
            now += 31_000
        }
        now += 31_000
        assertFalse(assists.noteOnly(20f, 18, ordinary + ordinary, true))
        now += 31_000
        assertFalse(assists.noteOnly(20f, 18, ordinary, isolatedAndUnarmed = false))
        now += 31_000
        assertFalse(assists.noteOnly(10f, 18, ordinary, true))
        now += 31_000
        assertFalse(assists.noteOnly(20f, 5, ordinary, true))
        now += 31_000
        assists.update(Feature.QUIET, "pause")
        assertFalse(assists.noteOnly(20f, 18, ordinary, true))
        assists.reset()
        assertTrue(assists.noteOnly(20f, 18, ordinary, true))
    }

    @Test fun brainAndWorkerSeeTheSameSessionTool() {
        val tool = SurvivalAssistTool
        val previous = ToolRegistry.get(tool.name)
        try {
            tool.syncRegistration(false)
            assertNull(BrainToolRegistry.get(tool.name))
            tool.syncRegistration(true)
            assertTrue(BrainToolRegistry.get(tool.name) === tool)
            assertTrue(BrainToolRegistry.schemas().any { it.function.name == tool.name })
            assertTrue(ToolRegistry.toSchemas(setOf(tool.name)).single().function.name == tool.name)
            tool.syncRegistration(false)
            assertNull(BrainToolRegistry.get(tool.name))
        } finally {
            ToolRegistry.unregister(tool.name)
            if (previous != null) ToolRegistry.register(previous)
        }
    }
}
