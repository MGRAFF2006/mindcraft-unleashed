package org.mindcraftce.mindcraftUnleashed.client.vision

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.util.RandomSource
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import java.io.ByteArrayInputStream
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.imageio.ImageIO
import org.mindcraftce.mindcraftUnleashed.core.vision.BlockKind
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionPalette
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionTexture

// maps block states to palette entries, refines from textures async (heavy mode also loads face textures)
class BlockPalette(
    private val client: Minecraft,
    private val scope: CoroutineScope,
    private val textures: VisionTextures
) {
    val palette = VisionPalette()

    // BlockState instances are singletons, main thread only
    private val indices = IdentityHashMap<BlockState, Int>()

    private val refineQueue = ConcurrentLinkedQueue<Pair<Identifier, Int>>()
    private val refineWorkerRunning = AtomicBoolean(false)

    private val entryStates = ArrayList<BlockState?>()
    private val entryTints = ArrayList<Int>()
    private val facesRequested = AtomicBoolean(false)
    private val faceQueue = ConcurrentLinkedQueue<Triple<Int, BlockState, Int>>()
    private val faceWorkerRunning = AtomicBoolean(false)
    private val tintedTextures = ConcurrentHashMap<Pair<VisionTexture, Int>, VisionTexture>()

    // main thread only
    fun indexFor(state: BlockState, world: Level, pos: BlockPos): Int {
        indices[state]?.let { return it }
        val idx = classify(state, world, pos)
        indices[state] = idx
        return idx
    }

    private fun classify(state: BlockState, world: Level, pos: BlockPos): Int {
        if (state.isAir) return 0
        val fluid = state.fluidState
        if (!fluid.isEmpty) {
            val path = BuiltInRegistries.BLOCK.getKey(state.block).path
            return if ("lava" in path) palette.add(0xE25822, BlockKind.LAVA, 15)
            else palette.add(0x3F76E4, BlockKind.WATER, 0)
        }
        // treat non-solid blocks (plants, torches, rails) as transparent so rays hit what's behind
        val collisionEmpty = runCatching { state.getCollisionShape(world, pos).isEmpty }.getOrDefault(false)
        if (collisionEmpty) return 0
        val mapColor = runCatching { state.getMapColor(world, pos).col }.getOrDefault(0x7F7F7F)
        // MapColor.CLEAR (glass) is transparent
        if (mapColor == 0) return 0

        val id = BuiltInRegistries.BLOCK.getKey(state.block)
        val override = overrideColor(id.path)
        @Suppress("DEPRECATION") // mojang marks block-state accessors deprecated for subclasses only
        val idx = palette.add(override ?: mapColor, BlockKind.SOLID, state.lightEmission)
        if (override == null) {
            refineQueue.add(id to idx)
            if (refineWorkerRunning.compareAndSet(false, true)) {
                scope.launch { runRefineWorker() }
            }
        }
        while (entryStates.size <= idx) {
            entryStates.add(null)
            entryTints.add(0)
        }
        entryStates[idx] = state
        entryTints[idx] = override ?: mapColor
        if (facesRequested.get()) queueFaces(idx)
        return idx
    }

    // main thread only
    fun requestFaceTextures() {
        if (!facesRequested.compareAndSet(false, true)) return
        for (i in entryStates.indices) queueFaces(i)
    }

    private fun queueFaces(idx: Int) {
        val state = entryStates.getOrNull(idx) ?: return
        faceQueue.add(Triple(idx, state, entryTints[idx]))
        if (faceWorkerRunning.compareAndSet(false, true)) scope.launch { runFaceWorker() }
    }

    private fun runFaceWorker() {
        try {
            while (true) {
                val (idx, state, tint) = faceQueue.poll() ?: break
                runCatching { resolveFaces(state, tint) }.getOrNull()?.let { palette.setFaces(idx, it) }
            }
        } finally {
            faceWorkerRunning.set(false)
            if (faceQueue.isNotEmpty() && faceWorkerRunning.compareAndSet(false, true)) {
                scope.launch { runFaceWorker() }
            }
        }
    }

    private fun resolveFaces(state: BlockState, tint: Int): Array<VisionTexture?> {
        val faces = arrayOfNulls<VisionTexture>(6)
        runCatching {
            val parts = ArrayList<BlockStateModelPart>()
            client.modelManager.blockStateModelSet.get(state).collectParts(RandomSource.create(42L), parts)
            for (dir in Direction.entries) {
                val quad = parts.firstNotNullOfOrNull { it.getQuads(dir).firstOrNull() }
                    ?: parts.firstNotNullOfOrNull { p ->
                        runCatching { p.getQuads(null) }.getOrNull()?.firstOrNull { it.direction() == dir }
                    }
                    ?: continue
                val info = quad.materialInfo()
                val tex = textures.load(VisionTextures.spriteResource(info.sprite().contents().name())) ?: continue
                faces[dir.ordinal] = if (info.isTinted) tinted(tex, tint) else tex
            }
        }
        if (faces.any { it == null }) {
            val id = BuiltInRegistries.BLOCK.getKey(state.block)
            fun guess(vararg suffixes: String): VisionTexture? = suffixes.firstNotNullOfOrNull {
                textures.load(Identifier.fromNamespaceAndPath(id.namespace, "textures/block/${id.path}$it.png"))
            }
            val top = guess("_top", "")
            val side = guess("_side", "") ?: top
            val bottom = guess("_bottom", "") ?: top
            val grassy = overrideColor(id.path) != null
            for (d in faces.indices) if (faces[d] == null) {
                val t = when (d) {
                    0 -> bottom
                    1 -> top
                    else -> side
                } ?: continue
                // only tint grass tops and leaves, guessed sides stay untinted
                faces[d] = if (grassy && (d == 1 || id.path.endsWith("_leaves"))) tinted(t, tint) else t
            }
        }
        return faces
    }

    private fun tinted(tex: VisionTexture, tint: Int): VisionTexture = tintedTextures.getOrPut(tex to tint) {
        val avg = tex.average
        fun scale(shift: Int): Double = ((tint shr shift) and 0xFF) / maxOf(1, (avg shr shift) and 0xFF).toDouble()
        val sr = scale(16)
        val sg = scale(8)
        val sb = scale(0)
        val out = IntArray(tex.argb.size) { i ->
            val c = tex.argb[i]
            val r = (((c shr 16) and 0xFF) * sr).toInt().coerceAtMost(255)
            val g = (((c shr 8) and 0xFF) * sg).toInt().coerceAtMost(255)
            val b = ((c and 0xFF) * sb).toInt().coerceAtMost(255)
            (c and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
        VisionTexture(tex.width, tex.height, out, tint)
    }

    // fixed colors for grayscale biome-tinted blocks since raw texture average would be gray
    private fun overrideColor(path: String): Int? = when {
        path == "grass_block" -> 0x5FA33E
        path.endsWith("_leaves") -> 0x3E6F26
        path == "water" -> 0x3F76E4
        else -> null
    }

    private fun runRefineWorker() {
        try {
            while (true) {
                val (id, idx) = refineQueue.poll() ?: break
                runCatching { textureAverage(id) }.getOrNull()?.let { palette.refineColor(idx, it) }
            }
        } finally {
            refineWorkerRunning.set(false)
            // relaunch if items arrived between the empty poll and resetting the flag
            if (refineQueue.isNotEmpty() && refineWorkerRunning.compareAndSet(false, true)) {
                scope.launch { runRefineWorker() }
            }
        }
    }

    private fun textureAverage(id: Identifier): Int? {
        val rm = client.resourceManager
        for (candidate in listOf("${id.path}_top", id.path, "${id.path}_side")) {
            val res = rm.getResource(Identifier.fromNamespaceAndPath(id.namespace, "textures/block/$candidate.png"))
                .orElse(null) ?: continue
            val bytes = res.open().use { it.readBytes() }
            val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: continue
            var r = 0L
            var g = 0L
            var b = 0L
            var n = 0L
            val stepX = maxOf(1, img.width / 16)
            val stepY = maxOf(1, img.height / 16)
            var y = 0
            while (y < img.height) {
                var x = 0
                while (x < img.width) {
                    val argb = img.getRGB(x, y)
                    if ((argb ushr 24) >= 128) {
                        r += (argb shr 16) and 0xFF
                        g += (argb shr 8) and 0xFF
                        b += argb and 0xFF
                        n++
                    }
                    x += stepX
                }
                y += stepY
            }
            if (n == 0L) continue
            return (((r / n).toInt()) shl 16) or (((g / n).toInt()) shl 8) or (b / n).toInt()
        }
        return null
    }
}
