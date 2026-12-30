package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.RetreatSteering.Cell

class RetreatSteeringTest {
    private fun flat(pos: BlockPos) = if (pos.y < 64) Cell.SUPPORT else Cell.OPEN

    private fun choose(
        z: Double = 0.5,
        away: Pair<Double, Double> = 2.0 to 0.0,
        mobs: List<Pair<Double, Double>> = listOf(-2.0 to 0.0),
        cell: (BlockPos) -> Cell = ::flat,
    ) = RetreatSteering.choose(0.5, 64, z, 0.3, away, mobs, cell)

    @Test fun straightOnOpenGroundButTurnsBeforeTheDitchBeyondTheFirstBlock() {
        assertEquals(1.0 to 0.0, choose())
        val turn = requireNotNull(choose { pos ->
            if (pos.x == 3 && pos.z == 0 && pos.y == 63) Cell.OPEN else flat(pos)
        })
        assertTrue(turn.first > 0 && turn.second != 0.0)
    }

    @Test fun levelDetourBeatsAOneBlockDescentEvenWithClearLanding() {
        val turn = requireNotNull(choose { pos ->
            if (pos.x >= 2 && pos.y == 63) Cell.OPEN else flat(pos)
        })
        assertTrue(turn.first >= 0 && turn.first < 0.3)
    }

    @Test fun shoulderClearanceIncludesTheOtherSideOfANegativeBlockBoundary() {
        val turn = requireNotNull(choose(z = 0.15) { pos ->
            if (pos.x == 2 && pos.z == -1 && pos.y == 65) Cell.SUPPORT else flat(pos)
        })
        assertTrue(turn.first > 0 && turn.second > 0)
    }

    @Test fun wallOrUnsafeFootingCannotBeTheOnlyWayOut() {
        val obstacles = mapOf(
            "wall" to mapOf(64 to Cell.SUPPORT),
            "ceiling" to mapOf(65 to Cell.SUPPORT),
            "liquid" to mapOf(63 to Cell.BLOCKED),
            "fire" to mapOf(64 to Cell.BLOCKED),
            "cliff" to mapOf(63 to Cell.OPEN, 62 to Cell.OPEN),
            "unsafe landing" to mapOf(63 to Cell.OPEN, 62 to Cell.BLOCKED),
        )
        for ((name, column) in obstacles) {
            val result = choose { pos ->
                when {
                    pos.z != 0 -> Cell.BLOCKED
                    pos.x < 1 -> flat(pos)
                    else -> column[pos.y] ?: flat(pos)
                }
            }
            assertNull(result, name)
        }
    }

    @Test fun canStillLeaveAnEdgeAlreadyUnderOneShoulder() {
        val turn = requireNotNull(choose(z = 0.15) { pos ->
            if (pos.z < 0) Cell.OPEN else flat(pos)
        })
        assertTrue(turn.first > 0 && turn.second > 0)
    }

    @Test fun aOneBlockTrenchWithAWallOnTheFarSideIsNotADryLanding() {
        val result = choose { pos ->
            when {
                pos.z != 0 -> Cell.BLOCKED
                pos.x == 1 && pos.y == 63 -> Cell.OPEN
                else -> flat(pos)
            }
        }
        assertNull(result)
    }

    @Test fun escapeCanTakeADryStepDownOrAShortFlatCorridor() {
        val down = choose { pos ->
            when {
                pos.z != 0 -> Cell.BLOCKED
                pos.x > 0 && pos.y == 63 -> Cell.OPEN
                else -> flat(pos)
            }
        }
        assertEquals(1.0 to 0.0, down)
        val short = choose { pos ->
            if (pos.z != 0 || pos.x >= 3) Cell.BLOCKED else flat(pos)
        }
        assertEquals(1.0 to 0.0, short)
    }

    @Test fun detourAvoidsAZombieBesideTheFuseEscape() {
        val turn = requireNotNull(choose(mobs = listOf(-2.0 to 0.0, 0.0 to 2.0)) { pos ->
            if (pos.x == 2 && pos.z == 0) Cell.BLOCKED else flat(pos)
        })
        assertTrue(turn.first >= 0 && turn.second < 0)
    }

    @Test fun opposingMobsLeaveASidewaysEscapeEvenWhenTheirForcesCancel() {
        val mobs = listOf(-2.0 to 0.0, 2.0 to 0.0)
        val turn = requireNotNull(choose(away = requireNotNull(Threats.fleeVector(mobs)), mobs = mobs))
        assertEquals(0.0, turn.first, 1e-6)
    }
}
