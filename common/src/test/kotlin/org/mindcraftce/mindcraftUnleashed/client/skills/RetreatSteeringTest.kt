package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.skills.RetreatSteering.Cell
import org.mindcraftce.mindcraftUnleashed.client.skills.RetreatSteering.Threat
import kotlin.math.abs

class RetreatSteeringTest {
    private fun flat(pos: BlockPos) = if (pos.y < 64) Cell.SUPPORT else Cell.OPEN

    private fun choose(
        z: Double = 0.5,
        mobs: List<Threat> = listOf(Threat(-2.0, 0.0)),
        nearby: List<Threat> = emptyList(),
        cell: (BlockPos) -> Cell = ::flat,
    ) = RetreatSteering.choose(0.5, 64.0, z, 0.3, mobs, nearby, cell = cell)?.direction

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

    @Test fun canPeelAwayFromExactWallContactOnEitherAxis() {
        val half = 0.3f.toDouble()
        for (alongX in listOf(true, false)) for (wall in listOf(-3, 1)) {
            val edge = wall - half
            val threat = if (alongX) Threat(2.0, 0.0) else Threat(0.0, 2.0)
            val exit = requireNotNull(RetreatSteering.choose(
                if (alongX) edge else 0.5, 64.0, if (alongX) 0.5 else edge, half, listOf(threat)
            ) { pos ->
                val axis = if (alongX) pos.x else pos.z
                if (axis == wall && pos.y in 64..65) Cell.SUPPORT else flat(pos)
            })
            assertEquals(-1.0, if (alongX) exit.direction.first else exit.direction.second, 1e-6)
        }
    }

    @Test fun shoulderClearanceIncludesTheOtherSideOfANegativeBlockBoundary() {
        val turn = requireNotNull(choose(z = 0.15) { pos ->
            if (pos.x == 2 && pos.z == -1 && pos.y == 65) Cell.SUPPORT else flat(pos)
        })
        assertTrue(turn.first > 0 && turn.second > 0)
    }

    @Test fun wallOrUnsafeFootingCannotBeTheOnlyWayOut() {
        val obstacles = mapOf(
            "two-high wall" to mapOf(64 to Cell.SUPPORT, 65 to Cell.SUPPORT),
            "low ceiling over step" to mapOf(64 to Cell.SUPPORT, 66 to Cell.SUPPORT),
            "hazard at jump apex" to mapOf(64 to Cell.SUPPORT, 67 to Cell.BLOCKED),
            "burning step" to mapOf(64 to Cell.SUPPORT, 65 to Cell.BLOCKED),
            "ceiling" to mapOf(65 to Cell.SUPPORT),
            "liquid" to mapOf(63 to Cell.BLOCKED),
            "fire" to mapOf(64 to Cell.BLOCKED),
            "magma" to mapOf(63 to Cell.HAZARDOUS_SUPPORT),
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

    @Test fun escapesFromTheMiddleOfAnExistingHazardDuringAFuse() {
        val fuse = listOf(Threat(-2.0, 0.0, fusing = true))
        for ((height, hazard) in listOf(63 to Cell.HAZARDOUS_SUPPORT, 64 to Cell.BLOCKED)) {
            val escape = choose(mobs = fuse) { pos ->
                if (pos == BlockPos(0, height, 0)) hazard else flat(pos)
            }
            assertEquals(1.0 to 0.0, escape)
        }
        val diagonal = requireNotNull(choose(mobs = listOf(Threat(2.0, 2.0, fusing = true))) { pos ->
            if (pos == BlockPos(0, 63, 0)) Cell.HAZARDOUS_SUPPORT else flat(pos)
        })
        assertTrue(diagonal.first < -0.6 && diagonal.second < -0.6)
    }

    @Test fun jumpingOffMagmaStillNeedsRoomAboveTheTakeoffBlock() {
        fun escape(lowRoof: Boolean) = RetreatSteering.choose(
            0.5, 64.0, 0.5, 0.3, listOf(Threat(-2.0, 0.0, fusing = true))
        ) { pos ->
            when {
                pos.z != 0 -> Cell.BLOCKED
                pos == BlockPos(0, 63, 0) -> Cell.HAZARDOUS_SUPPORT
                lowRoof && pos == BlockPos(0, 66, 0) -> Cell.SUPPORT
                pos.x > 0 && pos.y == 64 -> Cell.SUPPORT
                else -> flat(pos)
            }
        }
        assertTrue(requireNotNull(escape(false)).jump)
        assertNull(escape(true))
    }

    @Test fun leavingAHazardCannotCrossAnotherHazardOrAnOverlappedCliff() {
        val fuse = listOf(Threat(-2.0, 0.0, fusing = true))
        assertNull(choose(mobs = fuse) { pos ->
            when {
                pos.z != 0 -> Cell.BLOCKED
                pos.x in 0..1 && pos.y == 63 -> Cell.HAZARDOUS_SUPPORT
                else -> flat(pos)
            }
        })
        // A shoulder over the edge is not permission to run through the hole.
        assertNull(RetreatSteering.choose(0.85, 64.0, 0.5, 0.3, fuse) { pos ->
            when {
                pos.z != 0 -> Cell.BLOCKED
                pos.x == 1 -> Cell.OPEN
                else -> flat(pos)
            }
        })
    }

    @Test fun centreOverACliffNeedsRealFootingEvenWhenStillGrounded() {
        for (alongX in listOf(true, false)) for (sign in listOf(-1, 1)) {
            for (overhang in listOf(0.0, 0.1, 0.29)) {
                val centre = if (sign > 0) 1.0 + overhang else -overhang
                fun escape(direction: Int) = RetreatSteering.choose(
                    if (alongX) centre else 0.5, 64.0, if (alongX) 0.5 else centre, 0.3,
                    listOf(if (alongX) Threat(-2.0 * direction, 0.0, true) else Threat(0.0, -2.0 * direction, true)),
                ) { pos ->
                    when {
                        (if (alongX) pos.z else pos.x) != 0 -> Cell.BLOCKED
                        (if (alongX) pos.x else pos.z) == sign -> Cell.OPEN
                        else -> flat(pos)
                    }
                }
                assertNull(escape(sign), "Cannot sprint across the hole from $centre")
                val back = requireNotNull(escape(-sign)).direction
                assertEquals(-sign.toDouble(), if (alongX) back.first else back.second, 1e-6)
            }
        }
    }

    @Test fun airborneEscapeNeedsSupportAtTheNextSample() {
        for (floor in listOf(Cell.OPEN, Cell.BLOCKED)) {
            fun escape(x: Double) = RetreatSteering.choose(
                x, 64.0, 0.5, 0.3, listOf(Threat(-2.0, 0.0, true)), onGround = false,
            ) { pos ->
                when {
                    pos.z != 0 -> Cell.BLOCKED
                    pos.x == 0 && pos.y < 64 -> floor
                    else -> flat(pos)
                }
            }
            assertNull(escape(0.31))
            // Still steer onto the bank when the next footprint reaches it.
            assertEquals(1.0 to 0.0, requireNotNull(escape(0.5)).direction)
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
        val turn = requireNotNull(choose(mobs = listOf(Threat(-2.0, 0.0, fusing = true), Threat(0.0, 2.0))) { pos ->
            if (pos.x == 2 && pos.z == 0) Cell.BLOCKED else flat(pos)
        })
        assertTrue(turn.first >= 0 && turn.second < 0)
    }

    @Test fun opposingMobsLeaveASidewaysEscapeEvenWhenTheirForcesCancel() {
        val mobs = listOf(Threat(-2.0, 0.0), Threat(2.0, 0.0))
        val turn = requireNotNull(choose(mobs = mobs))
        assertEquals(0.0, turn.first, 1e-6)
    }

    @Test fun fractionalFloorsSupportAnEscapeAndAnOrdinaryStepOntoFullBlocks() {
        for ((feet, surface) in listOf(63.9375 to Cell.PATH, 63.5 to Cell.BOTTOM_SLAB)) {
            val course = requireNotNull(RetreatSteering.choose(0.5, feet, 0.5, 0.3, listOf(Threat(-2.0, 0.0))) { pos ->
                if (pos.x <= 2 && pos.y == 63) surface else flat(pos)
            })
            assertEquals(1.0 to 0.0, course.direction)
            assertFalse(course.jump)
        }
    }

    @Test fun aSlabDoesNotMakeTheNextFullBlockAndAHalfClimbable() {
        val course = RetreatSteering.choose(0.5, 63.5, 0.5, 0.3, listOf(Threat(-2.0, 0.0))) { pos ->
            when {
                pos.z != 0 -> Cell.BLOCKED
                pos.x == 0 && pos.y == 63 -> Cell.BOTTOM_SLAB
                pos.x > 0 && pos.y == 64 -> Cell.SUPPORT
                else -> flat(pos)
            }
        }
        assertNull(course)
    }

    @Test fun jumpOutOfADryDitchOnlyWithRoomAtTakeoffAndADryLanding() {
        fun escape(ceiling: Boolean = false, pit: Boolean = false, ledge: Int = 1) =
            RetreatSteering.choose(0.5, 64.0, 0.5, 0.3, listOf(Threat(-2.0, 0.0))) { pos ->
                when {
                    pos.z != 0 -> Cell.BLOCKED
                    ceiling && pos.x == 0 && pos.y == 66 -> Cell.SUPPORT
                    pit && pos.x == 2 -> Cell.OPEN
                    pos.x >= ledge && pos.y == 64 -> Cell.SUPPORT
                    else -> flat(pos)
                }
            }

        val course = requireNotNull(escape())
        assertEquals(1.0 to 0.0, course.direction)
        assertTrue(course.jump)
        assertFalse(requireNotNull(escape(ledge = 3)).jump)
        assertNull(escape(ceiling = true))
        assertNull(escape(pit = true))
    }

    @Test fun sprintContinuesDuringTheJumpWithoutRequestingAnother() {
        for (feet in listOf(64.75, 65.2)) {
            val course = requireNotNull(RetreatSteering.choose(
                0.65, feet, 0.5, 0.3, listOf(Threat(-2.0, 0.0)), onGround = false,
            ) { pos ->
                when {
                    pos.z != 0 -> Cell.BLOCKED
                    pos.x > 0 && pos.y == 64 -> Cell.SUPPORT
                    else -> flat(pos)
                }
            })
            assertEquals(1.0 to 0.0, course.direction)
            assertFalse(course.jump)
        }
    }

    private fun stairs(
        rise: Int, second: Int = 3, diagonal: Boolean = false, extraFuse: Boolean = false,
        obstacle: (BlockPos) -> Boolean = { false },
    ): RetreatSteering.Course? {
        val behind = Threat(-3.0, if (diagonal) -3.0 else 0.0, fusing = true)
        val ahead = if (extraFuse) listOf(Threat(4.0, 0.0, fusing = true)) else emptyList()
        return RetreatSteering.choose(0.5, 64.0, 0.5, 0.3, listOf(behind), ahead) { pos ->
            val step = if (diagonal) minOf(pos.x, pos.z) else pos.x
            val height = 64 + (if (step >= 1) rise else 0) + (if (step >= second) rise else 0)
            when {
                if (diagonal) abs(pos.x - pos.z) > 1 else pos.z != 0 -> Cell.BLOCKED
                obstacle(pos) -> Cell.BLOCKED
                pos.y < height -> Cell.SUPPORT
                else -> Cell.OPEN
            }
        }
    }

    private fun corridor(
        rise: Int, alongX: Boolean, sign: Int, offset: Double, secondFuse: Boolean = false,
        hazard: Boolean = false,
    ): RetreatSteering.Course? {
        val threat = if (alongX) Threat(-2.0 * sign, offset, true) else Threat(offset, -2.0 * sign, true)
        val ahead = if (alongX) Threat(2.0 * sign, 0.0, true) else Threat(0.0, 2.0 * sign, true)
        return RetreatSteering.choose(
            if (alongX) 0.5 else 0.35, 64.0, if (alongX) 0.35 else 0.5, 0.3,
            listOf(threat), if (secondFuse) listOf(ahead) else emptyList(),
        ) { pos ->
            val length = sign * (if (alongX) pos.x else pos.z)
            val width = if (alongX) pos.z else pos.x
            val top = 64 + (if (length >= 1) rise else 0) + (if (length >= 3) rise else 0)
            when {
                width != 0 || (hazard && length == 1) -> Cell.BLOCKED
                pos.y < top -> Cell.SUPPORT
                else -> Cell.OPEN
            }
        }
    }

    @Test fun offCentreFuseDoesNotHideTheOnlyStraightEscape() {
        for (alongX in listOf(true, false)) for (sign in listOf(1, -1)) {
            for (rise in listOf(0, 1, -1)) for (offset in listOf(0.3, -0.3, 0.15)) {
                val escape = requireNotNull(corridor(rise, alongX, sign, offset)) {
                    "No escape alongX=$alongX sign=$sign rise=$rise offset=$offset"
                }
                val (dx, dz) = escape.direction
                assertEquals(sign.toDouble(), if (alongX) dx else dz, 1e-6)
                assertEquals(0.0, if (alongX) dz else dx, 1e-6)
                assertEquals(rise > 0, escape.jump)
            }
        }
    }

    @Test fun straightEscapeStillRequiresSafeGroundAndFuseClearance() {
        for (rise in listOf(0, 1, -1)) {
            assertNull(corridor(rise, true, 1, 0.3, secondFuse = true))
            assertNull(corridor(rise, true, 1, 0.3, hazard = true))
        }
    }

    @Test fun escapesAlongTwoDryStepsWithoutJumpingOnTheDescent() {
        for (rise in listOf(-1, 1)) {
            val escape = requireNotNull(stairs(rise))
            assertEquals(1.0, escape.direction.first, 1e-6)
            assertEquals(rise > 0, escape.jump)
        }
    }

    @Test fun diagonalHillsideWithARealIntermediateLandingRemainsUsable() {
        for (rise in listOf(-1, 1)) {
            val escape = requireNotNull(stairs(rise, second = 2, diagonal = true))
            assertTrue(escape.direction.first > 0.6 && escape.direction.second > 0.6)
            assertEquals(rise > 0, escape.jump)
        }
    }

    @Test fun prefersALevelDetourToConsecutiveDrops() {
        val turn = requireNotNull(choose { pos ->
            val top = when {
                pos.x >= 3 -> 62
                pos.x >= 1 -> 63
                else -> 64
            }
            if (pos.y < top) Cell.SUPPORT else Cell.OPEN
        })
        assertEquals(0.0, turn.first, 1e-6)
    }

    @Test fun stairsMustNotPermitCliffsHazardsLowCeilingsOrASecondFuse() {
        for (rise in listOf(-1, 1)) {
            assertNull(stairs(rise, second = 1))
            assertNull(stairs(rise, extraFuse = true))
            assertNull(stairs(rise) { it.x == 3 && it.y == 64 + 2 * rise })
        }
        assertNull(stairs(1) { it.x == 3 && it.y == 68 })
        assertNull(stairs(-1) { it.x == 2 && it.y == 63 })
    }

    @Test fun surroundedOnFlatGroundRunsThroughAGapBetweenMobs() {
        val ring = listOf(Threat(-2.0, 0.0), Threat(2.0, 0.0), Threat(0.0, -2.0), Threat(0.0, 2.0))
        val turn = requireNotNull(choose(mobs = ring))
        assertTrue(abs(turn.first) > 0.6 && abs(turn.second) > 0.6)
        assertNull(choose(mobs = ring) { pos -> if (pos.x == 0 && pos.z == 0) flat(pos) else Cell.BLOCKED })
    }

    @Test fun evenTheFallbackCannotRunTowardANewFuse() {
        val pack = listOf(Threat(-1.0, 0.0), Threat(0.0, -2.0), Threat(0.0, 2.0))
        val fuse = listOf(Threat(4.0, 0.0, fusing = true))
        val turn = requireNotNull(choose(mobs = pack, nearby = fuse))
        assertTrue(turn.first <= 0.0)
        assertNull(choose(mobs = pack, nearby = fuse) { pos ->
            if (pos.z != 0 || pos.x < 0) Cell.BLOCKED else flat(pos)
        })
    }

    @Test fun aSecondFuseRulesOutTheOnlyCorridorEvenOutsideMeleeRange() {
        val primary = listOf(Threat(-2.0, 0.0, fusing = true))
        val other = listOf(Threat(7.0, 0.0, fusing = true))
        assertNull(choose(mobs = primary, nearby = other) { pos ->
            if (pos.z != 0) Cell.BLOCKED else flat(pos)
        })
    }

    @Test fun calmNeutralsAndHarmlessSlimesDoNotDivertAnEscape() {
        fun nearby(type: String, angry: Boolean = false, tiny: Boolean = false) =
            RetreatSteering.threat(2.0, 0.0, Threats.Seen(type, 2.0, aggressive = angry), tiny)

        for (type in listOf("enderman", "piglin", "zombified_piglin", "spider")) {
            assertNull(nearby(type), type)
            val attacker = requireNotNull(nearby(type, angry = true))
            assertEquals(0.0, requireNotNull(choose(nearby = listOf(attacker))).first, 1e-6)
        }
        assertNull(nearby("slime", tiny = true))
        assertEquals(Threat(2.0, 0.0), nearby("magma_cube", tiny = true))
    }
}
