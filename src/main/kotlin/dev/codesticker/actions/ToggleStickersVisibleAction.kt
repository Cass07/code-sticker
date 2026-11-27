package dev.codesticker.actions

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.components.service
import com.intellij.openapi.project.DumbAwareToggleAction
import dev.codesticker.editor.StickerEditorService

/** 프로젝트의 모든 에디터에서 스티커를 보이거나 숨긴다. Tools 메뉴와 Tool Window 툴바에 있다. */
class ToggleStickersVisibleAction : DumbAwareToggleAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun isSelected(e: AnActionEvent): Boolean =
        e.project?.service<StickerEditorService>()?.stickersVisible ?: false

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        e.project?.service<StickerEditorService>()?.stickersVisible = state
    }

    override fun update(e: AnActionEvent) {
        super.update(e)
        e.presentation.isEnabled = e.project != null
    }

    companion object {
        const val ID = "CodeSticker.ToggleVisible"
    }
}
