package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.tags.FluidTags
import net.minecraft.tags.ItemTags
import net.minecraft.world.item.BlockItem
import net.minecraft.world.level.EmptyBlockGetter
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.FallingBlock
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import kotlin.math.abs

// skip obsidian-level walls when digging a pocket
private const val MAX_POCKET_HARDNESS = 5f

class Building(
    private val client: Minecraft,
    private val navigation: Navigation,
    private val blockInteraction: BlockInteraction,
    private val inventoryOps: InventoryOps,
) {
    companion object {
        const val MAX_AREA = 1024

        // vanilla blocks a hoe turns straight into farmland (coarse/rooted dirt only become dirt)
        private val TILLABLE = setOf("minecraft:grass_block", "minecraft:dirt", "minecraft:dirt_path")

        private val FILLER_BLOCKS = listOf("dirt", "cobblestone", "cobbled_deepslate", "netherrack", "andesite", "diorite", "granite", "gravel", "sand")
    }

    fun shelterBlocks(): List<Pair<Identifier, Int>> {
        val player = client.player ?: return emptyList()
        val counts = player.inventory.nonEmptyStacks().map { it.value }.filter { stack ->
            val block = (stack.item as? BlockItem)?.block ?: return@filter false
            block !is FallingBlock && block !is EntityBlock &&
                block.defaultBlockState().isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
        }.groupingBy { it.itemId }.fold(0) { n, s -> n + s.count }
        val fillerRank = FILLER_BLOCKS.withIndex().associate { (i, path) -> path to i }
        return counts.entries.sortedBy { fillerRank[it.key.path] ?: FILLER_BLOCKS.size }.map { it.key to it.value }
    }

    suspend fun placeNearby(blockId: Identifier): BlockPos? {
        if (!inventoryOps.equip(blockId)) return null
        delay(50)
        blockInteraction.placeAtNearestCell()?.let { return it }
        if (!makeRoomToPlace(blockId)) return null
        if (!inventoryOps.equip(blockId)) return null
        delay(50)
        return blockInteraction.placeAtNearestCell()
    }

    suspend fun makeRoomToPlace(keep: Identifier): Boolean {
        if (digSidePocket() != null) return true
        val filler = FILLER_BLOCKS.map { Identifier.parse(it) }.firstOrNull { it != keep && inventoryOps.countItem(it) > 0 }
            ?: return false
        return pillarUp(filler, 1) == 1
    }

    private suspend fun digSidePocket(): BlockPos? {
        val world = client.level ?: return null
        val feet = client.player?.blockPosition() ?: return null
        val cell = onMainThread {
            Direction.Plane.HORIZONTAL.map { feet.relative(it) }.filter { c ->
                val st = world.getBlockState(c)
                val hardness = st.getDestroySpeed(world, c)
                !st.isAir && st.fluidState.isEmpty && hardness in 0f..MAX_POCKET_HARDNESS &&
                    world.getBlockState(c.below()).isFaceSturdy(world, c.below(), Direction.UP) &&
                    world.getBlockState(c.above()).block !is FallingBlock &&
                    Direction.entries.none { !world.getBlockState(c.relative(it)).fluidState.isEmpty }
            }.minByOrNull { world.getBlockState(it).getDestroySpeed(world, it) }
        } ?: return null
        inventoryOps.equipBestTool(world.getBlockState(cell).block)
        return if (blockInteraction.dig(cell)) cell else null
    }

    suspend fun pillarUp(blockId: Identifier, height: Int): Int {
        val player = client.player ?: return 0
        if (!inventoryOps.equip(blockId)) return 0
        var placed = 0
        repeat(height) {
            if (inventoryOps.findItem(blockId) == null) return placed
            val feet = player.blockPosition()
            // don't jump into a low ceiling and place at head height
            if (onMainThread { client.level?.getBlockState(feet.above(2))?.let { !it.isAir && !it.canBeReplaced() } != false }) return placed
            inventoryOps.equip(blockId)
            onMainThread { client.options.keyJump.isDown = true }
            delay(280) // near top of the jump
            onMainThread { client.options.keyJump.isDown = false }
            if (blockInteraction.placeBlock(feet, sneak = false)) placed++
            delay(250)
        }
        return placed
    }

    suspend fun digDown(depth: Int): Int {
        val player = client.player ?: return 0
        val world = client.level ?: return 0
        var dug = 0
        repeat(depth) {
            val below = player.blockPosition().below()
            val belowState = world.getBlockState(below)
            if (belowState.isAir) return dug
            val unsafe = onMainThread {
                Direction.entries.any { !world.getBlockState(below.relative(it)).fluidState.isEmpty } ||
                    Hazards.dropBelow(below, { Hazards.holds(world, it) }) > Hazards.SAFE_DROP
            }
            if (unsafe) return dug
            if (!blockInteraction.dig(below)) return dug
            dug++
            delay(300) // let the player land on the new floor
        }
        return dug
    }

    suspend fun bridge(blockId: Identifier, dir: Direction, length: Int): Int {
        val player = client.player ?: return 0
        val world = client.level ?: return 0
        if (!inventoryOps.equip(blockId)) return 0
        var placed = 0
        repeat(length) {
            val feet = player.blockPosition()
            val next = feet.relative(dir)
            val floor = next.below()
            if (onMainThread { Hazards.isLava(world, next) || Hazards.isLava(world, next.above()) }) return placed
            if (onMainThread { !Hazards.holds(world, floor) }) {
                if (inventoryOps.findItem(blockId) == null) return placed
                inventoryOps.equip(blockId)
                if (!blockInteraction.placeBlock(floor, sneak = true) || onMainThread { !Hazards.holds(world, floor) }) return placed
                placed++
            }
            if (!sneakStep(next)) return placed
            delay(100)
        }
        return placed
    }

    suspend fun centerOn(cell: BlockPos) {
        val player = client.player ?: return
        val target = Vec3.atBottomCenterOf(cell)
        val deadline = System.currentTimeMillis() + 1_500
        try {
            while (System.currentTimeMillis() < deadline) {
                val dx = target.x - player.x
                val dz = target.z - player.z
                if (dx * dx + dz * dz < 0.15 * 0.15) break
                onMainThread {
                    player.yRot = yawToward(dx, dz)
                    client.options.keyShift.isDown = true
                    client.options.keyUp.isDown = true
                }
                delay(50)
            }
        } finally {
            cleanup {
                onMainThread {
                    client.options.releaseMovementKeys()
                    client.options.keyShift.isDown = false
                }
            }
        }
    }

    private suspend fun sneakStep(next: BlockPos): Boolean {
        val player = client.player ?: return false
        val target = Vec3.atBottomCenterOf(next)
        try {
            val deadline = System.currentTimeMillis() + 2_000
            while (System.currentTimeMillis() < deadline) {
                val dx = target.x - player.x
                val dz = target.z - player.z
                if (player.blockPosition() == next && dx * dx + dz * dz < 0.3 * 0.3) return true
                onMainThread {
                    player.yRot = yawToward(dx, dz)
                    client.options.keyShift.isDown = true
                    client.options.keyUp.isDown = true
                }
                delay(50)
            }
            return player.blockPosition() == next
        } finally {
            cleanup {
                onMainThread {
                    client.options.keyUp.isDown = false
                    client.options.keyShift.isDown = false
                }
            }
        }
    }

    // placed count, -1 if the box is over MAX_AREA
    suspend fun fillArea(blockId: Identifier, a: BlockPos, b: BlockPos): Int {
        val world = client.level ?: return 0
        val cells = boxCells(a, b) ?: return -1
        if (!inventoryOps.equip(blockId)) return 0
        var placed = 0
        for (pos in cells) {
            if (!world.getBlockState(pos).isAir) continue
            if (inventoryOps.findItem(blockId) == null) break
            inventoryOps.equip(blockId)
            navigation.goNear(pos, 2)
            if (blockInteraction.placeBlock(pos)) placed++
        }
        return placed
    }

    data class Cleared(val broken: Int, val spared: Int)

    // null if the box is over MAX_AREA
    suspend fun clearArea(a: BlockPos, b: BlockPos, breakPlaced: Boolean = false): Cleared? {
        val world = client.level ?: return Cleared(0, 0)
        val cells = boxCells(a, b) ?: return null
        var broken = 0
        var spared = 0
        for (pos in cells) {
            // skip fluids so we don't waste the dig timeout on flooded blocks
            world.getBlockState(pos).let { if (it.isAir || it.block is LiquidBlock) continue }
            if (!breakPlaced && blockInteraction.isOwnBlock(pos)) {
                spared++
                continue
            }
            navigation.goNear(pos, 2)
            if (blockInteraction.dig(pos)) {
                broken++
                blockInteraction.forgetPlaced(pos)
            }
        }
        return Cleared(broken, spared)
    }

    // null if the box is over MAX_AREA
    suspend fun tillArea(a: BlockPos, b: BlockPos, visibleOnly: Boolean = false): String? {
        val world = client.level ?: return "Not connected"
        client.player ?: return "Not connected"
        val cells = boxCells(a, b) ?: return null
        val farmland = Identifier.parse("minecraft:farmland")
        fun idAt(p: BlockPos) = BuiltInRegistries.BLOCK.getKey(world.getBlockState(p).block)
        fun openAbove(p: BlockPos) = world.getBlockState(p.above()).let { it.isAir || (it.canBeReplaced() && it.fluidState.isEmpty) }
        val soil = cells.filter { idAt(it).toString() in TILLABLE && openAbove(it) }
        val already = cells.filter { idAt(it) == farmland }
        // The caller verifies the visible box. Do not probe below it or choose a
        // bucket location based on water behind the surface.
        fun hydration(field: List<BlockPos>) = if (visibleOnly) "Check visible irrigation before planting." else hydrationNote(field)
        if (soil.isEmpty()) {
            if (already.isNotEmpty()) return "All ${already.size} tillable cells of the box are farmland already. ${hydration(already)}"
            if (visibleOnly) return "No exposed tillable soil in the selected layer."
            val cx = (a.x + b.x) / 2
            val cz = (a.z + b.z) / 2
            val top = (maxOf(a.y, b.y) + 2 downTo minOf(a.y, b.y) - 4).firstOrNull { y ->
                world.getBlockState(BlockPos(cx, y, cz)).let { !it.isAir && it.fluidState.isEmpty }
            }
            val ground = top?.let { " The ground at ($cx, $cz) is ${idAt(BlockPos(cx, it, cz)).path} at y=$it: till y=$it (the layer you stand on), not the air above it." } ?: ""
            return "No grass or dirt with open air above it in that box, so nothing to till.$ground"
        }
        val hoe = ensureHoe() ?: return "Tilling needs a hoe: obtain wooden_hoe (or any hoe) first."

        var water: BlockPos? = null
        val field = soil + already
        val isWater = { p: BlockPos -> world.getFluidState(p).`is`(FluidTags.WATER) }
        val dry = if (visibleOnly) emptyList() else FieldHydration.dryCells(field, isWater)
        var waterNote = ""
        if (dry.isNotEmpty() && a.y == b.y) {
            val cell = FieldHydration.waterCell(soil, dry)
            waterNote = when {
                cell == null -> ""
                !waterBucket() -> " No water_bucket to hydrate it: dig one cell of the field and pour a water bucket into it."
                else -> if (pourWater(cell)) {
                    water = cell
                    " Dug (${cell.x}, ${cell.y}, ${cell.z}) and poured water into it."
                } else {
                    " Could not pour water into (${cell.x}, ${cell.y}, ${cell.z})."
                }
            }
        }

        var tilled = 0
        val todo = soil.filter { it != water }.sortedWith(compareBy<BlockPos> { it.x }.thenBy { if (it.x % 2 == 0) it.z else -it.z })
        for (pos in todo) {
            if (idAt(pos) == farmland) {
                tilled++
                continue
            }
            if (!world.getBlockState(pos.above()).isAir && !blockInteraction.dig(pos.above())) continue
            if (!navigation.isWithinReach(pos, 4.0)) navigation.goNear(pos, 3)
            if (!inventoryOps.equip(hoe)) return "Lost the hoe while tilling after $tilled cells."
            blockInteraction.interact(pos, face = Direction.UP)
            if (awaitUntil(600, intervalMs = 50) { idAt(pos) == farmland }) tilled++
        }
        val now = cells.filter { idAt(it) == farmland }
        val y = soil.first().y
        return "Tilled $tilled of ${todo.size} grass/dirt cells to farmland at y=$y" +
            (if (already.isNotEmpty()) " (${already.size} were farmland already)" else "") + "." + waterNote + " " +
            hydration(now) + " Crops go on top (y=${y + 1}): plant seeds on each farmland block soon, " +
            "since farmland with neither water nor a crop turns back to dirt."
    }

    private fun hydrationNote(field: List<BlockPos>): String {
        val world = client.level ?: return ""
        val dry = FieldHydration.dryCells(field, { world.getFluidState(it).`is`(FluidTags.WATER) })
        if (dry.isEmpty()) return "All ${field.size} farmland cells have water within ${FieldHydration.RANGE} blocks."
        val sample = dry.take(4).joinToString(", ") { "(${it.x}, ${it.y}, ${it.z})" }
        return "${dry.size} of ${field.size} farmland cells have no water within ${FieldHydration.RANGE} blocks and will dry " +
            "(like $sample): put a water source at their level within ${FieldHydration.RANGE} blocks of them."
    }

    private fun hoeId(): Identifier? {
        val player = client.player ?: return null
        player.inventory.nonEmptyStacks().map { it.value }.firstOrNull { it.`is`(ItemTags.HOES) }?.let { return it.itemId }
        return null
    }

    private suspend fun ensureHoe(): Identifier? = hoeId() ?: if (CreativeSupply.available(client)) {
        val id = Identifier.parse("minecraft:diamond_hoe")
        CreativeSupply.give(client, id, 1) { inventoryOps.countItem(id) }
        hoeId()
    } else null

    private suspend fun waterBucket(): Boolean {
        val id = Identifier.parse("minecraft:water_bucket")
        if (inventoryOps.countItem(id) > 0) return true
        if (!CreativeSupply.available(client)) return false
        CreativeSupply.give(client, id, 1) { inventoryOps.countItem(id) }
        return inventoryOps.countItem(id) > 0
    }

    // aim at the hole's far inner wall so the bucket ray doesn't hit the rim and spill on top
    private suspend fun pourWater(cell: BlockPos): Boolean {
        val world = client.level ?: return false
        val player = client.player ?: return false
        val side = Direction.Plane.HORIZONTAL.map { cell.relative(it) }
            .filter { world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) && world.getBlockState(it.above()).isAir }
            .minByOrNull { it.above().distSqr(player.blockPosition()) } ?: return false
        navigation.goTo(side.above())
        if (player.blockPosition() != side.above()) return false
        if (!world.getBlockState(cell).isAir && !blockInteraction.dig(cell)) return false
        if (!inventoryOps.equip(Identifier.parse("minecraft:water_bucket"))) return false
        delay(50)
        val dx = (cell.x - side.x).toDouble()
        val dz = (cell.z - side.z).toDouble()
        blockInteraction.useHeldItemLookingAt(Vec3(cell.x + 0.5 + dx * 0.45, cell.y + 0.5, cell.z + 0.5 + dz * 0.45))
        return awaitUntil(1_500, intervalMs = 50) { world.getFluidState(cell).let { it.isSource && it.`is`(FluidTags.WATER) } }
    }

    private fun boxCells(a: BlockPos, b: BlockPos): List<BlockPos>? {
        val volume = (abs(a.x - b.x) + 1L) * (abs(a.y - b.y) + 1L) * (abs(a.z - b.z) + 1L)
        if (volume > MAX_AREA) return null
        return buildList {
            for (x in minOf(a.x, b.x)..maxOf(a.x, b.x))
                for (y in minOf(a.y, b.y)..maxOf(a.y, b.y))
                    for (z in minOf(a.z, b.z)..maxOf(a.z, b.z)) add(BlockPos(x, y, z))
        }
    }
}
