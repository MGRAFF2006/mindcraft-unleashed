package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import baritone.api.schematic.ISchematic
import baritone.api.schematic.SubstituteSchematic
import net.minecraft.world.level.block.Block
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.core.BlockPos
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.Schematics
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter

object BuildTool : Tool {
    override val name = "build"
    override val description =
        "Build a structure with Baritone (it handles placement order, scaffolding and reach). " +
        "shape: box (solid), walls (4 sides, no roof/floor), shell (hollow box), floor (flat platform), " +
        "cylinder (round tower), staircase (rising steps), or file (load a .schematic/.litematic from " +
        "mindcraft/schematics). Give 'material' (a block, like 'oak_planks') and size via width/height/length " +
        "(cylinder uses width as diameter; staircase uses height as the number of steps). Origin defaults to " +
        "where you stand (the structure's NW-bottom corner); pass x/y/z to place it elsewhere. " +
        "Checks materials first and reports any shortfall."
    override val parameters = listOf(
        ToolParameter("shape", "string", "What to build",
            enum = listOf("box", "walls", "shell", "floor", "cylinder", "staircase", "file")),
        ToolParameter("material", "string", "Block to build with, like 'cobblestone' (not needed for shape=file)", required = false),
        ToolParameter("width", "integer", "Width in blocks (also the diameter for cylinder)", required = false),
        ToolParameter("height", "integer", "Height in blocks (number of steps for staircase; ignored for floor)", required = false),
        ToolParameter("length", "integer", "Length/depth in blocks (ignored for cylinder/staircase)", required = false),
        ToolParameter("hollow", "boolean", "For cylinder: hollow tube instead of solid (default false)", required = false),
        ToolParameter("file", "string", "Schematic file name in mindcraft/schematics (for shape=file)", required = false),
        ToolParameter("x", "integer", "Origin X (NW-bottom corner); defaults to your position", required = false),
        ToolParameter("y", "integer", "Origin Y; defaults to your position", required = false),
        ToolParameter("z", "integer", "Origin Z; defaults to your position", required = false),
    )
    override val isAction = true
    override val timeoutMs = 600_000L

    private const val MAX_DIM = 64
    private const val MAX_VOLUME = 60_000

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val player = agent.client.player ?: return "Not connected"
        if (!agent.navigation.isAvailable) return "Building requires Baritone"

        val shape = args.stringArg("shape")?.lowercase()?.trim()
            ?: return "No shape specified (box/walls/shell/floor/cylinder/staircase/file)"

        fun dim(key: String, default: Int) = (args.intArg(key) ?: default).coerceIn(1, MAX_DIM)
        val origin = BlockPos(
            args.intArg("x") ?: player.blockPosition().x,
            args.intArg("y") ?: player.blockPosition().y,
            args.intArg("z") ?: player.blockPosition().z,
        )

        if (shape == "file") return buildFromFile(agent, args, origin)

        val materialName = args.stringArg("material")?.takeIf { it.isNotBlank() }
            ?: return "shape=$shape needs a 'material' block to build with"
        val state = runCatching { Schematics.blockState(materialName) }.getOrNull()
            ?: return "'$materialName' is not a placeable block. Use a solid block like cobblestone or oak_planks."

        val width = dim("width", 3)
        val height = dim("height", 3)
        val length = dim("length", 3)

        val schematic: ISchematic = when (shape) {
            "box" -> Schematics.box(width, height, length, state)
            "walls" -> Schematics.walls(width, height, length, state)
            "shell" -> Schematics.shell(width, height, length, state)
            "floor" -> Schematics.floor(width, length, state)
            "cylinder" -> Schematics.cylinder(width, height, state, filled = !args.boolArg("hollow"))
            "staircase" -> Schematics.staircase(width, height, state)
            else -> return "Unknown shape '$shape'. Use box/walls/shell/floor/cylinder/staircase/file."
        }

        val volume = schematic.widthX() * schematic.heightY() * schematic.lengthZ()
        if (volume > MAX_VOLUME) return "That build is too large ($volume cells; max $MAX_VOLUME). Make it smaller."

        if (onMainThread { agent.activeSurvivalHelper() && agent.config.behavior.fastMacros }) {
            return SurvivalBuild.run(agent, shape, origin, schematic, state)
        }

        val placeable = agent.navigation.approxPlaceable()
        val required = Schematics.requiredMaterials(schematic, placeable)
        val materialBlock = state.block
        val need = required[materialBlock] ?: required.values.sum()
        val have = countBlock(agent, materialBlock)

        var toBuild = schematic
        var substituteNote = ""
        if (have < need) {
            val alts = placeable.map { it.block }.distinct()
                .filter { it != materialBlock && countBlock(agent, it) > 0 }
            val totalAvail = have + alts.sumOf { countBlock(agent, it) }
            if (totalAvail < need) {
                return "Not enough material to build the $shape: it needs $need ${materialName}, you have $have" +
                    (if (alts.isEmpty()) "" else " (and ${totalAvail - have} other placeable blocks)") +
                    ". Gather ${need - totalAvail} more, or build something smaller."
            }
            toBuild = SubstituteSchematic(schematic, mapOf(materialBlock to (listOf(materialBlock) + alts)))
            substituteNote = " (short on $materialName, falling back to other blocks for the rest)"
        }

        val box = (0 until schematic.widthX()).flatMap { x -> (0 until schematic.heightY()).flatMap { y ->
            (0 until schematic.lengthZ()).map { z -> origin.offset(x, y, z) } } }
        val wasAir = agent.client.level?.let { w -> box.filter { w.getBlockState(it).isAir } }.orEmpty()
        val result = agent.navigation.buildSchematic("$shape:$materialName", toBuild, origin)
        // what the build filled counts as the bot's own (PlacedBlocks), same as single placements
        wasAir.forEach { agent.blockInteraction.notePlaced(it) }
        return describe(result, shape, origin, schematic) + substituteNote
    }

    private suspend fun buildFromFile(agent: Agent, args: Map<String, Any?>, origin: BlockPos): String {
        val fileName = args.stringArg("file")?.takeIf { it.isNotBlank() }
            ?: return "shape=file needs a 'file' name (a .schematic/.litematic in mindcraft/schematics)"
        val dir = agent.dataDir.resolve("schematics")
        val candidates = buildList {
            add(dir.resolve(fileName))
            if (!fileName.endsWith(".schematic") && !fileName.endsWith(".litematic")) {
                add(dir.resolve("$fileName.schematic"))
                add(dir.resolve("$fileName.litematic"))
            }
        }
        val file = candidates.map { it.toFile() }.firstOrNull { it.isFile }
            ?: return "No schematic file '$fileName' in ${dir}. Drop a .schematic/.litematic there first."

        val result = agent.navigation.buildFile(file.nameWithoutExtension, file, origin)
        return when (result) {
            PathResult.SUCCESS -> "Built ${file.name} at (${origin.x}, ${origin.y}, ${origin.z})."
            PathResult.FAILED -> "Couldn't build ${file.name}: the file failed to load, or the build couldn't " +
                "be placed (missing materials, or blocked terrain). Check the file and the spot."
            PathResult.TIMEOUT -> "Building ${file.name} stalled with no progress (likely out of materials or boxed in)."
            PathResult.CANCELLED, PathResult.TOO_FAR -> "Build of ${file.name} was interrupted."
            PathResult.NO_BARITONE -> "Building requires Baritone."
        }
    }

    private fun describe(result: PathResult, shape: String, origin: BlockPos, s: ISchematic): String {
        val dims = "${s.widthX()}x${s.heightY()}x${s.lengthZ()}"
        val at = "(${origin.x}, ${origin.y}, ${origin.z})"
        return when (result) {
            PathResult.SUCCESS -> "Built the $dims $shape at $at."
            PathResult.TIMEOUT -> "Blocker: the $shape build stalled with no progress (likely out of materials " +
                "or unable to reach a layer). Built what it could near $at."
            PathResult.FAILED -> "Blocker: couldn't build the $shape at $at: Baritone couldn't place it " +
                "(no room, can't reach, or placement disabled)."
            PathResult.CANCELLED, PathResult.TOO_FAR -> "The $shape build was interrupted."
            PathResult.NO_BARITONE -> "Building requires Baritone."
        }
    }

    private fun countBlock(agent: Agent, block: Block): Int = agent.inventoryOps.countItem(BuiltInRegistries.ITEM.getKey(block.asItem()))
}
