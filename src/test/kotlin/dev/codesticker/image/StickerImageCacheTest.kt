package dev.codesticker.image

import dev.codesticker.StickerLimits
import dev.codesticker.StickerTestBase
import dev.codesticker.store.StickerScope
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** 이미지 캐시의 크기 제한과 해제 정책. */
class StickerImageCacheTest : StickerTestBase() {
    private val cache get() = service.imageCache
    private var now = 1_000_000L

    override fun setUp() {
        super.setUp()
        cache.clock = { now }
    }

    override fun tearDown() {
        try {
            cache.clock = System::currentTimeMillis
        } finally {
            super.tearDown()
        }
    }

    fun testLargeImagesAreKeptAtDisplaySize() {
        val bytes = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4000, 1000, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()
        val decoded = StickerImageLoader.decodeForDisplay(bytes, StickerLimits.CACHED_MAX_SIDE)
        assertEquals(StickerLimits.CACHED_MAX_SIDE, decoded.width)
        assertEquals(150, decoded.height)

        val before = cache.cachedBytes()
        cache.put("x", BufferedImage(3000, 3000, BufferedImage.TYPE_INT_ARGB))
        assertEquals(StickerLimits.CACHED_MAX_SIDE.toLong() * StickerLimits.CACHED_MAX_SIDE * 4, cache.cachedBytes() - before)
        cache.remove("x")
    }

    fun testImagesNotDrawnFor30MinutesAreReleasedAndReloadedOnDemand() {
        val editor = openEditor()
        val image = addImage()
        place(editor, 5, StickerScope.PERSONAL, image)
        val record = repository.image(image.id)!!
        cache.put(image.id, BufferedImage(40, 20, BufferedImage.TYPE_INT_ARGB))
        assertTrue(cache.isSweeping())

        now += StickerLimits.CACHE_IDLE_RELEASE_MS - 1
        cache.sweep()
        assertTrue(image.id in cache.cachedIds())

        assertNotNull(cache.get(record)) // 그렸다
        now += StickerLimits.CACHE_IDLE_RELEASE_MS - 1
        cache.sweep()
        assertTrue("drawing resets the idle time", image.id in cache.cachedIds())

        now += 2
        cache.sweep()
        assertFalse(image.id in cache.cachedIds())

        // 다시 그리면 디스크에서 다시 읽는다.
        assertNull(cache.get(record))
        awaitImage(record.id)
        assertNotNull(cache.get(record))
    }

    fun testMemoryLimitReleasesLeastRecentlyDrawnFirst() {
        val side = StickerLimits.CACHED_MAX_SIDE
        val perImage = side.toLong() * side * 4
        val count = (StickerLimits.CACHE_MAX_BYTES / perImage).toInt() + 3
        repeat(count) { index ->
            now += 1
            cache.put("img$index", BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB))
        }
        assertTrue(cache.cachedBytes() <= StickerLimits.CACHE_MAX_BYTES)
        assertFalse("oldest is released", "img0" in cache.cachedIds())
        assertTrue("newest is kept", "img${count - 1}" in cache.cachedIds())
        repeat(count) { cache.remove("img$it") }
    }

    private fun awaitImage(id: String) {
        val deadline = System.currentTimeMillis() + 10_000
        while (id !in cache.cachedIds()) {
            check(System.currentTimeMillis() < deadline) { "image did not load" }
            flush()
            Thread.sleep(5)
        }
    }
}
