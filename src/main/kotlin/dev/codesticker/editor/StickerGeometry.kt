package dev.codesticker.editor

import dev.codesticker.StickerLimits
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 에디터 글자 칸의 크기. 상대 좌표(문자 폭·줄 높이 배수)를 픽셀로 바꿀 때 쓴다. */
data class EditorCell(val lineHeight: Int, val charWidth: Int)

/** 좌표와 크기 계산. 에디터에 의존하지 않아 단위 테스트할 수 있다. */
object StickerGeometry {
    /**
     * 스티커가 그려질 에디터 좌표.
     *
     * @param anchorXY 앵커 문자의 에디터 좌표 (`offsetToXY`)
     * @param cell 지금 에디터의 줄 높이와 문자 폭
     * @param dx 문자 폭 배수의 X 상대 좌표
     * @param dy 줄 높이 배수의 Y 상대 좌표
     * @param width 이미지 픽셀 단위 너비
     * @param height 이미지 픽셀 단위 높이
     * @param baseLineHeight 배치 당시의 줄 높이
     */
    fun bounds(
        anchorXY: Point,
        cell: EditorCell,
        dx: Double,
        dy: Double,
        width: Int,
        height: Int,
        baseLineHeight: Int,
    ): Rectangle {
        val scale = cell.lineHeight.toDouble() / max(1, baseLineHeight)
        return Rectangle(
            anchorXY.x + (dx * cell.charWidth).roundToInt(),
            anchorXY.y + (dy * cell.lineHeight).roundToInt(),
            max(1, (width * scale).roundToInt()),
            max(1, (height * scale).roundToInt()),
        )
    }

    /** 처음 배치할 때의 크기. 원본 1:1이되, 범위를 벗어나면 비율을 유지해 범위 안으로 맞춘다. */
    fun initialSize(imageWidth: Int, imageHeight: Int): Pair<Int, Int> =
        fit(imageWidth, imageHeight, 1.0)

    /**
     * 원본 비율을 유지하면서 너비를 [desiredWidth]에 가깝게 맞춘 크기.
     * 긴 변은 [StickerLimits.MAX_SIZE] 이하, 짧은 변은 [StickerLimits.MIN_SIZE] 이상으로 제한한다.
     * 두 조건을 함께 만족할 수 없는 극단적인 비율이면 최댓값을 우선한다.
     */
    fun resize(imageWidth: Int, imageHeight: Int, desiredWidth: Double): Pair<Int, Int> =
        fit(imageWidth, imageHeight, desiredWidth / imageWidth)

    /**
     * 왼쪽 위가 [origin]인 스티커의 오른쪽 아래 핸들을 [corner]까지 끌었을 때의 화면 너비.
     * 가로로 끈 양과 세로로 끈 양을 [aspect](너비/높이)로 환산해 더 큰 쪽을 쓴다.
     */
    fun widthForCorner(origin: Point, corner: Point, aspect: Double): Int {
        val byWidth = (corner.x - origin.x).toDouble()
        val byHeight = (corner.y - origin.y) * aspect
        return max(1, max(byWidth, byHeight).roundToInt())
    }

    private fun fit(imageWidth: Int, imageHeight: Int, factor: Double): Pair<Int, Int> {
        require(imageWidth > 0 && imageHeight > 0)
        val maxFactor = StickerLimits.MAX_SIZE.toDouble() / max(imageWidth, imageHeight)
        val minFactor = StickerLimits.MIN_SIZE.toDouble() / min(imageWidth, imageHeight)
        val clamped = min(maxFactor, max(minFactor, factor))
        return max(1, (imageWidth * clamped).roundToInt()) to max(1, (imageHeight * clamped).roundToInt())
    }
}
