package org.mindcraftce.mindcraftUnleashed.client.world

import baritone.api.BaritoneAPI
import baritone.api.utils.BlockOptionalMetaLookup
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity
import org.mindcraftce.mindcraftUnleashed.client.skills.PickupRoutes
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.MobCategory
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.slf4j.LoggerFactory
import java.util.Optional
import kotlin.math.abs
import kotlin.math.sqrt

fun idString(id: Identifier): String =
    if (id.namespace == Identifier.DEFAULT_NAMESPACE) id.path else id.toString()

data class BlockInfo(val pos: BlockPos, val id: Identifier, val name: String)
data class DroppedStack(val itemId: String, val count: Int, val hasRoom: Boolean = true)
data class EntityInfo(
    val name: String,
    val type: String,
    val pos: Vec3,
    val health: Float?,
    val distance: Double,
    val hostile: Boolean = false,
    val drop: DroppedStack? = null
)

// walks hollow cube shells nearest first, skipping interior offsets
internal inline fun searchShells(radius: Int, maxCount: Int, test: (Int, Int, Int) -> Boolean): List<Triple<Int, Int, Int>> {
    val hits = mutableListOf<Triple<Int, Int, Int>>()
    for (r in 1..radius) {
        for (x in -r..r) {
            for (y in -r..r) {
                val step = if (abs(x) == r || abs(y) == r) 1 else 2 * r
                for (z in -r..r step step) {
                    if (test(x, y, z)) {
                        hits.add(Triple(x, y, z))
                        if (hits.size >= maxCount) return hits
                    }
                }
            }
        }
    }
    return hits
}

data class SurfacePoint(val dx: Int, val dz: Int, val y: Int, val block: String)
data class VolumePoint(val dx: Int, val dy: Int, val dz: Int, val block: String)

class WorldReader(private val client: Minecraft) {
    private val logger = LoggerFactory.getLogger("MindcraftWorld")

    private val baritone = try { BaritoneAPI.getProvider().primaryBaritone } catch (_: NoClassDefFoundError) { null }
    private val worldScanner = try { BaritoneAPI.getProvider().worldScanner } catch (_: NoClassDefFoundError) { null }

    private inline fun forEachSolidBlock(center: BlockPos, radius: Int, action: (BlockPos.MutableBlockPos, BlockState) -> Unit) {
        val world = client.level ?: return
        val mutable = BlockPos.MutableBlockPos()
        for (x in -radius..radius) {
            for (y in -radius..radius) {
                for (z in -radius..radius) {
                    mutable.set(center.x + x, center.y + y, center.z + z)
                    val state = world.getBlockState(mutable)
                    if (!state.isAir) action(mutable, state)
                }
            }
        }
    }

    fun getNearbyBlocks(center: BlockPos, radius: Int): List<BlockInfo> {
        val blocks = mutableListOf<BlockInfo>()
        forEachSolidBlock(center, radius) { pos, state ->
            val id = BuiltInRegistries.BLOCK.getKey(state.block)
            blocks.add(BlockInfo(pos.immutable(), id, idString(id)))
        }
        return blocks.sortedBy { it.pos.distSqr(center) }
    }

    fun getNearbyBlocksSummary(center: BlockPos, radius: Int): Map<String, Int> {
        val counts = HashMap<String, Int>()
        forEachSolidBlock(center, radius) { _, state -> counts.merge(idString(BuiltInRegistries.BLOCK.getKey(state.block)), 1, Int::plus) }
        return counts.entries.sortedByDescending { it.value }.associate { it.key to it.value }
    }

    fun getNearbyEntities(radius: Double): List<EntityInfo> {
        val world = client.level ?: return emptyList()
        val player = client.player ?: return emptyList()
        val playerPos = player.position()
        val radiusSq = radius * radius

        return world.entitiesForRendering()
            .filter { it != player && it.distanceToSqr(playerPos) <= radiusSq }
            .map { entity ->
                EntityInfo(
                    name = entity.name.string,
                    type = idString(BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)),
                    pos = entity.position(),
                    health = (entity as? LivingEntity)?.health,
                    distance = sqrt(entity.distanceToSqr(playerPos)),
                    hostile = entity.type.category == MobCategory.MONSTER,
                    drop = (entity as? ItemEntity)?.item?.let { stack ->
                        DroppedStack(idString(BuiltInRegistries.ITEM.getKey(stack.item)), stack.count, PickupRoutes.hasRoom(player, stack))
                    }
                )
            }
            .sortedBy { it.distance }
    }

    fun findNearestEntity(typeOrName: String, radius: Double = 32.0): Entity? {
        val world = client.level ?: return null
        val player = client.player ?: return null
        val playerPos = player.position()
        val radiusSq = radius * radius
        return world.entitiesForRendering()
            .filter { it != player && it.distanceToSqr(playerPos) <= radiusSq }
            .filter { matchesEntity(it, typeOrName) }
            .minByOrNull { it.distanceToSqr(playerPos) }
    }

    fun matchesEntity(entity: Entity, typeOrName: String): Boolean {
        val id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type)
        return id.path.equals(typeOrName, ignoreCase = true) ||
            id.toString().equals(typeOrName, ignoreCase = true) ||
            entity.name.string.equals(typeOrName, ignoreCase = true)
    }

    fun getBlockAt(pos: BlockPos): BlockInfo? {
        val world = client.level ?: return null
        val state = world.getBlockState(pos)
        if (state.isAir) return null
        val id = BuiltInRegistries.BLOCK.getKey(state.block)
        return BlockInfo(pos, id, idString(id))
    }

    fun findNearestBlock(blockId: Identifier, radius: Int): BlockPos? =
        scanShells(radius, 1) { BuiltInRegistries.BLOCK.getKey(it.block) == blockId }.firstOrNull()

    fun findNearestBlockWhere(radius: Int, predicate: (BlockState) -> Boolean): BlockPos? =
        scanShells(radius, 1, predicate).firstOrNull()

    suspend fun findBlocksFast(blockId: Identifier, maxCount: Int = 64, radius: Int = 128): List<BlockPos> {
        if (!BuiltInRegistries.BLOCK.containsKey(blockId)) return emptyList()
        // baritone scans whole chunk columns, so small radii use shell search
        if (radius > EXACT_SCAN_RADIUS && worldScanner != null && baritone != null) {
            try {
                return onMainThread {
                    val center = client.player?.blockPosition() ?: return@onMainThread emptyList()
                    val lookup = BlockOptionalMetaLookup(BuiltInRegistries.BLOCK.getValue(blockId))
                    worldScanner.scanChunkRadius(baritone.playerContext, lookup, BARITONE_SCAN_CAP, -1, (radius + 15) / 16)
                        .filter { it.distSqr(center) <= radius.toDouble() * radius }
                        .sortedBy { it.distSqr(center) }
                        .take(maxCount)
                }
            } catch (e: Exception) {
                logger.debug("Baritone scan failed, falling back: ${e.message}")
            }
        }
        return scanShells(radius, maxCount) { BuiltInRegistries.BLOCK.getKey(it.block) == blockId }
    }

    private fun scanShells(radius: Int, maxCount: Int, predicate: (BlockState) -> Boolean): List<BlockPos> {
        val world = client.level ?: return emptyList()
        val center = client.player?.blockPosition() ?: return emptyList()
        val mutable = BlockPos.MutableBlockPos()
        return searchShells(radius, maxCount) { x, y, z ->
            predicate(world.getBlockState(mutable.set(center.x + x, center.y + y, center.z + z)))
        }.map { (x, y, z) -> center.offset(x, y, z) }
    }

    fun getSurface(center: BlockPos, radius: Int): List<SurfacePoint> {
        val world = client.level ?: return emptyList()
        val result = mutableListOf<SurfacePoint>()
        val mutable = BlockPos.MutableBlockPos()
        val topY = center.y + 24
        val bottomY = maxOf(center.y - 48, world.minY)

        for (dx in -radius..radius) {
            for (dz in -radius..radius) {
                val x = center.x + dx
                val z = center.z + dz
                for (y in topY downTo bottomY) {
                    mutable.set(x, y, z)
                    val state = world.getBlockState(mutable)
                    if (state.isAir) continue
                    // skip non-solid clutter like plants and torches
                    if (state.fluidState.isEmpty && state.getCollisionShape(world, mutable).isEmpty) continue
                    result.add(SurfacePoint(dx, dz, y, BuiltInRegistries.BLOCK.getKey(state.block).path))
                    break
                }
            }
        }
        return result
    }

    fun getVolume(center: BlockPos, rXZ: Int, yDown: Int, yUp: Int, cap: Int = 6000): List<VolumePoint> {
        val world = client.level ?: return emptyList()
        val result = ArrayList<VolumePoint>()
        val m = BlockPos.MutableBlockPos()
        val nb = BlockPos.MutableBlockPos()

        fun opaqueAt(x: Int, y: Int, z: Int): Boolean {
            nb.set(x, y, z)
            return world.getBlockState(nb).isSolidRender
        }

        for (dx in -rXZ..rXZ) {
            for (dy in yDown..yUp) {
                for (dz in -rXZ..rXZ) {
                    val x = center.x + dx
                    val y = center.y + dy
                    val z = center.z + dz
                    m.set(x, y, z)
                    val state = world.getBlockState(m)
                    if (state.isAir) continue
                    val exposed = !opaqueAt(x + 1, y, z) || !opaqueAt(x - 1, y, z) ||
                        !opaqueAt(x, y + 1, z) || !opaqueAt(x, y - 1, z) ||
                        !opaqueAt(x, y, z + 1) || !opaqueAt(x, y, z - 1)
                    if (!exposed) continue
                    result.add(VolumePoint(dx, dy, dz, BuiltInRegistries.BLOCK.getKey(state.block).path))
                    if (result.size >= cap) return result
                }
            }
        }
        return result
    }

    fun getBiome(): String {
        val world = client.level ?: return "unknown"
        val player = client.player ?: return "unknown"
        // keep explicit nullable, neoforge marks unwrapKey() @Nullable
        val key: Optional<ResourceKey<Biome>>? = world.getBiome(player.blockPosition()).unwrapKey()
        return key?.map { it.identifier().path }?.orElse("unknown") ?: "unknown"
    }

    fun getTimeOfDay(): Long = client.level?.overworldClockTime ?: 0

    fun getTimeOfDayName(): String {
        val time = getTimeOfDay() % 24000
        return when {
            time < 6000 -> "morning"
            time < 12000 -> "day"
            time < 13000 -> "sunset"
            time < 23000 -> "night"
            else -> "sunrise"
        }
    }

    fun getWeather(): String {
        val world = client.level ?: return "clear"
        return when {
            world.isThundering -> "thunder"
            world.isRaining -> "rain"
            else -> "clear"
        }
    }

    fun getLightLevel(pos: BlockPos): Int = client.level?.getMaxLocalRawBrightness(pos) ?: 0

    private companion object {
        const val EXACT_SCAN_RADIUS = 24
        const val BARITONE_SCAN_CAP = 4096
    }
}
