package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel

object AgentCoreModule : HudModule {
    override val dock = Dock.TOP_LEFT
    private const val W = 158

    override fun build(p: Painter, s: HudState): Panel = p.build(W, HudTheme.SYS) {
        val fh = p.tr.lineHeight

        custom(p.lineH) { cx, cy, cw ->
            p.label(p.fit(s.name, cw - 14), cx, cy, HudTheme.FG0, spacing = 1)
            val on = s.stateColor != HudTheme.FG3
            val a = if (on) (0x66 + p.pulse(900) * 0x99).toInt().coerceAtMost(0xFF) else 0x40
            p.dot(cx + cw - 4, cy + fh / 2, 3, p.withAlpha(s.stateColor, a), glow = on)
        }
        custom(fh) { cx, cy, _ -> p.label("MINDCRAFT UNLEASHED", cx, cy, HudTheme.FG3, spacing = 1) }

        gap(4)
        lamp(this, p, "BRAIN", HudTheme.BRAIN, s.brainModel, s.behavior.brainEnabled, s.feed.brainBusy)
        lamp(this, p, "TASK", HudTheme.TASK, s.taskModel, true, s.processing || s.acting)
        if (s.behavior.rpAgent) lamp(this, p, "RP", HudTheme.RP, s.rpModel, true, s.now - s.feed.lastRpAt < 1500)

        gap(3)
        custom(p.lineH + 1) { cx, cy, cw ->
            p.label("STATE", cx, cy, HudTheme.FG2)
            val lw = p.labelWidth("STATE") + 6
            val txt = p.fit(s.stateLabel, cw - lw - 8)
            val vw = p.width(txt) + 8
            p.roundRect(cx + lw, cy - 1, cx + lw + vw, cy + p.tr.lineHeight + 1, p.withAlpha(s.stateColor, 0x24))
            p.fill(cx + lw, cy - 1, cx + lw + 2, cy + p.tr.lineHeight + 1, s.stateColor)
            p.text(txt, cx + lw + 6, cy, s.stateColor)
        }
    }

    private fun lamp(panel: Panel, p: Painter, label: String, accent: Int, model: String, enabled: Boolean, active: Boolean) {
        panel.custom(p.lineH) { cx, cy, cw ->
            val fh = p.tr.lineHeight
            val on = enabled && active
            val ledColor = when {
                !enabled -> HudTheme.FG3
                on -> p.withAlpha(accent, (0x88 + p.pulse(750) * 0x77).toInt().coerceAtMost(0xFF))
                else -> p.withAlpha(accent, 0x55)
            }
            p.dot(cx + 3, cy + fh / 2, 2, ledColor, glow = on)
            val lw = p.label(label, cx + 9, cy, if (enabled) accent else HudTheme.FG3)
            val mx = cx + 9 + lw + 4
            val fittedModel = p.fit(if (enabled) model else "off", cx + cw - mx)
            p.text(fittedModel, mx, cy, HudTheme.FG3, shadow = false)
        }
    }
}
