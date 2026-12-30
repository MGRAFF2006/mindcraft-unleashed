package org.mindcraftce.mindcraftUnleashed.client.skills

import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.phys.EntityHitResult
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.compat.swingMainHand
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

class EntityInteraction(
    private val client: Minecraft,
    private val navigation: Navigation,
) {

    suspend fun approach(entity: Entity): Boolean {
        val player = client.player ?: return false
        if (!onMainThread { navigation.canTrack(entity) }) return false
        if (player.distanceToSqr(entity) <= 9.0) return true
        navigation.goNear(entity.blockPosition(), 2)
        return onMainThread { navigation.canTrack(entity) && player.distanceToSqr(entity) <= 16.0 }
    }

    suspend fun interact(entity: Entity): Boolean {
        val player = client.player ?: return false
        val im = client.gameMode ?: return false
        val accepted = onMainThread {
            if (!navigation.canTrack(entity)) return@onMainThread false
            player.aimAt(entity.eyePosition)
            im.interact(player, entity, EntityHitResult(entity, entity.boundingBox.center), InteractionHand.MAIN_HAND).consumesAction()
                .also { player.swingMainHand() }
        }
        delay(100)
        return accepted
    }

    suspend fun interactAndAwait(entity: Entity, timeoutMs: Long = 3000): AbstractContainerMenu? {
        val player = client.player ?: return null
        if (!approach(entity)) return null
        val playerHandler = player.inventoryMenu
        interact(entity)
        awaitUntil(timeoutMs) { player.containerMenu !== playerHandler }
        val menu = player.containerMenu.takeIf { it !== playerHandler } ?: return null
        // slots come in a later packet (stateId stays 0 till synced)
        awaitUntil(1_500) { menu.stateId != 0 }
        return menu
    }

    suspend fun mount(entity: Entity): Boolean {
        val player = client.player ?: return false
        if (!approach(entity)) return false
        interact(entity)
        delay(200)
        return player.isPassenger()
    }

    suspend fun dismount(): Boolean {
        val player = client.player ?: return false
        if (!player.isPassenger()) return true
        try {
            onMainThread { client.options.keyShift.isDown = true }
            delay(150)
        } finally {
            onMainThread { client.options.keyShift.isDown = false }
        }
        delay(100)
        return !player.isPassenger()
    }
}
