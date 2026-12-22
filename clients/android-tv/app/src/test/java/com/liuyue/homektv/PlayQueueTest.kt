package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayQueueTest {
    private fun item(name: String) = QueueItem("/音乐/$name.mkv", name)

    @Test
    fun playNowStartsEmptyQueue() {
        val queue = PlayQueue()
        assertNull(queue.current)
        assertEquals(-1, queue.currentIndex)

        queue.playNow(item("A"))
        assertEquals("A", queue.current?.name)
        assertEquals(0, queue.currentIndex)
        assertEquals(1, queue.size)
    }

    @Test
    fun playNowInsertsAfterCurrentAndKeepsOrder() {
        val queue = PlayQueue()
        queue.playNow(item("A"))
        queue.enqueue(item("B"))
        queue.enqueue(item("C"))
        // 当前是 A，立即播放 D 应插到 A 之后并成为当前项
        queue.playNow(item("D"))
        assertEquals(listOf("A", "D", "B", "C"), queue.snapshot().map { it.name })
        assertEquals(1, queue.currentIndex)

        // 下一首按插入后的顺序走
        assertEquals("B", queue.next()?.name)
        assertEquals("C", queue.next()?.name)
        assertNull(queue.next())
    }

    @Test
    fun enqueueDeduplicatesAndNextPreviousWalkQueue() {
        val queue = PlayQueue()
        queue.playNow(item("A"))
        assertFalse(queue.enqueue(item("A")))
        assertTrue(queue.enqueue(item("B")))
        assertEquals(2, queue.size)

        assertEquals("B", queue.next()?.name)
        assertEquals("A", queue.previous()?.name)
        assertNull(queue.previous())
    }

    @Test
    fun removingCurrentSelectsNeighbour() {
        val queue = PlayQueue()
        queue.playNow(item("A"))
        queue.enqueue(item("B"))
        queue.enqueue(item("C"))
        queue.next() // B

        assertTrue(queue.removeAt(1))
        assertEquals(listOf("A", "C"), queue.snapshot().map { it.name })
        assertEquals(1, queue.currentIndex)
        assertEquals("C", queue.current?.name)

        queue.next() // C
        assertTrue(queue.removeAt(1))
        assertEquals(0, queue.currentIndex)
        assertEquals("A", queue.current?.name)
    }

    @Test
    fun selectAndClearResetState() {
        val queue = PlayQueue()
        queue.playNow(item("A"))
        queue.enqueue(item("B"))
        assertEquals("A", queue.select(0)?.name)
        assertNull(queue.select(5))
        queue.clear()
        assertEquals(-1, queue.currentIndex)
        assertNull(queue.current)
    }

    @Test
    fun playingSameItemAgainMovesItToCurrent() {
        val queue = PlayQueue()
        queue.playNow(item("A"))
        queue.enqueue(item("B"))
        queue.playNow(item("A"))
        assertEquals(listOf("A", "B"), queue.snapshot().map { it.name })
        assertEquals(0, queue.currentIndex)
    }
}
