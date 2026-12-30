package org.mindcraftce.mindcraftUnleashed.core.agent

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

enum class GoalStatus { ACTIVE, PAUSED, COMPLETED, FAILED }

sealed interface GoalTarget {
    data class InventoryItem(val itemId: String, val count: Int) : GoalTarget
    data class LocationReached(val x: Int?, val y: Int?, val z: Int?, val tolerance: Double = 3.0) : GoalTarget
}

@Serializable
data class Goal(
    val id: String = UUID.randomUUID().toString().take(8),
    val description: String,
    var priority: Int = 0,
    var status: GoalStatus = GoalStatus.ACTIVE,
    val subGoals: MutableList<Goal> = mutableListOf(),
    val progressLog: MutableList<String> = mutableListOf(),
    val createdAt: Long = System.currentTimeMillis(),
    var waitingOn: String? = null
)

class GoalManager {
    // External hosts without Minecraft inventory access retain manual goal completion.
    private val enchantedGear: (() -> EnchantedGear?)?

    constructor() { enchantedGear = null }

    internal constructor(readGear: () -> EnchantedGear?) { enchantedGear = readGear }

    private var inventory: InventoryGoals? = null
    internal constructor(readGear: () -> EnchantedGear?, items: InventoryGoals) : this(readGear) {
        inventory = items
    }

    private val goals = mutableListOf<Goal>()
    // Only the last delivered goal of this session can lose its result. Never restart it.
    private var delivered: Goal? = null

    private var checking: DeathHoldings? = null

    @Synchronized internal fun beginDeathCheck(counts: Map<String, Int>, gear: EnchantedGear?): Boolean {
        val items = inventory ?: return false
        val goal = getActiveGoal() ?: delivered?.takeIf { it.status == GoalStatus.COMPLETED } ?: return false
        val proof = checking?.takeIf { it.root === goal } ?: DeathHoldings(goal)
        proof.observe(items, counts, gear)
        checking = proof
        return true
    }

    @Synchronized internal fun checkingInventory(goal: Goal) = checking?.root === goal

    @Synchronized internal fun failedDelivery(): Goal? =
        delivered?.takeIf { it.status == GoalStatus.FAILED && getActiveGoal() == null }?.let(::deepCopyGoal)

    private fun Goal.lostItems() = status == GoalStatus.FAILED && waitingOn == REPLACEMENT

    // A completed trip can still contain a lost item. Surface that outstanding requirement
    // alongside the direct steps without reparenting it or changing the saved hierarchy.
    @Synchronized internal fun summarySteps(goal: Goal): List<Goal> = buildList {
        fun nested(parent: Goal) {
            for (child in parent.subGoals) {
                if (child.lostItems()) add(child)
                nested(child)
            }
        }
        for (step in goal.subGoals) {
            add(step)
            nested(step)
        }
    }

    internal fun inventoryProgress(goal: Goal, owned: Set<String>): String? {
        val gear = EnchantedGearGoal.parse(goal.description)
        if (gear != null) return enchantedGear?.invoke()?.let { gear.progress(it, owned) }
        val items = inventory ?: return null
        return items.target(goal.description)?.let(items::progress)
    }

    /** Reconcile only items actually lost at this death. Spending ingredients or banking
     * equipment before dying does not invalidate historical steps. No goal is resumed here. */
    @Synchronized internal fun afterDeath(counts: Map<String, Int>) {
        val proof = checking ?: return
        checking = null
        val items = inventory ?: return
        val root = proof.root
        if (getGoal(root.id) !== root) return
        val gear = enchantedGear?.invoke()
        fun visit(goal: Goal): Boolean {
            if (goal.status == GoalStatus.FAILED) return false
            val affected = proof.lost(goal, items, counts, gear)
            var changed = affected
            for (child in goal.subGoals) if (visit(child)) changed = true
            if (!changed) return false
            if (goal.status == GoalStatus.COMPLETED && affected) {
                goal.status = GoalStatus.FAILED
                goal.waitingOn = REPLACEMENT
                appendLog(goal, "Failed after death. Recover or replace the lost items.")
            } else if (goal.status == GoalStatus.ACTIVE) {
                appendLog(goal, "Items lost on death. Recheck inventory and recover or replace missing items.")
            }
            return true
        }
        visit(root)
    }

    @Volatile
    var lastProgressAtMs = 0L
        private set

    @Synchronized fun addGoal(description: String, priority: Int = 0): Goal {
        delivered = null
        val goal = Goal(description = description, priority = priority)
        goals.add(goal)
        goals.sortByDescending { it.priority }
        return goal
    }

    @Synchronized fun getActiveGoal(): Goal? {
        return goals.firstOrNull { it.status == GoalStatus.ACTIVE }
    }

    @Synchronized fun getAllGoals(): List<Goal> = goals.map(::deepCopyGoal)

    @Synchronized fun getGoal(id: String): Goal? {
        return findGoalRecursive(goals, id)
    }

    private fun deepCopyGoal(g: Goal): Goal = g.copy(
        subGoals = g.subGoals.mapTo(mutableListOf(), ::deepCopyGoal),
        progressLog = g.progressLog.toMutableList()
    )

    private fun findGoalRecursive(list: List<Goal>, id: String): Goal? {
        for (g in list) {
            if (g.id == id) return g
            findGoalRecursive(g.subGoals, id)?.let { return it }
        }
        return null
    }

    fun completeGoal(id: String): Boolean = tryCompleteGoal(id) == null

    // A parent also completes its unfinished descendants. Verify them before changing any status.
    private fun missingEquipment(goal: Goal): String? {
        if (enchantedGear == null) return null
        if (goal.status != GoalStatus.COMPLETED) {
            val items = inventory
            val target = items?.target(goal.description)
            // An intermediate gathering task may have spent its ingredients already.
            if (target != null && (goal.lostItems() || (items.enabled() && goals.any { it === goal })))
                items.missing(target)?.let { return it }
            val requirement = EnchantedGearGoal.parse(goal.description)
            if (requirement != null) requirement.missing(enchantedGear())?.let { return it }
        }
        return goal.subGoals.firstNotNullOfOrNull(::missingEquipment)
    }

    /** Returns the reason completion was refused, or null on success. */
    @Synchronized internal fun tryCompleteGoal(id: String): String? {
        val goal = getGoal(id) ?: return "Goal '$id' not found"
        if (checking != null && checking?.root === (getActiveGoal() ?: delivered))
            return "Error: Rechecking inventory after death."
        missingEquipment(goal)?.let { return "Error: Goal incomplete. $it" }
        if (goal === getActiveGoal()) {
            delivered = goal.takeIf { inventory?.target(it.description) != null || EnchantedGearGoal.parse(it.description) != null }
        }
        goal.status = GoalStatus.COMPLETED
        goal.waitingOn = null
        fun completeDescendants(children: List<Goal>) {
            for (child in children) {
                if (child.status == GoalStatus.ACTIVE || child.status == GoalStatus.PAUSED || child.lostItems()) {
                    child.status = GoalStatus.COMPLETED
                }
                child.waitingOn = null
                if (child.subGoals.isNotEmpty()) completeDescendants(child.subGoals)
            }
        }
        completeDescendants(goal.subGoals)
        return null
    }

    @Synchronized fun pauseGoal(id: String, waitingOn: String? = null, reason: String? = null): Boolean {
        val goal = getGoal(id) ?: return false
        if (goal.status == GoalStatus.COMPLETED || goal.status == GoalStatus.FAILED) return false
        goal.status = GoalStatus.PAUSED
        goal.waitingOn = waitingOn?.trim()?.takeIf { it.isNotEmpty() }
        val trimmedReason = reason?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedReason != null) {
            val waitPart = goal.waitingOn?.let { " [waiting on: $it]" }.orEmpty()
            appendLog(goal, "paused: $trimmedReason$waitPart")
        } else if (goal.waitingOn != null) {
            appendLog(goal, "paused [waiting on: ${goal.waitingOn}]")
        }
        return true
    }

    @Synchronized fun resumeGoal(id: String, note: String? = null): Boolean {
        val goal = getGoal(id) ?: return false
        if (goal.status != GoalStatus.PAUSED) return false
        delivered = null
        goal.status = GoalStatus.ACTIVE
        goal.waitingOn = null
        note?.trim()?.takeIf { it.isNotEmpty() }?.let { appendLog(goal, it) }
        return true
    }

    @Synchronized fun resumeWaitingOn(token: String, note: String? = null): List<Goal> {
        val cleaned = token.trim()
        if (cleaned.isEmpty()) return emptyList()
        val resumed = mutableListOf<Goal>()
        val trimmedNote = note?.trim()?.takeIf { it.isNotEmpty() }
        fun visit(list: List<Goal>) {
            for (g in list) {
                if (g.status == GoalStatus.COMPLETED || g.status == GoalStatus.FAILED) continue
                if (g.status == GoalStatus.PAUSED && matchesWaitingToken(g.waitingOn, cleaned)) {
                    g.status = GoalStatus.ACTIVE
                    g.waitingOn = null
                    trimmedNote?.let { appendLog(g, it) }
                    resumed.add(deepCopyGoal(g))
                }
                if (g.subGoals.isNotEmpty()) visit(g.subGoals)
            }
        }
        visit(goals)
        return resumed
    }

    @Synchronized fun addSubGoal(parentId: String, description: String): Goal? {
        val parent = getGoal(parentId) ?: return null
        val sub = Goal(description = description, priority = parent.priority)
        parent.subGoals.add(sub)
        return sub
    }

    @Synchronized fun updateProgress(id: String, note: String): Boolean {
        val goal = getGoal(id) ?: return false
        lastProgressAtMs = System.currentTimeMillis()
        appendLog(goal, note)
        return true
    }

    private fun appendLog(goal: Goal, note: String) {
        goal.progressLog.add(note)
        if (goal.progressLog.size > 20) goal.progressLog.removeAt(0)
    }

    @Synchronized fun completeCurrentGoal(): Boolean {
        val active = getActiveGoal() ?: return false
        return completeGoal(active.id)
    }

    @Synchronized fun toText(): String {
        if (goals.isEmpty()) return ""

        return buildString {
            val active = goals.filter { it.status == GoalStatus.ACTIVE }
            val paused = goals.filter { it.status == GoalStatus.PAUSED }

            if (active.isNotEmpty()) {
                appendLine("Active goals:")
                for (goal in active) {
                    appendLine("  [${goal.id}] (priority ${goal.priority}) ${goal.description}")
                    for (sub in summarySteps(goal)) {
                        val mark = when (sub.status) {
                            GoalStatus.COMPLETED -> "x"
                            GoalStatus.FAILED -> "!"
                            GoalStatus.ACTIVE -> " "
                            GoalStatus.PAUSED -> "-"
                        }
                        val wait = if (sub.status == GoalStatus.PAUSED) sub.waitingOn?.let { " [waiting on: $it]" }.orEmpty() else ""
                        appendLine("    [$mark] ${sub.description}$wait (id: ${sub.id})")
                    }
                    if (goal.progressLog.isNotEmpty()) {
                        appendLine("    Progress: ${goal.progressLog.last()}")
                    }
                }
            }

            if (paused.isNotEmpty()) {
                appendLine("Paused goals:")
                for (goal in paused) {
                    val wait = goal.waitingOn?.let { " [waiting on: $it]" }.orEmpty()
                    appendLine("  [${goal.id}] ${goal.description}$wait")
                    for (sub in summarySteps(goal)) {
                        val mark = when (sub.status) {
                            GoalStatus.COMPLETED -> "x"
                            GoalStatus.FAILED -> "!"
                            GoalStatus.ACTIVE -> " "
                            GoalStatus.PAUSED -> "-"
                        }
                        val subWait = if (sub.status == GoalStatus.PAUSED) sub.waitingOn?.let { " [waiting on: $it]" }.orEmpty() else ""
                        appendLine("    [$mark] ${sub.description}$subWait (id: ${sub.id})")
                    }
                    if (goal.progressLog.isNotEmpty()) {
                        appendLine("    Note: ${goal.progressLog.last()}")
                    }
                }
            }
        }.trimEnd()
    }

    @Synchronized fun toSerializable(): List<Goal> = goals.map(::deepCopyGoal)

    @Synchronized fun clear() {
        checking = null
        delivered = null
        goals.clear()
        lastProgressAtMs = 0L
    }

    @Synchronized fun loadFrom(saved: List<Goal>) {
        checking = null
        delivered = null
        goals.clear()
        goals.addAll(saved.map(::deepCopyGoal))
        goals.sortByDescending { it.priority }
    }

    // Standalone targets use the automatic check. Ask about compound goals only when
    // their equipment requirements are met, then recheck before applying the answer.
    internal fun needsModelCheck(goal: Goal): Boolean {
        if (goal.status != GoalStatus.ACTIVE || parseTarget(goal.description) != null ||
            inventory?.takeIf { it.enabled() }?.target(goal.description) != null) return false
        val gear = EnchantedGearGoal.parse(goal.description) ?: return true
        return enchantedGear == null || (!gear.standalone && gear.missing(enchantedGear()) == null)
    }

    // Decisions may return after the operator has paused or replaced the active goal.
    @Synchronized internal fun completeIfActive(parentId: String, id: String): Boolean {
        val active = getActiveGoal() ?: return false
        if (active.id != parentId) return false
        if (id != active.id && active.subGoals.none { it.id == id && it.status == GoalStatus.ACTIVE }) return false
        return completeGoal(id)
    }

    fun checkAutomaticGoals(isSatisfied: (GoalTarget) -> Boolean): List<String> {
        val completed = mutableListOf<String>()
        val snapshot = synchronized(this) {
            val active = getActiveGoal()
            if (checking == null && inventory?.enabled() == true) {
                // A failed item can be nested under a finished trip or crafting step.
                // Repair only the failed proof, without rerunning its ancestors.
                fun recover(goal: Goal) {
                    if (goal.status == GoalStatus.PAUSED) return
                    goal.subGoals.forEach(::recover)
                    if (goal.lostItems() && tryCompleteGoal(goal.id) == null) {
                        appendLog(goal, "Required items verified again after death.")
                        if (active != null) completed.add(goal.description)
                    }
                }
                (active ?: delivered)?.let(::recover)
            }
            active?.let(::deepCopyGoal)
        } ?: return emptyList()
        for (goal in snapshot.subGoals + snapshot) {
            if (goal.status != GoalStatus.ACTIVE) continue
            val gearOnly = enchantedGear != null && EnchantedGearGoal.parse(goal.description)?.standalone == true
            val target = inventory?.takeIf { it.enabled() }?.target(goal.description) ?: parseTarget(goal.description)
            if (!gearOnly && target?.let(isSatisfied) != true) continue
            if (completeIfActive(snapshot.id, goal.id)) completed.add(goal.description)
        }
        return completed
    }

    companion object {
        private const val REPLACEMENT = "lost_items"
        private val WAIT_PREFIXES = setOf("gap", "question", "research", "mod")

        private fun splitWaitToken(raw: String): Pair<String?, String> {
            val lower = raw.trim().lowercase(Locale.ROOT)
            val idx = lower.indexOf(':')
            if (idx > 0) {
                val prefix = lower.substring(0, idx)
                var body = lower.substring(idx + 1).trim()
                if (prefix == "mod" && body.endsWith("+auto")) body = body.removeSuffix("+auto")
                if (prefix in WAIT_PREFIXES && body.isNotEmpty()) return prefix to body
            }
            return null to lower
        }

        private fun prefixesCompatible(a: String?, b: String?): Boolean {
            if (a == null || b == null) return true
            if (a == b) return true
            return (a == "question" && b == "research") || (a == "research" && b == "question")
        }

        internal fun matchesWaitingToken(waitingOn: String?, token: String): Boolean {
            val w = waitingOn?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val t = token.trim().takeIf { it.isNotEmpty() } ?: return false
            if (w.equals(t, ignoreCase = true)) return true
            val (wPrefix, wBody) = splitWaitToken(w)
            val (tPrefix, tBody) = splitWaitToken(t)
            if (wBody.isEmpty() || tBody.isEmpty()) return false
            return prefixesCompatible(wPrefix, tPrefix) && wBody == tBody
        }

        private val ITEM_ALIASES = mapOf(
            "planks" to "oak_planks", "plank" to "oak_planks",
            "logs" to "oak_log", "log" to "oak_log", "wood" to "oak_log",
            "iron" to "iron_ingot", "gold" to "gold_ingot",
            "diamonds" to "diamond", "sticks" to "stick"
        )

        // anchored to the full description so compound goals don't false-match
        private val ITEM_REGEX =
            Regex("^(?:obtain|craft|get|gather|collect|find|mine|harvest)\\s+(?:(?:a|an|the)\\s+)?(?:(\\d+)\\s+)?([a-z][a-z0-9_]*)$")
        private val LOC_XYZ_REGEX =
            Regex("^(?:go to|reach|travel to|move to)\\s+(?:x[\\s=:]*)?(-?\\d+)[\\s,]+(?:y[\\s=:]*)?(-?\\d+)[\\s,]+(?:z[\\s=:]*)?(-?\\d+)$")
        private val LOC_Y_REGEX =
            Regex("^(?:go to|reach|dig to|descend to|get to)\\s+y[\\s=:]*(?:level\\s*)?(-?\\d+)$")

        fun parseTarget(description: String): GoalTarget? {
            val text = description.lowercase().trim()

            LOC_XYZ_REGEX.find(text)?.let {
                return GoalTarget.LocationReached(
                    it.groupValues[1].toIntOrNull() ?: return null,
                    it.groupValues[2].toIntOrNull() ?: return null,
                    it.groupValues[3].toIntOrNull() ?: return null
                )
            }
            LOC_Y_REGEX.find(text)?.let {
                return GoalTarget.LocationReached(null, it.groupValues[1].toIntOrNull() ?: return null, null)
            }
            ITEM_REGEX.find(text)?.let {
                val count = it.groupValues[1].ifEmpty { "1" }.toIntOrNull() ?: return null
                val raw = it.groupValues[2]
                val name = ITEM_ALIASES[raw] ?: raw
                return GoalTarget.InventoryItem("minecraft:$name", count)
            }
            return null
        }
    }
}
