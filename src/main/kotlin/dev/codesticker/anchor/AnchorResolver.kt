package dev.codesticker.anchor

import kotlin.math.abs

/**
 * 앵커를 만들고, 바뀐 텍스트에서 앵커 줄을 다시 찾는다.
 *
 * 줄 내용 해시가 같은 줄을 후보로 삼고, 앞뒤 줄이 일치하는 개수가 많은 후보를 고른다.
 * 점수가 같으면 원래 줄 번호에 가까운 후보를 고른다. 빈 줄처럼 흔한 줄은 앞뒤 줄이
 * 하나도 일치하지 않으면 찾지 못한 것으로 본다.
 */
object AnchorResolver {
    fun hashOf(lineText: CharSequence): String {
        val trimmed = lineText.trim().toString()
        // String.hashCode는 Java 명세로 고정되어 있어 IDE와 JVM이 달라도 같다.
        return "${trimmed.length}:${Integer.toHexString(trimmed.hashCode())}"
    }

    fun create(lines: List<CharSequence>, line: Int, column: Int): LineAnchor =
        create(lines.size, line, column) { lines[it] }

    /** 전체 줄 목록을 만들지 않고, 필요한 세 줄만 [lineText]로 읽는다. */
    fun create(lineCount: Int, line: Int, column: Int, lineText: (Int) -> CharSequence): LineAnchor {
        require(line in 0 until lineCount) { "line $line is out of range" }
        return LineAnchor(
            line = line,
            column = column,
            lineHash = hashOf(lineText(line)),
            beforeHash = if (line > 0) hashOf(lineText(line - 1)) else null,
            afterHash = if (line + 1 < lineCount) hashOf(lineText(line + 1)) else null,
        )
    }

    /** 앵커 줄의 새 줄 번호를 돌려준다. 찾지 못하면 null ("위치 잃음"). */
    fun resolve(lines: List<CharSequence>, anchor: LineAnchor): Int? {
        val hashes = lines.map(::hashOf)
        var best: Int? = null
        var bestScore = -1
        for (index in hashes.indices) {
            if (hashes[index] != anchor.lineHash) continue
            val score = contextScore(hashes, index, anchor)
            if (isBetter(index, score, best, bestScore, anchor.line)) {
                best = index
                bestScore = score
            }
        }
        // 빈 줄처럼 흔한 줄은 앞뒤 줄이 하나도 맞지 않으면 찾지 못한 것으로 본다.
        if (best == null || (anchor.lineHash == hashOf("") && bestScore == 0)) return null
        return best
    }

    /** 후보 줄의 앞뒤 줄 중 앵커와 일치하는 수 (0~2). */
    private fun contextScore(hashes: List<String>, index: Int, anchor: LineAnchor): Int {
        var score = 0
        if (anchor.beforeHash != null && hashes.getOrNull(index - 1) == anchor.beforeHash) score++
        if (anchor.afterHash != null && hashes.getOrNull(index + 1) == anchor.afterHash) score++
        return score
    }

    /** 점수가 더 높거나, 점수가 같고 원래 줄 번호에 더 가까우면 더 나은 후보다. */
    private fun isBetter(index: Int, score: Int, best: Int?, bestScore: Int, originalLine: Int): Boolean =
        if (score != bestScore) {
            score > bestScore
        } else {
            best != null && abs(index - originalLine) < abs(best - originalLine)
        }
}
