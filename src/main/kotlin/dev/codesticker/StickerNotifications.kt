package dev.codesticker

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap

/**
 * 오류를 사용자에게 알린다. 같은 메시지는 프로젝트당 한 번만 보여준다.
 *
 * 보여준 메시지는 프로젝트별로 기록하고, 프로젝트가 닫히면 그 기록을 지운다.
 * 정적 필드에 [Project]를 계속 들고 있으면 닫은 프로젝트가 메모리에 남기 때문이다.
 */
object StickerNotifications {
    private const val GROUP_ID = "Code Sticker"
    private val shown = ConcurrentHashMap<Project, MutableSet<String>>()

    fun warn(project: Project, message: String) = notify(project, message, NotificationType.WARNING)

    fun error(project: Project, message: String) = notify(project, message, NotificationType.ERROR)

    // 알림 제목은 제품 이름("Code Sticker")이라 문장형 대소문자 규칙을 따르지 않는다.
    @Suppress("DialogTitleCapitalization")
    private fun notify(project: Project, message: String, type: NotificationType) {
        val messages = shownFor(project) ?: return
        if (!messages.add(message)) return
        NotificationGroupManager.getInstance().getNotificationGroup(GROUP_ID)
            .createNotification("Code Sticker", message, type)
            .notify(project)
    }

    /** 이 프로젝트에서 보여준 메시지. 프로젝트가 닫혔거나 닫히는 중이면 null(알리지 않는다). 테스트에서도 부른다. */
    internal fun shownFor(project: Project): MutableSet<String>? {
        if (project.isDisposed) return null
        shown[project]?.let { return it }
        val messages = ConcurrentHashMap.newKeySet<String>()
        if (shown.putIfAbsent(project, messages) != null) return shown[project]
        // 닫히는 중이라 등록할 수 없으면 기록을 남기지 않는다.
        if (!Disposer.tryRegister(project) { shown.remove(project) }) {
            shown.remove(project)
            return null
        }
        return messages
    }

    /** 외부 변경으로 다시 읽은 뒤에는 같은 문제를 다시 알릴 수 있게 한다. */
    fun reset(project: Project) {
        shown[project]?.clear()
    }

    /** 테스트용: 기록을 가진 프로젝트 수. */
    @TestOnly
    internal fun trackedProjectCount(): Int = shown.size
}
