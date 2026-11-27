package dev.codesticker.store

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import dev.codesticker.BackgroundJobs
import dev.codesticker.StickerNotifications
import dev.codesticker.image.StickerImageImporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.awt.image.BufferedImage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

/**
 * 스티커 데이터의 메모리 상태와 저장. 모든 메서드는 EDT에서 호출한다.
 *
 * - 처음 쓸 때 `stickers.json`과 두 `placements/` 디렉터리의 배치 파일을 모두 읽어 [PlacementTable]에 둔다.
 *   파일 구조나 버전이 잘못된 파일은 알리고, 그 파일은 덮어쓰지 않는다.
 * - 바뀐 내용은 [scheduleSave]로 모아 잠시 뒤 한 번에 쓴다. 바뀐 소스 경로의 배치 파일만 다시 쓰고,
 *   `stickers.json`은 폴더나 이미지가 바뀔 때만 쓴다. 쓰기 직전에 [beforeSave]로 앵커 위치를 갱신한다.
 * - Git pull 등으로 파일이 밖에서 바뀌면 바뀐 파일만 다시 읽고 [onExternalReload]를 부른다. 외부 내용이 우선한다.
 * - `stickers.json`을 정상적으로 읽을 때마다, 어떤 이미지 기록에도 연결되지 않은 `images/` 파일을 지운다.
 *   파일이 없거나 읽기에 실패했으면 지우지 않는다. 가져오는 중인 이미지도 지우지 않는다.
 * - 같은 조건에서, 기록에서 사라진 이미지를 쓰던 개인 배치도 지운다 (이미지 삭제 시 배치도 삭제).
 *
 * 파일 읽기·쓰기와 그 상태(마지막 내용, 덮어쓰지 않을 파일)는 [StickerFileStore]가 맡는다.
 * 이 클래스는 메모리 모델과 그 변경, 무엇을 언제 읽고 쓸지를 맡는다.
 */
@Service(Service.Level.PROJECT)
class StickerRepository(private val project: Project, private val scope: CoroutineScope) : Disposable {
    private var loaded = false
    private var storageOverride: Path? = null
    private var baseDirOverride: VirtualFile? = null

    private val folders = LinkedHashMap<String, FolderRecord>()
    private val images = LinkedHashMap<String, ImageRecord>()

    /** 공유 배치. "위치 잃음"은 메모리에서는 기록에 두고, 저장할 때 개인 배치 파일의 `lostShared`로 옮긴다. */
    private val shared = PlacementTable()
    private val personal = PlacementTable()

    /** 저장 위치가 정해지면 만든다. 테스트에서 저장 위치를 바꾸면 다시 만든다. */
    private var fileStore: StickerFileStore? = null

    /** 다음 저장 때 다시 쓸 소스 경로. */
    private val dirtyShared = HashSet<String>()
    private val dirtyPersonal = HashSet<String>()

    /** 폴더·이미지가 바뀌어 `stickers.json`을 다시 써야 한다. */
    private var metaDirty = false

    /** `stickers.json`이 있고 정상적으로 읽혔다. 이미지 목록을 믿을 수 있다. */
    private var sharedReadOk = false

    private var maxZ = 0L
    private var usageCache: Map<String, Usage>? = null
    private var lostCache: List<ScopedPlacement>? = null

    private var saveJob: Job? = null
    private val backgroundJobs = BackgroundJobs()

    /** 파일을 쓰고 아직 기록에 등록하지 않은 이미지 ID. IO 스레드에서도 읽는다. */
    private val importing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 쓰기 직전에 부른다. 에디터에 열린 배치의 앵커를 기록에 반영한다. */
    var beforeSave: () -> Unit = {}

    /**
     * 외부 변경으로 다시 읽은 뒤 부른다. 인자는 배치가 바뀌었을 수 있는 소스 경로이며,
     * null이면 폴더·이미지가 바뀌어 모든 경로를 다시 확인해야 한다.
     */
    var onExternalReload: (paths: Set<String>?) -> Unit = {}

    private val changeListeners = CopyOnWriteArrayList<() -> Unit>()

    /** 데이터가 바뀔 때마다 부른다 (Tool Window 갱신). 자주 불리므로 받는 쪽에서 모아 처리한다. */
    fun addChangeListener(parent: Disposable, listener: () -> Unit) {
        changeListeners += listener
        Disposer.register(parent) { changeListeners -= listener }
    }

    private fun fireChanged() {
        usageCache = null
        lostCache = null
        changeListeners.forEach { it() }
    }

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val storage = storage() ?: return
                val changed = events.mapNotNullTo(LinkedHashSet()) { event ->
                    runCatching { Paths.get(event.path) }.getOrNull()
                        ?.takeIf { it == storage.sharedFile || storage.scopeOfPlacementFile(it) != null }
                }
                if (changed.isNotEmpty()) checkExternalChange(changed)
            }
        })
    }

    // ---- 위치 ----

    private fun files(): StickerFileStore? =
        fileStore ?: storage()?.let(::StickerFileStore)?.also { fileStore = it }

    fun storage(): StickerStorage? {
        storageOverride?.let { return StickerStorage(it) }
        val basePath = project.basePath ?: return null
        return StickerStorage(Paths.get(basePath, ".idea"))
    }

    fun baseDir(): VirtualFile? = baseDirOverride ?: project.guessProjectDir()

    /** 프로젝트 기준 상대 경로. 프로젝트 밖 파일이면 null. */
    fun pathOf(file: VirtualFile): String? {
        val baseDir = baseDir() ?: return null
        val path = VfsUtilCore.getRelativePath(file, baseDir, '/') ?: return null
        return path.takeIf(StickerJson::isSafeRelativePath)
    }

    /** VFS 이벤트의 절대 경로를 프로젝트 기준 상대 경로로 바꾼다. 프로젝트 밖이면 null. */
    fun pathOf(absolutePath: String): String? {
        val base = baseDir()?.path?.trimEnd('/') ?: return null
        if (!absolutePath.startsWith("$base/")) return null
        return absolutePath.substring(base.length + 1).takeIf(StickerJson::isSafeRelativePath)
    }

    // ---- 조회 ----

    fun image(id: String): ImageRecord? = ensureLoaded().images[id]

    fun images(): List<ImageRecord> = ensureLoaded().images.values.toList()

    fun folders(): List<FolderRecord> = ensureLoaded().folders.values.toList()

    fun placement(id: String, scope: StickerScope): PlacementRecord? = table(scope)[id]

    /** 공유와 개인의 모든 배치 (같은 배치가 양쪽에 있으면 둘 다). */
    fun allPlacements(): List<ScopedPlacement> {
        ensureLoaded()
        return personal.values.map { ScopedPlacement(it, StickerScope.PERSONAL) } + shared.values.map { ScopedPlacement(it, StickerScope.SHARED) }
    }

    /**
     * 경로에 놓인 배치. 같은 배치가 공유와 개인에 모두 있으면 개인 쪽만 돌려준다.
     * 경로 색인으로 찾으므로 전체 배치 수와 상관없다.
     */
    fun effectivePlacements(path: String): List<ScopedPlacement> {
        ensureLoaded()
        return personal.atPath(path).map { ScopedPlacement(it, StickerScope.PERSONAL) } +
            shared.atPath(path).filter { it.id !in personal }.map { ScopedPlacement(it, StickerScope.SHARED) }
    }

    /** 화면에 보이는 쪽의 배치 전체. 같은 배치가 양쪽에 있으면 개인 쪽만. */
    fun effectivePlacements(): List<ScopedPlacement> {
        ensureLoaded()
        return personal.values.map { ScopedPlacement(it, StickerScope.PERSONAL) } +
            shared.values.filter { it.id !in personal }.map { ScopedPlacement(it, StickerScope.SHARED) }
    }

    /** "위치 잃음" 상태인 배치 (Tool Window 목록). 데이터가 바뀔 때까지 결과를 재사용한다. */
    fun lostPlacements(): List<ScopedPlacement> {
        ensureLoaded()
        return lostCache ?: effectivePlacements().filter { it.record.lost }.also { lostCache = it }
    }

    fun maxZ(): Long = ensureLoaded().maxZ

    // ---- 변경 ----

    /** @property isNew 처음 가져온 이미지인지. false면 같은 내용의 이미지가 이미 있었다. */
    class ImportedImage(val record: ImageRecord, val image: BufferedImage, val isNew: Boolean)

    /**
     * 외부 이미지 파일을 가져온다. 변환과 파일 쓰기는 IO 스레드에서 하고, 기록 등록은 EDT에서 한다.
     * 등록될 때까지는 [importing]에 넣어, 그 사이에 도는 이미지 정리가 새 파일을 지우지 않게 한다.
     */
    suspend fun importImage(bytes: ByteArray, displayName: String): ImportedImage {
        val storage = storage() ?: throw IOException("The project has no directory to store stickers.")
        val prepared = withContext(Dispatchers.IO) {
            val prepared = StickerImageImporter.prepare(bytes, displayName)
            importing += prepared.record.id
            try {
                storage.writeImageIfMissing(prepared.record, prepared.bytes)
            } catch (e: IOException) {
                importing -= prepared.record.id
                throw e
            }
            prepared
        }
        return withContext(Dispatchers.EDT) {
            try {
                val isNew = image(prepared.record.id) == null
                ImportedImage(addImage(prepared.record), prepared.image, isNew)
            } finally {
                importing -= prepared.record.id
            }
        }
    }

    /** 이미지를 등록한다. 같은 ID가 이미 있으면 기존 이름과 폴더를 유지한다. */
    fun addImage(record: ImageRecord): ImageRecord {
        ensureLoaded()
        images[record.id]?.let { return it }
        images[record.id] = record
        metaChanged()
        return record
    }

    fun put(record: PlacementRecord, scope: StickerScope) {
        if (putRecord(record, scope)) scheduleSave()
    }

    fun remove(id: String, scope: StickerScope) {
        if (removeRecord(id, scope)) scheduleSave()
    }

    fun setLost(id: String, scope: StickerScope, lost: Boolean) {
        placement(id, scope)?.takeIf { it.lost != lost }?.let { put(it.copy(lost = lost), scope) }
    }

    /**
     * IDE 안에서 파일·디렉터리 이름을 바꾸거나 옮겼을 때 경로를 갱신한다.
     * [newPath]가 null이면 프로젝트 밖으로 옮긴 것이므로 "위치 잃음"으로 표시한다.
     * @return 바뀐 뒤의 기록
     */
    fun movePath(oldPath: String, newPath: String?): List<ScopedPlacement> {
        if (newPath == null) return markLostUnder(oldPath)
        val changed = ArrayList<ScopedPlacement>()
        for (scope in SCOPES) {
            val table = table(scope)
            for (path in table.pathsUnder(oldPath)) {
                val moved = newPath + path.substring(oldPath.length)
                for (record in table.atPath(path).toList()) {
                    val updated = record.copy(path = moved)
                    putRecord(updated, scope)
                    changed += ScopedPlacement(updated, scope)
                }
            }
        }
        if (changed.isNotEmpty()) scheduleSave()
        return changed
    }

    /** [path] 파일이나 그 아래의 배치를 "위치 잃음"으로 표시한다. @return 바뀐 뒤의 기록 */
    fun markLostUnder(path: String): List<ScopedPlacement> {
        val changed = ArrayList<ScopedPlacement>()
        for (scope in SCOPES) {
            val table = table(scope)
            for (under in table.pathsUnder(path)) {
                for (record in table.atPath(under).filter { !it.lost }) {
                    val updated = record.copy(lost = true)
                    putRecord(updated, scope)
                    changed += ScopedPlacement(updated, scope)
                }
            }
        }
        if (changed.isNotEmpty()) scheduleSave()
        return changed
    }

    /** 기록을 바꾸고 다시 쓸 배치 파일을 표시한다. 저장은 예약하지 않는다. @return 바뀌었는지 */
    private fun putRecord(record: PlacementRecord, scope: StickerScope): Boolean {
        val table = table(scope)
        val old = table.put(record)
        if (old == record) return false
        markDirty(scope, record.path, old?.path)
        // 공유 배치의 "위치 잃음"은 같은 소스 파일의 개인 배치 파일에 쓴다.
        if (scope == StickerScope.SHARED && (record.lost || old?.lost == true)) {
            markDirty(StickerScope.PERSONAL, record.path, old?.path)
        }
        if (record.z > maxZ) maxZ = record.z
        return true
    }

    private fun removeRecord(id: String, scope: StickerScope): Boolean {
        val removed = table(scope).remove(id) ?: return false
        markDirty(scope, removed.path)
        if (scope == StickerScope.SHARED && removed.lost) markDirty(StickerScope.PERSONAL, removed.path)
        return true
    }

    private fun markDirty(scope: StickerScope, path: String, oldPath: String? = null) {
        val dirty = if (scope == StickerScope.SHARED) dirtyShared else dirtyPersonal
        dirty += path
        if (oldPath != null) dirty += oldPath
    }

    private fun metaChanged() {
        metaDirty = true
        scheduleSave()
    }

    // ---- 폴더와 이미지 관리 (Tool Window) ----

    fun createFolder(name: String, parentId: String?): FolderRecord {
        ensureLoaded()
        val folder = FolderRecord(UUID.randomUUID().toString(), name, parentId?.takeIf { it in folders })
        folders[folder.id] = folder
        metaChanged()
        return folder
    }

    fun renameFolder(id: String, name: String) {
        val folder = ensureLoaded().folders[id] ?: return
        if (folder.name == name) return
        folders[id] = folder.copy(name = name)
        metaChanged()
    }

    /** 폴더를 다른 폴더 아래로 옮긴다. 자기 자신이나 하위 폴더 아래로는 옮기지 않는다. */
    fun moveFolder(id: String, parentId: String?): Boolean {
        val folder = ensureLoaded().folders[id] ?: return false
        if (parentId != null && (parentId !in folders || parentId in folderSubtree(id))) return false
        if (folder.parentId == parentId) return true
        folders[id] = folder.copy(parentId = parentId)
        metaChanged()
        return true
    }

    fun renameImage(id: String, name: String) {
        val image = ensureLoaded().images[id] ?: return
        if (image.name == name) return
        images[id] = image.copy(name = name)
        metaChanged()
    }

    fun moveImage(id: String, folderId: String?) {
        val image = ensureLoaded().images[id] ?: return
        val target = folderId?.takeIf { it in folders }
        if (image.folderId == target) return
        images[id] = image.copy(folderId = target)
        metaChanged()
    }

    /** 폴더와 그 아래 모든 하위 폴더의 ID. */
    fun folderSubtree(id: String): Set<String> {
        ensureLoaded()
        val result = linkedSetOf(id)
        var added = true
        while (added) {
            added = folders.values.filter { it.parentId in result && it.id !in result }.map { result.add(it.id) }.isNotEmpty()
        }
        return result
    }

    /** 폴더(하위 폴더 포함) 안의 이미지 ID. */
    fun imagesIn(folderIds: Set<String>): Set<String> =
        ensureLoaded().images.values.filter { it.folderId in folderIds }.mapTo(LinkedHashSet()) { it.id }

    /** 이미지별 사용 개수. 화면에 보이는 쪽 기준이다(개인 복사본이 있는 공유 배치는 개인으로 센다). */
    data class Usage(val shared: Int, val personal: Int) {
        val total get() = shared + personal
    }

    /** 이미지별 사용 개수. 데이터가 바뀔 때까지 결과를 재사용한다. */
    fun usage(): Map<String, Usage> {
        ensureLoaded()
        return usageCache ?: effectivePlacements().groupBy { it.record.imageId }.mapValues { (_, list) ->
            Usage(list.count { it.scope == StickerScope.SHARED }, list.count { it.scope == StickerScope.PERSONAL })
        }.also { usageCache = it }
    }

    /** 이미지를 지우면 함께 지워질 배치 기록 수 (공유, 개인). 개인 복사본 뒤에 숨은 공유 기록도 센다. */
    fun placementCounts(imageIds: Set<String>): Usage {
        ensureLoaded()
        return Usage(shared.values.count { it.imageId in imageIds }, personal.values.count { it.imageId in imageIds })
    }

    /**
     * 이미지와 그 이미지를 쓰는 모든 배치(공유, 개인)를 지운다.
     * 이미지 파일은 저장 파일에 반영된 뒤 [deleteImageFiles]로 지운다.
     * @return 지운 이미지 기록
     */
    fun deleteImages(imageIds: Set<String>): List<ImageRecord> {
        ensureLoaded()
        val removed = imageIds.mapNotNull { images.remove(it) }
        for (scope in SCOPES) {
            table(scope).values.filter { it.imageId in imageIds }.map { it.id }.forEach { removeRecord(it, scope) }
        }
        if (removed.isNotEmpty()) metaChanged()
        return removed
    }

    /** 폴더와 하위 폴더, 그 안의 이미지와 배치를 모두 지운다. @return 지운 이미지 기록 */
    fun deleteFolder(id: String): List<ImageRecord> {
        val subtree = folderSubtree(id)
        val removed = deleteImages(imagesIn(subtree))
        subtree.forEach { folders.remove(it) }
        metaChanged()
        return removed
    }

    /** 지운 이미지의 파일을 지운다. 그 사이 다시 가져온 이미지는 남긴다. IO 스레드에서 지운다. */
    fun deleteImageFiles(records: List<ImageRecord>) {
        val storage = storage() ?: return
        if (records.isEmpty()) return
        backgroundJobs.track(scope.launch(Dispatchers.IO) {
            val deleted = records.filter { record ->
                record.id !in images && record.id !in importing &&
                    runCatching { Files.deleteIfExists(storage.imageFile(record)) }.getOrDefault(false)
            }.map { storage.imageFile(it) }
            if (deleted.isNotEmpty()) LocalFileSystem.getInstance().refreshNioFiles(deleted, true, false, null)
        })
    }

    /**
     * "위치 잃음" 배치를 지운다. 보이는 쪽 기록만 지운다. 공유 배치는 팀에서도 지워진다.
     * @return 지운 배치 수 (공유, 개인)
     */
    fun removeLostPlacements(): Usage {
        val lost = lostPlacements()
        lost.forEach { (record, scope) -> removeRecord(record.id, scope) }
        if (lost.isNotEmpty()) scheduleSave()
        return Usage(lost.count { it.scope == StickerScope.SHARED }, lost.count { it.scope == StickerScope.PERSONAL })
    }

    private fun table(scope: StickerScope) = ensureLoaded().let { if (scope == StickerScope.SHARED) shared else personal }

    // ---- 읽기 ----

    private fun ensureLoaded(): StickerRepository {
        if (!loaded) {
            loaded = true
            load()
        }
        return this
    }

    /**
     * 저장 파일을 IO 스레드에서 나눠 읽어 두고, EDT에서는 파싱만 한다. 프로젝트를 연 뒤 한 번 부른다.
     * 그 전에 에디터가 열려 이미 읽었으면 아무 일도 하지 않는다.
     */
    suspend fun preload() {
        val files = withContext(Dispatchers.EDT) { if (loaded) null else files() } ?: return
        val prefetch = files.prefetch()
        withContext(Dispatchers.EDT) {
            if (loaded) return@withContext
            loaded = true
            load(prefetch)
        }
    }

    private fun load(prefetch: StickerFileStore.Prefetch? = null) {
        usageCache = null
        lostCache = null
        val files = files() ?: return
        val report = LoadReport()
        fun readOrNotify(file: Path): String? = files.read(file, prefetch).getOrElse { e ->
            thisLogger().warn(e)
            StickerNotifications.error(project, "Could not read ${file.fileName}: ${e.message}")
            null
        }

        loadShared(files, readOrNotify(files.storage.sharedFile), report)
        for (scope in SCOPES.reversed()) { // 공유를 먼저 읽어야 개인 파일의 lostShared를 적용할 수 있다.
            for (file in placementFilesOrEmpty(files, scope, prefetch)) {
                val text = files.read(file, prefetch).getOrElse { e ->
                    thisLogger().warn(e)
                    files.markUnreadable(file, report)
                    null
                } ?: continue
                applyPlacementFile(files, scope, file, text, report)
            }
        }
        maxZ = (shared.values + personal.values).maxOfOrNull { it.z } ?: 0
        removeDanglingPersonalPlacements()
        notifyLoadProblems(report)
        if (dirtyShared.isNotEmpty() || dirtyPersonal.isNotEmpty() || metaDirty) scheduleSave()
    }

    private fun notifyLoadProblems(report: LoadReport) {
        fun names(list: List<String>) = list.take(3).joinToString() + if (list.size > 3) ", ..." else ""
        if (report.skipped > 0) {
            StickerNotifications.warn(project, "${report.skipped} invalid entries in sticker files were skipped.")
        }
        if (report.unreadable.isNotEmpty()) {
            StickerNotifications.error(
                project,
                "${report.unreadable.size} sticker placement file(s) could not be read and will not be overwritten: " +
                    names(report.unreadable),
            )
        }
        if (report.mismatched.isNotEmpty()) {
            StickerNotifications.warn(
                project,
                "${report.mismatched.size} sticker placement file(s) do not match the source path they contain and were ignored: " +
                    names(report.mismatched),
            )
        }
    }

    /**
     * 이미지 기록이 없는 개인 배치를 지운다. 팀원이 이미지를 지운 경우다.
     * `stickers.json`이 없거나 읽기에 실패했으면 이미지 목록을 믿을 수 없으므로 지우지 않는다.
     */
    private fun removeDanglingPersonalPlacements() {
        if (!sharedReadOk) return
        val dangling = personal.values.filter { it.imageId !in images }.map { it.id }
        if (dangling.isEmpty()) return
        dangling.forEach { removeRecord(it, StickerScope.PERSONAL) }
        thisLogger().info("Removed ${dangling.size} personal placement(s) whose image no longer exists")
        scheduleSave()
    }

    private fun placementFilesOrEmpty(files: StickerFileStore, scope: StickerScope, prefetch: StickerFileStore.Prefetch?): List<Path> =
        try {
            files.placementFiles(scope, prefetch)
        } catch (e: IOException) {
            thisLogger().warn(e)
            StickerNotifications.error(project, "Could not list sticker placement files: ${e.message}")
            emptyList()
        }

    /** `stickers.json`을 읽는다. */
    private fun loadShared(files: StickerFileStore, text: String?, report: LoadReport) {
        folders.clear(); images.clear()
        sharedReadOk = false
        val result = try {
            files.acceptShared(text) ?: return
        } catch (e: StickerJson.StickerDataException) {
            StickerNotifications.error(project, "stickers.json could not be read and will not be overwritten: ${e.message}")
            return
        }
        result.data.folders.forEach { folders[it.id] = it }
        result.data.images.forEach { images[it.id] = it }
        report.skipped += result.skipped
        sharedReadOk = true
        cleanUpOrphanImages()
    }

    /**
     * 배치 파일 하나를 메모리에 반영한다. [text]가 null이면 파일이 없다(지워졌다).
     * 이전에 이 파일에서 읽은 경로와 파일에 적힌 경로의 기록을 이 파일 내용으로 바꾼다. 외부 내용이 우선한다.
     * @return 배치가 바뀌었을 수 있는 소스 경로
     */
    private fun applyPlacementFile(files: StickerFileStore, scope: StickerScope, file: Path, text: String?, report: LoadReport): Set<String> {
        val update = files.acceptPlacementFile(file, text, report)
        replacePaths(scope, update.paths, update.parsed)
        return update.paths
    }

    /** [paths]의 기록을 배치 파일 내용으로 바꾼다. [parsed]가 null이면 지우기만 한다. */
    private fun replacePaths(scope: StickerScope, paths: Set<String>, parsed: PlacementFile?) {
        val table = table(scope)
        // 공유 배치를 다시 읽어도 내 환경에서 관찰한 "위치 잃음"은 유지한다.
        val wasLost = paths.flatMap { table.removePath(it) }.filter { it.lost }.mapTo(HashSet()) { it.id }
        if (parsed == null) return
        for (record in parsed.placements) {
            table.put(if (scope == StickerScope.SHARED) record.copy(lost = record.id in wasLost) else record)
        }
        if (scope == StickerScope.PERSONAL) applyLostShared(parsed)
    }

    /** 개인 배치 파일에 적힌 "위치 잃음" 상태를 같은 소스 파일의 공유 배치에 반영한다. */
    private fun applyLostShared(file: PlacementFile) {
        for (record in shared.atPath(file.path).toList()) {
            val lost = record.id in file.lostShared
            if (record.lost != lost) shared.put(record.copy(lost = lost))
        }
    }

    /**
     * 기록에 없는 이미지 파일을 지운다. 목록은 IO에서 읽고, 지울지는 EDT에서 현재 기록으로 판단한다.
     * 지우기 직전에 가져오는 중인지 한 번 더 확인한다.
     */
    private fun cleanUpOrphanImages() {
        val storage = storage() ?: return
        backgroundJobs.track(scope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching { storage.listImageFiles() }.onFailure { thisLogger().warn(it) }.getOrDefault(emptyMap())
            }
            if (files.isEmpty()) return@launch
            val orphans = withContext(Dispatchers.EDT) {
                if (files()?.sharedWritable != true) emptyMap() else files.filterValues { it !in images && it !in importing }
            }
            if (orphans.isEmpty()) return@launch
            withContext(Dispatchers.IO) {
                val deleted = orphans.filter { (file, id) ->
                    id !in importing && runCatching { Files.deleteIfExists(file) }
                        .onFailure { thisLogger().warn("Could not delete unused sticker image $file", it) }
                        .getOrDefault(false)
                }.keys
                if (deleted.isNotEmpty()) {
                    thisLogger().info("Deleted ${deleted.size} unused sticker image(s)")
                    LocalFileSystem.getInstance().refreshNioFiles(deleted, true, false, null)
                }
            }
        })
    }

    /**
     * 밖에서 바뀐 저장 파일을 다시 읽는다. [files]가 null이면 `stickers.json`과 모든 배치 파일을 확인한다.
     * 우리가 쓴 내용과 같으면 무시한다.
     */
    internal fun checkExternalChange(files: Collection<Path>? = null) {
        if (!loaded) return
        val store = files() ?: return
        val storage = store.storage
        val known = store.knownFiles()
        backgroundJobs.track(scope.launch {
            val texts = withContext(Dispatchers.IO) {
                val targets = files ?: buildSet {
                    add(storage.sharedFile)
                    addAll(known)
                    SCOPES.forEach { scope -> runCatching { storage.listPlacementFiles(scope) }.onSuccess(::addAll) }
                }
                // 읽다가 실패한 파일은 지워진 것으로 보지 않고 이번에는 건너뛴다.
                targets.mapNotNull { file ->
                    runCatching { file to storage.readText(file) }.onFailure { thisLogger().warn(it) }.getOrNull()
                }.toMap()
            }
            withContext(Dispatchers.EDT) { applyExternalChange(store, texts) }
        })
    }

    private fun applyExternalChange(files: StickerFileStore, changes: Map<Path, String?>) {
        val changed = files.changed(changes)
        if (changed.isEmpty()) return
        StickerNotifications.reset(project)
        val report = LoadReport()
        val sharedFile = files.storage.sharedFile
        val all = sharedFile in changed
        if (all) loadShared(files, changed[sharedFile], report)
        val paths = HashSet<String>()
        for (scope in SCOPES.reversed()) {
            for ((file, text) in changed) {
                if (files.storage.scopeOfPlacementFile(file) == scope) paths += applyPlacementFile(files, scope, file, text, report)
            }
        }
        maxZ = maxOf(maxZ, (shared.values + personal.values).maxOfOrNull { it.z } ?: 0)
        removeDanglingPersonalPlacements()
        notifyLoadProblems(report)
        onExternalReload(if (all) null else paths)
        fireChanged()
    }

    // ---- 쓰기 ----

    fun scheduleSave() {
        fireChanged()
        if (saveJob?.isActive == true) return
        saveJob = scope.launch {
            delay(SAVE_DELAY_MS.milliseconds)
            val snapshot = withContext(Dispatchers.EDT) { snapshot() } ?: return@launch
            withContext(Dispatchers.IO) { write(snapshot) }
        }
    }

    /** 바로 쓴다. 프로젝트를 닫을 때와 테스트에서 쓴다. */
    fun flushNow() {
        saveJob?.cancel()
        snapshot()?.let(::write)
    }

    /** 순서대로 쓴다. 하나라도 실패하면 나머지는 쓰지 않는다. */
    private class Snapshot(val files: StickerFileStore, val writes: List<PendingWrite>)

    /** 쓸 내용을 정한다. 바뀐 배치 파일과, 폴더·이미지가 바뀌었으면 `stickers.json`. */
    private fun snapshot(): Snapshot? {
        if (!loaded) return null
        val files = files() ?: return null
        beforeSave()
        val writes = ArrayList<PendingWrite>()
        writes += stagePlacementFiles(files, StickerScope.SHARED)
        writes += stagePlacementFiles(files, StickerScope.PERSONAL)
        stageSharedFile(files)?.let(writes::add)
        return if (writes.isEmpty()) null else Snapshot(files, writes)
    }

    /** 바뀐 소스 경로의 배치 파일을 쓴다. 배치가 하나도 없으면 그 파일을 지운다. */
    private fun stagePlacementFiles(files: StickerFileStore, scope: StickerScope): List<PendingWrite> {
        val dirty = if (scope == StickerScope.SHARED) dirtyShared else dirtyPersonal
        val writes = dirty.sorted().mapNotNull { path -> files.stagePlacementFile(scope, path, placementFileText(scope, path)) }
        dirty.clear()
        return writes
    }

    /** 소스 경로 하나의 배치 파일 내용. 쓸 것이 없으면 null(파일을 지운다). */
    private fun placementFileText(scope: StickerScope, path: String): String? {
        if (scope == StickerScope.SHARED) {
            val records = shared.atPath(path).toList()
            return if (records.isEmpty()) null else StickerJson.writePlacementFile(PlacementFile(path, records), keepLost = false)
        }
        // 공유 배치의 "위치 잃음"은 같은 소스 파일의 개인 배치 파일에 쓴다.
        val records = personal.atPath(path).toList()
        val lostShared = shared.atPath(path).filter { it.lost }.mapTo(HashSet()) { it.id }
        if (records.isEmpty() && lostShared.isEmpty()) return null
        return StickerJson.writePlacementFile(PlacementFile(path, records, lostShared), keepLost = true)
    }

    /** 폴더·이미지가 바뀌었으면 `stickers.json`을 쓴다. 읽지 못한 파일이면 덮어쓰지 않는다. */
    private fun stageSharedFile(files: StickerFileStore): PendingWrite? {
        if (!metaDirty || !files.sharedWritable) return null
        metaDirty = false
        val text = StickerJson.writeShared(SharedData(folders.values.toList(), images.values.toList()))
        // 폴더와 이미지가 하나도 없으면 stickers.json을 새로 만들지 않는다.
        return files.stageShared(text, createIfMissing = folders.isNotEmpty() || images.isNotEmpty())
    }

    private fun write(snapshot: Snapshot) {
        val result = snapshot.files.write(snapshot.writes)
        result.error?.let { e ->
            thisLogger().warn(e)
            StickerNotifications.error(project, "Could not save stickers: ${e.message}")
        }
        if (result.touched.isNotEmpty()) LocalFileSystem.getInstance().refreshNioFiles(result.touched, true, false, null)
    }

    override fun dispose() {
        if (loaded) runCatching { flushNow() }.onFailure { thisLogger().warn(it) }
    }

    // ---- 테스트 ----

    /** 테스트용: 저장 위치와 프로젝트 기준 디렉터리를 바꾸고 메모리 상태를 비운다. */
    @TestOnly
    fun configureForTests(storageRoot: Path, baseDir: VirtualFile) {
        saveJob?.cancel()
        storageOverride = storageRoot
        baseDirOverride = baseDir
        resetForTests()
    }

    private fun resetForTests() {
        loaded = false
        folders.clear(); images.clear(); shared.clear(); personal.clear()
        fileStore = null
        dirtyShared.clear(); dirtyPersonal.clear()
        metaDirty = false
        sharedReadOk = false
        maxZ = 0
    }

    /** 테스트용: 메모리 상태를 비우고 아직 읽지 않은 상태로 되돌린다 ([preload] 확인용). */
    @TestOnly
    fun unloadForTests() {
        saveJob?.cancel()
        resetForTests()
    }

    @TestOnly
    fun isLoadedForTests() = loaded

    /** 테스트용: 백그라운드 작업(외부 변경 확인, 이미지 정리)이 남아 있는지. */
    @TestOnly
    fun hasBackgroundWorkForTests(): Boolean = backgroundJobs.hasActive()

    /** 테스트용: 프로젝트를 다시 연 것처럼 메모리 상태를 비우고 디스크에서 다시 읽는다. */
    @TestOnly
    fun reloadForTests() {
        saveJob?.cancel()
        resetForTests()
        ensureLoaded()
    }

    companion object {
        private const val SAVE_DELAY_MS = 300L
        private val SCOPES = listOf(StickerScope.PERSONAL, StickerScope.SHARED)

        /** [path]가 [fileOrDirectory] 자신이거나 그 아래에 있는지. */
        fun isUnder(path: String, fileOrDirectory: String) =
            path == fileOrDirectory || path.startsWith("$fileOrDirectory/")
    }
}
