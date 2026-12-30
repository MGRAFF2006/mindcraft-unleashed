package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import kotlinx.coroutines.delay
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.monster.piglin.Piglin
import net.minecraft.world.entity.monster.piglin.PiglinArmPose
import net.minecraft.world.entity.monster.piglin.PiglinBrute
import net.minecraft.world.entity.player.Inventory
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.skills.InventorySnapshot
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.intArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg

object PiglinBarter {
    private const val BARTER_WAIT_MS = 7_500L
    private const val PIGLIN_RANGE = 32.0
    private const val BRUTE_AVOID_SQ = 16.0 * 16.0
    private const val MAX_BATCH = 3

    private val GOLD_INGOT = Identifier.parse("gold_ingot")
    private val GOLD_BLOCK = Identifier.parse("gold_block")
    private val GOLD_NUGGET = Identifier.parse("gold_nugget")
    private val GOLDEN_BOOTS = Identifier.parse("golden_boots")

    // barters gold with adult piglins until count of target (or count ingots spent if target is null)
    suspend fun barter(agent: Agent, target: Identifier?, count: Int, maxGold: Int): String {
        val player = agent.client.player ?: return "Not connected"
        val world = agent.client.level ?: return "Not connected"

        prepareGoldIngots(agent, maxGold)
        if (agent.inventoryOps.countItem(GOLD_INGOT) == 0) {
            return "No gold_ingot to barter with: obtain gold ingots first (nether gold ore smelts, or bring gold from the overworld)."
        }
        ensureGoldArmor(agent)?.let { return it }
        if (agent.inventoryOps.countItem(GOLD_INGOT) == 0) {
            return "Used remaining gold to craft golden_boots; gather more gold_ingot before bartering."
        }

        val before = InventorySnapshot.take(player)
        fun gainedTarget() = target?.let { t ->
            InventorySnapshot.diff(before, InventorySnapshot.take(player))[t] ?: 0
        } ?: 0

        var goldSpent = 0
        var noPiglinStrikes = 0
        var stopReason: String? = null

        while (goldSpent < maxGold && agent.inventoryOps.countItem(GOLD_INGOT) > 0) {
            if (target != null && gainedTarget() >= count) break
            if (target == null && goldSpent >= count) break
            if (!hasRoomForDrop(agent, target)) {
                stopReason = "Inventory is full from barter loot; clear a slot before bartering more."
                break
            }

            val scan = onMainThread {
                val brutes = world.entitiesForRendering().filterIsInstance<PiglinBrute>()
                    .filter { it.isAlive && it.distanceToSqr(player) <= (PIGLIN_RANGE + 16) * (PIGLIN_RANGE + 16) }
                val adults = world.entitiesForRendering().filterIsInstance<Piglin>()
                    .filter { !it.isBaby && it.isAlive && it.distanceToSqr(player) <= PIGLIN_RANGE * PIGLIN_RANGE }
                val hostile = adults.any { isHostile(it, player) }
                val safe = adults.filter { p -> agent.worldReader.canSee(p) && !isHostile(p, player) && brutes.none { b -> b.distanceToSqr(p) <= BRUTE_AVOID_SQ } }
                    .sortedWith(compareBy<Piglin> { if (it.armPose == PiglinArmPose.ADMIRING_ITEM) 1 else 0 }.thenBy { it.distanceToSqr(player) })
                Triple(safe, adults.isNotEmpty() && brutes.isNotEmpty(), hostile)
            }
            val (piglins, onlyNearBrute, anyHostile) = scan
            if (anyHostile) {
                stopReason = if (agent.fairPlay) "Unsafe to barter here. Back off and check your armor."
                    else "Nearby piglins are hostile; back off and make sure gold armor is worn."
                break
            }
            if (piglins.isEmpty()) {
                if (onlyNearBrute) {
                    stopReason = if (agent.fairPlay) "No safe piglins in sight. Search elsewhere."
                        else "Only piglins near a piglin brute are in range; move away from the bastion before bartering."
                    break
                }
                if (++noPiglinStrikes >= 2) break
                delay(2_000)
                continue
            }
            noPiglinStrikes = 0

            val handed = ArrayList<Piglin>(MAX_BATCH)
            for (piglin in piglins.take(MAX_BATCH)) {
                if (goldSpent >= maxGold || agent.inventoryOps.countItem(GOLD_INGOT) == 0) break
                if (target == null && goldSpent >= count) break
                if (!agent.entityInteraction.approach(piglin)) continue
                if (!agent.inventoryOps.equip(GOLD_INGOT)) break
                val ingotsBefore = agent.inventoryOps.countItem(GOLD_INGOT)
                agent.entityInteraction.interact(piglin)
                val consumed = awaitUntil(400, 50) { agent.inventoryOps.countItem(GOLD_INGOT) < ingotsBefore }
                if (consumed) {
                    goldSpent += ingotsBefore - agent.inventoryOps.countItem(GOLD_INGOT)
                    handed.add(piglin)
                }
            }
            if (handed.isEmpty()) {
                delay(1_500)
                continue
            }

            awaitUntil(BARTER_WAIT_MS, 250) {
                onMainThread { handed.all { !it.isAlive || it.armPose != PiglinArmPose.ADMIRING_ITEM } }
            }
            delay(500)
            DropPickup.collect(agent, 8.0) { target == null || it.item.itemId == target }
        }

        val gains = InventorySnapshot.formatGains(InventorySnapshot.diff(before, InventorySnapshot.take(player)))
        val goal = when {
            target == null -> "bartered $goldSpent gold"
            gainedTarget() >= count -> "got $count ${target.path} for $goldSpent gold"
            else -> "spent $goldSpent gold but only got ${gainedTarget()}/$count ${target.path} " +
                "(barter loot is random, ~11 gold per obsidian on average; bring more gold and retry)"
        }
        val tail = stopReason?.let { " $it" } ?: if (goldSpent == 0)
            " No safe adult piglins within ${PIGLIN_RANGE.toInt()} blocks. They live in crimson forests and nether wastes."
        else ""
        return "Piglin barter: $goal. Gains: $gains.$tail"
    }

    private fun isHostile(piglin: Piglin, player: LocalPlayer): Boolean =
        piglin.isAggressive ||
            player.lastHurtByMob === piglin ||
            piglin.armPose == PiglinArmPose.ATTACKING_WITH_MELEE_WEAPON ||
            piglin.armPose == PiglinArmPose.CROSSBOW_CHARGE

    private fun hasRoomForDrop(agent: Agent, target: Identifier?): Boolean {
        val inv = agent.client.player?.inventory ?: return false
        for (i in 0 until Inventory.INVENTORY_SIZE) {
            val st = inv.getItem(i)
            if (st.isEmpty) return true
            if (target != null && st.itemId == target && st.count < st.maxStackSize) return true
        }
        return false
    }

    private suspend fun prepareGoldIngots(agent: Agent, want: Int) {
        val have = agent.inventoryOps.countItem(GOLD_INGOT)
        if (have >= want) return
        val blocks = agent.inventoryOps.countItem(GOLD_BLOCK)
        if (blocks > 0) {
            val needBlocks = minOf(blocks, (want - have + 8) / 9)
            if (needBlocks > 0) agent.crafting.craft(GOLD_INGOT, needBlocks * 9)
        }
        val afterBlocks = agent.inventoryOps.countItem(GOLD_INGOT)
        val nuggets = agent.inventoryOps.countItem(GOLD_NUGGET)
        if (afterBlocks < want && nuggets >= 9) {
            val craftable = minOf(nuggets / 9, want - afterBlocks)
            if (craftable > 0) agent.crafting.craft(GOLD_INGOT, craftable)
        }
    }

    private suspend fun ensureGoldArmor(agent: Agent): String? {
        val player = agent.client.player ?: return "Not connected"
        val slots = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
        fun wearingGold() = slots.any { slot ->
            val worn = player.getItemBySlot(slot)
            !worn.isEmpty && BuiltInRegistries.ITEM.getKey(worn.item).path.startsWith("golden_")
        }
        if (onMainThread { wearingGold() }) return null

        // boots/helmet first so chestplate/elytra stays on
        for (piece in listOf("golden_boots", "golden_helmet", "golden_leggings", "golden_chestplate")) {
            val id = Identifier.parse(piece)
            if (piece == "golden_chestplate" && onMainThread { player.getItemBySlot(EquipmentSlot.CHEST).let { !it.isEmpty && it.itemId.path == "elytra" } }) {
                continue
            }
            if (agent.inventoryOps.findItem(id) != null) {
                agent.inventoryOps.equip(id)
                if (onMainThread { wearingGold() }) return null
            }
        }

        if (agent.inventoryOps.countItem(GOLD_INGOT) >= 5) {
            val crafted = agent.crafting.craft(GOLDEN_BOOTS, 1)
            if (crafted.success && agent.inventoryOps.equip(GOLDEN_BOOTS) && onMainThread { wearingGold() }) {
                return null
            }
        }

        return "Piglins attack players not wearing gold armor and angry piglins never barter. " +
            "Craft any gold armor piece first (golden_boots = 4 gold_ingot), equip it, then retry."
    }
}

object PiglinBarterTool : Tool {
    override val name = "barterPiglins"
    override val description = "Barter gold ingots with piglins in the Nether: hands over gold and " +
        "collects the thrown loot (random: ender pearls, obsidian, string, crying obsidian, ...). " +
        "Requires wearing any gold armor piece (auto-equips or crafts golden_boots if gold is held). Optionally keeps " +
        "bartering until a specific item is obtained."
    override val parameters = listOf(
        ToolParameter("item", "string", "Stop once this item is obtained, like 'obsidian', 'ender_pearl'. " +
            "Omit to just barter a number of ingots.", required = false),
        ToolParameter("count", "integer", "How many of the item (or, without item, how many ingots to barter). Default 1", required = false),
        ToolParameter("maxGold", "integer", "Gold budget cap (default: all held gold)", required = false)
    )
    override val isAction = true
    override val timeoutMs = 300_000L

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val item = args.stringArg("item")?.takeIf { it.isNotBlank() }?.let { Identifier.parse(it) }
        val count = (args.intArg("count") ?: 1).coerceAtLeast(1)
        val heldGold = agent.inventoryOps.countItem(Identifier.parse("gold_ingot")) +
            agent.inventoryOps.countItem(Identifier.parse("gold_block")) * 9 +
            agent.inventoryOps.countItem(Identifier.parse("gold_nugget")) / 9
        val maxGold = (args.intArg("maxGold") ?: heldGold).coerceAtMost(heldGold)
        return PiglinBarter.barter(agent, item, count, maxGold)
    }
}
