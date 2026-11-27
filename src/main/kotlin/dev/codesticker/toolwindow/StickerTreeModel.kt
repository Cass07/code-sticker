package dev.codesticker.toolwindow

import dev.codesticker.store.FolderRecord
import dev.codesticker.store.ImageRecord
import dev.codesticker.store.StickerRepository
import javax.swing.tree.DefaultMutableTreeNode

/** Tool Window 트리의 노드 값. */
sealed interface StickerNode {
    val key: String

    data class Folder(val record: FolderRecord) : StickerNode {
        override val key get() = "folder:${record.id}"
    }

    data class Image(val record: ImageRecord, val usage: StickerRepository.Usage) : StickerNode {
        override val key get() = "image:${record.id}"
    }
}

/**
 * 논리 폴더 트리를 만든다. 각 단계에서 폴더가 먼저, 그다음 이미지가 오고, 이름순으로 정렬한다.
 * 상위 폴더가 없는(지워진) 폴더와 이미지는 맨 위 단계에 둔다.
 */
object StickerTreeModel {
    fun build(
        folders: List<FolderRecord>,
        images: List<ImageRecord>,
        usage: Map<String, StickerRepository.Usage>,
    ): DefaultMutableTreeNode {
        val folderIds = folders.mapTo(HashSet()) { it.id }
        val childFolders = folders.groupBy { it.parentId?.takeIf(folderIds::contains) }
        val childImages = images.groupBy { it.folderId?.takeIf(folderIds::contains) }
        val root = DefaultMutableTreeNode()
        val visited = HashSet<String>()

        fun fill(node: DefaultMutableTreeNode, parentId: String?) {
            childFolders[parentId].orEmpty().sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).forEach { folder ->
                if (!visited.add(folder.id)) return@forEach
                val child = DefaultMutableTreeNode(StickerNode.Folder(folder))
                node.add(child)
                fill(child, folder.id)
            }
            childImages[parentId].orEmpty().sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }).forEach { image ->
                node.add(DefaultMutableTreeNode(StickerNode.Image(image, usage[image.id] ?: StickerRepository.Usage(0, 0)), false))
            }
        }
        fill(root, null)
        // 상위 폴더를 따라가면 순환하는 폴더(파일을 손으로 고친 경우)도 잃지 않도록 맨 위에 둔다.
        for (folder in folders) {
            // 앞에서 순환을 따라 이미 넣은 폴더는 건너뛴다.
            if (!visited.add(folder.id)) continue
            val child = DefaultMutableTreeNode(StickerNode.Folder(folder))
            root.add(child)
            fill(child, folder.id)
        }
        return root
    }
}
