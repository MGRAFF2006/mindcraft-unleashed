package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModeArbitrationTest {
    @Test
    fun higherPriorityExclusivePreemptsLower() {
        assertTrue(ModeArbitration.canStart(candidatePriority = 2, candidateExclusive = true, activeExclusivePriorities = listOf(3, 4)))
        assertEquals(listOf(3, 4), ModeArbitration.toPreempt(candidatePriority = 2, candidateExclusive = true, activeExclusivePriorities = listOf(3, 4)))
    }

    @Test
    fun lowerOrEqualExclusiveYields() {
        assertFalse(ModeArbitration.canStart(candidatePriority = 3, candidateExclusive = true, activeExclusivePriorities = listOf(2)))
        assertFalse(ModeArbitration.canStart(candidatePriority = 2, candidateExclusive = true, activeExclusivePriorities = listOf(2)))
    }

    @Test
    fun nonExclusiveAlwaysRunsWithoutPreempting() {
        assertTrue(ModeArbitration.canStart(candidatePriority = 7, candidateExclusive = false, activeExclusivePriorities = listOf(1, 2)))
        assertTrue(ModeArbitration.toPreempt(candidatePriority = 7, candidateExclusive = false, activeExclusivePriorities = listOf(1, 2)).isEmpty())
    }
}
