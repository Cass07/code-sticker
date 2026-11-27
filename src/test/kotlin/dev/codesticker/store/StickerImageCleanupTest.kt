package dev.codesticker.store

import dev.codesticker.StickerTestBase
import kotlinx.coroutines.launch
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO

/** stickers.json을 다시 읽을 때 연결되지 않은 이미지 파일 정리, 외부 변경 반영. */
class StickerImageCleanupTest : StickerTestBase() {
    private fun sharedData() = StickerJson.readShared(storage.readText(storage.sharedFile)!!).data

    /** IDE 밖에서(예: git pull) stickers.json을 바꾼 것처럼 쓴다. */
    private fun writeSharedExternally(data: SharedData) {
        Files.writeString(storage.sharedFile, StickerJson.writeShared(data))
    }

    private fun setUpTwoImages(): Pair<ImageRecord, ImageRecord> {
        val editor = openEditor()
        val used = addImage(40, 20)
        val unused = addImage(30, 30)
        place(editor, 5, StickerScope.SHARED, used)
        repository.flushNow()
        return used to unused
    }

    fun testExternalRemovalOfImageRecordDeletesItsFile() {
        val (used, unused) = setUpTwoImages()
        val userFile = Files.writeString(storage.imagesDir.resolve("notes.txt"), "keep me")
        assertTrue(Files.exists(storage.imageFile(unused)))

        writeSharedExternally(sharedData().let { it.copy(images = it.images.filter { image -> image.id != unused.id }) })
        repository.checkExternalChange()
        awaitBackground()

        assertFalse(Files.exists(storage.imageFile(unused)))
        assertTrue(Files.exists(storage.imageFile(used)))
        assertTrue("files not named by the plugin are kept", Files.exists(userFile))
    }

    fun testOrphanFilesAreDeletedWhenLoadingAtStartup() {
        val (used, unused) = setUpTwoImages()
        writeSharedExternally(sharedData().let { it.copy(images = it.images.filter { image -> image.id != unused.id }) })

        repository.reloadForTests()
        awaitBackground()

        assertFalse(Files.exists(storage.imageFile(unused)))
        assertTrue(Files.exists(storage.imageFile(used)))
    }

    fun testNothingIsDeletedWhenStickersJsonIsBroken() {
        val (used, unused) = setUpTwoImages()
        Files.writeString(storage.sharedFile, "{ broken")
        repository.reloadForTests()
        awaitBackground()
        assertTrue(Files.exists(storage.imageFile(used)))
        assertTrue(Files.exists(storage.imageFile(unused)))
    }

    fun testNothingIsDeletedWhenStickersJsonIsMissing() {
        val (used, unused) = setUpTwoImages()
        Files.delete(storage.sharedFile)
        repository.reloadForTests()
        awaitBackground()
        assertTrue(Files.exists(storage.imageFile(used)))
        assertTrue(Files.exists(storage.imageFile(unused)))
    }

    fun testImportedImageSurvivesCleanup() {
        val bytes = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(12, 34, BufferedImage.TYPE_INT_ARGB), "png", it)
        }.toByteArray()
        var imported: StickerRepository.ImportedImage? = null
        service.scope.launch { imported = repository.importImage(bytes, "new.png") }
        val deadline = System.currentTimeMillis() + 10_000
        while (imported == null) {
            check(System.currentTimeMillis() < deadline)
            flush()
            Thread.sleep(5)
        }
        val record = checkNotNull(imported).record
        repository.flushNow()
        repository.reloadForTests()
        awaitBackground()
        assertTrue(Files.exists(storage.imageFile(record)))
        assertEquals(34, repository.image(record.id)!!.height)
    }

    fun testExternalChangeUpdatesOpenEditors() {
        val editor = openEditor()
        place(editor, 5, StickerScope.SHARED)
        place(editor, 8, StickerScope.SHARED)
        repository.flushNow()

        val file = storage.placementFile(StickerScope.SHARED, "Sample.txt")
        val data = StickerJson.readPlacementFile(storage.readText(file)!!).data
        Files.writeString(file, StickerJson.writePlacementFile(data.copy(placements = data.placements.filter { it.id != "p5" }), keepLost = false))
        repository.checkExternalChange()
        awaitBackground()

        assertEquals(listOf("p8"), service.placementsOf(editor.document).map { it.id })
    }

    fun testOwnWritesAreNotTreatedAsExternalChanges() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        repository.flushNow()
        repository.checkExternalChange()
        awaitBackground()
        assertSame(placement, service.placementsOf(editor.document).single())
    }

    private fun setUpPersonalPlacementOnUnusedImage(): ImageRecord {
        val (_, unused) = setUpTwoImages()
        place(myEditor(), 8, StickerScope.PERSONAL, unused, id = "mine")
        repository.flushNow()
        return unused
    }

    private fun myEditor() = checkNotNull(openEditors().firstOrNull())

    private fun removeImageExternally(image: ImageRecord) =
        writeSharedExternally(sharedData().let { it.copy(images = it.images.filter { i -> i.id != image.id }) })

    fun testPersonalPlacementsOfRemovedImageAreDeletedOnExternalChange() {
        val unused = setUpPersonalPlacementOnUnusedImage()
        val editor = myEditor()
        assertTrue(service.placementsOf(editor.document).any { it.id == "mine" })

        removeImageExternally(unused)
        repository.checkExternalChange()
        awaitBackground()

        assertNull(repository.placement("mine", StickerScope.PERSONAL))
        assertFalse(service.placementsOf(editor.document).any { it.id == "mine" })
        assertTrue("other placements stay", service.placementsOf(editor.document).any { it.id == "p5" })
        repository.flushNow()
        // 그 파일의 개인 배치가 모두 사라졌으므로 배치 파일도 지워진다.
        assertNull(storage.readText(storage.placementFile(StickerScope.PERSONAL, "Sample.txt")))
    }

    fun testPersonalPlacementsOfRemovedImageAreDeletedAtStartup() {
        val unused = setUpPersonalPlacementOnUnusedImage()
        openEditors().toList().forEach(::closeEditor)
        removeImageExternally(unused)
        repository.reloadForTests()
        assertNull(repository.placement("mine", StickerScope.PERSONAL))
    }

    fun testPersonalPlacementsAreKeptWhenStickersJsonIsBrokenOrMissing() {
        setUpPersonalPlacementOnUnusedImage()
        openEditors().toList().forEach(::closeEditor)
        Files.writeString(storage.sharedFile, "{ broken")
        repository.reloadForTests()
        assertNotNull(repository.placement("mine", StickerScope.PERSONAL))
        Files.delete(storage.sharedFile)
        repository.reloadForTests()
        assertNotNull(repository.placement("mine", StickerScope.PERSONAL))
    }

    fun testDeletingPersonalCopyRevealsSharedOne() {
        val editor = openEditor()
        val placement = place(editor, 5, StickerScope.SHARED)
        service.setScope(editor.document, placement, StickerScope.PERSONAL)
        placement.dy = 2.0
        service.updated(editor.document, placement)

        service.remove(editor.document, placement)

        assertNull(repository.placement("p5", StickerScope.PERSONAL))
        val shown = service.placementsOf(editor.document).single()
        assertEquals(StickerScope.SHARED, shown.scope)
        assertEquals(0.0, shown.dy)
    }
}
