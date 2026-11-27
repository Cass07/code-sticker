package dev.codesticker.editor

import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener

/** 에디터가 열리고 닫힐 때 표시 객체를 만들고 해제한다. */
class StickerEditorFactoryListener : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) {
        val project = event.editor.project ?: return
        if (project.isDisposed) return
        project.service<StickerEditorService>().editorCreated(event.editor)
    }

    override fun editorReleased(event: EditorFactoryEvent) {
        val project = event.editor.project ?: return
        if (project.isDisposed) return
        project.serviceIfCreated<StickerEditorService>()?.editorReleased(event.editor)
    }
}
