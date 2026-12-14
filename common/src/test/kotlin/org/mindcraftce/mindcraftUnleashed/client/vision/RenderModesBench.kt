package org.mindcraftce.mindcraftUnleashed.client.vision

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random
import org.mindcraftce.mindcraftUnleashed.core.vision.BlockKind
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityCategory
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityMaterial
import org.mindcraftce.mindcraftUnleashed.core.vision.EntityMesh
import org.mindcraftce.mindcraftUnleashed.core.vision.FrameComposer
import org.mindcraftce.mindcraftUnleashed.core.vision.Raycaster
import org.mindcraftce.mindcraftUnleashed.core.vision.RenderMode
import org.mindcraftce.mindcraftUnleashed.core.vision.SceneCamera
import org.mindcraftce.mindcraftUnleashed.core.vision.SceneEntity
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionPalette
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionScene
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionSection
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionTexture
import org.mindcraftce.mindcraftUnleashed.core.vision.computeSceneEnv
import org.mindcraftce.mindcraftUnleashed.core.vision.lerpColor
import org.mindcraftce.mindcraftUnleashed.core.vision.packSection

// run with VISION_BENCH=1 (and optional VISION_BENCH_OUT=<dir> to save sample jpegs)
class RenderModesBench {

    private val width = 854
    private val height = 480
    private var rnd = Random(7)

    private fun noiseTexture(size: Int, base: Int, holes: Boolean = false): VisionTexture {
        val argb = IntArray(size * size) {
            if (holes && rnd.nextInt(4) == 0) 0
            else 0xFF000000.toInt() or lerpColor(base, 0x000000, rnd.nextDouble() * 0.3)
        }
        return VisionTexture(size, size, argb, VisionTextures.averageOpaque(argb))
    }

    private fun height(x: Int, z: Int): Int =
        floor(66 + 6 * sin(x / 9.0) * cos(z / 11.0) + 3 * sin((x + z) / 5.0)).toInt()

    private fun buildScene(mode: RenderMode): VisionScene {
        rnd = Random(7)
        val palette = VisionPalette()
        fun mat(color: Int, kind: Byte = BlockKind.SOLID): Int {
            val i = palette.add(color, kind, 0)
            val tex = noiseTexture(16, color, holes = color == 0x3E6F26)
            palette.setFaces(i, Array(6) { tex })
            return i
        }
        val stone = mat(0x7D7D7D)
        val dirt = mat(0x866043)
        val grass = mat(0x5FA33E)
        val sand = mat(0xDBD3A0)
        val log = mat(0x6B5131)
        val leaves = mat(0x3E6F26)
        val water = palette.add(0x3F76E4, BlockKind.WATER, 0)

        val sections = ConcurrentHashMap<Long, VisionSection>()
        val blocks = HashMap<Long, ShortArray>()
        fun set(x: Int, y: Int, z: Int, idx: Int) {
            val arr = blocks.getOrPut(packSection(x shr 4, y shr 4, z shr 4)) { ShortArray(4096) }
            arr[((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15)] = idx.toShort()
        }
        for (x in -80..80) for (z in -80..80) {
            val h = height(x, z)
            for (y in 48..h) set(x, y, z, when {
                y == h && h <= 63 -> sand
                y == h -> grass
                y >= h - 3 -> dirt
                else -> stone
            })
            for (y in h + 1..62) set(x, y, z, water)
            if (h > 64 && rnd.nextInt(60) == 0) {
                for (y in h + 1..h + 5) set(x, y, z, log)
                for (dx in -2..2) for (dz in -2..2) for (dy in 4..6) set(x + dx, h + dy, z + dz, leaves)
            }
        }
        for ((k, v) in blocks) sections[k] = VisionSection(v, null, null, 0L)

        val camY = height(0, 0) + 2.62
        val camera = SceneCamera(0.5, camY, 0.5, 30f, 12f)
        val skin = noiseTexture(64, 0x3C8A3C, holes = true)
        val entities = (0 until 12).map { i ->
            val dist = 3.0 + i * 2.0
            val a = Math.toRadians(30.0 + (i % 5 - 2) * 9.0)
            val ex = 0.5 - sin(a) * dist
            val ez = 0.5 + cos(a) * dist
            val ey = height(floor(ex).toInt(), floor(ez).toInt()) + 1.0
            val mesh = if (mode == RenderMode.ECO) null
                else humanoid((ex - 0.5).toFloat(), (ey - camY).toFloat(), (ez - 0.5).toFloat(), skin)
            SceneEntity("Zombie", EntityCategory.HOSTILE, ex - 0.3, ey, ez - 0.3, ex + 0.3, ey + 1.95, ez + 0.3, dist, mesh)
        }
        return VisionScene(sections, palette, 0, 255, camera,
            computeSceneEnv(6000, "overworld", raining = false, underwater = false), entities, 64.0, mode)
    }

    private fun humanoid(x: Float, y: Float, z: Float, texture: VisionTexture): EntityMesh {
        val boxes = listOf(
            floatArrayOf(-0.25f, 1.5f, -0.25f, 0.25f, 2.0f, 0.25f),
            floatArrayOf(-0.25f, 0.75f, -0.125f, 0.25f, 1.5f, 0.125f),
            floatArrayOf(-0.5f, 0.75f, -0.125f, -0.25f, 1.5f, 0.125f),
            floatArrayOf(0.25f, 0.75f, -0.125f, 0.5f, 1.5f, 0.125f),
            floatArrayOf(-0.25f, 0f, -0.125f, 0f, 0.75f, 0.125f),
            floatArrayOf(0f, 0f, -0.125f, 0.25f, 0.75f, 0.125f)
        )
        val pos = ArrayList<Float>()
        val uv = ArrayList<Float>()
        val normal = ArrayList<Float>()
        for (grow in floatArrayOf(0f, 0.03f)) for (b in boxes) {
            val x0 = x + b[0] - grow
            val y0 = y + b[1] - grow
            val z0 = z + b[2] - grow
            val x1 = x + b[3] + grow
            val y1 = y + b[4] + grow
            val z1 = z + b[5] + grow
            val faces = listOf(
                floatArrayOf(x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, 0f, -1f, 0f),
                floatArrayOf(x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, 0f, 1f, 0f),
                floatArrayOf(x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0, 0f, 0f, -1f),
                floatArrayOf(x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, 0f, 0f, 1f),
                floatArrayOf(x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, -1f, 0f, 0f),
                floatArrayOf(x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1, 1f, 0f, 0f)
            )
            for (f in faces) {
                for (k in 0 until 12) pos.add(f[k])
                uv.addAll(listOf(0.1f, 0.1f, 0.2f, 0.1f, 0.2f, 0.2f, 0.1f, 0.2f))
                normal.addAll(listOf(f[12], f[13], f[14]))
            }
        }
        val quads = normal.size / 3
        return EntityMesh(quads, pos.toFloatArray(), uv.toFloatArray(), normal.toFloatArray(),
            ByteArray(quads), arrayOf(EntityMaterial(texture, 0xFFFFFF)), 15, 0)
    }

    private fun frameMillis(scene: VisionScene): Double {
        val started = System.nanoTime()
        val rc = Raycaster(scene, width, height, 70.0)
        rc.renderRows(0, height)
        val labels = rc.renderEntities()
        FrameComposer.encodeJpeg(FrameComposer.compose(rc.pixels, width, height, labels, listOf("XYZ 0 66 0  S")), 70)
        return (System.nanoTime() - started) / 1e6
    }

    private fun median(scene: VisionScene): Double {
        repeat(8) { frameMillis(scene) }
        return (0 until 25).map { frameMillis(scene) }.sorted()[12]
    }

    @Test
    fun t480pFrameTimePerRenderMode() {
        assumeTrue(System.getenv("VISION_BENCH") == "1", "set VISION_BENCH=1 to run")
        val results = linkedMapOf(
            "eco" to median(buildScene(RenderMode.ECO)),
            "standard" to median(buildScene(RenderMode.STANDARD)),
            "heavy" to median(buildScene(RenderMode.HEAVY))
        )
        System.getenv("VISION_BENCH_OUT")?.let { dir ->
            for (mode in RenderMode.entries) {
                val rc = Raycaster(buildScene(mode), width, height, 70.0)
                rc.renderRows(0, height)
                val img = FrameComposer.compose(rc.pixels, width, height, rc.renderEntities(), emptyList())
                File(dir, "bench-${mode.name.lowercase()}.jpg").writeBytes(FrameComposer.encodeJpeg(img, 85))
            }
        }
        for ((name, ms) in results) println("480p %-8s %6.1f ms/frame (median of 25, 1 thread, incl. compose+JPEG)".format(name, ms))
    }
}
