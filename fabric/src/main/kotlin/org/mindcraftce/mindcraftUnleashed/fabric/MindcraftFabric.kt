package org.mindcraftce.mindcraftUnleashed.fabric

import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.minecraft.client.KeyMapping
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.platform.ClientHooks

class MindcraftFabric : ClientModInitializer {
    override fun onInitializeClient() {
        ClientHooks.initialize()

        // vanilla chat comes on CHAT, modded/plugin servers often send it on GAME
        ClientReceiveMessageEvents.CHAT.register { message, signedMessage, sender, _, _ ->
            ClientHooks.onPlayerChat(message.string, sender?.name(), signedMessage?.signedContent())
        }
        ClientReceiveMessageEvents.GAME.register { message, overlay ->
            ClientHooks.onGameMessage(message.string, overlay, system = message)
        }

        val category = KeyMapping.Category.register(ClientHooks.keyCategoryId)
        val toggleHudKey = KeyMappingHelper.registerKeyMapping(ClientHooks.toggleHudKey(category))
        val operatorKey = KeyMappingHelper.registerKeyMapping(ClientHooks.operatorKey(category))

        ClientTickEvents.START_CLIENT_TICK.register { ClientHooks.onClientTickStart() }
        ClientTickEvents.END_CLIENT_TICK.register { client ->
            while (toggleHudKey.consumeClick()) ClientHooks.onHudToggle()
            while (operatorKey.consumeClick()) ClientHooks.openOperator(client)
            ClientHooks.onClientTickEnd(client)
        }
        ClientPlayConnectionEvents.JOIN.register { _, _, client -> ClientHooks.onJoin(client) }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> ClientHooks.onDisconnect() }

        HudElementRegistry.addLast(HUD_ID, HudElement { ctx, _ -> ClientHooks.renderHud(ctx) })
    }

    companion object {
        private val HUD_ID = Identifier.fromNamespaceAndPath("mindcraft-unleashed", "agent_hud")
    }
}
