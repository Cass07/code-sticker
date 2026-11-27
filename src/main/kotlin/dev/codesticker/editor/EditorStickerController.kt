package dev.codesticker.editor

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonShortcuts
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.event.SelectionEvent
import com.intellij.openapi.editor.event.SelectionListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.SoftWrapChangeListener
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.ContextMenuPopupHandler
import com.intellij.openapi.project.DumbAwareAction
import dev.codesticker.store.StickerScope
import org.jetbrains.annotations.TestOnly
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.image.BufferedImage
import java.beans.PropertyChangeListener
import kotlin.math.max

/**
 * 에디터 하나의 스티커 표시와 편집 모드를 담당한다.
 *
 * - 스티커는 에디터 콘텐츠 위에 겹친 [StickerLayer] 하나가 모두 그린다. 레이어가 콘텐츠의 자식이라
 *   스크롤할 때는 위치를 다시 계산하지 않는다.
 * - 위치는 문서·접기·소프트 랩·inlay·글꼴 변경 이벤트가 있을 때만 다시 계산하고, 한 번의 EDT 작업으로 합친다.
 * - 스티커가 없는 문서에서는 레이어를 붙이지 않고 이벤트가 와도 아무 작업도 예약하지 않는다.
 * - 편집 모드가 꺼져 있으면 마우스 이벤트는 모두 에디터로 간다. 스티커 위 우클릭은 popup handler가 가로챈다.
 * - 스티커 아래 텍스트에 마우스를 올리거나, 캐럿·선택 영역이 스티커와 겹치면 그 스티커를 흐리게 그린다.
 *   편집 모드에서는 흐리게 하지 않는다.
 * - 스티커 표시를 끄면 레이어를 떼고 위치도 계산하지 않는다.
 */
class EditorStickerController(val editor: EditorEx, private val service: StickerEditorService) : Disposable {
    var editMode = false
        private set

    private val layer = StickerLayer(this)
    private val bounds = HashMap<StickerPlacement, Rectangle>()
    /** 아래 텍스트를 보여 주려고 흐리게 그리는 스티커. */
    private val revealed = HashSet<StickerPlacement>()
    /** 콘텐츠 좌표의 마우스 위치. 에디터 밖이면 null. */
    private var mousePoint: Point? = null
    private var relayoutPending = false
    private var disposed = false
    private var layerAttached = false

    /** 측정용: 위치를 다시 계산한 횟수. */
    @get:TestOnly
    internal var relayoutCount = 0
        private set

    private val popupHandler = object : ContextMenuPopupHandler() {
        override fun getActionGroup(event: EditorMouseEvent): ActionGroup? {
            val hit = hitTest(event.mouseEvent.point) ?: return null
            return StickerMenu.create(this@EditorStickerController, hit)
        }
    }

    private val contentResizeListener = object : ComponentAdapter() {
        override fun componentResized(e: ComponentEvent) {
            syncLayerSize()
            // 글꼴·색 구성표 변경은 PROP_FONT_SIZE 없이 줄 높이만 바꿀 수 있다. 이때 콘텐츠 크기도 바뀐다.
            scheduleRelayout()
        }
    }

    val document get() = editor.document

    fun attach() {
        editor.contentComponent.addComponentListener(contentResizeListener)

        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = scheduleRelayout()
        }, this)
        editor.foldingModel.addListener(object : FoldingListener {
            override fun onFoldProcessingEnd() = scheduleRelayout()
        }, this)
        editor.softWrapModel.addSoftWrapChangeListener(object : SoftWrapChangeListener {
            override fun softWrapsChanged() = scheduleRelayout()
            override fun recalculationEnds() = scheduleRelayout()
        })
        editor.inlayModel.addListener(object : InlayModel.Listener {
            override fun onAdded(inlay: Inlay<*>) = scheduleRelayout()
            override fun onRemoved(inlay: Inlay<*>) = scheduleRelayout()
            override fun onUpdated(inlay: Inlay<*>, changeFlags: Int) = scheduleRelayout()
        }, this)
        editor.addPropertyChangeListener(PropertyChangeListener { event ->
            if (event.propertyName == EditorEx.PROP_FONT_SIZE || event.propertyName == EditorEx.PROP_FONT_SIZE_2D) {
                scheduleRelayout()
            }
        }, this)
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(EditorColorsManager.TOPIC, EditorColorsListener { scheduleRelayout() })

        editor.caretModel.addCaretListener(object : CaretListener {
            override fun caretPositionChanged(event: CaretEvent) = updateReveal()
            override fun caretAdded(event: CaretEvent) = updateReveal()
            override fun caretRemoved(event: CaretEvent) = updateReveal()
        }, this)
        editor.selectionModel.addSelectionListener(object : SelectionListener {
            override fun selectionChanged(e: SelectionEvent) = updateReveal()
        }, this)
        editor.addEditorMouseMotionListener(object : EditorMouseMotionListener {
            override fun mouseMoved(e: EditorMouseEvent) = mouseMovedTo(e.mouseEvent.point)
            override fun mouseDragged(e: EditorMouseEvent) = mouseMovedTo(e.mouseEvent.point)
        }, this)
        editor.addEditorMouseListener(object : EditorMouseListener {
            override fun mouseExited(e: EditorMouseEvent) = mouseMovedTo(null)
        }, this)

        editor.installPopupHandler(popupHandler)
        registerEscape()
        relayoutNow()
    }

    private fun registerEscape() {
        object : DumbAwareAction() {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = editMode
            }

            override fun actionPerformed(e: AnActionEvent) = escapePressed()
        }.registerCustomShortcutSet(CommonShortcuts.ESCAPE, editor.contentComponent, this)
    }

    /** 편집 모드의 ESC: 드래그 중이면 드래그만 취소하고, 아니면 편집 모드를 끈다. */
    internal fun escapePressed() {
        if (!layer.cancelDrag()) setEditMode(false)
    }

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        if (enabled && !service.stickersVisible) return
        if (!enabled) layer.cancelDrag()
        editMode = enabled
        layer.editModeChanged()
        updateReveal()
    }

    // ---- 아래 텍스트 보여 주기 ----

    internal fun isRevealed(placement: StickerPlacement) = placement in revealed

    /** 에디터 위의 마우스 위치가 바뀌었다. 콘텐츠 좌표이며 null이면 에디터 밖이다. */
    internal fun mouseMovedTo(point: Point?) {
        if (point == mousePoint) return
        mousePoint = point?.let(::Point)
        updateReveal()
    }

    /** 흐리게 그릴 스티커를 다시 정하고, 바뀐 스티커만 다시 그린다. 스티커가 없으면 아무 일도 하지 않는다. */
    private fun updateReveal() {
        if (bounds.isEmpty() && revealed.isEmpty()) return
        val next = if (editMode) emptySet() else revealTargets()
        for ((placement, rect) in bounds) {
            if ((placement in next) != (placement in revealed)) layer.repaintSticker(rect)
        }
        revealed.clear()
        revealed += next
    }

    private fun revealTargets(): Set<StickerPlacement> {
        val areas = ArrayList<Rectangle>()
        mousePoint?.let { areas += Rectangle(it.x, it.y, 1, 1) }
        val lineHeight = editor.lineHeight
        for (caret in editor.caretModel.allCarets) {
            val xy = editor.visualPositionToXY(caret.visualPosition)
            areas += Rectangle(xy.x, xy.y, 1, lineHeight)
            if (caret.hasSelection()) {
                selectionAreas(
                    editor.visualPositionToXY(caret.selectionStartPosition),
                    editor.visualPositionToXY(caret.selectionEndPosition),
                    lineHeight,
                ).forEach(areas::add)
            }
        }
        return bounds.entries.filter { (_, rect) -> areas.any(rect::intersects) }.mapTo(HashSet()) { it.key }
    }

    /** 선택 영역을 화면의 사각형으로: 첫 줄은 시작점부터 끝까지, 가운데 줄은 전체, 마지막 줄은 끝점까지. */
    private fun selectionAreas(start: Point, end: Point, lineHeight: Int): List<Rectangle> {
        if (start.y == end.y) return listOf(Rectangle(start.x, start.y, max(1, end.x - start.x), lineHeight))
        val wide = Int.MAX_VALUE / 2
        return listOf(
            Rectangle(start.x, start.y, wide, lineHeight),
            Rectangle(0, start.y + lineHeight, wide, end.y - start.y - lineHeight),
            Rectangle(0, end.y, max(1, end.x), lineHeight),
        )
    }

    private fun syncLayerSize() {
        if (!layerAttached) return
        val content = editor.contentComponent
        layer.setBounds(0, 0, content.width, content.height)
    }

    /** 스티커가 생기면 레이어를 콘텐츠 위에 붙인다. */
    private fun attachLayer() {
        if (layerAttached) return
        val content = editor.contentComponent
        content.add(layer)
        content.setComponentZOrder(layer, 0)
        layerAttached = true
        syncLayerSize()
    }

    /** 스티커가 모두 사라지면 레이어를 떼어 에디터 그리기에 끼어들지 않게 한다. */
    private fun detachLayer() {
        if (!layerAttached) return
        layerAttached = false
        val content = editor.contentComponent
        content.remove(layer)
        content.repaint(layer.bounds)
    }

    // ---- 위치 계산 ----

    private fun scheduleRelayout() {
        if (relayoutPending || disposed) return
        // 스티커가 없는 문서, 또는 스티커 표시를 끈 상태의 편집·스크롤에는 아무 작업도 하지 않는다.
        if (bounds.isEmpty() && (!service.stickersVisible || service.placementsOf(editor.document).isEmpty())) return
        relayoutPending = true
        ApplicationManager.getApplication().invokeLater({
            relayoutPending = false
            relayoutNow()
        }, { disposed || editor.isDisposed })
    }

    /** 이 에디터의 스티커 위치를 다시 계산하고, 바뀐 영역만 다시 그린다. */
    fun relayoutNow() {
        if (disposed || editor.isDisposed) return
        relayoutCount++
        val current = service.placementsOf(editor.document)
        val stale = bounds.keys - current.toSet()
        for (placement in stale) bounds.remove(placement)?.let(layer::repaintSticker)
        if (current.isEmpty() || !service.stickersVisible) {
            // 마지막 스티커가 사라지거나 표시를 끄면, 보이는 것 없이 편집 모드만 남지 않게 끈다.
            bounds.values.forEach(layer::repaintSticker)
            bounds.clear()
            revealed.clear()
            setEditMode(false)
            detachLayer()
            return
        }
        attachLayer()

        val cell = EditorCell(editor.lineHeight, EditorUtil.getPlainSpaceWidth(editor))
        for (placement in current) {
            val new = computeBounds(placement, cell)
            val old = bounds[placement]
            if (new == old) continue
            old?.let(layer::repaintSticker)
            if (new == null) bounds.remove(placement) else {
                bounds[placement] = new
                layer.repaintSticker(new)
            }
        }
        revealed.retainAll(bounds.keys)
        updateReveal()
    }

    private fun computeBounds(placement: StickerPlacement, cell: EditorCell): Rectangle? {
        val marker = placement.marker
        if (!marker.isValid) return null
        val offset = marker.startOffset
        // 앵커가 접힌 영역 안이면 숨긴다. 접힌 영역의 시작 위치는 보이므로 제외한다.
        val fold = editor.foldingModel.getCollapsedRegionAtOffset(offset)
        if (fold != null && offset > fold.startOffset) return null
        return StickerGeometry.bounds(
            editor.offsetToXY(offset), cell,
            placement.dx, placement.dy, placement.width, placement.height, placement.baseLineHeight,
        )
    }

    /** 화면에 놓인 스티커와 그 에디터 좌표 영역. */
    internal data class VisibleSticker(val placement: StickerPlacement, val bounds: Rectangle)

    /** 그릴 스티커를 아래에서 위 순서로 돌려준다. */
    internal fun visibleStickers(): List<VisibleSticker> =
        bounds.entries.sortedBy { it.key.z }.map { VisibleSticker(it.key, it.value) }

    internal fun boundsOf(placement: StickerPlacement): Rectangle? = bounds[placement]

    /** 점 아래에서 가장 위에 있는 스티커. */
    fun hitTest(point: Point): StickerPlacement? =
        bounds.entries.filter { it.value.contains(point) }.maxByOrNull { it.key.z }?.key

    // ---- 배치와 편집 ----

    /**
     * 에디터 좌표의 한 점을 앵커와 상대 좌표로 바꾼다.
     * 줄 끝보다 오른쪽이면 줄 끝 문자를 앵커로 삼고, 접힌 영역 안이면 접힌 영역의 시작을 앵커로 삼는다.
     */
    fun anchorAt(point: Point): Anchoring {
        val clamped = Point(max(0, point.x), max(0, point.y))
        var offset = editor.logicalPositionToOffset(editor.xyToLogicalPosition(clamped))
        editor.foldingModel.getCollapsedRegionAtOffset(offset)?.let { offset = it.startOffset }
        val xy = editor.offsetToXY(offset)
        return Anchoring(
            offset = offset,
            dx = (point.x - xy.x).toDouble() / EditorUtil.getPlainSpaceWidth(editor),
            dy = (point.y - xy.y).toDouble() / editor.lineHeight,
        )
    }

    data class Anchoring(val offset: Int, val dx: Double, val dy: Double)

    /**
     * 드래그 중: 앵커는 그대로 두고 상대 좌표만 바꾼다.
     * 에디터 왼쪽·위쪽 밖으로는 나가지 않게 해, 다시 잡을 수 없는 스티커가 생기지 않게 한다.
     */
    internal fun moveTo(placement: StickerPlacement, topLeft: Point) {
        val marker = placement.marker
        if (!marker.isValid) return
        val xy = editor.offsetToXY(marker.startOffset)
        placement.dx = (max(0, topLeft.x) - xy.x).toDouble() / EditorUtil.getPlainSpaceWidth(editor)
        placement.dy = (max(0, topLeft.y) - xy.y).toDouble() / editor.lineHeight
        service.updated(editor.document, placement)
    }

    /** 드래그를 시작할 때의 상태. ESC로 취소하면 되돌린다. */
    internal class DragSnapshot(val dx: Double, val dy: Double, val width: Int, val height: Int)

    internal fun snapshot(placement: StickerPlacement) =
        DragSnapshot(placement.dx, placement.dy, placement.width, placement.height)

    internal fun restore(placement: StickerPlacement, snapshot: DragSnapshot) {
        placement.dx = snapshot.dx
        placement.dy = snapshot.dy
        placement.width = snapshot.width
        placement.height = snapshot.height
        service.updated(editor.document, placement)
    }

    /**
     * 오른쪽 아래 핸들로 크기 조절: 핸들을 [corner]까지 끌었을 때의 크기. 가로와 세로 중 더 많이 끈 쪽을 따르고
     * 원본 비율을 유지한다.
     */
    internal fun resizeToCorner(placement: StickerPlacement, origin: Point, corner: Point) {
        val record = service.imageRecordOf(placement)
        val aspect = (record?.width ?: placement.width).toDouble() / (record?.height ?: placement.height)
        resizeTo(placement, StickerGeometry.widthForCorner(origin, corner, aspect))
    }

    /** 드래그가 끝나면 새 위치의 줄로 앵커를 옮긴다. */
    internal fun reanchor(placement: StickerPlacement) {
        val topLeft = bounds[placement]?.location ?: return
        val anchoring = anchorAt(topLeft)
        placement.marker.dispose()
        placement.marker = editor.document.createRangeMarker(anchoring.offset, anchoring.offset)
        placement.dx = anchoring.dx
        placement.dy = anchoring.dy
        service.updated(editor.document, placement)
    }

    /** 크기 조절: 비율을 유지해 화면 너비를 [displayWidth]에 맞춘다. */
    internal fun resizeTo(placement: StickerPlacement, displayWidth: Int) {
        val scale = editor.lineHeight.toDouble() / max(1, placement.baseLineHeight)
        // 비율은 원본 이미지 기준이다. 이미지 정보가 없으면 현재 크기의 비율을 쓴다.
        val record = service.imageRecordOf(placement)
        val (width, height) = StickerGeometry.resize(
            record?.width ?: placement.width, record?.height ?: placement.height, displayWidth / scale,
        )
        if (width == placement.width && height == placement.height) return
        placement.width = width
        placement.height = height
        service.updated(editor.document, placement)
    }

    fun bringToFront(placement: StickerPlacement) = service.bringToFront(editor.document, placement)
    fun sendToBack(placement: StickerPlacement) = service.sendToBack(editor.document, placement)
    fun delete(placement: StickerPlacement) = service.remove(editor.document, placement)
    fun setScope(placement: StickerPlacement, scope: StickerScope) = service.setScope(editor.document, placement, scope)

    internal fun imageOf(placement: StickerPlacement): BufferedImage? = service.imageOf(placement)

    /** 이미지 읽기가 끝나면 그 이미지를 쓰는 스티커 영역만 다시 그린다. */
    internal fun imageLoaded(imageId: String) {
        bounds.forEach { (placement, rect) -> if (placement.imageId == imageId) layer.repaintSticker(rect) }
    }

    /** 캐시에서 해제된 이미지의 축소본도 버린다. 다시 그릴 때 다시 읽는다. */
    internal fun imageReleased(imageIds: Set<String>) = layer.dropScaled(imageIds)

    @TestOnly
    internal fun isLayerAttachedForTests() = layerAttached

    internal fun showPopup(placement: StickerPlacement, point: Point) {
        val menu = ActionManager.getInstance().createActionPopupMenu("CodeSticker", StickerMenu.create(this, placement))
        menu.setTargetComponent(editor.contentComponent)
        menu.component.show(layer, point.x, point.y)
    }

    override fun dispose() {
        disposed = true
        editor.uninstallPopupHandler(popupHandler)
        editor.contentComponent.removeComponentListener(contentResizeListener)
        detachLayer()
        bounds.clear()
        revealed.clear()
    }
}
