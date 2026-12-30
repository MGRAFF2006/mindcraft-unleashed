package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.chunk.status.ChunkStatus
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.sqrt

enum class BlockCategory {
    MODDED, MACHINE, CONTAINER, WORKSTATION, ACCESS, FLUID, HAZARD, OTHER
}

data class ScannedBlock(
    val x: Int,
    val y: Int,
    val z: Int,
    val id: String,
    val props: Map<String, String> = emptyMap(),
    val category: BlockCategory = BlockCategory.OTHER,
    val hasBlockEntity: Boolean = false
) {
    val namespace: String get() = if (':' in id) id.substringBefore(':') else "minecraft"
    val path: String get() = id.substringAfter(':', id)
    val fullId: String get() = if (':' in id) id else "minecraft:$id"
    val displayId: String get() = if (id.startsWith("minecraft:")) path else id
    val isModded: Boolean get() = ':' in id && !id.startsWith("minecraft:")
}

data class ScanClearance(
    val groundId: String,
    val feetId: String,
    val headId: String,
    val overheadAir: Int,
    val openSky: Boolean,
    val dropoffs: List<String> = emptyList(),
    val nearVoid: Boolean = false
)

object ScanAreaTool : Tool {
    override val name = "scanArea"
    override val description = "Scan a local cube around the bot for notable blocks (modded blocks, machines, " +
        "containers, workstations, doors/portals, fluids, hazards) with exact coordinates, key blockstate " +
        "properties, standing/overhead clearance, and immediate dropoff/hazard notes."
    override val parameters = listOf(
        ToolParameter("radius", "integer", "Scan radius in blocks (default 6, clamped 2..12)", required = false),
        ToolParameter(
            "filter",
            "string",
            "Filter: 'all' (default notable blocks), 'modded', 'machines', 'containers', 'fluids', or a block/namespace substring",
            required = false
        )
    )
    override val isAction = false

    private const val DEFAULT_RADIUS = 6
    private const val MIN_RADIUS = 2
    private const val MAX_RADIUS = 12
    internal const val MAX_ENTRIES = 40
    internal const val MAX_CHARS = 2500

    private val KEY_PROPS = listOf("facing", "lit", "powered", "open", "waterlogged", "axis", "half", "level")

    private val HAZARD_PATHS = setOf(
        "lava", "fire", "soul_fire", "magma_block", "campfire", "soul_campfire",
        "cactus", "sweet_berry_bush", "wither_rose", "powder_snow"
    )

    private val FLUID_PATHS = setOf("water", "lava")

    private val CONTAINER_WORDS = setOf(
        "chest", "barrel", "shulker", "hopper", "dispenser", "dropper",
        "crate", "drawer", "storage", "tank", "drum", "reservoir", "silo", "vault", "locker", "bin"
    )

    private val WORKSTATION_PATHS = setOf(
        "crafting_table", "furnace", "blast_furnace", "smoker", "smithing_table", "anvil",
        "chipped_anvil", "damaged_anvil", "enchanting_table", "brewing_stand", "stonecutter",
        "loom", "cartography_table", "grindstone", "fletching_table", "composter", "cauldron",
        "water_cauldron", "lava_cauldron", "powder_snow_cauldron", "beacon", "conduit",
        "respawn_anchor", "lodestone", "lectern", "jukebox", "crafter"
    )

    private val MACHINE_WORDS = setOf(
        "furnace", "smoker", "crafter", "generator", "reactor", "turbine", "crusher", "macerator",
        "compressor", "smelter", "boiler", "dynamo", "battery", "capacitor", "transformer", "charger",
        "pump", "miner", "quarry", "harvester", "press", "mixer", "mill", "motor", "engine",
        "cable", "pipe", "wire", "duct", "tube", "shaft", "conduit", "belt", "gear", "cog",
        "valve", "bus", "terminal", "interface", "controller", "drive", "importer", "exporter",
        "relay", "transporter", "cell", "machine", "processor", "assembler", "fabricator", "refinery",
        "combiner", "enricher", "infuser", "pulverizer", "centrifuge", "electrolyzer"
    )

    private val NON_MACHINE_WORDS = setOf(
        "coral", "ore", "log", "planks", "wood", "leaves", "stem", "bush", "sapling", "flower", "mushroom"
    )

    private val DECOR_BLOCK_ENTITIES = setOf(
        "sign", "hanging_sign", "banner", "skull", "head", "bed", "flower_pot", "decorated_pot",
        "brushable_block", "suspicious_sand", "suspicious_gravel", "bell", "spawner", "beehive", "bee_nest"
    )

    private val ACCESS_SUFFIXES = listOf("_door", "_trapdoor", "_fence_gate", "_bed")
    private val ACCESS_PATHS = setOf("nether_portal", "end_portal", "end_portal_frame", "end_gateway", "ladder", "scaffolding")
    private val STANDARD_FILTERS = setOf("", "all", "modded", "machines", "containers", "fluids")

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val radius = (args.intArg("radius") ?: DEFAULT_RADIUS).coerceIn(MIN_RADIUS, MAX_RADIUS)
        val filter = args.stringArg("filter")?.trim()?.takeIf { it.isNotEmpty() } ?: "all"
        val normFilter = filter.lowercase(Locale.ROOT)
        val standardFilter = normFilter in STANDARD_FILTERS
        val snapshot = onMainThread {
            val player = agent.client.player ?: return@onMainThread null
            val level = agent.client.level ?: return@onMainThread null
            val origin = player.blockPosition()
            val visible = if (agent.fairPlay) agent.worldReader.visibleBlocks() else null
            val facing = player.direction.name.lowercase(Locale.ROOT)
            val blocks = mutableListOf<ScannedBlock>()
            val pos = BlockPos.MutableBlockPos()
            val minY = level.minY
            val maxY = level.maxY
            val yStart = (origin.y - radius).coerceAtLeast(minY)
            val yEnd = (origin.y + radius).coerceAtMost(maxY)
            val minX = origin.x - radius
            val maxX = origin.x + radius
            val minZ = origin.z - radius
            val maxZ = origin.z + radius
            val idCache = IdentityHashMap<Block, String>()
            val catCache = IdentityHashMap<Block, BlockCategory>()

            for (cx in (minX shr 4)..(maxX shr 4)) {
                val xFrom = maxOf(minX, cx shl 4)
                val xTo = minOf(maxX, (cx shl 4) + 15)
                for (cz in (minZ shr 4)..(maxZ shr 4)) {
                    val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue
                    val zFrom = maxOf(minZ, cz shl 4)
                    val zTo = minOf(maxZ, (cz shl 4) + 15)
                    for (x in xFrom..xTo) {
                        for (z in zFrom..zTo) {
                            for (y in yStart..yEnd) {
                                pos.set(x, y, z)
                                val state = if (visible == null) chunk.getBlockState(pos) else visible[pos] ?: continue
                                if (state.isAir) continue
                                val block = state.block
                                val idStr = idCache.getOrPut(block) { idString(BuiltInRegistries.BLOCK.getKey(block)) }
                                val hasFluid = !state.fluidState.isEmpty
                                val hasBe = state.hasBlockEntity()
                                val category = if (!hasFluid) {
                                    catCache.getOrPut(block) { classifyBlock(idStr, hasBlockEntity = hasBe, isFluid = false) }
                                } else {
                                    val isFluid = state.getCollisionShape(level, pos).isEmpty
                                    classifyBlock(idStr, hasBlockEntity = hasBe, isFluid = isFluid)
                                }
                                val hazard = category == BlockCategory.HAZARD
                                val keep = when {
                                    hazard -> true
                                    !standardFilter -> {
                                        val lowerId = idStr.lowercase(Locale.ROOT)
                                        normFilter in lowerId || (':' !in lowerId && normFilter in "minecraft:$lowerId")
                                    }
                                    normFilter == "all" -> category != BlockCategory.OTHER || hasBe
                                    normFilter == "modded" -> ':' in idStr && !idStr.startsWith("minecraft:")
                                    normFilter == "machines" -> category == BlockCategory.MACHINE || (hasBe && !isContainerPath(idStr.substringAfter(':', idStr).lowercase(Locale.ROOT)) && !isDecorBlockEntityPath(idStr.substringAfter(':', idStr).lowercase(Locale.ROOT)))
                                    normFilter == "containers" -> category == BlockCategory.CONTAINER
                                    normFilter == "fluids" -> category == BlockCategory.FLUID || hasFluid
                                    else -> category != BlockCategory.OTHER
                                }
                                if (!keep) continue
                                val wantProps = !hazard || normFilter == "all" || normFilter == "fluids" ||
                                    (!standardFilter && normFilter in idStr.lowercase(Locale.ROOT))
                                val props = if (wantProps) BlockStates.properties(state) else emptyMap()
                                blocks += ScannedBlock(
                                    x = x,
                                    y = y,
                                    z = z,
                                    id = idStr,
                                    props = props,
                                    category = category,
                                    hasBlockEntity = hasBe
                                )
                            }
                        }
                    }
                }
            }

            fun blockLabelAt(x: Int, y: Int, z: Int): String {
                if (y < minY) return "void"
                pos.set(x, y, z)
                if (!agent.worldReader.canSee(pos)) return "out of sight"
                if (!level.isLoaded(pos)) return "unloaded"
                val st = level.getBlockState(pos)
                if (st.isAir) return "air"
                return idString(BuiltInRegistries.BLOCK.getKey(st.block))
            }

            var overheadAir = 0
            val overheadCheckTop = radius.coerceAtLeast(6)
            for (dy in 2..overheadCheckTop) {
                pos.set(origin.x, origin.y + dy, origin.z)
                if (!agent.worldReader.canSee(pos) || !level.isLoaded(pos)) break
                val st = level.getBlockState(pos)
                if (st.isAir || (st.fluidState.isEmpty && st.getCollisionShape(level, pos).isEmpty)) overheadAir++
                else break
            }
            val openSky = overheadAir >= (overheadCheckTop - 1) && level.canSeeSky(origin.above())

            val dropoffs = mutableListOf<String>()
            val cardinals = listOf(
                "north" to (0 to -1),
                "south" to (0 to 1),
                "east" to (1 to 0),
                "west" to (-1 to 0)
            )
            for ((dirName, delta) in cardinals) {
                val nx = origin.x + delta.first
                val nz = origin.z + delta.second
                var airDepth = 0
                var hitVoidOrLava = false
                for (drop in 0..5) {
                    val ny = origin.y - 1 - drop
                    if (ny < minY) {
                        hitVoidOrLava = true
                        break
                    }
                    pos.set(nx, ny, nz)
                    if (!agent.worldReader.canSee(pos) || !level.isLoaded(pos)) break
                    val st = level.getBlockState(pos)
                    val path = BuiltInRegistries.BLOCK.getKey(st.block).path
                    if (path == "lava") {
                        hitVoidOrLava = true
                        airDepth++
                        break
                    }
                    if (st.isAir || (st.fluidState.isEmpty && st.getCollisionShape(level, pos).isEmpty)) {
                        airDepth++
                    } else {
                        break
                    }
                }
                if (airDepth >= 4 || hitVoidOrLava) {
                    val tail = if (hitVoidOrLava) "+m/hazard" else "+m"
                    dropoffs += "$dirName (${airDepth}$tail)"
                }
            }
            val groundId = blockLabelAt(origin.x, origin.y - 1, origin.z)
            val nearVoid = origin.y <= minY + 2 && (groundId == "air" || groundId == "void")

            val clearance = ScanClearance(
                groundId = groundId,
                feetId = blockLabelAt(origin.x, origin.y, origin.z),
                headId = blockLabelAt(origin.x, origin.y + 1, origin.z),
                overheadAir = overheadAir,
                openSky = openSky,
                dropoffs = dropoffs,
                nearVoid = nearVoid
            )
            Triple(Triple(origin.x, origin.y, origin.z), facing, clearance to blocks)
        } ?: return "Not connected"

        val (coords, facing, data) = snapshot
        val (ox, oy, oz) = coords
        val (clearance, blocks) = data
        val scan = formatScan(ox, oy, oz, facing, radius, filter, blocks, clearance)
        return if (agent.fairPlay) "Visible blocks only. $scan" else scan
    }

    internal fun classifyBlock(id: String, hasBlockEntity: Boolean, isFluid: Boolean = false): BlockCategory {
        val lower = id.lowercase(Locale.ROOT)
        val modded = ':' in lower && !lower.startsWith("minecraft:")
        val path = lower.substringAfter(':', lower)
        return when {
            path in HAZARD_PATHS -> BlockCategory.HAZARD
            isFluid || isFluidPath(path) -> BlockCategory.FLUID
            isContainerPath(path) -> BlockCategory.CONTAINER
            !modded && path in WORKSTATION_PATHS -> BlockCategory.WORKSTATION
            !modded && isAccessPath(path) -> BlockCategory.ACCESS
            hasBlockEntity && !isDecorBlockEntityPath(path) -> BlockCategory.MACHINE
            modded && isMachinePath(path) -> BlockCategory.MACHINE
            modded -> BlockCategory.MODDED
            path in WORKSTATION_PATHS -> BlockCategory.WORKSTATION
            isAccessPath(path) -> BlockCategory.ACCESS
            isMachinePath(path) -> BlockCategory.MACHINE
            else -> BlockCategory.OTHER
        }
    }

    internal fun formatScan(
        originX: Int,
        originY: Int,
        originZ: Int,
        facing: String,
        radius: Int,
        filter: String = "all",
        blocks: List<ScannedBlock>,
        clearance: ScanClearance? = null,
        maxEntries: Int = MAX_ENTRIES,
        maxChars: Int = MAX_CHARS
    ): String {
        val normFilter = filter.trim().lowercase(Locale.ROOT).ifEmpty { "all" }
        val sortedAll = blocks.sortedWith(
            compareBy<ScannedBlock> { distSq(it, originX, originY, originZ) }
                .thenBy { it.y }
                .thenBy { it.x }
                .thenBy { it.z }
                .thenBy { it.id }
        )

        val matched = sortedAll.filter { matchesFilter(it, normFilter) }
        val hazards = sortedAll.filter { isHazard(it) }.take(4)

        val header = buildString {
            appendLine("Scan around ($originX, $originY, $originZ) facing $facing (radius=$radius, filter=$normFilter):")
            clearance?.let { c ->
                val overhead = if (c.openSky) "open sky" else "${c.overheadAir}m air above head"
                appendLine("Clearance: ground=${c.groundId}, feet=${c.feetId}, head=${c.headId}, overhead=$overhead")
            }
            val hazardParts = buildList {
                for (h in hazards) {
                    val d = sqrt(distSq(h, originX, originY, originZ).toDouble()).fixed(1)
                    add("${h.displayId} at (${h.x}, ${h.y}, ${h.z}) ${d}m")
                }
                if (clearance != null && clearance.dropoffs.isNotEmpty()) {
                    add("dropoff: ${clearance.dropoffs.joinToString(", ")}")
                }
                if (clearance?.nearVoid == true) {
                    add("void below standing position")
                }
            }
            if (hazardParts.isNotEmpty()) {
                appendLine("Hazards: ${hazardParts.joinToString("; ")}")
            }
        }

        if (matched.isEmpty()) {
            return (header + "No matching blocks found within radius $radius.").trimEnd()
        }

        val sb = StringBuilder(header)
        sb.appendLine("Notable blocks (${matched.size} matched, nearest first):")
        var shown = 0
        val cap = maxEntries.coerceAtLeast(1)
        val reserveForFooter = 48

        for (b in matched) {
            if (shown >= cap) break
            val line = formatBlockLine(b, originX, originY, originZ)
            if (shown > 0 && sb.length + line.length + reserveForFooter > maxChars) break
            sb.appendLine(line)
            shown++
        }

        val remaining = matched.size - shown
        if (remaining > 0) {
            sb.append("... (+$remaining more)")
        }
        return sb.toString().trimEnd()
    }

    private fun formatBlockLine(b: ScannedBlock, ox: Int, oy: Int, oz: Int): String {
        val dist = sqrt(distSq(b, ox, oy, oz).toDouble()).fixed(1)
        val props = compactProps(b.props)
        val beTag = if (b.hasBlockEntity) " [be]" else ""
        val propTag = if (props.isNotEmpty()) " [$props]" else ""
        return "  (${b.x}, ${b.y}, ${b.z}) ${dist}m ${b.displayId}$beTag$propTag"
    }

    private fun compactProps(props: Map<String, String>): String {
        if (props.isEmpty()) return ""
        return KEY_PROPS.mapNotNull { key ->
            val v = props[key] ?: return@mapNotNull null
            if (key == "waterlogged" && v.equals("false", ignoreCase = true)) return@mapNotNull null
            "$key=$v"
        }.joinToString(", ")
    }

    private fun matchesFilter(b: ScannedBlock, normFilter: String): Boolean {
        val path = b.path.lowercase(Locale.ROOT)
        return when (normFilter) {
            "all" -> b.category != BlockCategory.OTHER || b.isModded || b.hasBlockEntity
            "modded" -> b.isModded
            "machines" -> b.category == BlockCategory.MACHINE ||
                (b.hasBlockEntity && !isContainerPath(path) && !isDecorBlockEntityPath(path)) ||
                isMachinePath(path)
            "containers" -> b.category == BlockCategory.CONTAINER || isContainerPath(path)
            "fluids" -> b.category == BlockCategory.FLUID || isFluidPath(path) || b.props["waterlogged"] == "true"
            else -> normFilter in b.fullId.lowercase(Locale.ROOT) || normFilter in b.displayId.lowercase(Locale.ROOT)
        }
    }

    private fun isStandardFilter(filter: String): Boolean =
        filter.trim().lowercase(Locale.ROOT) in STANDARD_FILTERS

    private fun isHazard(b: ScannedBlock): Boolean =
        b.category == BlockCategory.HAZARD || b.path.lowercase(Locale.ROOT) in HAZARD_PATHS

    private fun isFluidPath(path: String): Boolean =
        path in FLUID_PATHS || path.endsWith("_fluid") || path.startsWith("flowing_")

    private fun pathWords(path: String): List<String> = path.split('_').filter { it.isNotEmpty() }

    private fun isContainerPath(path: String): Boolean {
        val words = pathWords(path)
        if (words.any { it in NON_MACHINE_WORDS }) return false
        return words.any { it in CONTAINER_WORDS }
    }

    private fun isMachinePath(path: String): Boolean {
        val words = pathWords(path)
        if (words.any { it in NON_MACHINE_WORDS }) return false
        return words.any { it in MACHINE_WORDS }
    }

    private fun isDecorBlockEntityPath(path: String): Boolean =
        DECOR_BLOCK_ENTITIES.any { path == it || path.endsWith("_$it") }

    private fun isAccessPath(path: String): Boolean =
        path in ACCESS_PATHS || ACCESS_SUFFIXES.any { path.endsWith(it) }

    private fun distSq(b: ScannedBlock, ox: Int, oy: Int, oz: Int): Int {
        val dx = b.x - ox
        val dy = b.y - oy
        val dz = b.z - oz
        return dx * dx + dy * dy + dz * dz
    }
}
