package org.mindcraftce.mindcraftUnleashed.core.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager

class RepeatedGoalTest {
    @Test
    fun plannerEchoKeepsOperatorGoalAndProgress() {
        val goals = GoalManager()
        val original = goals.addGoal("Make a pickaxe")
        goals.updateProgress(original.id, "Found wood")
        var changes = 0
        fun setGoal() = GoalTools.run("setGoal", goals, mapOf("goal" to " Make a pickaxe ", "priority" to 10)) { changes++ }
        repeat(2) { assertTrue(setGoal()!!.contains(original.id)) }
        assertEquals(0, changes)
        assertEquals(original, goals.getAllGoals().single())
        goals.completeGoal(original.id)
        setGoal()
        assertEquals(1, changes)
        assertEquals(2, goals.getAllGoals().size)
    }
}
