package dev.codesticker

import java.security.MessageDigest
import java.util.HexFormat

/** 내용 해시. 이미지 ID(원본 내용)와 배치 파일 이름(소스 경로)에 쓴다. */
object Hashing {
    /** SHA-256을 소문자 16진수 64자로. */
    fun sha256Hex(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
