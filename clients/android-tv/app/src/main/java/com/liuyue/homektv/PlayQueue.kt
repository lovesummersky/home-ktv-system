package com.liuyue.homektv

data class QueueItem(
    val path: String,
    val name: String,
)

/** 播放队列，纯内存模型，便于单测。 */
class PlayQueue {
    private val items = mutableListOf<QueueItem>()

    var currentIndex: Int = -1
        private set

    val size: Int
        get() = items.size

    val current: QueueItem?
        get() = items.getOrNull(currentIndex)

    fun snapshot(): List<QueueItem> = items.toList()

    /** 立即播放：同一路径已在队列中时移动到当前项之后并成为当前项。 */
    fun playNow(item: QueueItem): QueueItem {
        val existing = items.indexOfFirst { it.path == item.path }
        if (existing >= 0 && existing == currentIndex) return item
        if (existing >= 0) {
            items.removeAt(existing)
            if (existing < currentIndex) currentIndex--
        }
        val insertAt = if (currentIndex in items.indices) currentIndex + 1 else items.size
        items.add(insertAt, item)
        currentIndex = insertAt
        return item
    }

    /** 追加到队尾，重复路径忽略。返回是否新增。 */
    fun enqueue(item: QueueItem): Boolean {
        if (items.any { it.path == item.path }) return false
        items.add(item)
        return true
    }

    fun next(): QueueItem? {
        if (currentIndex + 1 in items.indices) {
            currentIndex++
            return items[currentIndex]
        }
        return null
    }

    fun previous(): QueueItem? {
        if (currentIndex - 1 in items.indices) {
            currentIndex--
            return items[currentIndex]
        }
        return null
    }

    fun select(index: Int): QueueItem? {
        if (index !in items.indices) return null
        currentIndex = index
        return items[currentIndex]
    }

    fun removeAt(index: Int): Boolean {
        if (index !in items.indices) return false
        items.removeAt(index)
        currentIndex = when {
            items.isEmpty() -> -1
            index < currentIndex -> currentIndex - 1
            index == currentIndex -> currentIndex.coerceAtMost(items.size - 1)
            else -> currentIndex
        }
        return true
    }

    fun clear() {
        items.clear()
        currentIndex = -1
    }
}
