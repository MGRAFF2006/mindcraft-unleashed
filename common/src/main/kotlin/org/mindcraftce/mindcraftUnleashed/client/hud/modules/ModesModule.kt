package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.client.agent.privateHelperWorld
import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel

object ModesModule : HudModule {
    override val dock = Dock.BOTTOM_RIGHT
    private const val W = 160

    override fun build(p: Painter, s: HudState): Panel = p.build(W, HudTheme.SYS) {
        section("Systems", HudTheme.SYS)
        val b = s.behavior
        val lighting = if (s.agent.privateHelperWorld()) s.agent.playerHabits.lightingEnabled(b) else b.torchPlace
        val modes = listOf(
            "brain" to b.brainEnabled, "autoEat" to b.autoEat, "defense" to b.selfDefense,
            "danger" to b.dangerAvoidance, "water" to b.waterSafety, "torch" to lighting,
            "collect" to b.autoCollect, "rp" to b.rpAgent, "prompt" to b.selfPrompter,
        )
        val cw = contentWidth
        val chipH = p.tr.lineHeight + 3
        val gap = 3
        var row = ArrayList<Pair<String, Boolean>>()
        var rowW = 0
        fun chipW(name: String) = 9 + p.width(name) + 6
        fun emit(items: List<Pair<String, Boolean>>) {
            custom(chipH + gap) { cx, cy, _ ->
                var x = cx
                for ((name, on) in items) {
                    val w = chipW(name)
                    drawChip(p, x, cy, w, chipH, name, on)
                    x += w + gap
                }
            }
        }
        for (m in modes) {
            val w = chipW(m.first)
            if (rowW > 0 && rowW + w > cw) {
                emit(row)
                row = ArrayList()
                rowW = 0
            }
            row.add(m)
            rowW += w + gap
        }
        if (row.isNotEmpty()) emit(row)
    }

    private fun drawChip(p: Painter, x: Int, y: Int, w: Int, h: Int, name: String, on: Boolean) {
        val bg = if (on) p.withAlpha(HudTheme.RP, 0x22) else p.withAlpha(HudTheme.LINE2, 0x66)
        p.roundRect(x, y, x + w, y + h, bg)
        if (on) p.fill(x + 1, y, x + w - 1, y + 1, p.withAlpha(HudTheme.RP, 0x55))
        val led = if (on) HudTheme.RP else HudTheme.FG3
        p.dot(x + 4, y + h / 2, 2, led, glow = on)
        p.text(name, x + 9, y + (h - p.tr.lineHeight) / 2 + 1, if (on) HudTheme.FG1 else HudTheme.FG3, shadow = false)
    }
}
