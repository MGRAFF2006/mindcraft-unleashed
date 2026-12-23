package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.client.agent.MemoryBank

class ShelterLightTest {
    private val feet = BlockPos(-89, 59, -64)

    @Test
    fun automaticLightSatisfiesBothTheShelterRequestAndItsCoordinateFreeRetry() {
        for (block in listOf("torch", "wall_torch")) {
            for (target in listOf(feet, null)) {
                val result = requireNotNull(PlaceBlockTool.shelterLight(feet, feet, target, Identifier.parse(block)))
                assertTrue(result.succeeded)
                assertTrue("already" in result.text && "No block changed" in result.text)
            }
        }
    }

    @Test
    fun savedShelterOnlyMatchesInItsOwnDimension() {
        val memory = MemoryBank()
        ShelterTool.rememberShelter(memory, feet, "the_nether")
        val restored = MemoryBank().apply { loadFromJson(memory.toJson()) }
        fun checkLight(dimension: String) = PlaceBlockTool.shelterLight(
            feet, restored.recallInDimension("shelter", dimension), null, Identifier.parse("torch")
        )
        assertTrue(requireNotNull(checkLight("the_nether")).succeeded)
        assertNull(checkLight("overworld"))
    }

    @Test
    fun unrelatedPlacementAndMissingOrDifferentLightsStillUseNormalChecks() {
        val torch = Identifier.parse("torch")
        assertNull(PlaceBlockTool.shelterLight(feet, null, null, torch))
        assertNull(PlaceBlockTool.shelterLight(feet, feet.above(), null, torch))
        assertNull(PlaceBlockTool.shelterLight(feet, feet, feet.east(), torch))
        for (block in listOf("air", "soul_torch", "redstone_torch", "mod:torch")) {
            assertNull(PlaceBlockTool.shelterLight(feet, feet, feet, Identifier.parse(block)))
        }
    }
}
