package org.mindcraftce.mindcraftUnleashed.core.vision

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class RaycasterTest {

    private val width = 160
    private val height = 90
    private val fov = 70.0

    private inner class SceneBuilder(
        yaw: Float = 0f,
        pitch: Float = 0f,
        private val maxDist: Double = 32.0
    ) {
        val palette = VisionPalette()
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val camera = SceneCamera(0.5, 70.5, 0.5, yaw, pitch)
        // hasSky=false keeps sun/moon out of the exact sky color checks
        val env = SceneEnv(
            daylight = 1.0, skyTop = 0x78A7FF, skyHorizon = 0xC2D8F5, fogColor = 0xC2D8F5,
            sunX = 0.0, sunY = 0.0, sunZ = 0.0, hasSky = false, underwater = false, raining = false
        )

        fun material(color: Int, kind: Byte = BlockKind.SOLID): Int = palette.add(color, kind, 0)

        fun set(x: Int, y: Int, z: Int, idx: Int) {
            val key = packSection(x shr 4, y shr 4, z shr 4)
            val blocks = sections[key]?.blocks ?: ShortArray(4096)
            blocks[((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)] = idx.toShort()
            sections[key] = VisionSection(blocks, null, null, 0L)
        }

        fun wallAtZ(z: Int, idx: Int) {
            for (x in 0..15) for (y in 64..79) set(x, y, z, idx)
        }

        fun floorAtY(y: Int, idx: Int) {
            for (x in 0..15) for (z in 0..15) set(x, y, z, idx)
        }

        fun build(entities: List<SceneEntity> = emptyList()) =
            VisionScene(sections, palette, 64, 95, camera, env, entities, maxDist)
    }

    private fun render(scene: VisionScene): Raycaster {
        val rc = Raycaster(scene, width, height, fov)
        rc.renderRows(0, height)
        return rc
    }

    private fun centerIndex() = (height / 2) * width + width / 2
    private fun red(c: Int) = (c shr 16) and 0xFF
    private fun green(c: Int) = (c shr 8) and 0xFF
    private fun blue(c: Int) = c and 0xFF

    private fun colorDist2(a: Int, b: Int): Int {
        val dr = red(a) - red(b)
        val dg = green(a) - green(b)
        val db = blue(a) - blue(b)
        return dr * dr + dg * dg + db * db
    }

    @Test
    fun testYaw0FacesZ() {
        val front = SceneBuilder(yaw = 0f).apply { wallAtZ(3, material(0x00FF00)) }
        val cFront = render(front.build()).pixels[centerIndex()]
        assertTrue(green(cFront) > 150 && red(cFront) < 30, "expected green wall, got ${cFront.toString(16)}")

        val back = SceneBuilder(yaw = 180f).apply { wallAtZ(3, material(0x00FF00)) }
        val cBack = render(back.build()).pixels[centerIndex()]
        assertTrue(red(cBack) > 100, "expected sky when facing away, got ${cBack.toString(16)}")
    }

    @Test
    fun positivePitchLooksDownAtFloor() {
        val down = SceneBuilder(pitch = 90f).apply { floorAtY(69, material(0x00FF00)) }
        val cDown = render(down.build()).pixels[centerIndex()]
        assertTrue(green(cDown) > 150 && red(cDown) < 30, "expected green floor, got ${cDown.toString(16)}")

        val level = SceneBuilder(pitch = 0f).apply { floorAtY(69, material(0x00FF00)) }
        val cLevel = render(level.build()).pixels[centerIndex()]
        assertTrue(red(cLevel) > 100, "expected sky at eye level, got ${cLevel.toString(16)}")
    }

    @Test
    fun topFaceIsBrighterThanSideFace() {
        val top = SceneBuilder(pitch = 90f).apply { floorAtY(69, material(0x00FF00)) }
        val topG = green(render(top.build()).pixels[centerIndex()])

        val side = SceneBuilder(yaw = 0f).apply { wallAtZ(3, material(0x00FF00)) }
        val sideG = green(render(side.build()).pixels[centerIndex()])

        assertTrue(topG > sideG, "expected top ($topG) > side ($sideG)")
    }

    @Test
    fun distantHitsBlendTowardFogColor() {
        val near = SceneBuilder(pitch = 90f).apply { floorAtY(69, material(0x00FF00)) }
        val nearPix = render(near.build()).pixels[centerIndex()]

        val far = SceneBuilder(yaw = 0f).apply { wallAtZ(29, material(0x00FF00)) }
        val farPix = render(far.build()).pixels[centerIndex()]

        val fog = near.env.fogColor
        assertTrue(
            colorDist2(farPix, fog) < colorDist2(nearPix, fog),
            "far ${farPix.toString(16)} should be closer to fog than near ${nearPix.toString(16)}"
        )
    }

    @Test
    fun waterBlockTintsWallBehindIt() {
        val tinted = SceneBuilder(yaw = 0f)
        val water = tinted.material(0x3F76E4, BlockKind.WATER)
        tinted.wallAtZ(3, tinted.material(0x00FF00))
        tinted.set(0, 70, 1, water)
        val tintedPix = render(tinted.build()).pixels[centerIndex()]

        val control = SceneBuilder(yaw = 0f).apply { wallAtZ(3, material(0x00FF00)) }
        val controlPix = render(control.build()).pixels[centerIndex()]

        assertTrue(blue(tintedPix) > blue(controlPix) + 30, "no water tint: ${tintedPix.toString(16)}")
        assertTrue(colorDist2(tintedPix, 0x3F76E4) < colorDist2(controlPix, 0x3F76E4))
    }

    @Test
    fun emptyWorldRendersSkyAbove() {
        val up = SceneBuilder(pitch = -90f)
        val rcUp = render(up.build())
        assertEquals(up.env.skyTop, rcUp.pixels[centerIndex()])
        assertEquals(Float.MAX_VALUE, rcUp.depth[centerIndex()])

        val down = SceneBuilder(pitch = 90f)
        assertEquals(Raycaster.VOID_COLOR, render(down.build()).pixels[centerIndex()])
    }

    @Test
    fun depthBufferRecordsHitDistance() {
        val floor = SceneBuilder(pitch = 90f).apply { floorAtY(69, material(0x00FF00)) }
        val floorDepth = render(floor.build()).depth[centerIndex()]
        assertTrue(abs(floorDepth - 0.5f) < 0.5f, "expected ~0.5, depth=$floorDepth")

        val wall = SceneBuilder(yaw = 0f).apply { wallAtZ(3, material(0x00FF00)) }
        val wallDepth = render(wall.build()).depth[centerIndex()]
        assertTrue(abs(wallDepth - 2.5f) < 0.5f, "expected ~2.5, depth=$wallDepth")

        val empty = SceneBuilder(pitch = -90f)
        assertEquals(Float.MAX_VALUE, render(empty.build()).depth[centerIndex()])
    }

    @Test
    fun entityAheadDrawsOverlay() {
        val b = SceneBuilder(yaw = 0f)
        val zombie = SceneEntity(
            "Zombie", EntityCategory.HOSTILE,
            minX = 0.0, minY = 69.5, minZ = 3.0, maxX = 1.0, maxY = 71.5, maxZ = 4.0,
            distance = 3.0
        )
        val rc = Raycaster(b.build(entities = listOf(zombie)), width, height, fov)
        rc.renderRows(0, height)
        val before = rc.pixels.clone()

        val labels = rc.renderEntities()
        assertEquals(1, labels.size)
        assertEquals("Zombie", labels[0].text)

        val hostile = EntityCategory.COLORS[EntityCategory.HOSTILE]
        assertTrue(rc.pixels.any { it == hostile }, "expected category color on box edge")
        val ci = centerIndex()
        assertTrue(red(rc.pixels[ci]) > red(before[ci]), "expected red tint inside box")
    }

    @Test
    fun entityBehindCameraIsIgnored() {
        val b = SceneBuilder(yaw = 0f)
        val creeper = SceneEntity(
            "Creeper", EntityCategory.HOSTILE,
            minX = 0.0, minY = 69.5, minZ = -4.0, maxX = 1.0, maxY = 71.5, maxZ = -3.0,
            distance = 3.5
        )
        val rc = Raycaster(b.build(entities = listOf(creeper)), width, height, fov)
        rc.renderRows(0, height)
        val before = rc.pixels.clone()

        assertTrue(rc.renderEntities().isEmpty())
        assertArrayEquals(before, rc.pixels)
    }
}
