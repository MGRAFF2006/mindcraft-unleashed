package org.mindcraftce.mindcraftUnleashed.client.agent

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.inventory.AbstractContainerMenu
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.cleanup
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread

/** A delayed open packet can outlive a cancelled trip. Never close an arbitrary next screen. */
internal object TripMenu {
    fun matches(expectedId: Int, actualId: Int, ownsScreen: Boolean, cursorEmpty: Boolean) =
        expectedId > 0 && expectedId == actualId && ownsScreen && cursorEmpty

    suspend fun confirmedId(agent: Agent, player: LocalPlayer, expected: (AbstractContainerMenu) -> Boolean): Int? {
        val server = agent.client.singleplayerServer ?: return null
        val uuid = player.uuid
        return withContext(server.asCoroutineDispatcher()) {
            server.playerList.getPlayer(uuid)?.containerMenu?.takeIf(expected)?.containerId
        }
    }

    suspend fun closeLate(agent: Agent, player: LocalPlayer, expected: (AbstractContainerMenu) -> Boolean) {
        val client = agent.client
        val server = client.singleplayerServer ?: return
        cleanup(1_500) {
            // The interaction was already sent. Only watch for the menu the integrated server actually opened.
            val id = confirmedId(agent, player, expected) ?: return@cleanup
            awaitUntil(1_000) {
                onMainThread {
                    if (client.player !== player || client.singleplayerServer !== server ||
                        !agent.inventoryOps.privateSurvivalHelper()) return@onMainThread true
                    val menu = player.containerMenu
                    if (menu === player.inventoryMenu) return@onMainThread false
                    val screen = client.currentScreen() as? AbstractContainerScreen<*>
                    if (matches(id, menu.containerId, screen?.menu === menu, menu.carried.isEmpty))
                        player.closeContainer()
                    true
                }
            }
        }
    }
}
