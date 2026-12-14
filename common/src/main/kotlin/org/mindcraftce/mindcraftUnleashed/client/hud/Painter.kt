package org.mindcraftce.mindcraftUnleashed.client.hud

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import kotlin.math.sin

// hud drawing in absolute scaled gui coords so scissor regions match
class Painter(val ctx: GuiGraphicsExtractor, val tr: Font, val now: Long) {

    val lineH: Int get() = tr.lineHeight + 2

    fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    fun lerp(a: Int, b: Int, t: Float): Int {
        val tt = t.coerceIn(0f, 1f)
        fun mix(sh: Int) = (((a ushr sh) and 0xFF) + ((((b ushr sh) and 0xFF) - ((a ushr sh) and 0xFF)) * tt)).toInt() and 0xFF
        return (mix(24) shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    fun pulse(periodMs: Long, phase: Float = 0f): Float =
        (sin((now % periodMs) / periodMs.toFloat() * 2f * Math.PI.toFloat() + phase) * 0.5f + 0.5f)

    fun blink(periodMs: Long): Boolean = (now % periodMs) < periodMs / 2

    fun spinner(): String = SPN[((now / 90) % 4).toInt()]

    fun fill(x1: Int, y1: Int, x2: Int, y2: Int, color: Int) = ctx.fill(x1, y1, x2, y2, color)

    fun gradientV(x1: Int, y1: Int, x2: Int, y2: Int, top: Int, bot: Int) =
        ctx.fillGradient(x1, y1, x2, y2, top, bot)

    fun hGradient(x1: Int, x2: Int, y: Int, cLeft: Int, cRight: Int, h: Int = 1, segments: Int = 16) {
        if (x2 <= x1) return
        val n = segments.coerceAtLeast(1)
        val w = (x2 - x1).toFloat()
        for (i in 0 until n) {
            val sx = x1 + (w * i / n).toInt()
            val ex = x1 + (w * (i + 1) / n).toInt()
            if (ex <= sx) continue
            ctx.fill(sx, y, ex, y + h, lerp(cLeft, cRight, if (n == 1) 0f else i / (n - 1f)))
        }
    }

    fun roundRect(x1: Int, y1: Int, x2: Int, y2: Int, color: Int) {
        if (x2 <= x1 || y2 <= y1) return
        ctx.fill(x1 + 1, y1, x2 - 1, y2, color)
        ctx.fill(x1, y1 + 1, x2, y2 - 1, color)
    }

    fun panel(x: Int, y: Int, w: Int, h: Int, accent: Int) {
        val x2 = x + w
        val y2 = y + h
        ctx.fillGradient(x, y, x2, y2, HudTheme.PANEL_TOP, HudTheme.PANEL_BOT)
        ctx.fill(x + 1, y + 1, x2 - 1, y + 2, withAlpha(HudTheme.FG0, 0x08))
        val sy = (y + 2 + ((now % 3600L) / 3600.0 * (h - 4)).toInt())
        ctx.fill(x + 1, sy, x2 - 1, sy + 1, withAlpha(accent, 0x10))
        val fr = HudTheme.LINE2
        ctx.fill(x, y, x2, y + 1, fr)
        ctx.fill(x, y2 - 1, x2, y2, fr)
        ctx.fill(x, y, x + 1, y2, fr)
        ctx.fill(x2 - 1, y, x2, y2, fr)
        val br = withAlpha(accent, (0xA0 + pulse(2600) * 0x40).toInt().coerceAtMost(0xFF))
        val L = 7
        ctx.fill(x, y, x + L, y + 1, br)
        ctx.fill(x, y, x + 1, y + L, br)
        ctx.fill(x2 - L, y, x2, y + 1, br)
        ctx.fill(x2 - 1, y, x2, y + L, br)
        ctx.fill(x, y2 - 1, x + L, y2, br)
        ctx.fill(x, y2 - L, x + 1, y2, br)
        ctx.fill(x2 - L, y2 - 1, x2, y2, br)
        ctx.fill(x2 - 1, y2 - L, x2, y2, br)
    }

    fun text(s: String, x: Int, y: Int, color: Int, shadow: Boolean = true) {
        if (shadow) ctx.text(tr, s, x, y, color) else ctx.text(tr, s, x, y, color, false)
    }

    fun ordered(od: FormattedCharSequence, x: Int, y: Int, color: Int) = ctx.text(tr, od, x, y, color)

    fun textRight(s: String, xRight: Int, y: Int, color: Int) =
        ctx.text(tr, s, xRight - tr.width(s), y, color)

    fun width(s: String): Int = tr.width(s)

    fun fit(s: String, maxW: Int): String {
        if (tr.width(s) <= maxW) return s
        var str = s
        while (str.isNotEmpty() && tr.width("$str…") > maxW) str = str.dropLast(1)
        return "$str…"
    }

    fun wrapLines(s: String, maxW: Int): List<FormattedCharSequence> = tr.split(Component.literal(s), maxW)

    fun label(s: String, x: Int, y: Int, color: Int, spacing: Int = 1): Int {
        var cx = x
        for (ch in s.uppercase()) {
            val cs = ch.toString()
            ctx.text(tr, cs, cx, y, color)
            cx += tr.width(cs) + spacing
        }
        return cx - x
    }

    fun labelWidth(s: String, spacing: Int = 1): Int {
        var w = 0
        for (ch in s.uppercase()) w += tr.width(ch.toString()) + spacing
        return (w - spacing).coerceAtLeast(0)
    }

    fun dot(cx: Int, cy: Int, r: Int, color: Int, glow: Boolean = true) {
        if (glow) ctx.fill(cx - r - 1, cy - r - 1, cx + r + 1, cy + r + 1, withAlpha(color, 0x33))
        ctx.fill(cx - r, cy - r, cx + r, cy + r, color)
    }

    fun bar(x: Int, y: Int, w: Int, h: Int, frac: Float, fg: Int, bg: Int = HudTheme.LINE) {
        val f = frac.coerceIn(0f, 1f)
        ctx.fill(x, y, x + w, y + h, withAlpha(bg, 0xBB))
        val fw = (w * f).toInt()
        if (fw > 0) ctx.fillGradient(x, y, x + fw, y + h, withAlpha(fg, 0xFF), withAlpha(fg, 0xAA))
        if (fw in 1 until w) ctx.fill(x + fw - 1, y, x + fw, y + h, withAlpha(HudTheme.FG0, 0x66))
    }

    fun build(width: Int, accent: Int, chrome: Boolean = true, body: Panel.() -> Unit): Panel {
        val panel = Panel(this, width, accent, chrome)
        panel.body()
        return panel
    }

    companion object {
        private val SPN = arrayOf("|", "/", "-", "\\")
    }
}

class Panel(
    val p: Painter,
    val width: Int,
    private val accent: Int,
    private val chrome: Boolean,
) {
    class Row(val height: Int, val draw: (cx: Int, cy: Int, cw: Int) -> Unit)

    val rows = ArrayList<Row>()
    var contentHeight = 0
        private set
    val isEmpty: Boolean get() = rows.isEmpty()

    private val lineH = p.lineH

    val outerHeight: Int get() = if (chrome) contentHeight + PAD_TOP + PAD_BOTTOM else contentHeight
    val contentWidth: Int get() = if (chrome) width - PAD_X * 2 else width

    fun add(height: Int, draw: (Int, Int, Int) -> Unit) {
        rows.add(Row(height, draw))
        contentHeight += height
    }

    fun render(x: Int, y: Int) {
        if (chrome) p.panel(x, y, width, outerHeight, accent)
        val cx = x + (if (chrome) PAD_X else 0)
        val cw = contentWidth
        var cy = y + (if (chrome) PAD_TOP else 0)
        for (r in rows) {
            r.draw(cx, cy, cw)
            cy += r.height
        }
    }

    fun gap(h: Int) = add(h) { _, _, _ -> }

    fun text(s: String, color: Int, indent: Int = 0, shadow: Boolean = true) =
        add(lineH) { cx, cy, _ -> p.text(s, cx + indent, cy, color, shadow) }

    fun kv(key: String, value: String, valColor: Int, maxLines: Int = 1, keyColor: Int = HudTheme.FG2) {
        if (value.isBlank()) return
        val kw = p.width(key) + 5
        val lines = p.wrapLines(value, (contentWidth - kw).coerceAtLeast(8)).take(maxLines)
        if (lines.isEmpty()) return
        add(lineH) { cx, cy, _ ->
            p.text(key, cx, cy, keyColor)
            p.ordered(lines[0], cx + kw, cy, valColor)
        }
        for (i in 1 until lines.size) {
            val od = lines[i]
            add(lineH) { cx, cy, _ -> p.ordered(od, cx + kw, cy, valColor) }
        }
    }

    fun wrap(s: String, color: Int, maxLines: Int, indent: Int = 0) {
        val lines = p.wrapLines(s, (contentWidth - indent).coerceAtLeast(8)).take(maxLines)
        for (od in lines) add(lineH) { cx, cy, _ -> p.ordered(od, cx + indent, cy, color) }
    }

    fun section(title: String, accent: Int, leadGap: Int = 5) {
        if (rows.isNotEmpty()) gap(leadGap)
        add(lineH) { cx, cy, cw ->
            val lw = p.label(title, cx, cy, accent)
            p.hGradient(cx + lw + 5, cx + cw, cy + p.tr.lineHeight / 2, p.withAlpha(accent, 0x99), p.withAlpha(accent, 0x00))
        }
    }

    fun custom(height: Int, draw: (cx: Int, cy: Int, cw: Int) -> Unit) = add(height, draw)

    companion object {
        const val PAD_X = 7
        const val PAD_TOP = 7
        const val PAD_BOTTOM = 7
    }
}
