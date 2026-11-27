package dev.codesticker.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import dev.codesticker.BackgroundJobs
import dev.codesticker.StickerNotifications
import dev.codesticker.anchor.AnchorResolver
import dev.codesticker.image.StickerImageCache
import dev.codesticker.store.ImageRecord
import dev.codesticker.store.PlacementRecord
import dev.codesticker.store.StickerRepository
import dev.codesticker.store.StickerScope
import dev.codesticker.store.StickerSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.awt.Point
import java.awt.image.BufferedImage
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.min

/**
 * 열린 문서의 스티커와 에디터별 표시 객체를 관리한다. 모든 메서드는 EDT에서 호출한다.
 *
 * - 문서를 연 첫 에디터가 생기면 저장된 배치를 불러와 앵커를 다시 찾는다(materialize).
 *   찾지 못한 배치는 "위치 잃음"으로 보관하고, 이전에 잃었던 배치를 찾으면 되돌린다.
 * - 문서를 연 마지막 에디터가 닫히면 앵커를 기록에 반영하고 마커를 해제한다(dematerialize).
 * - 배치는 문서 단위로 보관하므로 분할 에디터는 같은 배치를 함께 보여준다.
 */
@Service(Service.Level.PROJECT)
class StickerEditorService(private val project: Project, val scope: CoroutineScope) : Disposable {
    // 저장소를 먼저 만들어, 프로젝트를 닫을 때 이 서비스보다 나중에 해제되게 한다.
    val repository: StickerRepository = project.service<StickerRepository>()

    private class OpenDocument(var path: String, val placements: MutableList<StickerPlacement> = mutableListOf())

    private val documents = HashMap<Document, OpenDocument>()
    private val controllers = LinkedHashMap<Editor, EditorStickerController>()
    private var zCounter = 0L
    private val imageListeners = CopyOnWriteArrayList<(String) -> Unit>()
    private val backgroundJobs = BackgroundJobs()

    val imageCache = StickerImageCache(
        scope = scope,
        storage = repository::storage,
        onLoaded = { imageId -> repaintImage(imageId) },
        onFailed = { record, error ->
            StickerNotifications.warn(project, "Could not load sticker image '${record.name}': ${error.message}")
        },
        onReleased = { ids -> controllers.values.forEach { it.imageReleased(ids) } },
    )

    init {
        repository.beforeSave = ::syncAllAnchors
        repository.onExternalReload = ::externalReload
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(FileDocumentManagerListener.TOPIC, object : FileDocumentManagerListener {
                override fun beforeDocumentSaving(document: Document) {
                    // 앵커 변경은 소스 파일을 저장할 때 디스크에 반영한다.
                    if (documents.containsKey(document)) {
                        syncAnchors(document)
                        repository.scheduleSave()
                    }
                }

                override fun fileContentReloaded(file: VirtualFile, document: Document) {
                    // 열린 파일이 밖에서 바뀌어(예: git pull) 다시 읽혔다. 마지막으로 저장한 앵커로 다시 찾는다.
                    if (documents.containsKey(document)) rematerialize(document)
                }
            })
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, StickerFileTracker(this))
    }

    // ---- 에디터 ----

    /** 일반 텍스트 에디터이고 프로젝트 안의 파일인지. */
    fun isSupported(editor: Editor): Boolean {
        if (editor !is EditorEx || editor.editorKind != EditorKind.MAIN_EDITOR || editor.project != project) return false
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return false
        return repository.pathOf(file) != null &&
            runReadActionBlocking { ProjectFileIndex.getInstance(project).isInContent(file) }
    }

    fun controllerOf(editor: Editor): EditorStickerController? = controllers[editor]

    private val settings get() = project.service<StickerSettings>()

    /** 에디터에 스티커를 표시할지. 바꾸면 열린 에디터 모두에 바로 반영한다. */
    var stickersVisible: Boolean
        get() = settings.state.stickersVisible
        set(value) {
            if (settings.state.stickersVisible == value) return
            settings.state.stickersVisible = value
            controllers.values.toList().forEach { it.relayoutNow() }
        }

    internal fun editorCreated(editor: Editor) {
        if (controllers.containsKey(editor) || !isSupported(editor)) return
        materialize(editor.document)
        val controller = EditorStickerController(editor as EditorEx, this)
        controllers[editor] = controller
        controller.attach()
    }

    internal fun editorReleased(editor: Editor) {
        val controller = controllers.remove(editor) ?: return
        Disposer.dispose(controller)
        if (controllers.keys.none { it.document == editor.document }) dematerialize(editor.document)
    }

    // ---- 불러오기와 반영 ----

    private fun materialize(document: Document) {
        if (documents.containsKey(document)) return
        val file = FileDocumentManager.getInstance().getFile(document) ?: return
        val path = repository.pathOf(file) ?: return
        val open = OpenDocument(path)
        documents[document] = open
        val records = repository.effectivePlacements(path)
        if (records.isEmpty()) return
        val lines = linesOf(document)
        for ((record, scope) in records) materializeRecord(document, open, lines, record, scope)
    }

    /** 기록 하나의 앵커를 다시 찾아 문서에 놓는다. 찾지 못하면 "위치 잃음"으로 표시한다. */
    private fun materializeRecord(
        document: Document,
        open: OpenDocument,
        lines: List<CharSequence>,
        record: PlacementRecord,
        scope: StickerScope,
    ) {
        val line = AnchorResolver.resolve(lines, record.anchor)
        if (line == null) {
            if (!record.lost) repository.put(record.copy(lost = true), scope)
            return
        }
        if (record.lost) repository.put(record.copy(lost = false), scope)
        if (repository.image(record.imageId) == null) {
            StickerNotifications.warn(project, "A sticker in ${open.path} uses a missing image and is not shown.")
        }
        val range = lineRange(document, line)
        val offset = range.startOffset + min(record.anchor.column, range.length)
        open.placements += StickerPlacement(
            id = record.id,
            imageId = record.imageId,
            scope = scope,
            marker = document.createRangeMarker(offset, offset),
            dx = record.dx,
            dy = record.dy,
            width = record.width,
            height = record.height,
            baseLineHeight = record.baseLineHeight,
            z = record.z,
        )
    }

    private fun linesOf(document: Document): List<CharSequence> =
        (0 until document.lineCount).map { lineRange(document, it).subSequence(document.immutableCharSequence) }

    private fun dematerialize(document: Document) {
        syncAnchors(document)
        documents.remove(document)?.placements?.forEach { it.marker.dispose() }
    }

    /** 저장 파일이 밖에서 바뀌었다. [paths]가 null이면 폴더·이미지도 바뀌었으므로 모두 다시 확인한다. */
    private fun externalReload(paths: Set<String>?) {
        if (paths == null) return rematerializeAll()
        documents.entries.filter { it.value.path in paths }.map { it.key }.forEach(::rematerialize)
        revalidate { it in paths }
    }

    private fun rematerializeAll() {
        imageCache.reset(repository.images().mapTo(HashSet()) { it.id })
        documents.keys.toList().forEach(::rematerialize)
        revalidate()
    }

    /** 기록에서 문서의 배치를 다시 만든다. 현재 마커 위치는 기록에 반영하지 않고 버린다. */
    private fun rematerialize(document: Document) {
        documents.remove(document)?.placements?.forEach { it.marker.dispose() }
        materialize(document)
        changed(document)
    }

    // ---- 파일 이동·삭제 ----

    /** IDE 안에서 파일·디렉터리를 옮기거나 이름을 바꿨다. [newPath]가 null이면 프로젝트 밖으로 옮겼다. */
    internal fun pathMoved(oldPath: String, newPath: String?) {
        repository.movePath(oldPath, newPath)
        for ((document, open) in documents.entries.toList()) {
            if (!StickerRepository.isUnder(open.path, oldPath)) continue
            if (newPath == null) {
                dropDocument(document)
            } else {
                open.path = newPath + open.path.substring(oldPath.length)
            }
        }
    }

    /** 파일·디렉터리가 지워졌다(IDE 안에서, 또는 밖에서 지우거나 옮긴 것을 IDE가 알아챘다). */
    internal fun pathDeleted(path: String) {
        documents.entries.filter { StickerRepository.isUnder(it.value.path, path) }.map { it.key }.forEach(::dropDocument)
        repository.markLostUnder(path)
    }

    /** 파일이 다시 생겼다(예: 브랜치를 되돌림). 그 아래의 배치를 다시 확인한다. */
    internal fun pathCreated(path: String) = revalidate { StickerRepository.isUnder(it, path) }

    /** 파일이 사라진 문서의 배치를 기록에 반영하지 않고 내린다. 기록은 "위치 잃음"이 된다. */
    private fun dropDocument(document: Document) {
        documents.remove(document)?.placements?.forEach { it.marker.dispose() }
        changed(document)
    }

    /**
     * 열려 있지 않은 파일의 배치가 아직 제자리를 찾을 수 있는지 확인해 "위치 잃음" 상태를 고친다.
     * 파일이 없으면 잃음, 있으면 파일 내용으로 앵커를 다시 찾는다. 앵커 위치 자체는 바꾸지 않는다.
     * 파일 읽기는 백그라운드 읽기 작업에서 한다.
     */
    fun revalidate(pathFilter: (String) -> Boolean = { true }) {
        val openPaths = documents.values.mapTo(HashSet()) { it.path }
        val targets = repository.allPlacements()
            .filter { (record, _) -> pathFilter(record.path) && record.path !in openPaths }
            .groupBy { it.record.path }
        if (targets.isEmpty()) return
        val baseDir = repository.baseDir() ?: return
        backgroundJobs.track(scope.launch {
            val results = readAction {
                targets.mapValues { (path, records) ->
                    val lines = readLines(baseDir.findFileByRelativePath(path))
                    records.map { (record, scope) ->
                        Revalidation(record.id, scope, lost = lines == null || AnchorResolver.resolve(lines, record.anchor) == null)
                    }
                }
            }
            withContext(Dispatchers.EDT) {
                val stillClosed = results.keys - documents.values.mapTo(HashSet()) { it.path }
                for (path in stillClosed) {
                    results.getValue(path).forEach { (id, scope, lost) -> repository.setLost(id, scope, lost) }
                }
            }
        })
    }

    /** 열려 있지 않은 파일의 배치 하나를 확인한 결과. */
    private data class Revalidation(val id: String, val scope: StickerScope, val lost: Boolean)

    /**
     * 읽기 작업 안에서 부른다. 읽기 오류(IOException)만 잡는다.
     * 모든 예외를 잡으면 읽기 작업의 취소 예외까지 삼켜, 다시 시작해야 할 확인이 "파일 없음"으로 끝난다.
     */
    private fun readLines(file: VirtualFile?): List<CharSequence>? {
        if (file == null || !file.isValidatable()) return null
        val text = FileDocumentManager.getInstance().getCachedDocument(file)?.immutableCharSequence
            ?: try {
                VfsUtilCore.loadText(file)
            } catch (_: IOException) {
                return null
            }
        return text.lines()
    }

    /** 백그라운드에서 내용을 읽어 확인할 파일인지. 너무 큰 파일은 파일을 열 때 확인한다. */
    private fun VirtualFile.isValidatable() = isValid && !isDirectory && length <= MAX_VALIDATED_FILE_BYTES

    /** 플러그인보다 먼저 열린 에디터에도 스티커를 붙인다 (시작 시, 동적 설치 시). */
    fun attachExistingEditors() {
        EditorFactory.getInstance().allEditors.filter { it.project == project }.forEach(::editorCreated)
    }

    @TestOnly
    fun hasBackgroundWorkForTests(): Boolean = backgroundJobs.hasActive()

    private fun syncAllAnchors() = documents.keys.forEach(::syncAnchors)

    private fun syncAnchors(document: Document) {
        val open = documents[document] ?: return
        open.placements.forEach { repository.put(toRecord(document, open.path, it), it.scope) }
    }

    private fun toRecord(document: Document, path: String, placement: StickerPlacement): PlacementRecord {
        val marker = placement.marker
        val previous = repository.placement(placement.id, placement.scope)
        val anchor = if (marker.isValid && document.lineCount > 0) {
            val offset = marker.startOffset
            val line = document.getLineNumber(offset)
            AnchorResolver.create(document.lineCount, line, offset - document.getLineStartOffset(line)) {
                lineRange(document, it).subSequence(document.immutableCharSequence)
            }
        } else {
            previous?.anchor
        }
        return PlacementRecord(
            id = placement.id,
            imageId = placement.imageId,
            path = path,
            anchor = anchor ?: AnchorResolver.create(listOf(""), 0, 0),
            dx = placement.dx,
            dy = placement.dy,
            width = placement.width,
            height = placement.height,
            baseLineHeight = placement.baseLineHeight,
            z = placement.z,
            lost = !marker.isValid,
        )
    }

    private fun lineRange(document: Document, line: Int) =
        TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))

    // ---- 조회 ----

    fun placementsOf(document: Document): List<StickerPlacement> = documents[document]?.placements.orEmpty()

    fun imageRecordOf(placement: StickerPlacement): ImageRecord? = repository.image(placement.imageId)

    /** 이미지가 아직 읽히지 않았으면 읽기를 시작하고 null을 돌려준다. */
    fun imageOf(placement: StickerPlacement): BufferedImage? = imageRecordOf(placement)?.let(imageCache::get)

    // ---- 변경 ----

    private fun nextZ(): Long {
        zCounter = max(zCounter, repository.maxZ()) + 1
        return zCounter
    }

    fun add(document: Document, placement: StickerPlacement) {
        val open = documents[document] ?: return
        placement.z = nextZ()
        open.placements += placement
        updated(document, placement)
    }

    /**
     * 배치를 지운다. 보이는 쪽 기록만 지운다.
     * 개인 복사본을 지우면 남아 있던 공유 기록이 다시 보인다. 공유 기록은 팀원의 스티커이므로 지우지 않는다.
     */
    fun remove(document: Document, placement: StickerPlacement) {
        val open = documents[document] ?: return
        if (!open.placements.remove(placement)) return
        placement.marker.dispose()
        repository.remove(placement.id, placement.scope)
        if (placement.scope == StickerScope.PERSONAL) {
            repository.placement(placement.id, StickerScope.SHARED)?.let { shared ->
                materializeRecord(document, open, linesOf(document), shared, StickerScope.SHARED)
            }
        }
        changed(document)
    }

    fun bringToFront(document: Document, placement: StickerPlacement) {
        placement.z = nextZ()
        updated(document, placement)
    }

    fun sendToBack(document: Document, placement: StickerPlacement) {
        placement.z = placementsOf(document).minOf { it.z } - 1
        updated(document, placement)
    }

    /**
     * 공유/개인을 바꾼다.
     * 공유에서 개인으로 옮기면 개인에 복사하고 공유 기록은 남긴다. 개인에서 공유로 옮기면 공유에 덮어쓰고 개인 기록을 지운다.
     */
    fun setScope(document: Document, placement: StickerPlacement, scope: StickerScope) {
        val open = documents[document] ?: return
        if (placement.scope == scope) return
        val previous = placement.scope
        placement.scope = scope
        repository.put(toRecord(document, open.path, placement), scope)
        if (previous == StickerScope.PERSONAL) repository.remove(placement.id, StickerScope.PERSONAL)
        changed(document)
    }

    /** 배치 하나가 바뀌었다. 기록에 반영하고 같은 문서를 연 모든 에디터를 갱신한다. */
    fun updated(document: Document, placement: StickerPlacement) {
        val open = documents[document] ?: return
        repository.put(toRecord(document, open.path, placement), placement.scope)
        changed(document)
    }

    /** 같은 문서를 연 모든 에디터의 위치를 다시 계산한다. */
    fun changed(document: Document) {
        controllers.values.filter { it.editor.document == document }.forEach { it.relayoutNow() }
    }

    /** 이미지 읽기가 끝날 때 부른다 (Tool Window 썸네일). */
    fun addImageLoadedListener(parent: Disposable, listener: (String) -> Unit) {
        imageListeners += listener
        Disposer.register(parent) { imageListeners -= listener }
    }

    private fun repaintImage(imageId: String) {
        controllers.values.forEach { it.imageLoaded(imageId) }
        imageListeners.forEach { it(imageId) }
    }

    // ---- Tool Window 작업 ----

    /**
     * 이미지를 에디터 좌표 [point]에 놓는다. 크기는 원본 1:1을 범위 안으로 맞춘 값, 공유/개인은 툴바 토글을 따른다.
     * 일반 텍스트 에디터가 아니면 아무 일도 하지 않는다.
     */
    fun placeImage(editor: Editor, image: ImageRecord, point: Point): StickerPlacement? {
        val controller = controllers[editor] ?: return null
        if (!documents.containsKey(editor.document)) return null
        val anchoring = controller.anchorAt(point)
        val (width, height) = StickerGeometry.initialSize(image.width, image.height)
        // 표시를 끈 상태에서 놓으면 놓은 스티커가 보이지 않으므로 다시 켠다.
        stickersVisible = true
        val placement = StickerPlacement(
            id = UUID.randomUUID().toString(),
            imageId = image.id,
            scope = settings.newPlacementScope,
            marker = editor.document.createRangeMarker(anchoring.offset, anchoring.offset),
            dx = anchoring.dx,
            dy = anchoring.dy,
            width = width,
            height = height,
            baseLineHeight = editor.lineHeight,
        )
        add(editor.document, placement)
        return placement
    }

    /** 이미지를 현재 에디터의 캐럿 위치에 놓는다 (Tool Window 더블클릭). */
    fun placeImageAtCaret(editor: Editor, image: ImageRecord): StickerPlacement? =
        placeImage(editor, image, editor.visualPositionToXY(editor.caretModel.visualPosition))

    /** 이미지와 그 이미지를 쓰는 모든 배치를 지운다. 열린 에디터에서도 바로 사라진다. */
    fun deleteImages(imageIds: Set<String>) = finishImageDeletion(imageIds) { repository.deleteImages(imageIds) }

    /** 폴더와 하위 폴더, 그 안의 이미지와 배치를 지운다. */
    fun deleteFolder(folderId: String) =
        finishImageDeletion(repository.imagesIn(repository.folderSubtree(folderId))) { repository.deleteFolder(folderId) }

    private fun finishImageDeletion(imageIds: Set<String>, delete: () -> List<ImageRecord>) {
        for ((document, open) in documents) {
            val removed = open.placements.filter { it.imageId in imageIds }
            if (removed.isEmpty()) continue
            removed.forEach { it.marker.dispose() }
            open.placements.removeAll(removed.toSet())
            changed(document)
        }
        val records = delete()
        records.forEach { imageCache.remove(it.id) }
        // 저장 파일에서 기록을 먼저 지운 뒤 이미지 파일을 지운다. 그 사이에 멈추면 남은 파일은 다음 읽기 때 정리된다.
        repository.flushNow()
        repository.deleteImageFiles(records)
    }

    /** "위치 잃음" 배치를 지운다. */
    fun removeLostPlacements(): StickerRepository.Usage {
        // 다시 만들기 전에 열린 문서의 현재 앵커를 기록에 반영해 둔다.
        syncAllAnchors()
        val removed = repository.removeLostPlacements()
        // 지운 개인 복사본 뒤에 공유 기록이 있으면, 열린 문서에서는 다시 찾아 보여준다.
        documents.keys.toList().forEach(::rematerialize)
        return removed
    }

    override fun dispose() {
        controllers.values.toList().forEach(Disposer::dispose)
        controllers.clear()
        syncAllAnchors()
        documents.values.flatMap { it.placements }.forEach { it.marker.dispose() }
        documents.clear()
        repository.flushNow()
    }

    private companion object {
        /** 이보다 큰 파일은 백그라운드 확인을 건너뛴다. 파일을 열 때 다시 찾는다. */
        const val MAX_VALIDATED_FILE_BYTES = 10L * 1024 * 1024
    }
}
