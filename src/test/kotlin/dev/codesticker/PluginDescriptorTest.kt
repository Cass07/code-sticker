package dev.codesticker

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.fixtures.BasePlatformTestCase

/** 1단계 확인용: 플러그인 설명자가 테스트 IDE에 로드되는지 확인한다. */
class PluginDescriptorTest : BasePlatformTestCase() {
    fun testPluginIsLoaded() {
        val plugin = PluginManagerCore.getPlugin(PluginId.getId("code-sticker"))
        assertNotNull("code-sticker plugin should be loaded", plugin)
        assertEquals("code-sticker", plugin!!.name)
        // 어떤 플랫폼에서 테스트가 돌았는지 결과에 남긴다 (8단계 호환성 확인).
        println("[platform] ${com.intellij.openapi.application.ApplicationInfo.getInstance().build}")
    }
}
