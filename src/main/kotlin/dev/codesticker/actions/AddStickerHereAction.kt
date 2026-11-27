package dev.codesticker.actions

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.ColoredListCellRenderer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.awt.RelativePoint
import dev.codesticker.editor.StickerEditorService
import dev.codesticker.store.ImageRecord
import java.awt.Point
import javax.swing.JList
import javax.swing.SwingUtilities

/**
 * 에디터 우클릭 메뉴: 스티커 이미지를 골라 우클릭한 지점에 놓는다.
 * 목록 맨 위의 "Import Image…"로 새 이미지를 가져와 바로 놓을 수도 있다.
 */
class AddStickerHereAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible = project != null && editor != null &&
            project.service<StickerEditorService>().controllerOf(editor) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val service = project.service<StickerEditorService>()
        if (service.controllerOf(editor) == null) return

        // 우클릭 지점. 키보드로 메뉴를 열었으면 캐럿 위치를 쓴다.
        val content = editor.contentComponent
        val point = e.getData(PlatformDataKeys.CONTEXT_MENU_POINT)?.let { menuPoint ->
            val source = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT) ?: content
            SwingUtilities.convertPoint(source, menuPoint, content)
        } ?: editor.visualPositionToXY(editor.caretModel.visualPosition)

        val images = service.repository.images().sortedBy { it.name.lowercase() }
        if (images.isEmpty()) {
            importAndPlace(editor, point)
            return
        }
        val choices = listOf<Choice>(Choice.Import) + images.map(Choice::Image)
        JBPopupFactory.getInstance().createPopupChooserBuilder(choices)
            .setTitle("Add Sticker")
            .setNamerForFiltering { (it as? Choice.Image)?.record?.name ?: "" }
            .setRenderer(object : ColoredListCellRenderer<Choice>() {
                override fun customizeCellRenderer(list: JList<out Choice>, value: Choice, index: Int, selected: Boolean, hasFocus: Boolean) {
                    when (value) {
                        Choice.Import -> {
                            icon = AllIcons.General.Add
                            append("Import Image…", SimpleTextAttributes.LINK_ATTRIBUTES)
                        }
                        is Choice.Image -> {
                            icon = AllIcons.FileTypes.Image
                            append(value.record.name)
                        }
                    }
                }
            })
            .setItemChosenCallback { choice ->
                when (choice) {
                    Choice.Import -> importAndPlace(editor, point)
                    is Choice.Image -> place(editor, choice.record, point)
                }
            }
            .createPopup()
            .show(RelativePoint(content, point))
    }

    private sealed interface Choice {
        data object Import : Choice
        data class Image(val record: ImageRecord) : Choice
    }

    private fun importAndPlace(editor: Editor, point: Point) {
        val project = editor.project ?: return
        val file = StickerImport.chooseFiles(project, multiple = false).firstOrNull() ?: return
        StickerImport.import(project, listOf(file), folderId = null) { imported ->
            imported.firstOrNull()?.let { place(editor, it, point) }
        }
    }

    private fun place(editor: Editor, image: ImageRecord, point: Point) {
        if (editor.isDisposed) return
        editor.project?.service<StickerEditorService>()?.placeImage(editor, image, point)
    }
}
