package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.client.world.idString
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.level.GameType
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.agent.EquipmentBatch
import org.mindcraftce.mindcraftUnleashed.client.agent.SurvivalRoute
import org.mindcraftce.mindcraftUnleashed.client.agent.activeSurvivalHelper
import org.mindcraftce.mindcraftUnleashed.core.config.AgentMode
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionRegistry
import org.mindcraftce.mindcraftUnleashed.client.skills.AcquisitionStrategy
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftPlanner
import org.mindcraftce.mindcraftUnleashed.client.skills.CraftStep
import org.mindcraftce.mindcraftUnleashed.client.skills.CreativeSupply
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidKind
import org.mindcraftce.mindcraftUnleashed.client.skills.FluidLogistics
import org.mindcraftce.mindcraftUnleashed.client.skills.FuelPolicy
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.RequiredDimension
import org.mindcraftce.mindcraftUnleashed.client.tools.failureResult
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import kotlin.math.abs

object ObtainTool : TypedTool {
    override val name = "obtain"
    override val description = "Obtain an item end-to-end: plans the recipe tree, mines missing ores " +
        "(moving to the right Y level and crafting the needed pickaxe tier first), smelts, crafts " +
        "intermediates, fills buckets, and returns one combined result (gains, steps, blockers). " +
        "Use it for standard chains (tools, armor, ingots, planks, buckets, obsidian) and modded items with a recipe or a " +
        "machine definition; if it reports a blocker, solve that with the granular tools and call it again. " +
        "plan=true only describes the chain (strategy per step, where it came from) without doing anything. " +
        "In creative mode it takes the item straight from the creative inventory."
    override val parameters = listOf(
        ToolParameter("item", "string", "Item to obtain, like 'iron_pickaxe', 'oak_planks'"),
        ToolParameter("count", "integer", "Total wanted in inventory, including items already held (default 1)", required = false),
        ToolParameter("plan", "boolean", "Describe the plan only, do nothing (default false)", required = false)
    )
    override val isAction = true
    override val timeoutMs = 600_000L

    // Includes smelting inputs and the pickaxe chain up to diamond.
    private const val MAX_DEPTH = 6
    private const val Y_RELOCATE_SLACK = 8

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val itemName = args.stringArg("item") ?: return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
        val count = (args.intArg("count") ?: 1).coerceAtLeast(1)
        if (',' in itemName && !args.boolArg("plan")) {
            val items = SurvivalRoute.equipmentList(itemName, count)
                ?: return ToolResult.failed("Use one item ID and the total wanted.", ToolCodes.BAD_ARGS)
            return EquipmentBatch.obtain(agent, items)
        }
        val target = ItemNames.resolve(itemName) ?: return ToolResult.failed("Invalid item id '$itemName'", ToolCodes.BAD_ARGS)
        if (args.boolArg("plan")) return ToolResult.ok(describePlan(agent, target, count))
        return obtain(agent, target, count, depth = 0)
    }

    internal suspend fun obtainNested(agent: Agent, item: Identifier, count: Int, depth: Int): ToolResult =
        if (depth >= MAX_DEPTH) ToolResult.blocked("acquisition chain too deep at ${idString(item)}",
            "acquisition chain too deep at ${idString(item)}; get it manually", ToolCodes.INCOMPLETE)
        else obtain(agent, item, count, depth + 1)

    fun describePlan(agent: Agent, target: Identifier, count: Int): String {
        val planner = CraftPlanner(agent.client)
        val have = countOf(agent, target)
        val lines = mutableListOf("Plan for ${idString(target)} x$count (have $have; nothing was done):")
        if (have >= count) return lines.first() + " already held."
        describeNode(agent, planner, target, count - have, 1, lines, mutableSetOf())
        return lines.joinToString("\n")
    }

    private fun describeNode(agent: Agent, planner: CraftPlanner, id: Identifier, n: Int, indent: Int, lines: MutableList<String>, seen: MutableSet<Identifier>) {
        val pad = "  ".repeat(indent)
        if (indent > 6 || !seen.add(id)) {
            lines += "$pad- ${idString(id)} x$n: (see above)"
            return
        }
        val r = planner.resolve(id)
        when (val s = r.strategy) {
            is AcquisitionStrategy.Craft -> when (val plan = planner.plan(id, n)) {
                is CraftPlanner.Plan.Ready -> lines += "$pad- ${idString(id)} x$n: craft [${r.source}] (everything is on hand)" +
                    plan.steps.takeIf { it.isNotEmpty() }?.let { st -> " (then ${st.joinToString(", ") { "${idString(it.item)} x${it.count}" }})" }.orEmpty()
                is CraftPlanner.Plan.Insufficient -> {
                    lines += "$pad- ${idString(id)} x$n: craft [${r.source}]" +
                        plan.steps.takeIf { it.isNotEmpty() }?.let { st -> " via ${st.joinToString(", ") { "${idString(it.item)} x${it.count}" }}" }.orEmpty() +
                        "; raw materials short:"
                    for ((leaf, k) in plan.missing) {
                        if (leaf == id) lines += "$pad  - ${idString(leaf)} x$k: no usable recipe from here" +
                            planner.acquisition.recipes.unhandled(id).takeIf { it.isNotEmpty() }?.let { "; ${AcquisitionRegistry.unhandledText(it)}" }.orEmpty()
                        else describeNode(agent, planner, leaf, k, indent + 1, lines, seen)
                    }
                }
            }
            is AcquisitionStrategy.Process -> {
                val perBatch = s.recipe.count.coerceAtLeast(1)
                val batches = (n + perBatch - 1) / perBatch
                lines += "$pad- ${idString(id)} x$n: ${describeLeaf(agent, planner, id)} [${r.source}], $batches batch(es)"
                for (input in s.recipe.inputs) {
                    val rep = input.accepted.firstOrNull { countOf(agent, it) > 0 } ?: input.accepted.first()
                    val required = if (input.keep) input.count else input.count * batches
                    val need = required - countOf(agent, rep)
                    if (need > 0) describeNode(agent, planner, rep, need, indent + 1, lines, seen)
                }
            }
            is AcquisitionStrategy.Smelt -> {
                lines += "$pad- ${idString(id)} x$n: ${describeLeaf(agent, planner, id)} [${r.source}]"
                val input = Identifier.parse(s.input)
                val need = n - countOf(agent, input)
                if (need > 0) describeNode(agent, planner, input, need, indent + 1, lines, seen)
            }
            else -> lines += "$pad- ${idString(id)} x$n: ${describeLeaf(agent, planner, id)} [${r.source}]"
        }
    }

    private suspend fun obtain(agent: Agent, target: Identifier, count: Int, depth: Int): ToolResult {
        val player = agent.client.player ?: return ToolResult.failed("Not connected", ToolCodes.NOT_CONNECTED)
        if (CreativeSupply.available(agent.client)) return fromCreative(agent, target, count)
        val planner = CraftPlanner(agent.client)
        val log = mutableListOf<String>()
        val before = InventorySnapshot.take(player)

        val blocker = runAcquisition(
            target, count,
            held = { countOf(agent, it) },
            plan = { planner.plan(target, it) },
            acquire = { raw, n, pending -> acquireLeaf(agent, planner, raw, n, log, depth, pending) },
            craft = { needed ->
                val r = agent.crafting.craft(target, needed)
                log += "craft ${idString(target)} x$needed: ${r.message.firstLine()}"
                if (r.success) null else r.message.firstLine()
            }
        )

        val have = countOf(agent, target)
        val gains = InventorySnapshot.formatGains(
            InventorySnapshot.diff(before, InventorySnapshot.take(player))
        )
        if (depth == 0 && log.isEmpty() && before[target] == have && have >= count &&
            onMainThread { agent.activeSurvivalHelper() }) {
            return alreadyHeldResult(idString(target), have, count)
        }
        val status = if (have >= count) "SUCCESS" else "INCOMPLETE ($have/$count)"
        val text = buildString {
            append("obtain ${idString(target)} x$count: $status. Inventory gains: $gains")
            if (log.isNotEmpty()) {
                appendLine()
                append("Steps:\n")
                append(log.joinToString("\n") { "  - $it" })
            }
            if (have < count && blocker != null) {
                appendLine()
                append("Blocker: $blocker")
            }
        }
        return when {
            have >= count -> ToolResult.ok(text)
            blocker != null -> ToolResult.blocked(text, blocker, ToolCodes.INCOMPLETE)
            gains != "nothing" -> ToolResult.partial(text, ToolCodes.INCOMPLETE)
            else -> ToolResult.failed(text, ToolCodes.INCOMPLETE)
        }
    }

    // Keep an already-satisfied target successful without implying that we picked anything up.
    internal fun alreadyHeldResult(item: String, have: Int, count: Int): ToolResult {
        val message = "No $item gathered. Already holding $have. Count is the total to hold."
        val hint = if (have == count) "" else " If you meant $count more, use obtain(item=\"$item\", count=${have + count})."
        return ToolResult.ok(message + hint, ToolCodes.NO_PROGRESS)
    }

    private suspend fun fromCreative(agent: Agent, target: Identifier, count: Int): ToolResult {
        val need = count - countOf(agent, target)
        if (need <= 0) return ToolResult.ok("obtain ${idString(target)} x$count: SUCCESS. Already held ${countOf(agent, target)}.")
        val got = when (val g = CreativeSupply.give(agent.client, target, need) { countOf(agent, target) }) {
            is CreativeSupply.Given.Got -> g.count
            CreativeSupply.Given.Unknown -> return ToolResult.failed("No item '${idString(target)}' exists in this game" +
                ItemNames.alternatives(target).takeIf { it.isNotEmpty() }?.let { a -> " (did you mean ${a.joinToString(" or ") { idString(it) }}?)" }.orEmpty(),
                ToolCodes.NOT_FOUND)
            CreativeSupply.Given.NotListed -> return ToolResult.failed("'${idString(target)}' is not in the creative inventory: it is an " +
                "internal block that placing another item creates (like a holder for parts or cables). Obtain the item that is placed instead.",
                ToolCodes.NOT_FOUND)
        }
        val have = countOf(agent, target)
        val text = "obtain ${idString(target)} x$count: ${if (have >= count) "SUCCESS" else "INCOMPLETE ($have/$count)"}. " +
            "Took $got from the creative inventory (creative mode)."
        return when {
            have >= count -> ToolResult.ok(text)
            got > 0 -> ToolResult.partial("$text The inventory is full.", ToolCodes.INCOMPLETE)
            else -> ToolResult.failed("$text No free inventory slot.", ToolCodes.INCOMPLETE)
        }
    }

    private suspend fun acquireLeaf(
        agent: Agent,
        planner: CraftPlanner,
        id: Identifier,
        n: Int,
        log: MutableList<String>,
        depth: Int,
        // later craft steps, smelting reserves their burnables so fuel never eats them
        pendingSteps: List<CraftStep> = emptyList()
    ): String? {
        if (depth > MAX_DEPTH) return "acquisition chain too deep at ${id.path}; get it manually"
        val strategy = strategyFor(planner, id)

        strategy.requiredDimension?.let { required ->
            val world = agent.client.level ?: return "Not connected"
            val current = DimensionTravel.dimensionOf(world)
            if (current != null && current != required) {
                val canTravel = required != RequiredDimension.END &&
                    current != RequiredDimension.END && depth < MAX_DEPTH
                if (!canTravel) return travelBlocker(id, required, current)
                log += "${id.path} needs the ${required.name.lowercase()}, traveling"
                DimensionTravel.travelTo(agent, required, log) { itemId, cnt ->
                    obtain(agent, itemId, cnt, depth + 1).text
                }?.let { blocker ->
                    return "can't reach the ${required.name.lowercase()} for ${id.path}: $blocker"
                }
            }
        }

        val withdrawal = withdrawFromKnownChests(agent, id, n, log)
        withdrawal.stop?.let { return it }
        val remaining = n - withdrawal.gained
        if (remaining <= 0) return null

        // A trip to a shore or lava pool can take minutes. Verify pickup capacity first.
        if (id.namespace == "minecraft" && id.path in setOf("sugar_cane", "obsidian", "leather")) {
            pickupBlocker(agent, id)?.let { return it }
        }
        return runLeaf(agent, planner, id, strategy, remaining, log, depth, pendingSteps)
    }

    // A worker can request a table recursively after the survival routine hands off.
    // Recheck at the actual lava trip, including when a previous attempt was interrupted.
    internal fun lavaTripBlocker(food: Int, health: Float, y: Int, canEat: Boolean, full: Boolean): String? {
        if (food >= 8 && health >= 14f) return null
        val recovery = when {
            food >= 18 && health < 14f -> "Shelter safely and allow health to regenerate."
            canEat -> "Eat available food when safe."
            else -> buildString {
                if (y < 0) append("Ascend in stages with goToYLevel if safe. ")
                if (full) append("Stash supplies or move to safe open ground before drop(junk=true,count=6). ")
                append("Find crops or livestock, or fish with a rod at open water. Then eat and keep spare food.")
            }
        }
        return "Unsafe lava or obsidian trip at food $food/20 and health ${health.toInt()}/20. $recovery " +
            "Avoid lava and obsidian until food >= 8 and health >= 14. Report taskBlocked if recovery is unsafe."
    }

    // A worker can switch from obtaining obsidian to searching for the lava itself.
    // Walking there needs the same health check, but no inventory slot for the target.
    internal fun lavaDestination(id: Identifier): Boolean =
        id.namespace == Identifier.DEFAULT_NAMESPACE && (id.path == "lava" || id.path == "obsidian")

    internal suspend fun lavaTravelBlocker(agent: Agent, target: Identifier): ToolResult? {
        if (!lavaDestination(target)) return null
        val reason = onMainThread { helperTripBlocker(agent) } ?: return null
        return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
    }

    private fun privateSurvival(agent: Agent) = agent.client.singleplayerServer?.isPublished == false &&
        agent.client.gameMode?.playerMode == GameType.SURVIVAL

    // Single-stepping an approved tool leaves the dashboard paused. Safety still applies.
    private fun helper(agent: Agent) =
        agent.config.behavior.fastMacros && agent.config.behavior.agentMode == AgentMode.HELPER

    // Main thread, immediately before starting a trip.
    internal fun helperTripBlocker(agent: Agent): String? {
        if (!privateSurvival(agent) || !helper(agent)) return null
        val player = agent.client.player ?: return "Not connected"
        return lavaTripBlocker(player.foodData.foodLevel, player.health, player.blockPosition().y,
            agent.inventoryOps.findFood() != null, player.inventory.freeSlot < 0)
    }

    internal suspend fun pickupBlocker(agent: Agent, id: Identifier, helperOnly: Boolean = false): String? = onMainThread {
        val player = agent.client.player ?: return@onMainThread "Not connected"
        val inventory = player.inventory
        if (!privateSurvival(agent) || (helperOnly && !helper(agent))) return@onMainThread null
        if (id.path == "obsidian") helperTripBlocker(agent)?.let { return@onMainThread it }
        val item = BuiltInRegistries.ITEM.getValue(id).defaultInstance
        pickupBlocker(id.path, inventory.freeSlot, inventory.getSlotWithRemainingSpace(item))
    }

    internal fun pickupBlocker(item: String, freeSlot: Int, stackSlot: Int): String? =
        if (freeSlot >= 0 || stackSlot >= 0) null
        else "Inventory full. No slot for $item. Store spare blocks or use drop(junk=true) for expendable clutter, then retry."

    private suspend fun runLeaf(
        agent: Agent,
        planner: CraftPlanner,
        id: Identifier,
        strategy: AcquisitionStrategy,
        remaining: Int,
        log: MutableList<String>,
        depth: Int,
        pendingSteps: List<CraftStep>,
        failedScripts: Set<AcquisitionStrategy.Scripted> = emptySet()
    ): String? {
        return when (strategy) {
            is AcquisitionStrategy.Smelt ->
                smeltLeaf(agent, planner, id, strategy.input, remaining, log, depth, pendingSteps)
            is AcquisitionStrategy.Mine -> mineLeaf(agent, planner, id, strategy, remaining, log, depth, pendingSteps.lastOrNull())
            is AcquisitionStrategy.Farm -> farmLeaf(agent, id, strategy, log)
            is AcquisitionStrategy.Hunt -> huntLeaf(agent, id, strategy, remaining, log, depth)
            is AcquisitionStrategy.Fish -> fishLeaf(agent, id, remaining, log, depth)
            is AcquisitionStrategy.Interact -> interactLeaf(agent, id, remaining, log, depth)
            is AcquisitionStrategy.Process -> processLeaf(agent, id, strategy, remaining, log, depth)
            is AcquisitionStrategy.Scripted -> scriptedLeaf(agent, planner, id, strategy, remaining, log, depth, pendingSteps, failedScripts)
            is AcquisitionStrategy.Unobtainable ->
                if (onMainThread { agent.activeSurvivalHelper() }) unavailableAdvice(id, strategy.reason)
                else strategy.reason
            // only on a recipe cycle or the depth cap, recursing won't help
            is AcquisitionStrategy.Craft ->
                "could not plan a craft chain for ${id.path} (recipe loop or tree too deep); " +
                    "craft its ingredients separately, then craft it directly"
        }
    }

    internal fun unavailableAdvice(id: Identifier, reason: String): String {
        if (id != Identifier.parse("tropical_fish")) return reason
        return "Tropical fish can be eaten raw. Use cod or salmon for cooking. " +
            "Only hunt tropical fish in reach from a safe bank. Use collect only for visible drops. $reason"
    }

    private data class Withdrawal(val gained: Int, val stop: String? = null)

    // A hazard can cancel navigation without cancelling the acquisition coroutine.
    internal fun chestStop(result: ToolResult, privateHelper: Boolean): String? {
        if (!privateHelper) return null
        return when {
            result.status == ToolStatus.CANCELLED || result.status == ToolStatus.BLOCKED ||
                result.code == ToolCodes.BLOCKED -> result.blocker ?: result.firstLine()
            else -> null
        }
    }

    private suspend fun withdrawFromKnownChests(
        agent: Agent,
        id: Identifier,
        n: Int,
        log: MutableList<String>
    ): Withdrawal {
        val near = agent.client.player?.blockPosition() ?: return Withdrawal(0)
        val dim = agent.currentDimension()
        val sources = agent.containerMemory.sourcesFor(id, near, dimension = dim)
        if (sources.isEmpty()) return Withdrawal(0)
        val privateHelper = onMainThread { agent.inventoryOps.privateSurvivalHelper() }
        var gained = 0
        for (entry in sources) {
            if (gained >= n) break
            val before = countOf(agent, id)
            val r = ContainerTool.withdraw(agent, entry.pos, id, n - gained)
            val got = countOf(agent, id) - before
            log += "withdraw ${id.path} from chest (${entry.pos.x}, ${entry.pos.y}, ${entry.pos.z}): ${r.firstLine()}"
            chestStop(r, privateHelper)?.let { return Withdrawal(gained, it) }
            if (r.code in CHEST_UNREACHABLE) agent.containerMemory.forget(entry.pos, dim)
            if (got > 0) gained += got
        }
        return Withdrawal(gained)
    }

    private fun travelBlocker(id: Identifier, required: RequiredDimension, current: RequiredDimension): String {
        val how = when (required) {
            RequiredDimension.NETHER -> "use travelToDimension(nether), or build a portal " +
                "(10 obsidian frame + flint_and_steel) and walk through it"
            RequiredDimension.OVERWORLD -> "use travelToDimension(overworld), or go back through a portal"
            RequiredDimension.END -> "find the stronghold end portal (needs eyes of ender) and enter it"
        }
        return "${id.path} is only obtainable in the ${required.name.lowercase()} and you are in the " +
            "${current.name.lowercase()}: $how, then call obtain again"
    }

    private suspend fun smeltLeaf(
        agent: Agent,
        planner: CraftPlanner,
        id: Identifier,
        inputName: String,
        n: Int,
        log: MutableList<String>,
        depth: Int,
        pendingSteps: List<CraftStep> = emptyList()
    ): String? {
        val input = Identifier.parse(inputName)
        val haveInput = countOf(agent, input)
        if (haveInput < n) {
            acquireLeaf(agent, planner, input, n - haveInput, log, depth + 1, pendingSteps)?.let { return it }
        }
        val batch = minOf(n, countOf(agent, input))
        if (batch <= 0) return "no $inputName to smelt into ${id.path}"
        val reserved = planner.ingredientReservations(pendingSteps).toMutableMap()
        // The logs going into the furnace must survive conversion of spare logs to fuel.
        reserved.merge(input.path, batch, Int::plus)
        suspend fun smelt() = agent.crafting.smelt(input, batch, reservedFuel = reserved) {
            // Called only if no usable furnace is nearby, held or craftable.
            val stone = obtainNested(agent, Identifier.parse("cobblestone"), 8, depth)
            log += "obtain cobblestone for furnace: ${stone.firstLine()}"
            if (stone.status == ToolStatus.OK) null else stone.blocker ?: stone.firstLine()
        }
        var result = smelt()
        if (result.needsFuel) {
            gatherFuel(agent, batch, log)?.let { return "need fuel for $inputName: $it" }
            result = smelt()
        }
        log += "smelt $inputName x$batch: ${result.message.firstLine()}"
        return if (result.success) null else result.message.firstLine()
    }

    private suspend fun gatherFuel(agent: Agent, batch: Int, log: MutableList<String>): String? {
        val origin = agent.client.player?.blockPosition() ?: return "Not connected"
        val coal = AcquisitionRegistry.MINE_SOURCES.getValue("coal").blocks
        val canMineCoal = MiningRequirements.check(agent, coal.first()).requiredTool == null
        val logs = FuelPolicy.burnableLogs
        val nearest = agent.worldReader.findNearestBlockWhere(16) {
            val name = idString(BuiltInRegistries.BLOCK.getKey(it.block))
            name in logs || (canMineCoal && name in coal)
        }?.let { agent.worldReader.getBlockAt(it)?.id?.path }
        val useCoal = nearest in coal || (nearest == null && canMineCoal && origin.y < 48)
        val blocks = if (useCoal) coal else logs
        val perItem = if (useCoal) 8 else 6 // a log becomes four planks
        val amount = 1 + (batch - 1) / perItem
        val result = MineTool.mine(agent, blocks, amount)
        log += "gather fuel x$amount: ${result.firstLine()}"
        miningBlocker(result)?.let { return it }

        // Reuse the furnace we just opened, even if the fuel required a trip.
        val current = agent.client.player?.blockPosition() ?: return "Not connected"
        if (current.distSqr(origin) > 16.0) {
            val back = agent.navigation.goNearOutcome(origin, 2)
            if (back.result != PathResult.SUCCESS) {
                return agent.navigation.failureResult(back.result, "return to furnace", back.cause).text
            }
        }
        return null
    }

    private suspend fun mineLeaf(
        agent: Agent,
        planner: CraftPlanner,
        id: Identifier,
        strategy: AcquisitionStrategy.Mine,
        n: Int,
        log: MutableList<String>,
        depth: Int,
        target: CraftStep?
    ): String? {
        val firstBlock = strategy.blocks.first()
        val check = MiningRequirements.check(agent, firstBlock)
        if (check.requiredTool != null) {
            val tier = strategy.requiredTier
                ?: return "${id.path} needs ${check.requiredTool} to mine; obtain that first"
            if (depth >= MAX_DEPTH) return "${id.path} needs ${check.requiredTool}; obtain $tier first"
            log += "mining $firstBlock needs ${check.requiredTool} -> obtaining $tier first"
            val sub = obtain(agent, Identifier.parse(tier), 1, depth + 1)
            log += "obtain $tier: ${sub.firstLine()}"
            if (MiningRequirements.check(agent, firstBlock).requiredTool != null) {
                return "cannot mine $firstBlock for ${id.path}: needs ${check.requiredTool} and " +
                    "obtaining a $tier failed: ${sub.blocker ?: sub.firstLine()}"
            }
            if (target != null && sub.status == ToolStatus.OK &&
                onMainThread { agent.activeSurvivalHelper() && agent.config.behavior.fastMacros }) {
                val player = agent.client.player
                val directive = agent.currentDirective
                fun stillActive() = agent.client.player === player && agent.currentDirective === directive &&
                    agent.activeSurvivalHelper() && agent.config.behavior.fastMacros
                prepareDiamondHandles(id, target, plan = { item, count ->
                    onMainThread { planner.plan(item, count) }
                }) { wood, count ->
                    if (!onMainThread { stillActive() }) return@prepareDiamondHandles "Handle preparation interrupted."
                    acquireLeaf(agent, planner, wood, count, log, depth + 1)
                        ?: if (!onMainThread { stillActive() }) "Handle preparation interrupted." else null
                }?.let { return it }
            }
        }

        val blocks = strategy.blocks.joinToString(",")
        var r = MineTool.mine(agent, strategy.blocks, n)
        log += "mine $blocks x$n: ${r.firstLine()}"

        // nothing reachable at the wrong depth is a location problem, go to the ore's Y once and retry
        val playerY = agent.client.player?.blockPosition()?.y
        if (strategy.preferredY != null && playerY != null &&
            abs(playerY - strategy.preferredY) > Y_RELOCATE_SLACK &&
            r.code == ToolCodes.NOT_FOUND
        ) {
            val rr = GoToYLevelTool.perform(agent, mapOf("y" to strategy.preferredY))
            log += "goToYLevel ${strategy.preferredY}: ${rr.firstLine()}"
            if (rr.status != ToolStatus.OK) return rr.text
            r = MineTool.mine(agent, strategy.blocks, n)
            log += "mine $blocks x$n (at Y=${strategy.preferredY}): ${r.firstLine()}"
        }

        return miningBlocker(r)
    }

    // A partial haul may be retried, a hazard stop or failed route may not.
    private fun miningBlocker(result: ToolResult): String? =
        result.blocker ?: result.text.takeIf { !result.succeeded || result.code == ToolCodes.BLOCKED }

    // limited per pass, baritone's farm process can idle waiting for regrowth
    private const val FARM_WINDOW_MS = 60_000L
    private const val FARM_SCAN_RADIUS = 48

    private suspend fun farmLeaf(
        agent: Agent,
        id: Identifier,
        strategy: AcquisitionStrategy.Farm,
        log: MutableList<String>
    ): String? {
        if (agent.fairPlay) return "Explore for a field and harvest visible mature ${strategy.blocks.joinToString("/")} crops with mine before retrying."
        if (!agent.navigation.isAvailable) return "farming ${id.path} requires Baritone"
        val planted = strategy.blocks.any {
            agent.worldReader.findBlocksFast(Identifier.parse(it), 1, FARM_SCAN_RADIUS).isNotEmpty()
        }
        if (!planted) {
            return "no ${strategy.blocks.joinToString("/")} planted within $FARM_SCAN_RADIUS blocks; " +
                "find a village farm or plant some first, then call obtain again"
        }

        val before = countOf(agent, id)
        val result = agent.navigation.farm(FARM_SCAN_RADIUS, FARM_WINDOW_MS)
        DropPickup.sweep(agent, 16.0)
        val gained = countOf(agent, id) - before
        log += "farm ${strategy.blocks.joinToString("/")}: +$gained ${id.path} ($result)"

        return if (gained > 0) null
        else "farmed the ${strategy.blocks.joinToString("/")} field but harvested no ${id.path}: " +
            "the crops are probably not mature yet; wait for growth (or plant more), then call obtain again"
    }

    internal fun huntSearchStop(
        strategy: AcquisitionStrategy.Hunt, misses: Int, result: ToolResult, survivalHelper: Boolean = false
    ): String? {
        if (result.code == ToolCodes.BLOCKED) return result.blocker ?: result.firstLine()
        // Check alternative sources nearby (e.g. horses for leather) before advising an ascent.
        if (result.blocker != null) return result.blocker.takeIf { misses >= strategy.entities.size }
        if (misses < 2) return null
        val advice = HuntEntityTool.daylightAdvice(strategy.entities, survivalHelper)
        val note = strategy.note ?: if (advice == null) "wrong biome, time of day, or light level" else "check the biome"
        val miss = "no ${strategy.entities.joinToString("/")} found nearby ($note)"
        return if (advice != null) "$miss. $advice"
        else "$miss; move to where they spawn (or wait for night), then call obtain again"
    }

    private suspend fun huntLeaf(
        agent: Agent,
        id: Identifier,
        strategy: AcquisitionStrategy.Hunt,
        n: Int,
        log: MutableList<String>,
        depth: Int
    ): String? {
        val maxAttempts = n * 2 + 3
        var attempts = 0
        var consecutiveNotFound = 0
        var lastFailure: String? = null

        while (countOf(agent, id) < n && attempts++ < maxAttempts) {
            if (strategy.preferShear && shearAttempt(agent, strategy, log, depth)) {
                DropPickup.sweep(agent, 12.0)
                consecutiveNotFound = 0
                continue
            }

            val entity = strategy.entities[(attempts - 1) % strategy.entities.size]
            val r = HuntEntityTool.perform(agent, mapOf("entityType" to entity, "count" to 1, "maxLegs" to 3))
            log += "hunt $entity (for ${id.path}): ${r.firstLine()}"

            if (r.status == ToolStatus.CANCELLED) return r.text
            if (r.code == ToolCodes.NOT_FOUND || r.code == ToolCodes.BLOCKED) {
                val helper = onMainThread { agent.activeSurvivalHelper() }
                huntSearchStop(strategy, ++consecutiveNotFound, r, helper)?.let { return it }
                if (r.blocker != null) continue
            } else {
                consecutiveNotFound = 0
                if (r.code == ToolCodes.ENGAGE_FAILED || r.code == ToolCodes.UNREACHABLE) lastFailure = r.firstLine()
            }

            DropPickup.sweep(agent, 12.0)
        }

        val have = countOf(agent, id)
        return if (have >= n) null
        else lastFailure
            ?: "hunted ${strategy.entities.joinToString("/")} but only got $have/$n ${id.path} " +
                "in $maxAttempts attempts (drops are random; call obtain again to keep hunting)"
    }

    private suspend fun fishLeaf(agent: Agent, id: Identifier, n: Int, log: MutableList<String>, depth: Int): String? {
        val rod = Identifier.parse("fishing_rod")
        if (countOf(agent, rod) == 0) {
            if (depth >= MAX_DEPTH) return "need a fishing_rod (3 stick + 2 string) to fish for ${id.path}"
            val sub = obtain(agent, rod, 1, depth + 1)
            log += "obtain fishing_rod: ${sub.firstLine()}"
            if (countOf(agent, rod) == 0)
                return "need a fishing_rod to fish for ${id.path} and obtaining one failed: ${sub.blocker ?: sub.firstLine()}"
        }
        val goal = countOf(agent, id) + n
        val r = FishTool.fish(agent, catches = (n * 2 + 1).coerceAtMost(10), wanted = id) { countOf(agent, id) >= goal }
        log += "fish for ${id.path}: ${r.firstLine()}"
        // partial haul gets another pass, no water / no bites / hooked mob is a blocker
        return if (r.succeeded) null else r.firstLine()
    }

    private suspend fun shearAttempt(
        agent: Agent,
        strategy: AcquisitionStrategy.Hunt,
        log: MutableList<String>,
        depth: Int
    ): Boolean {
        val shears = Identifier.parse("shears")
        if (countOf(agent, shears) == 0 && depth < MAX_DEPTH) {
            val sub = obtain(agent, shears, 1, depth + 1)
            log += "obtain shears (to shear instead of kill): ${sub.firstLine()}"
        }
        if (countOf(agent, shears) == 0) return false
        val r = InteractEntityTool.shear(agent, strategy.entities.first())
        log += "shear ${strategy.entities.first()}: ${r.firstLine()}"
        return r.status == ToolStatus.OK
    }

    // Acquisition asks for additional blocks. Casting stops at a total inventory count.
    internal fun obsidianTarget(held: Int, missing: Int): Int =
        (held.toLong() + missing).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private suspend fun interactLeaf(
        agent: Agent,
        id: Identifier,
        n: Int,
        log: MutableList<String>,
        depth: Int
    ): String? = when (id.path) {
        "water_bucket" -> fillBucket(agent, "water", log, depth)
        "lava_bucket" -> fillBucket(agent, "lava", log, depth)
        "milk_bucket" -> milkBucket(agent, log, depth)
        "obsidian" -> ObsidianCasting.cast(agent, obsidianTarget(countOf(agent, id), n), log) { itemId, count ->
            if (depth >= MAX_DEPTH) "skipped: acquisition chain too deep at ${itemId.path}"
            else obtain(agent, itemId, count, depth + 1).text
        }
        else -> "no interaction chain implemented for ${id.path}"
    }

    private suspend fun ensureBucket(agent: Agent, log: MutableList<String>, depth: Int): String? {
        val bucket = Identifier.parse("bucket")
        if (countOf(agent, bucket) > 0) return null
        if (depth >= MAX_DEPTH) return "need an empty bucket (craft from 3 iron ingots) first"
        val sub = obtain(agent, bucket, 1, depth + 1)
        log += "obtain bucket: ${sub.firstLine()}"
        return if (countOf(agent, bucket) > 0) null
        else "need an empty bucket (3 iron ingots) and obtaining one failed: " +
            (sub.text.lineSequence().lastOrNull()?.trim() ?: "")
    }

    private suspend fun fillBucket(agent: Agent, fluid: String, log: MutableList<String>, depth: Int): String? {
        val kind = if (fluid == "lava") FluidKind.LAVA else FluidKind.WATER
        var blocked: String? = null
        val ready: suspend () -> Boolean = {
            if (kind == FluidKind.LAVA) blocked = onMainThread { helperTripBlocker(agent) }
            blocked == null
        }
        // Obtaining an empty bucket can itself start a descent for iron.
        if (!ready()) return blocked
        ensureBucket(agent, log, depth)?.let { return it }
        val filledId = Identifier.parse(kind.filledBucketId)
        val before = countOf(agent, filledId)
        val pools = if (kind == FluidKind.LAVA) FluidLogistics.ensureLavaPool(agent, desiredSources = 1, log = log, ready = ready)
        else FluidLogistics.findPools(agent, FluidKind.WATER, radius = 128, desiredSources = 1)
        blocked?.let { return it }
        if (pools.isEmpty()) {
            return "no reachable $fluid source within 128 blocks; explore to find $fluid, then call obtain again"
        }
        val got = FluidLogistics.scoop(agent, kind, count = 1, desiredPoolSources = 1, knownPools = pools, ready = ready)
        blocked?.let { return it }
        val after = countOf(agent, filledId)
        log += "fill bucket with $fluid (+$got)"
        return if (after > before) null
        else "filling the bucket with $fluid failed: no safe reachable rim with line of sight to a source block"
    }

    private suspend fun milkBucket(agent: Agent, log: MutableList<String>, depth: Int): String? {
        ensureBucket(agent, log, depth)?.let { return it }
        val r = InteractEntityTool.milk(agent)
        log += "milkCow: ${r.firstLine()}"
        return if (countOf(agent, Identifier.parse("milk_bucket")) > 0) null else r.firstLine()
    }

    private fun strategyFor(planner: CraftPlanner, id: Identifier): AcquisitionStrategy = planner.resolve(id).strategy

    private suspend fun scriptedLeaf(
        agent: Agent,
        planner: CraftPlanner,
        id: Identifier,
        s: AcquisitionStrategy.Scripted,
        n: Int,
        log: MutableList<String>,
        depth: Int,
        pendingSteps: List<CraftStep>,
        failed: Set<AcquisitionStrategy.Scripted>
    ): String? {
        val before = countOf(agent, id)
        val r = agent.scriptEngine.callPackProvider(s.pack, s.key, id.toString(), n, depth)
        log += "script ${s.pack} for ${idString(id)} x$n: ${r.firstLine()}"
        if (countOf(agent, id) > before) return null
        val skipped = failed + s
        val next = AcquisitionRegistry.resolve(id, planner.acquisition) { it in skipped }
        log += "pack ${s.pack}'s script got no ${idString(id)}, falling back to ${next.source}"
        return when (val strategy = next.strategy) {
            is AcquisitionStrategy.Craft -> agent.crafting.craft(id, n).let { c -> if (c.success) null else c.message.firstLine() }
            is AcquisitionStrategy.Unobtainable -> "pack ${s.pack}'s script failed (${r.blocker ?: r.firstLine()}) and nothing else makes ${idString(id)}"
            else -> runLeaf(agent, planner, id, strategy, n, log, depth, pendingSteps, skipped)
        }
    }

    private suspend fun processLeaf(
        agent: Agent,
        id: Identifier,
        s: AcquisitionStrategy.Process,
        n: Int,
        log: MutableList<String>,
        depth: Int
    ): String? {
        val batches = (n + s.recipe.count - 1) / s.recipe.count
        val loads = mutableListOf<Pair<Identifier, Int>>()
        for (input in s.recipe.inputs) {
            val need = if (input.keep) input.count else input.count * batches
            val rep = input.accepted.firstOrNull { countOf(agent, it) >= need }
                ?: input.accepted.maxByOrNull { countOf(agent, it) }?.takeIf { countOf(agent, it) > 0 }
                ?: input.accepted.first()
            if (countOf(agent, rep) < need) {
                if (depth >= MAX_DEPTH) return "need $need ${idString(rep)} for ${idString(id)}; get it first"
                val sub = obtain(agent, rep, need, depth + 1)
                log += "obtain ${idString(rep)} x$need (input for ${idString(id)}): ${sub.firstLine()}"
                if (countOf(agent, rep) == 0) return "no ${idString(rep)} to process into ${idString(id)}: ${sub.blocker ?: sub.firstLine()}"
            }
            loads += rep to minOf(need, countOf(agent, rep))
        }
        val used = loads.zip(s.recipe.inputs).filter { !it.second.keep }
        val want = (used.minOfOrNull { (load, input) -> load.second / input.count } ?: batches) * s.recipe.count
        return ProcessRunner.run(agent, s.machine, id, want.coerceAtMost(n).coerceAtLeast(1), loads, log, s.recipe.inputs.map { it.role }) { item ->
            if (depth >= MAX_DEPTH) "acquisition chain too deep" else obtain(agent, item, 1, depth + 1).let { if (it.succeeded) null else it.blocker ?: it.firstLine() }
        }
    }

    private fun describeLeaf(agent: Agent, planner: CraftPlanner, id: Identifier): String =
        when (val s = strategyFor(planner, id)) {
            is AcquisitionStrategy.Mine -> buildString {
                append("mine ${s.blocks.joinToString("/")}")
                s.preferredY?.let { append(" near Y=$it") }
                s.requiredDimension?.let { append(" (in the ${it.name.lowercase()})") }
                val check = MiningRequirements.check(agent, s.blocks.first())
                if (check.requiredTool != null) append(" (needs ${check.requiredTool}: not held, obtain it first)")
                else append(" (tool: held)")
            }
            is AcquisitionStrategy.Hunt -> buildString {
                append("hunt ${s.entities.joinToString("/")}")
                if (s.preferShear) append(" (shears if possible)")
                s.requiredDimension?.let { append(" in the ${it.name.lowercase()}") }
                s.note?.let { append(" ($it)") }
            }
            is AcquisitionStrategy.Farm -> buildString {
                append("harvest ${s.blocks.joinToString("/")} (farm process, mature crops only)")
                s.requiredDimension?.let { append(" in the ${it.name.lowercase()}") }
            }
            is AcquisitionStrategy.Smelt -> "smelt ${s.input} in a furnace"
            is AcquisitionStrategy.Process -> "process in ${s.machine.id} (${s.machine.blocks.joinToString("/") { idString(Identifier.parse(it)) }}) from " +
                s.recipe.inputs.joinToString(" + ") { "${it.count}x ${it.accepted.joinToString("/") { a -> idString(a) }}" } +
                " -> ${s.recipe.count}x per batch"
            is AcquisitionStrategy.Fish -> "fish with a fishing_rod at open water (${s.note})"
            is AcquisitionStrategy.Interact -> s.description
            is AcquisitionStrategy.Scripted -> "scripted by pack ${s.pack}: ${s.description}"
            is AcquisitionStrategy.Unobtainable -> s.reason
            is AcquisitionStrategy.Craft -> "craft ${idString(id)} from its recipe"
        }

    private fun countOf(agent: Agent, id: Identifier): Int = agent.inventoryOps.countItem(id)

    private val CHEST_UNREACHABLE = setOf(ToolCodes.UNREACHABLE, ToolCodes.TIMEOUT, ToolCodes.OPEN_FAILED)

    private fun String.firstLine(): String = lineSequence().first().trim()
}
