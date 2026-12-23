package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

class BucketToolSemanticsTest {

    private fun advice(name: String, target: String?, missingItem: Boolean = false, blocker: String? = null) =
        PlaceBlockTool.fluidAdvice(Identifier.parse(name), target?.let(Identifier::parse), missingItem,
            { id -> mapOf("minecraft:water_bucket" to 1, "minecraft:obsidian" to 3)[id.toString()] ?: 0 },
            { blocker })

    @Test
    fun rawFluidNamesAndFilledBucketsGetTheSamePlacementAdvice() {
        for (name in listOf("water", "minecraft:water", "water_bucket", "minecraft:water_bucket")) {
            val result = requireNotNull(advice(name, "stone"))
            assertEquals(ToolStatus.FAILED, result.status)
            assertTrue("You have water_bucket" in result.text)
            assertTrue("avoid flooding" in result.text)
            assertTrue("avoid flooding" in requireNotNull(advice(name, null)).text)
            assertTrue("useItemOnBlock(item=\"water_bucket\"" in result.text)
        }
        val missing = requireNotNull(advice("lava", null))
        assertFalse("You have" in missing.text)
        assertTrue("lava_bucket" in missing.text)
        for (name in listOf("other:water", "other:lava_bucket", "bucket", "powder_snow_bucket", "ice")) {
            assertNull(advice(name, "lava"))
        }
    }

    @Test
    fun fluidMistakesAtLavaPreserveRecoveryBeforeSuggestingAnotherTrip() {
        val unsafe = requireNotNull(ObtainTool.lavaTripBlocker(6, 20f, -54, canEat = false, full = false))
        val blocked = requireNotNull(advice("water", "lava", blocker = unsafe))
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertEquals(unsafe, blocked.blocker)
        assertTrue("You have water_bucket" in blocked.text)
        assertFalse("obtain(" in blocked.text)
        assertFalse("useItemOnBlock(" in blocked.text)
        val retry = requireNotNull(advice("water_bucket", "obsidian"))
        assertTrue("obtain(item=\"obsidian\",count=4)" in retry.text)
        val ambiguous = requireNotNull(advice("lava", "lava", missingItem = true, blocker = unsafe))
        assertEquals(unsafe, ambiguous.blocker)
        assertTrue("item field" in ambiguous.text)
        assertFalse("lava_bucket" in ambiguous.text)
    }

    @Test
    fun placingInventoryObsidianInLavaWouldSpendTheReserve() {
        val result = requireNotNull(advice("obsidian", "lava"))
        assertFalse(result.succeeded)
        assertTrue("cannot be dug out" in result.text)
        assertTrue("count=4" in result.text)
        assertNull(advice("obsidian", "air"))
        assertNull(advice("obsidian", null))
        assertNull(advice("cobblestone", "lava"))
    }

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
