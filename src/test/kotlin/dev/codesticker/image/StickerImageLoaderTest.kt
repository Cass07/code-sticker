package dev.codesticker.image

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** 플랫폼 테스트로 실행해 번들 WebP 플러그인이 등록한 ImageIO SPI까지 확인한다. */
class StickerImageLoaderTest : BasePlatformTestCase() {
    private fun encode(format: String, type: Int = BufferedImage.TYPE_INT_ARGB): ByteArray {
        val image = BufferedImage(4, 3, type)
        image.setRGB(0, 0, 0x80ff0000.toInt())
        val output = ByteArrayOutputStream()
        assertTrue("no ImageIO writer for $format", ImageIO.write(image, format, output))
        return output.toByteArray()
    }

    fun testReadsPngWithTransparency() {
        val decoded = StickerImageLoader.decode(encode("png"))
        assertEquals(4, decoded.width)
        assertEquals(0x80ff0000.toInt(), decoded.getRGB(0, 0))
    }

    fun testReadsJpeg() {
        assertEquals(3, StickerImageLoader.decode(encode("jpeg", BufferedImage.TYPE_INT_RGB)).height)
    }

    fun testWebpReaderIsRegisteredByBundledPlugin() {
        assertTrue("WebP reader should be registered", ImageIO.getImageReadersByFormatName("webp").hasNext())
    }

    fun testReadsWebp() {
        val decoded = StickerImageLoader.decode(encode("webp"))
        assertEquals(4, decoded.width)
        assertEquals(3, decoded.height)
    }

    fun testRejectsGarbageAndOtherFormats() {
        assertRejected(byteArrayOf(1, 2, 3))
        assertRejected(encode("bmp", BufferedImage.TYPE_INT_RGB))
    }

    // JUnit3 러너가 테스트 메서드 안의 람다를 테스트로 잘못 잡지 않도록 람다를 쓰지 않는다.
    private fun assertRejected(bytes: ByteArray) {
        try {
            StickerImageLoader.decode(bytes)
            fail("should be rejected")
        } catch (_: StickerImageLoader.UnsupportedImageException) {
        }
    }
}
