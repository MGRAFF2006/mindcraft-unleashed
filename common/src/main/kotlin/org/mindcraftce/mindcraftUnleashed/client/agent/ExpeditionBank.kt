package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.phys.Vec3
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.tools.impl.action.ShelterTool
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerOwnership
import org.mindcraftce.mindcraftUnleashed.core.agent.ContainerRecord
import org.mindcraftce.mindcraftUnleashed.core.agent.WorldPos
import org.mindcraftce.mindcraftUnleashed.core.api.BrainEventBus
import java.util.WeakHashMap

internal class ExpeditionBank {
    // WorldMemory also infers OWN near home. Require explicit permission for this live chest.
    private val owned = WeakHashMap<BlockEntity, Boolean>()
    private var lastAttempt: Long? = null

    fun noteOwnership(agent: Agent, pos: BlockPos, ownership: ContainerOwnership) {
        val chest = agent.client.level?.getBlockEntity(pos) ?: return
        if (ownership == ContainerOwnership.OWN) owned[chest] = true else owned.remove(chest)
    }

    internal fun eligible(record: ContainerRecord, here: WorldPos, confirmed: Boolean) =
        confirmed && record.ownership == ContainerOwnership.OWN && record.blockType == "chest" &&
            here.sameDimension(record.pos) && here.distSqr(record.pos) <= 16

    // Main thread. Checking the live block entity also rejects a replacement at the same position.
    internal fun confirmedChest(agent: Agent, record: ContainerRecord): Boolean {
        val here = agent.currentWorldPos() ?: return false
        val world = agent.client.level ?: return false
        val pos = BlockPos(record.pos.x, record.pos.y, record.pos.z)
        if (!world.isLoaded(pos)) return false
        val chest = world.getBlockEntity(pos) ?: return false
        val state = world.getBlockState(pos)
        return eligible(record, here, chest in owned) && state.block === Blocks.CHEST &&
            state.getValue(BlockStateProperties.CHEST_TYPE) == ChestType.SINGLE
    }

    internal data class Stack(val slot: Int, val item: String, val count: Int)
    internal data class Deposit(val source: Stack, val keep: Int)

    // Free-form projects can implicitly need gems or gold (rails, gear, clocks).
    // Only bank on recognized resource, travel and diamond-equipment missions.
    internal fun recognized(text: String): Boolean =
        text.isBlank() || text == "Assemble enchanted diamond equipment" || SurvivalRoute.parse(text) != null ||
            org.mindcraftce.mindcraftUnleashed.core.agent.GoalManager.parseTarget(text) is
                org.mindcraftce.mindcraftUnleashed.core.agent.GoalTarget.LocationReached ||
            Regex("""(?i)(mine|gather|collect) (?:[0-9]+ )?(coal|wood|stone|iron|cobblestone|logs)|explore (?:a |the )?(cave|area|surface)""").matches(text.trim())

    // One stack per material, with three loose diamonds kept for a replacement pickaxe.
    internal fun plan(stacks: List<Stack>, mission: String): List<Deposit> {
        val text = mission.lowercase()
        val spare = buildList {
            if (listOf("diamond", "diamant", "enchant", "verzauber", "netherit").none { it in text }) add("diamond")
            if (listOf("gold", "piglin", "barter", "netherit").none { it in text }) add("gold_ingot")
            if (listOf("emerald", "smaragd", "trad", "handel", "tausch").none { it in text }) add("emerald")
        }
        return spare.mapNotNull { item ->
            val plain = stacks.filter { it.item == item }
            val source = plain.maxByOrNull { it.count } ?: return@mapNotNull null
            val reserve = if (item == "diamond") 3 else 0
            val surplus = plain.sumOf { it.count } - reserve
            if (surplus <= 0) null else Deposit(source, (source.count - surplus).coerceAtLeast(0))
        }
    }

    private fun ItemStack.plain(slot: Int): Stack? =
        if (isEmpty || !componentsPatch.isEmpty || itemId.namespace != "minecraft") null
        else Stack(slot, itemId.path, count)

    suspend fun prepare(agent: Agent, action: String) {
        if (action !in setOf("explore", "goToYLevel", "mine")) return
        val directive = agent.currentDirective ?: return
        val goal = agent.goalManager.getActiveGoal() ?: return
        val client = agent.client
        val player = client.player ?: return
        val world = client.level ?: return
        val server = client.singleplayerServer ?: return
        val context = currentCoroutineContext()
        val generation = agent.brain.currentGeneration()
        fun current() = context.isActive && agent.currentDirective === directive &&
            agent.goalManager.getActiveGoal() === goal && client.player === player && client.level === world &&
            agent.brain.currentGeneration() == generation && agent.activeSurvivalHelper() && agent.config.behavior.fastMacros &&
            !agent.assists.paused(SurvivalAssists.Feature.BANK) && !agent.modeRunner.isRunning &&
            !agent.navigation.isPathing && !agent.sheltered && !player.isSecondaryUseActive &&
            !client.options.keyAttack.isDown && !client.options.keyUse.isDown &&
            player.onGround() && !player.isInWater && !player.isInLava && !player.isOnFire &&
            !player.isUsingItem && !player.isSleeping && player.health >= 14 && player.foodData.foodLevel >= 8 &&
            ShelterTool.nearestHostile(agent) == null
        fun mission(): String? {
            val jobs = listOf(goal.description, directive.objective, directive.briefing, directive.directive)
            if (goal.subGoals.isNotEmpty() || !jobs.all(::recognized)) return null
            return agent.goalManager.toText() + " " + jobs.joinToString(" ")
        }
        fun available(record: ContainerRecord) = client.level === world && confirmedChest(agent, record)

        fun ownsScreen(menu: ChestMenu) = client.player === player && player.containerMenu === menu &&
            (client.currentScreen() as? AbstractContainerScreen<*>)?.menu === menu && menu.carried.isEmpty
        val lock = agent.inventoryOps.autoEquipLock
        if (!lock.tryLock()) return
        var opened: ChestMenu? = null
        var attempted: BlockPos? = null
        try {
            // Finish identifying the chest even if Stop arrives between the click and its open packet.
            var before: List<ItemStack>? = null
            var target: ContainerRecord? = null
            suspend fun serverContents(menu: ChestMenu, pos: BlockPos) = withContext(server.asCoroutineDispatcher()) {
                val remote = server.playerList.getPlayer(player.uuid)?.containerMenu as? ChestMenu
                if (remote == null || remote.containerId != menu.containerId || !remote.carried.isEmpty ||
                    remote.slots.first().container !== server.getLevel(world.dimension())?.getBlockEntity(pos)) null
                else remote.slots.map { it.item.copy() }
            }
            cleanup(1_000) {
                val opening = currentCoroutineContext()
                val pos = onMainThread {
                    if (owned.isEmpty() || !current() || client.currentScreen() != null ||
                        player.containerMenu !== player.inventoryMenu || !player.inventoryMenu.carried.isEmpty ||
                        (1..4).any { player.inventoryMenu.slots[it].hasItem() } || client.options.keyShift.isDown ||
                        lastAttempt?.let { System.nanoTime() - it < 60_000_000_000L } == true) return@onMainThread null
                    val inv = player.inventory
                    val deposits = plan((0..35).mapNotNull { inv.getItem(it).plain(it) }, mission() ?: return@onMainThread null)
                    if (deposits.isEmpty()) return@onMainThread null
                    // A plain loose gem or ingot cannot be placed or used on a block either.
                    val hand = (0..8).firstOrNull { inv.getItem(it).isEmpty }
                        ?: deposits.firstOrNull { it.source.slot < 9 }?.source?.slot ?: return@onMainThread null
                    val here = agent.currentWorldPos() ?: return@onMainThread null
                    val record = agent.memoryBank.world.containersNear(here, 4.0).firstOrNull(::available)
                        ?: return@onMainThread null
                    val chest = BlockPos(record.pos.x, record.pos.y, record.pos.z)
                    val hit = agent.blockInteraction.clipBucket(Vec3.atCenterOf(chest), ClipContext.Fluid.NONE)
                        ?.takeIf { it.blockPos == chest } ?: return@onMainThread null
                    val game = client.gameMode ?: return@onMainThread null
                    if (!opening.isActive || !current()) return@onMainThread null
                    target = record
                    lastAttempt = System.nanoTime()
                    val prior = inv.selectedSlot
                    try {
                        inv.selectedSlot = hand
                        if (game.useItemOn(player, InteractionHand.MAIN_HAND, hit).consumesAction()) attempted = chest
                    } finally {
                        inv.selectedSlot = prior
                    }
                    chest.takeIf { attempted != null }
                } ?: return@cleanup
                awaitUntil(600) { onMainThread { client.player !== player || player.containerMenu !== player.inventoryMenu } }
                val menu = onMainThread { player.containerMenu as? ChestMenu } ?: return@cleanup
                before = serverContents(menu, pos) ?: return@cleanup
                opened = menu
                awaitUntil(200) { onMainThread { menu.stateId != 0 } }
            }
            val menu = opened ?: return
            val record = target ?: return
            val initial = before ?: return
            val pos = BlockPos(record.pos.x, record.pos.y, record.pos.z)
            val expected = initial.toMutableList()
            val moved = onMainThread<List<Deposit>> {
                val game = client.gameMode ?: return@onMainThread emptyList()
                if (!ownsScreen(menu) || menu.rowCount != 3 || initial.size != menu.slots.size ||
                    menu.stateId == 0 || initial.indices.any { !ItemStack.matches(initial[it], menu.slots[it].item) })
                    return@onMainThread emptyList()
                val deposits = plan((27 until initial.size).mapNotNull { initial[it].plain(it) }, mission() ?: return@onMainThread emptyList())
                val sent = mutableListOf<Deposit>()
                for (deposit in deposits) {
                    if (!current() || !available(record) || agent.memoryBank.world.containerAt(record.pos) != record) break
                    val destination = (0 until 27).firstOrNull { menu.slots[it].item.isEmpty } ?: break
                    val source = deposit.source.slot
                    // No suspension while holding anything. Put the reserve back in its original slot.
                    fun click(slot: Int, button: Int = 0) =
                        game.handleContainerInput(menu.containerId, slot, button, ContainerInput.PICKUP, player)
                    try {
                        click(source)
                        repeat(deposit.keep) { click(source, 1) }
                        click(destination)
                    } finally {
                        if (!menu.carried.isEmpty && player.containerMenu === menu) click(source)
                    }
                    expected[source] = initial[source].copyWithCount(deposit.keep)
                    expected[destination] = initial[source].copyWithCount(deposit.source.count - deposit.keep)
                    if (!ownsScreen(menu) || !ItemStack.matches(expected[source], menu.slots[source].item) ||
                        !ItemStack.matches(expected[destination], menu.slots[destination].item)) break
                    sent += deposit
                }
                sent
            }
            if (moved.isEmpty()) return
            val verified = withTimeoutOrNull(600) {
                awaitUntil(500) {
                    val actual = serverContents(menu, pos)
                    actual != null && actual.size == expected.size && expected.indices.all { ItemStack.matches(expected[it], actual[it]) }
                }
            }
            if (verified == true) onMainThread {
                if (!current() || !available(record) || agent.memoryBank.world.containerAt(record.pos) != record) return@onMainThread
                val contents = expected.take(27).filterNot { it.isEmpty }
                val counts = contents.groupingBy { it.itemId }.fold(0) { total, stack -> total + stack.count }
                agent.containerMemory.record(pos, counts, dimension = record.pos.dimension, freeSlots = 27 - contents.size)
                BrainEventBus.emit("expedition_bank", mapOf("chest" to record.pos.shortText(),
                    "deposited" to moved.joinToString { "${it.source.item} x${it.source.count - it.keep}" }))
            }
        } finally {
            try {
                val pos = attempted
                if (pos != null && opened == null) TripMenu.closeLate(agent, player) {
                    it is ChestMenu && it.slots.first().container === server.getLevel(world.dimension())?.getBlockEntity(pos)
                }
                opened?.let { menu -> cleanup { onMainThread {
                    if (ownsScreen(menu)) player.closeContainer()
                } } }
            } finally {
                lock.unlock()
            }
        }
    }
}
