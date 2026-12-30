package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.core.agent.GoalStatus
import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel

object ObjectiveModule : HudModule {
    override val dock = Dock.TOP_LEFT
    private const val W = 158

    override fun build(p: Painter, s: HudState): Panel? {
        val active = s.goal
        val directive = s.directive
        val sg = s.selfGoal
        val queue = s.goals.filter {
            it !== active && (it.status == GoalStatus.ACTIVE || it.status == GoalStatus.PAUSED)
        }
        val failed = if (active == null && directive == null && sg.isNullOrBlank()) s.agent.goalManager.failedDelivery() else null
        if (active == null && directive == null && sg.isNullOrBlank() && queue.isEmpty() && failed == null) return null

        return p.build(W, HudTheme.SYS) {
            section("Objective", HudTheme.SYS)

            if (active != null) {
                val titleLines = p.wrapLines(active.description, contentWidth - 10).take(2)
                for ((i, od) in titleLines.withIndex()) {
                    add(p.lineH) { cx, cy, _ ->
                        if (i == 0) p.dot(cx + 3, cy + p.tr.lineHeight / 2, 2,
                            p.withAlpha(HudTheme.TASK, (0x99 + p.pulse(900) * 0x66).toInt().coerceAtMost(0xFF)))
                        p.ordered(od, cx + 10, cy, HudTheme.FG0)
                    }
                }
                s.agent.inventoryProgress(active.id)?.let { wrap(it, HudTheme.FG1, 2) }
                for (sub in s.agent.goalManager.summarySteps(active).take(5)) {
                    val (mark, color) = subMark(sub.status)
                    val on = sub.status == GoalStatus.ACTIVE
                    custom(p.lineH) { cx, cy, cw ->
                        val mc = if (on) p.withAlpha(color, (0x99 + p.pulse(800) * 0x66).toInt().coerceAtMost(0xFF)) else color
                        p.text("[$mark]", cx + 8, cy, mc)
                        p.text(p.fit(sub.description, cw - 26), cx + 24, cy, if (on) HudTheme.FG1 else HudTheme.FG2)
                    }
                }
                active.progressLog.lastOrNull()?.let { wrap("· $it", HudTheme.FG2, 1, indent = 8) }
            } else if (!sg.isNullOrBlank()) {
                wrap(sg, HudTheme.FG0, 2)
            } else if (failed != null) {
                wrap("Lost on death · ${failed.description}", HudTheme.RED, 2)
            }

            if (queue.isNotEmpty()) {
                gap(3)
                custom(p.lineH) { cx, cy, _ -> p.label("Queue", cx, cy, HudTheme.FG2) }
                for (g in queue.take(4)) {
                    val (mark, color) = if (g.status == GoalStatus.PAUSED) "=" to HudTheme.FG3 else ">" to HudTheme.TASK
                    val prio = if (g.priority != 0) "p${g.priority} " else ""
                    custom(p.lineH) { cx, cy, cw ->
                        p.text(mark, cx + 4, cy, color)
                        p.text(p.fit("$prio${g.description}", cw - 16), cx + 14, cy, HudTheme.FG2, shadow = false)
                    }
                }
                if (queue.size > 4) custom(p.lineH) { cx, cy, _ ->
                    p.text("+${queue.size - 4} more", cx + 14, cy, HudTheme.FG3, shadow = false)
                }
            }

            if (directive != null && s.behavior.brainEnabled) {
                gap(2)
                kv("DIR", directive.objective, HudTheme.FG1, 2)
                directive.directive.takeIf { it.isNotBlank() }?.let { wrap("~ $it", HudTheme.FG2, 2, indent = 2) }
            }
            if (s.dormant) custom(p.lineH) { cx, cy, _ -> p.text("· dormant (awaiting brain)", cx + 2, cy, HudTheme.FG3) }
        }
    }

    private fun subMark(status: GoalStatus): Pair<String, Int> = when (status) {
        GoalStatus.COMPLETED -> "x" to HudTheme.RP
        GoalStatus.FAILED -> "!" to HudTheme.RED
        GoalStatus.PAUSED -> "-" to HudTheme.FG3
        GoalStatus.ACTIVE -> ">" to HudTheme.TASK
    }
}
