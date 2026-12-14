package org.mindcraftce.mindcraftUnleashed.core.vision

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap

class RenderModesTest {

    private val width = 160
    private val height = 90

    private fun scene(
        palette: VisionPalette,
        sections: ConcurrentHashMap<Long, VisionSection>,
        mode: RenderMode,
        entities: List<SceneEntity> = emptyList(),
        maxDist: Double = 32.0
    ) = VisionScene(
        sections, palette, 64, 95, SceneCamera(0.5, 70.5, 0.5, 0f, 0f),
        SceneEnv(1.0, 0x78A7FF, 0xC2D8F5, 0xC2D8F5, 0.0, 0.0, 0.0, false, false, false),
        entities, maxDist, mode
    )

    private fun set(sections: ConcurrentHashMap<Long, VisionSection>, x: Int, y: Int, z: Int, idx: Int) {
        val key = packSection(x shr 4, y shr 4, z shr 4)
        val blocks = sections[key]?.blocks ?: ShortArray(4096)
        blocks[((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)] = idx.toShort()
        sections[key] = VisionSection(blocks, null, null, 0L)
    }

    private fun wall(sections: ConcurrentHashMap<Long, VisionSection>, z: Int, idx: Int) {
        for (x in -16..15) for (y in 64..79) set(sections, x, y, z, idx)
    }

    private fun splitTexture(): VisionTexture {
        val argb = IntArray(256) { i -> if (i % 16 < 8) 0xFFFF0000.toInt() else 0xFF0000FF.toInt() }
        return VisionTexture(16, 16, argb, 0x800080)
    }

    private fun render(scene: VisionScene): Raycaster {
        val rc = Raycaster(scene, width, height, 70.0)
        rc.renderRows(0, height)
        rc.renderEntities()
        return rc
    }

    private fun quadMesh(x0: Float, x1: Float, y0: Float, y1: Float, z: Float, texture: VisionTexture?) = EntityMesh(
        quadCount = 1,
        pos = floatArrayOf(x0, y1, z, x1, y1, z, x1, y0, z, x0, y0, z),
        uv = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f),
        normal = floatArrayOf(0f, 0f, -1f),
        material = byteArrayOf(0),
        materials = arrayOf(EntityMaterial(texture, 0xFFFFFF)),
        skyLight = 15, blockLight = 0
    )

    private fun entity(mesh: EntityMesh?, z: Double) = SceneEntity(
        "Zombie", EntityCategory.HOSTILE, 0.0, 70.0, z - 0.3, 1.0, 71.0, z + 0.3, z, mesh
    )

    @Test
    fun renderModeParsingDefaultsUnknownValuesToEco() {
        assertEquals(RenderMode.HEAVY, RenderMode.of("Heavy"))
        assertEquals(RenderMode.STANDARD, RenderMode.of("standard"))
        assertEquals(RenderMode.ECO, RenderMode.of("ultra"))
    }

    @Test
    fun ecoIgnoresFaceTextures() {
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val plain = VisionPalette()
        wall(sections, 3, plain.add(0x00FF00, BlockKind.SOLID, 0))
        val withExtras = VisionPalette()
        val idx = withExtras.add(0x00FF00, BlockKind.SOLID, 0)
        withExtras.setFaces(idx, Array(6) { splitTexture() })

        val box = entity(null, 2.0)
        val meshed = entity(quadMesh(-0.3f, 0.3f, -0.3f, 0.3f, 2.0f, null), 2.0)
        val a = render(scene(plain, sections, RenderMode.ECO, listOf(box)))
        val b = render(scene(withExtras, sections, RenderMode.ECO, listOf(meshed)))
        assertArrayEquals(a.pixels, b.pixels)
    }

    @Test
    fun heavySamplesNorthFaceUVs() {
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val palette = VisionPalette()
        val idx = palette.add(0x00FF00, BlockKind.SOLID, 0)
        palette.setFaces(idx, Array(6) { splitTexture() })
        wall(sections, 3, idx)
        val rc = render(scene(palette, sections, RenderMode.HEAVY))
        // facing +Z, screen left hits x > 0.5 on the north face where u = 1 - fx < 0.5 (red)
        val row = (height / 2) * width
        val left = rc.pixels[row + width / 2 - 3]
        val right = rc.pixels[row + width / 2 + 3]
        assertTrue((left shr 16) and 0xFF > (left and 0xFF), "expected red on left: ${left.toString(16)}")
        assertTrue((right and 0xFF) > (right shr 16) and 0xFF, "expected blue on right: ${right.toString(16)}")
    }

    @Test
    fun heavyFallsBackToTextureAverage() {
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val palette = VisionPalette()
        val idx = palette.add(0x00FF00, BlockKind.SOLID, 0)
        palette.setFaces(idx, Array(6) { splitTexture() })
        wall(sections, 60, idx)
        val rc = render(scene(palette, sections, RenderMode.HEAVY, maxDist = 128.0))
        val c = rc.pixels[(height / 2) * width + width / 2]
        assertTrue(((c shr 16) and 0xFF) > 0 && (c and 0xFF) > 0, "expected blended purple: ${c.toString(16)}")
    }

    @Test
    fun standardRendersMeshColor() {
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val palette = VisionPalette()
        wall(sections, 6, palette.add(0x00FF00, BlockKind.SOLID, 0))
        val rc = render(scene(palette, sections, RenderMode.STANDARD,
            listOf(entity(quadMesh(-0.5f, 0.5f, -0.5f, 0.5f, 2.0f, null), 2.0))))
        val ci = (height / 2) * width + width / 2
        val c = rc.pixels[ci]
        assertTrue((c shr 16) and 0xFF > 150 && (c shr 8) and 0xFF < 80, "expected hostile red: ${c.toString(16)}")
        assertTrue(rc.depth[ci] in 1.9f..2.1f, "depth ${rc.depth[ci]}")
    }

    @Test
    fun terrainOccludesMeshesBehindIt() {
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val palette = VisionPalette()
        wall(sections, 2, palette.add(0x00FF00, BlockKind.SOLID, 0))
        val rc = render(scene(palette, sections, RenderMode.STANDARD,
            listOf(entity(quadMesh(-0.5f, 0.5f, -0.5f, 0.5f, 3.5f, null), 3.5))))
        val c = rc.pixels[(height / 2) * width + width / 2]
        assertTrue((c shr 8) and 0xFF > (c shr 16) and 0xFF, "expected green wall: ${c.toString(16)}")
    }

    @Test
    fun heavyAlphaTestsMeshTextures() {
        val sections = ConcurrentHashMap<Long, VisionSection>()
        val palette = VisionPalette()
        wall(sections, 6, palette.add(0x00FF00, BlockKind.SOLID, 0))
        val tex = VisionTexture(16, 16, IntArray(256) { i -> if (i % 16 < 8) -1 else 0 }, 0xFFFFFF)
        val rc = render(scene(palette, sections, RenderMode.HEAVY,
            listOf(entity(quadMesh(-0.5f, 0.5f, -0.5f, 0.5f, 2.0f, tex), 2.0))))
        val row = (height / 2) * width
        // facing +Z, camera +X is screen left so u=0 (x0 = -0.5) ends up screen right
        val right = rc.pixels[row + width / 2 + 4]
        val left = rc.pixels[row + width / 2 - 4]
        assertTrue((right and 0xFF) > 150 && (right shr 16) and 0xFF > 150, "expected white on opaque side: ${right.toString(16)}")
        assertTrue((left shr 8) and 0xFF > (left and 0xFF) + 50, "expected green wall through transparent side: ${left.toString(16)}")
    }
}
