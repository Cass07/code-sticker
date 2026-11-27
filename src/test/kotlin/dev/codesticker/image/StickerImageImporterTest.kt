package dev.codesticker.image

import dev.codesticker.StickerLimits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.imageio.ImageIO

class StickerImageImporterTest {
    private fun png(width: Int, height: Int, noise: Boolean = false): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        if (noise) {
            val random = Random(1)
            for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, random.nextInt())
        }
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @Test
    fun `small files are kept as is`() {
        val bytes = png(500, 400)
        val prepared = StickerImageImporter.prepare(bytes, "big-but-light.png")
        assertArrayEquals(bytes, prepared.bytes)
        assertEquals(500, prepared.record.width)
        assertEquals("${prepared.record.id}.png", prepared.record.fileName)
        assertEquals("big-but-light.png", prepared.record.name)
    }

    @Test
    fun `same content gives the same id`() {
        val bytes = png(10, 10)
        assertEquals(StickerImageImporter.prepare(bytes, "a.png").record.id, StickerImageImporter.prepare(bytes, "b.png").record.id)
        assertEquals(64, StickerImageImporter.prepare(bytes, "a.png").record.id.length)
    }

    @Test
    fun `files of 2 MiB or more are shrunk to fit and stored as PNG`() {
        val bytes = png(1200, 800, noise = true)
        assertTrue("test image should be at least 2 MiB", bytes.size >= StickerLimits.SHRINK_THRESHOLD_BYTES)
        val prepared = StickerImageImporter.prepare(bytes, "photo.png")
        assertEquals(StickerLimits.MAX_SIZE, prepared.record.width)
        assertEquals(200, prepared.record.height)
        val decoded = ImageIO.read(prepared.bytes.inputStream())
        assertEquals(StickerLimits.MAX_SIZE, decoded.width)
        assertTrue(prepared.record.fileName.endsWith(".png"))
    }

    @Test
    fun `jpeg keeps jpg extension`() {
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB)
        val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
        assertTrue(StickerImageImporter.prepare(bytes, "a.jpg").record.fileName.endsWith(".jpg"))
    }
}
