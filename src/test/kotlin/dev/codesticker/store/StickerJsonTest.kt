package dev.codesticker.store

import dev.codesticker.anchor.LineAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerJsonTest {
    private val imageId = "a".repeat(64)
    private val anchor = LineAnchor(3, 4, "5:abc", "1:x", null)

    private fun placement(id: String, z: Long = 1) = PlacementRecord(
        id = id, imageId = imageId, path = "src/Main.kt", anchor = anchor,
        dx = 1.23456, dy = -0.5, width = 40, height = 20, baseLineHeight = 18, z = z,
    )

    private val shared = SharedData(
        folders = listOf(FolderRecord("f2", "Cats", null), FolderRecord("f1", "Dogs", "f2")),
        images = listOf(ImageRecord(imageId, "cat.png", "$imageId.png", 40, 20, "f1")),
    )

    @Test
    fun `round trips shared data without placements`() {
        val text = StickerJson.writeShared(shared)
        assertFalse("placements live in per-file placement files", text.contains("placements"))
        val parsed = StickerJson.readShared(text)
        assertEquals(0, parsed.skipped)
        assertEquals(shared.folders.sortedBy { it.id }, parsed.data.folders)
        assertEquals(shared.images, parsed.data.images)
    }

    @Test
    fun `output is stable regardless of input order`() {
        val reversed = shared.copy(folders = shared.folders.reversed())
        assertEquals(StickerJson.writeShared(shared), StickerJson.writeShared(reversed))
        val text = StickerJson.writeShared(shared)
        assertTrue(text.endsWith("}\n"))
        assertTrue(text.startsWith("{\n  \"version\": 2,"))
        val file = PlacementFile("src/Main.kt", listOf(placement("p2", z = 5), placement("p1")))
        assertEquals(
            StickerJson.writePlacementFile(file, keepLost = true),
            StickerJson.writePlacementFile(file.copy(placements = file.placements.reversed()), keepLost = true),
        )
    }

    @Test
    fun `round trips a placement file sorted by id`() {
        val file = PlacementFile("src/Main.kt", listOf(placement("p2", z = 5), placement("p1")))
        val text = StickerJson.writePlacementFile(file, keepLost = false)
        assertEquals("the path is written once per file", 1, Regex("\"path\"").findAll(text).count())
        val parsed = StickerJson.readPlacementFile(text)
        assertEquals("src/Main.kt", parsed.data.path)
        assertEquals(listOf("p1", "p2"), parsed.data.placements.map { it.id })
        assertTrue(parsed.data.placements.all { it.path == "src/Main.kt" })
        assertEquals(1.235, parsed.data.placements[0].dx, 0.0)
    }

    @Test
    fun `lost flag is kept only in personal files`() {
        val lost = PlacementFile("src/Main.kt", listOf(placement("p1").copy(lost = true)))
        assertFalse(StickerJson.writePlacementFile(lost, keepLost = false).contains("lost"))
        assertTrue(StickerJson.readPlacementFile(StickerJson.writePlacementFile(lost, keepLost = true)).data.placements.single().lost)

        val personal = PlacementFile("src/Main.kt", lostShared = setOf("p2", "p1"))
        val parsed = StickerJson.readPlacementFile(StickerJson.writePlacementFile(personal, keepLost = true))
        assertEquals(setOf("p1", "p2"), parsed.data.lostShared)
        assertFalse(StickerJson.writePlacementFile(PlacementFile("a"), keepLost = true).contains("lostShared"))
    }

    @Test
    fun `rejects broken files and other versions`() {
        assertThrows(StickerJson.StickerDataException::class.java) { StickerJson.readShared("{ nope") }
        assertThrows(StickerJson.StickerDataException::class.java) { StickerJson.readShared("[]") }
        assertThrows(StickerJson.StickerDataException::class.java) { StickerJson.readShared("{}") }
        assertThrows(StickerJson.StickerDataException::class.java) { StickerJson.readShared("""{"version": 99}""") }
        // 배포 전 형식(버전 1)은 읽지 않는다. 읽지 않은 파일은 덮어쓰지 않는다.
        assertThrows(StickerJson.StickerDataException::class.java) { StickerJson.readShared("""{"version": 1, "placements": []}""") }
        assertThrows(StickerJson.StickerDataException::class.java) { StickerJson.readPlacementFile("""{"version": 2}""") }
        assertThrows(StickerJson.StickerDataException::class.java) {
            StickerJson.readPlacementFile("""{"version": 2, "path": "../outside.kt"}""")
        }
    }

    @Test
    fun `skips invalid entries and unsafe image files`() {
        val sharedText = StickerJson.writeShared(shared).replace("\"file\": \"$imageId.png\"", "\"file\": \"../../evil.png\"")
        val parsedShared = StickerJson.readShared(sharedText)
        assertTrue(parsedShared.data.images.isEmpty())
        assertEquals(1, parsedShared.skipped)

        val text = StickerJson.writePlacementFile(PlacementFile("src/Main.kt", listOf(placement("p1"), placement("p2"))), keepLost = false)
            .replaceFirst("\"width\": 40", "\"width\": -1")
        val parsed = StickerJson.readPlacementFile(text)
        assertEquals(listOf("p2"), parsed.data.placements.map { it.id })
        assertEquals(1, parsed.skipped)
    }

    @Test
    fun `safe relative paths`() {
        assertTrue(StickerJson.isSafeRelativePath("src/main/A.kt"))
        listOf("", "/abs", "a/../b", "./a", "C:/x", "a\\b", "a//b").forEach {
            assertFalse(it, StickerJson.isSafeRelativePath(it))
        }
    }
}
