package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PortalCastGeometryTest {

    private val anchor = BlockPos(30, 64, -15)

    @Test
    fun frameInterior() {
        for (front in Direction.Plane.HORIZONTAL) {
            val frame = PortalCastGeometry.frameCells(anchor, front)
            val interior = PortalCastGeometry.interiorCells(anchor, front)
            val mold = PortalCastGeometry.moldBlocks(anchor, front).map { it.pos }

            assertEquals(10, frame.size)
            assertEquals(6, interior.size)
            assertEquals(10, mold.size)
            val all = frame + interior + mold
            assertEquals(all.size, all.toSet().size, "overlap in $front")
        }
    }

    @Test
    fun moldBlocksBuild() {
        val groundY = anchor.y - 1
        for (front in Direction.Plane.HORIZONTAL) {
            val placed = HashSet<BlockPos>()
            for (step in PortalCastGeometry.moldBlocks(anchor, front)) {
                val supported = Direction.entries.any { d ->
                    val nb = step.pos.relative(d)
                    nb.y <= groundY || nb in placed
                }
                assertTrue(supported, "unsupported mold block ${step.pos} for $front")
                assertTrue(step.stand.distManhattan(step.pos) <= 5, "mold block out of Manhattan reach for $front")
                placed.add(step.pos)
            }
            for (dig in PortalCastGeometry.digCells(anchor, front)) {
                assertTrue(dig.stand.distManhattan(dig.pos) <= 4, "dig cell too far for $front")
            }
        }
    }

    @Test
    fun threeWaterPhasesCast() {
        for (front in Direction.Plane.HORIZONTAL) {
            val phases = PortalCastGeometry.phases(anchor, front)
            assertEquals(3, phases.size)

            val castTargets = mutableListOf<BlockPos>()
            for (phase in phases) {
                assertEquals(phase.waterCell, phase.support.relative(phase.face))
                val wEye = Vec3(phase.stand.x + 0.5, phase.stand.y + 1.62, phase.stand.z + 0.5)
                assertTrue(wEye.distanceTo(phase.pourAim) <= 4.3, "water pour out of reach for $front")
                for (aim in phase.scoopAims) {
                    assertTrue(wEye.distanceTo(aim) <= 4.3, "water scoop out of reach for $front")
                }
                for (pour in phase.pours) {
                    assertEquals(pour.target, pour.support.relative(pour.face), "support face mismatch for ${pour.target}")
                    val pEye = Vec3(pour.stand.x + 0.5, pour.stand.y + 1.62, pour.stand.z + 0.5)
                    assertTrue(pEye.distanceTo(pour.aim) <= 4.3, "lava pour out of reach for ${pour.target}")
                    castTargets.add(pour.target)
                }
            }
            assertEquals(PortalCastGeometry.frameCells(anchor, front).toSet(), castTargets.toSet())
            assertEquals(10, castTargets.size)
        }
    }

    @Test
    fun phaseCWaterScoopRaysClearTop() {
        val phaseC = PortalCastGeometry.phases(anchor, Direction.SOUTH)[2]
        val eye = Vec3(phaseC.stand.x + 0.5, phaseC.stand.y + 1.62, phaseC.stand.z + 0.5)
        val t0FrontZ = anchor.z + 1.0
        val t0TopY = anchor.y + 4.0

        for (aim in phaseC.scoopAims) {
            val t = (t0FrontZ - eye.z) / (aim.z - eye.z)
            val yAtFront = eye.y + t * (aim.y - eye.y)
            assertTrue(yAtFront > t0TopY + 0.1, "scoop ray clipped T0: y=$yAtFront <= $t0TopY")
            assertTrue(aim.y < anchor.y + 4.85, "scoop aim above water source height")
        }
    }

    @Test
    fun siteValidationAcceptsFlatGround() {
        val groundY = anchor.y - 1
        assertTrue(PortalCastGeometry.isSiteValid(
            anchor, Direction.SOUTH,
            isSolidNonWaterlog = { it.y <= groundY },
            isDiggableOrAir = { it.y == groundY },
            isAir = { it.y > groundY },
        ))

        val pitFloorHole = PortalCastGeometry.toWorld(anchor, Direction.SOUTH, 0, -2, -1)
        assertFalse(PortalCastGeometry.isSiteValid(
            anchor, Direction.SOUTH,
            isSolidNonWaterlog = { it.y <= groundY && it != pitFloorHole },
            isDiggableOrAir = { it.y == groundY },
            isAir = { it.y > groundY },
        ))

        val w3Blocker = PortalCastGeometry.toWorld(anchor, Direction.SOUTH, 0, 4, 1)
        assertFalse(PortalCastGeometry.isSiteValid(
            anchor, Direction.SOUTH,
            isSolidNonWaterlog = { it.y <= groundY || it == w3Blocker },
            isDiggableOrAir = { it.y == groundY },
            isAir = { it.y > groundY && it != w3Blocker },
        ))

        assertFalse(PortalCastGeometry.isSiteValid(
            anchor, Direction.SOUTH,
            isSolidNonWaterlog = { it.y <= groundY },
            isDiggableOrAir = { it.y == groundY },
            isAir = { it.y > groundY },
            isBurnHazard = { it == anchor.south(2) },
        ))
    }
}
