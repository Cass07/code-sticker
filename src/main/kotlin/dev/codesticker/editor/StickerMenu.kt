package dev.codesticker.editor

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction
import dev.codesticker.store.StickerScope

/** 스티커 위 우클릭 메뉴. */
internal object StickerMenu {
    fun create(controller: EditorStickerController, placement: StickerPlacement): ActionGroup =
        DefaultActionGroup(
            object : DumbAwareToggleAction("Edit Stickers") {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun isSelected(e: AnActionEvent) = controller.editMode
                override fun setSelected(e: AnActionEvent, state: Boolean) = controller.setEditMode(state)
            },
            Separator.getInstance(),
            // 공유/개인 전환은 편집 모드가 아니어도 쓸 수 있다.
            object : DumbAwareToggleAction("Personal Sticker") {
                override fun getActionUpdateThread() = ActionUpdateThread.EDT
                override fun isSelected(e: AnActionEvent) = placement.scope == StickerScope.PERSONAL
                override fun setSelected(e: AnActionEvent, state: Boolean) =
                    controller.setScope(placement, if (state) StickerScope.PERSONAL else StickerScope.SHARED)
            },
            Separator.getInstance(),
            editAction(controller, "Bring to Front") { controller.bringToFront(placement) },
            editAction(controller, "Send to Back") { controller.sendToBack(placement) },
            editAction(controller, "Delete Sticker") { controller.delete(placement) },
        )

    private fun editAction(controller: EditorStickerController, text: String, perform: () -> Unit) =
        object : DumbAwareAction(text) {
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = controller.editMode
            }

            override fun actionPerformed(e: AnActionEvent) = perform()
        }
}
