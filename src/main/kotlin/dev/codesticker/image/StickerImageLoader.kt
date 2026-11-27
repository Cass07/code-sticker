package dev.codesticker.image

import dev.codesticker.StickerLimits
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO
import javax.imageio.ImageReadParam
import javax.imageio.ImageReader
import javax.imageio.stream.ImageInputStream

/** 스티커 이미지 디코딩. PNG, JPEG, 정적 WebP를 지원한다. */
object StickerImageLoader {
    private val SUPPORTED_FORMATS = setOf("png", "jpeg", "jpg", "webp")

    class UnsupportedImageException(message: String) : IOException(message)

    /** 디코딩한 이미지와 저장용 확장자 (`png`, `jpg`, `webp`). */
    data class Decoded(val image: BufferedImage, val extension: String)

    fun decode(bytes: ByteArray): BufferedImage = decodeWithFormat(bytes).image

    /**
     * 화면용으로 디코딩한다. 긴 변이 [maxSide]를 넘으면 줄인다.
     * 아주 큰 이미지는 디코딩 단계에서 픽셀을 건너뛰며 읽어(subsampling) 메모리 사용의 정점을 낮추고,
     * 목표의 2배 정도에서 고품질로 다시 줄인다.
     */
    fun decodeForDisplay(bytes: ByteArray, maxSide: Int): BufferedImage {
        val decoded = decodeWithFormat(bytes, subsampleTarget = maxSide * 2).image
        return if (maxOf(decoded.width, decoded.height) > maxSide) StickerImageImporter.shrinkToFit(decoded, maxSide) else decoded
    }

    fun decodeWithFormat(bytes: ByteArray): Decoded = decodeWithFormat(bytes, subsampleTarget = null)

    private fun decodeWithFormat(bytes: ByteArray, subsampleTarget: Int?): Decoded {
        val input = ImageIO.createImageInputStream(ByteArrayInputStream(bytes))
            ?: throw UnsupportedImageException("Could not read the image.")
        input.use {
            val reader = firstReader(input)
            try {
                val format = checkFormat(reader)
                reader.input = input
                checkSingleFrame(reader)
                val width = reader.getWidth(0)
                val height = reader.getHeight(0)
                checkPixels(width, height)
                val image = reader.read(0, readParam(reader, width, height, subsampleTarget))
                    ?: throw UnsupportedImageException("Could not decode the image.")
                return Decoded(image, extensionOf(format))
            } finally {
                reader.dispose()
            }
        }
    }

    private fun firstReader(input: ImageInputStream): ImageReader {
        val readers = ImageIO.getImageReaders(input)
        if (!readers.hasNext()) throw UnsupportedImageException("Unsupported image format.")
        return readers.next()
    }

    /** @return 소문자 형식 이름 */
    private fun checkFormat(reader: ImageReader): String {
        val format = reader.formatName.lowercase()
        if (format !in SUPPORTED_FORMATS) throw UnsupportedImageException("Unsupported image format: $format")
        return format
    }

    /** 애니메이션(여러 프레임)은 지원하지 않는다. 프레임 수를 알 수 없으면 한 장으로 본다. */
    private fun checkSingleFrame(reader: ImageReader) {
        val frames = runCatching { reader.getNumImages(true) }.getOrDefault(1)
        if (frames > 1) throw UnsupportedImageException("Animated images are not supported.")
    }

    /** 디코딩 전에 픽셀 수를 확인해, 아주 큰 이미지로 메모리를 다 쓰지 않게 한다. */
    private fun checkPixels(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || width.toLong() * height > StickerLimits.MAX_PIXELS) {
            throw UnsupportedImageException("Image must not exceed ${StickerLimits.MAX_PIXELS} pixels.")
        }
    }

    /** [subsampleTarget]이 있으면 긴 변이 그 정도가 되도록 픽셀을 건너뛰며 읽는다. */
    private fun readParam(reader: ImageReader, width: Int, height: Int, subsampleTarget: Int?): ImageReadParam {
        val param = reader.defaultReadParam
        val step = if (subsampleTarget == null) 1 else maxOf(width, height) / subsampleTarget
        if (step > 1) param.setSourceSubsampling(step, step, 0, 0)
        return param
    }

    /** 저장용 확장자. JPEG는 `jpg`로 통일한다. */
    private fun extensionOf(format: String) = if (format == "jpeg") "jpg" else format
}
