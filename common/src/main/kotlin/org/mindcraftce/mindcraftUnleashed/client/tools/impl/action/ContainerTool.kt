package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.mindcraftce.mindcraftUnleashed.client.skills.ItemNames
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ShulkerBoxMenu
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.MenuSlot
import org.mindcraftce.mindcraftUnleashed.client.skills.PathResult
import org.mindcraftce.mindcraftUnleashed.client.skills.SlotCondition
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.LoadoutPolicy
import org.mindcraftce.mindcraftUnleashed.core.agent.StashMode
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.tools.ofPath
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolStatus
import org.mindcraftce.mindcraftUnleashed.client.tools.TypedTool
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.listArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.world.idString

object ContainerTool : TypedTool {
    override val name = "container"
    override val description = "Use any block with an inventory screen (chest, barrel, shulker box, furnace, stonecutter, modded " +
        "machines): open (lists contents), deposit/withdraw an item, stash (bulk-deposit excess/valuables/all_except_gear while keeping " +
        "your adventure kit), packUp (withdraw as many items as fit for moving base), move items between slot indices, click a menu button, " +
        "wait for a slot to change/fill/empty, or close. keepOpen=true keeps the screen open for the next call."
    override val parameters = listOf(
        ToolParameter("action", "string", "What to do",
            enum = listOf("open", "deposit", "withdraw", "stash", "packUp", "move", "button", "wait", "close")),
        ToolParameter("x", "integer", "X coordinate of the block (not needed for close)", required = false),
        ToolParameter("y", "integer", "Y coordinate of the block", required = false),
        ToolParameter("z", "integer", "Z coordinate of the block", required = false),
        ToolParameter("item", "string", "Item to move, like 'iron_ingot'; for button, the output to select", required = false),
        ToolParameter("count", "integer", "How many to move (default 64)", required = false),
        ToolParameter("mode", "string", "For stash: excess (default, keeps kit), valuables, or all_except_gear",
            required = false, enum = listOf("excess", "valuables", "all_except_gear")),
        ToolParameter("ownership", "string", "Optional ownership tag to record: own, shared, other_player, world_loot",
            required = false, enum = listOf("own", "shared", "other_player", "world_loot")),
        ToolParameter("label", "string", "Optional label for this chest (like 'ores', 'food', 'building')", required = false),
        ToolParameter("slot", "string", "Block slot index(es) for deposit/withdraw/wait, like '0' or '0,1' (from open)", required = false),
        ToolParameter("from", "integer", "move: source slot index", required = false),
        ToolParameter("to", "integer", "move: destination slot index", required = false),
        ToolParameter("button", "integer", "button: menu button id", required = false),
        ToolParameter("condition", "string", "wait: change (default), filled or empty", required = false),
        ToolParameter("timeout", "integer", "wait: seconds to wait (default 30, max 300)", required = false),
        ToolParameter("keepOpen", "boolean", "Leave the screen open after this call (default false)", required = false)
    )
    override val isAction = true
    override val timeoutMs = 330_000L

    private const val MAX_WAIT_S = 300

    private class Held(val pos: BlockPos, val menu: AbstractContainerMenu)
    @Volatile private var held: Held? = null

    override suspend fun perform(agent: Agent, args: Map<String, Any?>): ToolResult {
        val action = args.stringArg("action")?.lowercase()
        if (action == "close") return close(agent)
        val (x, y, z) = args.coordsArg() ?: return ToolResult.failed(
            "Include action and integer x, y, z of the container inside args. " +
                """To store an item add "action":"deposit" alongside item and count.""",
            ToolCodes.BAD_ARGS
        )
        val pos = BlockPos(x, y, z)
        val keepOpen = args.boolArg("keepOpen")
        val count = args.intArg("count") ?: 64
        val item = args.stringArg("item")?.takeIf { it.isNotBlank() }?.let(ItemNames::resolve)
        val slots = args.listArg("slot")?.mapNotNull { it.toIntOrNull() }
        val ownership = args.stringArg("ownership")?.let(ContainerOwnership::parse)
        val label = args.stringArg("label").orEmpty()
        val dim = agent.currentDimension()
        val existingRecord = agent.memoryBank.world.containerAt(WorldPos(x, y, z, dim))
        if (existingRecord?.ownership?.isOtherPlayerProperty == true && ownership == null &&
            action in setOf("withdraw", "packup", "stash", "deposit")
        ) {
            return ToolResult.blocked(
                "Refused to $action at ${pos.text()}: this container is marked as another player's property" +
                    (existingRecord.ownerName?.let { " ($it)" } ?: "") + ". Respect player chests or explicitly tag ownership='shared' if you were given permission.",
                "other player's container",
                ToolCodes.BLOCKED
            )
        }
        return when (action) {
            "open" -> withMenu(agent, pos, keepOpen, ownership, label) { menu -> open(agent, pos, menu) }
            "deposit" -> {
                item ?: return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
                withMenu(agent, pos, keepOpen, ownership, label) { menu -> deposit(agent, pos, menu, item, count, slots) }
            }
            "withdraw" -> {
                if (item == null && slots == null) return ToolResult.failed("No item specified", ToolCodes.BAD_ARGS)
                withMenu(agent, pos, keepOpen, ownership, label) { menu -> withdrawFrom(agent, pos, menu, item, count, slots) }
            }
            "stash" -> {
                val mode = StashMode.parse(args.stringArg("mode")) ?: StashMode.EXCESS
                withMenu(agent, pos, keepOpen, ownership, label) { menu -> stash(agent, pos, menu, mode) }
            }
            "packup" -> {
                withMenu(agent, pos, keepOpen, ownership, label) { menu -> packUp(agent, pos, menu) }
            }
            "move" -> {
                val from = args.intArg("from") ?: return ToolResult.failed("move needs 'from' and 'to' slot indices", ToolCodes.BAD_ARGS)
                val to = args.intArg("to") ?: return ToolResult.failed("move needs 'from' and 'to' slot indices", ToolCodes.BAD_ARGS)
                withMenu(agent, pos, keepOpen, ownership, label) { menu ->
                    val n = agent.menuOps.move(menu, from, to, count)
                    if (n > 0) ToolResult.ok("Moved $n from slot $from to slot $to. ${summary(agent, menu)}")
                    else ToolResult.failed("Moved nothing from slot $from to slot $to (empty source, different item in the " +
                        "destination, or the slot refuses it). ${summary(agent, menu)}", ToolCodes.MISSING_ITEM)
                }
            }
            "button" -> {
                val button = args.intArg("button")
                if (button == null && item == null) return ToolResult.failed("button needs a 'button' id or the output 'item' to select", ToolCodes.BAD_ARGS)
                withMenu(agent, pos, keepOpen, ownership, label) { menu -> button(agent, menu, button, item) }
            }
            "wait" -> {
                val slot = slots?.firstOrNull() ?: return ToolResult.failed("wait needs a block 'slot' index", ToolCodes.BAD_ARGS)
                val condition = SlotCondition.parse(args.stringArg("condition"))
                    ?: return ToolResult.failed("condition must be change, filled or empty", ToolCodes.BAD_ARGS)
                val timeoutS = (args.intArg("timeout") ?: 30).coerceIn(1, MAX_WAIT_S)
                withMenu(agent, pos, keepOpen, ownership, label) { menu ->
                    val s = agent.menuOps.waitSlot(menu, slot, condition, timeoutS * 1000L)
                    if (s != null) ToolResult.ok("Slot $slot ${condition.name.lowercase()}: ${slotText(s)}. ${summary(agent, menu)}")
                    else ToolResult.failed("Slot $slot did not ${condition.name.lowercase()} within ${timeoutS}s. ${summary(agent, menu)}", ToolCodes.TIMEOUT)
                }
            }
            else -> ToolResult.failed(
                """Set "action" inside args. Add "action":"deposit" to store an item or "action":"withdraw" to take one. """ +
                    """To inspect first useTool(name="container", args='{"action":"open","x":$x,"y":$y,"z":$z}'). """ +
                    "Other actions: stash, packUp, move, button, wait, close.",
                ToolCodes.BAD_ARGS
            )
        }
    }

    internal suspend fun heldMenu(agent: Agent): AbstractContainerMenu? {
        val h = held ?: return null
        return h.menu.takeIf { onMainThread { agent.client.player?.containerMenu === h.menu } }
    }

    // Only the private recovery routine uses this entry point. Confirm which server
    // inventory actually opened before moving a stack, even after a delayed interaction.
    internal suspend fun recoveryWithdrawal(
        agent: Agent, pos: BlockPos, item: Identifier, count: Int, valid: () -> Boolean
    ): ToolResult {
        val reason = "Recovery chest changed or is no longer available."
        val blocked = ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
        val server = agent.client.singleplayerServer ?: return blocked
        val player = agent.client.player ?: return blocked
        val world = agent.client.level ?: return blocked
        return withMenu(agent, pos, false) { menu ->
            if (menu !is ChestMenu || menu.rowCount != 3) return@withMenu blocked
            val matched = withContext(server.asCoroutineDispatcher()) {
                val remote = server.playerList.getPlayer(player.uuid)?.containerMenu as? ChestMenu
                remote != null && remote.containerId == menu.containerId && remote.carried.isEmpty &&
                    remote.slots.first().container === server.getLevel(world.dimension())?.getBlockEntity(pos)
            }
            if (!matched || !onMainThread { valid() && player.containerMenu === menu && menu.carried.isEmpty })
                return@withMenu blocked
            withdrawFrom(agent, pos, menu, item, count, null)
        }
    }

    internal suspend fun withdraw(agent: Agent, pos: BlockPos, item: Identifier, count: Int): ToolResult =
        withMenu(agent, pos, keepOpen = false) { menu -> withdrawFrom(agent, pos, menu, item, count, null) }

    private suspend fun open(agent: Agent, pos: BlockPos, menu: AbstractContainerMenu): ToolResult {
        val slots = agent.menuOps.slots(menu)
        if (menu is ChestMenu) {
            val items = slots.filter { it.block && !it.isEmpty }.map { "${it.item!!.path} x ${it.count}" }
            return ToolResult.ok(if (items.isEmpty()) "Chest at ${pos.text()} is empty" else "Chest at ${pos.text()} contains:\n${items.joinToString("\n")}")
        }
        return ToolResult.ok("${blockName(agent, pos)} at ${pos.text()}: ${agent.menuOps.describe(menu, slots)}")
    }

    private suspend fun deposit(agent: Agent, pos: BlockPos, menu: AbstractContainerMenu, item: Identifier, count: Int, targets: List<Int>?): ToolResult {
        val moved = agent.menuOps.deposit(menu, item, count, targets)
        val into = targets?.let { " (slot ${it.joinToString(",")})" } ?: ""
        return when {
            moved > 0 -> ToolResult.ok("Deposited $moved ${idString(item)} into ${blockName(agent, pos).lowercase()} at ${pos.text()}$into" + tail(agent, menu))
            agent.inventoryOps.countItem(item) == 0 -> ToolResult.failed("No '${idString(item)}' found in inventory to deposit", ToolCodes.MISSING_ITEM)
            else -> ToolResult.failed("Couldn't deposit ${idString(item)}$into: the block has no free slot that takes it. ${summary(agent, menu)}", ToolCodes.MISSING_ITEM)
        }
    }

    private suspend fun withdrawFrom(agent: Agent, pos: BlockPos, menu: AbstractContainerMenu, item: Identifier?, count: Int, sources: List<Int>?): ToolResult {
        val before = item?.let { agent.inventoryOps.countItem(it) }
        val moved = agent.menuOps.withdraw(menu, item, count, sources)
        val what = item?.let { idString(it) } ?: "items"
        val from = sources?.let { " (slot ${it.joinToString(",")})" } ?: ""
        return when {
            moved > 0 -> ToolResult.ok("Withdrew $moved $what from ${blockName(agent, pos).lowercase()} at ${pos.text()}$from" + tail(agent, menu))
            before != null && agent.inventoryOps.countItem(item) > before ->
                ToolResult.ok("Withdrew ${agent.inventoryOps.countItem(item) - before} $what from ${blockName(agent, pos).lowercase()} at ${pos.text()}")
            else -> ToolResult.failed("No '$what' found in ${blockName(agent, pos).lowercase()} at ${pos.text()}$from", ToolCodes.MISSING_ITEM)
        }
    }

    // output item wins over button id, callers might send button=0 by default
    private suspend fun button(agent: Agent, menu: AbstractContainerMenu, button: Int?, item: Identifier?): ToolResult {
        if (item == null && button != null) {
            return if (agent.menuOps.clickButton(menu, button)) ToolResult.ok("Clicked button $button. ${summary(agent, menu)}")
            else ToolResult.failed("The menu refused button $button. ${summary(agent, menu)}", ToolCodes.BAD_ARGS)
        }
        val outputs = agent.menuOps.slots(menu).filter { it.block }.map { it.index }
        item ?: return ToolResult.failed("button needs a 'button' id or the output 'item' to select", ToolCodes.BAD_ARGS)
        val chosen = agent.menuOps.selectOutputByButton(menu, item, outputs)
            ?: return ToolResult.failed("No button of this menu makes ${idString(item)} from what is loaded. Deposit the right " +
                "input first. ${summary(agent, menu)}", ToolCodes.NOT_FOUND)
        return ToolResult.ok("Button $chosen selects ${idString(item)}. ${summary(agent, menu)}")
    }

    private suspend fun close(agent: Agent): ToolResult {
        val h = held
        held = null
        val open = onMainThread {
            val player = agent.client.player ?: return@onMainThread false
            val any = player.containerMenu !== player.inventoryMenu
            if (any) player.closeContainer()
            any
        }
        return ToolResult.ok(if (open) "Closed the ${h?.let { "screen at ${it.pos.text()}" } ?: "open screen"}" else "No screen was open")
    }

    private suspend fun stash(agent: Agent, pos: BlockPos, menu: AbstractContainerMenu, mode: StashMode): ToolResult {
        val (_, _, items) = onMainThread { agent.botState.getInventorySenseSummary() }
        val plan = LoadoutPolicy.computeStashPlan(items, mode)
        if (plan.isEmpty()) {
            return ToolResult.ok("Nothing to stash (${mode.wire} mode keeps the adventure kit and gear).")
        }
        val moved = mutableListOf<String>()
        var chestFull = false
        for (transfer in plan) {
            val id = ItemNames.resolve(transfer.itemId) ?: continue
            val deposited = agent.menuOps.deposit(menu, id, transfer.count, null)
            if (deposited > 0) moved += "${idString(id)} x$deposited"
            if (deposited < transfer.count) {
                chestFull = true
                if (deposited == 0) break
            }
        }
        val kind = blockName(agent, pos).lowercase()
        if (moved.isEmpty()) {
            return ToolResult.failed("Could not stash items into $kind at ${pos.text()}: the container appears full.", ToolCodes.MISSING_ITEM)
        }
        val fullNote = if (chestFull) " Container ran out of room; craft/use another chest for the rest." else ""
        return ToolResult.ok("Stashed (${mode.wire}) into $kind at ${pos.text()}: ${moved.joinToString(", ")}.$fullNote")
    }

    private suspend fun packUp(agent: Agent, pos: BlockPos, menu: AbstractContainerMenu): ToolResult {
        val blockSlots = agent.menuOps.slots(menu).filter { it.block && !it.isEmpty }
        if (blockSlots.isEmpty()) {
            return ToolResult.ok("${blockName(agent, pos)} at ${pos.text()} is already empty.")
        }
        val taken = LinkedHashMap<String, Int>()
        for (slot in blockSlots) {
            val id = slot.item ?: continue
            val pulled = agent.menuOps.withdraw(menu, id, slot.count, listOf(slot.index))
            if (pulled > 0) taken.merge(idString(id), pulled, Int::plus)
            else break // inventory full
        }
        val remaining = agent.menuOps.slots(menu).filter { it.block && !it.isEmpty }
        val takenText = if (taken.isEmpty()) "nothing (inventory full)" else taken.entries.joinToString(", ") { "${it.key} x${it.value}" }
        val remText = if (remaining.isEmpty()) "Container is now empty." else "${remaining.size} stack(s) still remain inside (another trip or shulker box needed)."
        return if (taken.isEmpty()) ToolResult.partial("Packed up $takenText from ${pos.text()}. $remText", ToolCodes.INCOMPLETE)
        else ToolResult.ok("Packed up from ${pos.text()}: $takenText. $remText")
    }

    // A temporary sight failure is not evidence that a remembered chest is gone.
    internal fun sightBlocker(): ToolResult {
        val reason = "Move into sight of the container before opening it."
        return ToolResult.blocked(reason, reason, ToolCodes.BLOCKED)
    }

    private suspend fun withMenu(
        agent: Agent,
        pos: BlockPos,
        keepOpen: Boolean,
        ownership: ContainerOwnership? = null,
        label: String = "",
        block: suspend (AbstractContainerMenu) -> ToolResult
    ): ToolResult {
        val menu = reuse(agent, pos) ?: run {
            when (val nav = agent.navigation.goToGetBlock(pos)) {
                PathResult.FAILED -> return ToolResult.ofPath(nav, "Could not find path to the ${blockName(agent, pos).lowercase()} at ${pos.text()}")
                PathResult.TIMEOUT -> return ToolResult.ofPath(nav, "Timed out navigating to ${pos.text()}")
                PathResult.CANCELLED -> return ToolResult.ofPath(nav, "Navigation to ${pos.text()} cancelled")
                else -> {}
            }
            if (!onMainThread { agent.worldReader.canSee(pos) })
                return sightBlocker()
            agent.blockInteraction.interactAndAwait(pos)
                ?: return ToolResult.failed("Failed to open the ${blockName(agent, pos).lowercase()} at ${pos.text()} " +
                    "(no screen opened: not a container, or out of reach)", ToolCodes.OPEN_FAILED)
        }
        var keep = false
        try {
            val result = block(menu)
            keep = keepOpen && result.status != ToolStatus.CANCELLED
            return result
        } finally {
            val storageSlots = when (menu) {
                is ChestMenu -> menu.rowCount * 9
                is ShulkerBoxMenu -> 27
                else -> 0
            }
            if (storageSlots > 0) {
                val (contents, freeSlots, rawBlockType, dim) = onMainThread {
                    val stacks = (0 until storageSlots).map { menu.slots[it].item }
                    val counts = stacks.filter { !it.isEmpty }
                        .groupingBy { it.itemId }.fold(0) { sum, stack -> sum + stack.count }
                    val free = stacks.count { it.isEmpty }
                    val bType = agent.client.level?.getBlockState(pos)?.block?.let { BuiltInRegistries.BLOCK.getKey(it).path } ?: "chest"
                    if (ownership != null && menu is ChestMenu && agent.client.player?.containerMenu === menu)
                        agent.expeditionBank.noteOwnership(agent, pos, ownership)
                    Quad(counts, free, bType, agent.currentDimension())
                }
                agent.containerMemory.record(
                    pos = pos,
                    counts = contents,
                    dimension = dim,
                    blockType = rawBlockType,
                    ownership = ownership,
                    label = label,
                    freeSlots = freeSlots
                )
            }
            if (keep) held = Held(pos, menu)
            else {
                held = null
                cleanup { onMainThread { agent.client.player?.let { if (it.containerMenu === menu) it.closeContainer() } } }
            }
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private suspend fun reuse(agent: Agent, pos: BlockPos): AbstractContainerMenu? {
        val h = held ?: return null
        val open = onMainThread { agent.client.player?.containerMenu === h.menu }
        if (h.pos == pos && open) return h.menu
        held = null
        if (open) onMainThread { agent.client.player?.closeContainer() }
        return null
    }

    private suspend fun blockName(agent: Agent, pos: BlockPos): String = onMainThread {
        if (!agent.worldReader.canSee(pos)) return@onMainThread "Block"
        agent.client.level?.getBlockState(pos)?.block?.let { BuiltInRegistries.BLOCK.getKey(it) }?.let { idString(it) }
            ?.let { if (':' in it) it else it.replace('_', ' ').replaceFirstChar { c -> c.uppercase() } } ?: "Block"
    }

    private suspend fun summary(agent: Agent, menu: AbstractContainerMenu): String {
        val block = agent.menuOps.slots(menu).filter { it.block && !it.isEmpty }
        return if (block.isEmpty()) "Block slots now empty." else "Block slots now: " + block.joinToString(", ") { "${it.index}: ${slotText(it)}" } + "."
    }

    private suspend fun tail(agent: Agent, menu: AbstractContainerMenu): String =
        if (menu is ChestMenu) "" else ". ${summary(agent, menu)}"

    private fun slotText(s: MenuSlot) = if (s.isEmpty) "empty" else "${idString(s.item!!)} x${s.count}"

    private fun BlockPos.text() = "($x, $y, $z)"
}
