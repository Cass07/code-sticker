package dev.codesticker.store

import com.intellij.openapi.command.WriteCommandAction
import dev.codesticker.StickerTestBase
import java.nio.file.Files

/** 저장, 다시 열 때 복원, 공유/개인 전환. */
class StickerPersistenceTest : StickerTestBase() {
    private fun sharedJson() = storage.readText(storage.sharedFile)
    private fun sharedPlacementsJson() = storage.readText(storage.placementFile(StickerScope.SHARED, "Sample.txt"))
    private fun personalPlacementsJson() = storage.readText(storage.placementFile(StickerScope.PERSONAL, "Sample.txt"))

    /** 프로젝트를 다시 연 것처럼 디스크에서 다시 읽는다. */
    private fun restart() {
        repository.flushNow()
        repository.reloadForTests()
    }

    private fun insertAtTop(text: String) =
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(0, text) }

    private fun deleteLine(line: Int) = WriteCommandAction.runWriteCommandAction(project) {
        val document = myFixture.editor.document
        document.deleteString(document.getLineStartOffset(line), document.getLineEndOffset(line) + 1)
    }

    private fun replaceLine(line: Int, text: String) = WriteCommandAction.runWriteCommandAction(project) {
        val document = myFixture.editor.document
        document.replaceString(document.getLineStartOffset(line), document.getLineEndOffset(line), text)
    }

    fun testNothingIsWrittenWithoutStickers() {
        repository.flushNow()
        assertFalse(Files.exists(storage.sharedDir))
        assertFalse(Files.exists(storage.personalDir))
    }

    fun testPersonalPlacementIsSavedAndImageGoesToSharedDir() {
        val editor = openEditor()
        val image = addImage()
        place(editor, 5, StickerScope.PERSONAL, image)
        repository.flushNow()

        assertTrue(sharedJson()!!.contains(image.id))
        assertFalse(sharedJson()!!.contains("\"p5\""))
        assertNull(sharedPlacementsJson())
        assertTrue(personalPlacementsJson()!!.contains("\"p5\""))
        assertTrue(Files.isRegularFile(storage.imageFile(image)))
    }

    fun testRestoresAfterReopenAndFollowsTextChangedWhileClosed() {
        val editor = openEditor()
        place(editor, 10, StickerScope.SHARED)
        closeEditor(editor)
        restart()

        // 파일이 닫혀 있는 동안(예: git pull) 위쪽에 줄이 추가되었다.
        insertAtTop("new 1\nnew 2\nnew 3\n")
        val reopened = openEditor()
        val placement = service.placementsOf(reopened.document).single()
        assertEquals("p10", placement.id)
        assertEquals(13, reopened.document.getLineNumber(placement.marker.startOffset))
        assertEquals(StickerScope.SHARED, placement.scope)
    }

    fun testAnchorIsSavedWhenTheEditorCloses() {
        val editor = openEditor()
        place(editor, 10)
        insertAtTop("a\nb\n")
        closeEditor(editor)
        repository.flushNow()
        assertEquals(12, repository.placement("p10", StickerScope.PERSONAL)!!.anchor.line)
    }

    fun testLostPlacementIsKeptAndRecoveredLater() {
        val editor = openEditor()
        place(editor, 10)
        closeEditor(editor)
        val original = myFixture.editor.document.getText(
            com.intellij.openapi.util.TextRange(
                myFixture.editor.document.getLineStartOffset(10), myFixture.editor.document.getLineEndOffset(10),
            ),
        )

        replaceLine(10, "completely different")
        val first = openEditor()
        assertTrue(service.placementsOf(first.document).isEmpty())
        assertTrue(repository.placement("p10", StickerScope.PERSONAL)!!.lost)
        closeEditor(first)
        restart()
        assertTrue("lost placement must stay in the file", personalPlacementsJson()!!.contains("\"lost\": true"))

        // 예: 원래 브랜치로 돌아왔다.
        replaceLine(10, original)
        val second = openEditor()
        assertEquals(1, service.placementsOf(second.document).size)
        assertFalse(repository.placement("p10", StickerScope.PERSONAL)!!.lost)
    }

    fun testSharedToPersonalCopiesAndKeepsShared() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        service.setScope(editor.document, placement, StickerScope.PERSONAL)
        repository.flushNow()

        assertNotNull(repository.placement("p5", StickerScope.SHARED))
        assertNotNull(repository.placement("p5", StickerScope.PERSONAL))
        assertTrue(sharedPlacementsJson()!!.contains("\"p5\""))
        assertTrue(personalPlacementsJson()!!.contains("\"p5\""))
    }

    fun testPersonalWinsWhenBothExist() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        service.setScope(editor.document, placement, StickerScope.PERSONAL)
        // 개인 쪽만 옮긴다.
        placement.dy = 3.0
        service.updated(editor.document, placement)
        closeEditor(editor)
        restart()

        val reopened = openEditor()
        val restored = service.placementsOf(reopened.document).single()
        assertEquals(StickerScope.PERSONAL, restored.scope)
        assertEquals(3.0, restored.dy)
        assertEquals(0.0, repository.placement("p5", StickerScope.SHARED)!!.dy)
    }

    fun testPersonalToSharedMovesAndOverwrites() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        service.setScope(editor.document, placement, StickerScope.PERSONAL)
        placement.dx = 7.0
        service.updated(editor.document, placement)
        service.setScope(editor.document, placement, StickerScope.SHARED)

        assertNull(repository.placement("p5", StickerScope.PERSONAL))
        assertEquals(7.0, repository.placement("p5", StickerScope.SHARED)!!.dx)
    }

    fun testDeleteRemovesRecord() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        service.remove(editor.document, placement)
        assertNull(repository.placement("p5", StickerScope.SHARED))
    }

    fun testSplitEditorsShareOneMaterializedPlacement() {
        val first = openEditor()
        place(first, 5)
        val second = openEditor()
        assertSame(service.placementsOf(first.document).single(), service.placementsOf(second.document).single())
        closeEditor(first)
        // 다른 에디터가 아직 열려 있으므로 마커가 살아 있다.
        assertTrue(service.placementsOf(second.document).single().marker.isValid)
    }

    fun testBrokenSharedFileIsNotOverwritten() {
        Files.createDirectories(storage.sharedDir)
        Files.writeString(storage.sharedFile, "{ broken")
        repository.reloadForTests()
        val editor = openEditor()
        place(editor, 5, StickerScope.SHARED)
        repository.flushNow()
        assertEquals("{ broken", sharedJson())
    }

    fun testDeletedLineMarksLostOnlyWhenReopened() {
        val editor = openEditor()
        place(editor, 10)
        closeEditor(editor)
        deleteLine(10)
        openEditor()
        assertTrue(repository.placement("p10", StickerScope.PERSONAL)!!.lost)
    }
}
