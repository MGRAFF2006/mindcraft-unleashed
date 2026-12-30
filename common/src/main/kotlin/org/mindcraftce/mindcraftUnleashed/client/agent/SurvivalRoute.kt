package org.mindcraftce.mindcraftUnleashed.client.agent

import org.mindcraftce.mindcraftUnleashed.core.agent.EnchantedGearGoal
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager
import org.mindcraftce.mindcraftUnleashed.core.agent.GoalTarget
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep
import org.mindcraftce.mindcraftUnleashed.core.agent.RoutineStep.Call
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.SightMining
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus

/** Replan one action at a time from the actual inventory. Unknown constraints stay with the Brain. */
internal class SurvivalRoute private constructor(val target: String, val quantity: Int) {
    companion object {
        private val armor = linkedMapOf("diamond_chestplate" to 8, "diamond_leggings" to 7,
            "diamond_helmet" to 5, "diamond_boots" to 4)
        private val recipes = armor + mapOf("diamond_sword" to 2, "diamond_axe" to 3,
            "diamond_shovel" to 1, "diamond_hoe" to 2)
        // A batch always names every output. Never infer extra work for an ordinary single-item request.
        fun equipmentList(raw: String, count: Int): List<String>? {
            val items = raw.split(',').map { it.trim().removePrefix("minecraft:") }
            return items.takeIf { it.size in 2..recipes.size && count == it.size &&
                it.distinct().size == it.size && it.all(recipes::containsKey) }
        }

        fun diamondsFor(items: List<String>) = items.sumOf(recipes::getValue)
        private fun sticksForPiece(id: String) = when (id) {
            in armor -> 0
            "diamond_sword" -> 1
            else -> 2
        }

        fun sticksFor(items: List<String>) = items.sumOf(::sticksForPiece)

        private fun batch(s: State, missing: List<String>): List<String> {
            if (!s.has("crafting_table") || s.freeSlots < 3) return emptyList()
            val planks = s.inventory.entries.sumOf { (id, count) ->
                when {
                    id.endsWith("_planks") -> count
                    id.endsWith("_log") -> count * 4
                    else -> 0
                }
            }
            var sticks = s.count("stick") + planks / 2 * 4
            var diamonds = s.count("diamond")
            return missing.take(s.freeSlots - 1).takeWhile { id ->
                diamonds -= recipes.getValue(id)
                sticks -= sticksForPiece(id)
                diamonds >= 0 && sticks >= 0
            }
        }

        private val ironPicks = setOf("iron_pickaxe", "diamond_pickaxe", "netherite_pickaxe")
        private val stonePicks = ironPicks + "stone_pickaxe"
        private val materials = setOf("cobblestone", "raw_iron", "iron_ingot", "diamond")
        private val tools = setOf("wooden_pickaxe", "stone_pickaxe", "iron_pickaxe", "diamond_pickaxe")
        private const val SET = "enchanted diamond equipment"
        // A list of pieces may clarify the set. Leave extra tasks or constraints to the planner.
        private val gearDetail = Regex("""(equip|wear|keep|carry) (?:an? )?enchanted diamond (.+)""")
        private val separator = Regex(""", and | and |, """)

        private fun clarifiesSet(sentence: String): Boolean {
            if (sentence == "each of the nine pieces must have at least one enchantment") return true
            val (verb, pieces) = gearDetail.matchEntire(sentence)?.destructured ?: return false
            val wear = verb == "equip" || verb == "wear"
            return pieces.split(separator).all {
                val id = "diamond_" + it.removePrefix("diamond ")
                if (wear) id in armor else id == "diamond_pickaxe" || (id in recipes && id !in armor)
            }
        }

        fun parse(message: String): SurvivalRoute? {
            val text = message.trim().lowercase().replace(Regex("""\s+"""), " ")
            val gear = EnchantedGearGoal.parse(text.substringBefore('.'))
            if (gear?.standalone == true && gear.material == "diamond") {
                val detail = text.substringAfter('.', "").trim()
                if (detail.isEmpty() || detail.removeSuffix(".").split(". ").all(::clarifiesSet)) return SurvivalRoute(SET, 1)
            }
            if (!text.startsWith("obtain ") && !text.startsWith("get ")) return null
            val goal = GoalManager.parseTarget(text) as? GoalTarget.InventoryItem ?: return null
            val name = goal.itemId.removePrefix("minecraft:")
            if (name in materials && goal.count in 1..64 ||
                (name in tools || name in recipes || name == "furnace") && goal.count == 1)
                return SurvivalRoute(name, goal.count)
            return null
        }
    }

    val fullSet get() = target == SET

    data class State(
        val inventory: Map<String, Int>, val y: Int, val log: String? = null,
        val worn: Set<String> = emptySet(), val enchanted: Set<String> = emptySet(),
        val nearbyTable: String? = null, val level: Int = 0, val offhand: String? = null,
        val prepareLight: Boolean = false, val freeSlots: Int = 0, val fairPlay: Boolean = false
    ) {
        fun count(id: String) = inventory[id] ?: 0
        fun has(id: String) = count(id) > 0
    }

    private var previous: Call? = null
    private var previousState: State? = null
    private var lastTable: String? = null
    private var packedTorches = false

    private var emptyBranches = 0

    // Only a completed survey may bypass the inventory gain check. Partial pickups
    // must still show up in the next snapshot, and interruptions always stop.
    fun canContinue(result: ToolResult): Boolean {
        if (previous?.name != "mine" || previousState?.fairPlay != true) return false
        if (result.status == ToolStatus.PARTIAL && result.code == ToolCodes.INCOMPLETE) return true
        if (result.status != ToolStatus.FAILED || result.code != SightMining.EMPTY_BRANCH || emptyBranches >= 2)
            return false
        emptyBranches++
        previous = null
        return true
    }

    fun next(state: State, bridge: (List<String>) -> Call? = { null }): RoutineStep {
        val prior = previous
        val before = previousState
        if (prior != null && before != null && !advanced(prior, before, state))
            return RoutineStep.Blocked("No verified progress from ${prior.name} ${prior.args}. Check the route and inventory.")
        if (prior?.name == "mine") emptyBranches = 0
        state.nearbyTable?.let { lastTable = it }
        val step = choose(state)
        // The offhand counts for ownership, but Baritone only selects regular inventory tools.
        if (step is Call && (step.name == "goToYLevel" || step.name == "mine")) {
            val block = step.args["block"]
            val required = when {
                step.args["y"] == -58 || block == "deepslate_diamond_ore" -> ironPicks
                step.args["y"] == 16 || block == "iron_ore,deepslate_iron_ore" || block == "deepslate_lapis_ore" -> stonePicks
                block == "lapis_ore,deepslate_lapis_ore" -> stonePicks
                block == "stone" -> stonePicks + "wooden_pickaxe"
                else -> emptySet()
            }
            if (state.offhand in required && required.none { state.count(it) > (if (it == state.offhand) 1 else 0) })
                return RoutineStep.Blocked("Move the ${state.offhand} from the offhand to the hotbar before mining.")
        }
        // Each preparation is a normal tool call. Always reassess before the mine.
        val next = when {
            fullSet && state.prepareLight && !packedTorches && step is Call &&
                (step.name == "mine" || step.name == "goToYLevel") && !state.has("torch") &&
                state.count("stick") >= 3 && state.count("coal") + state.count("charcoal") >= 2 -> {
                // Reserve fuel and two sticks for the next pick. One recipe, never a gathering trip.
                packedTorches = true
                Call("craft", mapOf("item" to "torch", "count" to 4))
            }
            step is Call && step.name == "mine" && prior?.name != "bridge" ->
                bridge(step.args.getValue("block").toString().split(',')) ?: step
            else -> step
        }
        previous = next as? Call
        previousState = state
        return next
    }

    private fun advanced(call: Call, before: State, now: State): Boolean {
        val item = call.args["item"] as? String
        return when (call.name) {
            "goToYLevel" -> kotlin.math.abs(now.y - (call.args.getValue("y") as Int)) <= 1
            "bridge" -> {
                val block = call.args.getValue("block") as String
                before.count(block) - now.count(block) >= (call.args.getValue("length") as Int)
            }
            "mine" -> {
                val drop = call.args.getValue("block") as String
                val id = when (drop) {
                    "stone" -> "cobblestone"
                    "iron_ore,deepslate_iron_ore" -> "raw_iron"
                    "deepslate_diamond_ore" -> "diamond"
                    "lapis_ore,deepslate_lapis_ore", "deepslate_lapis_ore" -> "lapis_lazuli"
                    else -> drop
                }
                now.count(id) > before.count(id)
            }
            "obtain" -> item != null && item.split(',').all { now.count(it) > before.count(it) }
            "equip" -> item in now.worn
            "enchant" -> item in now.enchanted
            else -> item != null && now.count(item) > before.count(item)
        }
    }

    private fun obtain(id: String, count: Int = 1) = Call("obtain", mapOf("item" to id, "count" to count))
    private fun mine(block: String, n: Int) = Call("mine", mapOf("block" to block, "count" to n))

    private fun choose(s: State): RoutineStep {
        fun depth(y: Int) = Call("goToYLevel", mapOf("y" to y))
        if (s.count(target) >= quantity) return RoutineStep.Done("Verified $quantity $target in inventory.")
        val stone = stonePicks.any(s::has)
        val iron = ironPicks.any(s::has)
        val bootstrap = !stone && !s.has("wooden_pickaxe")
        fun bootstrapTool(): Call {
            if (s.log != null && s.inventory.keys.none { it.endsWith("_log") || it.endsWith("_planks") }) return mine(s.log, 6)
            return obtain("wooden_pickaxe")
        }
        if (target == "wooden_pickaxe") return bootstrapTool()
        if (target == "furnace") return obtain(target)
        val missing = recipes.keys.filterNot(s::has)
        val piece = if (target == SET) missing.firstOrNull() else target
        val pickNeeded = target == "diamond_pickaxe" || (target == SET && !s.has("diamond_pickaxe"))
        val needDiamonds = when {
            pickNeeded -> 3
            target == "diamond" -> quantity
            piece in recipes -> recipes.getValue(requireNotNull(piece))
            else -> 0
        }
        if (needDiamonds > 0 && s.count("diamond") >= needDiamonds) {
            if (fullSet && !pickNeeded) {
                val ready = batch(s, missing)
                if (ready.size > 1) {
                    // Prepare sticks as an ordinary, separately reviewed action, then replan from live stock.
                    val deficit = sticksFor(ready) - s.count("stick")
                    if (deficit > 0) return Call("craft", mapOf("item" to "stick", "count" to deficit))
                    return obtain(ready.joinToString(","), ready.size)
                }
            }
            return obtain(if (pickNeeded) "diamond_pickaxe" else requireNotNull(piece))
        }

        val needsIron = target in setOf("iron_pickaxe", "iron_ingot", "raw_iron") || needDiamonds > 0 && !iron
        val ingots = if (target == "iron_ingot") quantity else 3
        val rawNeeded = (if (target == "raw_iron") quantity else ingots - s.count("iron_ingot")) - s.count("raw_iron")
        if (needsIron && rawNeeded <= 0)
            return if (target == "iron_ingot") obtain(target, minOf(quantity, s.count("iron_ingot") + 32))
                else obtain("iron_pickaxe")
        if (target == "stone_pickaxe" || target == "cobblestone" || needsIron && !stone) {
            val n = if (target == "cobblestone") quantity else 11
            if (s.count("cobblestone") >= 3 && target != "cobblestone") return obtain("stone_pickaxe")
            if (bootstrap) return bootstrapTool()
            return mine("stone", n - s.count("cobblestone"))
        }
        if (needsIron) {
            if (s.y !in (if (s.fairPlay) 8..24 else 4..28)) return depth(16)
            return mine("iron_ore,deepslate_iron_ore", minOf(8, rawNeeded))
        }
        if (needDiamonds > 0) {
            // Let the miner follow nearby veins from deep caves instead of forcing a second descent.
            val assembling = fullSet && !pickNeeded && s.has("crafting_table") && s.freeSlots >= 3
            val ceiling = when {
                s.fairPlay -> -51
                assembling -> -32
                else -> -40
            }
            if (s.y > ceiling) return depth(-58)
            // With a table and room, gather toward the next few pieces before setting up.
            val deficit = if (assembling) diamondsFor(missing.take(minOf(4, s.freeSlots - 1))) else needDiamonds
            return mine("deepslate_diamond_ore", minOf(if (assembling) 8 else 3, deficit - s.count("diamond")))
        }
        for (id in armor.keys) if (id !in s.worn) return Call("equip", mapOf("item" to id))
        return enchantGear(s)
    }

    private fun enchantGear(s: State): RoutineStep {
        val remaining = (recipes.keys + "diamond_pickaxe") - s.enchanted
        if (remaining.isEmpty()) return RoutineStep.Done("Verified enchanted diamond armor and tools.")
        val tableReady = s.nearbyTable != null || s.has("enchanting_table")
        if (tableReady && s.has("lapis_lazuli") && s.level > 0)
            return Call("enchant", mapOf("item" to remaining.first()))

        // Do not send obtain on a speculative lava or livestock trip through the recipe chain.
        val needs = mutableListOf<String>()
        val needBook = !s.has("book")
        val needLeather = needBook && !s.has("leather")
        val needCane = needBook && s.count("paper") < 3 && s.count("sugar_cane") < 3
        val needTable = !tableReady && lastTable == null
        if (needTable) {
            val diamonds = 2 - s.count("diamond")
            if (diamonds > 0) {
                if (s.has("diamond_block")) needs += "diamonds from the held diamond_block"
                else if (s.fairPlay && s.y in -50..-40) return Call("goToYLevel", mapOf("y" to -58))
                else if (s.y <= -40) return mine("deepslate_diamond_ore", diamonds)
                else needs += "$diamonds diamond"
            }
            val obsidian = 4 - s.count("obsidian")
            if (obsidian > 0) needs += "$obsidian obsidian"
            if (needLeather) needs += "1 leather"
            if (needCane) needs += "${3 - s.count("sugar_cane")} sugar_cane"
            if (needs.isEmpty()) return obtain("enchanting_table")
        } else if (!tableReady) {
            needs += "the enchanting_table last seen at $lastTable"
        }

        // One lapis ore can cover several pieces. Check actual drops before starting another batch.
        val lapis = remaining.size - s.count("lapis_lazuli")
        if (lapis > 0) {
            if (s.has("lapis_block")) needs += "lapis_lazuli from the held lapis_block"
            else if (s.fairPlay && s.y < -8) return Call("goToYLevel", mapOf("y" to 0))
            else if (s.fairPlay && s.y in -8..8) return mine("lapis_ore,deepslate_lapis_ore", 1)
            else if (s.y < 0) return mine("deepslate_lapis_ore", minOf(3, lapis))
            else needs += "at least $lapis more lapis_lazuli"
        }
        if (s.level == 0) needs += "XP"
        val surface = if (s.y < 0 && needTable && (needLeather || needCane))
            " Reach the surface safely before searching for livestock or sugar cane." else ""
        val supplies = "Diamond gear assembled. ${remaining.size} unenchanted. Still need ${needs.joinToString(", ")}.$surface"
        if (!needTable) return RoutineStep.Blocked(supplies)
        val targets = buildList {
            if (s.count("obsidian") < 4) add("4 obsidian")
            if (needCane) add("3 sugar_cane")
            if (needLeather) add("1 leather")
        }
        val totals = if (targets.isEmpty()) "" else " For obtain use total inventory targets of ${targets.joinToString()}."
        return RoutineStep.ContinueWithWorker("$supplies Gather the missing supplies safely, then obtain the " +
            "enchanting_table and enchant each remaining piece.$totals" +
            " Choose the order from current conditions. Report actual blockers with taskBlocked.")
    }
}
