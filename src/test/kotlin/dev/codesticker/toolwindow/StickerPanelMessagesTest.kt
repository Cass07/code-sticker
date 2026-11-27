package dev.codesticker.toolwindow

import dev.codesticker.store.StickerRepository.Usage
import org.junit.Assert.assertEquals
import org.junit.Test

/** Tool Window 확인 문구. */
class StickerPanelMessagesTest {
    @Test
    fun `delete message counts folders, images and placements`() {
        assertEquals("Delete 1 image?", StickerPanel.deleteMessage(0, 1, Usage(0, 0)))
        assertEquals(
            "Delete 2 folders and 3 images?\n\n" +
                "This also deletes 1 shared placement (removed for the whole team) and 4 personal placements.",
            StickerPanel.deleteMessage(2, 3, Usage(shared = 1, personal = 4)),
        )
        assertEquals(
            "Delete 1 folder?\n\nThis also deletes 2 personal placements.",
            StickerPanel.deleteMessage(1, 0, Usage(shared = 0, personal = 2)),
        )
    }

    @Test
    fun `plural and usage text`() {
        assertEquals("1 image", StickerPanel.plural(1, "image"))
        assertEquals("0 images", StickerPanel.plural(0, "image"))
        assertEquals("unused", StickerPanel.usageText(Usage(0, 0)))
        assertEquals("shared 2 · personal 1", StickerPanel.usageText(Usage(2, 1)))
    }
}
