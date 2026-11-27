package dev.codesticker.image

import com.intellij.openapi.application.EDT
import com.intellij.openapi.diagnostic.thisLogger
import dev.codesticker.StickerLimits
import dev.codesticker.store.ImageRecord
import dev.codesticker.store.StickerStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import java.awt.image.BufferedImage
import java.nio.file.Files

/**
 * 디코딩한 스티커 이미지를 이미지 ID별로 한 번만 읽어 여러 에디터가 함께 쓴다.
 *
 * - 읽기와 디코딩은 IO 스레드에서 하고, 완료되면 EDT에서 [onLoaded]를 부른다.
 * - 긴 변이 [StickerLimits.CACHED_MAX_SIDE]를 넘는 이미지는 줄여서 보관한다.
 * - 마지막으로 그린([get]) 뒤 [StickerLimits.CACHE_IDLE_RELEASE_MS]가 지나면 해제한다. 정리 작업은
 *   캐시에 이미지가 있을 때만 [StickerLimits.CACHE_SWEEP_INTERVAL_MS]마다 돈다.
 * - 합계가 [StickerLimits.CACHE_MAX_BYTES]를 넘으면 가장 오래 그리지 않은 이미지부터 해제한다.
 * - 해제할 때 [onReleased]를 불러 화면용 축소본도 버리게 한다.
 *
 * 모든 메서드는 EDT에서 호출한다.
 */
class StickerImageCache(
    private val scope: CoroutineScope,
    private val storage: () -> StickerStorage?,
    private val onLoaded: (imageId: String) -> Unit,
    private val onFailed: (record: ImageRecord, error: Throwable) -> Unit,
    private val onReleased: (imageIds: Set<String>) -> Unit = {},
) {
    private class Entry(val image: BufferedImage, var lastUsed: Long) {
        val bytes: Long = image.width.toLong() * image.height * 4
    }

    private val images = LinkedHashMap<String, Entry>()
    private val loading = HashSet<String>()
    private val failed = HashSet<String>()
    private var sweepJob: Job? = null

    /** 테스트에서 시간을 바꿀 수 있다. */
    @set:TestOnly
    internal var clock: () -> Long = System::currentTimeMillis

    /** 읽혀 있으면 돌려주고(마지막 사용 시각 갱신), 아니면 읽기를 시작하고 null을 돌려준다. */
    fun get(record: ImageRecord): BufferedImage? {
        images[record.id]?.let {
            it.lastUsed = clock()
            return it.image
        }
        if (record.id in failed || !loading.add(record.id)) return null
        val storage = storage()
        if (storage == null) {
            loading.remove(record.id)
            return null
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    StickerImageLoader.decodeForDisplay(Files.readAllBytes(storage.imageFile(record)), StickerLimits.CACHED_MAX_SIDE)
                }
            }
            withContext(Dispatchers.EDT) {
                if (!loading.remove(record.id)) return@withContext
                result.fold(
                    onSuccess = {
                        store(record.id, it)
                        onLoaded(record.id)
                    },
                    onFailure = {
                        thisLogger().warn("Could not load sticker image ${record.fileName}", it)
                        failed += record.id
                        onFailed(record, it)
                    },
                )
            }
        }
        return null
    }

    /** 가져오기 직후처럼 이미 디코딩한 이미지를 넣는다. 크면 줄여서 보관한다. */
    fun put(imageId: String, image: BufferedImage) {
        failed -= imageId
        loading -= imageId
        val display = if (maxOf(image.width, image.height) > StickerLimits.CACHED_MAX_SIDE) {
            StickerImageImporter.shrinkToFit(image, StickerLimits.CACHED_MAX_SIDE)
        } else {
            image
        }
        store(imageId, display)
    }

    private fun store(imageId: String, image: BufferedImage) {
        images[imageId] = Entry(image, clock())
        enforceLimit()
        ensureSweeping()
    }

    fun remove(imageId: String) {
        images.remove(imageId)
        failed -= imageId
    }

    /** 외부 변경으로 다시 읽은 뒤 부른다. 사라진 이미지를 버리고, 실패 기록을 지워 다시 시도하게 한다. */
    fun reset(existingIds: Set<String>) {
        val removed = images.keys - existingIds
        images.keys.removeAll(removed)
        failed.clear()
        if (removed.isNotEmpty()) onReleased(removed)
    }

    /** 오래 그리지 않은 이미지를 해제한다. */
    internal fun sweep() {
        val threshold = clock() - StickerLimits.CACHE_IDLE_RELEASE_MS
        release(images.filterValues { it.lastUsed < threshold }.keys)
    }

    private fun enforceLimit() {
        var total = images.values.sumOf { it.bytes }
        if (total <= StickerLimits.CACHE_MAX_BYTES) return
        val released = HashSet<String>()
        // 방금 넣은 이미지는 남긴다(가장 최근 사용).
        for ((id, entry) in images.entries.sortedBy { it.value.lastUsed }.dropLast(1)) {
            if (total <= StickerLimits.CACHE_MAX_BYTES) break
            total -= entry.bytes
            released += id
        }
        release(released)
    }

    private fun release(ids: Set<String>) {
        if (ids.isEmpty()) return
        images.keys.removeAll(ids)
        onReleased(ids)
    }

    private fun ensureSweeping() {
        if (sweepJob?.isActive == true) return
        sweepJob = scope.launch(Dispatchers.EDT) {
            while (images.isNotEmpty()) {
                delay(StickerLimits.CACHE_SWEEP_INTERVAL_MS)
                sweep()
            }
        }
    }

    @TestOnly
    internal fun cachedIds(): Set<String> = images.keys.toSet()

    @TestOnly
    internal fun cachedBytes(): Long = images.values.sumOf { it.bytes }

    @TestOnly
    internal fun isSweeping(): Boolean = sweepJob?.isActive == true
}
