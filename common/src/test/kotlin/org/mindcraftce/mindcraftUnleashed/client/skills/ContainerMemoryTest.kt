package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.serialization.json.buildJsonObject
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContainerMemoryTest {

    private val iron = Identifier.fromNamespaceAndPath("minecraft", "iron_ingot")
    private val coal = Identifier.fromNamespaceAndPath("minecraft", "coal")
    private val origin = BlockPos(0, 64, 0)

    private fun memory() = ContainerMemory()

    @Test
    fun recordsAndFindsSourceForItem() {
        val m = memory()
        m.record(BlockPos(5, 64, 0), mapOf(iron to 12, coal to 3))
        val sources = m.sourcesFor(iron, origin)
        assertEquals(1, sources.size)
        assertEquals(12, sources[0].counts[iron])
    }

    @Test
    fun sourcesAreNearest() {
        val m = memory()
        m.record(BlockPos(40, 64, 0), mapOf(iron to 1))
        m.record(BlockPos(5, 64, 0), mapOf(iron to 1))
        m.record(BlockPos(500, 64, 0), mapOf(iron to 99))
        val sources = m.sourcesFor(iron, origin, maxDist = 64)
        assertEquals(listOf(BlockPos(5, 64, 0), BlockPos(40, 64, 0)), sources.map { it.pos })
    }

    @Test
    fun containersWithoutItemAreNotSources() {
        val m = memory()
        m.record(BlockPos(5, 64, 0), mapOf(coal to 10))
        assertTrue(m.sourcesFor(iron, origin).isEmpty())
    }

    @Test
    fun reRecordingReplacesOldContents() {
        val m = memory()
        val pos = BlockPos(5, 64, 0)
        m.record(pos, mapOf(iron to 12))
        m.record(pos, mapOf(coal to 4))
        assertTrue(m.sourcesFor(iron, origin).isEmpty())
        assertEquals(4, m.sourcesFor(coal, origin)[0].counts[coal])
    }

    @Test
    fun forgetRemovesContainerEntirely() {
        val m = memory()
        val pos = BlockPos(5, 64, 0)
        m.record(pos, mapOf(iron to 3))
        m.forget(pos)
        assertTrue(m.sourcesFor(iron, origin).isEmpty())
        assertTrue(m.snapshot().isEmpty())
    }

    @Test
    fun zeroAndNegativeCountsAreNeverStored() {
        val m = memory()
        m.record(BlockPos(5, 64, 0), mapOf(iron to 0, coal to -2))
        assertTrue(m.sourcesFor(iron, origin).isEmpty())
        assertTrue(m.sourcesFor(coal, origin).isEmpty())
    }

    @Test
    fun jsonRoundTripPreservesPositions() {
        val m = memory()
        m.record(BlockPos(5, 64, 0), mapOf(iron to 12, coal to 3), nowMs = 1111L)
        m.record(BlockPos(-7, 30, 40), mapOf(coal to 9), nowMs = 2222L)

        val restored = memory()
        restored.loadFromJson(m.toJson())

        val ironSources = restored.sourcesFor(iron, origin)
        assertEquals(1, ironSources.size)
        assertEquals(BlockPos(5, 64, 0), ironSources[0].pos)
        assertEquals(12, ironSources[0].counts[iron])
        assertEquals(1111L, ironSources[0].recordedMs)
        assertEquals(2, restored.snapshot().size)
    }

    @Test
    fun loadReplacesExistingEntries() {
        val m = memory()
        m.record(BlockPos(1, 1, 1), mapOf(iron to 5))

        val donor = memory()
        donor.record(BlockPos(9, 9, 9), mapOf(coal to 2))
        m.loadFromJson(donor.toJson())

        assertTrue(m.sourcesFor(iron, origin).isEmpty())
        assertEquals(1, m.snapshot().size)

        m.loadFromJson(
            buildJsonObject {
                put("not-a-position", buildJsonObject { })
            }
        )
        assertTrue(m.snapshot().isEmpty())
    }
}
