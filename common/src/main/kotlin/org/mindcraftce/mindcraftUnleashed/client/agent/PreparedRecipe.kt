package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskRoutine
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus

/** One recipe chosen by the coordinator at dispatch. Never replay arbitrary model tool arguments. */
internal class PreparedRecipe private constructor(
    private val input: String, private val amount: Int, private val output: String
) {
    private val smelt = output == "iron_ingot"
    private val pick = output.endsWith("_pickaxe")
    val call = if (smelt) RoutineStep.Call("smelt", mapOf("item" to input, "count" to amount))
        else RoutineStep.Call("craft", mapOf("item" to output, "count" to 1))

    // A material collection goal reserves that material. Only continue on an
    // unambiguous production route where this recipe is a prerequisite or the goal.
    fun supports(route: SurvivalRoute): Boolean = when {
        route.fullSet -> true
        route.target == output -> !smelt || amount <= route.quantity
        output == "diamond_pickaxe" -> false
        route.target.startsWith("diamond") -> true
        route.target == "iron_pickaxe" -> true
        route.target in setOf("raw_iron", "iron_ingot") ->
            output == "stone_pickaxe" || (output == "furnace" && route.target == "iron_ingot")
        else -> false
    }

    fun ready(before: Map<String, Int>, now: Map<String, Int>): Boolean {
        val held = now.getOrDefault(input, 0)
        if (held < amount || held <= before.getOrDefault(input, 0)) return false
        if (smelt) return held - before.getOrDefault(input, 0) >= amount
        if (now.getOrDefault(output, 0) > 0) return false
        return !pick || now.getOrDefault("stick", 0) >= 2
    }

    fun verified(before: Map<String, Int>, now: Map<String, Int>): Boolean =
        now.getOrDefault(output, 0) - before.getOrDefault(output, 0) >= (if (smelt) amount else 1) &&
            before.getOrDefault(input, 0) - now.getOrDefault(input, 0) >= amount

    companion object {
        private val iron = Regex("""smelt ([1-9]|[12][0-9]|3[0-2]) raw_iron""")

        fun parse(text: String): PreparedRecipe? = when (val recipe = text.trim().lowercase()) {
            "craft stone_pickaxe" -> PreparedRecipe("cobblestone", 3, "stone_pickaxe")
            "craft iron_pickaxe" -> PreparedRecipe("iron_ingot", 3, "iron_pickaxe")
            "craft diamond_pickaxe" -> PreparedRecipe("diamond", 3, "diamond_pickaxe")
            "craft furnace" -> PreparedRecipe("cobblestone", 8, "furnace")
            else -> iron.matchEntire(recipe)?.let { PreparedRecipe("raw_iron", it.groupValues[1].toInt(), "iron_ingot") }
        }

        // Capture at assignment, never from a summary generated after the fact.
        fun stage(agent: Agent, assignment: TaskDirective, text: String) {
            val recipe = parse(text) ?: return
            val player = agent.client.player ?: return
            val level = agent.client.level ?: return
            val goal = agent.goalManager.getActiveGoal() ?: return
            val route = SurvivalRoute.parse(goal.description) ?: return
            if (!recipe.supports(route)) return
            if (!agent.privateAssists() || !agent.activeSurvivalHelper(requireDirective = false) ||
                goal.subGoals.isNotEmpty() || assignment.allowedTools != null) return

            fun stock(): Map<String, Int> {
                val counts = mutableMapOf<String, Int>()
                for ((slot, stack) in player.inventory.nonEmptyStacks()) {
                    val id = stack.itemId
                    if (slot in 0..35 && id.namespace == "minecraft")
                        counts[id.path] = counts.getOrDefault(id.path, 0) + stack.count
                }
                return counts
            }

            val initial = stock()
            fun needed(items: Map<String, Int>) = route.fullSet ||
                items.getOrDefault(route.target, 0) + (if (recipe.smelt && route.target == recipe.output) recipe.amount else 1) <= route.quantity
            val generation = agent.brain.currentGeneration()
            fun current() = generation == agent.brain.currentGeneration() && agent.privateAssists() &&
                agent.activeSurvivalHelper(requireDirective = false, approvedAction = true) &&
                agent.client.level === level && agent.client.player === player &&
                agent.goalManager.getActiveGoal() === goal && goal.subGoals.isEmpty() && !agent.taskLoop.stopRequested

            fun safe() = current() && !agent.actionBusy && !agent.modeRunner.isRunning && !agent.navigation.isPathing &&
                agent.client.currentScreen() == null && player.containerMenu === player.inventoryMenu &&
                player.inventoryMenu.carried.isEmpty && player.inventory.freeSlot >= 0 && !player.isUsingItem &&
                player.health >= 14f && player.foodData.foodLevel >= 8 && !player.isOnFire && !player.isInLava &&
                player.onGround() && ShelterTool.nearestHostile(agent) == null

            agent.brain.prepareStep { claim ->
                onMainThread {
                    val ended = agent.lastDirective
                    if (agent.currentDirective != null || ended?.directive !== assignment || ended.outcome != "done" ||
                        !safe() || BrainEventBus.isPaused.get()) return@onMainThread false
                    val materials = stock()
                    if (!needed(materials) || !recipe.ready(initial, materials) || !claim()) return@onMainThread false
                    val task = TaskDirective(text.trim(), "Verify the result in inventory.", modelId = assignment.modelId)
                    agent.submitRoutine(task) { next ->
                        var issued = false
                        fun ready() = safe() && agent.currentDirective === next && stock() == materials
                        TaskRoutine(next, goal.id, recheck = {
                            onMainThread { if (ready()) null else "World, supplies or safety changed before approval." }
                        }) {
                            onMainThread {
                                when {
                                    !current() || agent.currentDirective !== next -> RoutineStep.Blocked("Assignment changed.")
                                    issued && recipe.verified(materials, stock()) -> RoutineStep.Done("Verified ${recipe.output} in inventory.")
                                    issued -> RoutineStep.Blocked("Could not verify the materials and output for $text.")
                                    !ready() -> RoutineStep.Blocked("Recheck safety and materials before $text.")
                                    else -> recipe.call.also { issued = true }
                                }
                            }
                        }
                    }
                    true
                }
            }
        }
    }
}
