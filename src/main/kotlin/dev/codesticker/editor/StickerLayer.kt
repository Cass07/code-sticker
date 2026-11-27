package dev.codesticker.editor

import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.ui.JBColor
import com.intellij.ui.scale.JBUIScale
import dev.codesticker.image.ImageScaling
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.JComponent
import kotlin.math.ceil

/**
 * 에디터 콘텐츠 전체를 덮는 투명 레이어. 화면에 보이는 스티커만 그린다.
 *
 * [contains]는 편집 모드에서 스티커 위일 때만 true를 돌려준다. 따라서 편집 모드가 꺼져 있거나
 * 스티커 밖이면 Swing이 마우스 이벤트를 아래의 에디터로 보낸다.
 * 마우스 휠 리스너는 두지 않으므로 스티커 위에서도 휠 스크롤은 에디터로 간다.
 */
internal class StickerLayer(private val controller: EditorStickerController) : JComponent() {
    private val handleSize get() = JBUIScale.scale(8)
    private val scaledCache = HashMap<StickerPlacement, CachedImage>()

    private class CachedImage(val source: BufferedImage, val width: Int, val height: Int, val image: BufferedImage)

    private val mouse = EditMouseHandler()

    /** 그리기 오류를 이미 기록했는지. 같은 오류를 매 프레임 기록하지 않는다. */
    private var paintFailed = false

    init {
        isOpaque = false
        isFocusable = false
        addMouseListener(mouse)
        addMouseMotionListener(mouse)
    }

    override fun contains(x: Int, y: Int): Boolean =
        controller.editMode && controller.hitTest(Point(x, y)) != null

    /** 진행 중인 드래그를 취소하고 원래 위치·크기로 되돌린다. 드래그 중이 아니었으면 false. */
    fun cancelDrag(): Boolean = mouse.cancel()

    fun editModeChanged() {
        cursor = Cursor.getDefaultCursor()
        controller.visibleStickers().forEach { repaintSticker(it.bounds) }
    }

    fun dropScaled(imageIds: Set<String>) {
        scaledCache.keys.removeIf { it.imageId in imageIds }
    }

    /** 스티커 영역(테두리 포함)만 다시 그린다. */
    fun repaintSticker(rect: Rectangle) {
        val margin = JBUIScale.scale(2)
        repaint(rect.x - margin, rect.y - margin, rect.width + margin * 2, rect.height + margin * 2)
    }

    override fun paintComponent(graphics: Graphics) {
        // 스티커 그리기에서 생긴 오류가 에디터 그리기를 깨뜨리지 않게 한다. 같은 오류를 반복해 기록하지 않는다.
        // 취소 같은 제어 흐름 예외는 오류가 아니므로 잡지 않고 그대로 던진다(기록하면 IDE가 오류로 보고한다).
        try {
            paintStickers(graphics)
        } catch (e: Exception) {
            if (e is ControlFlowException) throw e
            if (!paintFailed) {
                paintFailed = true
                thisLogger().warn("Could not paint stickers", e)
            }
        }
    }

    private fun paintStickers(graphics: Graphics) {
        val clip = graphics.clipBounds ?: Rectangle(0, 0, width, height)
        val stickers = controller.visibleStickers()
        scaledCache.keys.retainAll(stickers.mapTo(HashSet()) { it.placement })
        val g = graphics.create() as Graphics2D
        try {
            val deviceScale = g.transform.scaleX
            for ((placement, rect) in stickers) {
                if (!rect.intersects(clip)) continue
                // 이미지가 아직 읽히지 않았으면 읽기가 끝난 뒤 다시 그린다.
                val source = controller.imageOf(placement)
                if (source != null) {
                    // 아래 텍스트를 보여 줄 때는 아주 흐리게 그린다.
                    g.composite = if (controller.isRevealed(placement)) REVEALED_COMPOSITE else AlphaComposite.SrcOver
                    g.drawImage(scaled(placement, source, rect, deviceScale), rect.x, rect.y, rect.width, rect.height, null)
                    g.composite = AlphaComposite.SrcOver
                }
                if (controller.editMode) paintEditDecoration(g, rect)
            }
        } finally {
            g.dispose()
        }
    }

    /** 화면 크기에 맞춘 축소본을 캐시해, 다시 그릴 때마다 원본을 축소하지 않는다. */
    private fun scaled(placement: StickerPlacement, source: BufferedImage, rect: Rectangle, deviceScale: Double): BufferedImage {
        val width = ceil(rect.width * deviceScale).toInt().coerceAtLeast(1)
        val height = ceil(rect.height * deviceScale).toInt().coerceAtLeast(1)
        scaledCache[placement]?.let { if (it.source === source && it.width == width && it.height == height) return it.image }
        val image = ImageScaling.scale(source, width, height)
        scaledCache[placement] = CachedImage(source, width, height, image)
        return image
    }

    private fun paintEditDecoration(g: Graphics2D, rect: Rectangle) {
        val dash = JBUIScale.scale(3).toFloat()
        g.color = EDIT_BORDER
        g.stroke = BasicStroke(JBUIScale.scale(1f), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(dash, dash), 0f)
        g.drawRect(rect.x, rect.y, rect.width - 1, rect.height - 1)
        val handle = handleRect(rect)
        g.fillRect(handle.x, handle.y, handle.width, handle.height)
    }

    private fun handleRect(rect: Rectangle): Rectangle {
        val size = handleSize.coerceAtMost(rect.width).coerceAtMost(rect.height)
        return Rectangle(rect.x + rect.width - size, rect.y + rect.height - size, size, size)
    }

    /** 편집 모드에서 스티커 위의 마우스 이벤트만 여기로 온다. */
    private inner class EditMouseHandler : MouseAdapter() {
        private var target: StickerPlacement? = null
        private var resizing = false
        private var pressPoint = Point()
        private var startBounds = Rectangle()
        private var moved = false
        private var snapshot: EditorStickerController.DragSnapshot? = null

        fun cancel(): Boolean {
            val placement = target ?: return false
            val start = snapshot
            target = null
            snapshot = null
            if (start != null && moved) controller.restore(placement, start)
            cursor = Cursor.getDefaultCursor()
            return true
        }

        override fun mousePressed(e: MouseEvent) {
            if (maybePopup(e)) return
            if (e.button != MouseEvent.BUTTON1) return
            val hit = controller.hitTest(e.point) ?: return
            val rect = controller.boundsOf(hit) ?: return
            target = hit
            resizing = handleRect(rect).contains(e.point)
            pressPoint = e.point
            startBounds = Rectangle(rect)
            snapshot = controller.snapshot(hit)
            moved = false
        }

        override fun mouseDragged(e: MouseEvent) {
            val placement = target ?: return
            moved = true
            if (resizing) {
                // 핸들을 잡은 지점과 스티커 오른쪽 아래의 차이를 유지한다.
                val corner = Point(
                    e.x + (startBounds.x + startBounds.width - pressPoint.x),
                    e.y + (startBounds.y + startBounds.height - pressPoint.y),
                )
                controller.resizeToCorner(placement, startBounds.location, corner)
            } else {
                controller.moveTo(
                    placement,
                    Point(startBounds.x + e.x - pressPoint.x, startBounds.y + e.y - pressPoint.y),
                )
            }
        }

        override fun mouseReleased(e: MouseEvent) {
            val placement = target
            target = null
            snapshot = null
            if (placement != null && moved && !resizing) controller.reanchor(placement)
            maybePopup(e)
        }

        override fun mouseMoved(e: MouseEvent) {
            val hit = controller.hitTest(e.point)
            val rect = hit?.let(controller::boundsOf)
            cursor = when {
                rect == null -> Cursor.getDefaultCursor()
                handleRect(rect).contains(e.point) -> Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR)
                else -> Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            }
        }

        private fun maybePopup(e: MouseEvent): Boolean {
            if (!e.isPopupTrigger) return false
            val hit = controller.hitTest(e.point) ?: return false
            controller.showPopup(hit, e.point)
            return true
        }
    }

    private companion object {
        val EDIT_BORDER = JBColor(0x3574F0, 0x548AF7)

        /** 아래 텍스트를 보여 줄 때의 불투명도: 90% 투명. */
        const val REVEALED_ALPHA = 0.1f
        val REVEALED_COMPOSITE: AlphaComposite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, REVEALED_ALPHA)
    }
}

