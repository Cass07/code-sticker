package dev.codesticker.actions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.VirtualFile
import dev.codesticker.editor.StickerEditorService
import dev.codesticker.store.ImageRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** 이미지 파일을 골라 프로젝트로 가져온다 (Tool Window의 +, 에디터의 Add Sticker Here). */
object StickerImport {
    private val EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")

    fun chooseFiles(project: Project, multiple: Boolean): List<VirtualFile> {
        val descriptor = FileChooserDescriptor(true, false, false, false, false, multiple)
            .withTitle(if (multiple) "Add Sticker Images" else "Choose a Sticker Image")
            .withFileFilter { it.extension?.lowercase() in EXTENSIONS }
        return FileChooser.chooseFiles(descriptor, project, null).toList()
    }

    /**
     * 파일들을 가져와 [folderId] 폴더에 넣는다. 이미 있는 이미지는 원래 이름과 폴더를 유지한다.
     * 실패한 파일은 끝에 한 번에 알린다. 완료되면 EDT에서 [onDone]을 부른다.
     */
    fun import(project: Project, files: List<VirtualFile>, folderId: String?, onDone: (List<ImageRecord>) -> Unit = {}) {
        if (files.isEmpty()) return
        val service = project.service<StickerEditorService>()
        val repository = service.repository
        service.scope.launch {
            val imported = ArrayList<ImageRecord>()
            val errors = ArrayList<String>()
            for (file in files) {
                try {
                    val bytes = withContext(Dispatchers.IO) { file.contentsToByteArray() }
                    val result = repository.importImage(bytes, file.name)
                    withContext(Dispatchers.EDT) {
                        if (result.isNew && folderId != null) repository.moveImage(result.record.id, folderId)
                        service.imageCache.put(result.record.id, result.image)
                        imported += repository.image(result.record.id) ?: result.record
                    }
                } catch (e: IOException) {
                    errors += "${file.name}: ${e.message}"
                }
            }
            withContext(Dispatchers.EDT) {
                if (errors.isNotEmpty()) {
                    Messages.showErrorDialog(project, errors.joinToString("\n"), "Could Not Import Images")
                }
                onDone(imported)
            }
        }
    }
}
