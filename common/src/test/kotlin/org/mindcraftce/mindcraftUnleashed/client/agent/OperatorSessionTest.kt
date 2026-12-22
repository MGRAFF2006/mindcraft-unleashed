package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective

class OperatorSessionTest {
    @Test
    fun worldScopeSeparatesWorldsAndServersWithoutDisclosingPaths() {
        val key = OperatorSession.scopeFor("private world", null)!!
        assertEquals(64, key.length)
        assertFalse(key.contains("private"))
        assertEquals(key, OperatorSession.scopeFor("private world", "lan"))
        assertNotEquals(key, OperatorSession.scopeFor(null, "private world"))
        assertNotEquals(key, OperatorSession.scopeFor("other", null))
        assertNull(OperatorSession.scopeFor(null, null))
    }

    @Test
    fun selectingAnExistingGoalKeepsCompletedMilestonesAndPausesOtherWork() {
        val goals = GoalManager()
        val camp = goals.addGoal("camp")
        val tools = goals.addSubGoal(camp.id, "tools")!!
        goals.completeGoal(tools.id)
        goals.addGoal("food", priority = 1)
        OperatorSession.focus(goals, "farm")
        assertEquals(listOf("farm"), goals.getAllGoals().filter { it.status == GoalStatus.ACTIVE }.map { it.description })
        OperatorSession.focus(goals, null)
        assertNull(goals.getActiveGoal())
        OperatorSession.focus(goals, "camp")
        assertEquals(camp.id, goals.getActiveGoal()?.id)
        assertEquals(GoalStatus.COMPLETED, goals.getGoal(tools.id)?.status)
        assertEquals(3, goals.getAllGoals().size)
    }

    @Test
    fun adviceCanOnlyChangeBriefingAndFailureLeavesTheOriginalAssignment() {
        val task = TaskDirective("Build shelter", "Rain nearby", "Leave crops untouched", setOf("trade"), "local")
        val advised = MilestonePlanning.withAdvice(task, "Check the roof")
        assertEquals(task, advised.copy(briefing = task.briefing))
        assertTrue("Rain nearby" in advised.briefing && "Check the roof" in advised.briefing)
        assertSame(task, MilestonePlanning.withAdvice(task, null))
        assertTrue(MilestonePlanning.needsPlan(task.objective, 20f, false))
        assertFalse(MilestonePlanning.needsPlan(task.objective, 5f, false))
        assertFalse(MilestonePlanning.needsPlan(task.objective, 20f, true))
        assertFalse(MilestonePlanning.needsPlan("Flee to shelter", 20f, false))
        assertFalse(MilestonePlanning.needsPlan("craft wooden_pickaxe", 20f, false))
    }
}
