package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.agent.modes.EquipGearMode
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call

/** Recheck live equipment after every action. The caller verifies space, and chest access. */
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

        val missing = buildList {
            if (weapon) add("a stone or better sword or axe")
            if (protection) add("8 worn armor points or an offhand shield")
            if (pick) add("a stone or better pickaxe")
        }
        return RoutineStep.Blocked("Recovery needs ${missing.joinToString()}. " +
            "Stay safe and prepare the missing gear locally before returning for the drops.")
    }
}
