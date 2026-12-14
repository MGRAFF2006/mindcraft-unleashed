package org.mindcraftce.mindcraftUnleashed.client.skills

import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MerchantMenu
import net.minecraft.world.item.ItemStack
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

private const val OFFERS_TIMEOUT_MS = 3_000L

class Trading(
    private val client: Minecraft,
    private val entityInteraction: EntityInteraction,
) {
    data class OfferInfo(
        val index: Int,
        val cost: String,
        val result: String,
        val uses: Int,
        val maxUses: Int,
        val disabled: Boolean,
    ) {
        fun describe(): String {
            val status = if (disabled) " [locked]" else ""
            return "$index: $cost -> $result ($uses/$maxUses used)$status"
        }
    }

    suspend fun listOffers(entity: Entity): List<OfferInfo>? {
        val handler = entityInteraction.interactAndAwait(entity) as? MerchantMenu ?: return null
        val player = client.player
        try {
            if (!awaitOffers(handler)) return emptyList()
            return onMainThread { handler.offers.toList() }.mapIndexed { i, offer ->
                val a = describe(offer.costA)
                val b = offer.costB.takeIf { !it.isEmpty }?.let { " + " + describe(it) } ?: ""
                OfferInfo(
                    index = i,
                    cost = a + b,
                    result = describe(offer.result),
                    uses = offer.uses,
                    maxUses = offer.maxUses,
                    disabled = offer.isOutOfStock,
                )
            }
        } finally {
            onMainThread { player?.closeContainer() }
        }
    }

    suspend fun trade(entity: Entity, index: Int, count: Int): Pair<Int, String> {
        val handler = entityInteraction.interactAndAwait(entity) as? MerchantMenu
            ?: return 0 to "no merchant screen opened"
        val player = client.player ?: return 0 to "not connected"
        val syncId = handler.containerId

        try {
            if (!awaitOffers(handler)) return 0 to "the trader sent no offers"
            if (index < 0 || index >= handler.offers.size) {
                return 0 to "trade index $index out of range (0..${handler.offers.size - 1})"
            }
            if (handler.offers[index].isOutOfStock) return 0 to "that trade is locked"

            var traded = 0
            repeat(count) {
                val offer = handler.offers[index]
                val usesBefore = offer.uses

                // selecting the recipe autofills inputs from the inventory
                onMainThread {
                    handler.setSelectionHint(index)
                    handler.tryMoveItems(index)
                    player.connection.send(ServerboundSelectTradePacket(index))
                }

                // output only fills if we could afford the inputs
                val affordable = awaitUntil(2000) { !handler.slots[2].item.isEmpty }
                if (!affordable) {
                    return traded to if (traded == 0) "can't afford this trade" else "ran out of payment items"
                }

                onMainThread {
                    client.gameMode?.handleContainerInput(syncId, 2, 0, ContainerInput.QUICK_MOVE, player)
                }

                val confirmed = awaitUntil(2000) { offer.uses > usesBefore || handler.slots[2].item.isEmpty }
                if (!confirmed) return traded to "trade did not register (server lag?)"
                traded++
            }
            return traded to "ok"
        } finally {
            onMainThread { player.closeContainer() }
        }
    }

    // offers come in a later packet after the screen opens
    private suspend fun awaitOffers(handler: MerchantMenu): Boolean =
        awaitUntil(OFFERS_TIMEOUT_MS, 50) { handler.offers.isNotEmpty() }

    private fun describe(stack: ItemStack): String = "${stack.count}x ${stack.itemId.path}"
}
