package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.runBlocking
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.FishTool

class FishingBiteTest {
    @Test
    fun warnsAboutAutoEatingOnlyForEdibleFishGainsWhenHungryOrRecovering() {
        fun hint(item: String, gain: Int = 1, food: Int = 13, health: Float = 5.29f) =
            FishTool.mealHint(mapOf(Identifier.parse(item) to gain), food, health, 20f)

        assertTrue("Auto-eat" in hint("cod", health = 20f))
        assertTrue("Food 15/20" in hint("salmon", food = 15))
        assertEquals("", hint("cod", food = 20))
        assertEquals("", hint("salmon", food = 15, health = 20f))
        assertEquals("", hint("cod", gain = -1))
        for (item in listOf("ink_sac", "pufferfish", "mod:cod")) assertEquals("", hint(item))
    }

    @Test
    fun fullPackMustAcceptTheRequestedCatchOrEitherFoodForGeneralFishing() {
        val cod = Identifier.parse("cod")
        val salmon = Identifier.parse("salmon")
        val blocked = requireNotNull(FishTool.catchBlocker(cod) { it == salmon })
        assertTrue("No room for cod" in blocked.text && "open ground" in blocked.text)
        assertFalse(blocked.succeeded)
        assertNull(FishTool.catchBlocker(cod) { it == cod })
        assertNull(FishTool.catchBlocker(null) { it == salmon })
        assertNull(FishTool.catchBlocker(null) { it == cod })
        assertFalse(requireNotNull(FishTool.catchBlocker(null) { false }).succeeded)
    }

    @Test
    fun avoidCastingThroughShelterWallsButKeepTheApproachToDistantWater() {
        val from = BlockPos(297, 61, -597)
        val blocked = BlockPos(297, 62, -593)
        val visible = BlockPos(302, 62, -597)
        val far = BlockPos(310, 62, -597)
        assertNull(FishTool.visibleTarget(from, listOf(blocked, far)) { false })
        assertEquals(visible, FishTool.visibleTarget(from, listOf(blocked, visible)) { it == visible })
        assertEquals(far, FishTool.visibleTarget(from, listOf(far)) { error("too far to cast") })
    }

    @Test
    fun recastWaitsForTheHandAndStopsIfTheMealDoesNotFinish() = runBlocking {
        val meal = ArrayDeque(listOf(true, true, false))
        assertNull(FishTool.awaitMeal { meal.removeFirst() })
        assertTrue(meal.isEmpty())
        assertFalse(requireNotNull(FishTool.awaitMeal(timeoutMs = 0) { true }).succeeded)
        assertNull(FishTool.awaitMeal(timeoutMs = 0) { false })
    }

    private fun FishingBite.feed(fromMs: Long, vararg samples: Pair<Boolean, Double>): List<Boolean> =
        samples.mapIndexed { i, (wet, dy) -> sample(fromMs + i * 25L, wet, dy) }

    @Test
    fun ignoresLandingSplash() {
        val bite = FishingBite()
        assertFalse(bite.landed)
        assertEquals(listOf(false, false, false), bite.feed(0, false to -0.5, true to -0.45, true to -0.3))
        assertTrue(bite.landed)
    }

    @Test
    fun detectsFastDropAfterSettling() {
        val bite = FishingBite()
        bite.sample(0, true, -0.4)
        assertFalse(bite.sample(1_200, true, 0.04))
        assertFalse(bite.sample(1_225, true, -0.08))
        assertTrue(bite.sample(1_250, true, -0.3))
    }

    @Test
    fun resetsSettleTimerAfterLeavingWater() {
        val bite = FishingBite()
        bite.sample(0, true, 0.0)
        bite.sample(1_500, false, 0.0)
        assertFalse(bite.sample(1_600, true, -0.3))
        assertTrue(bite.sample(2_700, true, -0.3))
    }

    @Test
    fun testPrefersMidRangeCastTarget() {
        val from = BlockPos(0, -60, 0)
        val water = listOf(BlockPos(1, -61, 0), BlockPos(4, -61, 0), BlockPos(7, -61, 1), BlockPos(12, -61, 0))
        assertEquals(BlockPos(4, -61, 0), FishTool.castTarget(from, water))
        assertEquals(BlockPos(1, -61, 0), FishTool.castTarget(from, listOf(BlockPos(1, -61, 0), BlockPos(12, -61, 0))))
        assertNull(FishTool.castTarget(from, emptyList()))
    }

    @Test
    fun testShiftsAimFartherAlongCastLine() {
        val eye = Vec3(0.5, -58.4, 0.5)
        val target = BlockPos(4, -61, 0)
        assertEquals(Vec3(4.5, -60.1, 0.5), FishTool.aimAt(eye, target, 0.0))
        val farther = FishTool.aimAt(eye, target, 1.5)
        assertEquals(6.0, farther.x, 1e-9)
        assertEquals(0.5, farther.z, 1e-9)
    }
}
