package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class BucketToolSemanticsTest {

    @Test
    fun placeBlockRejectsBuckets() {
        val water = PlaceBlockTool.nonBlockRefusal("water_bucket", "water_bucket", isBucket = true, isBlockItem = false)
        assertNotNull(water)
        assertTrue(water!!.contains("useItemOnBlock"), water)
        assertTrue(water.contains("obtain(item=\"obsidian\""), water)

        val empty = PlaceBlockTool.nonBlockRefusal("bucket", "bucket", isBucket = true, isBlockItem = false)
        assertNotNull(empty)
        assertTrue(empty!!.contains("empty bucket"), empty)
        assertTrue(empty.contains("useItemOnBlock"), empty)

        val flint = PlaceBlockTool.nonBlockRefusal("flint_and_steel", "flint_and_steel", isBucket = false, isBlockItem = false)
        assertNotNull(flint)
        assertTrue(flint!!.contains("useItemOnBlock"), flint)

        assertNull(PlaceBlockTool.nonBlockRefusal("cobblestone", "cobblestone", isBucket = false, isBlockItem = true))
        assertNull(PlaceBlockTool.nonBlockRefusal("powder_snow_bucket", "powder_snow_bucket", isBucket = false, isBlockItem = true))
    }

    @Test
    fun testUseItemOnBlockRejectsEmptyBucketOnStone() {
        val pos = BlockPos(-89, -45, -90)

        val emptyOnStone = UseItemOnBlockTool.bucketPreCheck(
            itemName = "bucket", pos = pos, posDesc = "deepslate",
            isEmptyBucket = true, isWaterBucket = false,
            posIsAir = false, posIsFluid = false, posIsLava = false, posCanScoop = false,
        )
        assertNotNull(emptyOnStone)
        assertTrue(emptyOnStone!!.contains("water_bucket"), emptyOnStone)

        assertNull(UseItemOnBlockTool.bucketPreCheck(
            itemName = "bucket", pos = pos, posDesc = "lava",
            isEmptyBucket = true, isWaterBucket = false,
            posIsAir = false, posIsFluid = true, posIsLava = true, posCanScoop = true,
        ))

        val waterOnLava = UseItemOnBlockTool.bucketPreCheck(
            itemName = "water_bucket", pos = pos, posDesc = "lava",
            isEmptyBucket = false, isWaterBucket = true,
            posIsAir = false, posIsFluid = true, posIsLava = true, posCanScoop = true,
        )
        assertNotNull(waterOnLava)
        assertTrue(waterOnLava!!.contains("obtain(item=\"obsidian\""), waterOnLava)

        assertNull(UseItemOnBlockTool.bucketPreCheck(
            itemName = "water_bucket", pos = pos, posDesc = "deepslate",
            isEmptyBucket = false, isWaterBucket = true,
            posIsAir = false, posIsFluid = false, posIsLava = false, posCanScoop = false,
        ))
    }

    @Test
    fun useItemOnBlockReportsHeldBucketChanges() {
        val pos = BlockPos(-89, -45, -90)
        val beside = pos.south()

        val pouredNearLava = UseItemOnBlockTool.formatBucketOutcome(
            itemName = "water_bucket", pos = pos, beside = beside, face = Direction.SOUTH,
            isEmptyBucket = false, isWaterBucket = true,
            beforePos = "deepslate", beforeBeside = "air",
            afterPos = "deepslate", afterBeside = "water",
            heldChanged = true, heldAfterName = "bucket", lavaNearby = true,
        )
        assertEquals(ToolStatus.OK, pouredNearLava.status)
        assertTrue(pouredNearLava.text.contains("bucket"), pouredNearLava.text)
        assertTrue(pouredNearLava.text.contains("obtain(item=\"obsidian\""), pouredNearLava.text)
        assertFalse(pouredNearLava.text.contains("cable"), pouredNearLava.text)

        val emptyFailed = UseItemOnBlockTool.formatBucketOutcome(
            itemName = "bucket", pos = pos, beside = pos.above(), face = Direction.UP,
            isEmptyBucket = true, isWaterBucket = false,
            beforePos = "lava[level=4]", beforeBeside = "air",
            afterPos = "lava[level=4]", afterBeside = "air",
            heldChanged = false, heldAfterName = "bucket", lavaNearby = true,
        )
        assertEquals(ToolStatus.FAILED, emptyFailed.status)
        assertTrue(emptyFailed.text.contains("stayed empty"), emptyFailed.text)
        assertFalse(emptyFailed.text.contains("cable"), emptyFailed.text)

        val scooped = UseItemOnBlockTool.formatBucketOutcome(
            itemName = "bucket", pos = pos, beside = pos.above(), face = Direction.UP,
            isEmptyBucket = true, isWaterBucket = false,
            beforePos = "lava[level=0]", beforeBeside = "air",
            afterPos = "air", afterBeside = "air",
            heldChanged = true, heldAfterName = "lava_bucket", lavaNearby = true,
        )
        assertEquals(ToolStatus.OK, scooped.status)
        assertTrue(scooped.text.contains("lava_bucket"), scooped.text)
    }
}
