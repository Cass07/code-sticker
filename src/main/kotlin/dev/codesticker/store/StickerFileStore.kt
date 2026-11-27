package dev.codesticker.store

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Path

/** 읽을 때 생긴 문제. 파일마다 알리지 않고 한 번에 알린다. */
internal class LoadReport {
    var skipped = 0
    val unreadable = ArrayList<String>()
    val mismatched = ArrayList<String>()
}

/** 쓸 파일 하나. @property text null이면 파일을 지운다. */
internal class PendingWrite(val file: Path, val text: String?)

/**
 * 저장 파일의 읽기·쓰기와 그 상태. 메모리 모델(폴더, 이미지, 배치)은 모른다.
 *
 * - 마지막으로 읽거나 쓴 내용을 파일마다 기억해, 밖에서 바뀐 파일과 우리가 쓴 파일을 구분한다.
 * - 읽지 못한 파일과, 안에 적힌 경로가 이름과 맞지 않는 배치 파일은 사용자가 고칠 때까지 덮어쓰지 않는다.
 * - 배치 파일마다 담고 있던 소스 경로를 기억해, 다시 읽을 때 이전 기록을 지울 수 있게 한다.
 *
 * 상태를 바꾸는 메서드는 EDT에서 부른다. [prefetch]와 [write]는 상태를 건드리지 않는다. [prefetch]는 스스로 IO 스레드로 옮기고,
 * [write]는 IO 스레드에서 부른다.
 */
internal class StickerFileStore(val storage: StickerStorage) {
    private val texts = HashMap<Path, String>()
    private val loadedPaths = HashMap<Path, String>()
    private val unwritable = HashSet<Path>()

    /** `stickers.json`을 읽기에 실패했으면 false. 그동안 덮어쓰지 않는다. */
    var sharedWritable = true
        private set

    /** 배치 파일 하나를 읽은 결과. [paths]의 기록을 [parsed]로 바꾼다. [parsed]가 null이면 지우기만 한다. */
    class PlacementFileUpdate(val paths: Set<String>, val parsed: PlacementFile?)

    /** IO 스레드에서 미리 읽은 파일 목록과 내용. 읽다가 실패한 파일은 실패로 둔다. */
    class Prefetch(val files: Map<StickerScope, List<Path>>, val texts: Map<Path, Result<String?>>)

    /** 쓰기 결과. @property touched 쓰거나 지우려 한 파일 @property error 실패해서 멈췄으면 그 오류. 뒤의 파일은 쓰지 않았다 */
    class WriteResult(val touched: List<Path>, val error: IOException?)

    // ---- 읽기 ----

    /**
     * 저장 파일을 모두 나눠서 병렬로 읽는다. 파일 읽기는 막히는 작업이라 스스로 IO 스레드로 옮겨 읽는다.
     * 배치 파일 목록을 읽지 못하면 null을 돌려준다. 그러면 EDT에서 다시 읽으며 오류를 알린다.
     */
    suspend fun prefetch(): Prefetch? = withContext(Dispatchers.IO) {
        val files = SCOPES.associateWith { scope ->
            runCatching { storage.listPlacementFiles(scope) }.getOrNull() ?: return@withContext null
        }
        val targets = listOf(storage.sharedFile) + files.values.flatten()
        val texts = coroutineScope {
            targets.chunked(PREFETCH_CHUNK).map { chunk ->
                async { chunk.map { file -> file to runCatching { storage.readText(file) } } }
            }.awaitAll().flatten().toMap()
        }
        Prefetch(files, texts)
    }

    /** 미리 읽은 내용이 있으면 그것을, 없으면 지금 읽는다. */
    fun read(file: Path, prefetch: Prefetch?): Result<String?> =
        prefetch?.texts?.get(file) ?: runCatching { storage.readText(file) }

    /** @throws IOException 목록을 읽지 못했을 때 */
    fun placementFiles(scope: StickerScope, prefetch: Prefetch?): List<Path> =
        prefetch?.files?.get(scope) ?: storage.listPlacementFiles(scope)

    /**
     * `stickers.json`의 내용을 기록하고 읽는다. [text]가 null이면 파일이 없다.
     * @return 읽은 결과. 파일이 없으면 null
     * @throws StickerJson.StickerDataException 읽지 못했을 때. 그 전에 덮어쓰지 않도록 표시한다.
     */
    fun acceptShared(text: String?): StickerJson.ParseResult<SharedData>? {
        sharedWritable = true
        if (text == null) {
            texts.remove(storage.sharedFile)
            return null
        }
        texts[storage.sharedFile] = text
        try {
            return StickerJson.readShared(text)
        } catch (e: StickerJson.StickerDataException) {
            sharedWritable = false
            throw e
        }
    }

    /**
     * 배치 파일 하나의 내용을 기록하고 읽는다. [text]가 null이면 파일이 없다(지워졌다).
     * 읽지 못했거나 이름이 안에 적힌 경로와 맞지 않으면 덮어쓰지 않도록 표시하고 [report]에 남긴다.
     * @return 바뀌었을 수 있는 소스 경로(이 파일이 전에 담던 경로와 지금 담은 경로)와 읽은 내용
     */
    fun acceptPlacementFile(file: Path, text: String?, report: LoadReport): PlacementFileUpdate {
        unwritable.remove(file)
        val oldPath = loadedPaths.remove(file)
        if (text == null) texts.remove(file) else texts[file] = text
        val parsed = text?.let { parsePlacementFile(file, it, report) }
        parsed?.let { loadedPaths[file] = it.path }
        return PlacementFileUpdate(listOfNotNull(oldPath, parsed?.path).toCollection(LinkedHashSet()), parsed)
    }

    private fun parsePlacementFile(file: Path, text: String, report: LoadReport): PlacementFile? {
        val name = file.fileName.toString()
        val data = try {
            StickerJson.readPlacementFile(text).also { report.skipped += it.skipped }.data
        } catch (_: StickerJson.StickerDataException) {
            markUnreadable(file, report)
            return null
        }
        if (StickerStorage.fileNameOf(data.path) != name) {
            unwritable.add(file)
            report.mismatched += name
            return null
        }
        return data
    }

    /** 읽지 못한 배치 파일. 덮어쓰지 않는다. */
    fun markUnreadable(file: Path, report: LoadReport) {
        unwritable.add(file)
        report.unreadable += file.fileName.toString()
    }

    /** 마지막으로 읽거나 쓴 내용과 다른 것만. 우리가 쓴 파일의 변경 알림은 여기서 걸러진다. */
    fun changed(changes: Map<Path, String?>): Map<Path, String?> = changes.filter { (file, text) -> text != texts[file] }

    /** 내용을 알고 있는 파일. 밖에서 지워졌는지 확인할 때 쓴다. */
    fun knownFiles(): List<Path> = texts.keys.toList()

    // ---- 쓰기 ----

    /**
     * 소스 경로 [path]의 배치 파일을 [text]로 쓴다(null이면 지운다). 내용이 같거나 덮어쓰지 않을 파일이면 null.
     * 쓰기가 끝나기 전에 외부 변경 감지가 돌아도 우리가 쓴 내용으로 보이도록, 쓸 내용을 먼저 기록한다.
     */
    fun stagePlacementFile(scope: StickerScope, path: String, text: String?): PendingWrite? {
        val file = storage.placementFile(scope, path)
        if (file in unwritable || text == texts[file]) return null
        if (text == null) {
            texts.remove(file)
            loadedPaths.remove(file)
        } else {
            texts[file] = text
            loadedPaths[file] = path
        }
        return PendingWrite(file, text)
    }

    /**
     * `stickers.json`을 [text]로 쓴다. 내용이 같으면 null.
     * 파일이 아직 없고 [createIfMissing]이 false면(폴더와 이미지가 하나도 없으면) 새로 만들지 않는다.
     */
    fun stageShared(text: String, createIfMissing: Boolean): PendingWrite? {
        val previous = texts[storage.sharedFile]
        if ((previous == null && !createIfMissing) || text == previous) return null
        texts[storage.sharedFile] = text
        return PendingWrite(storage.sharedFile, text)
    }

    /** 순서대로 쓴다. 하나라도 실패하면 나머지는 쓰지 않는다. IO 스레드에서 부른다. */
    fun write(writes: List<PendingWrite>): WriteResult {
        val touched = ArrayList<Path>()
        for (write in writes) {
            touched.add(write.file)
            try {
                if (write.text == null) storage.delete(write.file) else storage.writeAtomically(write.file, write.text.toByteArray())
            } catch (e: IOException) {
                return WriteResult(touched, e)
            }
        }
        return WriteResult(touched, null)
    }

    private companion object {
        val SCOPES = listOf(StickerScope.SHARED, StickerScope.PERSONAL)

        /** 미리 읽을 때 한 작업이 읽는 파일 수. */
        const val PREFETCH_CHUNK = 32
    }
}
