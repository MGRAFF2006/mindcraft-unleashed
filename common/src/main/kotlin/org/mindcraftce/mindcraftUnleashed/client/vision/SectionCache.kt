package org.mindcraftce.mindcraftUnleashed.client.vision

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.floor
import org.mindcraftce.mindcraftUnleashed.core.vision.VisionSection
import org.mindcraftce.mindcraftUnleashed.core.vision.packSection

// copies nearby chunk sections on main thread into immutable snapshots so the raycaster reads lock-free
class SectionCache(private val client: Minecraft, private val blockPalette: BlockPalette) {

    val sections = ConcurrentHashMap<Long, VisionSection>()

    // sorted nearest-first so the per-tick budget refreshes sections closest to the camera
    private var offsets: Array<IntArray> = emptyArray()
    private var offsetsRadius = -1
    private var lastDimension: String? = null
    private var evictionCountdown = 0

    // main thread only, returns true if everything in range is fresh
    fun refresh(budgetNanos: Long, radiusBlocks: Int): Boolean {
        val world = client.level ?: return false
        val player = client.player ?: return false

        val dim = world.dimension().identifier().path
        if (dim != lastDimension) {
            sections.clear()
            lastDimension = dim
        }
        ensureOffsets((radiusBlocks + 15) / 16 + 1)

        val eye = player.eyePosition
        val csx = floor(eye.x).toInt() shr 4
        val csy = floor(eye.y).toInt() shr 4
        val csz = floor(eye.z).toInt() shr 4
        val bottomSection = world.minSectionY
        val topSection = bottomSection + world.sectionsCount - 1

        val start = System.nanoTime()
        val now = System.currentTimeMillis()
        var complete = true
        for (off in offsets) {
            val sy = csy + off[1]
            if (sy < bottomSection || sy > topSection) continue
            val sx = csx + off[0]
            val sz = csz + off[2]
            val key = packSection(sx, sy, sz)
            val existing = sections[key]
            val dist = maxOf(abs(off[0]), abs(off[1]), abs(off[2]))
            val ttl = when {
                dist <= 1 -> 1_000L
                dist <= 2 -> 2_500L
                else -> 6_000L
            }
            if (existing != null && now - existing.copiedAtMs < ttl) continue
            sections[key] = copySection(world, sx, sy, sz, now)
            if (System.nanoTime() - start > budgetNanos) {
                complete = false
                break
            }
        }

        if (--evictionCountdown <= 0) {
            evictionCountdown = 40
            val maxDist = offsetsRadius + 2
            sections.keys.removeIf { key ->
                val sx = (key shr 42).toInt() shl 10 shr 10   // sign-extend 22 bits
                val sz = ((key shl 22) shr 42).toInt()
                abs(sx - csx) > maxDist || abs(sz - csz) > maxDist
            }
        }
        return complete
    }

    private fun ensureOffsets(radiusSections: Int) {
        if (radiusSections == offsetsRadius) return
        offsetsRadius = radiusSections
        val list = ArrayList<IntArray>()
        for (dx in -radiusSections..radiusSections)
            for (dy in -radiusSections..radiusSections)
                for (dz in -radiusSections..radiusSections)
                    list.add(intArrayOf(dx, dy, dz))
        list.sortBy { it[0] * it[0] + it[1] * it[1] + it[2] * it[2] }
        offsets = list.toTypedArray()
    }

    private fun copySection(world: ClientLevel, sx: Int, sy: Int, sz: Int, now: Long): VisionSection {
        val chunk = world.chunkSource.getChunk(sx, sz, ChunkStatus.FULL, false)
            ?: return VisionSection(VisionSection.EMPTY_BLOCKS, null, null, now)
        val secIdx = world.getSectionIndexFromSectionY(sy)
        val sectionArray = chunk.sections
        if (secIdx !in sectionArray.indices) {
            return VisionSection(VisionSection.EMPTY_BLOCKS, null, null, now)
        }
        // copy light even for air-only sections since ray hits sample light from adjacent air
        val (sky, block) = lightArrays(world, sx, sy, sz)
        val cs = sectionArray[secIdx]
        if (cs.hasOnlyAir()) return VisionSection(VisionSection.EMPTY_BLOCKS, sky, block, now)

        val blocks = ShortArray(4096)
        val mutable = BlockPos.MutableBlockPos()
        val baseX = sx shl 4
        val baseY = sy shl 4
        val baseZ = sz shl 4
        var i = 0
        var nonAir = false
        for (y in 0..15) {
            for (z in 0..15) {
                for (x in 0..15) {
                    val state = cs.getBlockState(x, y, z)
                    val pi = if (state.isAir) 0 else {
                        mutable.set(baseX + x, baseY + y, baseZ + z)
                        blockPalette.indexFor(state, world, mutable)
                    }
                    if (pi != 0) nonAir = true
                    blocks[i++] = pi.toShort()
                }
            }
        }
        return if (nonAir) VisionSection(blocks, sky, block, now)
        else VisionSection(VisionSection.EMPTY_BLOCKS, sky, block, now)
    }

    private fun lightArrays(world: ClientLevel, sx: Int, sy: Int, sz: Int): Pair<ByteArray?, ByteArray?> =
        try {
            val lp = world.lightEngine
            val pos = SectionPos.of(sx, sy, sz)
            val sky = lp.getLayerListener(LightLayer.SKY).getDataLayerData(pos)
                ?.takeIf { !it.isEmpty }?.data?.copyOf()
            val block = lp.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos)
                ?.takeIf { !it.isEmpty }?.data?.copyOf()
            sky to block
        } catch (_: Exception) {
            null to null
        }
}
