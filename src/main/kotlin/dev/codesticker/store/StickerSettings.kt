package dev.codesticker.store

import com.intellij.openapi.components.BaseState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros

/** 개인 UI 상태. `workspace.xml`에 저장하며 공유하지 않는다. */
@Service(Service.Level.PROJECT)
@State(name = "CodeStickerSettings", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class StickerSettings : SimplePersistentStateComponent<StickerSettings.SettingsState>(SettingsState()) {
    class SettingsState : BaseState() {
        /** 새 배치를 공유로 넣을지. 기본은 개인이다. Tool Window 툴바의 토글과 연결한다 (6단계). */
        var newPlacementsShared by property(false)

        /** 에디터에 스티커를 표시할지. 툴 메뉴와 Tool Window 툴바의 토글과 연결한다. */
        var stickersVisible by property(true)
    }

    var newPlacementScope: StickerScope
        get() = if (state.newPlacementsShared) StickerScope.SHARED else StickerScope.PERSONAL
        set(value) {
            state.newPlacementsShared = value == StickerScope.SHARED
        }
}
