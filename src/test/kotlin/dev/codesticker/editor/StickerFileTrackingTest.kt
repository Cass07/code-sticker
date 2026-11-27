package dev.codesticker.editor

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import dev.codesticker.StickerTestBase
import dev.codesticker.store.PlacementRecord
import dev.codesticker.store.StickerJson
import dev.codesticker.store.StickerScope

/** 파일 이동·이름 변경·삭제와 "위치 잃음" 확인. */
class StickerFileTrackingTest : StickerTestBase() {
    private val baseDir get() = file.parent

    private fun record(id: String, scope: StickerScope): PlacementRecord =
        checkNotNull(repository.placement(id, scope)) { "no record $id" }

    fun testRenameUpdatesPathWhileOpen() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        WriteAction.run<Throwable> { file.rename(this, "Renamed.txt") }

        assertEquals("Renamed.txt", record("p5", StickerScope.SHARED).path)
        assertSame(placement, service.placementsOf(editor.document).single())
        // 이후 변경도 새 경로로 저장된다.
        placement.dx = 4.0
        service.updated(editor.document, placement)
        assertEquals("Renamed.txt", record("p5", StickerScope.SHARED).path)
        repository.flushNow()
        assertTrue(storage.readText(storage.placementFile(StickerScope.SHARED, "Renamed.txt"))!!.contains("\"path\": \"Renamed.txt\""))
        assertNull("the old path's file is removed", storage.readText(storage.placementFile(StickerScope.SHARED, "Sample.txt")))
    }

    fun testMoveIntoDirectoryAndRenameDirectory() {
        val editor = openEditor()
        place(editor, 5, StickerScope.PERSONAL)
        val sub = WriteAction.compute<com.intellij.openapi.vfs.VirtualFile, Throwable> { baseDir.createChildDirectory(this, "sub") }
        WriteAction.run<Throwable> { file.move(this, sub) }
        assertEquals("sub/Sample.txt", record("p5", StickerScope.PERSONAL).path)

        WriteAction.run<Throwable> { sub.rename(this, "pkg") }
        assertEquals("pkg/Sample.txt", record("p5", StickerScope.PERSONAL).path)
    }

    fun testMovedOutsideProjectIsLost() {
        val editor = openEditor()
        place(editor, 5, StickerScope.PERSONAL)
        service.pathMoved("Sample.txt", null)
        assertTrue(record("p5", StickerScope.PERSONAL).lost)
        assertTrue(service.placementsOf(editor.document).isEmpty())
    }

    fun testDeleteMarksLostAndRecreatingTheFileRecovers() {
        val editor = openEditor()
        place(editor, 10, StickerScope.SHARED)
        val text = editor.document.text
        closeEditor(editor)
        FileDocumentManager.getInstance().saveAllDocuments()

        WriteAction.run<Throwable> { file.delete(this) }
        assertTrue(record("p10", StickerScope.SHARED).lost)

        // 공유 배치의 "위치 잃음"은 개인 파일에만 기록한다.
        repository.flushNow()
        assertFalse(storage.readText(storage.placementFile(StickerScope.SHARED, "Sample.txt"))!!.contains("lost"))
        val personalFile = storage.placementFile(StickerScope.PERSONAL, "Sample.txt")
        assertEquals(setOf("p10"), StickerJson.readPlacementFile(storage.readText(personalFile)!!).data.lostShared)

        // 예: 원래 브랜치로 돌아와 파일이 다시 생겼다. 파일을 열지 않아도 복구된다.
        WriteAction.run<Throwable> {
            val recreated = baseDir.createChildData(this, "Sample.txt")
            VfsUtil.saveText(recreated, text)
        }
        awaitBackground()
        assertFalse(record("p10", StickerScope.SHARED).lost)
    }

    fun testRevalidationFollowsClosedFileContent() {
        val editor = openEditor()
        place(editor, 10, StickerScope.PERSONAL)
        closeEditor(editor)
        val document = myFixture.editor.document
        val line10 = TextRange(document.getLineStartOffset(10), document.getLineEndOffset(10))
        val original = line10.substring(document.text)

        WriteCommandAction.runWriteCommandAction(project) { document.replaceString(line10.startOffset, line10.endOffset, "gone") }
        service.revalidate()
        awaitBackground()
        assertTrue(record("p10", StickerScope.PERSONAL).lost)

        WriteCommandAction.runWriteCommandAction(project) {
            document.replaceString(document.getLineStartOffset(10), document.getLineEndOffset(10), original)
        }
        service.revalidate()
        awaitBackground()
        assertFalse(record("p10", StickerScope.PERSONAL).lost)
    }

    fun testRevalidationMarksMissingFilesLost() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.PERSONAL)
        closeEditor(editor)
        val missing = record(placement.id, StickerScope.PERSONAL).copy(id = "missing", path = "nowhere/Gone.txt")
        repository.put(missing, StickerScope.PERSONAL)

        service.revalidate()
        awaitBackground()

        assertTrue(record("missing", StickerScope.PERSONAL).lost)
        assertFalse(record("p5", StickerScope.PERSONAL).lost)
        assertEquals(listOf("missing"), repository.lostPlacements().map { it.record.id })
    }

    fun testOpenFileChangedOnDiskIsReanchored() {
        val editor = openEditor()
        place(editor, 10, StickerScope.PERSONAL)
        FileDocumentManager.getInstance().saveAllDocuments()

        // 예: git pull로 열린 파일의 위쪽에 줄이 추가되었다.
        WriteAction.run<Throwable> { VfsUtil.saveText(file, "pulled 1\npulled 2\npulled 3\n" + VfsUtil.loadText(file)) }
        flush()

        assertEquals(13, editor.document.getLineNumber(service.placementsOf(editor.document).single().marker.startOffset))
    }

    fun testAttachExistingEditorsIsIdempotent() {
        val editor = openEditor()
        val controller = service.controllerOf(editor)
        service.attachExistingEditors()
        assertSame(controller, service.controllerOf(editor))
    }
}
