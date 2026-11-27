package dev.codesticker.editor

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.ContextMenuPopupHandler
import com.intellij.openapi.editor.impl.EditorImpl
import dev.codesticker.StickerTestBase
import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.JComponent

class EditorStickerControllerTest : StickerTestBase() {
    private lateinit var editor: EditorEx
    private lateinit var controller: EditorStickerController

    override fun setUp() {
        super.setUp()
        editor = openEditor()
        controller = checkNotNull(service.controllerOf(editor)) { "controller should exist for a main editor" }
    }

    fun testOnlyMainEditorsGetStickers() {
        assertNull(service.controllerOf(myFixture.editor))
    }

    private fun place(line: Int, width: Int = 40, height: Int = 20): StickerPlacement =
        place(editor, line, image = addImage(width, height), id = "p$line-${System.nanoTime()}")

    private fun layer(): JComponent =
        editor.contentComponent.components.single { it is StickerLayer } as JComponent

    fun testLayerIsAttachedOnlyWhileThereAreStickers() {
        assertFalse(controller.isLayerAttachedForTests())
        val placement = place(3)
        assertTrue(controller.isLayerAttachedForTests())
        controller.delete(placement)
        assertFalse(controller.isLayerAttachedForTests())
    }

    fun testLayerIsAttachedAboveText() {
        place(3)
        assertEquals(0, editor.contentComponent.getComponentZOrder(layer()))
    }

    fun testBoundsFollowAnchorAndRelativeCoordinates() {
        val placement = place(3)
        val anchorXY = editor.offsetToXY(placement.marker.startOffset)
        val rect = checkNotNull(controller.boundsOf(placement))
        assertEquals(anchorXY.y, rect.y)
        assertTrue(rect.x > anchorXY.x)
        assertEquals(40, rect.width)
    }

    fun testFollowsDocumentChangesAbove() {
        val placement = place(10)
        val before = checkNotNull(controller.boundsOf(placement)).y
        WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(0, "new\nnew\n") }
        flush()
        assertEquals(before + 2 * editor.lineHeight, checkNotNull(controller.boundsOf(placement)).y)
    }

    fun testHiddenInsideCollapsedFoldAndShownAfterExpand() {
        val placement = place(10)
        val document = editor.document
        val start = document.getLineStartOffset(8)
        val end = document.getLineEndOffset(12)
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.addFoldRegion(start, end, "...")!!.isExpanded = false
        }
        flush()
        assertNull(controller.boundsOf(placement))
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions.forEach { it.isExpanded = true }
        }
        flush()
        assertNotNull(controller.boundsOf(placement))
    }

    fun testSizeFollowsFontSize() {
        val placement = place(2)
        val baseHeight = editor.lineHeight
        // Ctrl+휠 확대와 같은 경로 (PROP_FONT_SIZE)
        editor.setFontSize(editor.colorsScheme.editorFontSize * 2)
        flush()
        val expected = Math.round(40 * editor.lineHeight.toDouble() / baseHeight).toInt()
        assertTrue(editor.lineHeight > baseHeight)
        assertEquals(expected, checkNotNull(controller.boundsOf(placement)).width)
    }

    fun testMouseEventsReachLayerOnlyInEditModeOverSticker() {
        val placement = place(5)
        val inside = checkNotNull(controller.boundsOf(placement)).let { Point(it.x + 2, it.y + 2) }
        assertFalse(layer().contains(inside))
        controller.setEditMode(true)
        assertTrue(layer().contains(inside))
        assertFalse(layer().contains(Point(inside.x, inside.y + 10 * editor.lineHeight)))
        controller.setEditMode(false)
        assertFalse(layer().contains(inside))
    }

    fun testPopupHandlerOnlyClaimsRightClicksOnStickers() {
        val placement = place(5)
        val handler = (editor as EditorImpl).popupHandlers.filterIsInstance<ContextMenuPopupHandler>().last()
        val inside = checkNotNull(controller.boundsOf(placement)).let { Point(it.x + 2, it.y + 2) }
        val outside = Point(inside.x, inside.y + 10 * editor.lineHeight)
        assertInstanceOf(handler.getActionGroup(popupEvent(inside)), ActionGroup::class.java)
        assertNull(handler.getActionGroup(popupEvent(outside)))
    }

    fun testDragMoveReanchorsToNewLine() {
        val placement = place(5)
        val start = checkNotNull(controller.boundsOf(placement))
        controller.moveTo(placement, Point(start.x, start.y + 4 * editor.lineHeight))
        controller.reanchor(placement)
        assertEquals(9, editor.document.getLineNumber(placement.marker.startOffset))
        assertEquals(start.y + 4 * editor.lineHeight, checkNotNull(controller.boundsOf(placement)).y)
    }

    fun testResizeKeepsRatioAndLimits() {
        val placement = place(5, width = 40, height = 20)
        controller.resizeTo(placement, 80)
        assertEquals(80, placement.width)
        assertEquals(40, placement.height)
        controller.resizeTo(placement, 5000)
        assertEquals(300, placement.width)
    }

    fun testZOrderAndDelete() {
        val first = place(5)
        val second = place(5)
        assertTrue(second.z > first.z)
        controller.bringToFront(first)
        assertTrue(first.z > second.z)
        controller.sendToBack(first)
        assertTrue(first.z < second.z)
        controller.delete(first)
        assertNull(controller.boundsOf(first))
        assertFalse(first.marker.isValid)
    }

    private fun popupEvent(point: Point): EditorMouseEvent {
        val mouse = MouseEvent(
            editor.contentComponent, MouseEvent.MOUSE_PRESSED, 0, 0, point.x, point.y, 1, true, MouseEvent.BUTTON3,
        )
        return EditorMouseEvent(editor, mouse, EditorMouseEventArea.EDITING_AREA)
    }
}
