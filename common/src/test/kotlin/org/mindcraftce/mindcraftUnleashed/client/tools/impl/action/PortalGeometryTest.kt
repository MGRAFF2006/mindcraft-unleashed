package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PortalGeometryTest {

    private val anchor = BlockPos(10, 70, -5)

    @Test
    fun frameCorners() {
        assertEquals(10, PortalGeometry.FRAME.size)
        assertEquals(4, PortalGeometry.CORNERS.size)
        assertEquals(6, PortalGeometry.INTERIOR.size)
        val all = PortalGeometry.FRAME + PortalGeometry.CORNERS + PortalGeometry.INTERIOR
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    fun buildOrderPlaces10ObsidianFrameBlocks() {
        val order = PortalGeometry.buildOrder(anchor)
        assertEquals(14, order.size)
        assertEquals(10, order.count { it.second })
        assertEquals(4, order.count { !it.second })
        assertEquals(
            (PortalGeometry.FRAME + PortalGeometry.CORNERS).map { anchor.offset(it) }.toSet(),
            order.map { it.first }.toSet()
        )
    }

    @Test
    fun everyBlockInBuildOrderTouchesGround() {
        val groundY = anchor.y - 2
        val placed = mutableSetOf<BlockPos>()
        for ((pos, _) in PortalGeometry.buildOrder(anchor)) {
            val supported = Direction.entries.any { dir ->
                val n = pos.relative(dir)
                n.y <= groundY || n in placed
            }
            assertTrue(supported, "no support for $pos at its turn in the build order")
            placed.add(pos)
        }
    }

    @Test
    fun lightTargetsSitDirectlyUnderInteriorCells() {
        val interior = PortalGeometry.interiorPositions(anchor).toSet()
        for (floor in PortalGeometry.lightTargets(anchor)) {
            assertTrue(floor.above() in interior, "fire from $floor would land outside the portal")
        }
    }

    @Test
    fun testValidatesFlatGround() {
        val groundY = anchor.y - 2
        fun solidBelow(p: BlockPos) = p.y <= groundY
        assertTrue(PortalGeometry.isSiteValid(anchor, ::solidBelow) { !solidBelow(it) })

        val hole = anchor.offset(0, -2, 0)
        assertTrue(!PortalGeometry.isSiteValid(
            anchor,
            { it.y <= groundY && it != hole },
            { it.y > groundY || it == hole }
        ))

        val trunk = anchor.offset(1, 1, 0)
        assertTrue(!PortalGeometry.isSiteValid(
            anchor,
            { it.y <= groundY || it == trunk },
            { it.y > groundY && it != trunk }
        ))
    }
}
