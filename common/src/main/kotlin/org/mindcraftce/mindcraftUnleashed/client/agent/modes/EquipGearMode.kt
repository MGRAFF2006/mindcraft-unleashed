package org.mindcraftce.mindcraftUnleashed.client.agent.modes

import kotlinx.coroutines.sync.withLock
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.level.Level
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.skills.itemId
import org.mindcraftce.mindcraftUnleashed.client.skills.nonEmptyStacks
import org.mindcraftce.mindcraftUnleashed.core.config.BehaviorConfig

class EquipGearMode : Mode {
    override val name = "equipGear"
    override fun isEnabled(behavior: BehaviorConfig) = behavior.equipGear
    override val runsWhileBusy = true
    override val survivalOnly = true
    override val cooldownMs = 15_000L

    companion object {
        val ARMOR_SUFFIX: Map<EquipmentSlot, String> = mapOf(
            EquipmentSlot.HEAD to "helmet",
            EquipmentSlot.CHEST to "chestplate",
            EquipmentSlot.LEGS to "leggings",
            EquipmentSlot.FEET to "boots"
        )

        // unknown/modded materials are 0 so the strictly greater check can't loop swaps
        private val TIERS = mapOf(
            "netherite" to 7, "diamond" to 6, "iron" to 5,
            "chainmail" to 4, "turtle" to 4, "copper" to 3, "golden" to 2, "leather" to 1
        )

        private val SHIELD = Identifier.parse("shield")
        private val TOTEM = Identifier.parse("totem_of_undying")
        const val TOTEM_HEALTH = 10f

        fun tierRank(itemPath: String): Int = TIERS[itemPath.substringBefore('_')] ?: 0

        // keep one gold piece on in the nether so piglins stay neutral
        fun shouldKeepWorn(wornPath: String, inNether: Boolean, wornGoldCount: Int): Boolean =
            wornPath == "elytra" || (inNether && wornPath.startsWith("golden_") && wornGoldCount <= 1)

        fun preferredOffhand(wornPath: String?, hasShield: Boolean, hasTotem: Boolean, health: Float): String? {
            if (health <= TOTEM_HEALTH && hasTotem && wornPath != "totem_of_undying") return "totem_of_undying"
            if (!wornPath.isNullOrEmpty()) return null
            return when {
                hasShield -> "shield"
                hasTotem -> "totem_of_undying"
                else -> null
            }
        }
    }

    override fun shouldTrigger(agent: Agent): Boolean {
        // The recovery routine is already selecting armor and offhand items.
        if (agent.deathWatcher.activeTrip() != null) return false
        val player = agent.client.player ?: return false
        // open container screen owns the slot clicks
        if (agent.inventoryOps.autoEquipLock.isLocked || player.containerMenu !== player.inventoryMenu) return false
        return armorUpgrades(agent).isNotEmpty() || desiredOffhand(agent) != null
    }

    override suspend fun execute(agent: Agent) {
        agent.inventoryOps.autoEquipLock.withLock {
            val player = agent.client.player ?: return
            if (player.containerMenu !== player.inventoryMenu) return

            for ((slot, itemId) in armorUpgrades(agent)) {
                agent.inventoryOps.equipToSlot(itemId, slot)
            }
            desiredOffhand(agent)?.let { agent.inventoryOps.equipToOffhand(it) }
        }
    }

    private fun armorUpgrades(agent: Agent): List<Pair<EquipmentSlot, Identifier>> {
        val player = agent.client.player ?: return emptyList()
        val bestPerSlot = mutableMapOf<EquipmentSlot, Pair<Identifier, Int>>()
        for ((index, stack) in player.inventory.nonEmptyStacks()) {
            if (index >= 36) continue
            val id = stack.itemId
            for ((slot, suffix) in ARMOR_SUFFIX) {
                if (!id.path.endsWith(suffix)) continue
                val rank = tierRank(id.path)
                if (rank > (bestPerSlot[slot]?.second ?: 0)) bestPerSlot[slot] = id to rank
            }
        }

        val inNether = agent.client.level?.dimension() == Level.NETHER
        var wornGold = ARMOR_SUFFIX.keys.count { s ->
            player.getItemBySlot(s).let { !it.isEmpty && it.itemId.path.startsWith("golden_") }
        }
        return bestPerSlot.mapNotNull { (slot, best) ->
            val worn = player.getItemBySlot(slot)
            if (!worn.isEmpty && shouldKeepWorn(worn.itemId.path, inNether, wornGold)) return@mapNotNull null
            val wornRank = if (worn.isEmpty) 0 else tierRank(worn.itemId.path)
            if (best.second > wornRank) {
                if (!worn.isEmpty && worn.itemId.path.startsWith("golden_") && !best.first.path.startsWith("golden_")) wornGold--
                slot to best.first
            } else null
        }
    }

    private fun desiredOffhand(agent: Agent): Identifier? {
        val player = agent.client.player ?: return null
        val worn = player.getItemBySlot(EquipmentSlot.OFFHAND)
        val wornPath = if (worn.isEmpty) null else worn.itemId.path
        val hasShield = agent.inventoryOps.findItem(SHIELD) != null
        val hasTotem = agent.inventoryOps.findItem(TOTEM) != null
        return preferredOffhand(wornPath, hasShield, hasTotem, player.health)?.let(Identifier::parse)
    }
}
