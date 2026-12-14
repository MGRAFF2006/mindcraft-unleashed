package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel

object NavModule : HudModule {
    override val dock = Dock.BOTTOM_LEFT
    private const val W = 236

    override fun build(p: Painter, s: HudState): Panel {
        val ps = s.pathStatus
        return p.build(W, HudTheme.SYS) {
            section("Nav", HudTheme.SYS)

            if (s.currentAction != null) {
                val ageS = (s.actionAgeMs.coerceAtLeast(0) / 1000)
                kv("ACTION", "${s.currentAction}  ${ageS}s", HudTheme.TASK, 1)
            } else {
                kv("ACTION", "idle", HudTheme.FG2, 1)
            }

            if (!s.baritone) {
                text("baritone offline, limited nav", HudTheme.RED, indent = 2)
            } else if (ps != null && (ps.isPathing || ps.processName != null)) {
                val eta = ps.estimatedSecondsRemaining
                val ok = s.pathProgressing
                val color = if (ok) HudTheme.RP else HudTheme.RED
                val trailing = when {
                    eta != null -> "~${eta.toInt()}s"
                    !ok -> "stalled"
                    else -> "pathing"
                }
                // baritone doesn't give total path length so it's just a sweep bar
                custom(p.lineH + 4) { cx, cy, cw ->
                    p.label(p.fit(ps.processName ?: "path", 60), cx, cy, HudTheme.FG2)
                    p.textRight(trailing, cx + cw, cy, color)
                    val by = cy + p.tr.lineHeight + 2
                    p.fill(cx, by, cx + cw, by + 3, p.withAlpha(HudTheme.LINE, 0xBB))
                    val seg = cw / 4
                    val off = ((p.now % 1400L) / 1400.0 * (cw + seg) - seg).toInt()
                    p.fill((cx + off).coerceAtLeast(cx), by, (cx + off + seg).coerceAtMost(cx + cw), by + 3, color)
                }
                ps.goal?.let { kv("GOAL", p.fit(it, 150), HudTheme.FG2, 1) }
            } else {
                text("not pathing", HudTheme.FG3, indent = 2)
            }
        }
    }
}
