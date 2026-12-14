package org.mindcraftce.mindcraftUnleashed.core.llm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetryPolicyTest {

    @Test
    fun backoffDoublesPerAttemptFromOneSecond() {
        assertEquals(1000L, RetryPolicy.backoffMs(0))
        assertEquals(2000L, RetryPolicy.backoffMs(1))
        assertEquals(4000L, RetryPolicy.backoffMs(2))
        assertEquals(8000L, RetryPolicy.backoffMs(3))
    }

    @Test
    fun retriesTransientStatuses() {
        for (status in listOf(429, 500, 502, 503)) {
            assertTrue(RetryPolicy.shouldRetry(status, attempt = 0, maxRetries = 3), "status $status")
            assertTrue(RetryPolicy.shouldRetry(status, attempt = 2, maxRetries = 3), "status $status")
        }
    }

    @Test
    fun stopsWhenAttemptsAreExhausted() {
        assertFalse(RetryPolicy.shouldRetry(429, attempt = 3, maxRetries = 3))
        assertFalse(RetryPolicy.shouldRetry(500, attempt = 5, maxRetries = 3))
    }

    @Test
    fun neverRetriesNonTransientStatuses() {
        for (status in listOf(400, 401, 403, 404, 422)) {
            assertFalse(RetryPolicy.shouldRetry(status, attempt = 0, maxRetries = 3), "status $status")
        }
    }

    @Test
    fun customRetryableSetExtendsDefault() {
        val claude = RetryPolicy.DEFAULT_RETRYABLE + 529
        assertFalse(RetryPolicy.shouldRetry(529, 0, 3))
        assertTrue(RetryPolicy.shouldRetry(529, 0, 3, claude))
        assertTrue(RetryPolicy.shouldRetry(429, 0, 3, claude))
    }

    @Test
    fun zeroMaxRetriesMeansOneAttempt() {
        assertFalse(RetryPolicy.shouldRetry(429, attempt = 0, maxRetries = 0))
    }
}
