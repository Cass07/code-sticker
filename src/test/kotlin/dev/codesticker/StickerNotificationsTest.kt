package dev.codesticker

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.lang.reflect.Proxy

/** 알림 기록이 닫은 프로젝트를 붙잡지 않는지. */
class StickerNotificationsTest : BasePlatformTestCase() {
    /** 닫을 수 있는 가짜 프로젝트. 테스트 프로젝트는 테스트 사이에 다시 쓰므로 직접 닫을 수 없다. */
    private fun fakeProject(): Project {
        lateinit var proxy: Project
        var disposed = false
        proxy = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Project::class.java)) { _, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "fake project"
                "dispose" -> { disposed = true; null }
                "isDisposed" -> disposed
                else -> if (method.returnType == Boolean::class.javaPrimitiveType) false else null
            }
        } as Project
        return proxy
    }

    fun testRecordIsDroppedWhenTheProjectIsDisposed() {
        val before = StickerNotifications.trackedProjectCount()
        val project = fakeProject()
        val messages = checkNotNull(StickerNotifications.shownFor(project))
        messages += "a problem"
        assertSame(messages, StickerNotifications.shownFor(project))
        assertEquals(before + 1, StickerNotifications.trackedProjectCount())

        Disposer.dispose(project)
        assertEquals(before, StickerNotifications.trackedProjectCount())
        assertNull("a disposed project gets no new record", StickerNotifications.shownFor(project))
        assertEquals(before, StickerNotifications.trackedProjectCount())
    }

    fun testSameMessageIsShownOncePerProjectUntilReset() {
        StickerNotifications.reset(project)
        StickerNotifications.warn(project, "only once")
        assertTrue("only once" in checkNotNull(StickerNotifications.shownFor(project)))
        StickerNotifications.reset(project)
        assertTrue(checkNotNull(StickerNotifications.shownFor(project)).isEmpty())
    }
}
