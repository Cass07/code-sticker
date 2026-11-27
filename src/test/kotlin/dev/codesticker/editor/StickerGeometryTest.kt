package dev.codesticker.editor

import dev.codesticker.StickerLimits
import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.Point
import java.awt.Rectangle

class StickerGeometryTest {
    @Test
    fun `bounds use char width and line height multiples`() {
        val rect = StickerGeometry.bounds(Point(100, 40), EditorCell(lineHeight = 20, charWidth = 8), dx = 2.0, dy = -1.5, width = 50, height = 30, baseLineHeight = 20)
        assertEquals(Rectangle(116, 10, 50, 30), rect)
    }

    @Test
    fun `size scales with line height relative to placement time`() {
        val rect = StickerGeometry.bounds(Point(0, 0), EditorCell(lineHeight = 30, charWidth = 8), 0.0, 0.0, width = 50, height = 30, baseLineHeight = 20)
        assertEquals(75, rect.width)
        assertEquals(45, rect.height)
    }

    @Test
    fun `initial size is one to one within limits`() {
        assertEquals(120 to 80, StickerGeometry.initialSize(120, 80))
    }

    @Test
    fun `initial size shrinks large images to the maximum`() {
        assertEquals(StickerLimits.MAX_SIZE to 150, StickerGeometry.initialSize(1200, 600))
    }

    @Test
    fun `initial size grows tiny images to the minimum`() {
        assertEquals(20 to StickerLimits.MIN_SIZE, StickerGeometry.initialSize(8, 4))
    }

    @Test
    fun `corner drag follows the larger of horizontal and vertical movement`() {
        val origin = Point(100, 100)
        assertEquals(80, StickerGeometry.widthForCorner(origin, Point(180, 110), aspect = 2.0))
        assertEquals(120, StickerGeometry.widthForCorner(origin, Point(110, 160), aspect = 2.0))
        assertEquals(1, StickerGeometry.widthForCorner(origin, Point(50, 50), aspect = 2.0))
    }

    @Test
    fun `resize keeps aspect ratio and clamps`() {
        assertEquals(200 to 100, StickerGeometry.resize(100, 50, 200.0))
        assertEquals(300 to 150, StickerGeometry.resize(100, 50, 1000.0))
        assertEquals(20 to 10, StickerGeometry.resize(100, 50, 1.0))
    }
}
