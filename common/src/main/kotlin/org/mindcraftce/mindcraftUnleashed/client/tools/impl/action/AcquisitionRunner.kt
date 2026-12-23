package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftStep
import org.mindcraftce.mindcraftUnleashed.client.world.idString

// A nested tool chain can consume wood, leave spare sticks, or collect another
// ingredient on the way to an ore vein. Re-plan after every action.
internal suspend fun runAcquisition(
    target: Identifier,
    count: Int,
    held: (Identifier) -> Int,
    plan: (Int) -> CraftPlanner.Plan,
    acquire: suspend (Identifier, Int, List<CraftStep>) -> String?,
    craft: suspend (Int) -> String?
): String? {
    val attempts = mutableMapOf<Identifier, Int>()
    while (true) {
        val have = held(target)
        val need = count - have
        if (need <= 0) return null
        when (val next = plan(need)) {
            is CraftPlanner.Plan.Ready -> {
                craft(need)?.let { return it }
                if (held(target) <= have) return "crafted ${idString(target)} but collected none, check inventory space"
            }
            is CraftPlanner.Plan.Insufficient -> {
                // Pick up wood for handles before descending for ore.
                val (item, missing) = next.missing.entries.firstOrNull { it.key.path.endsWith("_log") }
                    ?: next.missing.entries.first()
                val tried = attempts.getOrDefault(item, 0)
                if (tried >= 5) return "still missing $missing ${idString(item)} after $tried attempts"
                attempts[item] = tried + 1
                val pending = if (item == target) next.steps else next.steps + CraftStep(target, need)
                val before = held(item)
                acquire(item, missing, pending)?.let { return it }
                if (held(item) <= before) return "collected no ${idString(item)}, still missing $missing"
            }
        }
    }
}

// Making the prerequisite pickaxes can consume the sticks the outer recipe counted on.
internal suspend fun prepareDiamondHandles(
    material: Identifier,
    target: CraftStep?,
    plan: suspend (Identifier, Int) -> CraftPlanner.Plan,
    gather: suspend (Identifier, Int) -> String?
): String? {
    if (material != Identifier.parse("diamond") || target?.item != Identifier.parse("diamond_pickaxe")) return null
    suspend fun missingWood() = (plan(target.item, target.count) as? CraftPlanner.Plan.Insufficient)
        ?.missing?.entries?.firstOrNull { it.key.namespace == Identifier.DEFAULT_NAMESPACE && it.key.path.endsWith("_log") }

    val (wood, count) = missingWood() ?: return null
    gather(wood, count)?.let { return it }
    val missing = missingWood() ?: return null
    return "Still missing ${missing.value} ${idString(missing.key)} for ${idString(target.item)} before mining diamonds."
}
