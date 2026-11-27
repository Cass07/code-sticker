package dev.codesticker.store

import dev.codesticker.anchor.LineAnchor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** 저장 파일의 읽기·쓰기 규칙. 메모리 모델 없이 확인한다. */
class StickerFileStoreTest {
    private val storage = StickerStorage(Files.createTempDirectory("sticker-file-store"))
    private val store = StickerFileStore(storage)

    private fun record(id: String, path: String) = PlacementRecord(
        id = id, imageId = "a".repeat(64), path = path, anchor = LineAnchor(1, 0, "0:", null, null),
        dx = 0.0, dy = 0.0, width = 10, height = 10, baseLineHeight = 18, z = 1,
    )

    private fun placementText(path: String, vararg ids: String) =
        StickerJson.writePlacementFile(PlacementFile(path, ids.map { record(it, path) }), keepLost = false)

    @Test
    fun `staging skips unchanged content and own writes are not external changes`() {
        val text = placementText("A.kt", "a1")
        val write = checkNotNull(store.stagePlacementFile(StickerScope.SHARED, "A.kt", text))
        assertNull("same content is not written twice", store.stagePlacementFile(StickerScope.SHARED, "A.kt", text))
        assertNull(store.write(listOf(write)).error)

        assertTrue(store.changed(mapOf(write.file to text)).isEmpty())
        assertEquals(1, store.changed(mapOf(write.file to placementText("A.kt", "a1", "a2"))).size)
    }

    @Test
    fun `deleting a placement file is staged once`() {
        val file = storage.placementFile(StickerScope.PERSONAL, "A.kt")
        store.write(listOfNotNull(store.stagePlacementFile(StickerScope.PERSONAL, "A.kt", placementText("A.kt", "a1"))))
        assertTrue(Files.exists(file))

        val delete = checkNotNull(store.stagePlacementFile(StickerScope.PERSONAL, "A.kt", null))
        assertNull(delete.text)
        assertNull(store.stagePlacementFile(StickerScope.PERSONAL, "A.kt", null))
        store.write(listOf(delete))
        assertFalse(Files.exists(file))
    }

    @Test
    fun `broken and mismatched placement files are never overwritten`() {
        val report = LoadReport()
        val broken = storage.placementFile(StickerScope.SHARED, "A.kt")
        val update = store.acceptPlacementFile(broken, "{ broken", report)
        assertNull(update.parsed)
        assertEquals(listOf(broken.fileName.toString()), report.unreadable)
        assertNull(store.stagePlacementFile(StickerScope.SHARED, "A.kt", placementText("A.kt", "a1")))

        val wrongName = storage.placementFile(StickerScope.SHARED, "B.kt")
        assertNull(store.acceptPlacementFile(wrongName, placementText("C.kt", "c1"), report).parsed)
        assertEquals(listOf(wrongName.fileName.toString()), report.mismatched)
        assertNull(store.stagePlacementFile(StickerScope.SHARED, "B.kt", placementText("B.kt", "b1")))

        // 사용자가 고치면 다시 읽고 다시 쓸 수 있다.
        assertNotNull(store.acceptPlacementFile(broken, placementText("A.kt", "a1"), LoadReport()).parsed)
        assertNotNull(store.stagePlacementFile(StickerScope.SHARED, "A.kt", placementText("A.kt", "a1", "a2")))
    }

    @Test
    fun `re-reading a file reports both its old and new path`() {
        val file = storage.placementFile(StickerScope.SHARED, "A.kt")
        store.acceptPlacementFile(file, placementText("A.kt", "a1"), LoadReport())
        assertEquals(setOf("A.kt"), store.acceptPlacementFile(file, null, LoadReport()).paths)
        assertTrue("an unknown deleted file affects nothing", store.acceptPlacementFile(file, null, LoadReport()).paths.isEmpty())
    }

    @Test
    fun `broken stickers json is not overwritten and an empty one is not created`() {
        assertThrows(StickerJson.StickerDataException::class.java) { store.acceptShared("{ broken") }
        assertFalse(store.sharedWritable)
        assertNull(store.acceptShared(null))
        assertTrue("a missing file can be written again", store.sharedWritable)

        val empty = StickerJson.writeShared(SharedData())
        assertNull(store.stageShared(empty, createIfMissing = false))
        assertNotNull(store.stageShared(empty, createIfMissing = true))
        assertNull(store.stageShared(empty, createIfMissing = true))
    }

    @Test
    fun `writing stops at the first failure`() {
        val first = storage.placementFile(StickerScope.SHARED, "A.kt")
        // 쓸 자리에 디렉터리가 있어 쓰기가 실패한다.
        val blocked = storage.placementFile(StickerScope.SHARED, "B.kt")
        Files.createDirectories(blocked.resolve("child"))
        val last = storage.sharedFile

        val result = store.write(listOf(PendingWrite(first, "1"), PendingWrite(blocked, "2"), PendingWrite(last, "3")))
        assertNotNull(result.error)
        assertEquals(listOf(first, blocked), result.touched)
        assertTrue(Files.exists(first))
        assertFalse("files after the failure are not written", Files.exists(last))
    }

    @Test
    fun `prefetch reads every file`() {
        store.write(
            listOfNotNull(
                store.stagePlacementFile(StickerScope.SHARED, "A.kt", placementText("A.kt", "a1")),
                store.stagePlacementFile(StickerScope.PERSONAL, "B.kt", placementText("B.kt", "b1")),
                store.stageShared(StickerJson.writeShared(SharedData()), createIfMissing = true),
            ),
        )
        val prefetch = runBlocking { store.prefetch() }!!
        assertEquals(1, prefetch.files.getValue(StickerScope.SHARED).size)
        assertEquals(1, prefetch.files.getValue(StickerScope.PERSONAL).size)
        assertNotNull(store.read(storage.sharedFile, prefetch).getOrThrow())
        assertNull("a missing file reads as null", store.read(storage.placementFile(StickerScope.SHARED, "Missing.kt"), prefetch).getOrThrow())
        assertEquals("read uses the prefetched text", prefetch.texts[storage.sharedFile], store.read(storage.sharedFile, prefetch))
    }
}
