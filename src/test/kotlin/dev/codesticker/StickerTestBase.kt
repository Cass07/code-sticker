package dev.codesticker

import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codesticker.editor.StickerEditorService
import dev.codesticker.editor.StickerPlacement
import dev.codesticker.image.StickerImageImporter
import dev.codesticker.store.ImageRecord
import dev.codesticker.store.StickerRepository
import dev.codesticker.store.StickerScope
import dev.codesticker.store.StickerStorage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * 스티커 플랫폼 테스트의 공통 준비.
 * 저장 위치를 임시 디렉터리로 바꾸고, 실제 파일 에디터와 같은 MAIN_EDITOR 에디터를 만든다
 * (fixture 에디터는 UNTYPED라서 플러그인 대상이 아니다).
 */
abstract class StickerTestBase : BasePlatformTestCase() {
    protected lateinit var storageRoot: Path
    protected lateinit var file: VirtualFile
    protected val service get() = project.service<StickerEditorService>()
    protected val repository get() = project.service<StickerRepository>()
    protected val storage get() = StickerStorage(storageRoot)
    private val editors = mutableListOf<EditorEx>()

    override fun setUp() {
        super.setUp()
        storageRoot = Files.createTempDirectory("code-sticker-test")
        file = myFixture.configureByText("Sample.txt", initialText()).virtualFile
        repository.configureForTests(storageRoot, file.parent)
    }

    /** 테스트 파일 내용. 기본은 40줄. */
    protected open fun initialText(): String = (1..40).joinToString("\n") { "line $it with some text" }

    override fun tearDown() {
        try {
            editors.toList().forEach(::closeEditor)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    protected fun openEditor(): EditorEx {
        val document = myFixture.editor.document
        val editor = EditorFactory.getInstance().createEditor(document, project, file, false, EditorKind.MAIN_EDITOR) as EditorEx
        editor.contentComponent.setSize(800, 2000)
        editors += editor
        return editor
    }

    protected fun openEditors(): List<EditorEx> = editors

    protected fun closeEditor(editor: EditorEx) {
        editors -= editor
        EditorFactory.getInstance().releaseEditor(editor)
    }

    protected fun flush() = PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    /** 저장소의 백그라운드 작업(외부 변경 확인, 이미지 정리)이 끝날 때까지 EDT 이벤트를 처리하며 기다린다. */
    protected fun awaitBackground() {
        val deadline = System.currentTimeMillis() + 10_000
        do {
            flush()
            check(System.currentTimeMillis() < deadline) { "background work did not finish" }
            Thread.sleep(5)
        } while (repository.hasBackgroundWorkForTests() || service.hasBackgroundWorkForTests())
        flush()
    }

    /** 테스트 이미지를 저장소에 등록하고 파일도 쓴다. */
    protected fun addImage(width: Int = 40, height: Int = 20): ImageRecord {
        val bytes = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", it)
        }.toByteArray()
        val prepared = StickerImageImporter.prepare(bytes, "test.png")
        storage.writeImageIfMissing(prepared.record, prepared.bytes)
        return repository.addImage(prepared.record)
    }

    protected fun place(
        editor: EditorEx,
        line: Int,
        scope: StickerScope = StickerScope.PERSONAL,
        image: ImageRecord = addImage(),
        id: String = "p$line",
    ): StickerPlacement {
        val document = editor.document
        val offset = document.getLineStartOffset(line) + 5
        val placement = StickerPlacement(
            id = id,
            imageId = image.id,
            scope = scope,
            marker = document.createRangeMarker(offset, offset),
            dx = 1.0, dy = 0.0, width = image.width, height = image.height,
            baseLineHeight = editor.lineHeight,
        )
        service.add(document, placement)
        return placement
    }
}
