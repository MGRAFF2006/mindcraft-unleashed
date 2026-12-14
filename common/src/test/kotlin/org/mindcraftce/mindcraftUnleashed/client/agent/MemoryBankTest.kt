package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MemoryBankTest {

    @Test
    fun temporaryLocationIsEvictedOutOfRange() {
        val mb = MemoryBank()
        mb.remember("temp", BlockPos(100, 64, 100), MemoryBank.MemoryGrade.TEMPORARY)
        mb.remember("base", BlockPos(100, 64, 100), MemoryBank.MemoryGrade.PERMANENT)

        mb.evictOutOfRange(BlockPos(110, 64, 110), maxRange = 64.0)
        assertNotNull(mb.recall("temp"))

        val evicted = mb.evictOutOfRange(BlockPos(300, 64, 300), maxRange = 64.0)
        assertEquals(1, evicted)
        assertNull(mb.recall("temp"))
        assertNotNull(mb.recall("base"))
    }

    @Test
    fun legacyJsonLoadsArrays() {
        val legacy = Json.parseToJsonElement(
            """{"locations":{"home":[10,64,20]},"notes":{"k":"a note"}}"""
        ) as JsonObject
        val mb = MemoryBank()
        mb.loadFromJson(legacy)

        assertEquals(BlockPos(10, 64, 20), mb.recall("home"))
        assertEquals("a note", mb.recallNote("k"))
        mb.evictOutOfRange(BlockPos(9000, 64, 9000))
        assertNotNull(mb.recall("home"))
        assertNotNull(mb.recallNote("k"))
    }

    @Test
    fun gradedEntriesSurviveJsonRoundTrip() {
        val mb = MemoryBank()
        mb.remember("chest", BlockPos(1, 2, 3), MemoryBank.MemoryGrade.TEMPORARY, blockType = "chest")
        mb.remember("decision", "go mining", MemoryBank.MemoryGrade.TEMPORARY, anchorPos = BlockPos(5, 6, 7))
        mb.remember("base", BlockPos(8, 9, 10), MemoryBank.MemoryGrade.PERMANENT)

        val reloaded = MemoryBank()
        reloaded.loadFromJson(mb.toJson())

        assertEquals(BlockPos(1, 2, 3), reloaded.recall("chest"))
        assertEquals("go mining", reloaded.recallNote("decision"))
        val evicted = reloaded.evictOutOfRange(BlockPos(9000, 64, 9000))
        assertEquals(2, evicted)
        assertNotNull(reloaded.recall("base"))
    }

    @Test
    fun clearForgetsLocations() {
        val mb = MemoryBank()
        mb.remember("base", BlockPos(8, 9, 10))
        mb.remember("password", "PURPLE-42")
        mb.clear()
        assertTrue(mb.isEmpty)
    }
}
