package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel

object CognitionModule : HudModule {
    override val dock = Dock.BOTTOM_LEFT
    private const val W = 236

    override fun build(p: Painter, s: HudState): Panel {
        val f = s.feed
        val brainTurn = f.brainBusy
        val accent = if (brainTurn) HudTheme.BRAIN else HudTheme.TASK
        val title = if (brainTurn) "Brain" else "Task"

        return p.build(W, accent) {
            custom(p.lineH) { cx, cy, cw ->
                val lw = p.label(title, cx, cy, accent)
                val (status, sc) = when {
                    s.streaming -> "generating ${p.spinner()}" to accent
                    s.processing -> "thinking ${p.spinner()}" to accent
                    brainTurn -> "deciding ${p.spinner()}" to HudTheme.BRAIN
                    s.acting -> "acting" to HudTheme.TASK
                    else -> "idle" to HudTheme.FG3
                }
                p.textRight(status, cx + cw, cy, sc)
                p.hGradient(cx + lw + 5, cx + cw - p.width(status) - 6, cy + p.tr.lineHeight / 2,
                    p.withAlpha(accent, 0x66), p.withAlpha(accent, 0x00))
            }

            val reason = if (brainTurn && f.brainReason.isNotBlank()) "(${f.brainReason})" else ""
            if (reason.isNotEmpty()) text(reason, HudTheme.FG2, indent = 2)

            val body: String = when {
                s.streaming && f.streamTail.isNotBlank() -> f.streamTail
                brainTurn && f.brainThought.isNotBlank() -> f.brainThought
                f.taskThought.isNotBlank() -> f.taskThought
                else -> "awaiting input…"
            }
            val bodyColor = if (body == "awaiting input…") HudTheme.FG3 else HudTheme.FG1
            val lines = p.wrapLines(body, contentWidth).takeLast(4)
            for ((i, od) in lines.withIndex()) {
                val last = i == lines.lastIndex
                add(p.lineH) { cx, cy, _ ->
                    p.ordered(od, cx, cy, bodyColor)
                    if (last && s.streaming && p.blink(560)) {
                        val w = p.tr.width(od)
                        p.fill(cx + w + 1, cy, cx + w + 5, cy + p.tr.lineHeight, accent)
                    }
                }
            }

            val tool = if (brainTurn) f.brainLastTool else f.taskLastTool
            if (tool.isNotBlank()) text("→ $tool", HudTheme.FG2, indent = 2)
        }
    }
}
