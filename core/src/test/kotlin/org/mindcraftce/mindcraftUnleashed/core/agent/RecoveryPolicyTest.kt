package org.mindcraftce.mindcraftUnleashed.core.agent

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.agent.RecoveryPolicy.Decision

class RecoveryPolicyTest {
    private val now = 1_000_000L
    private val spawn = Triple(0, -60, 0)

    private fun death(
        at: Long = now - 5_000, x: Int = 150, z: Int = 150, mob: Boolean = false, killer: String? = null,
        lost: Map<String, Int> = mapOf("diamond" to 5), dimension: String = "overworld",
    ) = DeathRecord(at = at, cause = "died", killer = killer, killedByMob = mob, x = x, y = -60, z = z,
        dimension = dimension, timeOfDay = 6000, itemsLost = lost)

    private fun decide(d: DeathRecord, earlier: List<DeathRecord> = emptyList(), recovering: DeathRecord? = null,
                       isDay: Boolean = true, respawnDim: String = "overworld") =
        RecoveryPolicy.decide(d, earlier, recovering, now, spawn, respawnDim, isDay)

    @Test
    fun testRecoversReachableDaytimeDeath() {
        val d = death()
        assertEquals(Decision.Recover(d.at + RecoveryPolicy.DESPAWN_MS), decide(d))
    }

    @Test
    fun skipsNightMobKills() {
        val zombie = decide(death(mob = true, killer = "Zombie"), isDay = false)
        assertTrue(zombie is Decision.Skip && "night" in zombie.reason && "Zombie" in zombie.reason, zombie.toString())
        assertTrue(decide(death(mob = false), isDay = false) is Decision.Recover)
        assertTrue(decide(death(mob = true), isDay = true) is Decision.Recover)
    }

    @Test
    fun skipsUnreachableDrops() {
        assertTrue(decide(death(x = 1500, z = 0)) is Decision.Skip)
        assertTrue(decide(death(at = now - 280_000, x = 20, z = 0)) is Decision.Skip)
    }

    @Test
    fun skipsRepeatDeath() {
        val first = death(at = now - 400_000, x = 145)
        val repeat = decide(death(), earlier = listOf(first))
        assertTrue(repeat is Decision.Skip && "already died there" in repeat.reason, repeat.toString())
        assertTrue(decide(death(), earlier = listOf(death(at = now - 700_000))) is Decision.Recover)
        assertTrue(decide(death(), earlier = listOf(death(at = now - 60_000, x = -150))) is Decision.Recover)
    }

    @Test
    fun abandonsActiveRecoveryOnDeath() {
        val first = death(at = now - 60_000)
        val again = decide(death(x = 152), earlier = listOf(first), recovering = first)
        assertEquals(Decision.Abandon("recovery abandoned: died again at the same spot"), again)
        val onTheWay = decide(death(x = 60, z = 60), earlier = listOf(first), recovering = first)
        assertEquals(Decision.Abandon("recovery abandoned: died again on the way back"), onTheWay)
    }

    @Test
    fun skipsEmptyDrops() {
        assertTrue(decide(death(lost = emptyMap())) is Decision.Skip)
        assertTrue(decide(death(dimension = "the_nether")) is Decision.Skip)
    }

    @Test
    fun isDayChecksDaytimeTickWindow() {
        assertTrue(RecoveryPolicy.isDay(6000))
        assertTrue(!RecoveryPolicy.isDay(18000))
        assertTrue(RecoveryPolicy.isDay(24000L * 3 + 100))
    }
}
