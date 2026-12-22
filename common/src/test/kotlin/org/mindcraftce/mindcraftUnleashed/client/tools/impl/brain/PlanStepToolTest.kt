package org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.core.agent.History
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class PlanStepToolTest {
    @Test
    fun plannerSeesGoalAndBlockersWithoutCopyingToolTranscripts() {
        val pulse = Agent.WorldPulseSnapshot(
            stats = "HP 20/20, night", equipment = "wooden_pickaxe",
            inventory = "mangrove_log x8", nearby = "zombie (7m)"
        )
        val outcomes = listOf(
            History.ToolOutcome("readSign", ToolStatus.OK, null, null, "Private sign text"),
            History.ToolOutcome("mine", ToolStatus.BLOCKED, "blocked", "No safe route", "Full mining report")
        )
        val context = PlanStepTool.observations("Light the camp", pulse, outcomes)
        assertTrue("Light the camp" in context && "mangrove_log x8" in context && "zombie (7m)" in context)
        assertTrue("No safe route" in context)
        assertFalse("Private sign text" in context || "Full mining report" in context)
    }

    @Test
    fun coordinatorCanConsultWithoutTakingAnAction() {
        assertTrue(BrainToolRegistry.get("planStep") === PlanStepTool)
        assertFalse(PlanStepTool.isAction)
    }
}
