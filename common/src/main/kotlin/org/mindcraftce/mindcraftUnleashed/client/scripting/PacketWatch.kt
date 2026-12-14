package org.mindcraftce.mindcraftUnleashed.client.scripting

import net.minecraft.client.Minecraft
import org.slf4j.LoggerFactory

// blocks packets from bot-layer host calls on remote servers
object PacketWatch {
    private val logger = LoggerFactory.getLogger("MindcraftPacketWatch")
    private val active = ThreadLocal<String?>()
    private val attempted = ThreadLocal<String?>()

    @Volatile var remoteServer: () -> Boolean = {
        Minecraft.getInstance().let { it.connection != null && !it.isLocalServer }
    }

    @JvmStatic
    fun blocks(packet: Any): Boolean {
        val owner = active.get() ?: return false
        if (attempted.get() == null) attempted.set(packet.javaClass.simpleName)
        logger.warn("Dropped {} sent by a host call of {} on a server", packet.javaClass.simpleName, owner)
        return true
    }

    fun <T> readOnly(owner: String, block: () -> T): T {
        if (active.get() != null || !runCatching { remoteServer() }.getOrDefault(true)) return block()
        active.set(owner)
        attempted.remove()
        try {
            val result = block()
            attempted.get()?.let { throw SecurityException(refusal(it)) }
            return result
        } finally {
            active.remove()
            attempted.remove()
        }
    }

    fun refusal(packet: String) = "this host call sent $packet to the server; on a multiplayer server bot-written host calls may only " +
        "read, so do this through screen/menu input (menu.*, screen.*, skills.useBlock) instead"
}
