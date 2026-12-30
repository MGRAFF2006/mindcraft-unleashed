package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class FleeToolTest {
    @Test fun occludedBackupVetoesClearanceButDoesNotPreventEscapingAVisibleThreat() {
        val result = FleeTool.checkDistance("skeleton", 16, 400.0, attempted = false, uncertain = true)
        assertEquals(ToolStatus.FAILED, result?.status)
        assertNull(FleeTool.checkDistance("skeleton", 16, 16.0, attempted = false, uncertain = true))
    }

    @Test fun sightLossIsNotToolProgress() {
        val report = combatReport(org.mindcraftce.mindcraftUnleashed.client.skills.LOST_SIGHT)
        assertEquals(ToolStatus.BLOCKED, org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult.fromText(report).status)
        assertEquals("Threw snowball", combatReport("Threw snowball"))
    }

    @Test fun losingSightCannotVerifyAnEscape() {
        for (sq in listOf(null, 400.0)) {
            assertEquals(ToolCodes.INCOMPLETE, FleeTool.checkDistance("skeleton", 16, sq, true, uncertain = true)?.code)
        }
    }

    @Test
    fun distantSkeletonCannotProduceRepeatedEscapes() {
        for (sq in listOf(400.0, 256.0, null)) {
            val result = FleeTool.checkDistance("skeleton", 16, sq, attempted = false)!!
            assertEquals(ToolStatus.FAILED, result.status)
            assertEquals(ToolCodes.NO_PROGRESS, result.code)
        }
        assertNull(FleeTool.checkDistance("skeleton", 16, 255.9, attempted = false))
    }

    @Test
    fun pathCompletionOnlyCountsAfterSeparation() {
        assertEquals(ToolCodes.INCOMPLETE, FleeTool.checkDistance("skeleton", 16, 25.0, attempted = true)?.code)
        assertEquals(ToolStatus.OK, FleeTool.checkDistance("skeleton", 16, 256.0, attempted = true)?.status)
        assertEquals(ToolStatus.OK, FleeTool.checkDistance("skeleton", 16, null, attempted = true)?.status)
    }
}
