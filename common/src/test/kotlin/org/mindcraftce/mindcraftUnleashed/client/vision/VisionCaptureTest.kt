package org.mindcraftce.mindcraftUnleashed.client.vision

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityCategory
import org.mindcraftce.mindcraftUnleashed.core.vision.Raycaster
import org.mindcraftce.mindcraftUnleashed.core.vision.SceneCamera
import org.mindcraftce.mindcraftUnleashed.core.vision.SceneEntity
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionFrame
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionPalette
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionScene
import org.mindcraftce.mindcraftUnleashed.core.vision.computeSceneEnv
import java.util.concurrent.ConcurrentHashMap

class VisionCaptureTest {
    @Test
    fun modelCannotReuseDashboardRadarOrAnUnfilteredRaycastAfterSwitchingToFairPlay() {
        for (source in listOf("auto", "screenshot", "raycast")) {
            val normal = VisionCapture.request(false, source, forDisplay = false)
            val dashboard = VisionCapture.request(true, source, forDisplay = true)
            val model = VisionCapture.request(true, source, forDisplay = false)
            assertEquals(source, normal.source)
            assertEquals(source, dashboard.source)
            assertEquals("raycast", model.source)
            val frame = VisionFrame(byteArrayOf(), 1, 1, 1, 0, 0, if (source == "auto") "screenshot" else source)
            assertNull(CachedFrame(normal, frame).forRequest(model))
            if (source != "raycast") assertNull(CachedFrame(dashboard, frame).forRequest(model))
            else assertSame(frame, CachedFrame(dashboard, frame).forRequest(model))
        }
    }

    @Test
    fun terrainOcclusionHidesLabelsOnlyInFairPlay() {
        val cow = SceneEntity("Cow", EntityCategory.PASSIVE, 0.0, 69.5, 6.0, 1.0, 71.5, 7.0, 6.0)
        val scene = VisionScene(ConcurrentHashMap(), VisionPalette(), 64, 95,
            SceneCamera(0.5, 70.5, 0.5, 0f, 0f), computeSceneEnv(6_000, "overworld", false, false),
            listOf(cow), 32.0)
        fun labels(fairPlay: Boolean, terrainDepth: Float): List<String> {
            val renderer = Raycaster(scene, 160, 90, 70.0)
            renderer.depth.fill(terrainDepth)
            val capture = VisionCapture.request(fairPlay, "raycast", forDisplay = false)
            return capture.renderEntities(renderer).map { it.text }
        }
        assertEquals(listOf("Cow"), labels(fairPlay = false, terrainDepth = 2f))
        assertEquals(emptyList<String>(), labels(fairPlay = true, terrainDepth = 2f))
        assertEquals(listOf("Cow"), labels(fairPlay = true, terrainDepth = 10f))
    }
}
