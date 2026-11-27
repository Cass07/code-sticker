package dev.codesticker.editor

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent

/**
 * 파일 시스템 변경을 배치에 반영한다.
 *
 * - IDE 안의 이름 변경과 이동: 경로를 갱신한다. 프로젝트 밖으로 옮기면 "위치 잃음".
 * - 삭제: "위치 잃음". IDE 밖에서 옮긴 파일도 IDE에는 삭제와 생성으로 보인다.
 * - 생성: 그 경로에서 잃었던 배치를 다시 확인한다 (예: 브랜치를 되돌림).
 */
internal class StickerFileTracker(private val service: StickerEditorService) : BulkFileListener {
    override fun after(events: List<VFileEvent>) {
        val repository = service.repository
        for (event in events) {
            when (event) {
                is VFilePropertyChangeEvent -> if (event.propertyName == VirtualFile.PROP_NAME) {
                    moved(event.oldPath, event.newPath)
                }
                is VFileMoveEvent -> moved(event.oldPath, event.newPath)
                is VFileDeleteEvent -> repository.pathOf(event.path)?.let(service::pathDeleted)
                is VFileCreateEvent -> repository.pathOf(event.path)?.let(service::pathCreated)
                is VFileCopyEvent -> repository.pathOf(event.path)?.let(service::pathCreated)
                else -> Unit
            }
        }
    }

    private fun moved(oldAbsolute: String, newAbsolute: String) {
        val repository = service.repository
        val oldPath = repository.pathOf(oldAbsolute) ?: return
        service.pathMoved(oldPath, repository.pathOf(newAbsolute))
    }
}
