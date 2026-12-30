package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.ContainerMemory
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.DeathRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos

class RecoveryTripTest {
    private val spawn = WorldPos(-54, 70, -65)
    private val surface = DeathRecord(0, "fall", x = -56, y = 69, z = -76, dimension = "overworld", timeOfDay = 20)
    private val empty = RecoveryKit.State(emptyMap(), "air", "air", emptySet(), 0, emptyMap())

    @Test fun noNakedReturnToTheDeepSuffocationSite() {
        val risk = ReturnRisk.assess(surface.copy(y = -41, cause = "suffocated in a wall"), spawn, "", false)
        assertTrue(risk.combat && risk.digging)
        assertTrue(RecoveryKit.next(empty, risk.combat, risk.digging) is RoutineStep.Blocked)
        assertTrue(ReturnRisk.assess(surface, spawn, "death.attack.inWall", false).digging)
    }

    @Test fun daylightMobKillsAndNightTripsRequireProtection() {
        assertTrue(ReturnRisk.assess(surface.copy(killedByMob = true), spawn, "", false).combat)
        assertTrue(ReturnRisk.assess(surface, spawn, "", true).combat)
        assertEquals(ReturnRisk(false, false, false), ReturnRisk.assess(surface, spawn, "", false))
        for (cause in listOf("death.attack.lava", "death.attack.onFire", "death.attack.drown", "death.attack.explosion.player"))
            assertTrue(ReturnRisk.assess(surface, spawn, cause, false).avoid)
    }

    @Test fun delayAtApprovalCannotSpendTheTravelOrCollectionMargin() {
        assertTrue(ReturnRisk.withinWindow(80.0, 250_000, 300_000, departing = true))
        assertFalse(ReturnRisk.withinWindow(80.0, 250_001, 300_000, departing = true))
        assertTrue(ReturnRisk.withinWindow(1.0, 299_000, 300_000, departing = false))
        assertFalse(ReturnRisk.withinWindow(0.0, 300_000, 300_000, departing = false))
    }

    @Test fun onlyLocalOwnedSupplyCachesQualify() {
        val entry = ContainerMemory.Entry(BlockPos(-50, 70, -65), emptyMap(), 0, "overworld", ContainerOwnership.OWN)
        for (owner in ContainerOwnership.entries)
            assertEquals(owner == ContainerOwnership.OWN, ReturnRisk.usableCache(entry.copy(ownership = owner), spawn))
        assertFalse(ReturnRisk.usableCache(entry.copy(dimension = "the_nether"), spawn))
        assertFalse(ReturnRisk.usableCache(entry.copy(pos = entry.pos.east()), spawn))
    }

    @Test fun kitAndUnrelatedGainsCannotStandInForTheDrops() {
        val lost = mapOf("diamond" to 9, "stone_pickaxe" to 1)
        val kit = mapOf("stone_pickaxe" to 1)
        assertTrue(ReturnRisk.recovered(lost, kit, kit + ("dirt" to 6)).isEmpty())
        assertEquals(mapOf("diamond" to 4), ReturnRisk.recovered(lost, kit, kit + ("diamond" to 4)))
        assertEquals(lost, ReturnRisk.recovered(lost, kit, mapOf("stone_pickaxe" to 2, "diamond" to 11)))
    }
}
