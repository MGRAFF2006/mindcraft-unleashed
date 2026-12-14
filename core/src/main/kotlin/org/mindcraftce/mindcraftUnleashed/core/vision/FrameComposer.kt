package org.mindcraftce.mindcraftUnleashed.core.vision

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream

object FrameComposer {

    fun compose(
        pixels: IntArray,
        width: Int,
        height: Int,
        labels: List<EntityLabel>,
        statusLines: List<String>
    ): BufferedImage {
        // jpeg encoders reject alpha so keep it rgb
        val img = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, width, height, pixels, 0, width)
        val g = img.createGraphics()
        try {
            g.color = Color(255, 255, 255, 170)
            g.drawLine(width / 2 - 5, height / 2, width / 2 + 5, height / 2)
            g.drawLine(width / 2, height / 2 - 5, width / 2, height / 2 + 5)

            drawLabels(g, width, height, labels)
            runCatching {
                if (statusLines.isNotEmpty()) {
                    g.font = Font(Font.MONOSPACED, Font.PLAIN, 11)
                    val sm = g.fontMetrics
                    val boxW = statusLines.maxOf { sm.stringWidth(it) } + 8
                    val boxH = statusLines.size * sm.height + 6
                    g.color = Color(0, 0, 0, 140)
                    g.fillRect(2, height - boxH - 2, boxW, boxH)
                    g.color = Color.WHITE
                    statusLines.forEachIndexed { i, line ->
                        g.drawString(line, 6, height - boxH + 1 + (i + 1) * sm.height - sm.descent)
                    }
                }
            }
        } finally {
            g.dispose()
        }
        return img
    }

    fun withLabels(image: BufferedImage, labels: List<EntityLabel>): BufferedImage {
        val g = image.createGraphics()
        try {
            drawLabels(g, image.width, image.height, labels)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun drawLabels(g: Graphics2D, width: Int, height: Int, labels: List<EntityLabel>) {
        runCatching {
            g.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_OFF
            )
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 10)
            val fm = g.fontMetrics
            for (label in labels) {
                val w = fm.stringWidth(label.text)
                // skip labels wider than the frame so coerceIn doesn't throw and kill the other overlays
                if (w + 2 >= width) continue
                val x = (label.x - w / 2).coerceIn(1, width - w - 1)
                val y = label.y.coerceIn(fm.ascent + 1, height - 2)
                g.color = Color(0, 0, 0, 150)
                g.fillRect(x - 2, y - fm.ascent, w + 4, fm.height)
                g.color = Color(label.color)
                g.drawString(label.text, x, y)
            }
        }
    }

    fun encodeJpeg(image: BufferedImage, quality: Int): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        val param = writer.defaultWriteParam.apply {
            compressionMode = ImageWriteParam.MODE_EXPLICIT
            compressionQuality = quality.coerceIn(1, 100) / 100f
        }
        val out = ByteArrayOutputStream(64 * 1024)
        MemoryCacheImageOutputStream(out).use { stream ->
            writer.output = stream
            writer.write(null, IIOImage(image, null, null), param)
        }
        writer.dispose()
        return out.toByteArray()
    }
}
