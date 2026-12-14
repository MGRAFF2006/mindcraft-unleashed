package org.mindcraftce.packagecli

import java.time.Duration
import java.time.Instant

data class RunEnd(
    val exitCode: Int?,
    val stopRequested: Boolean,
    val uptime: Duration,
    // true if /api/status said connected=true this run
    val wasHealthy: Boolean,
    val unhealthy: String? = null,
)

class RestartPolicy(
    private val delays: List<Duration> = listOf(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofMinutes(2)),
    private val stableAfter: Duration = Duration.ofMinutes(10),
) {
    sealed interface Decision {
        data class Stop(val reason: String) : Decision
        data class Restart(val delay: Duration, val failure: Int) : Decision
        data class GiveUp(val failures: Int) : Decision
    }

    var failures = 0
        private set

    fun onEnd(end: RunEnd): Decision {
        if (end.stopRequested) return Decision.Stop("stopped on request")
        if (end.exitCode == 0 && end.unhealthy == null) return Decision.Stop("the game exited cleanly")
        if (end.wasHealthy && end.uptime >= stableAfter) failures = 0
        failures++
        return if (failures > delays.size) Decision.GiveUp(failures) else Decision.Restart(delays[failures - 1], failures)
    }
}

class HealthWatch(
    private val launchedAt: Instant,
    private val quietTimeout: Duration = Duration.ofMinutes(3),
    private val gameStartTimeout: Duration = Duration.ofMinutes(30),
    private val connectTimeout: Duration = Duration.ofMinutes(20),
) {
    sealed interface Verdict {
        data object Waiting : Verdict
        data object Healthy : Verdict
        data class Unhealthy(val reason: String) : Verdict
    }

    var gameSeenAt: Instant? = null
        private set
    var connectedAt: Instant? = null
        private set

    // progressAt is when the game last wrote to its logs
    fun observe(now: Instant, gameRunning: Boolean, connected: Boolean, progressAt: Instant? = null): Verdict {
        if (connectedAt != null) return Verdict.Healthy
        if (gameRunning && gameSeenAt == null) gameSeenAt = now
        if (connected) {
            connectedAt = now
            return Verdict.Healthy
        }
        val seen = gameSeenAt
        return when {
            seen == null && Duration.between(launchedAt, now) > gameStartTimeout ->
                Verdict.Unhealthy("the game did not start within ${gameStartTimeout.toMinutes()} min")
            seen != null && Duration.between(seen, now) > connectTimeout ->
                Verdict.Unhealthy("not connected (/api/status) within ${connectTimeout.toMinutes()} min of the game starting")
            seen != null && Duration.between(maxOf(seen, progressAt ?: seen), now) > quietTimeout ->
                Verdict.Unhealthy("not connected and no log output for ${quietTimeout.toMinutes()} min (stuck)")
            else -> Verdict.Waiting
        }
    }
}
