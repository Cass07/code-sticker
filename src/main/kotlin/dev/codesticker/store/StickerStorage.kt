package dev.codesticker.store

import dev.codesticker.Hashing
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * `.idea` 아래 저장 파일의 위치와 안전한 읽기·쓰기.
 *
 * ```
 * .idea/code-sticker/              공유 (Git으로 공유)
 *   stickers.json                  폴더, 이미지
 *   images/<sha256>.<ext>          이미지 파일
 *   placements/<pathHash>.json     소스 파일 하나의 공유 배치
 * .idea/code-sticker-personal/     개인 (.gitignore는 사용자가 설정)
 *   placements/<pathHash>.json     소스 파일 하나의 개인 배치와 공유 배치의 "위치 잃음" 상태
 * ```
 *
 * `pathHash`는 소스 파일 상대 경로의 SHA-256 앞 32자다. 경로만 알면 배치 파일을 바로 찾을 수 있다.
 */
class StickerStorage(ideaDir: Path) {
    val sharedDir: Path = ideaDir.resolve(SHARED_DIR)
    val personalDir: Path = ideaDir.resolve(PERSONAL_DIR)
    val sharedFile: Path = sharedDir.resolve("stickers.json")
    val imagesDir: Path = sharedDir.resolve("images")

    fun placementsDir(scope: StickerScope): Path =
        (if (scope == StickerScope.SHARED) sharedDir else personalDir).resolve(PLACEMENTS_DIR)

    /** 소스 파일 [path]의 배치 파일. */
    fun placementFile(scope: StickerScope, path: String): Path = placementsDir(scope).resolve(fileNameOf(path))

    /** 배치 파일 디렉터리 안의 플러그인 이름 형식(`<pathHash>.json`) 파일. 형식이 다른 파일은 돌려주지 않는다. */
    fun listPlacementFiles(scope: StickerScope): List<Path> {
        val dir = placementsDir(scope)
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.list(dir).use { stream ->
            stream.toList().filter { PLACEMENT_FILE.matches(it.fileName.toString()) && Files.isRegularFile(it) }.sorted()
        }
    }

    /** [file]이 배치 파일 디렉터리 안의 배치 파일이면 그 범위. */
    fun scopeOfPlacementFile(file: Path): StickerScope? {
        if (!PLACEMENT_FILE.matches(file.fileName?.toString() ?: return null)) return null
        return StickerScope.entries.firstOrNull { file.parent == placementsDir(it) }
    }

    fun readText(file: Path): String? = if (Files.isRegularFile(file)) Files.readString(file) else null

    /** 이미지 파일 경로. 파일 이름이 `images/` 밖을 가리키면 거부한다. */
    fun imageFile(record: ImageRecord): Path {
        val file = imagesDir.resolve(record.fileName).normalize()
        if (file.parent != imagesDir.normalize()) throw IOException("Invalid image file name: ${record.fileName}")
        return file
    }

    fun writeImageIfMissing(record: ImageRecord, bytes: ByteArray) {
        val file = imageFile(record)
        if (Files.isRegularFile(file)) return
        writeAtomically(file, bytes)
    }

    /**
     * `images/` 안에서 플러그인 이름 형식(`<sha256>.<ext>`)을 따르는 이미지 파일의 ID와 경로.
     * 형식이 다른 파일은 사용자가 둔 것일 수 있으므로 돌려주지 않는다.
     */
    fun listImageFiles(): Map<Path, String> {
        if (!Files.isDirectory(imagesDir)) return emptyMap()
        return Files.list(imagesDir).use { stream ->
            stream.toList().mapNotNull { file ->
                val match = IMAGE_FILE.matchEntire(file.fileName.toString()) ?: return@mapNotNull null
                if (Files.isRegularFile(file)) file to match.groupValues[1] else null
            }.toMap()
        }
    }

    /** 임시 파일에 쓴 뒤 바꿔치기해, 쓰는 도중에 멈춰도 기존 파일이 깨지지 않게 한다. */
    fun writeAtomically(file: Path, bytes: ByteArray) {
        Files.createDirectories(file.parent)
        val temp = Files.createTempFile(file.parent, file.fileName.toString(), ".tmp")
        try {
            Files.write(temp, bytes)
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /** 파일을 지운다. 없으면 아무 일도 하지 않는다. */
    fun delete(file: Path) {
        Files.deleteIfExists(file)
    }

    companion object {
        private val IMAGE_FILE = Regex("""([0-9a-f]{64})\.(png|jpg|webp)""")
        private val PLACEMENT_FILE = Regex("""[0-9a-f]{32}\.json""")
        const val SHARED_DIR = "code-sticker"
        const val PERSONAL_DIR = "code-sticker-personal"
        const val PLACEMENTS_DIR = "placements"

        /** 소스 파일 상대 경로의 SHA-256 앞 32자(128비트). 누가 계산해도 같은 값이라 번호를 맞출 필요가 없다. */
        fun pathHash(path: String): String = Hashing.sha256Hex(path.toByteArray(Charsets.UTF_8)).substring(0, PATH_HASH_LENGTH)

        private const val PATH_HASH_LENGTH = 32

        fun fileNameOf(path: String) = pathHash(path) + ".json"
    }
}
