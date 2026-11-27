package dev.codesticker.editor

import com.intellij.openapi.editor.ex.EditorEx
import dev.codesticker.StickerTestBase
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseEvent
import javax.swing.JComponent

/** 편집 모드의 마우스 조작. 레이어에 실제 마우스 이벤트를 보낸다. */
class StickerEditModeTest : StickerTestBase() {
    private lateinit var editor: EditorEx
    private lateinit var controller: EditorStickerController

    override fun setUp() {
        super.setUp()
        editor = openEditor()
        controller = checkNotNull(service.controllerOf(editor))
    }

    private fun layer() = editor.contentComponent.components.single { it is StickerLayer } as JComponent

    private fun bounds(placement: StickerPlacement): Rectangle = checkNotNull(controller.boundsOf(placement))

    private fun mouse(id: Int, point: Point, button: Int = MouseEvent.BUTTON1) {
        val modifiers = if (id == MouseEvent.MOUSE_DRAGGED) MouseEvent.BUTTON1_DOWN_MASK else 0
        layer().dispatchEvent(MouseEvent(layer(), id, System.currentTimeMillis(), modifiers, point.x, point.y, 1, false, button))
    }

    private fun drag(from: Point, vararg path: Point, release: Boolean = true) {
        mouse(MouseEvent.MOUSE_PRESSED, from)
        path.forEach { mouse(MouseEvent.MOUSE_DRAGGED, it) }
        if (release) mouse(MouseEvent.MOUSE_RELEASED, path.lastOrNull() ?: from)
    }

    private fun center(rect: Rectangle) = Point(rect.x + rect.width / 3, rect.y + rect.height / 3)
    private fun handle(rect: Rectangle) = Point(rect.x + rect.width - 2, rect.y + rect.height - 2)

    fun testDragMovesAndReanchors() {
        val placement = place(editor, 5, image = addImage(60, 40))
        controller.setEditMode(true)
        val start = bounds(placement)
        val from = center(start)
        val lines = 3 * editor.lineHeight
        drag(from, Point(from.x + 5, from.y + lines / 2), Point(from.x + 10, from.y + lines))

        assertEquals(start.y + lines, bounds(placement).y)
        assertEquals(start.x + 10, bounds(placement).x)
        assertEquals(8, editor.document.getLineNumber(placement.marker.startOffset))
    }

    fun testDragCannotLeaveTheTopLeftOfTheEditor() {
        val placement = place(editor, 5, image = addImage(60, 40))
        controller.setEditMode(true)
        val from = center(bounds(placement))
        drag(from, Point(from.x - 5000, from.y - 5000))
        assertEquals(0, bounds(placement).x)
        assertEquals(0, bounds(placement).y)
    }

    fun testHandleResizesKeepingRatioAlsoWhenDraggingDown() {
        val placement = place(editor, 5, image = addImage(60, 40))
        controller.setEditMode(true)
        val start = handle(bounds(placement))
        // 세로로만 40 끌면 높이가 80, 비율 3:2로 너비 120
        drag(start, Point(start.x, start.y + 40))
        assertEquals(120, placement.width)
        assertEquals(80, placement.height)
        assertEquals(5, editor.document.getLineNumber(placement.marker.startOffset))
    }

    fun testResizeIsLimited() {
        val placement = place(editor, 5, image = addImage(60, 40))
        controller.setEditMode(true)
        val start = handle(bounds(placement))
        drag(start, Point(start.x + 5000, start.y + 5000))
        assertEquals(300, placement.width)
        drag(handle(bounds(placement)), Point(bounds(placement).x - 100, bounds(placement).y - 100))
        assertEquals(10, placement.height)
    }

    fun testEscapeDuringDragRestoresAndKeepsEditMode() {
        val placement = place(editor, 5, image = addImage(60, 40))
        controller.setEditMode(true)
        val start = bounds(placement)
        val from = center(start)
        drag(from, Point(from.x + 50, from.y + 50), release = false)
        assertFalse(start == bounds(placement))

        controller.escapePressed()
        assertEquals(start, bounds(placement))
        assertTrue(controller.editMode)
        // 놓아도 다시 움직이지 않는다.
        mouse(MouseEvent.MOUSE_RELEASED, Point(from.x + 50, from.y + 50))
        assertEquals(start, bounds(placement))

        controller.escapePressed()
        assertFalse(controller.editMode)
    }

    fun testClickWithoutMovingDoesNotReanchor() {
        val placement = place(editor, 5, image = addImage(60, 40))
        controller.setEditMode(true)
        val marker = placement.marker
        val point = center(bounds(placement))
        drag(point)
        assertSame(marker, placement.marker)
    }

    fun testDeletingTheLastStickerTurnsEditModeOff() {
        val first = place(editor, 5, image = addImage(60, 40), id = "a")
        val second = place(editor, 9, image = addImage(60, 40), id = "b")
        controller.setEditMode(true)
        controller.delete(first)
        assertTrue(controller.editMode)
        controller.delete(second)
        assertFalse(controller.editMode)
    }

    fun testEditModeIsPerEditor() {
        place(editor, 5)
        val other = openEditor()
        controller.setEditMode(true)
        assertFalse(checkNotNull(service.controllerOf(other)).editMode)
    }

    fun testOverlappingStickersPickTheTopOne() {
        val bottom = place(editor, 5, image = addImage(60, 40), id = "bottom")
        val top = place(editor, 5, image = addImage(60, 40), id = "top")
        controller.setEditMode(true)
        val point = center(bounds(top))
        assertSame(top, controller.hitTest(point))
        controller.bringToFront(bottom)
        assertSame(bottom, controller.hitTest(point))
    }
}
