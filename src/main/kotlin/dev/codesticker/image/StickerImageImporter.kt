package dev.codesticker.image

import dev.codesticker.Hashing
import dev.codesticker.StickerLimits
import dev.codesticker.store.ImageRecord
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 외부 이미지 파일을 프로젝트에 저장할 형태로 바꾼다. UI 스레드 밖에서 호출한다.
 *
 * - ID는 원본 내용의 SHA-256이다. 같은 파일을 다시 가져오면 같은 ID가 나와 중복 저장되지 않는다.
 * - 원본이 [StickerLimits.SHRINK_THRESHOLD_BYTES] 이상이면 비율을 유지해 최대 크기 안으로 줄이고 PNG로 저장한다.
 */
object StickerImageImporter {
    /** @property image 저장할 이미지를 디코딩한 결과. 다시 읽지 않고 바로 캐시에 넣는다. */
    class Prepared(val record: ImageRecord, val bytes: ByteArray, val image: BufferedImage)

    fun prepare(original: ByteArray, displayName: String): Prepared {
        if (original.isEmpty()) throw IOException("The file is empty.")
        if (original.size > StickerLimits.MAX_FILE_BYTES) throw IOException("The file is too large.")
        val decoded = StickerImageLoader.decodeWithFormat(original)
        val id = Hashing.sha256Hex(original)
        val (image, bytes, extension) = if (original.size >= StickerLimits.SHRINK_THRESHOLD_BYTES) {
            val shrunk = shrinkToFit(decoded.image, StickerLimits.MAX_SIZE)
            Triple(shrunk, encodePng(shrunk), "png")
        } else {
            Triple(decoded.image, original, decoded.extension)
        }
        val record = ImageRecord(
            id = id,
            name = displayName,
            fileName = "$id.$extension",
            width = image.width,
            height = image.height,
            folderId = null,
        )
        return Prepared(record, bytes, image)
    }

    /** 긴 변이 [maxSize]를 넘으면 비율을 유지해 줄인다. 작은 이미지는 그대로 둔다. */
    fun shrinkToFit(image: BufferedImage, maxSize: Int): BufferedImage {
        val factor = min(1.0, maxSize.toDouble() / max(image.width, image.height))
        if (factor >= 1.0 && image.type == BufferedImage.TYPE_INT_ARGB) return image
        val width = max(1, (image.width * factor).roundToInt())
        val height = max(1, (image.height * factor).roundToInt())
        return ImageScaling.scale(image, width, height)
    }

    private fun encodePng(image: BufferedImage): ByteArray {
        val output = ByteArrayOutputStream()
        if (!ImageIO.write(image, "png", output)) throw IOException("Could not encode PNG.")
        return output.toByteArray()
    }
}
