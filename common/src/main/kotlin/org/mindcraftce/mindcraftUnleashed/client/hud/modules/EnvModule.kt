package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

object EnvModule : HudModule {
    override val dock = Dock.TOP_CENTER
    private const val W = 168
    private const val ARC_H = 30

    override fun build(p: Painter, s: HudState): Panel = p.build(W, HudTheme.SYS) {
        val tt = (((s.timeRaw % 24000) + 24000) % 24000).toInt()
        val night = tt in 13000..23000

        custom(ARC_H) { cx, cy, cw ->
            val midX = cx + cw / 2
            val baseY = cy + ARC_H - 4
            val rx = (cw / 2 - 6).toFloat()
            val arc = (ARC_H - 8).toFloat()
            p.fill(cx + 4, baseY, cx + cw - 4, baseY + 1, p.withAlpha(HudTheme.LINE2, 0xFF))
            val n = 28
            for (i in 0..n) {
                val a = PI * i / n
                val px = (midX - cos(a) * rx).toInt()
                val py = (baseY - sin(a) * arc).toInt()
                p.fill(px, py, px + 1, py + 1, p.withAlpha(HudTheme.LINEHI, 0x66))
            }
            val frac = if (!night) (tt.coerceIn(0, 12000) / 12000f) else ((tt - 13000).coerceIn(0, 10000) / 10000f)
            val a = PI * frac
            val bx = (midX - cos(a) * rx).toInt()
            val by = (baseY - sin(a) * arc).toInt()
            if (night) {
                p.dot(bx, by, 3, HudTheme.FG1)
                p.fill(bx + 1, by - 2, bx + 4, by + 1, HudTheme.INK1)
            } else {
                val glow = (0x55 + p.pulse(2400) * 0x44).toInt()
                p.dot(bx, by, 2, HudTheme.GOLD)
                p.fill(bx - 4, by - 4, bx + 4, by + 4, p.withAlpha(HudTheme.GOLD, glow / 3))
            }
        }

        val totalMin = ((tt / 1000.0) * 60 + 360).toInt()
        val mins = ((totalMin % 1440) + 1440) % 1440
        val clock = String.format(Locale.ROOT, "%02d:%02d", mins / 60, mins % 60)
        val (wLabel, wColor) = when (s.weather) {
            "thunder" -> "THUNDER" to HudTheme.VIOLET
            "rain" -> "RAIN" to HudTheme.SYS
            else -> "CLEAR" to HudTheme.FG2
        }
        custom(p.lineH) { cx, cy, cw ->
            p.label(clock, cx, cy, HudTheme.FG0)
            p.text(s.timeName, cx + p.labelWidth(clock) + 6, cy, HudTheme.FG2, shadow = false)
            p.textRight(wLabel, cx + cw, cy, wColor)
        }

        kv("BIOME", p.fit("${s.dimension} · ${s.biome}", 150), HudTheme.FG1, 1)
        s.pos?.let { kv("POS", "${it.x}  ${it.y}  ${it.z}", HudTheme.FG1, 1) }

        val ll = s.blockLight
        val (lc, ltxt) = when {
            ll <= 0 -> HudTheme.RED to "SPAWNABLE"
            ll < 8 -> HudTheme.GOLD to "dim"
            else -> HudTheme.RP to "safe"
        }
        custom(p.lineH + 4) { cx, cy, cw ->
            p.label("LIGHT", cx, cy, HudTheme.FG2)
            p.textRight("$ll · $ltxt", cx + cw, cy, lc)
            p.bar(cx, cy + p.tr.lineHeight + 2, cw, 3, ll / 15f, lc)
        }
    }
}
