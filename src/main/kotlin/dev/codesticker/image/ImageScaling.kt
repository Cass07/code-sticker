package dev.codesticker.image

import java.awt.RenderingHints
import java.awt.image.BufferedImage

/** 이미지 크기 바꾸기. 가져올 때의 축소와 화면용 축소본이 같은 품질(bicubic)로 그리게 한곳에 둔다. */
object ImageScaling {
    /** [source]를 [width]×[height] ARGB 이미지로 다시 그린다. */
    fun scale(source: BufferedImage, width: Int, height: Int): BufferedImage {
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = result.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(source, 0, 0, width, height, null)
        } finally {
            g.dispose()
        }
        return result
    }
}
