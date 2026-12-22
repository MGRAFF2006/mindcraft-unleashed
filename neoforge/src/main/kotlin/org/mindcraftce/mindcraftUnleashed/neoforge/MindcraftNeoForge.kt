package org.mindcraftce.mindcraftUnleashed.neoforge

import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier
import net.neoforged.api.distmarker.Dist
import net.neoforged.fml.common.Mod
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent
import net.neoforged.neoforge.client.gui.GuiLayer
import org.mindcraftce.mindcraftUnleashed.client.platform.ClientHooks
import thedarkcolour.kotlinforforge.neoforge.forge.FORGE_BUS
import thedarkcolour.kotlinforforge.neoforge.forge.MOD_BUS

@Mod("mindcraft_unleashed", dist = [Dist.CLIENT])
object MindcraftNeoForge {
    // neoforge mod ids can't use '-', identifier namespaces can, so assets and the
    // hud layer keep fabric's hyphenated name
    private val HUD_ID = Identifier.fromNamespaceAndPath("mindcraft-unleashed", "agent_hud")

    private val keyCategory = KeyMapping.Category(ClientHooks.keyCategoryId)
    private val operatorKey = ClientHooks.operatorKey(keyCategory)
    private val toggleHudKey = ClientHooks.toggleHudKey(keyCategory)

    init {
        ClientHooks.initialize()

        MOD_BUS.addListener(RegisterKeyMappingsEvent::class.java) {
            it.registerCategory(keyCategory)
            it.register(toggleHudKey)
            it.register(operatorKey)
        }
        MOD_BUS.addListener(RegisterGuiLayersEvent::class.java) {
            it.registerAboveAll(HUD_ID, GuiLayer { ctx, _ -> ClientHooks.renderHud(ctx) })
        }

        FORGE_BUS.addListener(ClientTickEvent.Pre::class.java) { _ -> ClientHooks.onClientTickStart() }
        FORGE_BUS.addListener(ClientTickEvent.Post::class.java) { _ ->
            while (toggleHudKey.consumeClick()) ClientHooks.onHudToggle()
            while (operatorKey.consumeClick()) ClientHooks.openOperator(Minecraft.getInstance())
            ClientHooks.onClientTickEnd(Minecraft.getInstance())
        }
        // plugin servers often send relayed player chat as System events, not Player
        FORGE_BUS.addListener(ClientChatReceivedEvent.Player::class.java) {
            ClientHooks.onGameMessage(it.message.string, false)
        }
        FORGE_BUS.addListener(ClientChatReceivedEvent.System::class.java) {
            ClientHooks.onGameMessage(it.message.string, it.isOverlay, system = it.message)
        }
        FORGE_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn::class.java) { _ -> ClientHooks.onJoin(Minecraft.getInstance()) }
        FORGE_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut::class.java) { _ -> ClientHooks.onDisconnect() }
    }
}
