package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalAssists.Feature
import org.mindcraftce.mindcraftUnleashed.client.tools.ToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.BrainToolRegistry
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.query.SurvivalAssistTool

class SurvivalAssistsTest {
    private var now = 0L
    private val assists = SurvivalAssists { now }

    @Test fun separatePausesExpireAndDoNotSurviveReset() {
        assists.update(Feature.COMBAT, "pause")
        now = 119_999
        assertTrue(assists.paused(Feature.COMBAT))
        assertFalse(assists.paused(Feature.REFILL))
        assists.update(Feature.COMBAT, "status")
        assertNull(assists.update(Feature.COMBAT, "disable"))
        now++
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
        assertTrue(assists.noteOnly(20f, 18, 1, false))
        now += 8_000
        assertFalse(assists.noteOnly(20f, 18, 1, false))
        now += 31_000
        assertFalse(assists.noteOnly(20f, 18, 1, true))
        now += 31_000
        assertFalse(assists.noteOnly(20f, 18, 2, false))
        now += 31_000
        assertFalse(assists.noteOnly(10f, 18, 1, false))
        now += 31_000
        assertFalse(assists.noteOnly(20f, 5, 1, false))
        now += 31_000
        assists.update(Feature.QUIET, "pause")
        assertFalse(assists.noteOnly(20f, 18, 1, false))
        assists.reset()
        assertTrue(assists.noteOnly(20f, 18, 1, false))
    }

    @Test fun brainAndWorkerSeeTheSameSessionTool() {
        val tool = SurvivalAssistTool
        val previous = ToolRegistry.get(tool.name)
        try {
            ToolRegistry.register(tool)
            assertTrue(BrainToolRegistry.get(tool.name) === tool)
            assertTrue(BrainToolRegistry.schemas().any { it.function.name == tool.name })
            assertTrue(ToolRegistry.toSchemas(setOf(tool.name)).single().function.name == tool.name)
            ToolRegistry.unregister(tool.name)
            assertNull(BrainToolRegistry.get(tool.name))
        } finally {
            ToolRegistry.unregister(tool.name)
            if (previous != null) ToolRegistry.register(previous)
        }
    }
}
