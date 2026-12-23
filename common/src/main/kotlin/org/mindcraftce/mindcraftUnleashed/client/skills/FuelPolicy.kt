package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.resources.Identifier
import kotlin.math.ceil

// picks furnace fuel, converting logs to planks (6 smelts vs 1.5 raw)
// skips lava buckets so fluid/obsidian chains keep them
object FuelPolicy {

    // A furnace can access the hotbar and backpack only. Vanilla fuel rules are keyed by path.
    internal fun available(stacks: List<Triple<Int, Identifier, Int>>): Map<String, Int> {
        val totals = mutableMapOf<String, Int>()
        for ((slot, id, count) in stacks) {
            if (slot in 0 until 36 && id.namespace == "minecraft") totals.merge(id.path, count, Int::plus)
        }
        return totals
    }

    internal fun inputBatch(stacks: List<Triple<Int, Identifier, Int>>, input: Identifier, requested: Int): Int {
        val available = stacks.sumOf { (slot, id, count) ->
            if (slot in 0 until 36 && id == input) count else 0
        }
        return requested.coerceIn(0, available)
    }

    data class Choice(
        val item: String,
        val count: Int,
        val craftPlanksFromLogs: Int = 0
    )

    internal val burnableLogs = listOf(
        "oak_log", "spruce_log", "birch_log", "jungle_log", "acacia_log",
        "dark_oak_log", "mangrove_log", "cherry_log", "pale_oak_log"
    )

    private val NON_FUEL_WOOD = setOf("crimson_planks", "warped_planks")

    private val EXPLICIT_ORDER = listOf("coal", "charcoal", "coal_block", "blaze_rod")

    // items smelted per unit (burn time / 200), 0 if excluded or not fuel
    fun burnValue(itemPath: String): Double = when {
        itemPath in NON_FUEL_WOOD -> 0.0
        itemPath == "coal" || itemPath == "charcoal" -> 8.0
        itemPath == "coal_block" -> 80.0
        itemPath == "blaze_rod" -> 12.0
        itemPath == "stick" -> 0.5
        itemPath == "bamboo" -> 0.25
        itemPath.endsWith("_planks") -> 1.5
        itemPath.endsWith("_log") || itemPath.endsWith("_wood") -> 1.5
        else -> 0.0
    }

    fun preferenceOrder(
        inventory: Map<String, Int>,
        reserved: Map<String, Int> = emptyMap()
    ): List<String> {
        fun avail(p: String) = (inventory[p] ?: 0) - (reserved[p] ?: 0)
        val present = inventory.keys.filter { avail(it) > 0 && burnValue(it) > 0.0 }
        val explicit = EXPLICIT_ORDER.filter { avail(it) > 0 }
        val planks = present.filter { it.endsWith("_planks") }.sorted()
        val kindling = listOf("stick", "bamboo").filter { avail(it) > 0 }
        val logs = present.filter { isLog(it) }.sorted()
        return explicit + planks + kindling + logs
    }

    fun choose(
        inventory: Map<String, Int>,
        smeltsNeeded: Int,
        reserved: Map<String, Int> = emptyMap(),
        convertLogs: Boolean = true
    ): Choice? {
        fun avail(p: String) = (inventory[p] ?: 0) - (reserved[p] ?: 0)
        val order = preferenceOrder(inventory, reserved)

        for (p in order) {
            if (convertLogs && isLog(p)) continue
            val value = burnValue(p)
            if (avail(p) * value >= smeltsNeeded) {
                return Choice(p, ceil(smeltsNeeded / value).toInt())
            }
        }

        order.firstOrNull { convertLogs && isLog(it) && avail(it) * 6.0 >= smeltsNeeded }?.let { log ->
            val logs = ceil(smeltsNeeded / 6.0).toInt()
            val planksToBurn = ceil(smeltsNeeded / 1.5).toInt().coerceAtMost(logs * 4)
            return Choice(plankFor(log), planksToBurn, craftPlanksFromLogs = logs)
        }

        var best: Choice? = null
        var bestTotal = 0.0
        for (p in order) {
            val a = avail(p)
            val (choice, total) = if (convertLogs && isLog(p)) {
                Choice(plankFor(p), a * 4, craftPlanksFromLogs = a) to a * 6.0
            } else {
                Choice(p, a) to a * burnValue(p)
            }
            if (total > bestTotal) {
                bestTotal = total
                best = choice
            }
        }
        return best.takeIf { bestTotal >= 1.0 }
    }

    // Use spare roots only when the normal fuel would leave part of the batch uncooked.
    internal fun openFurnaceFuel(
        inventory: Map<String, Int>, count: Int, reserved: Map<String, Int>, rootBurnTicks: Int,
    ): Choice? {
        val usual = choose(inventory, count, reserved, convertLogs = false)
        val covered = usual?.let { it.count * burnValue(it.item) } ?: 0.0
        if (rootBurnTicks <= 0 || covered >= count) return usual
        val spare = (inventory["mangrove_roots"] ?: 0) - (reserved["mangrove_roots"] ?: 0)
        val wholeSmelts = spare.toLong() * rootBurnTicks / 200
        if (wholeSmelts <= covered.toLong()) return usual
        val needed = ceil(minOf(count.toLong(), wholeSmelts) * 200.0 / rootBurnTicks).toInt()
        return Choice("mangrove_roots", needed)
    }

    private fun isLog(path: String) = path.endsWith("_log") || path.endsWith("_wood")

    private fun plankFor(log: String) =
        log.substringBeforeLast("_log").substringBeforeLast("_wood") + "_planks"
}
