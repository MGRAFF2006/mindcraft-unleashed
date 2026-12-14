package org.mindcraftce.mindcraftUnleashed.client.world

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ShellSearchTest {
    private fun naive(radius: Int): List<Triple<Int, Int, Int>> = buildList {
        for (r in 1..radius) for (x in -r..r) for (y in -r..r) for (z in -r..r) {
            if (abs(x) != r && abs(y) != r && abs(z) != r) continue
            add(Triple(x, y, z))
        }
    }

    @Test
    fun visitsSameOffsetsInSameOrder() {
        for (radius in 1..7) assertEquals(naive(radius), searchShells(radius, Int.MAX_VALUE) { _, _, _ -> true })
    }

    @Test
    fun stopsAtMaxCount() {
        val hits = searchShells(10, 2) { x, y, z -> y == 0 && z == 0 && abs(x) >= 3 }
        assertEquals(listOf(Triple(-3, 0, 0), Triple(3, 0, 0)), hits)
    }
}
