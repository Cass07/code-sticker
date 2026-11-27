package dev.codesticker.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ex.EditorEx
import dev.codesticker.StickerLimits
import dev.codesticker.StickerTestBase
import dev.codesticker.store.StickerScope
import java.awt.image.BufferedImage
import kotlinx.coroutines.launch
import kotlin.system.measureNanoTime

/**
 * 성능 기준 확인.
 *
 * 화면 없이(headless) 소프트웨어 렌더링으로 측정하므로 실제 화면의 프레임 시간과 같지 않다.
 * 플러그인이 더하는 작업량을 같은 조건의 기준선과 비교하는 용도다. 결과는 표준 출력에 남긴다.
 */
class StickerPerformanceTest : StickerTestBase() {
    override fun initialText(): String = (1..2000).joinToString("\n") { "    val value$it = compute($it) // some code on line $it" }

    private fun log(message: String) = println("[perf] $message")

    private companion object {
        const val RED = 0xffff0000.toInt()
    }

    private fun placeMany(editor: EditorEx, count: Int, everyLines: Int, red: Boolean = false) {
        val images = (0 until 10).map { addImage(60 + it, 40) }
        images.forEach {
            val image = BufferedImage(it.width, it.height, BufferedImage.TYPE_INT_ARGB)
            if (red) image.createGraphics().apply { color = java.awt.Color(RED, true); fillRect(0, 0, it.width, it.height); dispose() }
            service.imageCache.put(it.id, image)
        }
        repeat(count) { index ->
            place(editor, index * everyLines, StickerScope.PERSONAL, images[index % images.size], id = "perf$index")
        }
    }

    /** 스티커가 없으면 편집해도 플러그인이 아무 작업도 하지 않는다. */
    fun testNoWorkWithoutStickers() {
        val editor = openEditor()
        val controller = checkNotNull(service.controllerOf(editor))
        val before = controller.relayoutCount
        repeat(50) { WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(0, "x") } }
        flush()
        assertEquals(before, controller.relayoutCount)
        assertFalse(controller.isLayerAttachedForTests())
    }

    /** 스티커가 있어도 아무 일이 없으면 다시 계산하지 않는다 (상시 타이머 없음). */
    fun testNoPeriodicWorkWhenIdle() {
        val editor = openEditor()
        placeMany(editor, 50, 40)
        flush()
        val controller = checkNotNull(service.controllerOf(editor))
        val before = controller.relayoutCount
        val until = System.currentTimeMillis() + 1_000
        while (System.currentTimeMillis() < until) {
            flush()
            Thread.sleep(20)
        }
        assertEquals("no relayout while idle", before, controller.relayoutCount)
    }

    /** 편집 한 번에 따른 위치 재계산 비용 (파일당 50개). */
    fun testRelayoutCost() {
        val editor = openEditor()
        placeMany(editor, 50, 40)
        val controller = checkNotNull(service.controllerOf(editor))
        repeat(200) { controller.relayoutNow() } // 예열
        val runs = 1_000
        val nanos = measureNanoTime { repeat(runs) { controller.relayoutNow() } }
        val ms = nanos / 1e6 / runs
        log("relayout of 50 stickers: %.4f ms".format(ms))
        assertTrue("relayout should be well under a frame: $ms ms", ms < 1.0)
    }

    /**
     * 스크롤 한 프레임에 플러그인이 더하는 그리기 비용 (5 ms 이하).
     * 에디터 자체의 그리기는 스티커 유무와 같으므로, 800×600 뷰포트를 위치를 바꿔 가며 스티커 레이어만 그려 잰다.
     * 참고로 같은 뷰포트의 에디터 전체 그리기 시간도 남긴다.
     */
    fun testScrollFrameCostOfTheStickerLayer() {
        val editor = openEditor()
        val content = editor.contentComponent
        content.setSize(1200, editor.lineHeight * 2000)
        val canvas = BufferedImage(800, 600, BufferedImage.TYPE_INT_ARGB)
        val frames = (0 until 120).map { it * editor.lineHeight * 7 }

        fun perFrameMillis(component: javax.swing.JComponent): Double {
            fun paintAll() = frames.forEach { y ->
                val g = canvas.createGraphics()
                try {
                    g.translate(0, -y)
                    g.setClip(0, y, 800, 600)
                    component.paint(g)
                } finally {
                    g.dispose()
                }
            }
            repeat(5) { paintAll() } // 예열
            val nanos = measureNanoTime { repeat(10) { paintAll() } }
            return nanos / 1e6 / (10 * frames.size)
        }

        fun layer() = content.components.single { it is StickerLayer } as javax.swing.JComponent

        placeMany(editor, 50, 40, red = true) // 2000줄에 40줄마다: 한 화면(약 30줄)에 1~2개
        val sparse = perFrameMillis(layer())
        assertStickerIsDrawn(editor, layer())

        repeat(400) { index ->
            place(editor, index * 5 % 2000, StickerScope.PERSONAL, repository.images()[index % 10], id = "dense$index")
        }
        val dense = perFrameMillis(layer()) // 한 화면에 약 8개가 더 겹친다.
        val wholeEditor = perFrameMillis(content)

        log("scroll frame, sticker layer only: 50 stickers %.3f ms, 450 stickers %.3f ms; whole editor with 450 stickers %.3f ms"
            .format(sparse, dense, wholeEditor))
        assertTrue("50 stickers add $sparse ms per frame", sparse < 5.0)
        assertTrue("450 stickers add $dense ms per frame", dense < 5.0)
    }

    private fun assertStickerIsDrawn(editor: EditorEx, layer: javax.swing.JComponent) {
        val controller = checkNotNull(service.controllerOf(editor))
        val first = controller.visibleStickers().minBy { it.bounds.y }.bounds
        val canvas = BufferedImage(first.x + first.width + 10, first.y + first.height + 10, BufferedImage.TYPE_INT_ARGB)
        val g = canvas.createGraphics()
        try {
            layer.paint(g)
        } finally {
            g.dispose()
        }
        assertEquals("sticker pixels should be painted", RED, canvas.getRGB(first.x + first.width / 2, first.y + first.height / 2))
    }

    /** 이미지 캐시 메모리: 500개 배치가 이미지 20종을 쓸 때. */
    fun testCacheMemoryFor500Placements() {
        val editor = openEditor()
        val images = (0 until 20).map { addImage(300, 300 - it) }
        images.forEach { service.imageCache.put(it.id, BufferedImage(it.width, it.height, BufferedImage.TYPE_INT_ARGB)) }
        repeat(500) { index -> place(editor, index * 4 % 2000, StickerScope.PERSONAL, images[index % 20], id = "m$index") }
        val bytes = images.sumOf { it.width.toLong() * it.height * 4 }
        log("image cache for 500 placements of 20 images (300x300): %.1f MiB (limit %d MiB)"
            .format(bytes / 1024.0 / 1024.0, StickerLimits.CACHE_MAX_BYTES / 1024 / 1024))
        assertTrue(bytes <= StickerLimits.CACHE_MAX_BYTES)
        val saveNanos = measureNanoTime { repository.flushNow() }
        log("saving 500 placements: %.1f ms".format(saveNanos / 1e6))
    }

    /**
     * 배치 파일 분할(2.16): 소스 파일 1000개에 배치 10000개. 처음 저장, 배치 하나만 바꾼 뒤 저장,
     * 다시 읽기, 파일 하나의 배치 찾기 시간.
     */
    fun testSavingAndLookupWithManySourceFiles() {
        val image = addImage()
        val anchor = dev.codesticker.anchor.LineAnchor(1, 0, "0:", null, null)
        fun record(i: Int) = dev.codesticker.store.PlacementRecord(
            id = "r$i", imageId = image.id, path = "src/pkg${i % 50}/File${i % 1000}.kt", anchor = anchor,
            dx = 0.0, dy = i % 7.0, width = 40, height = 20, baseLineHeight = 18, z = i.toLong(),
        )
        repeat(10_000) { repository.put(record(it), StickerScope.SHARED) }
        val full = measureNanoTime { repository.flushNow() } / 1e6
        repository.put(record(42).copy(dx = 3.0), StickerScope.SHARED)
        val one = measureNanoTime { repository.flushNow() } / 1e6
        // 방금 쓴 파일이라 처음 읽을 때는 느리다(Windows에서는 파일 검사 포함). 먼저 미리 읽기로 처음 읽는다.
        repository.unloadForTests()
        var parseOnEdt = 0.0
        val preload = measureNanoTime {
            service.scope.launch { repository.preload() }
            while (!repository.isLoadedForTests()) {
                parseOnEdt += measureNanoTime { flush() } / 1e6
                Thread.sleep(1)
            }
        } / 1e6
        val load = measureNanoTime { repository.reloadForTests() } / 1e6
        val path = record(42).path
        repository.effectivePlacements(path)
        val lookup = measureNanoTime { repeat(1000) { repository.effectivePlacements(path) } } / 1e6 / 1000
        log(("10000 placements in 1000 files: first save %.1f ms, save after changing one %.2f ms, " +
            "first preload %.1f ms (EDT %.1f ms), later load on EDT %.1f ms, lookup %.4f ms").format(full, one, preload, parseOnEdt, load, lookup))
        assertEquals(10, repository.effectivePlacements(path).size)
        assertTrue("saving one changed file ($one ms) should be much cheaper than saving all ($full ms)", one * 10 < full)
    }
}
