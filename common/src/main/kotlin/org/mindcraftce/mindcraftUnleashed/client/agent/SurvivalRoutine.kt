package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.BlockTags
import net.minecraft.world.level.GameType
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.LavaBridge
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.StationPlacementGuard
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.brain.PlanStepTool
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskDirective
import org.mindcraftce.mindcraftUnleashed.core.agent.TaskRoutine
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode

/** Only a fresh operator assignment can start a routine. Retasking drops its pending advice. */
internal class SurvivalRoutine private constructor(
    private val agent: Agent, private val route: SurvivalRoute, private val goalId: String
) {
    companion object {
        private fun eligible(agent: Agent) = with(agent) {
            config.behavior.fastMacros && config.behavior.agentMode == AgentMode.HELPER &&
                client.singleplayerServer?.isPublished == false && client.gameMode?.playerMode == GameType.SURVIVAL &&
                currentDimension() == WorldPos.OVERWORLD && !disconnected && !recoveryInFlight
        }

        internal fun foodBlocker(food: Int): String? =
            if (food < 8) "Food is $food/20. Recover food and eat before continuing." else null

        // Keep the existing worker handoff for missing supplies. No automatic action is safe at low food.
        internal fun checkSupplies(next: RoutineStep, food: Int, canEat: Boolean, y: Int): RoutineStep {
            val warning = foodBlocker(food) ?: return next
            if (next is RoutineStep.Done || next is RoutineStep.Blocked) return next
            if (next !is RoutineStep.ContinueWithWorker || food <= 0) return RoutineStep.Blocked(warning)
            val action = when {
                canEat -> "Check for danger and eat available food when safe."
                y < 0 -> "No suitable food on hand. If safe, ascend in stages with goToYLevel before searching for livestock or crops."
                else -> "No suitable food on hand. Look for nearby livestock or crops when safe."
            }
            return RoutineStep.ContinueWithWorker(
                "At handoff, food was $food/20. Recheck now. If still low, recover food first. $action " +
                    "Verify hunger improved. If recovery is unsafe, use taskBlocked. " +
                    "Resume the equipment task only after recovery. ${next.briefing}"
            )
        }

        internal fun checkSpace(action: String, freeSlot: Int): String? =
            if (action == "mine" && freeSlot < 0) "Inventory full. Make room safely before mining." else null

        fun start(agent: Agent, message: String): Boolean {
            val route = SurvivalRoute.parse(message) ?: return false
            val goal = agent.goalManager.getActiveGoal() ?: return false
            if (goal.description != message || goal.subGoals.isNotEmpty() || !eligible(agent)) return false
            val run = SurvivalRoutine(agent, route, goal.id)
            val objective = if (route.fullSet) "Assemble enchanted diamond equipment" else "Obtain ${route.quantity} ${route.target}"
            agent.submitRoutine(TaskDirective(objective, message)) { directive ->
                // Reserve one checkpoint only. A worker handoff, correction or stop revokes it.
                agent.brain.prepareStep(directive, budget = true) { claim ->
                    onMainThread {
                        if (!agent.taskLoop.ownsRoutine(directive) || run.safetyCheck(directive) != null ||
                            !agent.activeSurvivalHelper() || agent.actionBusy || agent.modeRunner.isRunning ||
                            agent.client.currentScreen() != null || goal.subGoals.isNotEmpty() ||
                            foodBlocker(run.player?.foodData?.foodLevel ?: 0) != null ||
                            ShelterTool.nearestHostile(agent) != null || !claim()) return@onMainThread false
                        agent.continueTask("Verified progress. Recheck inventory for the next planned step.")
                        true
                    }
                }
                run.bind(directive)
            }
            return true
        }
    }

    private val level = agent.client.level
    private val player = agent.client.player
    private val generation = agent.brain.currentGeneration()
    private var planning: Job? = null
    @Volatile private var advice: String? = null

    private fun safetyCheck(directive: TaskDirective): String? {
        if (!eligible(agent) || generation != agent.brain.currentGeneration() || level == null ||
            level !== agent.client.level || player == null || player !== agent.client.player || !player.isAlive ||
            agent.currentDirective !== directive || agent.goalManager.getActiveGoal()?.id != goalId)
            return "World, goal, player or automation settings changed. Reassess."
        if (player.health < 14 || player.isInLava || player.isOnFire ||
            player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.carried.isEmpty)
            return "Check health, food, danger and open menus before continuing."
        return null
    }

    private fun bind(directive: TaskDirective) = TaskRoutine(directive, goalId, close = { planning?.cancel() },
        advice = { advice }, canContinue = route::canContinue, recheck = { action ->
            onMainThread {
                safetyCheck(directive) ?: requireNotNull(player).let {
                    foodBlocker(it.foodData.foodLevel) ?: checkSpace(action, it.inventory.freeSlot)
                }
            }
        }) {
        onMainThread {
            safetyCheck(directive)?.let { return@onMainThread RoutineStep.Blocked(it) }
            val level = requireNotNull(level)
            val player = requireNotNull(player)
            val stacks = player.inventory.nonEmptyStacks()
            val counts = mutableMapOf<String, Int>()
            val gear = agent.botState.enchantedGear()
                ?: return@onMainThread RoutineStep.Blocked("Cannot verify equipment.")
            val enchanted = (gear.worn.values + gear.carried.filterNot { id ->
                id.endsWith("_helmet") || id.endsWith("_chestplate") || id.endsWith("_leggings") || id.endsWith("_boots")
            }).filter { it.startsWith("minecraft:") }.mapTo(mutableSetOf()) { it.substringAfter(':') }
            val worn = mutableSetOf<String>()
            for ((slot, stack) in stacks) {
                val id = stack.itemId
                if (id.namespace != "minecraft") continue
                counts[id.path] = counts.getOrDefault(id.path, 0) + stack.count
                if (slot in 36..39) worn += id.path
            }
            val log = if (counts.keys.none { it.endsWith("_pickaxe") || it.endsWith("_log") || it.endsWith("_planks") })
                agent.worldReader.findNearestBlockWhere(12) { it.`is`(BlockTags.LOGS) }?.let {
                    BuiltInRegistries.BLOCK.getKey(level.getBlockState(it).block).toString()
                        .takeIf { id -> id.startsWith("minecraft:") && id.endsWith("_log") }?.substringAfter(':')
                } else null
            val table = if (route.fullSet) agent.worldReader.findNearestBlock(
                Identifier.parse("enchanting_table"), StationPlacementGuard.RANGE
            )?.toShortString() else null
            val offhand = player.offhandItem.itemId.takeIf { it.namespace == "minecraft" }?.path
            val prepareLight = route.fullSet && agent.playerHabits.lightingEnabled(agent.config.behavior) &&
                agent.activeSurvivalHelper() &&
                player.inventory.freeSlot >= 0 && !player.isUsingItem && !player.isInWater &&
                player.onGround() && agent.client.currentScreen() == null && !agent.modeRunner.isRunning &&
                ShelterTool.nearestHostile(agent) == null
            val state = SurvivalRoute.State(counts, player.blockPosition().y, log, worn, enchanted, table,
                player.experienceLevel, offhand, prepareLight, (0..35).count { player.inventory.getItem(it).isEmpty }, agent.fairPlay)
            val step = route.next(state) { names -> LavaBridge.plan(agent, names)?.call() }
            val food = player.foodData.foodLevel
            val canEat = step is RoutineStep.ContinueWithWorker && foodBlocker(food) != null && agent.inventoryOps.findFood() != null
            val next = checkSupplies(step, food, canEat, state.y)
            if (next is RoutineStep.Call) {
                checkSpace(next.name, player.inventory.freeSlot)?.let { return@onMainThread RoutineStep.Blocked(it) }
                if (next.name == "mine" && next.args["block"].toString().contains("diamond_ore") &&
                    planning == null && route.fullSet) prepareNextMilestone(directive)
            }
            next
        }
    }

    // One read-only suggestion during a long operation. Never wait for it or execute its output.
    private fun prepareNextMilestone(directive: TaskDirective) {
        planning = agent.scope.launch {
            BrainEventBus.emit("milestone_planning")
            val suggestion = PlanStepTool.brief(agent,
                "While diamonds are being mined, prepare the first missing enchanting prerequisite after crafting the gear. " +
                    "Include one safe fallback if the ore route stalls.", "Survival only. Check actual inventory again before acting.")
            if (generation == agent.brain.currentGeneration() && agent.currentDirective === directive &&
                agent.goalManager.getActiveGoal()?.id == goalId) {
                advice = suggestion
                BrainEventBus.emit("milestone_ready", mapOf("advised" to (suggestion != null).toString()))
            }
        }
    }
}
