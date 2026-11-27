package dev.codesticker.anchor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnchorResolverTest {
    private val original = listOf("fun a() {", "    val x = 1", "    return x", "}", "", "fun b() {}")

    private fun anchorAt(line: Int) = AnchorResolver.create(original, line, 4)

    @Test
    fun `finds the same line when nothing changed`() {
        assertEquals(1, AnchorResolver.resolve(original, anchorAt(1)))
    }

    @Test
    fun `follows the line after lines are inserted above`() {
        val changed = listOf("// header", "", "fun a() {", "    val x = 1", "    return x", "}", "", "fun b() {}")
        assertEquals(3, AnchorResolver.resolve(changed, anchorAt(1)))
    }

    @Test
    fun `ignores indentation changes`() {
        val changed = listOf("fun a() {", "        val x = 1", "        return x", "}")
        assertEquals(1, AnchorResolver.resolve(changed, anchorAt(1)))
    }

    @Test
    fun `prefers the candidate whose neighbours match`() {
        val lines = listOf("}", "x", "}", "fun a() {", "    val x = 1", "    return x", "}")
        val anchor = AnchorResolver.create(lines, 6, 0)
        val changed = listOf("}", "x", "}", "// new", "fun a() {", "    val x = 1", "    return x", "}")
        assertEquals(7, AnchorResolver.resolve(changed, anchor))
    }

    @Test
    fun `returns null when the line is gone`() {
        val changed = listOf("fun a() {", "    return 2", "}")
        assertNull(AnchorResolver.resolve(changed, anchorAt(1)))
    }

    @Test
    fun `blank line without matching neighbours is lost`() {
        val anchor = anchorAt(4)
        assertEquals(4, AnchorResolver.resolve(original, anchor))
        assertNull(AnchorResolver.resolve(listOf("a", "", "b"), anchor))
    }
}
