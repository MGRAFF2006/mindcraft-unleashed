package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel

object FeedModule : HudModule {
    override val dock = Dock.TOP_RIGHT
    private const val W = 158

    override fun build(p: Painter, s: HudState): Panel? {
        val entries = s.feed.activitySnapshot().takeLast(7)
        if (entries.isEmpty()) return null
        return p.build(W, HudTheme.SYS) {
            section("Feed", HudTheme.SYS)
            for ((i, e) in entries.withIndex()) {
                val alpha = (0xFF - (entries.lastIndex - i) * 0x1A).coerceAtLeast(0x70)
                custom(p.lineH) { cx, cy, cw ->
                    val lbl = p.fit(e.label, 70)
                    p.text(lbl, cx, cy, p.withAlpha(e.color, alpha), shadow = false)
                    val tx = cx + p.width(lbl) + 4
                    if (e.text.isNotBlank() && tx < cx + cw) {
                        p.text(p.fit(e.text, cx + cw - tx), tx, cy, p.withAlpha(HudTheme.FG2, alpha), shadow = false)
                    }
                }
            }
        }
    }
}
