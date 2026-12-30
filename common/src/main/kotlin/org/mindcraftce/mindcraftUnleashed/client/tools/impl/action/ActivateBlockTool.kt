package org.mindcraftce.mindcraftUnleashed.client.tools.impl.action

import org.mindcraftce.mindcraftUnleashed.core.tools.coordsArg
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import org.mindcraftce.mindcraftUnleashed.client.agent.Agent
import org.mindcraftce.mindcraftUnleashed.client.awaitUntil
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.showScreen
import org.mindcraftce.mindcraftUnleashed.client.onMainThread
import org.mindcraftce.mindcraftUnleashed.client.tools.Tool
import org.mindcraftce.mindcraftUnleashed.core.tools.ToolParameter
import org.mindcraftce.mindcraftUnleashed.core.tools.boolArg
import org.mindcraftce.mindcraftUnleashed.core.tools.stringArg
import org.mindcraftce.mindcraftUnleashed.client.world.idString

object ActivateBlockTool : Tool {
    override val name = "activateBlock"
    override val description =
        "Right-click a block to activate it: levers, buttons, doors, trapdoors, fence gates, " +
        "note blocks, redstone components, modded machines. Optionally hold an item (a wrench, a " +
        "tool) and/or sneak while clicking. Navigates to the block first."
    override val parameters = listOf(
        ToolParameter("x", "integer", "X coordinate"),
        ToolParameter("y", "integer", "Y coordinate"),
        ToolParameter("z", "integer", "Z coordinate"),
        ToolParameter("item", "string", "Item to hold while clicking (default: whatever is held)", required = false),
        ToolParameter("sneak", "boolean", "Sneak while clicking (secondary use; mod wrenches)", required = false),
    )
    override val isAction = true

    override suspend fun execute(agent: Agent, args: Map<String, Any?>): String {
        val (x, y, z) = args.coordsArg() ?: return "Invalid coordinates (need integer x, y, z)"
        val pos = BlockPos(x, y, z)
        val world = agent.client.level ?: return "Not connected"
        if (!onMainThread { agent.worldReader.canSee(pos) }) return "Blocker: Move into sight of the block before activation."
        if (world.getBlockState(pos).isAir) return "Nothing to activate at ($x, $y, $z)"
        val item = args.stringArg("item")?.takeIf { it.isNotBlank() }?.let(Identifier::parse)
        if (item != null && !agent.inventoryOps.equip(item)) return "No '${idString(item)}' in inventory"
        val sneak = args.boolArg("sneak")

        agent.navigation.goNear(pos, 2)
        val client = agent.client
        val before = onMainThread { client.currentScreen() }
        if (!onMainThread { agent.worldReader.canSee(pos) }) return "Blocker: The block is no longer visible."
        val ok = agent.blockInteraction.useBlock(pos, sneak)
        val how = listOfNotNull(item?.let { "with ${idString(it)}" }, "sneaking".takeIf { sneak }).joinToString(" ")
        if (!ok) return "Could not reach the block at ($x, $y, $z) to activate it"
        val activated = "Activated block at ($x, $y, $z)${if (how.isEmpty()) "" else " $how"}"
        // a machine menu or custom screen can open a tick or two later and block movement, so report and close it
        if (!awaitUntil(SCREEN_WAIT_MS) { client.currentScreen().let { it != null && it !== before } }) return activated
        val opened = onMainThread {
            val screen = client.currentScreen() ?: return@onMainThread null
            val player = client.player
            val menu = player?.containerMenu?.takeIf { it !== player.inventoryMenu }
            val type = menu?.let { agent.menuOps.menuType(it) }?.let { ", menu ${idString(it)}" }.orEmpty()
            val blockSlots = menu?.let { m -> agent.menuOps.snapshot(m).count { it.block } } ?: 0
            if (menu != null) player.closeContainer() else client.showScreen(null)
            Opened("\"${screen.title.string}\" (${screen.javaClass.name}$type)", blockSlots)
        } ?: return activated
        val hint = if (opened.blockSlots > 0) " It has ${opened.blockSlots} item slot(s): use the container tool to work them." else ""
        return "$activated. Opened screen ${opened.text} and closed it.$hint"
    }

    private class Opened(val text: String, val blockSlots: Int)

    private const val SCREEN_WAIT_MS = 1_000L
}
