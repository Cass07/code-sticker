package dev.codesticker.store

import dev.codesticker.anchor.LineAnchor

/** 배치의 공유 범위. */
enum class StickerScope { SHARED, PERSONAL }

/** Tool Window의 논리 폴더. 공유와 개인이 함께 쓴다. */
data class FolderRecord(val id: String, val name: String, val parentId: String?)

/**
 * 스티커 이미지. 이미지 파일은 항상 공유 디렉터리의 `images/`에 둔다.
 *
 * @property id 원본 파일 내용의 SHA-256 (중복 방지)
 * @property fileName `images/` 안의 파일 이름. 항상 `<id>.<확장자>` 형식이다.
 * @property width 저장된 이미지의 픽셀 너비
 * @property height 저장된 이미지의 픽셀 높이
 */
data class ImageRecord(
    val id: String,
    val name: String,
    val fileName: String,
    val width: Int,
    val height: Int,
    val folderId: String?,
)

/**
 * 저장되는 배치 하나.
 *
 * @property path 프로젝트 기준 상대 경로 (`/` 구분)
 * @property lost 위치를 다시 찾지 못해 보관 중인 상태. 공유 배치는 이 값을 공유 파일에 쓰지 않고
 *   같은 소스 파일의 개인 배치 파일([PlacementFile.lostShared])에 둔다.
 */
data class PlacementRecord(
    val id: String,
    val imageId: String,
    val path: String,
    val anchor: LineAnchor,
    val dx: Double,
    val dy: Double,
    val width: Int,
    val height: Int,
    val baseLineHeight: Int,
    val z: Long,
    val lost: Boolean = false,
)

/**
 * 범위(공유/개인)와 함께 다루는 배치 기록. 같은 배치가 공유와 개인에 모두 있을 수 있어 범위가 함께 다닌다.
 * 구조 분해(`val (record, scope) = ...`)로도 쓴다.
 */
data class ScopedPlacement(val record: PlacementRecord, val scope: StickerScope)

/** `stickers.json`의 내용. 배치는 소스 파일별 배치 파일([PlacementFile])에 둔다. */
data class SharedData(
    val folders: List<FolderRecord> = emptyList(),
    val images: List<ImageRecord> = emptyList(),
)

/**
 * 소스 파일 하나의 배치 파일 (`placements/<pathHash>.json`). 공유와 개인 디렉터리에 같은 이름으로 하나씩 있을 수 있다.
 *
 * @property path 소스 파일의 프로젝트 기준 상대 경로. [placements]의 경로는 모두 이 값이다.
 * @property lostShared 개인 파일에만 쓴다. 이 소스 파일에 있는 공유 배치 중 "위치 잃음" 상태인 것의 ID.
 *   이 상태는 내 작업 환경에서 관찰한 것이므로 공유 파일이 아니라 개인 파일에 둔다.
 *   브랜치 전환으로 생긴 상태가 팀에 커밋되지 않게 하기 위해서다.
 */
data class PlacementFile(
    val path: String,
    val placements: List<PlacementRecord> = emptyList(),
    val lostShared: Set<String> = emptySet(),
)
