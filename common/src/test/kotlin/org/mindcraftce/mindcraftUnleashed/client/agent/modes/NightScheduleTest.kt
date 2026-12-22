package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool

class NightScheduleTest {
    private fun nightCtx(
        isCreativeOrSpectator: Boolean = false,
        isPeaceful: Boolean = false,
        isHard: Boolean = false,
        isOverworld: Boolean = true,
        isThundering: Boolean = false,
        timeOfDay: Long = 14_000L,
        biome: String = "plains",
        openSky: Boolean = true,
        blockLight: Int = 0,
        hostileNear: Boolean = false,
        playerCompanionNear: Boolean = false,
        followingPlayer: Boolean = false,
        health: Float = 20f,
        weaponScore: Int = 0,
        armor: Int = 0,
        hasShield: Boolean = false,
        busy: Boolean = false,
        safeOrHandling: Boolean = false,
    ) = NightContext(
        isCreativeOrSpectator = isCreativeOrSpectator,
        isPeaceful = isPeaceful,
        isHard = isHard,
        isOverworld = isOverworld,
        isThundering = isThundering,
        timeOfDay = timeOfDay,
        biome = biome,
        openSky = openSky,
        blockLight = blockLight,
        hostileNear = hostileNear,
        playerCompanionNear = playerCompanionNear,
        followingPlayer = followingPlayer,
        health = health,
        weaponScore = weaponScore,
        armor = armor,
        hasShield = hasShield,
        busy = busy,
        safeOrHandling = safeOrHandling,
    )

    @Test
    fun deferOnlySafeSupplyTripsAndReevaluateWhenConditionsChange() {
        val ctx = nightCtx(timeOfDay = 20_051, weaponScore = 305, armor = 20, busy = true)
        assertTrue(NightSchedule.deferDusk(ctx, "obtain", 17))
        assertTrue(NightSchedule.deferDusk(ctx, "mine", 17))
        assertFalse(NightSchedule.deferDusk(ctx, null, 17))
        assertFalse(NightSchedule.deferDusk(ctx, "obtain", 7))
        for (risk in listOf(ctx.copy(hostileNear = true), ctx.copy(isThundering = true),
            ctx.copy(health = 10f), ctx.copy(isHard = true), ctx.copy(weaponScore = 0), ctx.copy(armor = 0))) {
            assertFalse(NightSchedule.deferDusk(risk, "obtain", 17))
        }
    }

    @Test
    fun duskRaisedOncePerNightAndOnThunderstorm() {
        assertNull(NightSchedule.duskDue(6_000, null))
        assertEquals(0L, NightSchedule.duskDue(6_000, null, isThundering = true))
        assertEquals(0L, NightSchedule.duskDue(12_000, null))
        assertEquals(0L, NightSchedule.duskDue(18_000, null))
        assertNull(NightSchedule.duskDue(18_000, 0L))
        assertNull(NightSchedule.duskDue(23_500, null))
        assertEquals(1L, NightSchedule.duskDue(24_000 + 12_500, 0L))
    }

    @Test
    fun duskDefersBrieflyForNearbyHostiles() {
        assertTrue(NightSchedule.raiseNow(hostileNear = false, deferredMs = 0))
        assertFalse(NightSchedule.raiseNow(hostileNear = true, deferredMs = 10_000))
        assertTrue(NightSchedule.raiseNow(hostileNear = true, deferredMs = NightSchedule.DEFER_MAX_MS))
    }

    @Test
    fun skipsPeacefulCreativeSafeBiomesAndLitBases() {
        assertTrue(NightSchedule.needsNightSafety(nightCtx()))
        assertFalse(NightSchedule.needsNightSafety(nightCtx(isPeaceful = true)))
        assertFalse(NightSchedule.needsNightSafety(nightCtx(isCreativeOrSpectator = true)))
        assertFalse(NightSchedule.needsNightSafety(nightCtx(isOverworld = false)))
        assertFalse(NightSchedule.needsNightSafety(nightCtx(biome = "mushroom_fields")))
        assertFalse(NightSchedule.needsNightSafety(nightCtx(openSky = false)))
        assertFalse(NightSchedule.needsNightSafety(nightCtx(blockLight = 8, hostileNear = false)))
        assertTrue(NightSchedule.needsNightSafety(nightCtx(blockLight = 8, hostileNear = true)))
        assertTrue(NightSchedule.needsNightSafety(nightCtx(timeOfDay = 6_000L, isThundering = true)))
    }

    @Test
    fun stayOutDependsOnGearCompanionAndHealth() {
        assertFalse(NightSchedule.canStayOut(nightCtx()))
        assertTrue(NightSchedule.canStayOut(nightCtx(weaponScore = 304, armor = 10, busy = true)))
        assertFalse(NightSchedule.canStayOut(nightCtx(isHard = true, weaponScore = 304, armor = 10, busy = true)))
        assertTrue(NightSchedule.canStayOut(nightCtx(isHard = true, weaponScore = 304, armor = 15, hasShield = true, busy = true)))
        assertTrue(NightSchedule.canStayOut(nightCtx(playerCompanionNear = true, weaponScore = 203)))
        assertTrue(NightSchedule.canStayOut(nightCtx(followingPlayer = true)))
        assertFalse(NightSchedule.canStayOut(nightCtx(followingPlayer = true, hostileNear = true, weaponScore = 0)))
        assertFalse(NightSchedule.canStayOut(nightCtx(weaponScore = 304, armor = 15, hasShield = true, health = 9f, busy = true)))
    }

    @Test
    fun reflexAndExposedFallbackTiming() {
        val dusk = 100_000L
        assertTrue(NightSchedule.reflexDue(dusk, dusk, brainEnabled = false, brainDecidedAt = 0))
        assertFalse(NightSchedule.reflexDue(dusk + 10_000, dusk, brainEnabled = true, brainDecidedAt = 0))
        assertTrue(NightSchedule.reflexDue(dusk + 30_000, dusk, brainEnabled = true, brainDecidedAt = 0))
        assertFalse(NightSchedule.reflexDue(dusk + 30_000, dusk, brainEnabled = true, brainDecidedAt = dusk + 2_000))

        assertFalse(NightSchedule.exposedFallbackDue(dusk + 40_000, dusk, nightCtx()))
        assertTrue(NightSchedule.exposedFallbackDue(dusk + 60_000, dusk, nightCtx()))
        assertFalse(NightSchedule.exposedFallbackDue(dusk + 60_000, dusk, nightCtx(isPeaceful = true)))
        assertFalse(NightSchedule.exposedFallbackDue(dusk + 60_000, dusk, nightCtx(blockLight = 10)))
        assertFalse(NightSchedule.exposedFallbackDue(dusk + 60_000, dusk, nightCtx(weaponScore = 304, armor = 10, busy = true)))
    }

    @Test
    fun retryOnlyRecognizesFailedShelterConstruction() {
        assertTrue(NightSchedule.shelterFailed("No shelter possible here: no dry, diggable ground"))
        assertTrue(NightSchedule.shelterFailed("Shelter failed: could not place the walls"))
        assertFalse(NightSchedule.shelterFailed("No shelter needed on peaceful difficulty"))
        assertFalse(NightSchedule.shelterFailed("Shelter not started: a zombie is 3 blocks away"))
        assertFalse(NightSchedule.shelterFailed("Action 'shelter' was interrupted"))
        assertFalse(NightSchedule.shelterFailed("Already enclosed here. Stayed in the shelter until morning."))
    }

    @Test
    fun helperRetriesOnlyAfterReachingClearDryGroundAwayFromFailedSite() {
        val river = BlockPos(10, 61, 20)
        val bank = BlockPos(20, 64, 20)
        val hurt = nightCtx(health = 4f)
        fun retry(ctx: NightContext = hurt, here: BlockPos = bank, helper: Boolean = true, dry: Boolean = true) =
            NightSchedule.retryShelter(ctx, 0L, river, here, helper, dry, processing = false, actionActive = false)

        assertTrue(retry())
        assertFalse(retry(here = river))
        assertFalse(retry(here = river.above(10).east(2)))
        assertFalse(retry(dry = false))
        assertFalse(retry(helper = false))
        assertFalse(retry(hurt.copy(hostileNear = true)))
        assertFalse(retry(hurt.copy(safeOrHandling = true)))
        assertFalse(retry(hurt.copy(openSky = false)))
        assertFalse(retry(hurt.copy(timeOfDay = 6_000, isThundering = true)))
        assertFalse(retry(hurt.copy(timeOfDay = 24_000 + 14_000L)))
        assertFalse(retry(nightCtx(weaponScore = 304, armor = 10, busy = true)))
    }

    @Test
    fun criticalHelperCanPreemptAWorkerReplyButNeverAnAction() {
        val river = BlockPos(10, 61, 20)
        fun retry(ctx: NightContext, actionActive: Boolean = false) =
            NightSchedule.retryShelter(
                ctx, 0L, river, river.east(10), activeHelper = true, dryGround = true,
                processing = true, actionActive = actionActive,
            )

        val critical = nightCtx(health = 6f, busy = true)
        assertTrue(retry(critical))
        assertFalse(retry(critical.copy(health = 7f)))
        assertFalse(retry(critical, actionActive = true))
        assertFalse(retry(critical.copy(hostileNear = true)))
        assertFalse(retry(critical.copy(safeOrHandling = true)))
    }

    @Test
    fun shelterStayExitsOnMorningPeacefulCreativeOrBreach() {
        assertNull(ShelterTool.stayExitReason(isDay = false, isThundering = false, isPeaceful = false, isCreativeOrSpectator = false, movedOut = false, breached = false))
        assertNull(ShelterTool.stayExitReason(isDay = true, isThundering = true, isPeaceful = false, isCreativeOrSpectator = false, movedOut = false, breached = false))
        assertNotNull(ShelterTool.stayExitReason(isDay = true, isThundering = false, isPeaceful = false, isCreativeOrSpectator = false, movedOut = false, breached = false))
        assertNotNull(ShelterTool.stayExitReason(isDay = false, isThundering = false, isPeaceful = true, isCreativeOrSpectator = false, movedOut = false, breached = false))
        assertNotNull(ShelterTool.stayExitReason(isDay = false, isThundering = false, isPeaceful = false, isCreativeOrSpectator = true, movedOut = false, breached = false))
        val breach = ShelterTool.stayExitReason(isDay = false, isThundering = false, isPeaceful = false, isCreativeOrSpectator = false, movedOut = false, breached = true)
        assertNotNull(breach)
        assertTrue("breached" in breach!!.lowercase())
    }
}
