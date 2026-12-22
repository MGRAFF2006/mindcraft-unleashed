package org.mindcraftce.mindcraftUnleashed.client.hud

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.ChatScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.currentScreen
import org.mindcraftce.mindcraftUnleashed.client.compat.isHudHidden
import org.mindcraftce.mindcraftUnleashed.client.hud.modules.*
import org.mindcraftce.mindcraftUnleashed.client.platform.ClientHooks

object HudManager {
    @Volatile var visible: Boolean = true
    private var registered = false

    private var feed = HudFeed()

    private val modules: List<HudModule> = listOf(
        AgentCoreModule, ObjectiveModule,
        RadarModule, FeedModule,
        EnvModule,
        CognitionModule, NavModule,
        ModesModule,
    )

    private const val MARGIN = 6
    private const val GAP = 4

    fun register() {
        if (registered) return
        registered = true
        feed.subscribe()
    }

    internal fun clearFeed() {
        feed.unsubscribe()
        feed = HudFeed()
        if (registered) feed.subscribe()
    }

    internal fun render(ctx: GuiGraphicsExtractor) {
        if (!visible) return
        val client = Minecraft.getInstance()
        if (client.isHudHidden()) return
        val agent = ClientHooks.agent ?: return

        val now = System.currentTimeMillis()
        val p = Painter(ctx, client.font, now)
        val s = HudState(agent, client, feed, now)
        val w = ctx.guiWidth()
        val h = ctx.guiHeight()

        val byDock = HashMap<Dock, MutableList<Panel>>()
        for (m in modules) {
            val panel = try { m.build(p, s) } catch (_: Throwable) { null } ?: continue
            if (!panel.isEmpty) byDock.getOrPut(m.dock) { mutableListOf() }.add(panel)
        }

        // on narrow screens TOP_CENTER goes into TOP_LEFT so it doesn't overlap the sides
        byDock[Dock.TOP_CENTER]?.let { center ->
            val leftW = byDock[Dock.TOP_LEFT]?.maxOf { it.width } ?: 0
            val rightW = byDock[Dock.TOP_RIGHT]?.maxOf { it.width } ?: 0
            val gapAvail = w - (MARGIN + leftW + 8) - (rightW + MARGIN + 8)
            if (center.maxOf { it.width } > gapAvail) {
                byDock.getOrPut(Dock.TOP_LEFT) { mutableListOf() }.addAll(center)
                byDock.remove(Dock.TOP_CENTER)
            }
        }

        topDown(byDock[Dock.TOP_LEFT], left = true, w = w)
        topDown(byDock[Dock.TOP_RIGHT], left = false, w = w)
        topCenter(byDock[Dock.TOP_CENTER], w = w)

        val chatOpen = client.currentScreen() is ChatScreen
        bottomUp(byDock[Dock.BOTTOM_LEFT], floor = h - (if (chatOpen) 86 else 52), left = true, w = w)
        bottomUp(byDock[Dock.BOTTOM_RIGHT], floor = h - 40, left = false, w = w)

        AlertLayer.render(p, s, w)
    }

    private fun topDown(panels: List<Panel>?, left: Boolean, w: Int) {
        panels ?: return
        var y = MARGIN
        for (panel in panels) {
            val x = if (left) MARGIN else w - MARGIN - panel.width
            panel.render(x, y)
            y += panel.outerHeight + GAP
        }
    }

    private fun topCenter(panels: List<Panel>?, w: Int) {
        panels ?: return
        var y = MARGIN
        for (panel in panels) {
            panel.render((w - panel.width) / 2, y)
            y += panel.outerHeight + GAP
        }
    }

    private fun bottomUp(panels: List<Panel>?, floor: Int, left: Boolean, w: Int) {
        panels ?: return
        var y = floor
        for (panel in panels.asReversed()) {
            y -= panel.outerHeight
            val x = if (left) MARGIN else w - MARGIN - panel.width
            panel.render(x, y)
            y -= GAP
        }
    }
}
