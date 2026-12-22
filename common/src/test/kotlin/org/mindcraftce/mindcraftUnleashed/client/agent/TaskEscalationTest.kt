package org.mindcraftce.mindcraftUnleashed.client.agent

import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.History
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class TaskEscalationTest {
    private fun outcome(name: String, status: ToolStatus) = History.ToolOutcome(name, status, null, null, "")
    private val miss = outcome("collect", ToolStatus.BLOCKED)

    @Test
    fun warnsAboutRepeatedMissesEvenWithToolDiscoveryInBetween() {
        val recent = listOf(miss, outcome("useTool", ToolStatus.OK), outcome("collect", ToolStatus.FAILED))
        assertTrue(TaskEscalation.repeatedFailureWarning(recent)!!.contains("collect failed 2 times"))
    }

    @Test
    fun progressInterruptionOrChangingActionEndsTheWarning() {
        for (status in listOf(ToolStatus.OK, ToolStatus.PARTIAL, ToolStatus.CANCELLED)) {
            val result = outcome("collect", status)
            assertNull(TaskEscalation.repeatedFailureWarning(listOf(result, result, result)))
            assertNull(TaskEscalation.repeatedFailureWarning(listOf(miss, miss, result, miss)))
        }
        assertNull(TaskEscalation.repeatedFailureWarning(listOf(miss, miss, outcome("mine", ToolStatus.BLOCKED))))
    }
}
