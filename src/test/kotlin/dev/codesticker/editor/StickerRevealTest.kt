package dev.codesticker.editor

import com.intellij.openapi.editor.ex.EditorEx
import dev.codesticker.StickerTestBase
import java.awt.Point
import java.awt.Rectangle

/** 스티커 아래 텍스트 보여 주기와 스티커 표시 토글. */
class StickerRevealTest : StickerTestBase() {
    private lateinit var editor: EditorEx
    private lateinit var controller: EditorStickerController

    override fun setUp() {
        super.setUp()
        editor = openEditor()
        controller = checkNotNull(service.controllerOf(editor))
    }

    override fun tearDown() {
        try {
            service.stickersVisible = true
        } finally {
            super.tearDown()
        }
    }

    private fun bounds(placement: StickerPlacement): Rectangle = checkNotNull(controller.boundsOf(placement))

    /** 스티커 안쪽 윗줄의 문자 위치. */
    private fun offsetUnder(placement: StickerPlacement): Int {
        val rect = bounds(placement)
        return editor.logicalPositionToOffset(editor.xyToLogicalPosition(Point(rect.x + rect.width / 2, rect.y + 1)))
    }

    fun testCaretUnderStickerReveals() {
        val placement = place(editor, 5)
        assertFalse(controller.isRevealed(placement))
        editor.caretModel.moveToOffset(offsetUnder(placement))
        assertTrue(controller.isRevealed(placement))
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(20))
        assertFalse(controller.isRevealed(placement))
    }

    fun testSelectionOverlappingStickerReveals() {
        val placement = place(editor, 5)
        val document = editor.document
        // 3번째 줄부터 8번째 줄 처음까지: 가운데 줄 전체가 스티커와 겹친다.
        editor.caretModel.moveToOffset(document.getLineStartOffset(8))
        editor.selectionModel.setSelection(document.getLineStartOffset(3), document.getLineStartOffset(8))
        assertTrue(controller.isRevealed(placement))
        editor.selectionModel.removeSelection()
        assertFalse(controller.isRevealed(placement))
    }

    fun testSelectionOnSameLineOutsideStickerDoesNotReveal() {
        val placement = place(editor, 5)
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(20))
        val lineStart = editor.document.getLineStartOffset(5)
        // 스티커 왼쪽(줄 앞 몇 글자)만 선택한다.
        editor.selectionModel.setSelection(lineStart, lineStart + 2)
        assertFalse(controller.isRevealed(placement))
    }

    fun testMouseOverStickerReveals() {
        val placement = place(editor, 5)
        val rect = bounds(placement)
        controller.mouseMovedTo(Point(rect.x + 2, rect.y + 2))
        assertTrue(controller.isRevealed(placement))
        controller.mouseMovedTo(null)
        assertFalse(controller.isRevealed(placement))
    }

    fun testEditModeDoesNotReveal() {
        val placement = place(editor, 5)
        val rect = bounds(placement)
        controller.mouseMovedTo(Point(rect.x + 2, rect.y + 2))
        controller.setEditMode(true)
        assertFalse(controller.isRevealed(placement))
        controller.setEditMode(false)
        assertTrue(controller.isRevealed(placement))
    }

    fun testHidingStickersDetachesLayerAndTurnsOffEditMode() {
        val placement = place(editor, 5)
        val rect = bounds(placement)
        controller.setEditMode(true)
        service.stickersVisible = false
        assertFalse(controller.editMode)
        assertFalse(controller.isLayerAttachedForTests())
        assertNull(controller.hitTest(Point(rect.x + 1, rect.y + 1)))
        controller.setEditMode(true)
        assertFalse(controller.editMode)

        service.stickersVisible = true
        assertTrue(controller.isLayerAttachedForTests())
        assertNotNull(controller.boundsOf(placement))
    }

    fun testPlacingWhileHiddenShowsStickersAgain() {
        service.stickersVisible = false
        val placement = checkNotNull(service.placeImage(editor, addImage(), Point(30, 30)))
        assertTrue(service.stickersVisible)
        assertNotNull(controller.boundsOf(placement))
    }
}
