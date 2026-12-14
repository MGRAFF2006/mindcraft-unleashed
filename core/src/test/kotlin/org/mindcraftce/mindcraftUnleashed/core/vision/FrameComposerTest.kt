package org.mindcraftce.mindcraftUnleashed.core.vision

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class FrameComposerTest {

    private val w = 64
    private val h = 48

    private fun gradient() = IntArray(w * h) { i ->
        val x = i % w
        ((x * 255 / (w - 1)) shl 16) or 0x2040
    }

    @Test
    fun testComposeAndEncodeJpegRoundTripRGBContent() {
        val img = FrameComposer.compose(
            gradient(), w, h,
            labels = listOf(EntityLabel("Zombie", w / 2, h / 2, 0xE53935)),
            statusLines = listOf("XYZ 0 70 0")
        )
        assertEquals(BufferedImage.TYPE_INT_RGB, img.type)

        val bytes = FrameComposer.encodeJpeg(img, 85)
        assertTrue(bytes.isNotEmpty())
        val decoded = ImageIO.read(ByteArrayInputStream(bytes))
        assertEquals(w, decoded.width)
        assertEquals(h, decoded.height)
        assertFalse(decoded.colorModel.hasAlpha())

        // top row avoids crosshair, label and status overlays
        val leftRed = (0 until 6).map { x -> (decoded.getRGB(x, 1) shr 16) and 0xFF }.average()
        val rightRed = (w - 6 until w).map { x -> (decoded.getRGB(x, 1) shr 16) and 0xFF }.average()
        assertTrue(rightRed > leftRed + 100, "gradient lost in encoding: left=$leftRed right=$rightRed")
    }

    @Test
    fun testHigherJpegQualityProducesLarger() {
        val img = FrameComposer.compose(gradient(), w, h, emptyList(), emptyList())
        val lo = FrameComposer.encodeJpeg(img, 10)
        val hi = FrameComposer.encodeJpeg(img, 90)
        assertTrue(hi.size >= lo.size, "q90=${hi.size} bytes < q10=${lo.size} bytes")
    }
}
