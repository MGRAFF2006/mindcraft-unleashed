package org.mindcraftce.mindcraftUnleashed.client.knowledge

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GapsTest {
    @TempDir
    lateinit var dir: Path

    @BeforeEach
    fun setUp() {
        Library.overrideRoot = dir
    }

    @AfterEach
    fun tearDown() {
        Library.overrideRoot = null
    }

    @Test
    fun sightingsAggregatedCaseInsensitively() {
        val a = Gaps.record("somemod", "toolFailed", "container somemod:press", "Andy", "first", now = 1000)
        val b = Gaps.record("somemod", "toolFailed", "Container somemod:press", "Bea", "second", now = 2000)
        assertEquals(a.id, b.id)
        assertEquals(2, b.count)
        assertEquals(listOf("Andy", "Bea"), b.bots)
        assertEquals(1000, b.firstSeen)
        assertEquals(1, Gaps.all().size)
    }

    @Test
    fun evidenceKeepsLatestFive() {
        repeat(8) { Gaps.record("somemod", "scriptError", "tool meter", "Andy", "e$it") }
        assertEquals(listOf("e3", "e4", "e5", "e6", "e7"), Gaps.all().single().evidence.map { it.text })
    }

    @Test
    fun fixedGapReopensWhenSeenAgain() {
        val g = Gaps.record("somemod", "toolFailed", "x", "Andy", "")
        Gaps.update(g.id) { it.copy(status = Gap.FIXED, fixedIn = 3, fixedAt = 5) }
        val again = Gaps.record("somemod", "toolFailed", "x", "Andy", "")
        assertEquals(Gap.OPEN, again.status)
        assertTrue(again.notes.last().contains("v3"))
    }

    @Test
    fun recentBlockingGapsRankFirst() {
        val now = 30L * 24 * 3600 * 1000
        val often = Gaps.record("somemod", "toolFailed", "seen often", "Andy", "", now = now)
        repeat(20) { Gaps.record("somemod", "toolFailed", "seen often", "Andy", "", now = now) }
        val blocking = Gaps.record("somemod", "toolFailed", "blocks play", "Andy", "", now = now)
        Gaps.blocked(listOf(blocking.id), now = now)
        val old = Gaps.record("othermod", "screen", "old block", "Andy", "", now = now - 20L * 24 * 3600 * 1000)
        Gaps.blocked(listOf(old.id), now = now - 20L * 24 * 3600 * 1000)
        assertEquals(listOf(blocking.id, often.id, old.id), Gaps.ranked(now).map { it.id })
        Gaps.update(blocking.id) { it.copy(status = Gap.WORKING) }
        assertEquals(listOf(often.id, old.id), Gaps.ranked(now).map { it.id })
    }

    @Test
    fun concurrentRecordCallsLoseNothing() {
        val pool = Executors.newFixedThreadPool(4)
        repeat(40) { n -> pool.submit { Gaps.record("somemod", "toolFailed", "gap ${n % 4}", "bot$n", "") } }
        pool.shutdown()
        pool.awaitTermination(30, TimeUnit.SECONDS)
        assertEquals(4, Gaps.all().size)
        assertEquals(40, Gaps.all().sumOf { it.count })
    }
}
