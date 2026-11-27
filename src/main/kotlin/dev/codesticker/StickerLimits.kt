package dev.codesticker

/** 크기와 입력 제한. 나중에 바꿀 수 있도록 한곳에 모아 둔다. */
object StickerLimits {
    /** 배치 크기의 최솟값 (이미지 픽셀 단위). */
    const val MIN_SIZE = 10

    /** 배치 크기의 최댓값 (이미지 픽셀 단위). */
    const val MAX_SIZE = 300

    /** 디코딩 전에 확인하는 최대 픽셀 수. */
    const val MAX_PIXELS = 16_000_000L

    /** 이 크기 이상이면 가져올 때 축소해 PNG로 저장한다. */
    const val SHRINK_THRESHOLD_BYTES = 2L * 1024 * 1024

    /**
     * 화면용으로 메모리에 보관하는 이미지의 긴 변 최댓값. 최대 배치 크기에 글꼴 확대·HiDPI 여유 2배를 둔다.
     * 원본이 이보다 크면 디코딩할 때 줄인다.
     */
    const val CACHED_MAX_SIDE = MAX_SIZE * 2

    /** 마지막으로 그린 뒤 이 시간이 지나면 디코딩한 이미지를 해제한다. */
    const val CACHE_IDLE_RELEASE_MS = 30L * 60 * 1000

    /** 캐시 정리 주기. 캐시가 비어 있으면 돌지 않는다. */
    const val CACHE_SWEEP_INTERVAL_MS = 5L * 60 * 1000

    /**
     * 디코딩한 이미지 캐시의 메모리 상한. 넘으면 가장 오래 그리지 않은 이미지부터 해제한다.
     * 이미지 하나는 최대 600×600×4 = 약 1.4 MiB이므로 약 45개 분량이다 (7단계 측정 결과로 정함).
     */
    const val CACHE_MAX_BYTES = 64L * 1024 * 1024

    /** 가져오기를 허용하는 최대 파일 크기. 디코딩 전 픽셀 수 제한과 함께 쓴다. */
    const val MAX_FILE_BYTES = 64L * 1024 * 1024
}
