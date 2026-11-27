package dev.codesticker.anchor

/**
 * 외부 변경 후에도 위치를 다시 찾을 수 있도록 저장하는 앵커.
 *
 * @property line 저장 당시의 0부터 시작하는 줄 번호
 * @property column 줄 안의 문자 위치. 스티커 X의 기준이다.
 * @property lineHash 앞뒤 공백을 뺀 줄 내용의 해시
 * @property beforeHash 바로 앞 줄 내용의 해시. 첫 줄이면 null.
 * @property afterHash 바로 다음 줄 내용의 해시. 마지막 줄이면 null.
 */
data class LineAnchor(
    val line: Int,
    val column: Int,
    val lineHash: String,
    val beforeHash: String?,
    val afterHash: String?,
)
