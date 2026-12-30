package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.world.idString

// The same survey drives preflight, the actual placement mask and the final verdict.
internal class BuildSurvey(
    val cells: List<BlockPos>,
    val material: Identifier,
    val have: Int,
    blockAt: (BlockPos) -> Identifier?,
    blocksAccess: (BlockPos) -> Boolean,
    visible: (BlockPos) -> Boolean = { true },
) {
    val missing = linkedSetOf<BlockPos>()
    val conflicts = linkedMapOf<BlockPos, String>()
    var unloaded: BlockPos? = null
        private set
    private var outOfSight = false
    var matched = 0
        private set

    init {
        for (pos in cells) {
            if (!visible(pos)) {
                outOfSight = true
                break
            }
            when (val id = blockAt(pos)) {
                null -> unloaded = pos
                material -> matched++
                AIR -> if (blocksAccess(pos)) conflicts[pos] = "container access" else missing.add(pos)
                else -> conflicts[pos] = idString(id)
            }
        }
    }

    val ready get() = !outOfSight && unloaded == null && missing.isNotEmpty() && have >= missing.size

    fun report(shape: String, origin: BlockPos): String {
        if (outOfSight) return "Blocker: Some build cells are out of sight. Move closer or work in smaller sections."
        val name = idString(material)
        val summary = "Verified $matched/${cells.size} $name for $shape at ${origin.xyz()}."
        if (matched == cells.size) return summary
        return buildString {
            append("Blocker: $summary ")
            unloaded?.let {
                append("Move closer to load ${it.xyz()} before building.")
                return@buildString
            }
            conflicts.entries.firstOrNull()?.let { (pos, reason) ->
                append("Preserved ${conflicts.size} occupied or protected cells including $reason at ${pos.xyz()}. Adjust the footprint. ")
            }
            if (missing.isEmpty()) return@buildString
            if (have < missing.size) {
                append("Have $have, short ${missing.size - have}. Use obtain(item=\"$name\",count=${missing.size}) or split the build. ")
            } else {
                append("${missing.size} open cells remain. Check reach and support at ${missing.first().xyz()}. ")
            }
            append("Resume with the same build and origin. Matching blocks are skipped.")
        }
    }

    private fun BlockPos.xyz() = "($x,$y,$z)"

    private companion object {
        val AIR = Identifier.parse("air")
    }
}
