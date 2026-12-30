package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.LiquidBlock
import net.minecraft.world.level.block.entity.SignBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.sideTexts
import org.mindcraftce.mindcraftUnleashed.client.compat.swingMainHand
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

private const val CONTENTS_TIMEOUT_MS = 1_500L

// items whose right-click goes through Item.use (eye raycast) rather than Item.useOn
private val USE_IN_AIR = listOf("bucket", "ender_pearl", "fishing_rod", "snowball", "egg")

class BlockInteraction(private val client: Minecraft) {

    private val placed = PlacedBlocks()
    private var placedLevel: Any? = null

    private fun placedHere(): PlacedBlocks {
        val level = client.level
        if (level !== placedLevel) {
            placed.clear()
            placedLevel = level
        }
        return placed
    }

    fun isOwnBlock(pos: BlockPos): Boolean {
        val state = client.level?.getBlockState(pos) ?: return false
        if (state.isAir || state.block is LiquidBlock) return false
        return placedHere().isOwn(pos, BuiltInRegistries.BLOCK.getKey(state.block).toString(), state.hasBlockEntity())
    }

    fun notePlaced(pos: BlockPos) {
        val state = client.level?.getBlockState(pos) ?: return
        if (state.isAir) return
        placedHere().record(pos, BuiltInRegistries.BLOCK.getKey(state.block).toString(), state.hasBlockEntity())
    }

    fun forgetPlaced(pos: BlockPos) = placedHere().forget(pos)

    suspend fun dig(
        pos: BlockPos,
        face: Direction = Direction.UP,
        timeoutMs: Long = 30_000L,
        aim: Vec3 = Vec3.atCenterOf(pos),
        abortIf: () -> Boolean = { false },
        done: (BlockState) -> Boolean = { it.isAir },
    ): Boolean {
        val player = client.player ?: return false
        val interactionManager = client.gameMode ?: return false
        val world = client.level ?: return false

        if (player.blockPosition().distManhattan(pos) > 6) return false
        val initial = onMainThread { world.getBlockState(pos) }
        if (done(initial)) return false

        onMainThread { player.aimAt(aim) }
        delay(50)
        val started = onMainThread { !abortIf() && interactionManager.startDestroyBlock(pos, face) }
        if (!started) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        var finished = false
        try {
            while (System.currentTimeMillis() < deadline) {
                if (done(onMainThread { world.getBlockState(pos) })) {
                    finished = true
                    return true
                }
                val aborted = onMainThread {
                    val stop = abortIf()
                    if (!stop) interactionManager.continueDestroyBlock(pos, face)
                    stop
                }
                if (aborted) return false
                delay(50)
            }
            finished = done(onMainThread { world.getBlockState(pos) })
            return finished
        } finally {
            if (!finished) cleanup { onMainThread { interactionManager.stopDestroyBlock() } }
        }
    }

    suspend fun placeBlock(pos: BlockPos, sneak: Boolean = true): Boolean = placeIfReady(pos, sneak) { true }

    internal suspend fun placeIfReady(pos: BlockPos, sneak: Boolean = true, ready: () -> Boolean): Boolean {
        val player = client.player ?: return false
        val interactionManager = client.gameMode ?: return false
        val world = client.level ?: return false

        if (!world.getBlockState(pos).isAir) return true
        if (player.blockPosition().distManhattan(pos) > 5) return false

        val priority = listOf(
            Direction.DOWN, Direction.NORTH, Direction.SOUTH,
            Direction.EAST, Direction.WEST, Direction.UP
        )
        fun usable(dir: Direction): Boolean {
            val neighbor = pos.relative(dir)
            val state = world.getBlockState(neighbor)
            if (state.isAir || !state.fluidState.isEmpty) return false
            return state.isFaceSturdy(world, neighbor, dir.opposite)
        }
        val adjacentDir = priority.firstOrNull { usable(it) }
            ?: priority.firstOrNull { d ->
                val s = world.getBlockState(pos.relative(d))
                !s.isAir && s.fluidState.isEmpty
            }
            ?: return false

        val adjacentPos = pos.relative(adjacentDir)
        val face = adjacentDir.opposite
        val hitPos = Vec3.atCenterOf(adjacentPos)
            .add(face.step().x * 0.5, face.step().y * 0.5, face.step().z * 0.5)

        repeat(3) {
            if (!onMainThread {
                    if (!ready()) return@onMainThread false
                    player.aimAt(hitPos)
                    true
                }) return false
            delay(100) // let the rotation reach the server first

            try {
                if (sneak) {
                    if (!onMainThread {
                            if (!ready()) return@onMainThread false
                            client.options.keyShift.isDown = true
                            true
                        }) return false
                    delay(50)
                }
                if (!onMainThread {
                    if (!ready()) return@onMainThread false
                    val hitResult = BlockHitResult(hitPos, face, adjacentPos, false)
                    interactionManager.useItemOn(player, InteractionHand.MAIN_HAND, hitResult)
                    player.swingMainHand()
                    true
                }) return false
            } finally {
                if (sneak) cleanup { onMainThread { client.options.keyShift.isDown = false } }
            }

            if (awaitUntil(500, intervalMs = 50) { !world.getBlockState(pos).isAir }) {
                notePlaced(pos)
                return true
            }
        }

        val placedOk = !world.getBlockState(pos).isAir
        if (placedOk) notePlaced(pos)
        return placedOk
    }

    suspend fun placeWithNeighbourFallback(target: BlockPos): BlockPos? {
        val world = client.level ?: return null
        val candidates = listOf(
            target,
            target.below(),
            target.north(), target.south(), target.east(), target.west(),
            target.above()
        )
        val bodies = onMainThread { nearbyBodies() }
        for (pos in candidates) {
            if (!world.getBlockState(pos).isAir || PlacementCells.overlapsAny(pos, bodies)) continue
            val supported = Direction.entries.any {
                val s = world.getBlockState(pos.relative(it))
                !s.isAir && s.fluidState.isEmpty
            }
            if (!supported) continue
            if (placeBlock(pos)) return pos
        }
        return null
    }

    // main thread
    fun nearbyBodies(): List<AABB> {
        val player = client.player ?: return emptyList()
        val world = client.level ?: return listOf(player.boundingBox)
        val near = world.getEntities(null as Entity?, player.boundingBox.inflate(PlacementCells.RADIUS + 2.0)) {
            it.blocksBuilding && !it.isRemoved
        }
        return near.map { it.boundingBox } + player.boundingBox
    }

    // main thread
    fun placementCandidates(): List<BlockPos> {
        val player = client.player ?: return emptyList()
        val world = client.level ?: return emptyList()
        return PlacementCells.candidates(
            player.blockPosition(), player.eyePosition, nearbyBodies(),
            replaceable = {
                val st = world.getBlockState(it)
                st.isAir || (st.canBeReplaced() && st.fluidState.isEmpty)
            },
            sturdyFloor = { world.getBlockState(it).isFaceSturdy(world, it, Direction.UP) },
            floorVisible = { cell ->
                // placeBlock clicks the floor's top face, check the ray reaches it without hitting a wall
                val face = Vec3(cell.x + 0.5, cell.y - 0.01, cell.z + 0.5)
                val hit = world.clip(ClipContext(player.eyePosition, face, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
                hit.type == HitResult.Type.BLOCK && hit.blockPos == cell.below()
            }
        )
    }

    suspend fun placeAtNearestCell(attempts: Int = 3): BlockPos? {
        val world = client.level ?: return null
        for (cell in onMainThread { placementCandidates() }.take(attempts)) {
            // clear grass and stuff first so placeBlock doesn't think the cell is taken
            if (!world.getBlockState(cell).isAir && !dig(cell)) continue
            if (placeBlock(cell)) return cell
        }
        return null
    }

    suspend fun interact(pos: BlockPos, sneak: Boolean = false, face: Direction? = Direction.UP): Boolean {
        val player = client.player ?: return false
        val interactionManager = client.gameMode ?: return false

        // euclidean like Navigation.isWithinReach, not manhattan
        if (player.distanceToSqr(Vec3.atCenterOf(pos)) > MAX_REACH * MAX_REACH) return false
        val side = face ?: facingSide(player.eyePosition, pos)

        onMainThread { player.aimAt(Vec3.atCenterOf(pos)) }
        delay(50)
        if (sneak) {
            onMainThread { client.options.keyShift.isDown = true }
            delay(100) // shift state reaches the server next tick
        }
        try {
            onMainThread {
                val hitResult = BlockHitResult(Vec3.atCenterOf(pos).relative(side, 0.5), side, pos, false)
                interactionManager.useItemOn(player, InteractionHand.MAIN_HAND, hitResult)
            }
            delay(50)
        } finally {
            if (sneak) cleanup { onMainThread { client.options.keyShift.isDown = false } }
        }
        return true
    }

    // interactItem so items acting in Item.use() (buckets, pearls) raycast from the eyes
    suspend fun useHeldItemLookingAt(aim: Vec3): Boolean {
        val player = client.player ?: return false
        val interactionManager = client.gameMode ?: return false

        onMainThread { player.aimAt(aim) }
        delay(120) // let the rotation reach the server first
        onMainThread { interactionManager.useItem(player, InteractionHand.MAIN_HAND) }
        delay(50)
        return true
    }

    // matches BucketItem.use() (OUTLINE + blockInteractionRange) so pours/scoops fail fast and don't misclick
    fun clipBucket(aim: Vec3, fluidMode: ClipContext.Fluid): BlockHitResult? {
        val player = client.player ?: return null
        val world = client.level ?: return null
        val eye = player.eyePosition
        val delta = aim.subtract(eye)
        if (delta.lengthSqr() < 1e-6) return null
        val reach = player.blockInteractionRange()
        val end = eye.add(delta.normalize().scale(reach))
        val hit = world.clip(ClipContext(eye, end, ClipContext.Block.OUTLINE, fluidMode, player))
        return if (hit.type == HitResult.Type.BLOCK) hit else null
    }

    suspend fun useBucketAt(
        expectedItem: Identifier,
        aim: Vec3,
        fluidMode: ClipContext.Fluid,
        sneak: Boolean = false,
        accept: (BlockHitResult) -> Boolean,
    ): Boolean {
        val player = client.player ?: return false
        val interactionManager = client.gameMode ?: return false
        try {
            if (sneak) {
                // wait for the crouch eye height drop (1.62 -> 1.27) before the pitch
                onMainThread { client.options.keyShift.isDown = true }
                awaitUntil(250, 25) { onMainThread { player.eyeHeight < 1.35f } }
            }
            onMainThread { player.aimAt(aim) }
            delay(120)
            val fired = onMainThread {
                val held: ItemStack = player.mainHandItem
                if (held.isEmpty || held.itemId != expectedItem) return@onMainThread false
                val hit = clipBucket(aim, fluidMode) ?: return@onMainThread false
                if (!accept(hit)) return@onMainThread false
                interactionManager.useItem(player, InteractionHand.MAIN_HAND)
                true
            }
            if (fired) delay(50)
            return fired
        } finally {
            if (sneak) cleanup { onMainThread { client.options.keyShift.isDown = false } }
        }
    }

    suspend fun useBlock(pos: BlockPos, sneak: Boolean = false): Boolean {
        val held = client.player?.mainHandItem ?: return false
        val path = if (held.isEmpty) "" else held.itemId.path
        if (!sneak && USE_IN_AIR.any { path.endsWith(it) }) return useHeldItemLookingAt(Vec3.atCenterOf(pos))
        return interact(pos, sneak)
    }

    suspend fun awaitScreenHandler(timeoutMs: Long = 3000): AbstractContainerMenu? {
        val player = client.player ?: return null
        val playerHandler = player.inventoryMenu
        awaitUntil(timeoutMs) { player.containerMenu !== playerHandler }
        val menu = player.containerMenu.takeIf { it !== playerHandler } ?: return null
        // slot contents come in a later packet (stateId stays 0 till synced)
        awaitUntil(CONTENTS_TIMEOUT_MS) { menu.stateId != 0 }
        return menu
    }

    // try eye-facing side first with an empty hand, then other faces for sided/multipart blocks
    suspend fun interactAndAwait(pos: BlockPos, timeoutMs: Long = 3000, sneak: Boolean = false,
                                 otherFaceTimeoutMs: Long = OTHER_FACE_TIMEOUT_MS, otherFaces: Int = 5): AbstractContainerMenu? {
        val player = client.player ?: return null
        if (client.level?.getBlockState(pos)?.isAir != false) return null
        // empty hand so the click can't accidentally place a held block
        emptyHand()
        val first = facingSide(player.eyePosition, pos)
        if (!interact(pos, sneak, face = first)) return null
        awaitScreenHandler(timeoutMs)?.let { return it }
        if (!emptyHand() || client.level?.getBlockState(pos)?.isAir != false) return null
        for (face in Direction.entries.filter { it != first }.sortedBy { Vec3.atCenterOf(pos).relative(it, 0.5).distanceToSqr(player.eyePosition) }.take(otherFaces)) {
            if (!interact(pos, sneak, face)) return null
            awaitScreenHandler(otherFaceTimeoutMs)?.let { return it }
        }
        return null
    }

    private suspend fun emptyHand(): Boolean = onMainThread {
        val inv = client.player?.inventory ?: return@onMainThread false
        if (inv.getItem(inv.selectedSlot).isEmpty) return@onMainThread true
        val free = (0..8).firstOrNull { inv.getItem(it).isEmpty } ?: return@onMainThread false
        inv.selectedSlot = free
        true
    }

    fun readSign(pos: BlockPos): List<String>? {
        val world = client.level ?: return null
        val be = world.getBlockEntity(pos) as? SignBlockEntity ?: return null
        return be.sideTexts().flatMap { text -> text.getMessages(false).map { it.string }.filter { it.isNotBlank() } }
    }

    private companion object {
        // feet to block center, server allows 5.5 from eyes to the block's box
        const val MAX_REACH = 5.0
        const val OTHER_FACE_TIMEOUT_MS = 700L

        fun facingSide(eye: Vec3, pos: BlockPos): Direction {
            val d = eye.subtract(Vec3.atCenterOf(pos))
            val ax = Math.abs(d.x)
            val ay = Math.abs(d.y)
            val az = Math.abs(d.z)
            return when {
                ay >= ax && ay >= az -> if (d.y > 0) Direction.UP else Direction.DOWN
                ax >= az -> if (d.x > 0) Direction.EAST else Direction.WEST
                else -> if (d.z > 0) Direction.SOUTH else Direction.NORTH
            }
        }
    }
}
