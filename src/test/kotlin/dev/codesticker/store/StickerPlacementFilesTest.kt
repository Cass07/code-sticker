package dev.codesticker.store

import dev.codesticker.StickerTestBase
import dev.codesticker.anchor.LineAnchor
import kotlinx.coroutines.launch
import java.nio.file.Files

/** 소스 파일별 배치 파일: 나눠 쓰기, 바뀐 파일만 쓰기, 잘못된 파일 보호. */
class StickerPlacementFilesTest : StickerTestBase() {
    private fun record(id: String, path: String, imageId: String) = PlacementRecord(
        id = id, imageId = imageId, path = path, anchor = LineAnchor(1, 0, "0:", null, null),
        dx = 0.0, dy = 0.0, width = 10, height = 10, baseLineHeight = 18, z = 1,
    )

    private fun file(scope: StickerScope, path: String) = storage.placementFile(scope, path)

    private fun text(scope: StickerScope, path: String) = storage.readText(file(scope, path))

    fun testEachSourceFileGetsItsOwnFile() {
        val image = addImage()
        repository.put(record("a1", "src/A.kt", image.id), StickerScope.SHARED)
        repository.put(record("a2", "src/A.kt", image.id), StickerScope.SHARED)
        repository.put(record("b1", "src/B.kt", image.id), StickerScope.PERSONAL)
        repository.flushNow()

        assertFalse(storage.readText(storage.sharedFile)!!.contains("placements"))
        assertEquals(listOf("a1", "a2"), StickerJson.readPlacementFile(text(StickerScope.SHARED, "src/A.kt")!!).data.placements.map { it.id })
        assertEquals(listOf("b1"), StickerJson.readPlacementFile(text(StickerScope.PERSONAL, "src/B.kt")!!).data.placements.map { it.id })
        assertNull(text(StickerScope.PERSONAL, "src/A.kt"))
        assertNull(text(StickerScope.SHARED, "src/B.kt"))

        repository.reloadForTests()
        assertEquals(setOf("a1", "a2"), repository.effectivePlacements("src/A.kt").mapTo(HashSet()) { it.record.id })
        assertEquals(StickerScope.PERSONAL, repository.effectivePlacements("src/B.kt").single().scope)
    }

    fun testOnlyChangedFilesAreRewritten() {
        val image = addImage()
        repository.put(record("a1", "A.kt", image.id), StickerScope.SHARED)
        repository.put(record("b1", "B.kt", image.id), StickerScope.SHARED)
        repository.flushNow()
        val stickersJson = Files.getLastModifiedTime(storage.sharedFile)
        val other = Files.getLastModifiedTime(file(StickerScope.SHARED, "B.kt"))
        Thread.sleep(20)

        repository.put(record("a1", "A.kt", image.id).copy(dx = 2.0), StickerScope.SHARED)
        repository.flushNow()

        assertTrue(text(StickerScope.SHARED, "A.kt")!!.contains("\"dx\": 2.0"))
        assertEquals(other, Files.getLastModifiedTime(file(StickerScope.SHARED, "B.kt")))
        assertEquals("stickers.json is written only when folders or images change", stickersJson, Files.getLastModifiedTime(storage.sharedFile))
    }

    fun testFileIsDeletedWhenItsLastPlacementIsRemoved() {
        val image = addImage()
        repository.put(record("a1", "A.kt", image.id), StickerScope.PERSONAL)
        repository.flushNow()
        assertTrue(Files.exists(file(StickerScope.PERSONAL, "A.kt")))

        repository.remove("a1", StickerScope.PERSONAL)
        repository.flushNow()
        assertFalse(Files.exists(file(StickerScope.PERSONAL, "A.kt")))
    }

    fun testDirectoryMoveMovesEveryFileBelowIt() {
        val image = addImage()
        repository.put(record("a1", "dir/A.kt", image.id), StickerScope.SHARED)
        repository.put(record("b1", "dir/sub/B.kt", image.id), StickerScope.PERSONAL)
        repository.put(record("c1", "dir2/C.kt", image.id), StickerScope.SHARED)
        repository.flushNow()

        repository.movePath("dir", "moved")
        repository.flushNow()

        assertEquals("moved/A.kt", repository.placement("a1", StickerScope.SHARED)!!.path)
        assertEquals("moved/sub/B.kt", repository.placement("b1", StickerScope.PERSONAL)!!.path)
        assertEquals("dir2/C.kt", repository.placement("c1", StickerScope.SHARED)!!.path)
        assertNull(text(StickerScope.SHARED, "dir/A.kt"))
        assertNull(text(StickerScope.PERSONAL, "dir/sub/B.kt"))
        assertNotNull(text(StickerScope.SHARED, "moved/A.kt"))
        assertNotNull(text(StickerScope.PERSONAL, "moved/sub/B.kt"))
    }

    fun testPreReleaseStickersJsonIsNotOverwritten() {
        val image = addImage()
        repository.flushNow()
        // 배포 전 형식: 모든 공유 배치가 stickers.json에 있었다.
        val old = StickerJson.writeShared(SharedData(images = listOf(image))).replace("\"version\": 2", "\"version\": 1")
        Files.writeString(storage.sharedFile, old)
        repository.reloadForTests()

        repository.createFolder("New", null)
        repository.flushNow()
        assertEquals(old, storage.readText(storage.sharedFile))
    }

    fun testBrokenPlacementFileIsNotOverwritten() {
        val image = addImage()
        repository.flushNow()
        Files.createDirectories(storage.placementsDir(StickerScope.SHARED))
        Files.writeString(file(StickerScope.SHARED, "A.kt"), "{ broken")
        repository.reloadForTests()

        repository.put(record("a1", "A.kt", image.id), StickerScope.SHARED)
        repository.put(record("b1", "B.kt", image.id), StickerScope.SHARED)
        repository.flushNow()

        assertEquals("{ broken", text(StickerScope.SHARED, "A.kt"))
        assertNotNull("other files are still saved", text(StickerScope.SHARED, "B.kt"))
    }

    fun testFileWhoseNameDoesNotMatchItsPathIsIgnored() {
        val image = addImage()
        repository.flushNow()
        val wrong = file(StickerScope.SHARED, "A.kt")
        val content = StickerJson.writePlacementFile(PlacementFile("B.kt", listOf(record("b1", "B.kt", image.id))), keepLost = false)
        Files.createDirectories(wrong.parent)
        Files.writeString(wrong, content)

        repository.reloadForTests()
        assertNull(repository.placement("b1", StickerScope.SHARED))
        repository.put(record("a1", "A.kt", image.id), StickerScope.SHARED)
        repository.flushNow()
        assertEquals(content, Files.readString(wrong))
    }

    fun testExternalChangeOfOnePlacementFile() {
        val image = addImage()
        repository.put(record("a1", "A.kt", image.id), StickerScope.SHARED)
        repository.put(record("b1", "B.kt", image.id), StickerScope.SHARED)
        repository.flushNow()

        // 예: git pull로 팀원이 B.kt에 스티커를 하나 더 붙였다.
        val b = file(StickerScope.SHARED, "B.kt")
        Files.writeString(
            b,
            StickerJson.writePlacementFile(
                PlacementFile("B.kt", listOf(record("b1", "B.kt", image.id), record("b2", "B.kt", image.id))),
                keepLost = false,
            ),
        )
        repository.checkExternalChange(listOf(b))
        awaitBackground()
        assertEquals(setOf("b1", "b2"), repository.effectivePlacements("B.kt").mapTo(HashSet()) { it.record.id })
        assertEquals(listOf("a1"), repository.effectivePlacements("A.kt").map { it.record.id })

        // 팀원이 B.kt의 스티커를 모두 지웠다.
        Files.delete(b)
        repository.checkExternalChange(listOf(b))
        awaitBackground()
        assertTrue(repository.effectivePlacements("B.kt").isEmpty())
    }

    fun testPreloadReadsFilesOffTheEdtAndLoadsOnce() {
        val image = addImage()
        repository.put(record("a1", "A.kt", image.id), StickerScope.SHARED)
        repository.put(record("b1", "B.kt", image.id), StickerScope.PERSONAL)
        repository.flushNow()

        repository.unloadForTests()
        service.scope.launch { repository.preload() }
        val deadline = System.currentTimeMillis() + 10_000
        while (!repository.isLoadedForTests()) {
            check(System.currentTimeMillis() < deadline)
            flush()
            Thread.sleep(5)
        }
        assertEquals("a1", repository.effectivePlacements("A.kt").single().record.id)
        assertEquals(StickerScope.PERSONAL, repository.effectivePlacements("B.kt").single().scope)
        assertEquals(image.id, repository.image(image.id)!!.id)
    }
}
