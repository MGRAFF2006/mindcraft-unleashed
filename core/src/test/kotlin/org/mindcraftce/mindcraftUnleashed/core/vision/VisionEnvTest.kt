package org.mindcraftce.mindcraftUnleashed.core.vision

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VisionEnvTest {

    @Test
    fun overworldNoonIsBrighterThanMidnight() {
        val noon = computeSceneEnv(6000, "overworld", raining = false, underwater = false)
        val midnight = computeSceneEnv(18000, "overworld", raining = false, underwater = false)
        assertTrue(noon.daylight > midnight.daylight)
        assertTrue(midnight.daylight >= 0.07)
        assertTrue(noon.hasSky)
        assertTrue(noon.sunY > 0.9, "expected overhead sun at noon, sunY=${noon.sunY}")
    }

    @Test
    fun netherAndEndUseFixedSkylessPalettes() {
        val nether = computeSceneEnv(6000, "the_nether", raining = false, underwater = false)
        assertFalse(nether.hasSky)
        assertEquals(0.28, nether.daylight, 1e-9)
        assertEquals(0.0, nether.sunX, 0.0)
        assertEquals(0.0, nether.sunY, 0.0)

        val end = computeSceneEnv(18000, "the_end", raining = false, underwater = false)
        assertFalse(end.hasSky)
        assertEquals(0.32, end.daylight, 1e-9)
    }

    @Test
    fun zeroCameraSkylightForcesCavePalette() {
        val cave = computeSceneEnv(6000, "overworld", raining = false, underwater = false, cameraSkyLight = 0)
        assertFalse(cave.hasSky)
        for (c in intArrayOf(cave.fogColor, cave.skyTop, cave.skyHorizon)) {
            assertTrue(
                ((c shr 16) and 0xFF) < 0x20 && ((c shr 8) and 0xFF) < 0x20 && (c and 0xFF) < 0x20,
                "expected near-black cave palette, got ${c.toString(16)}"
            )
        }
    }

    @Test
    fun rainDimsDaylight() {
        val clear = computeSceneEnv(6000, "overworld", raining = false, underwater = false)
        val rain = computeSceneEnv(6000, "overworld", raining = true, underwater = false)
        assertTrue(rain.daylight < clear.daylight)
        assertTrue(rain.raining)
    }

    @Test
    fun nibbleUnpacks4BitValues() {
        // high nibble 15 is a negative signed byte, tests the unsigned mask
        val values = intArrayOf(4, 11, 0, 15, 7, 1)
        val arr = ByteArray(values.size / 2)
        for (i in values.indices step 2) {
            arr[i / 2] = ((values[i + 1] shl 4) or values[i]).toByte()
        }
        for (i in values.indices) {
            assertEquals(values[i], nibble(arr, i), "nibble at index $i")
        }
    }
}
