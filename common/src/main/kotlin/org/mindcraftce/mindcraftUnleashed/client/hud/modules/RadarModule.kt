package org.mindcraftce.mindcraftUnleashed.client.hud.modules

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import org.mindcraftce.mindcraftUnleashed.client.hud.Dock
import org.mindcraftce.mindcraftUnleashed.client.hud.HudModule
import org.mindcraftce.mindcraftUnleashed.client.hud.HudState
import org.mindcraftce.mindcraftUnleashed.client.hud.HudTheme
import org.mindcraftce.mindcraftUnleashed.client.hud.Painter
import org.mindcraftce.mindcraftUnleashed.client.hud.Panel
import kotlin.math.cos
import kotlin.math.sin

object RadarModule : HudModule {
    override val dock = Dock.TOP_RIGHT
    private const val W = 104
    private const val RANGE = 32.0

    private enum class Kind(val color: Int) {
        HOSTILE(HudTheme.RED), PLAYER(HudTheme.SYS), PASSIVE(HudTheme.RP), ITEM(HudTheme.GOLD)
    }
    private class Blip(val dx: Double, val dz: Double, val kind: Kind)

    @Volatile private var cache: List<Blip> = emptyList()
    @Volatile private var hostiles = 0
    private var lastScan = 0L

    private fun rescan(s: HudState) {
        val world = s.client.level ?: return
        val player = s.player ?: return
        val px = player.x
        val pz = player.z
        val r2 = RANGE * RANGE
        val out = ArrayList<Blip>(32)
        var hostile = 0
        for (e in world.entitiesForRendering()) {
            if (e === player) continue
            val dx = e.x - px
            val dz = e.z - pz
            if (dx * dx + dz * dz > r2) continue
            val kind = when (e) {
                is Player -> Kind.PLAYER
                is Monster -> Kind.HOSTILE
                is ItemEntity -> Kind.ITEM
                is LivingEntity -> Kind.PASSIVE
                else -> continue
            }
            if (kind == Kind.HOSTILE) hostile++
            out.add(Blip(dx, dz, kind))
            if (out.size >= 80) break
        }
        cache = out
        hostiles = hostile
    }

    override fun build(p: Painter, s: HudState): Panel? {
        if (s.player == null || Minecraft.getInstance().level == null) return null
        if (s.now - lastScan > 160) {
            lastScan = s.now
            rescan(s)
        }
        val blips = cache

        return p.build(W, HudTheme.SYS) {
            custom(p.lineH) { cx, cy, cw ->
                p.label("RADAR", cx, cy, HudTheme.SYS)
                val n = hostiles
                p.textRight(if (n > 0) "⚠ $n" else "clear", cx + cw, cy, if (n > 0) HudTheme.RED else HudTheme.RP)
            }
            val side = contentWidth
            custom(side) { cx, cy, _ ->
                val r = side / 2
                val ccx = cx + r
                val ccy = cy + r
                val scale = (r - 3) / RANGE

                ring(p, ccx, ccy, r - 3)
                ring(p, ccx, ccy, (r - 3) * 2 / 3)
                ring(p, ccx, ccy, (r - 3) / 3)
                p.fill(ccx - r + 3, ccy, ccx + r - 3, ccy + 1, p.withAlpha(HudTheme.LINE2, 0x80))
                p.fill(ccx, ccy - r + 3, ccx, ccy + r - 3, p.withAlpha(HudTheme.LINE2, 0x80))

                val sweep = (s.now % 2600L) / 2600.0 * 2.0 * Math.PI
                for (i in 0 until (r - 3)) {
                    val sx = (ccx + sin(sweep) * i).toInt()
                    val sy = (ccy - cos(sweep) * i).toInt()
                    p.fill(sx, sy, sx + 1, sy + 1, p.withAlpha(HudTheme.SYS, (0x55 - i * 0x55 / (r - 3)).coerceAtLeast(0x10)))
                }

                // rotate so facing points up: forward = (-sin(yaw), cos(yaw)), right = (-cos(yaw), -sin(yaw))
                val yawRad = Math.toRadians(s.yaw.toDouble())
                val fx = -sin(yawRad)
                val fz = cos(yawRad)
                val rxv = -cos(yawRad)
                val rzv = -sin(yawRad)
                for (b in blips) {
                    val fwd = b.dx * fx + b.dz * fz
                    val rgt = b.dx * rxv + b.dz * rzv
                    val bx = (ccx + rgt * scale).toInt().coerceIn(ccx - r + 2, ccx + r - 2)
                    val by = (ccy - fwd * scale).toInt().coerceIn(ccy - r + 2, ccy + r - 2)
                    val rad = if (b.kind == Kind.HOSTILE) 2 else 1
                    p.dot(bx, by, rad, b.kind.color, glow = b.kind == Kind.HOSTILE)
                }

                p.fill(ccx, ccy - 3, ccx + 1, ccy + 2, HudTheme.FG0)
                p.fill(ccx - 1, ccy - 1, ccx + 2, ccy, HudTheme.FG0)
            }
        }
    }

    private fun ring(p: Painter, ccx: Int, ccy: Int, radius: Int) {
        val n = 48
        for (i in 0 until n) {
            val a = 2.0 * Math.PI * i / n
            val x = (ccx + cos(a) * radius).toInt()
            val y = (ccy + sin(a) * radius).toInt()
            p.fill(x, y, x + 1, y + 1, p.withAlpha(HudTheme.LINE2, 0xAA))
        }
    }
}
