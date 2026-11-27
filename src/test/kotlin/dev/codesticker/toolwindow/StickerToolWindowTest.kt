package dev.codesticker.toolwindow

import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import dev.codesticker.StickerTestBase
import dev.codesticker.store.StickerScope
import dev.codesticker.store.StickerSettings
import com.intellij.openapi.components.service
import java.nio.file.Files

/** Tool Window의 관리 작업. */
class StickerToolWindowTest : StickerTestBase() {
    private var panel: StickerPanel? = null

    override fun tearDown() {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT)
            panel?.let(Disposer::dispose)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun panel(): StickerPanel = panel ?: StickerPanel(project).also { panel = it }

    fun testFoldersAndImageManagement() {
        val cats = repository.createFolder("cats", null)
        val kittens = repository.createFolder("kittens", cats.id)
        val image = addImage()
        repository.moveImage(image.id, kittens.id)
        repository.renameImage(image.id, "tabby")
        repository.renameFolder(cats.id, "Cats")

        assertEquals(setOf(cats.id, kittens.id), repository.folderSubtree(cats.id))
        assertEquals(setOf(image.id), repository.imagesIn(repository.folderSubtree(cats.id)))
        assertFalse("cannot move a folder under its own child", repository.moveFolder(cats.id, kittens.id))
        assertTrue(repository.moveFolder(kittens.id, null))

        repository.flushNow()
        val json = storage.readText(storage.sharedFile)!!
        assertTrue(json.contains("\"name\": \"tabby\""))
        assertTrue(json.contains("\"name\": \"Cats\""))
    }

    fun testUsageCountsVisiblePlacementsPerScope() {
        val editor = openEditor()
        val image = addImage()
        place(editor, 1, StickerScope.SHARED, image, id = "s1")
        place(editor, 2, StickerScope.SHARED, image, id = "s2")
        val copied = place(editor, 3, StickerScope.SHARED, image, id = "s3")
        service.setScope(editor.document, copied, StickerScope.PERSONAL)
        place(editor, 4, StickerScope.PERSONAL, image, id = "p1")

        val usage = repository.usage().getValue(image.id)
        assertEquals(2, usage.shared)
        assertEquals(2, usage.personal)
        // 지울 때는 개인 복사본 뒤에 숨은 공유 기록도 센다.
        assertEquals(3, repository.placementCounts(setOf(image.id)).shared)
    }

    fun testDeletingAnImageRemovesAllItsPlacementsAndTheFile() {
        val editor = openEditor()
        val image = addImage(40, 20)
        val other = addImage(30, 30)
        place(editor, 1, StickerScope.SHARED, image, id = "a")
        place(editor, 2, StickerScope.PERSONAL, image, id = "b")
        place(editor, 3, StickerScope.PERSONAL, other, id = "c")
        val file = storage.imageFile(image)

        service.deleteImages(setOf(image.id))
        awaitBackground()

        assertEquals(listOf("c"), service.placementsOf(editor.document).map { it.id })
        assertNull(repository.image(image.id))
        assertNull(repository.placement("a", StickerScope.SHARED))
        assertNull(repository.placement("b", StickerScope.PERSONAL))
        assertFalse(Files.exists(file))
        assertTrue(Files.exists(storage.imageFile(other)))
        assertFalse(storage.readText(storage.sharedFile)!!.contains(image.id))
    }

    fun testDeletingAFolderRemovesSubfoldersImagesAndPlacements() {
        val editor = openEditor()
        val parent = repository.createFolder("parent", null)
        val child = repository.createFolder("child", parent.id)
        val inChild = addImage(40, 20)
        val outside = addImage(30, 30)
        repository.moveImage(inChild.id, child.id)
        place(editor, 1, StickerScope.PERSONAL, inChild, id = "inside")
        place(editor, 2, StickerScope.PERSONAL, outside, id = "outside")

        service.deleteFolder(parent.id)
        awaitBackground()

        assertTrue(repository.folders().isEmpty())
        assertNull(repository.image(inChild.id))
        assertNotNull(repository.image(outside.id))
        assertEquals(listOf("outside"), service.placementsOf(editor.document).map { it.id })
    }

    fun testPlaceAtCaretUsesTheNewStickerScope() {
        val editor = openEditor()
        val image = addImage(40, 20)
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(7) + 3)

        project.service<StickerSettings>().newPlacementScope = StickerScope.SHARED
        val placement = checkNotNull(service.placeImageAtCaret(editor, image))
        assertEquals(StickerScope.SHARED, placement.scope)
        assertEquals(editor.document.getLineStartOffset(7) + 3, placement.marker.startOffset)
        assertEquals(40, placement.width)

        project.service<StickerSettings>().newPlacementScope = StickerScope.PERSONAL
        assertEquals(StickerScope.PERSONAL, service.placeImageAtCaret(editor, image)!!.scope)
    }

    fun testPlacingInAnUnsupportedEditorDoesNothing() {
        assertNull(service.placeImageAtCaret(myFixture.editor, addImage()))
    }

    fun testCleanUpRemovesOnlyLostPlacements() {
        val editor = openEditor()
        place(editor, 5, StickerScope.SHARED, id = "kept")
        val gone = place(editor, 9, StickerScope.PERSONAL, id = "gone")
        closeEditor(editor)
        repository.setLost(gone.id, StickerScope.PERSONAL, true)
        assertEquals(listOf("gone"), repository.lostPlacements().map { it.record.id })

        service.removeLostPlacements()

        assertTrue(repository.lostPlacements().isEmpty())
        assertNull(repository.placement("gone", StickerScope.PERSONAL))
        assertNotNull(repository.placement("kept", StickerScope.SHARED))
    }

    fun testPanelShowsTreeAndDeletesAfterConfirmation() {
        val folder = repository.createFolder("animals", null)
        val image = addImage()
        repository.moveImage(image.id, folder.id)
        val panel = panel()
        panel.rebuildNow()
        assertEquals(2, panel.tree.rowCount) // 폴더는 처음에 펼쳐져 있다.

        panel.select("image:${image.id}")
        TestDialogManager.setTestDialog(TestDialog.NO)
        panel.deleteSelectedForTests()
        assertNotNull("NO keeps the image", repository.image(image.id))

        TestDialogManager.setTestDialog(TestDialog.YES)
        panel.deleteSelectedForTests()
        assertNull(repository.image(image.id))
        awaitBackground()
    }

    fun testEditModeToggleTargetsTheCurrentEditorWithStickers() {
        val editor = openEditor()
        val panel = panel()
        panel.currentEditor = { editor }
        assertNull("no stickers yet", panel.editModeTarget())

        place(editor, 5)
        val controller = checkNotNull(panel.editModeTarget())
        assertSame(service.controllerOf(editor), controller)
        controller.setEditMode(true)
        assertTrue(service.controllerOf(editor)!!.editMode)

        panel.currentEditor = { myFixture.editor }
        assertNull("not a main editor", panel.editModeTarget())
        panel.currentEditor = { null }
        assertNull(panel.editModeTarget())
    }

    fun testPanelRebuildsWhenDataChanges() {
        val panel = panel()
        panel.rebuildNow()
        assertEquals(0, panel.tree.rowCount)
        repository.createFolder("new", null)
        waitUntil { panel.tree.rowCount == 1 }
    }

    fun testPositionOnlyChangesDoNotRebuildTheTree() {
        val editor = openEditor()
        val placement = place(editor, 5)
        val panel = panel()
        panel.rebuildNow()
        val before = panel.rebuildCountForTests()
        repeat(20) {
            placement.dx += 1.0
            service.updated(editor.document, placement)
        }
        Thread.sleep(StickerPanel.REBUILD_DELAY_MS * 2)
        flush()
        assertEquals(before, panel.rebuildCountForTests())
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met" }
            flush()
            Thread.sleep(10)
        }
    }
}
