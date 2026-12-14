package org.mindcraftce.mindcraftUnleashed.core.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective

class ToolContractsTest {
    @Test
    fun directTaskBuildsTaskDirective() {
        assertEquals(TaskDirective("mine iron", "use a stone pickaxe", "stay near spawn", setOf("trade", "smelt"), "fast"),
            BrainToolContracts.directive(mapOf("objective" to "mine iron", "briefing" to "use a stone pickaxe",
                "approach" to "stay near spawn", "tools" to " !trade(item), smelt ,", "model" to " fast ")))
        assertEquals(TaskDirective("mine iron"), BrainToolContracts.directive(mapOf("objective" to "mine iron", "tools" to " , ", "model" to "")))
        assertNull(BrainToolContracts.directive(mapOf("objective" to " ")))
    }

    @Test
    fun goalToolsMutateGoalManager() {
        val goals = GoalManager()
        var changes = 0
        fun run(name: String, vararg args: Pair<String, Any?>) = GoalTools.run(name, goals, mapOf(*args)) { changes++ }

        assertEquals("No active goal to complete", run("goalComplete"))
        assertEquals("No goals set", run("goalProgress"))
        val set = run("setGoal", "goal" to "get iron armor", "priority" to "2")!!
        assertTrue(set.startsWith("Goal set [") && set.endsWith("'get iron armor' (priority 2)"), set)
        val parent = goals.getActiveGoal()!!
        assertTrue(run("addSubGoal", "subGoal" to "mine 24 iron")!!.startsWith("Sub-goal added ["))
        assertEquals("Parent goal 'nope' not found", run("addSubGoal", "subGoal" to "x", "parentId" to "nope"))
        assertEquals("Progress logged: 8 ingots", run("goalProgress", "note" to "8 ingots"))
        assertEquals("Goal completed: get iron armor", run("goalComplete", "id" to parent.id))
        assertEquals(GoalStatus.COMPLETED, goals.getGoal(parent.id)!!.status)
        assertEquals(2, changes)
        assertNull(run("say"))
    }

    @Test
    fun contractsArePlainSpecs() {
        val all = GoalTools.ALL + listOf(
            BrainToolContracts.DIRECT_TASK,
            BrainToolContracts.QUICK_ACTION,
            BrainToolContracts.WAIT,
            TaskToolContracts.TASK_DONE,
            TaskToolContracts.TASK_BLOCKED,
            TaskToolContracts.FIND_TOOLS,
            TaskToolContracts.USE_TOOL,
            TaskToolContracts.SCRIPT_API
        )
        assertTrue(all.none { it.isAction })
        assertEquals(all.size, all.map { it.name }.toSet().size)
        assertEquals(listOf("objective"), BrainToolContracts.DIRECT_TASK.parameters.filter { it.required }.map { it.name })
        assertEquals(listOf("action"), BrainToolContracts.QUICK_ACTION.parameters.filter { it.required }.map { it.name })
        assertEquals(BrainToolContracts.QUICK_ACTION_NAMES, BrainToolContracts.QUICK_ACTION.parameters.first().enum)
        assertEquals(emptyList<String>(), TaskToolContracts.FIND_TOOLS.parameters.filter { it.required }.map { it.name })
        assertEquals(listOf("name"), TaskToolContracts.USE_TOOL.parameters.filter { it.required }.map { it.name })
        assertEquals(emptyList<String>(), TaskToolContracts.SCRIPT_API.parameters.filter { it.required }.map { it.name })
    }
}
