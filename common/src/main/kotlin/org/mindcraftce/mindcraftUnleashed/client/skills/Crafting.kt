package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay
import net.minecraft.world.item.crafting.display.SlotDisplayContext
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.resources.Identifier
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt
import org.mindcraftce.mindcraftUnleashed.core.fixed
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolCodes
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolResult
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.world.WorldReader
import org.mindcraftce.mindcraftUnleashed.client.world.idString

data class CraftResult @JvmOverloads constructor(
    val success: Boolean,
    val amountCrafted: Int,
    val message: String,
    val outputBlocked: Boolean = false
)
data class SmeltResult(val success: Boolean, val amountSmelted: Int, val message: String, val needsFuel: Boolean = false)

// A table left standing is reusable. A loose table beside a full pack will despawn.
internal suspend fun recoverTable(
    canCollect: suspend () -> Boolean,
    approach: suspend () -> Unit,
    dig: suspend () -> Unit
) {
    if (!canCollect()) return
    approach()
    if (canCollect()) dig()
}

private fun outputFailure(item: String, total: Int, full: Boolean): CraftResult {
    val progress = if (total > 0) "Collected $total $item so far. " else ""
    val reason = if (full) "Inventory full. No room for $item. Free slots by stashing spare stacks " +
        "or use drop(junk=true,count=5) on safe open ground, then retry."
    else "Could not collect $item from the crafting grid. Check inventory before retrying."
    return CraftResult(false, total, progress + reason, outputBlocked = true)
}

internal data class CraftSpace(val held: Int, val room: Int)

// Check after the ingredients have moved to the grid. A recipe can free a slot itself.
internal suspend fun collectCraftOutput(
    item: String, preview: Int, total: Int, space: CraftSpace?, quickMove: suspend () -> Int
): CraftResult {
    if (space != null && space.room < preview) return outputFailure(item, total, full = true)
    val after = quickMove()
    val gained = if (space == null) preview else (after - space.held).coerceAtLeast(0)
    val collected = total + gained
    if (gained < preview) return outputFailure(item, collected, full = false)
    return CraftResult(true, collected, "Crafted $collected $item")
}

// Keep the original blocker through nested setup (e.g. a table needed to craft a furnace).
internal fun CraftResult.stationBlocker(station: String, full: Boolean): CraftResult? = when {
    outputBlocked -> this
    !success && full -> outputFailure(station, 0, full = true)
    else -> null
}

// Craft reports deficits, but obtain takes an inventory total. Lead with the next
// call so even a shortened tool result carries the prerequisite into the next task.
internal fun acquisitionHint(
    item: String,
    missing: Map<Identifier, Int>,
    held: (Identifier) -> Int
): String {
    val (id, deficit) = missing.entries.first()
    val have = held(id)
    val raw = idString(id)
    val rest = missing.entries.drop(1).joinToString(", ") { "${it.value}x ${idString(it.key)}" }
    return "Cannot craft '$item'. Next use obtain(item=\"$raw\", count=${have + deficit}) " +
        "(have $have, need $deficit more). " +
        (if (rest.isEmpty()) "" else "Also missing $rest. ") +
        "Retry craft only after gathering the missing materials."
}

private val LOG_BLOCKS = FuelPolicy.burnableLogs + listOf("crimson_stem", "warped_stem")

private fun plankFor(logId: Identifier): Identifier =
    Identifier.parse("${logId.path.removeSuffix("_log").removeSuffix("_stem")}_planks")

// Wood species name planks, but the vanilla tools share one name.
internal fun woodenCraftHint(
    id: Identifier,
    inventory: () -> Map<String, Int>,
    registered: (Identifier) -> Boolean
): String? {
    if (id.namespace != "minecraft" || registered(id)) return null
    if (id.path == "wooden_planks") {
        val held = inventory()
        for (log in LOG_BLOCKS) {
            if ((held[log] ?: 0) <= 0) continue
            val planks = plankFor(Identifier.parse(log))
            if (registered(planks))
                return "No item named '${id.path}'. Use craft(item=\"${planks.path}\") with your $log."
        }
        return "No item named '${id.path}'. Use the plank name that matches the species of your log or stem."
    }
    val tool = id.path.substringAfterLast('_')
    if (tool !in setOf("axe", "pickaxe", "shovel", "sword", "hoe")) return null
    val wood = id.path.substringBeforeLast('_', "")
    if (wood.isEmpty() || !registered(Identifier.parse("${wood}_planks"))) return null
    val target = Identifier.parse("wooden_$tool")
    if (!registered(target)) return null
    return "No item named '${id.path}'. Use craft(item=\"${target.path}\") with planks and sticks."
}

private data class FoundRecipe(
    val entry: RecipeDisplayEntry,
    val needs3x3: Boolean,
    val outputCount: Int
)

private data class Station(val pos: BlockPos, val placed: Boolean)

private sealed class StationResult {
    data class Ready(val station: Station) : StationResult()
    data class Failed(val failure: CraftResult) : StationResult() {
        constructor(reason: String) : this(CraftResult(false, 0, reason))
    }
}

class Crafting(
    private val client: Minecraft,
    private val navigation: Navigation,
    private val blockInteraction: BlockInteraction,
    private val inventoryOps: InventoryOps,
    private val worldReader: WorldReader,
    private val building: Building
) {
    private val planner = CraftPlanner(client)
    private val furnaceOps = FurnaceOps(client, inventoryOps::privateSurvivalHelper)

    suspend fun craft(itemId: Identifier, count: Int): CraftResult = craft(itemId, count, suggestAcquisition = false)

    internal suspend fun craft(itemId: Identifier, count: Int, suggestAcquisition: Boolean): CraftResult {
        val player = client.player ?: return CraftResult(false, 0, "Not connected")
        val itemName = itemId.path

        // vanilla index knows every recipe locked or not, the book adds datapack/mod ones
        if (!planner.hasRecipe(itemId) && findRecipeForItem(player, itemId) == null) {
            val hint = if (suggestAcquisition) onMainThread {
                // Crafting and furnace input both use only the hotbar and backpack.
                woodenCraftHint(itemId, { InventorySnapshot.furnaceInventory(player) }) {
                    BuiltInRegistries.ITEM.containsKey(it)
                }
            } else null
            return CraftResult(false, 0,
                hint ?: "'$itemName' has no crafting recipe. Get it by mining, smelting, or trading instead.")
        }

        val made = mutableListOf<String>()
        when (val plan = planner.plan(itemId, count)) {
            is CraftPlanner.Plan.Insufficient -> {
                val message = if (suggestAcquisition && plan.missing.isNotEmpty()) onMainThread {
                    acquisitionHint(itemName, plan.missing, inventoryOps::countItem)
                } else rawShortfallMsg(itemName, plan.missing)
                return CraftResult(false, 0, message)
            }
            is CraftPlanner.Plan.Ready -> {
                for (step in plan.steps) {
                    val sub = craftDirect(step.item, step.count)
                    if (!sub.success) return sub.copy(
                        amountCrafted = 0,
                        message = "Crafting '$itemName' first needs ${step.count}x ${step.item.path}, " +
                            "but making that failed: ${sub.message}"
                    )
                    made.add("${step.count}x ${step.item.path}")
                }
            }
        }

        val result = craftDirect(itemId, count)
        return if (result.success && made.isNotEmpty())
            result.copy(message = result.message + " (auto-crafted ${made.joinToString(", ")} along the way)")
        else result
    }

    private suspend fun craftDirect(itemId: Identifier, count: Int): CraftResult {
        val player = client.player ?: return CraftResult(false, 0, "Not connected")
        val itemName = itemId.path
        val booked = findRecipeForItem(player, itemId)
        val indexRecipe = planner.recipeFor(itemId)
        if (booked == null && indexRecipe == null)
            return CraftResult(false, 0, "No recipe found for '$itemName'")

        val needs3x3 = indexRecipe?.let { CraftGrid.needsTable(it) } ?: booked!!.needs3x3
        if (needs3x3) return craftOnTable(player, itemId, itemName, booked, indexRecipe, count)
        // PlayerScreenHandler: 0 output, 1-4 grid, 5-8 armor, 9-35 main, 36-44 hotbar, 45 offhand
        return craftInGrid(player, player.inventoryMenu, gridSize = 2,
            invStart = 9, invEnd = 44, itemId, itemName, count, booked, indexRecipe)
    }

    private fun rawShortfallMsg(itemName: String, missing: Map<Identifier, Int>): String {
        val list = missing.entries.joinToString(", ") { "${it.value}x ${it.key.path}" }
        return "Cannot craft '$itemName': even after crafting everything possible from your " +
            "inventory, you still need raw materials: $list. Gather these first."
    }

    private fun findRecipeForItem(player: LocalPlayer, targetItem: Identifier): FoundRecipe? {
        val world = client.level ?: return null
        val recipeBook = player.recipeBook
        val contextParams = SlotDisplayContext.fromLevel(world)

        for (collection in recipeBook.collections) for (entry in collection.recipes) {
            val display = entry.display()
            val output = display.result().resolveForStacks(contextParams).firstOrNull { !it.isEmpty && it.itemId == targetItem } ?: continue
            val needs3x3 = when (display) {
                is ShapedCraftingRecipeDisplay -> display.width() > 2 || display.height() > 2
                is ShapelessCraftingRecipeDisplay -> display.ingredients().size > 4
                else -> true
            }
            return FoundRecipe(entry, needs3x3, output.count)
        }
        return null
    }

    private suspend fun craftOnTable(
        player: LocalPlayer,
        itemId: Identifier,
        itemName: String,
        booked: FoundRecipe?,
        indexRecipe: CraftPlanner.Recipe?,
        count: Int
    ): CraftResult {
        val (tablePos, placedTable) = when (val s = ensureCraftingTable(player)) {
            is StationResult.Ready -> s.station.pos to s.station.placed
            is StationResult.Failed -> return s.failure
        }

        navigation.goToGetBlock(tablePos)
        if (!navigation.isWithinReach(tablePos)) {
            if (placedTable) cleanupTable(player, tablePos)
            val dist = sqrt(player.blockPosition().distSqr(tablePos))
            return CraftResult(false, 0, "Could not reach the crafting table at (${tablePos.x}, ${tablePos.y}, ${tablePos.z}); " +
                "you are ~${dist.fixed(0)} blocks away. The path may be blocked; move next to it and try again.")
        }

        // Making the station can spend planks reserved by the original plan. Refill from
        // held materials before opening the table, while the player's 2x2 grid is available.
        if (placedTable) {
            val steps = CraftGrid.refillAfterPlacement(planner.plan(itemId, count), planner::recipeFor)
            for (step in steps) {
                val result = craftDirect(step.item, step.count)
                if (!result.success) {
                    cleanupTable(player, tablePos)
                    return result.copy(amountCrafted = 0,
                        message = "Restocking ${step.item.path} for $itemName failed. ${result.message}")
                }
            }
        }

        val handler = blockInteraction.interactAndAwait(tablePos) as? CraftingMenu
        if (handler == null) {
            if (placedTable) cleanupTable(player, tablePos)
            return CraftResult(false, 0, "Failed to open crafting table")
        }

        // CraftingMenu: 0 output, 1-9 grid, 10-36 main, 37-45 hotbar
        val result = craftInGrid(player, handler, gridSize = 3,
            invStart = 10, invEnd = 45, itemId, itemName, count, booked, indexRecipe)

        delay(50)
        onMainThread { player.closeContainer() }
        if (placedTable) cleanupTable(player, tablePos)
        return result
    }

    private suspend fun craftInGrid(
        player: LocalPlayer,
        handler: AbstractContainerMenu,
        gridSize: Int,
        invStart: Int,
        invEnd: Int,
        itemId: Identifier,
        itemName: String,
        count: Int,
        booked: FoundRecipe?,
        indexRecipe: CraftPlanner.Recipe?
    ): CraftResult {
        val syncId = handler.containerId
        val gridEnd = gridSize * gridSize
        val outputCount = booked?.outputCount ?: indexRecipe?.outputCount ?: 1
        val craftsNeeded = (count + outputCount - 1) / outputCount
        val cells = if (booked == null) indexRecipe?.let { CraftGrid.cells(it, gridSize) } else null
        if (booked == null && cells == null)
            return CraftResult(false, 0, "No recipe found for '$itemName'")

        val verify = onMainThread { inventoryOps.privateSurvivalHelper() }
        var result = CraftResult(false, 0, "Failed to craft '$itemName'")
        for (round in 1..craftsNeeded) {
            if (booked != null) {
                onMainThread { client.gameMode?.handlePlaceRecipe(syncId, booked.entry.id(), false) }
                delay(150)
            } else if (!fillGridManually(syncId, player, handler, cells!!, invStart, invEnd)) {
                clearGrid(syncId, player, 1, gridEnd)
                if (result.amountCrafted == 0) return CraftResult(false, 0, missingMsg(itemName, itemId))
                break
            }

            val outputStack = onMainThread { handler.slots[0].item.copy() }
            if (outputStack.isEmpty || outputStack.itemId != itemId) {
                clearGrid(syncId, player, 1, gridEnd)
                if (result.amountCrafted == 0) return CraftResult(false, 0, missingMsg(itemName, itemId))
                break
            }

            val space = if (verify) onMainThread {
                val room = (invStart..invEnd).sumOf { slot ->
                    val stack = handler.slots[slot].item
                    when {
                        stack.isEmpty -> outputStack.maxStackSize
                        stack.item == outputStack.item && ItemStack.matches(stack, outputStack.copyWithCount(stack.count)) ->
                            (outputStack.maxStackSize - stack.count).coerceAtLeast(0)
                        else -> 0
                    }
                }
                CraftSpace(inventoryOps.countItem(itemId), room)
            } else null
            result = collectCraftOutput(itemName, outputStack.count, result.amountCrafted, space) {
                onMainThread { client.gameMode?.handleContainerInput(syncId, 0, 0, ContainerInput.QUICK_MOVE, player) }
                delay(100)
                if (verify) onMainThread { inventoryOps.countItem(itemId) } else 0
            }
            if (!result.success || (verify && result.amountCrafted >= count)) break
            // manual filling can leave leftovers in the grid, clear before the next round
            if (booked == null) clearGrid(syncId, player, 1, gridEnd)
        }

        clearGrid(syncId, player, 1, gridEnd)
        if (verify && result.success && result.amountCrafted < count)
            return result.copy(success = false, message = "Collected ${result.amountCrafted} of $count $itemName. " +
                "Check the recipe and inventory before retrying.")
        return result
    }

    private suspend fun fillGridManually(
        syncId: Int,
        player: LocalPlayer,
        handler: AbstractContainerMenu,
        cells: List<GridCell>,
        invStart: Int,
        invEnd: Int
    ): Boolean {
        // counted down as cells get assigned so two cells never take the same last item
        val working = HashMap<Identifier, Int>()
        for (i in invStart..invEnd) {
            val stack = handler.slots.getOrNull(i)?.item?.takeUnless { it.isEmpty } ?: continue
            working.merge(stack.itemId, stack.count, Int::plus)
        }
        val assignment = ArrayList<Pair<Int, Identifier>>()
        for (cell in cells) {
            val pick = cell.accepted.filter { (working[it] ?: 0) > 0 }.maxByOrNull { working[it] ?: 0 }
                ?: return false
            working[pick] = (working[pick] ?: 0) - 1
            assignment.add(cell.gridSlot to pick)
        }
        // group by item so each stack gets picked up once and dealt one per cell
        val byItem = LinkedHashMap<Identifier, MutableList<Int>>()
        for ((slot, item) in assignment) byItem.getOrPut(item) { mutableListOf() }.add(slot)
        for ((item, slots) in byItem) {
            var idx = 0
            while (idx < slots.size) {
                val src = handler.findSlot(item, invStart..invEnd) ?: return false
                onMainThread { client.gameMode?.handleContainerInput(syncId, src, 0, ContainerInput.PICKUP, player) }
                delay(40)
                // right-click (button 1) drops one item from the held stack into each cell
                while (idx < slots.size) {
                    onMainThread { client.gameMode?.handleContainerInput(syncId, slots[idx], 1, ContainerInput.PICKUP, player) }
                    delay(40)
                    idx++
                    if (onMainThread { player.containerMenu.carried.isEmpty }) break
                }
                if (onMainThread { !player.containerMenu.carried.isEmpty }) {
                    onMainThread { client.gameMode?.handleContainerInput(syncId, src, 0, ContainerInput.PICKUP, player) }
                    delay(40)
                }
            }
        }
        return true
    }

    internal suspend fun withEquipmentTable(idle: () -> Boolean, work: suspend (BlockPos) -> ToolResult): ToolResult {
        val player = client.player ?: return ToolResult.failed("No player", ToolCodes.NOT_CONNECTED)
        // A batch never clears a pocket, pillars up or takes over a screen to set up a station.
        val station = onMainThread {
            if (!idle()) return@onMainThread null
            val level = client.level ?: return@onMainThread null
            val game = client.gameMode ?: return@onMainThread null
            worldReader.findNearestBlock(CRAFTING_TABLE, 4)?.let {
                if (navigation.isWithinReach(it) && blockInteraction.clipBucket(Vec3.atCenterOf(it), ClipContext.Fluid.NONE)?.blockPos == it)
                    return@onMainThread Station(it, false)
            }
            val cell = blockInteraction.placementCandidates().firstOrNull {
                val floor = level.getBlockState(it.below())
                level.getBlockState(it).isAir && !floor.hasBlockEntity() &&
                    (floor.block == Blocks.STONE || floor.block == Blocks.DEEPSLATE ||
                        floor.block == Blocks.COBBLESTONE || floor.block == Blocks.COBBLED_DEEPSLATE ||
                        floor.block == Blocks.TUFF || floor.block == Blocks.GRANITE || floor.block == Blocks.DIRT ||
                        floor.block == Blocks.GRASS_BLOCK || floor.block == Blocks.ANDESITE || floor.block == Blocks.DIORITE)
            } ?: return@onMainThread null
            val hit = blockInteraction.clipBucket(Vec3.atCenterOf(cell.below()), ClipContext.Fluid.NONE)
            if (hit?.blockPos != cell.below() || hit.direction != Direction.UP) return@onMainThread null
            val selected = player.inventory.selectedSlot
            try {
                if (!inventoryOps.selectIfReady(CRAFTING_TABLE, idle) || !idle() ||
                    !player.mainHandItem.componentsPatch.isEmpty || !level.getBlockState(cell).isAir) return@onMainThread null
                if (!game.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction() ||
                    level.getBlockState(cell).block != Blocks.CRAFTING_TABLE) return@onMainThread null
                blockInteraction.notePlaced(cell)
                Station(cell, true)
            } finally {
                player.inventory.selectedSlot = selected
            }
        } ?: return ToolResult.failed("No safe spot for the batch table. Try a clear floor.", ToolCodes.CRAFT_FAILED)
        try {
            if (!onMainThread { idle() && navigation.isWithinReach(station.pos) &&
                    client.level?.getBlockState(station.pos)?.block == Blocks.CRAFTING_TABLE })
                return ToolResult.failed("Cannot safely use the equipment table.", ToolCodes.CRAFT_FAILED)
            return work(station.pos)
        } finally {
            if (station.placed && onMainThread { idle() }) cleanupTable(player, station.pos, idle)
        }
    }

    private suspend fun cleanupTable(player: LocalPlayer, pos: BlockPos, allowed: () -> Boolean = { true }) {
        val world = client.level ?: return
        fun canCollect() = allowed() && client.player === player && client.level === world && player.isAlive &&
            world.getBlockState(pos).block == Blocks.CRAFTING_TABLE &&
            (!inventoryOps.privateSurvivalHelper() ||
                PickupRoutes.hasRoom(player, Blocks.CRAFTING_TABLE.asItem().defaultInstance))
        recoverTable(
            canCollect = { onMainThread { canCollect() } },
            approach = { navigation.goToGetBlock(pos) },
            dig = {
                blockInteraction.dig(pos, abortIf = { !canCollect() })
                delay(500)
            }
        )
    }

    private val PLANK_ITEMS = listOf(
        "oak_planks", "spruce_planks", "birch_planks", "jungle_planks", "acacia_planks",
        "dark_oak_planks", "mangrove_planks", "cherry_planks", "pale_oak_planks",
        "crimson_planks", "warped_planks"
    )

    private suspend fun worthReusing(pos: BlockPos): Boolean {
        val player = client.player ?: return false
        val straight = sqrt(player.blockPosition().distSqr(pos))
        return when {
            straight < 8.0 -> true
            straight < 16.0 -> (navigation.measureTravelBlocks(pos) ?: straight) < 20.0
            else -> false
        }
    }

    private suspend fun ensureCraftingTable(player: LocalPlayer): StationResult {
        worldReader.findNearestBlock(CRAFTING_TABLE, 16)?.let { if (worthReusing(it)) return StationResult.Ready(Station(it, placed = false)) }
        return acquireStation(player, CRAFTING_TABLE)
    }

    private suspend fun acquireStation(
        player: LocalPlayer,
        blockId: Identifier,
        gatherStone: (suspend () -> String?)? = null
    ): StationResult {
        if (inventoryOps.countItem(blockId) > 0) return placeStation(blockId)
        val first = craft(blockId, 1)
        if (first.success) return placeStation(blockId)
        val full = onMainThread { inventoryOps.privateSurvivalHelper() && player.inventory.freeSlot < 0 }
        first.stationBlocker(blockId.path, full)?.let { return StationResult.Failed(it) }

        val origin = player.blockPosition()
        if (blockId == FURNACE && gatherStone != null) {
            gatherStone()?.let { return StationResult.Failed("Couldn't get stone for a furnace: $it") }
        } else {
            gatherMaterialsFor(blockId)?.let { return it }
        }
        val crafted = craft(blockId, 1)
        if (crafted.outputBlocked) return StationResult.Failed(crafted)
        if (!crafted.success) return StationResult.Failed("${cannotMakeMsg(blockId)} (${crafted.message})")
        navigation.goNear(origin, 2)
        return placeStation(blockId)
    }

    private suspend fun gatherMaterialsFor(blockId: Identifier): StationResult.Failed? {
        if (blockId == CRAFTING_TABLE) {
            if (countAny(PLANK_ITEMS) >= 4) return null
            if (countAny(LOG_BLOCKS) == 0) navigation.mineMultiple(LOG_BLOCKS, 1)
            val log = firstHeld(LOG_BLOCKS) ?: return StationResult.Failed(cannotMakeMsg(blockId))
            val planks = craft(plankFor(log), 4)
            if (planks.outputBlocked) return StationResult.Failed(planks.copy(amountCrafted = 0))
            if (countAny(PLANK_ITEMS) >= 4) return null
        } else if (blockId == FURNACE && gatherCobblestone(8)) return null
        return StationResult.Failed(cannotMakeMsg(blockId))
    }

    private suspend fun gatherCobblestone(need: Int): Boolean {
        val cobble = Identifier.parse("cobblestone")
        val have = inventoryOps.countItem(cobble)
        if (have >= need) return true
        navigation.mine("stone", need - have)
        return inventoryOps.countItem(cobble) >= need
    }

    private fun countAny(names: List<String>): Int = names.sumOf { inventoryOps.countItem(Identifier.parse(it)) }
    private fun firstHeld(names: List<String>): Identifier? =
        names.map { Identifier.parse(it) }.firstOrNull { inventoryOps.countItem(it) > 0 }

    private fun canHarvestStone(): Boolean = client.player?.inventory?.nonEmptyStacks()
        ?.any { it.value.isCorrectToolForDrops(Blocks.STONE.defaultBlockState()) } ?: false

    private fun cannotMakeMsg(blockId: Identifier): String = when (blockId.path) {
        "crafting_table" -> "Couldn't get a crafting table: none worth walking to nearby, none in your " +
            "inventory, and I couldn't gather wood to craft one. Get some logs or planks first (4 planks make a table)."
        "furnace" -> "Couldn't get a furnace: none free nearby, none in your inventory, and I couldn't gather " +
            "8 cobblestone for one. " + if (canHarvestStone())
                "Mining nearby stone didn't yield enough -- mine stone yourself (move to exposed stone if none is close), then craft one."
            else "You need a pickaxe -- mining stone without one drops nothing."
        else -> "Couldn't obtain a ${blockId.path}: none nearby, none in your inventory, and I can't auto-gather its materials."
    }

    private suspend fun placeStation(blockId: Identifier): StationResult {
        client.player ?: return StationResult.Failed("Not connected")
        val name = blockId.path
        if (!inventoryOps.equip(blockId)) return StationResult.Failed("Couldn't equip the $name to place it")
        val landed = building.placeNearby(blockId)
        return if (landed != null) StationResult.Ready(Station(landed, placed = true))
        else StationResult.Failed(
            "Couldn't place a $name: no free spot beside you (air with solid ground under it, not where you " +
                "stand), and digging a side pocket or pillaring up didn't open one. Move onto open, solid ground and try again."
        )
    }

    private fun missingMsg(itemName: String, itemId: Identifier): String {
        (planner.plan(itemId, 1) as? CraftPlanner.Plan.Insufficient)?.let {
            return rawShortfallMsg(itemName, it.missing)
        }
        val short = missingMaterials(itemId)
        return if (short != null) "Cannot craft '$itemName' -- missing materials: $short"
        else "Cannot craft '$itemName' -- missing materials. Check the recipe and gather the ingredients first."
    }

    private fun missingMaterials(itemId: Identifier): String? {
        val recipe = planner.recipeFor(itemId) ?: return null
        return recipe.ingredients.mapNotNull { ing ->
            val have = ing.accepted.sumOf { inventoryOps.countItem(it) }
            if (have >= ing.perCraft) null
            else "${CraftGrid.ingredientLabel(ing)} x${ing.perCraft - have} more (have $have, need ${ing.perCraft})"
        }.ifEmpty { null }?.joinToString("; ")
    }

    private suspend fun clearGrid(syncId: Int, player: LocalPlayer, start: Int, end: Int) {
        val handler = player.containerMenu
        for (slot in start..end) {
            val empty = onMainThread { handler.slots.getOrNull(slot)?.item?.isEmpty ?: true }
            if (empty) continue
            onMainThread {
                client.gameMode?.handleContainerInput(syncId, slot, 0, ContainerInput.QUICK_MOVE, player)
            }
            delay(50)
        }
    }

    fun getRecipeInfo(itemId: Identifier): String {
        val recipe = planner.recipeFor(itemId) ?: return "No recipe found for '${idString(itemId)}'"
        val shape = recipe.shaped?.let { "Shaped ${it.width}x${it.height}" } ?: "Shapeless"
        val ingredients = recipe.ingredients.joinToString(", ") { ing ->
            "${ing.perCraft}x ${ing.accepted.joinToString("/") { idString(it) }}"
        }
        return "$shape -> x${recipe.outputCount}: $ingredients"
    }

    // reservedFuel holds burnables needed by later steps so FuelPolicy won't touch them
    suspend fun smelt(
        itemId: Identifier,
        count: Int,
        reservedFuel: Map<String, Int> = emptyMap(),
        gatherStone: (suspend () -> String?)? = null
    ): SmeltResult {
        val player = client.player ?: return SmeltResult(false, 0, "Not connected")

        if (count < 1) return SmeltResult(false, 0, "Request at least one item to smelt")
        val batch = onMainThread {
            FuelPolicy.inputBatch(player.inventory.nonEmptyStacks().map { (index, stack) ->
                Triple(index, stack.itemId, stack.count)
            }, itemId, count)
        }
        if (batch == 0) return SmeltResult(false, 0,
            "No ${itemId.path} in hotbar or backpack. Check inventory and gather input before smelting.")
        // Obtain already reserves its inputs. Direct smelt calls also need to keep logs out of the fuel.
        val reserved = if (itemId.namespace == "minecraft" && (reservedFuel[itemId.path] ?: 0) < batch)
            reservedFuel + (itemId.path to batch) else reservedFuel

        // logs burn better as planks (1.5 vs 6 smelts) and the 2x2 grid is unavailable once the furnace opens
        FuelPolicy.choose(onMainThread { InventorySnapshot.furnaceInventory(player) }, batch, reserved)
            ?.takeIf { it.craftPlanksFromLogs > 0 }
            // Optional optimization. An existing furnace can already have fuel.
            ?.let { craft(Identifier.parse(it.item), it.count) }

        val candidates = furnacesWorthReusing(findFurnaces(itemId, 16, 8))

        var busyNote: String? = null
        var reachNote: String? = null

        for (furnacePos in candidates) {
            navigation.goToGetBlock(furnacePos)
            if (!navigation.isWithinReach(furnacePos)) {
                val dist = sqrt(player.blockPosition().distSqr(furnacePos))
                reachNote = "the furnace at (${furnacePos.x}, ${furnacePos.y}, ${furnacePos.z}) is " +
                    "~${dist.fixed(0)} blocks away and the path may be blocked"
                continue
            }

            val handler = blockInteraction.interactAndAwait(furnacePos) as? AbstractFurnaceMenu
            if (handler == null) {
                reachNote = "couldn't open the furnace at (${furnacePos.x}, ${furnacePos.y}, ${furnacePos.z})"
                continue
            }

            // Output may belong to a different recipe. Never count it or clear someone else's input.
            if (onMainThread { handler.slots[0].hasItem() || handler.slots[2].hasItem() }) {
                val kind = client.level?.getBlockState(furnacePos)?.block?.name?.string ?: "furnace"
                busyNote = "a $kind at (${furnacePos.x}, ${furnacePos.y}, ${furnacePos.z}) already has input or output"
                onMainThread { player.closeContainer() }
                delay(50)
                continue
            }

            return furnaceOps.smeltAt(player, handler, furnacePos, itemId, batch, reserved)
        }

        // leave placed furnaces behind since they're reusable and breaking one mid-smelt drops items
        return when (val ensured = acquireStation(player, FURNACE, gatherStone)) {
            is StationResult.Ready -> {
                val furnacePos = ensured.station.pos
                navigation.goToGetBlock(furnacePos)
                val handler = if (navigation.isWithinReach(furnacePos))
                    blockInteraction.interactAndAwait(furnacePos) as? AbstractFurnaceMenu else null
                if (handler != null) {
                    furnaceOps.smeltAt(player, handler, furnacePos, itemId, batch, reserved)
                } else {
                    SmeltResult(false, 0, "Placed a furnace at (${furnacePos.x}, ${furnacePos.y}, " +
                        "${furnacePos.z}) but couldn't open it -- step next to it and smelt again.")
                }
            }
            is StationResult.Failed -> {
                val prior = busyNote ?: reachNote
                val lead = if (prior != null) "No furnace was free ($prior). " else ""
                SmeltResult(false, 0, "$lead${ensured.failure.message}")
            }
        }
    }

    private suspend fun furnacesWorthReusing(positions: List<BlockPos>): List<BlockPos> {
        val player = client.player ?: return emptyList()
        val close = positions.filter { sqrt(player.blockPosition().distSqr(it)) < 8.0 }
        if (close.isNotEmpty()) return close
        val nearest = positions
            .filter { sqrt(player.blockPosition().distSqr(it)) < 16.0 }
            .minByOrNull { player.blockPosition().distSqr(it) }
            ?: return emptyList()
        return if (worthReusing(nearest)) listOf(nearest) else emptyList()
    }

    private fun findFurnaces(itemId: Identifier, radius: Int, limit: Int): List<BlockPos> {
        val world = client.level ?: return emptyList()
        val center = client.player?.blockPosition() ?: return emptyList()
        val path = itemId.path
        val stations = buildSet {
            add(FURNACE)
            if (BuiltInRegistries.ITEM.getValue(itemId).components().get(DataComponents.FOOD) != null) add(SMOKER)
            if (path.startsWith("raw_") || path.endsWith("_ore") || path == "ancient_debris") add(BLAST_FURNACE)
        }
        val found = mutableListOf<Pair<BlockPos, Boolean>>()
        for (pos in BlockPos.betweenClosed(center.offset(-radius, -radius, -radius), center.offset(radius, radius, radius))) {
            val state = world.getBlockState(pos)
            if (BuiltInRegistries.BLOCK.getKey(state.block) !in stations || !worldReader.canSee(pos)) continue
            found.add(pos.immutable() to (state.hasProperty(BlockStateProperties.LIT) && state.getValue(BlockStateProperties.LIT)))
        }
        return found.sortedWith(compareBy({ it.second }, { it.first.distSqr(center) })).take(limit).map { it.first }
    }

    private companion object {
        val CRAFTING_TABLE: Identifier = Identifier.parse("crafting_table")
        val FURNACE: Identifier = Identifier.parse("furnace")
        val SMOKER: Identifier = Identifier.parse("smoker")
        val BLAST_FURNACE: Identifier = Identifier.parse("blast_furnace")
    }
}
