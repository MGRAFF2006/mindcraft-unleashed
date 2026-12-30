package org.mindcraftce.mindcraftUnleashed.client.tools.impl.query

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.client.world.BlockStates
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import java.util.Locale

data class NetworkCell(
    val id: String,
    val props: Map<String, String> = emptyMap(),
    val hasBlockEntity: Boolean = false,
    val isAir: Boolean = false
)

data class NetworkNode(
    val x: Int,
    val y: Int,
    val z: Int,
    val id: String,
    val props: Map<String, String>,
    val hasBlockEntity: Boolean,
    val edges: List<String>,
    val distance: Int
)

data class NetworkWalkResult(
    val originX: Int,
    val originY: Int,
    val originZ: Int,
    val originId: String?,
    val nodes: List<NetworkNode>,
    val truncated: Boolean,
    val sameModOnly: Boolean,
    val maxNodes: Int
)

object InspectNetworkTool : Tool {
    override val name = "inspectNetwork"
    override val description = "Trace a connected machine, cable, pipe, conduit, or redstone network starting " +
        "at (x, y, z) using a bounded 6-neighbor BFS. Reports connected node coordinates, neighbor direction " +
        "edges (N/S/E/W/U/D), endpoints/machines, and unpowered/unlit diagnostic hints."
    override val parameters = listOf(
        ToolParameter("x", "integer", "Starting X coordinate"),
        ToolParameter("y", "integer", "Starting Y coordinate"),
        ToolParameter("z", "integer", "Starting Z coordinate"),
        ToolParameter("maxNodes", "integer", "Maximum connected blocks to trace (default 32, clamped 1..64)", required = false),
        ToolParameter("sameModOnly", "boolean", "If true, only follow blocks in the starting block's namespace (default false)", required = false)
    )
    override val isAction = false

    private const val DEFAULT_MAX_NODES = 32
    private const val MIN_NODES = 1
    private const val MAX_NODES = 64
    internal const val MAX_CHARS = 2800

    private val DIRECTIONS = listOf(
        Triple("N", 0, Pair(0, -1)),
        Triple("S", 0, Pair(0, 1)),
        Triple("E", 1, Pair(0, 0)),
        Triple("W", -1, Pair(0, 0)),
        Triple("U", 0, Pair(1, 0)),
        Triple("D", 0, Pair(-1, 0))
    )

    private val KEY_PROPS = listOf("facing", "lit", "powered", "power", "enabled", "active", "open", "axis", "mode")

    private val AIR_PATHS = setOf("air", "cave_air", "void_air")

    private val REDSTONE_PATHS = setOf(
        "redstone_wire", "redstone_torch", "redstone_wall_torch", "redstone_block",
        "repeater", "comparator", "lever", "observer", "piston", "sticky_piston",
        "dispenser", "dropper", "redstone_lamp", "target", "daylight_detector",
        "tripwire_hook", "sculk_sensor", "calibrated_sculk_sensor", "copper_bulb",
        "note_block", "crafter", "hopper", "detector_rail", "activator_rail", "lightning_rod"
    )

    private val CONDUIT_AND_MACHINE_WORDS = setOf(
        "cable", "pipe", "wire", "duct", "tube", "shaft", "conduit", "belt", "hopper",
        "gear", "cog", "cogwheel", "pump", "valve", "bus", "fluid", "energy", "power", "storage",
        "tank", "chest", "barrel", "crafter", "furnace", "generator", "battery",
        "smoker", "brewing", "capacitor", "transformer", "dynamo",
        "reactor", "turbine", "crusher", "macerator", "compressor", "smelter", "boiler",
        "extractor", "inserter", "relay", "transporter", "terminal", "interface",
        "controller", "drive", "importer", "exporter", "chute", "funnel", "depot",
        "basin", "press", "mixer", "mill", "motor", "clutch", "gearbox", "distributor",
        "splitter", "router", "sorter", "charger", "cell", "accumulator", "buffer",
        "reservoir", "drum", "combiner", "enricher", "infuser", "pulverizer", "redstone"
    )

    private val NON_NETWORK_WORDS = setOf(
        "ore", "planks", "log", "wood", "leaves", "stairs", "slab", "wall", "fence",
        "brick", "bricks", "stone", "cobblestone", "deepslate", "glass", "wool", "carpet",
        "sapling", "coral", "stem", "bush", "flower", "grass", "dirt", "sand", "gravel", "terracotta"
    )

    private val NETWORK_PROP_KEYS = setOf("facing", "axis", "powered", "lit", "north", "south", "east", "west", "up", "down", "enabled", "active")

    private val ENDPOINT_WORDS = setOf(
        "chest", "barrel", "tank", "drum", "storage", "crafter", "furnace", "smoker",
        "generator", "battery", "reactor", "turbine", "crusher",
        "macerator", "compressor", "smelter", "boiler", "dynamo", "capacitor",
        "terminal", "interface", "controller", "drive", "press", "mixer", "mill",
        "pump", "hopper", "dispenser", "dropper", "piston", "lamp"
    )

    private val DECOR_BLOCK_ENTITIES = setOf(
        "sign", "hanging_sign", "banner", "skull", "head", "bed", "flower_pot", "decorated_pot"
    )

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val (x, y, z) = args.coordsArg() ?: return "Invalid coordinates (need integer x, y, z)"
        val maxNodes = (args.intArg("maxNodes") ?: DEFAULT_MAX_NODES).coerceIn(MIN_NODES, MAX_NODES)
        val sameModOnly = args.boolArg("sameModOnly")

        val walk = onMainThread {
            val level = agent.client.level ?: return@onMainThread null
            val pos = BlockPos.MutableBlockPos()
            pos.set(x, y, z)
            if (!agent.worldReader.canSee(pos)) return@onMainThread "hidden"
            if (!level.isLoaded(pos)) return@onMainThread "unloaded"
            walkNetwork(x, y, z, maxNodes, sameModOnly) { cx, cy, cz ->
                pos.set(cx, cy, cz)
                if (!agent.worldReader.canSee(pos) || !level.isLoaded(pos)) return@walkNetwork null
                val state = level.getBlockState(pos)
                if (state.isAir) return@walkNetwork NetworkCell("air", isAir = true)
                val id = idString(BuiltInRegistries.BLOCK.getKey(state.block))
                val hasBe = state.hasBlockEntity()
                NetworkCell(id = id, props = BlockStates.properties(state), hasBlockEntity = hasBe, isAir = false)
            }
        } ?: return "Not connected"

        if (walk == "hidden") return "($x, $y, $z) is out of sight"
        if (walk == "unloaded") return "($x, $y, $z) is not loaded"
        return formatNetwork(walk as NetworkWalkResult)
    }

    internal fun walkNetwork(
        startX: Int,
        startY: Int,
        startZ: Int,
        maxNodes: Int = DEFAULT_MAX_NODES,
        sameModOnly: Boolean = false,
        readCell: (Int, Int, Int) -> NetworkCell?
    ): NetworkWalkResult {
        val cap = maxNodes.coerceIn(MIN_NODES, MAX_NODES)
        val startCell = readCell(startX, startY, startZ)
        if (startCell == null || isAirCell(startCell)) {
            return NetworkWalkResult(startX, startY, startZ, null, emptyList(), truncated = false, sameModOnly = sameModOnly, maxNodes = cap)
        }
        if (!isNetworkBlock(startCell)) {
            return NetworkWalkResult(startX, startY, startZ, startCell.id, emptyList(), truncated = false, sameModOnly = sameModOnly, maxNodes = cap)
        }

        val originNs = namespaceOf(startCell.id)
        val startCoord = Triple(startX, startY, startZ)
        val visited = LinkedHashMap<Triple<Int, Int, Int>, Pair<NetworkCell, Int>>()
        val truncatedFrontier = HashSet<Triple<Int, Int, Int>>()
        val queue = ArrayDeque<Triple<Int, Int, Int>>()

        visited[startCoord] = startCell to 0
        queue.addLast(startCoord)
        var truncated = false

        while (queue.isNotEmpty()) {
            val curCoord = queue.removeFirst()
            val (curCell, curDist) = visited[curCoord]!!
            val curNs = namespaceOf(curCell.id)

            for ((_, dx, dyDz) in DIRECTIONS) {
                val nx = curCoord.first + dx
                val ny = curCoord.second + dyDz.first
                val nz = curCoord.third + dyDz.second
                val nextCoord = Triple(nx, ny, nz)
                if (nextCoord in visited) continue

                val nextCell = readCell(nx, ny, nz) ?: continue
                if (!qualifiesNeighbor(nextCell, originNs, curNs, sameModOnly)) continue

                if (visited.size >= cap) {
                    truncated = true
                    truncatedFrontier += curCoord
                    continue
                }
                visited[nextCoord] = nextCell to (curDist + 1)
                queue.addLast(nextCoord)
            }
        }

        val nodes = visited.entries.map { (coord, cellAndDist) ->
            val (cell, dist) = cellAndDist
            val edges = DIRECTIONS.mapNotNull { (label, dx, dyDz) ->
                val nb = Triple(coord.first + dx, coord.second + dyDz.first, coord.third + dyDz.second)
                if (nb in visited) label else null
            }.let { list -> if (coord in truncatedFrontier) list + "..." else list }
            NetworkNode(
                x = coord.first,
                y = coord.second,
                z = coord.third,
                id = cell.id,
                props = cell.props,
                hasBlockEntity = cell.hasBlockEntity,
                edges = edges,
                distance = dist
            )
        }

        return NetworkWalkResult(
            originX = startX,
            originY = startY,
            originZ = startZ,
            originId = startCell.id,
            nodes = nodes,
            truncated = truncated,
            sameModOnly = sameModOnly,
            maxNodes = cap
        )
    }

    internal fun formatNetwork(result: NetworkWalkResult, maxChars: Int = MAX_CHARS): String {
        val originId = result.originId
            ?: return "(${result.originX}, ${result.originY}, ${result.originZ}) is air or unloaded; point inspectNetwork at a machine, cable, pipe, or redstone block."
        if (result.nodes.isEmpty()) {
            return "(${result.originX}, ${result.originY}, ${result.originZ}) ${displayId(originId)} is not a machine, cable, pipe, or redstone component."
        }

        val sb = StringBuilder()
        val modeTag = if (result.sameModOnly) " [sameModOnly]" else ""
        val capTag = if (result.truncated) " (capped at ${result.maxNodes}; more connected blocks exist)" else ""
        sb.appendLine("Network from (${result.originX}, ${result.originY}, ${result.originZ}) ${displayId(originId)}: ${result.nodes.size} node(s)$modeTag$capTag")

        val endpoints = result.nodes.filter { node ->
            val atFrontier = "..." in node.edges
            node.hasBlockEntity || isEndpointId(node.id) || (!atFrontier && node.edges.size <= 1)
        }
        if (endpoints.isNotEmpty()) {
            val summary = endpoints.take(12).joinToString("; ") { n ->
                "${displayId(n.id)} (${n.x}, ${n.y}, ${n.z})"
            }
            val extra = if (endpoints.size > 12) " (+${endpoints.size - 12} more)" else ""
            sb.appendLine("Endpoints/machines: $summary$extra")
        }

        val diagnostics = result.nodes.mapNotNull { node ->
            val flags = diagnosticFlags(node.props)
            if (flags.isEmpty()) null
            else "${displayId(node.id)} (${node.x}, ${node.y}, ${node.z}) [${flags.joinToString(", ")}]"
        }
        if (diagnostics.isNotEmpty()) {
            val shown = diagnostics.take(8).joinToString("; ")
            val extra = if (diagnostics.size > 8) " (+${diagnostics.size - 8} more)" else ""
            sb.appendLine("Diagnostics (unpowered/unlit): $shown$extra")
        }

        sb.appendLine("Nodes:")
        var shownNodes = 0
        val reserve = 48
        for (node in result.nodes) {
            val edgeStr = if (node.edges.isEmpty()) "none" else node.edges.joinToString("/")
            val beTag = if (node.hasBlockEntity) " [be]" else ""
            val props = compactProps(node.props)
            val propTag = if (props.isNotEmpty()) " [$props]" else ""
            val line = "  (${node.x}, ${node.y}, ${node.z}) ${displayId(node.id)} [d=${node.distance}, edges=$edgeStr]$beTag$propTag"
            if (shownNodes > 0 && sb.length + line.length + reserve > maxChars) break
            sb.appendLine(line)
            shownNodes++
        }

        val remaining = result.nodes.size - shownNodes
        if (remaining > 0) {
            sb.append("... (+$remaining more nodes)")
        }
        return sb.toString().trimEnd()
    }

    internal fun qualifiesNeighbor(
        cell: NetworkCell,
        originNamespace: String,
        currentNamespace: String,
        sameModOnly: Boolean
    ): Boolean {
        if (isAirCell(cell)) return false
        val cellNs = namespaceOf(cell.id)
        if (sameModOnly) {
            return cellNs == originNamespace && isNetworkBlock(cell)
        }
        if (cellNs != "minecraft" && (cellNs == originNamespace || cellNs == currentNamespace)) {
            return isNetworkBlock(cell)
        }
        return isNetworkBlock(cell)
    }

    internal fun isNetworkBlock(cell: NetworkCell): Boolean {
        if (isAirCell(cell)) return false
        val ns = namespaceOf(cell.id)
        val path = pathOf(cell.id)
        if (cell.hasBlockEntity && !isDecorBlockEntityPath(path)) return true
        if (path in REDSTONE_PATHS || path.endsWith("_button")) return true
        val words = path.split('_').filter { it.isNotEmpty() }
        if (words.any { it in NON_NETWORK_WORDS }) return false
        if (words.any { it in CONDUIT_AND_MACHINE_WORDS }) return true
        return ns != "minecraft" && cell.props.keys.any { it in NETWORK_PROP_KEYS }
    }

    private fun isAirCell(cell: NetworkCell): Boolean =
        cell.isAir || pathOf(cell.id) in AIR_PATHS

    private fun namespaceOf(id: String): String {
        val lower = id.lowercase(Locale.ROOT)
        return if (':' in lower) lower.substringBefore(':') else "minecraft"
    }

    private fun pathOf(id: String): String =
        id.lowercase(Locale.ROOT).substringAfter(':', id.lowercase(Locale.ROOT))

    private fun displayId(id: String): String =
        if (id.startsWith("minecraft:")) id.substringAfter(':') else id

    private fun isDecorBlockEntityPath(path: String): Boolean =
        DECOR_BLOCK_ENTITIES.any { path == it || path.endsWith("_$it") }

    private fun isEndpointId(id: String): Boolean {
        val words = pathOf(id).split('_').filter { it.isNotEmpty() }
        if (words.any { it in NON_NETWORK_WORDS }) return false
        return words.any { it in ENDPOINT_WORDS }
    }

    private fun diagnosticFlags(props: Map<String, String>): List<String> = buildList {
        if (props["powered"]?.equals("false", ignoreCase = true) == true) add("powered=false")
        if (props["lit"]?.equals("false", ignoreCase = true) == true) add("lit=false")
        if (props["enabled"]?.equals("false", ignoreCase = true) == true) add("enabled=false")
        if (props["active"]?.equals("false", ignoreCase = true) == true) add("active=false")
        if (props["power"] == "0") add("power=0")
    }

    private fun compactProps(props: Map<String, String>): String {
        if (props.isEmpty()) return ""
        return KEY_PROPS.mapNotNull { k -> props[k]?.let { "$k=$it" } }.joinToString(", ")
    }
}
