package dev.codesticker.store

import dev.codesticker.anchor.LineAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementTableTest {
    private fun record(id: String, path: String) = PlacementRecord(
        id = id, imageId = "a".repeat(64), path = path, anchor = LineAnchor(0, 0, "0:", null, null),
        dx = 0.0, dy = 0.0, width = 10, height = 10, baseLineHeight = 18, z = 1,
    )

    @Test
    fun `finds placements by path and keeps the index in sync`() {
        val table = PlacementTable()
        table.put(record("p1", "a/A.kt"))
        table.put(record("p2", "a/A.kt"))
        table.put(record("p3", "b/B.kt"))
        assertEquals(listOf("p1", "p2"), table.atPath("a/A.kt").map { it.id })

        table.put(record("p2", "b/B.kt"))
        assertEquals(listOf("p1"), table.atPath("a/A.kt").map { it.id })
        assertEquals(setOf("p2", "p3"), table.atPath("b/B.kt").mapTo(HashSet()) { it.id })

        table.remove("p1")
        assertTrue(table.atPath("a/A.kt").isEmpty())
        assertTrue(table.pathsUnder("a").isEmpty())
        assertEquals(2, table.size)
    }

    @Test
    fun `paths under a directory do not include siblings with the same prefix`() {
        val table = PlacementTable()
        listOf("src", "src/A.kt", "src/sub/B.kt", "src-gen/C.kt", "src.kt", "srcX/D.kt").forEachIndexed { i, path ->
            table.put(record("p$i", path))
        }
        assertEquals(listOf("src", "src/A.kt", "src/sub/B.kt"), table.pathsUnder("src"))
        assertEquals(listOf("src/sub/B.kt"), table.pathsUnder("src/sub"))
    }

    @Test
    fun `removing a path removes its records`() {
        val table = PlacementTable()
        table.put(record("p1", "A.kt"))
        table.put(record("p2", "A.kt"))
        assertEquals(2, table.removePath("A.kt").size)
        assertNull(table["p1"])
        assertEquals(0, table.size)
    }
}
