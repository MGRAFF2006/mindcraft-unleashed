package org.mindcraftce.packagecli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

class SupervisorTest {
    private fun crash(uptime: Duration = Duration.ofSeconds(20), healthy: Boolean = false) = RunEnd(1, false, uptime, healthy)

    @Test
    fun backsOffCrashesThenGivesUp() {
        val policy = RestartPolicy()
        assertEquals(RestartPolicy.Decision.Restart(Duration.ofSeconds(5), 1), policy.onEnd(crash()))
        assertEquals(RestartPolicy.Decision.Restart(Duration.ofSeconds(30), 2), policy.onEnd(crash()))
        assertEquals(RestartPolicy.Decision.Restart(Duration.ofMinutes(2), 3), policy.onEnd(crash()))
        assertEquals(RestartPolicy.Decision.GiveUp(4), policy.onEnd(crash()))
    }

    @Test
    fun doesNotRestartCleanExitOrRequestedStop() {
        assertTrue(RestartPolicy().onEnd(RunEnd(0, false, Duration.ofHours(1), true)) is RestartPolicy.Decision.Stop)
        assertTrue(RestartPolicy().onEnd(RunEnd(1, true, Duration.ofSeconds(3), false)) is RestartPolicy.Decision.Stop)
        assertTrue(RestartPolicy().onEnd(RunEnd(null, true, Duration.ofSeconds(3), false)) is RestartPolicy.Decision.Stop)
    }

    @Test
    fun countsUnhealthyExitZeroAsFailure() {
        val decision = RestartPolicy().onEnd(RunEnd(0, false, Duration.ofMinutes(3), false, unhealthy = "not connected"))
        assertEquals(RestartPolicy.Decision.Restart(Duration.ofSeconds(5), 1), decision)
    }

    @Test
    fun resetsFailureCountAfterHealthyRun() {
        val policy = RestartPolicy()
        policy.onEnd(crash())
        policy.onEnd(crash())
        assertEquals(RestartPolicy.Decision.Restart(Duration.ofSeconds(5), 1), policy.onEnd(crash(Duration.ofMinutes(30), healthy = true)))
        assertEquals(RestartPolicy.Decision.Restart(Duration.ofSeconds(30), 2), policy.onEnd(crash(Duration.ofMinutes(5), healthy = true)))
    }

    @Test
    fun requiresConnectionWithinStartupWindow() {
        val t0 = Instant.parse("2026-10-25T10:00:00Z")
        val watch = HealthWatch(t0)
        assertEquals(HealthWatch.Verdict.Waiting, watch.observe(t0.plusSeconds(600), gameRunning = false, connected = false))
        assertEquals(HealthWatch.Verdict.Waiting, watch.observe(t0.plusSeconds(700), gameRunning = true, connected = false))
        assertEquals(HealthWatch.Verdict.Waiting, watch.observe(t0.plusSeconds(700 + 179), gameRunning = true, connected = false))
        assertTrue(watch.observe(t0.plusSeconds(700 + 181), gameRunning = true, connected = false) is HealthWatch.Verdict.Unhealthy)

        val slow = HealthWatch(t0)
        slow.observe(t0, gameRunning = true, connected = false, progressAt = t0)
        for (m in 1L..19L) {
            assertEquals(HealthWatch.Verdict.Waiting, slow.observe(t0.plus(Duration.ofMinutes(m)), true, false, t0.plus(Duration.ofMinutes(m))))
        }
        assertTrue((slow.observe(t0.plus(Duration.ofMinutes(21)), true, false, t0.plus(Duration.ofMinutes(21))) as HealthWatch.Verdict.Unhealthy).reason.contains("20 min"))

        val stuck = HealthWatch(t0)
        stuck.observe(t0, gameRunning = true, connected = false, progressAt = t0)
        assertEquals(HealthWatch.Verdict.Waiting, stuck.observe(t0.plus(Duration.ofMinutes(4)), true, false, t0.plus(Duration.ofMinutes(2))))
        assertTrue((stuck.observe(t0.plus(Duration.ofMinutes(6)), true, false, t0.plus(Duration.ofMinutes(2))) as HealthWatch.Verdict.Unhealthy).reason.contains("no log output"))

        val ok = HealthWatch(t0)
        ok.observe(t0.plusSeconds(5), gameRunning = true, connected = false)
        assertEquals(HealthWatch.Verdict.Healthy, ok.observe(t0.plusSeconds(60), gameRunning = true, connected = true))
        assertEquals(HealthWatch.Verdict.Healthy, ok.observe(t0.plusSeconds(6000), gameRunning = true, connected = false))
    }

    @Test
    fun readsLastNonEmptyLogLine(@TempDir tmp: Path) {
        val log = tmp.resolve("latest.log")
        Files.writeString(log, "a\n".repeat(5000) + "[11:00:07] Loaded 0 recipe priority overrides\n\n")
        assertEquals("[11:00:07] Loaded 0 recipe priority overrides", lastLogLine(log))
        assertEquals(null, lastLogLine(tmp.resolve("missing.log")))
    }

    @Test
    fun marksNeverStartedGameUnhealthy() {
        val t0 = Instant.parse("2026-10-25T10:00:00Z")
        val watch = HealthWatch(t0)
        assertEquals(HealthWatch.Verdict.Waiting, watch.observe(t0.plus(Duration.ofMinutes(29)), gameRunning = false, connected = false))
        assertTrue(watch.observe(t0.plus(Duration.ofMinutes(31)), gameRunning = false, connected = false) is HealthWatch.Verdict.Unhealthy)
    }
}
