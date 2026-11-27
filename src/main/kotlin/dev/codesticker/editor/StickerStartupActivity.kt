package dev.codesticker.editor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import dev.codesticker.store.StickerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 프로젝트를 연 뒤: 저장 파일을 IO 스레드에서 미리 읽고, 이미 열린 에디터에 스티커를 붙이고, 닫혀 있는 파일의 배치가
 * 제자리를 찾을 수 있는지 확인한다 (IDE가 꺼져 있는 동안의 git pull, 브랜치 전환 대비).
 */
class StickerStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        project.service<StickerRepository>().preload()
        withContext(Dispatchers.EDT) {
            if (project.isDisposed) return@withContext
            val service = project.service<StickerEditorService>()
            service.attachExistingEditors()
            service.revalidate()
        }
    }
}
