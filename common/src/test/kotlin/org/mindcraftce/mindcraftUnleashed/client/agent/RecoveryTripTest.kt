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

    @Test fun reselectWeaponAfterDiggingBeforeCollecting() {
        val gear = empty.copy(hand = "stone_pickaxe", bag = mapOf("stone_sword" to 1, "stone_pickaxe" to 1), offhand = "shield")
        val step = RecoveryKit.next(gear, combat = true, digging = true) as RoutineStep.Call
        assertEquals("equip", step.name)
        assertEquals("stone_sword", step.args["item"])
        assertEquals(null, RecoveryKit.next(gear.copy(hand = "stone_sword"), true, true))
    }

    @Test fun interruptedTripStopsRetryingButStillCountsForImmediateRepeatDeath() {
        val trip = RecoveryWindow(1, 300_000)
        assertTrue(trip.current(1, 1_000))
        assertFalse(trip.current(2, 1_000))
        trip.retire(10_000, interrupted = true)
        assertFalse(trip.current(1, 10_001))
        assertTrue(trip.recentlyInterrupted(12_000))
        assertFalse(trip.recentlyInterrupted(40_001))
        val success = RecoveryWindow(1, 300_000)
        success.retire(10_000, interrupted = false)
        success.retire(10_001, interrupted = true)
        assertFalse(success.recentlyInterrupted(10_002))
        assertFalse(success.current(1, 10_002))
    }

    @Test fun ordinaryTasksRemainEligibleButPausedHelpersCannotRestart() {
        assertFalse(DeathWatcher.privateDeath(helper = false, hasGoal = true, paused = false))
        assertFalse(DeathWatcher.privateDeath(helper = true, hasGoal = false, paused = false))
        assertTrue(DeathWatcher.privateDeath(helper = true, hasGoal = false, paused = true))
        assertTrue(DeathWatcher.privateDeath(helper = true, hasGoal = true, paused = false))
    }

    @Test fun stoppedOrSupersededRespawnCannotResumeEvenWithoutAGoal() {
        val token = Any()
        assertTrue(DeathWatcher.pendingRecovery(token, token, 3, 3, null, null))
        assertFalse(DeathWatcher.pendingRecovery(token, Any(), 3, 3, null, null))
        assertFalse(DeathWatcher.pendingRecovery(token, token, 3, 4, null, null))
    }

    @Test fun noNakedReturnToTheDeepSuffocationSite() {
        val risk = ReturnRisk.assess(surface.copy(y = -41, cause = "suffocated in a wall"), spawn, "", false)
        assertTrue(risk.combat && risk.digging)
        assertTrue(RecoveryKit.next(empty, risk.combat, risk.digging) is RoutineStep.Blocked)
        assertTrue(ReturnRisk.assess(surface, spawn, "death.attack.inWall", false).digging)
    }

    @Test fun translatedDeathScreenRetainsTheHazardWhenThereWasNoChatBroadcast() {
        val localized = surface.copy(cause = "Spieler ging in Flammen auf")
        fun risk(key: String) = ReturnRisk.assess(localized, spawn,
            DeathWatcher.deathKey(net.minecraft.network.chat.Component.translatable(key)), false)
        assertTrue(risk("death.attack.inFire").avoid)
        assertTrue(risk("death.attack.drown").avoid)
        assertTrue(risk("death.attack.inWall").digging)
        assertTrue(ReturnRisk.assess(surface.copy(cause = "went up in flames"), spawn, "", false).avoid)
    }

    @Test fun daylightMobKillsAndNightTripsRequireProtection() {
        assertTrue(ReturnRisk.assess(surface.copy(killedByMob = true), spawn, "", false).combat)
        assertTrue(ReturnRisk.assess(surface, spawn, "", true).combat)
        assertEquals(ReturnRisk(false, false, false), ReturnRisk.assess(surface, spawn, "", false))
        val blast = ReturnRisk.assess(surface, spawn, "death.attack.explosion.player", false)
        assertTrue(blast.combat && !blast.avoid)
        for (cause in listOf("death.attack.lava", "death.attack.onFire", "death.attack.drown"))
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
        assertFalse(ReturnRisk.usableCache(entry, spawn, confirmed = false))
        for (owner in ContainerOwnership.entries)
            assertEquals(owner == ContainerOwnership.OWN, ReturnRisk.usableCache(entry.copy(ownership = owner), spawn, confirmed = true))
        assertFalse(ReturnRisk.usableCache(entry.copy(dimension = "the_nether"), spawn, confirmed = true))
        assertFalse(ReturnRisk.usableCache(entry.copy(pos = entry.pos.east()), spawn, confirmed = true))
    }

    @Test fun kitAndUnrelatedGainsCannotStandInForTheDrops() {
        val lost = mapOf("diamond" to 9, "stone_pickaxe" to 1)
        val receipts = RecoveryReceipts(lost)
        val kit = mapOf("stone_pickaxe" to 1)
        assertTrue(receipts.gains(kit + ("diamond" to 5)).isEmpty())
        receipts.observe(1, "diamond", 4, held = 5)
        receipts.observe(1, "diamond", 4, held = 5)
        assertTrue(receipts.gains(kit + ("diamond" to 5)).isEmpty())
        assertEquals(mapOf("diamond" to 4), receipts.gains(kit + ("diamond" to 11)))
        receipts.observe(2, "stone_pickaxe", 1, held = 1)
        receipts.observe(3, "diamond", 10, held = 9)
        assertEquals(lost, receipts.gains(mapOf("stone_pickaxe" to 2, "diamond" to 16)))
    }
}
