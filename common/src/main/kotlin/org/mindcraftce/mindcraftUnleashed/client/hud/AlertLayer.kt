package org.mindcraftce.mindcraftUnleashed.client.hud

object AlertLayer {
    private const val LIFETIME = 5000L
    private const val SLIDE = 200L
    private const val FADE = 800L

    private fun recent(feed: HudFeed, now: Long, includeRoutine: Boolean) =
        feed.alertsSnapshot(includeRoutine).filter { now - it.time in 0..LIFETIME }.takeLast(4)

    fun renderCompact(p: Painter, feed: HudFeed, left: Int, top: Int) {
        var y = top
        for (a in recent(feed, p.now, includeRoutine = false)) {
            val text = p.singleLine("${a.title}  ${a.text}", minOf(240, p.ctx.guiWidth() - left * 2 - 12))
            p.fill(left, y, left + p.width(text) + 12, y + p.lineH + 6, 0xD0141817.toInt())
            p.text(text, left + 6, y + 3, a.color)
            y += p.lineH + 8
        }
    }

    fun render(p: Painter, s: HudState, screenW: Int) {
        var y = 3
        for (a in recent(s.feed, s.now, includeRoutine = true)) {
            val age = s.now - a.time
            val slideT = (age.toFloat() / SLIDE).coerceIn(0f, 1f)
            val fadeT = ((LIFETIME - age).toFloat() / FADE).coerceIn(0f, 1f)
            val alpha = (fadeT * 255).toInt().coerceIn(0, 255)
            val fh = p.tr.lineHeight
            val h = fh + 8
            val title = a.title.uppercase()
            val w = (16 + p.labelWidth(title) + 8 + p.width(a.text).coerceAtMost(180)).coerceIn(120, screenW - 20)
            val x = (screenW - w) / 2
            val yy = y - ((1f - slideT) * (h + 6)).toInt()

            p.gradientV(x, yy, x + w, yy + h, p.withAlpha(HudTheme.INK1, (alpha * 0.92f).toInt()), p.withAlpha(HudTheme.INK0, (alpha * 0.92f).toInt()))
            p.fill(x, yy, x + 2, yy + h, p.withAlpha(a.color, alpha))
            p.fill(x, yy, x + w, yy + 1, p.withAlpha(a.color, (alpha * 0.5f).toInt()))
            p.fill(x, yy + h - 1, x + w, yy + h, p.withAlpha(a.color, (alpha * 0.5f).toInt()))
            val gl = (p.pulse(700) * 0x40).toInt()
            p.fill(x, yy, x + 3, yy + h, p.withAlpha(a.color, (gl * fadeT).toInt()))

            val ty = yy + (h - fh) / 2
            p.label(title, x + 8, ty, p.withAlpha(a.color, alpha), spacing = 1)
            val tx = x + 8 + p.labelWidth(title) + 8
            if (a.text.isNotBlank()) p.text(p.fit(a.text, x + w - tx - 4), tx, ty, p.withAlpha(HudTheme.FG1, alpha), shadow = false)

            y += h + 4
        }
    }
}
