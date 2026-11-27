package dev.codesticker.store

import java.util.TreeMap

/**
 * 한 범위(공유 또는 개인)의 배치를 메모리에 둔다.
 *
 * - ID로 찾고, 소스 파일 경로로도 바로 찾는다. 파일을 열 때 전체 배치를 훑지 않기 위해서다.
 * - 경로는 정렬해 두어, 디렉터리를 옮기거나 지울 때 그 아래 경로만 범위로 찾는다.
 */
internal class PlacementTable {
    private val byId = HashMap<String, PlacementRecord>()
    private val byPath = TreeMap<String, LinkedHashMap<String, PlacementRecord>>()

    val values: Collection<PlacementRecord> get() = byId.values

    val size: Int get() = byId.size

    operator fun get(id: String): PlacementRecord? = byId[id]

    operator fun contains(id: String): Boolean = id in byId

    fun atPath(path: String): Collection<PlacementRecord> = byPath[path]?.values ?: emptyList()

    /** [path] 자신과 그 아래(`path/...`)에 배치가 있는 경로. */
    fun pathsUnder(path: String): List<String> = buildList {
        if (path in byPath) add(path)
        // '/' 다음 문자는 '0'이므로 ["path/", "path0") 범위가 정확히 "path/"로 시작하는 경로다.
        addAll(byPath.subMap("$path/", "${path}0").keys)
    }

    /** @return 같은 ID로 있던 이전 기록 */
    fun put(record: PlacementRecord): PlacementRecord? {
        val old = byId.put(record.id, record)
        if (old != null && old.path != record.path) detach(old)
        byPath.getOrPut(record.path) { LinkedHashMap() }[record.id] = record
        return old
    }

    fun remove(id: String): PlacementRecord? = byId.remove(id)?.also(::detach)

    /** [path]의 배치를 모두 지운다. @return 지운 기록 */
    fun removePath(path: String): List<PlacementRecord> {
        val removed = byPath.remove(path)?.values?.toList() ?: return emptyList()
        removed.forEach { byId.remove(it.id) }
        return removed
    }

    fun clear() {
        byId.clear()
        byPath.clear()
    }

    private fun detach(record: PlacementRecord) {
        val atPath = byPath[record.path] ?: return
        atPath.remove(record.id)
        if (atPath.isEmpty()) byPath.remove(record.path)
    }
}
