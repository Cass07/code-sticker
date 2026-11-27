package dev.codesticker.toolwindow

import dev.codesticker.store.FolderRecord
import dev.codesticker.store.ImageRecord
import dev.codesticker.store.StickerRepository
import org.junit.Assert.assertEquals
import org.junit.Test
import javax.swing.tree.DefaultMutableTreeNode

class StickerTreeModelTest {
    private fun image(id: Char, name: String, folder: String?) =
        ImageRecord(id.toString().repeat(64), name, "${id.toString().repeat(64)}.png", 1, 1, folder)

    private fun DefaultMutableTreeNode.describe(): List<String> = (0 until childCount).flatMap { index ->
        val child = getChildAt(index) as DefaultMutableTreeNode
        val label = when (val node = child.userObject as StickerNode) {
            is StickerNode.Folder -> "[${node.record.name}]"
            is StickerNode.Image -> "${node.record.name}(${node.usage.shared}/${node.usage.personal})"
        }
        listOf(label) + child.describe().map { "  $it" }
    }

    @Test
    fun `folders come first and both are sorted by name`() {
        val folders = listOf(FolderRecord("f1", "cats", null), FolderRecord("f2", "Birds", null), FolderRecord("f3", "kittens", "f1"))
        val images = listOf(image('a', "zebra", null), image('b', "Apple", null), image('c', "tabby", "f3"), image('d', "lion", "f1"))
        val usage = mapOf("a".repeat(64) to StickerRepository.Usage(2, 1))
        val tree = StickerTreeModel.build(folders, images, usage).describe()
        assertEquals(
            listOf("[Birds]", "[cats]", "  [kittens]", "    tabby(0/0)", "  lion(0/0)", "Apple(0/0)", "zebra(2/1)"),
            tree,
        )
    }

    @Test
    fun `items whose parent is missing go to the top level`() {
        val folders = listOf(FolderRecord("f1", "orphan folder", "gone"))
        val images = listOf(image('a', "orphan image", "gone"))
        assertEquals(listOf("[orphan folder]", "orphan image(0/0)"), StickerTreeModel.build(folders, images, emptyMap()).describe())
    }

    @Test
    fun `folder cycles do not lose folders`() {
        val folders = listOf(FolderRecord("f1", "a", "f2"), FolderRecord("f2", "b", "f1"))
        val tree = StickerTreeModel.build(folders, emptyList(), emptyMap()).describe()
        assertEquals(2, tree.size)
    }

    @Test
    fun `usage text`() {
        assertEquals("unused", StickerPanel.usageText(StickerRepository.Usage(0, 0)))
        assertEquals("shared 2 · personal 1", StickerPanel.usageText(StickerRepository.Usage(2, 1)))
        assertEquals("personal 3", StickerPanel.usageText(StickerRepository.Usage(0, 3)))
    }
}
