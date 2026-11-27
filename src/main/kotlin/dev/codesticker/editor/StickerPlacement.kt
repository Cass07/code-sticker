package dev.codesticker.editor

import com.intellij.openapi.editor.RangeMarker
import dev.codesticker.store.StickerScope

/**
 * 열린 문서에 놓인 스티커 하나 (메모리 상태). 저장 형식은 [dev.codesticker.store.PlacementRecord]다.
 *
 * @property marker 앵커 문자 위치를 추적하는 길이 0의 마커
 * @property dx 문자 폭 배수의 X 상대 좌표
 * @property dy 줄 높이 배수의 Y 상대 좌표
 * @property width 이미지 픽셀 단위 너비
 * @property height 이미지 픽셀 단위 높이
 * @property baseLineHeight 배치 당시 줄 높이
 * @property z 그리는 순서. 클수록 위에 그린다.
 */
class StickerPlacement(
    val id: String,
    val imageId: String,
    var scope: StickerScope,
    var marker: RangeMarker,
    var dx: Double,
    var dy: Double,
    var width: Int,
    var height: Int,
    val baseLineHeight: Int,
    var z: Long = 0,
)
