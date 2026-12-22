package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.persistence.BotStorage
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
    fun storageKeepsExistingWorldSavesSeparateFromServersAndUnknownSessions() {
        val key = BotStorage.worldDirectory("New World", null)
        assertEquals("c2F2ZTpOZXcgV29ybGQ", key)
        assertEquals(key, BotStorage.worldDirectory("New World", "lan"))
        assertNotEquals(key, BotStorage.worldDirectory(null, "New World"))
        assertNotEquals(key, BotStorage.worldDirectory("Other", null))
        assertNotEquals(BotStorage.worldDirectory(null, null), BotStorage.worldDirectory(null, null))
        assertTrue(BotStorage.worldDirectory(null, "a".repeat(240)).length < 255)
    }

    @Test
    fun benchmarkClientsHaveNoPathToTheLoopbackServerSave(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        val key = BotStorage.worldDirectory(null, "127.0.0.1:25565")
        val normal = BotStorage.statePath(dir, key, true)!!
        java.nio.file.Files.createDirectories(normal.parent)
        java.nio.file.Files.writeString(normal, "saved progress")
        assertNull(BotStorage.statePath(dir, key, false))
        assertEquals("saved progress", java.nio.file.Files.readString(normal))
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
    fun onlyFullyBriefedLocalWorkersSkipTheExtraPlanner() {
        val task = TaskDirective("Gather table supplies", "Get 4 obsidian and 3 sugar cane", "Check the shore first")
        assertTrue(MilestonePlanning.alreadyBriefed(task, true, false))
        assertFalse(MilestonePlanning.alreadyBriefed(task, true, true))
        assertFalse(MilestonePlanning.alreadyBriefed(task, false, false))
        assertFalse(MilestonePlanning.alreadyBriefed(task.copy(briefing = " "), true, false))
        assertFalse(MilestonePlanning.alreadyBriefed(task.copy(directive = ""), true, false))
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
