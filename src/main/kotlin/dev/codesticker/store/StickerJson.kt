package dev.codesticker.store

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.codesticker.anchor.LineAnchor
import java.io.IOException
import kotlin.math.roundToLong

/**
 * 저장 파일의 JSON 변환.
 *
 * - 목록은 ID 순으로 정렬하고, 키는 항상 같은 순서로 쓴다. 들여쓰기는 2칸이고 파일 끝에 줄바꿈을 둔다.
 *   배치도 줄 번호가 아니라 ID 순이다. 줄 번호는 편집할 때마다 바뀌어 diff와 충돌을 늘리기 때문이다.
 * - 배치는 소스 파일별 배치 파일([PlacementFile])에 두고, `stickers.json`에는 폴더와 이미지만 둔다.
 * - 데이터 버전은 [VERSION] 하나만 읽는다. 1은 배포 전에 쓰던 형식(모든 배치를 한 파일에)이라 읽지 않는다.
 *   읽지 않는 버전의 파일은 덮어쓰지 않으므로, 배포 전 데이터가 조용히 지워지지는 않는다.
 * - 읽을 때 항목 하나가 잘못되었으면 그 항목만 건너뛰고 [ParseResult.skipped]에 센다.
 *   파일 구조나 버전이 잘못되었으면 [StickerDataException]을 던진다. 이때 파일을 덮어쓰지 않아야 한다.
 */
object StickerJson {
    const val VERSION = 2

    class StickerDataException(message: String) : IOException(message)

    data class ParseResult<T>(val data: T, val skipped: Int)

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /** JSON 키. 쓰기와 읽기가 같은 상수를 써서, 한쪽만 고쳐 데이터가 조용히 빠지는 일을 막는다. */
    private object Key {
        const val VERSION = "version"
        const val FOLDERS = "folders"
        const val IMAGES = "images"
        const val PLACEMENTS = "placements"
        const val PATH = "path"
        const val LOST_SHARED = "lostShared"
        const val ID = "id"
        const val NAME = "name"
        const val PARENT_ID = "parentId"
        const val FILE = "file"
        const val WIDTH = "width"
        const val HEIGHT = "height"
        const val FOLDER_ID = "folderId"
        const val IMAGE_ID = "imageId"
        const val ANCHOR = "anchor"
        const val LINE = "line"
        const val COLUMN = "column"
        const val LINE_HASH = "lineHash"
        const val BEFORE_HASH = "beforeHash"
        const val AFTER_HASH = "afterHash"
        const val DX = "dx"
        const val DY = "dy"
        const val BASE_LINE_HEIGHT = "baseLineHeight"
        const val Z = "z"
        const val LOST = "lost"
    }

    private val ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val IMAGE_ID = Regex("[0-9a-f]{64}")
    private val IMAGE_FILE = Regex("([0-9a-f]{64})\\.(png|jpg|webp)")

    // ---- 쓰기 ----

    fun writeShared(data: SharedData): String {
        val root = JsonObject()
        root.addProperty(Key.VERSION, VERSION)
        root.add(Key.FOLDERS, JsonArray().apply {
            data.folders.sortedBy { it.id }.forEach { folder ->
                add(JsonObject().apply {
                    addProperty(Key.ID, folder.id)
                    addProperty(Key.NAME, folder.name)
                    folder.parentId?.let { addProperty(Key.PARENT_ID, it) }
                })
            }
        })
        root.add(Key.IMAGES, JsonArray().apply {
            data.images.sortedBy { it.id }.forEach { image ->
                add(JsonObject().apply {
                    addProperty(Key.ID, image.id)
                    addProperty(Key.NAME, image.name)
                    addProperty(Key.FILE, image.fileName)
                    addProperty(Key.WIDTH, image.width)
                    addProperty(Key.HEIGHT, image.height)
                    image.folderId?.let { addProperty(Key.FOLDER_ID, it) }
                })
            }
        })
        // 배치는 소스 파일별 배치 파일에 둔다 (writePlacementFile).
        return gson.toJson(root) + "\n"
    }

    /**
     * 소스 파일 하나의 배치 파일. 공유 파일이면 [lostShared]를 비우고, 공유 배치의 "위치 잃음"은 쓰지 않는다
     * ([keepLost] = false).
     */
    fun writePlacementFile(data: PlacementFile, keepLost: Boolean): String {
        val root = JsonObject()
        root.addProperty(Key.VERSION, VERSION)
        root.addProperty(Key.PATH, data.path)
        root.add(Key.PLACEMENTS, placementsJson(data.placements.map { if (keepLost) it else it.copy(lost = false) }))
        if (data.lostShared.isNotEmpty()) {
            root.add(Key.LOST_SHARED, JsonArray().apply { data.lostShared.sorted().forEach(::add) })
        }
        return gson.toJson(root) + "\n"
    }

    private fun placementsJson(placements: List<PlacementRecord>) = JsonArray().apply {
        placements.sortedBy { it.id }.forEach { p ->
            add(JsonObject().apply {
                addProperty(Key.ID, p.id)
                addProperty(Key.IMAGE_ID, p.imageId)
                add(Key.ANCHOR, JsonObject().apply {
                    addProperty(Key.LINE, p.anchor.line)
                    addProperty(Key.COLUMN, p.anchor.column)
                    addProperty(Key.LINE_HASH, p.anchor.lineHash)
                    p.anchor.beforeHash?.let { addProperty(Key.BEFORE_HASH, it) }
                    p.anchor.afterHash?.let { addProperty(Key.AFTER_HASH, it) }
                })
                addProperty(Key.DX, round3(p.dx))
                addProperty(Key.DY, round3(p.dy))
                addProperty(Key.WIDTH, p.width)
                addProperty(Key.HEIGHT, p.height)
                addProperty(Key.BASE_LINE_HEIGHT, p.baseLineHeight)
                addProperty(Key.Z, p.z)
                if (p.lost) addProperty(Key.LOST, true)
            })
        }
    }

    /** 미세한 좌표 차이로 diff가 생기지 않도록 소수 셋째 자리까지만 저장한다. */
    private fun round3(value: Double) = (value * 1000).roundToLong() / 1000.0

    // ---- 읽기 ----

    fun readShared(text: String): ParseResult<SharedData> {
        val root = parseRoot(text)
        var skipped = 0
        val folders = array(root, Key.FOLDERS).mapNotNull { element ->
            runCatching {
                val o = element.asJsonObject
                FolderRecord(id(o, Key.ID), string(o, Key.NAME), optionalId(o, Key.PARENT_ID))
            }.getOrNull().also { if (it == null) skipped++ }
        }
        val images = array(root, Key.IMAGES).mapNotNull { element ->
            runCatching {
                val o = element.asJsonObject
                val id = string(o, Key.ID).also { require(IMAGE_ID.matches(it)) }
                val file = string(o, Key.FILE)
                val match = requireNotNull(IMAGE_FILE.matchEntire(file))
                require(match.groupValues[1] == id)
                ImageRecord(id, string(o, Key.NAME), file, positive(o, Key.WIDTH), positive(o, Key.HEIGHT), optionalId(o, Key.FOLDER_ID))
            }.getOrNull().also { if (it == null) skipped++ }
        }
        return ParseResult(SharedData(folders, images), skipped)
    }

    /** 소스 파일 하나의 배치 파일. 배치의 경로는 파일의 `path`를 쓴다. */
    fun readPlacementFile(text: String): ParseResult<PlacementFile> {
        val root = parseRoot(text)
        val path = root.get(Key.PATH)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(::isSafeRelativePath)
            ?: throw StickerDataException("Missing or invalid path.")
        val result = readPlacements(root, path)
        return ParseResult(PlacementFile(path, result.data, lostShared(root)), result.skipped)
    }

    private fun lostShared(root: JsonObject) = array(root, Key.LOST_SHARED).mapNotNull { element ->
        element.takeIf { it.isJsonPrimitive }?.asString?.takeIf(ID::matches)
    }.toSet()

    /** @param filePath 배치 파일에 적힌 소스 경로. 배치마다 경로를 적지 않고 이 값을 쓴다. */
    private fun readPlacements(root: JsonObject, filePath: String): ParseResult<List<PlacementRecord>> {
        var skipped = 0
        val placements = array(root, Key.PLACEMENTS).mapNotNull { element ->
            runCatching {
                val o = element.asJsonObject
                val a = o.getAsJsonObject(Key.ANCHOR)
                PlacementRecord(
                    id = id(o, Key.ID),
                    imageId = string(o, Key.IMAGE_ID).also { require(IMAGE_ID.matches(it)) },
                    path = filePath,
                    anchor = LineAnchor(
                        line = nonNegative(a, Key.LINE),
                        column = nonNegative(a, Key.COLUMN),
                        lineHash = string(a, Key.LINE_HASH),
                        beforeHash = optionalString(a, Key.BEFORE_HASH),
                        afterHash = optionalString(a, Key.AFTER_HASH),
                    ),
                    dx = double(o, Key.DX),
                    dy = double(o, Key.DY),
                    width = positive(o, Key.WIDTH),
                    height = positive(o, Key.HEIGHT),
                    baseLineHeight = positive(o, Key.BASE_LINE_HEIGHT),
                    z = o.get(Key.Z).asLong,
                    lost = o.get(Key.LOST)?.asBoolean ?: false,
                )
            }.getOrNull().also { if (it == null) skipped++ }
        }
        return ParseResult(placements, skipped)
    }

    /** 프로젝트 밖이나 다른 드라이브를 가리키지 않는 상대 경로인지. */
    fun isSafeRelativePath(path: String): Boolean {
        if (path.isEmpty() || path.startsWith("/") || '\\' in path || ':' in path) return false
        return path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }

    private fun parseRoot(text: String): JsonObject {
        val root = try {
            JsonParser.parseString(text)
        } catch (e: RuntimeException) {
            throw StickerDataException("Invalid JSON: ${e.message}")
        }
        if (!root.isJsonObject) throw StickerDataException("The root must be a JSON object.")
        val obj = root.asJsonObject
        val version = obj.get(Key.VERSION)?.takeIf { it.isJsonPrimitive }?.asInt
            ?: throw StickerDataException("Missing version.")
        if (version != VERSION) throw StickerDataException("Unsupported data version $version (supported: $VERSION).")
        return obj
    }

    private fun array(root: JsonObject, key: String): List<JsonElement> {
        val element = root.get(key) ?: return emptyList()
        if (!element.isJsonArray) throw StickerDataException("'$key' must be an array.")
        return element.asJsonArray.toList()
    }

    private fun string(o: JsonObject, key: String): String =
        requireNotNull(o.get(key)?.takeIf { it.isJsonPrimitive }?.asString) { "missing $key" }

    private fun optionalString(o: JsonObject, key: String): String? =
        o.get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private fun id(o: JsonObject, key: String) = string(o, key).also { require(ID.matches(it)) }

    private fun optionalId(o: JsonObject, key: String) = optionalString(o, key)?.also { require(ID.matches(it)) }

    private fun double(o: JsonObject, key: String) = o.get(key).asDouble.also { require(it.isFinite()) }

    private fun positive(o: JsonObject, key: String) = o.get(key).asInt.also { require(it > 0) }

    private fun nonNegative(o: JsonObject, key: String) = o.get(key).asInt.also { require(it >= 0) }
}
