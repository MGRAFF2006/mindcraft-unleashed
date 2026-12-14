package org.mindcraftce.mindcraftUnleashed.client.agent

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IdleLookTest {
    @Test
    fun stareStraightAtBotCounts() {
        val eye = Vec3(0.0, 1.6, 0.0)
        val bot = Vec3(0.0, 1.6, 10.0)
        assertTrue(isStaringAt(Vec3(0.0, 0.0, 1.0), eye, bot, 10.0))
        assertTrue(isStaringAt(Vec3(0.05, 0.0, 1.0), eye, bot, 10.0))
        assertFalse(isStaringAt(Vec3(0.5, 0.0, 1.0), eye, bot, 10.0))
        assertFalse(isStaringAt(Vec3(0.0, 0.0, -1.0), eye, bot, 10.0))
    }

    @Test
    fun closeUpAimConeWidens() {
        val eye = Vec3(0.0, 1.6, 0.0)
        val bot = Vec3(0.0, 1.6, 2.0)
        assertTrue(isStaringAt(Vec3(0.35, 0.0, 1.0), eye, bot, 2.0))
    }

    @Test
    fun turnsEase() {
        assertEquals(18f, easedStep(170f, 18f, 0.35f))
        assertEquals(-18f, easedStep(-170f, 18f, 0.35f))
        assertEquals(3.5f, easedStep(10f, 18f, 0.35f), 1e-4f)
        assertEquals(0.3f, easedStep(0.5f, 18f, 0.35f), 1e-4f)
        assertEquals(0.2f, easedStep(0.2f, 18f, 0.35f))
    }
}
