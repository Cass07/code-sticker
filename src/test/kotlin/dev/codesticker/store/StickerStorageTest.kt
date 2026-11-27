package dev.codesticker.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.file.Files

class StickerStorageTest {
    private val root = Files.createTempDirectory("sticker-storage")
    private val storage = StickerStorage(root)

    @Test
    fun `writes atomically and leaves no temp files`() {
        storage.writeAtomically(storage.sharedFile, "one".toByteArray())
        storage.writeAtomically(storage.sharedFile, "two".toByteArray())
        assertEquals("two", storage.readText(storage.sharedFile))
        assertEquals(listOf("stickers.json"), Files.list(storage.sharedDir).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `images stay inside the images directory`() {
        val id = "b".repeat(64)
        val record = ImageRecord(id, "x", "$id.png", 1, 1, null)
        storage.writeImageIfMissing(record, byteArrayOf(1))
        storage.writeImageIfMissing(record, byteArrayOf(2))
        assertTrue(Files.readAllBytes(storage.imageFile(record)).contentEquals(byteArrayOf(1)))
        assertThrows(IOException::class.java) { storage.imageFile(record.copy(fileName = "../stickers.json")) }
    }

    @Test
    fun `placement files are named by the path hash`() {
        val hash = StickerStorage.pathHash("src/Main.kt")
        assertEquals(32, hash.length)
        assertEquals(hash, StickerStorage.pathHash("src/Main.kt"))
        assertTrue(hash != StickerStorage.pathHash("src/main.kt"))
        val shared = storage.placementFile(StickerScope.SHARED, "src/Main.kt")
        val personal = storage.placementFile(StickerScope.PERSONAL, "src/Main.kt")
        assertEquals("$hash.json", shared.fileName.toString())
        assertEquals(StickerScope.SHARED, storage.scopeOfPlacementFile(shared))
        assertEquals(StickerScope.PERSONAL, storage.scopeOfPlacementFile(personal))
        assertEquals(null, storage.scopeOfPlacementFile(storage.sharedFile))
    }

    @Test
    fun `lists only plugin named placement files`() {
        storage.writeAtomically(storage.placementFile(StickerScope.SHARED, "a.kt"), "{}".toByteArray())
        storage.writeAtomically(storage.placementsDir(StickerScope.SHARED).resolve("notes.json"), "{}".toByteArray())
        assertEquals(listOf(storage.placementFile(StickerScope.SHARED, "a.kt")), storage.listPlacementFiles(StickerScope.SHARED))
        assertTrue(storage.listPlacementFiles(StickerScope.PERSONAL).isEmpty())
    }
}
