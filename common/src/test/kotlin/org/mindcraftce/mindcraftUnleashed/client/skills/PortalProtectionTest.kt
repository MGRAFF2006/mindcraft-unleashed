package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PortalProtectionTest {

    private fun frameBlocks(anchor: BlockPos, axis: Direction.Axis, width: Int = 2, height: Int = 3): Set<BlockPos> {
        val right = if (axis == Direction.Axis.X) Direction.EAST else Direction.SOUTH
        val out = HashSet<BlockPos>()
        for (u in 0 until width) {
            out += anchor.relative(right, u).below()
            out += anchor.relative(right, u).above(height)
        }
        for (y in 0 until height) {
            out += anchor.relative(right, -1).above(y)
            out += anchor.relative(right, width).above(y)
        }
        return out
    }

    @Test
    fun detectsIntactPortalFramesAlongBothX() {
        val anchor = BlockPos(20, 64, -10)
        for (axis in listOf(Direction.Axis.X, Direction.Axis.Z)) {
            val frame = frameBlocks(anchor, axis)
            for (b in frame) {
                assertTrue(PortalProtection.isIntactPortalFrame(b, { it in frame }, { it !in frame }), "missed $b on $axis")
            }
            val found = PortalProtection.findUnlitPortal(frame, { it in frame }, { it !in frame })
            assertNotNull(found, "findUnlitPortal missed $axis frame")
            assertEquals(anchor, found!!.anchor)
            assertEquals(axis, found.axis)
            assertEquals(2, found.floor.size)
        }

        val large = frameBlocks(anchor, Direction.Axis.X, width = 4, height = 5)
        assertTrue(PortalProtection.isIntactPortalFrame(large.first(), { it in large }, { it !in large }))
    }

    @Test
    fun ruinedOrCryingObsidianPortal() {
        val anchor = BlockPos(0, 64, 0)
        val ruined = frameBlocks(anchor, Direction.Axis.X) - anchor.above(3)
        assertFalse(PortalProtection.isIntactPortalFrame(ruined.first(), { it in ruined }, { it !in ruined }))
        assertNull(PortalProtection.findUnlitPortal(ruined, { it in ruined }, { it !in ruined }))
    }

    @Test
    fun classifiesObsidianSafetyTiersAcrossDimensions() {
        val p = BlockPos(0, 10, 0)
        assertEquals(
            ObsidianTier.DRY_SOLID,
            PortalProtection.classify(p, isSolid = { it == p.below() }, isLava = { false }, waterBacked = false, dropBelow = 0, landingSafe = true, isNether = false),
        )
        assertEquals(
            ObsidianTier.SHALLOW_DROP,
            PortalProtection.classify(p, isSolid = { false }, isLava = { false }, waterBacked = false, dropBelow = 2, landingSafe = true, isNether = false),
        )
        assertEquals(
            ObsidianTier.LAVA_CRUST_WET,
            PortalProtection.classify(p, isSolid = { false }, isLava = { it == p.below() }, waterBacked = true, dropBelow = 1, landingSafe = false, isNether = false),
        )
        assertEquals(
            ObsidianTier.LAVA_CRUST_DRY,
            PortalProtection.classify(p, isSolid = { false }, isLava = { it == p.below() }, waterBacked = false, dropBelow = 1, landingSafe = false, isNether = false),
        )
        assertEquals(
            ObsidianTier.UNSAFE,
            PortalProtection.classify(p, isSolid = { false }, isLava = { it == p.below() }, waterBacked = false, dropBelow = 1, landingSafe = false, isNether = true),
        )
        assertEquals(
            ObsidianTier.UNSAFE,
            PortalProtection.classify(p, isSolid = { false }, isLava = { false }, waterBacked = false, dropBelow = 5, landingSafe = false, isNether = false),
        )
        assertEquals(
            ObsidianTier.UNSAFE,
            PortalProtection.classify(p, isSolid = { it == p.below() }, isLava = { it == p.east() }, waterBacked = true, dropBelow = 0, landingSafe = true, isNether = false),
        )
    }
}
