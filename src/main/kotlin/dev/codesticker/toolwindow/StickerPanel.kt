package dev.codesticker.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.JBSplitter
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.scale.ScaleContext
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBImageIcon
import com.intellij.util.ui.JBUI
import dev.codesticker.actions.StickerImport
import dev.codesticker.actions.ToggleStickersVisibleAction
import dev.codesticker.editor.EditorStickerController
import dev.codesticker.editor.StickerEditorService
import dev.codesticker.image.StickerImageImporter
import dev.codesticker.store.FolderRecord
import dev.codesticker.store.ImageRecord
import dev.codesticker.store.ScopedPlacement
import dev.codesticker.store.StickerRepository
import dev.codesticker.store.StickerScope
import dev.codesticker.store.StickerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.annotations.TestOnly
import java.awt.BorderLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * 스티커 관리 창.
 *
 * - 위: 툴바(이미지 추가, 새 폴더, 삭제, 새 배치 공유/개인 토글)와 논리 폴더 트리. 이미지마다 공유/개인 사용 개수.
 *   더블클릭이나 Enter로 현재 에디터의 캐럿 위치에 놓는다.
 * - 아래: "위치 잃음" 배치 목록과 정리 버튼. 잃은 배치가 없으면 숨긴다.
 * - 데이터가 바뀌면 잠시([REBUILD_DELAY_MS]) 모아서 다시 만든다. 보여줄 내용이 같으면(예: 드래그로 좌표만 바뀜) 건너뛴다.
 */
class StickerPanel(private val project: Project) : SimpleToolWindowPanel(true, true), Disposable {
    private val service = project.service<StickerEditorService>()
    private val repository = service.repository
    private val settings = project.service<StickerSettings>()

    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode())
    internal val tree = Tree(treeModel)
    private val thumbnails = HashMap<String, Icon>()

    private val lostModel = DefaultListModel<ScopedPlacement>()
    private val lostList = JBList(lostModel)
    private val lostLabel = JBLabel()
    private val lostPanel = JPanel(BorderLayout())
    private val splitter = JBSplitter(true, 0.75f)

    private var rebuildPending = false
    private var firstBuild = true
    private var shown: Shown? = null
    private var disposed = false
    private var rebuildCount = 0

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.cellRenderer = TreeRenderer()
        TreeSpeedSearch.installOn(tree)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean = placeSelectedAtCaret()
        }.installOn(tree)
        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && placeSelectedAtCaret()) e.consume()
            }
        })
        PopupHandler.installPopupMenu(tree, contextMenu(), "CodeStickerToolWindowPopup")

        val toolbar = ActionManager.getInstance().createActionToolbar("CodeStickerToolWindow", toolbarActions(), true)
        toolbar.targetComponent = this
        setToolbar(toolbar.component)

        lostList.cellRenderer = LostRenderer()
        val cleanUp = JButton("Clean Up", AllIcons.Actions.GC).apply { addActionListener { cleanUpLost() } }
        lostPanel.add(JPanel(BorderLayout()).apply {
            border = JBUI.Borders.empty(4, 8)
            add(lostLabel, BorderLayout.CENTER)
            add(cleanUp, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        lostPanel.add(ScrollPaneFactory.createScrollPane(lostList), BorderLayout.CENTER)

        splitter.firstComponent = ScrollPaneFactory.createScrollPane(tree)
        setContent(splitter)

        repository.addChangeListener(this, ::scheduleRebuild)
        service.addImageLoadedListener(this) { tree.repaint() }
        rebuild()
    }

    // ---- 갱신 ----

    private fun scheduleRebuild() {
        if (rebuildPending) return
        rebuildPending = true
        service.scope.launch(Dispatchers.EDT) {
            delay(REBUILD_DELAY_MS.milliseconds)
            rebuildPending = false
            if (!project.isDisposed && !disposed) rebuild()
        }
    }

    @TestOnly
    internal fun rebuildNow() = rebuild()

    /** 마지막으로 보여준 내용. 같으면(예: 드래그로 좌표만 바뀜) 다시 만들지 않는다. */
    private data class Shown(
        val folders: List<FolderRecord>,
        val images: List<ImageRecord>,
        val usage: Map<String, StickerRepository.Usage>,
        val lost: List<ScopedPlacement>,
    )

    /** 다시 만들기 전의 트리 펼침·선택 상태 (노드 키). */
    private class TreeState(val expanded: Set<String>, val selected: Set<String>)

    private fun rebuild() {
        val state = captureTreeState()
        val content = Shown(
            folders = repository.folders(),
            images = repository.images(),
            usage = repository.usage(),
            lost = repository.lostPlacements().sortedBy { it.record.path },
        )
        if (!firstBuild && content == shown) return
        shown = content

        rebuildCount++
        val root = StickerTreeModel.build(content.folders, content.images, content.usage)
        treeModel.setRoot(root)
        restoreTreeState(root, state)
        firstBuild = false
        thumbnails.keys.retainAll(content.images.mapTo(HashSet()) { it.id })
        showLost(content.lost)
    }

    private fun captureTreeState(): TreeState {
        val expanded = HashSet<String>()
        for (row in 0 until tree.rowCount) {
            val path = tree.getPathForRow(row)
            if (tree.isExpanded(path)) nodeOf(path)?.let { expanded += it.key }
        }
        val selected = tree.selectionPaths.orEmpty().mapNotNull { nodeOf(it)?.key }.toSet()
        return TreeState(expanded, selected)
    }

    /** 펼쳐 두었던 폴더를 다시 펼치고(처음에는 모두 펼친다) 선택을 되살린다. */
    private fun restoreTreeState(root: DefaultMutableTreeNode, state: TreeState) {
        val selection = ArrayList<TreePath>()
        root.depthFirstEnumeration().toList().reversed().forEach { node ->
            val treeNode = node as DefaultMutableTreeNode
            val value = treeNode.userObject as? StickerNode ?: return@forEach
            val path = TreePath(treeNode.path)
            if (value is StickerNode.Folder && (firstBuild || value.key in state.expanded)) tree.expandPath(path)
            if (value.key in state.selected) selection += path
        }
        tree.selectionPaths = selection.toTypedArray()
    }

    private fun showLost(lost: List<ScopedPlacement>) {
        lostModel.clear()
        lost.forEach(lostModel::addElement)
        lostLabel.text = "Lost placements: ${lost.size}"
        splitter.secondComponent = if (lost.isEmpty()) null else lostPanel
    }

    // ---- 선택 ----

    private fun nodeOf(path: TreePath?): StickerNode? =
        (path?.lastPathComponent as? DefaultMutableTreeNode)?.userObject as? StickerNode

    internal fun selectedNodes(): List<StickerNode> = tree.selectionPaths.orEmpty().mapNotNull(::nodeOf)

    private fun selectedImage(): ImageRecord? =
        (selectedNodes().singleOrNull() as? StickerNode.Image)?.record

    /** 새 이미지·폴더를 넣을 폴더: 선택한 폴더, 또는 선택한 이미지가 있는 폴더. */
    private fun targetFolderId(): String? = when (val node = selectedNodes().firstOrNull()) {
        is StickerNode.Folder -> node.record.id
        is StickerNode.Image -> node.record.folderId
        null -> null
    }

    @TestOnly
    internal fun select(key: String) {
        val root = treeModel.root as DefaultMutableTreeNode
        val node = root.depthFirstEnumeration().toList()
            .firstOrNull { ((it as DefaultMutableTreeNode).userObject as? StickerNode)?.key == key } as? DefaultMutableTreeNode
        tree.selectionPath = node?.let { TreePath(it.path) }
    }

    // ---- 작업 ----

    /** 작업 대상 에디터: 현재 선택된 텍스트 에디터. 테스트에서 바꿀 수 있다. */
    internal var currentEditor: () -> Editor? =
        { FileEditorManager.getInstance(project).selectedTextEditor }

    /** 툴바의 편집 모드 토글 대상. 스티커가 있는 일반 텍스트 에디터일 때만. */
    internal fun editModeTarget(): EditorStickerController? {
        val editor = currentEditor() ?: return null
        val controller = service.controllerOf(editor) ?: return null
        return controller.takeIf { service.stickersVisible && service.placementsOf(editor.document).isNotEmpty() }
    }

    /** 선택한 이미지를 현재 에디터의 캐럿 위치에 놓는다. 일반 텍스트 에디터가 없으면 아무 일도 하지 않는다. */
    internal fun placeSelectedAtCaret(): Boolean {
        val image = selectedImage() ?: return false
        val editor = currentEditor() ?: return true
        if (service.placeImageAtCaret(editor, image) != null) {
            IdeFocusManager.getInstance(project).requestFocus(editor.contentComponent, true)
        }
        return true
    }

    private fun addImages() {
        val files = StickerImport.chooseFiles(project, multiple = true)
        val folderId = targetFolderId()
        StickerImport.import(project, files, folderId) { imported ->
            rebuild()
            imported.firstOrNull()?.let { select("image:${it.id}") }
        }
    }

    private fun newFolder() {
        val name = askName("New Folder", "Folder name:", initial = null) ?: return
        val folder = repository.createFolder(name, targetFolderId())
        rebuild()
        select(StickerNode.Folder(folder).key)
    }

    private fun rename() {
        when (val node = selectedNodes().singleOrNull()) {
            is StickerNode.Folder ->
                askName("Rename Folder", "Folder name:", node.record.name)?.let { repository.renameFolder(node.record.id, it) }
            is StickerNode.Image ->
                askName("Rename Sticker", "Sticker name:", node.record.name)?.let { repository.renameImage(node.record.id, it) }
            null -> Unit
        }
    }

    /** 이름을 묻는다. 취소하거나 빈 이름이면 null. */
    private fun askName(title: String, label: String, initial: String?): String? =
        Messages.showInputDialog(project, label, title, null, initial, null)?.trim()?.takeIf { it.isNotEmpty() }

    private fun moveToFolder() {
        val nodes = selectedNodes()
        if (nodes.isEmpty()) return
        val movingFolders = nodes.filterIsInstance<StickerNode.Folder>().map { it.record.id }
        val excluded = movingFolders.flatMapTo(HashSet()) { repository.folderSubtree(it) }
        val choices = listOf(FolderChoice(null, "(Top level)")) +
            folderPaths().filter { it.key !in excluded }.map { FolderChoice(it.key, it.value) }.sortedBy { it.label.lowercase() }
        JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
            .setTitle("Move to Folder")
            .setRenderer(object : ColoredListCellRenderer<FolderChoice>() {
                override fun customizeCellRenderer(
                    list: JList<out FolderChoice>, value: FolderChoice, index: Int, selected: Boolean, hasFocus: Boolean,
                ) {
                    icon = AllIcons.Nodes.Folder
                    append(value.label)
                }
            })
            .setItemChosenCallback { choice ->
                nodes.forEach { node ->
                    when (node) {
                        is StickerNode.Folder -> repository.moveFolder(node.record.id, choice.folderId)
                        is StickerNode.Image -> repository.moveImage(node.record.id, choice.folderId)
                    }
                }
            }
            .createPopup()
            .showInCenterOf(tree)
    }

    private class FolderChoice(val folderId: String?, val label: String)

    /** 폴더 ID → "상위 / 하위" 형식의 경로. */
    private fun folderPaths(): Map<String, String> {
        val folders = repository.folders().associateBy { it.id }
        fun pathOf(id: String, seen: Set<String> = emptySet()): String {
            val folder = folders[id] ?: return ""
            val parent = folder.parentId?.takeIf { it in folders && it !in seen }
            return if (parent == null) folder.name else pathOf(parent, seen + id) + " / " + folder.name
        }
        return folders.keys.associateWith { pathOf(it) }
    }

    /** 선택한 이미지와 폴더를 지운다. 지워질 배치 수를 공유와 개인으로 나눠 보여주고 확인을 받는다. */
    private fun deleteSelected() {
        val nodes = selectedNodes()
        if (nodes.isEmpty()) return
        val folders = nodes.filterIsInstance<StickerNode.Folder>().map { it.record }
        val folderImages = folders.flatMapTo(HashSet()) { repository.imagesIn(repository.folderSubtree(it.id)) }
        val imageIds = nodes.filterIsInstance<StickerNode.Image>().mapTo(HashSet()) { it.record.id } + folderImages
        val message = deleteMessage(folders.size, imageIds.size, repository.placementCounts(imageIds))
        if (Messages.showYesNoDialog(project, message, "Delete Stickers", Messages.getWarningIcon()) != Messages.YES) return
        folders.forEach { service.deleteFolder(it.id) }
        val remaining = imageIds - folderImages
        if (remaining.isNotEmpty()) service.deleteImages(remaining)
    }

    /** "위치 잃음" 배치를 지운다. */
    private fun cleanUpLost() {
        val lost = repository.lostPlacements()
        if (lost.isEmpty()) return
        val shared = lost.count { it.scope == StickerScope.SHARED }
        val message = "Delete ${plural(lost.size, "lost placement")}?" +
            if (shared > 0) "\n\n${plural(shared, "shared placement")} will be removed for the whole team." else ""
        if (Messages.showYesNoDialog(project, message, "Delete Lost Placements", Messages.getWarningIcon()) != Messages.YES) return
        service.removeLostPlacements()
    }

    @TestOnly
    internal fun deleteSelectedForTests() = deleteSelected()

    // ---- 액션 ----

    private fun toolbarActions() = DefaultActionGroup(
        action("Add Images…", "Import image files as stickers", AllIcons.General.Add) { addImages() },
        action("New Folder…", "Create a folder", AllIcons.Actions.NewFolder) { newFolder() },
        action("Delete", "Delete the selected images and folders with all their placements", AllIcons.General.Remove,
            enabled = { selectedNodes().isNotEmpty() }) { deleteSelected() },
        Separator.getInstance(),
        ActionManager.getInstance().getAction(ToggleStickersVisibleAction.ID),
        // 편집 모드는 에디터별이다. 현재 선택된 에디터의 편집 모드를 켜고 끈다.
        object : DumbAwareToggleAction(
            "Edit Stickers", "Turn sticker edit mode on or off in the current editor", AllIcons.Actions.Edit,
        ) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent) = editModeTarget()?.editMode == true
            override fun setSelected(e: AnActionEvent, state: Boolean) {
                editModeTarget()?.setEditMode(state)
            }

            override fun update(e: AnActionEvent) {
                super.update(e)
                e.presentation.isEnabled = editModeTarget() != null
            }
        },
        object : DumbAwareToggleAction(
            "New Stickers Are Shared", "Place new stickers as shared (team) instead of personal", AllIcons.General.Web,
        ) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun isSelected(e: AnActionEvent) = settings.newPlacementScope == StickerScope.SHARED
            override fun setSelected(e: AnActionEvent, state: Boolean) {
                settings.newPlacementScope = if (state) StickerScope.SHARED else StickerScope.PERSONAL
            }

            override fun update(e: AnActionEvent) {
                super.update(e)
                e.presentation.text = if (isSelected(e)) "New Stickers: Shared" else "New Stickers: Personal"
            }
        },
    )

    private fun contextMenu() = DefaultActionGroup(
        action("Place at Caret", "Place the sticker at the caret of the current editor", null,
            enabled = { selectedImage() != null }) { placeSelectedAtCaret() },
        Separator.getInstance(),
        action("Add Images…", null, AllIcons.General.Add) { addImages() },
        action("New Folder…", null, AllIcons.Actions.NewFolder) { newFolder() },
        action("Rename…", null, null, enabled = { selectedNodes().size == 1 }) { rename() },
        action("Move to Folder…", null, null, enabled = { selectedNodes().isNotEmpty() }) { moveToFolder() },
        Separator.getInstance(),
        action("Delete", null, AllIcons.General.Remove, enabled = { selectedNodes().isNotEmpty() }) { deleteSelected() },
    )

    private fun action(
        text: String,
        description: String?,
        icon: Icon?,
        enabled: () -> Boolean = { true },
        perform: () -> Unit,
    ): AnAction = object : DumbAwareAction(text, description, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = enabled()
        }

        override fun actionPerformed(e: AnActionEvent) = perform()
    }

    // ---- 그리기 ----

    private fun thumbnail(record: ImageRecord): Icon? {
        thumbnails[record.id]?.let { return it }
        val image = service.imageCache.get(record) ?: return null // 읽기가 끝나면 다시 그린다.
        val context = ScaleContext.create(tree)
        val deviceSize = (JBUIScale.scale(THUMBNAIL_SIZE) * JBUIScale.sysScale(tree)).roundToInt()
        val scaled = StickerImageImporter.shrinkToFit(image, deviceSize)
        return JBImageIcon(ImageUtil.ensureHiDPI(scaled, context)).also { thumbnails[record.id] = it }
    }

    private inner class TreeRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            when (val node = (value as? DefaultMutableTreeNode)?.userObject as? StickerNode) {
                is StickerNode.Folder -> {
                    icon = AllIcons.Nodes.Folder
                    append(node.record.name)
                }
                is StickerNode.Image -> {
                    icon = thumbnail(node.record) ?: AllIcons.FileTypes.Image
                    append(node.record.name)
                    append("  " + usageText(node.usage), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                null -> Unit
            }
        }
    }

    private inner class LostRenderer : ColoredListCellRenderer<ScopedPlacement>() {
        override fun customizeCellRenderer(
            list: JList<out ScopedPlacement>,
            value: ScopedPlacement, index: Int, selected: Boolean, hasFocus: Boolean,
        ) {
            val (record, scope) = value
            icon = AllIcons.General.Warning
            append(record.path)
            append("  line ${record.anchor.line + 1}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            val image = repository.image(record.imageId)?.name ?: "missing image"
            append("  $image · ${scope.name.lowercase()}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }

    override fun dispose() {
        disposed = true
    }

    @TestOnly
    internal fun rebuildCountForTests() = rebuildCount

    internal companion object {
        const val THUMBNAIL_SIZE = 20
        const val REBUILD_DELAY_MS = 150L

        fun plural(count: Int, noun: String) = if (count == 1) "1 $noun" else "$count ${noun}s"

        /** 이미지·폴더 삭제 확인 문구. 함께 지워질 배치 수를 공유와 개인으로 나눠 보여준다. */
        fun deleteMessage(folderCount: Int, imageCount: Int, placements: StickerRepository.Usage): String = buildString {
            val what = listOfNotNull(
                folderCount.takeIf { it > 0 }?.let { plural(it, "folder") },
                imageCount.takeIf { it > 0 }?.let { plural(it, "image") },
            ).joinToString(" and ")
            append("Delete $what?")
            if (placements.total > 0) {
                append("\n\nThis also deletes ")
                append(listOfNotNull(
                    placements.shared.takeIf { it > 0 }?.let { "${plural(it, "shared placement")} (removed for the whole team)" },
                    placements.personal.takeIf { it > 0 }?.let { plural(it, "personal placement") },
                ).joinToString(" and "))
                append(".")
            }
        }

        fun usageText(usage: StickerRepository.Usage): String =
            if (usage.total == 0) "unused" else listOfNotNull(
                usage.shared.takeIf { it > 0 }?.let { "shared $it" },
                usage.personal.takeIf { it > 0 }?.let { "personal $it" },
            ).joinToString(" · ")
    }
}
