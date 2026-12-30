package org.mindcraftce.mindcraftUnleashed.client.world

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayerSightTest {
    private val eye = Vec3(-4.5, 65.5, 9.5)
    private val wall = BlockPos(-3, 65, 9)
    private val ore = wall.east()

    // Two full walls perpendicular to the X axis. The first can be mined away.
    private fun wallHit(end: Vec3, x: Int): BlockPos? {
        if (end.x < x) return null
        val t = (x - eye.x) / (end.x - eye.x)
        return BlockPos.containing(x.toDouble(), eye.y + (end.y - eye.y) * t, eye.z + (end.z - eye.z) * t)
    }

    @Test
    fun directChecksSeeTheWallAndAirInFrontButNotTheOreBehindIt() {
        val trace = { end: Vec3 -> wallHit(end, wall.x) }
        assertTrue(PlayerSight.canSee(eye, wall.west(), trace))
        assertTrue(PlayerSight.canSee(eye, wall, trace))
        assertFalse(PlayerSight.canSee(eye, ore, trace))
        assertTrue(PlayerSight.canSee(eye, ore) { wallHit(it, ore.x) })
    }

    @Test
    fun aSweepOnlyDiscoversFirstHitsAndRescansAfterMining() {
        val before = PlayerSight.survey(eye) { wallHit(it, wall.x) }
        val after = PlayerSight.survey(eye) { wallHit(it, ore.x) }
        assertTrue(wall in before)
        assertFalse(ore in before)
        assertTrue(ore in after)
        assertFalse(wall in after)
        assertTrue(before.all { it.x == wall.x })
    }

    @Test
    fun remoteCoordinatesCannotMoveTheViewpointOrCauseUnboundedRaycasts() {
        val distant = ore.east(64)
        assertFalse(PlayerSight.canSee(eye, distant) { error("Out-of-range lookup touched the world") })
        var rays = 0
        val seen = PlayerSight.survey(eye) {
            rays++
            assertTrue(it.distanceTo(eye) <= PlayerSight.RANGE + 1e-6)
            if (it.x > eye.x) wall else distant
        }
        assertEquals(setOf(wall), seen)
        assertTrue(rays in 1..1024)
    }
}
