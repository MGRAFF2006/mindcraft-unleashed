package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.agent.modes.EquipGearMode
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call

/** Recheck live equipment after every action. The caller verifies space, chest access and table reach. */
internal object RecoveryKit {
    data class State(
        val bag: Map<String, Int>, val hand: String, val offhand: String, val worn: Set<String>,
        val armor: Int, val supplies: Map<String, Int>
    )

    private val tiers = listOf("stone", "copper", "iron", "diamond", "netherite")
    private val rare = setOf("diamond", "netherite", "turtle")
    private val weapons = tiers.flatMap { listOf("${it}_sword", "${it}_axe") }
    private val picks = tiers.map { "${it}_pickaxe" }
    private val armorSlots = mapOf("chestplate" to "chest", "leggings" to "legs", "helmet" to "head", "boots" to "feet")
    private val materials = mapOf(
        "stone" to listOf("cobblestone", "cobbled_deepslate", "blackstone"),
        "copper" to listOf("copper_ingot"),
        "iron" to listOf("iron_ingot")
    )

    private fun Map<String, Int>.has(item: String) = getOrDefault(item, 0) > 0
    private fun withdraw(item: String, count: Int) =
        Call("container", mapOf("action" to "withdraw", "item" to item, "count" to count))

    fun next(state: State, combat: Boolean, digging: Boolean): RoutineStep? {
        val held = state.hand.takeIf { state.bag.has(it) }
        val weapon = combat && held !in weapons
        val protection = combat && state.armor < 8 && state.offhand != "shield"
        val pick = digging && picks.none { state.bag.has(it) }
        val selectPick = digging && !combat && held !in picks
        if (!weapon && !protection && !pick && !selectPick) return null

        // Use gear already carried before opening storage. Leave rare spares in the chest.
        for (stored in listOf(false, true)) {
            val source = if (stored) state.supplies else state.bag
            fun usable(item: String) = source.has(item) &&
                (!stored || item.substringBefore('_') !in rare)
            fun take(item: String, slot: String) = if (stored) withdraw(item, 1)
                else Call("equip", mapOf("item" to item, "slot" to slot))

            if (weapon) weapons.firstOrNull(::usable)?.let { return take(it, "hand") }
            if (protection) {
                if (state.offhand != "totem_of_undying" && usable("shield")) return take("shield", "offhand")
                for ((piece, slot) in armorSlots) {
                    if (slot == "chest" && "elytra" in state.worn) continue
                    val worn = state.worn.firstOrNull { it.endsWith("_$piece") }
                    if (worn?.startsWith("golden_") == true) continue // May be keeping piglins neutral.
                    val rank = EquipGearMode.tierRank(worn.orEmpty())
                    val upgrade = source.keys.filter { it.endsWith("_$piece") && usable(it) }
                        .sorted().maxByOrNull { EquipGearMode.tierRank(it) } ?: continue
                    if (EquipGearMode.tierRank(upgrade) > rank) return take(upgrade, slot)
                }
            }
            if (pick || selectPick) picks.firstOrNull(::usable)?.let { return take(it, "hand") }
        }
        return replacements(state, weapon, protection, pick)
    }

    private fun replacements(state: State, weapon: Boolean, shield: Boolean, pick: Boolean): RoutineStep {
        val missing = buildList {
            if (weapon) add("a stone or better sword or axe")
            if (shield) add("8 worn armor points or an offhand shield")
            if (pick) add("a stone or better pickaxe")
        }
        val blocked = RoutineStep.Blocked("Recovery needs ${missing.joinToString()}. " +
            "Stay safe and prepare the missing gear locally before returning for the drops.")
        if (shield && state.offhand == "totem_of_undying") return blocked

        // Reserve the entire shortfall before spending anything. The pick needs three of one
        // material, so allocate it before the two-unit sword. Never use diamonds for replacements.
        val planks = (state.bag.keys + state.supplies.keys).filter { it.endsWith("_planks") }.sorted()
        fun count(ids: List<String>) = ids.sumOf { state.bag.getOrDefault(it, 0) + state.supplies.getOrDefault(it, 0) }
        val needed = mutableMapOf<List<String>, Int>()
        if (shield) {
            needed[materials.getValue("iron")] = 1
            needed[planks] = 6
        }
        val sticks = (if (pick) 2 else 0) + (if (weapon) 1 else 0)
        if (sticks > 0) {
            if (count(listOf("stick")) >= sticks) needed[listOf("stick")] = sticks
            else needed[planks] = needed.getOrDefault(planks, 0) + 2 // One batch of sticks.
        }

        fun tool(type: String, amount: Int): String? {
            for ((tier, ids) in materials) {
                val total = needed.getOrDefault(ids, 0) + amount
                if (count(ids) < total) continue
                needed[ids] = total
                return "${tier}_$type"
            }
            return null
        }
        val pickaxe = if (pick) tool("pickaxe", 3) ?: return blocked else null
        val sword = if (weapon) tool("sword", 2) ?: return blocked else null
        if (needed.any { (ids, n) -> count(ids) < n }) return blocked
        for ((ids, n) in needed) {
            val deficit = n - ids.sumOf { state.bag.getOrDefault(it, 0) }
            if (deficit <= 0) continue
            val item = ids.first { state.supplies.has(it) }
            return withdraw(item, minOf(deficit, state.supplies.getValue(item)))
        }
        return Call("craft", mapOf("item" to (pickaxe ?: sword ?: "shield"), "count" to 1))
    }
}
