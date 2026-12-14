package org.mindcraftce.mindcraftUnleashed.core.vision

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

fun packSection(sx: Int, sy: Int, sz: Int): Long =
    ((sx.toLong() and 0x3FFFFF) shl 42) or ((sz.toLong() and 0x3FFFFF) shl 20) or (sy.toLong() and 0xFFFFF)

// 16x16x16 section snapshot: blocks indexed by (y shl 8) | (z shl 4) | x (empty if all air)
// light arrays use vanilla's 2048-byte nibble layout
class VisionSection(
    val blocks: ShortArray,
    val skyLight: ByteArray?,
    val blockLight: ByteArray?,
    val copiedAtMs: Long
) {
    val isAllAir: Boolean get() = blocks.isEmpty()

    companion object {
        val EMPTY_BLOCKS = ShortArray(0)
    }
}

fun nibble(arr: ByteArray, index: Int): Int {
    val b = arr[index shr 1].toInt()
    return if (index and 1 == 0) b and 0x0F else (b shr 4) and 0x0F
}

enum class RenderMode {
    ECO,
    STANDARD,
    HEAVY;

    companion object {
        fun of(name: String): RenderMode = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: ECO
    }
}

class VisionTexture(val width: Int, val height: Int, val argb: IntArray, val average: Int)

object BlockKind {
    const val PASS = 0.toByte()
    const val SOLID = 1.toByte()
    const val WATER = 2.toByte()
    const val LAVA = 3.toByte()
}

// grow-only palette for section blocks (0 is always air/PASS)
// copy-on-write on the main thread so renderers reading snapshots don't need locks
class VisionPalette {
    @Volatile var colors = IntArray(64)
        private set
    @Volatile var kinds = ByteArray(64)
        private set
    @Volatile var emissive = ByteArray(64)
        private set
    @Volatile var size = 1
        private set
    // 6 face textures in Direction order (down, up, north, south, west, east) for HEAVY
    @Volatile var faces = arrayOfNulls<Array<VisionTexture?>>(64)
        private set

    @Synchronized
    fun add(color: Int, kind: Byte, luminance: Int): Int {
        val i = size
        // sections store unsigned 16-bit indices, overflow becomes PASS (0)
        if (i > 0xFFFF) return 0
        if (i >= colors.size) {
            colors = colors.copyOf(colors.size * 2)
            kinds = kinds.copyOf(kinds.size * 2)
            emissive = emissive.copyOf(emissive.size * 2)
            faces = faces.copyOf(faces.size * 2)
        }
        colors[i] = color
        kinds[i] = kind
        emissive[i] = luminance.coerceIn(0, 15).toByte()
        size = i + 1
        return i
    }

    @Synchronized
    fun refineColor(index: Int, color: Int) {
        if (index in 1 until size) colors[index] = color
    }

    @Synchronized
    fun setFaces(index: Int, textures: Array<VisionTexture?>) {
        if (index in 1 until size) faces[index] = textures
    }
}

object EntityCategory {
    const val PLAYER = 0
    const val HOSTILE = 1
    const val PASSIVE = 2
    const val ITEM = 3
    const val OTHER = 4

    val COLORS = intArrayOf(0x4FC3F7, 0xE53935, 0x66BB6A, 0xFFD54F, 0xAB47BC)
}

class SceneEntity(
    val name: String,
    val category: Int,
    val minX: Double, val minY: Double, val minZ: Double,
    val maxX: Double, val maxY: Double, val maxZ: Double,
    val distance: Double,
    val mesh: EntityMesh? = null
)

// flat camera-relative quads: 4 xyz verts, 4 uv pairs and 1 normal per quad
class EntityMesh(
    val quadCount: Int,
    val pos: FloatArray,
    val uv: FloatArray,
    val normal: FloatArray,
    val material: ByteArray,
    val materials: Array<EntityMaterial>,
    val skyLight: Int,
    val blockLight: Int
)

class EntityMaterial(val texture: VisionTexture?, val tint: Int)

class SceneCamera(
    val x: Double, val y: Double, val z: Double,
    val yawDeg: Float, val pitchDeg: Float
)

class SceneEnv(
    val daylight: Double,
    val skyTop: Int, val skyHorizon: Int, val fogColor: Int,
    val sunX: Double, val sunY: Double, val sunZ: Double,
    val hasSky: Boolean,
    val underwater: Boolean,
    val raining: Boolean
)

class VisionScene(
    val sections: ConcurrentHashMap<Long, VisionSection>,
    val palette: VisionPalette,
    val bottomY: Int,
    val topY: Int,
    val camera: SceneCamera,
    val env: SceneEnv,
    val entities: List<SceneEntity>,
    val maxDistance: Double,
    val mode: RenderMode = RenderMode.ECO
)

class EntityLabel(val text: String, val x: Int, val y: Int, val color: Int)

class VisionFrame(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    val seq: Long,
    val atMs: Long,
    val renderMs: Long,
    val source: String
)

class FrameParts(val source: String, val base: ByteArray?, val labels: List<EntityLabel>)

class FramePartsCache(private val capacity: Int = 16) {
    private val entries = object : LinkedHashMap<String, FrameParts>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FrameParts>?) = size > capacity
    }

    @Synchronized fun put(jpeg: ByteArray, parts: FrameParts) { entries[sha256Hex(jpeg)] = parts }

    @Synchronized fun get(jpeg: ByteArray): FrameParts? = entries[sha256Hex(jpeg)]
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
