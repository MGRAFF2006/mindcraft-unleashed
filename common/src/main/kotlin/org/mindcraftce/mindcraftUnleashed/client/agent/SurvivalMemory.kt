package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.FileJson
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos

/** Opportunistic observations have their own eviction budget. Never displace a named waypoint or note. */
internal class SurvivalMemory {
    @Serializable
    private data class Observation(val pos: WorldPos, val id: String, val atMs: Long, val gained: Int = 0)

    // The baseline is session-only. Loading a save or changing goals cannot manufacture a gain.
    internal data class Sample(
        val goalId: String, val tick: Int, val pos: WorldPos, val inventory: Map<String, Int>?
    )

    private var previous: Sample? = null
    private val observations = mutableListOf<Observation>()

    val isEmpty: Boolean
        @Synchronized get() = observations.isEmpty()

    @Synchronized fun suspendSampling() {
        previous = null
    }

    @Synchronized fun due(goalId: String, tick: Int, pos: WorldPos, sampling: Boolean): Boolean {
        val last = previous ?: return true
        return last.goalId != goalId || !last.pos.sameDimension(pos) || (last.inventory != null) != sampling ||
            tick - last.tick !in 0 until 20
    }

    @Synchronized
    fun observe(
        sample: Sample,
        blocks: Map<String, WorldPos>,
        nowMs: Long = System.currentTimeMillis(),
        missing: (WorldPos, String) -> Boolean
    ) {
        // Only transient evidence ages out while the game is closed. Keep landmarks until contradicted.
        observations.removeAll { (it.gained > 0 || it.id in HAZARDS) && nowMs - it.atMs > DAY_MS }
        observations.removeAll { it.gained == 0 && it.pos.sameDimension(sample.pos) && missing(it.pos, it.id) }
        blocks.forEach { (id, pos) -> remember(Observation(pos, id, nowMs)) }
        val last = previous
        if (last?.inventory != null && sample.inventory != null &&
            sample.goalId == last.goalId && sample.tick - last.tick in 1..40 &&
            sample.pos.sameDimension(last.pos) && sample.pos.distSqr(last.pos) <= 16 * 16) {
            for ((id, count) in sample.inventory) {
                val gain = count - (last.inventory[id] ?: 0)
                if (gain > 0) remember(Observation(sample.pos, id, nowMs, gain))
            }
        }
        previous = sample
    }

    private fun remember(entry: Observation) {
        val block = entry.gained == 0
        if (entry.gained < 0 || entry.id.length > 64 || !ID.matches(entry.id) || block && !interesting(entry.id)) return
        observations.removeAll {
            it.id == entry.id && (it.gained == 0) == block && it.pos.sameDimension(entry.pos) &&
                it.pos.distSqr(entry.pos) <= 12 * 12
        }
        observations.add(entry)
        val cap = if (block) 80 else 24
        if (observations.count { (it.gained == 0) == block } > cap)
            observations.removeAt(observations.indexOfFirst { (it.gained == 0) == block })
    }

    @Synchronized
    fun recall(goalId: String, pos: WorldPos, query: String): String {
        val last = previous ?: return ""
        if (last.goalId != goalId || !last.pos.sameDimension(pos)) return ""
        val terms = query.take(2048).lowercase().split(WORDS).filter { it.length >= 3 }.toMutableSet()
        if ("wood" in terms || "planks" in terms) terms.add("log")
        if ("food" in terms) terms.addAll(listOf("wheat", "carrots", "potatoes"))
        val here = observations.asReversed().filter { it.pos.sameDimension(pos) }
        val relevance = here.map { it.id }.toSet().associateWith { id ->
            id.split(WORDS).count { word -> word.length >= 3 && (word in terms || "${word}s" in terms) }
        }
        val blocks = here.filter { it.gained == 0 }
            .sortedWith(compareBy<Observation> { it.id !in HAZARDS || it.pos.distSqr(pos) > 24 * 24 }
                .thenByDescending { relevance[it.id] }.thenBy { it.pos.distSqr(pos) })
            .distinctBy { it.id }.take(5)
        val gains = here.filter { it.gained > 0 }.sortedByDescending { relevance[it.id] }.distinctBy { it.id }.take(2)
        if (blocks.isEmpty() && gains.isEmpty()) return ""
        return buildString {
            append("Past observations in this dimension. Check live conditions first.")
            if (blocks.isNotEmpty()) append("\nSeen: " + blocks.joinToString { "${it.id} ${it.pos.shortText()}" })
            if (gains.isNotEmpty()) append("\nInventory rose near " +
                gains.joinToString { "${it.pos.shortText()} +${it.gained} ${it.id}" })
        }
    }

    @Synchronized fun toJson() = JsonArray(observations.map { FileJson.encodeToJsonElement(Observation.serializer(), it) })

    @Synchronized fun load(entries: JsonArray?) {
        previous = null
        observations.clear()
        entries?.forEach { elem ->
            runCatching { FileJson.decodeFromJsonElement(Observation.serializer(), elem) }.getOrNull()?.let(::remember)
        }
    }

    companion object {
        private const val DAY_MS = 86_400_000L
        private val WORDS = Regex("[^a-z0-9]+")
        private val ID = Regex("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]{1,48}")
        private val HAZARDS = setOf("lava", "magma_block", "spawner", "sculk_shrieker")
        private val SITES = setOf("crafting_table", "furnace", "blast_furnace", "smithing_table", "enchanting_table",
            "bookshelf", "anvil", "chest", "barrel", "nether_portal", "obsidian", "ancient_debris", "sugar_cane",
            "wheat", "carrots", "potatoes")
        fun interesting(id: String) = id in HAZARDS || id in SITES ||
            id.endsWith("_log") || id.endsWith("_ore") || id.endsWith("_bed")
    }
}

// Main thread only. Inspect the local loaded area once a second and keep one exposed example per type.
internal fun Agent.observeSurvival() {
    val memory = if (fairPlay) sightMemory else memoryBank.survival
    if (!activeSurvivalHelper(requireDirective = false)) return memory.suspendSampling()
    val goal = goalManager.getActiveGoal() ?: return memory.suspendSampling()
    val player = client.player ?: return memory.suspendSampling()
    val level = client.level ?: return memory.suspendSampling()
    val feet = player.blockPosition()
    val pos = WorldPos(feet.x, feet.y, feet.z, level.dimension().identifier().toString()).normalized()
    // A coordinator can recall sites when resuming a saved goal before assigning a worker.
    val sampling = currentDirective != null && player.containerMenu === player.inventoryMenu &&
        player.inventoryMenu.carried.isEmpty
    if (!memory.due(goal.id, player.tickCount, pos, sampling)) return
    val blocks = if (sampling) nearbySites(feet, pos) else emptyMap()
    val inventory = if (sampling) InventorySnapshot.take(player).mapKeys { idString(it.key) } else null
    memory.observe(SurvivalMemory.Sample(goal.id, player.tickCount, pos, inventory), blocks) { site, id ->
        val p = BlockPos(site.x, site.y, site.z)
        level.hasChunkAt(p) && worldReader.canSee(p) && idString(BuiltInRegistries.BLOCK.getKey(level.getBlockState(p).block)) != id
    }
}

private fun Agent.nearbySites(feet: BlockPos, pos: WorldPos): Map<String, WorldPos> {
    val level = client.level ?: return emptyMap()
    val blocks = mutableMapOf<String, WorldPos>()
    for (p in BlockPos.betweenClosed(feet.offset(-4, -3, -4), feet.offset(4, 3, 4))) {
        if (!level.hasChunkAt(p)) continue
        val state = level.getBlockState(p)
        if (state.isAir) continue
        val id = idString(BuiltInRegistries.BLOCK.getKey(state.block))
        if (!SurvivalMemory.interesting(id) || !worldReader.canSee(p)) continue
        val found = WorldPos(p.x, p.y, p.z, pos.dimension)
        if (blocks[id]?.let { it.distSqr(pos) <= found.distSqr(pos) } == true) continue
        if (Direction.entries.any { face -> p.relative(face).let { level.hasChunkAt(it) && level.isEmptyBlock(it) } })
            blocks[id] = found
    }
    return blocks
}

// Called for each dynamic worker state and coordinator pulse, independently of conversation history.
internal fun Agent.promptMemory(compact: Boolean = true): String {
    val pos = currentWorldPos()
    val observations = if (fairPlay) sightMemory else memoryBank.survival
    val notes = if (compact) memoryBank.toCompactText(pos) else memoryBank.toText(pos)
    val saved = if (fairPlay) "$SIGHT_GUIDE\n$notes" else notes
    if (disconnected || pos == null || observations.isEmpty) return saved
    val goal = goalManager.getActiveGoal() ?: return saved
    val query = listOfNotNull(currentDirective?.objective, goal.description).joinToString(" ")
    val dimension = client.level?.dimension()?.identifier() ?: return saved
    val observed = observations.recall(goal.id, pos.copy(dimension = dimension.toString()), query)
    return listOf(saved, observed).filter { it.isNotBlank() }.joinToString("\n")
}


// Dynamic state, shared by worker and coordinator. These are search strategies, never ore coordinates.
private const val SIGHT_GUIDE = "Fair play: scans only show what you can see within 32 blocks. " +
    "No sighting means unknown. Change viewpoint or explore toward a shoreline for cane, grassland for animals, forest for logs. " +
    "Bring food, torches and a spare pick. Try iron near Y=16, diamonds near -58 and lapis near 0. " +
    "Mine follows visible ore or tries a short horizontal tunnel at depth. If empty, move sideways and try a parallel branch. " +
    "Check actual drops. Never dig straight down."
