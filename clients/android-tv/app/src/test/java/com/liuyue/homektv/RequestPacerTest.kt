package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestPacerTest {
    private class FakeClock(var time: Long = 0L) {
        val sleeps = mutableListOf<Long>()
        fun now(): Long = time
        fun sleep(ms: Long) {
            sleeps.add(ms)
            time += ms
        }
    }

    @Test
    fun spacesOutRequestsByInitialInterval() {
        val clock = FakeClock()
        val pacer = RequestPacer(initialIntervalMs = 100L, maxIntervalMs = 800L, now = clock::now, sleeper = clock::sleep)

        assertTrue(pacer.acquire())
        assertEquals(0L, clock.time)
        assertTrue(pacer.acquire())
        assertEquals(100L, clock.time)
        assertTrue(pacer.acquire())
        assertEquals(200L, clock.time)
        assertEquals(listOf(100L, 100L), clock.sleeps)
    }

    @Test
    fun doublesIntervalOnThrottleAndCapsAtMax() {
        val clock = FakeClock()
        val pacer = RequestPacer(initialIntervalMs = 100L, maxIntervalMs = 500L, now = clock::now, sleeper = clock::sleep)

        pacer.onThrottled()
        assertEquals(200L, pacer.currentIntervalMs())
        // 同一波（1 秒内）重复上报不重复加倍
        pacer.onThrottled()
        assertEquals(200L, pacer.currentIntervalMs())

        clock.time += 2_000L
        pacer.onThrottled()
        assertEquals(400L, pacer.currentIntervalMs())

        clock.time += 2_000L
        pacer.onThrottled()
        assertEquals(500L, pacer.currentIntervalMs())
    }

    @Test
    fun respectsRetryAfterHeaderWhenLongerThanInterval() {
        val clock = FakeClock()
        val pacer = RequestPacer(initialIntervalMs = 100L, maxIntervalMs = 2_000L, now = clock::now, sleeper = clock::sleep)

        pacer.onThrottled(retryAfterMs = 1_500L)
        assertTrue(pacer.acquire())
        assertTrue("应等待 Retry-After 指定的 1500ms，实际 ${clock.time}", clock.time >= 1_500L)
    }

    @Test
    fun capsRetryAfterWait() {
        val clock = FakeClock()
        val pacer = RequestPacer(initialIntervalMs = 100L, maxIntervalMs = 2_000L, now = clock::now, sleeper = clock::sleep)

        pacer.onThrottled(retryAfterMs = 60_000L)
        assertTrue(pacer.acquire())
        assertEquals(RequestPacer.MAX_RETRY_WAIT_MS, clock.time)
    }

    @Test
    fun acquireReturnsFalseWhenDeadlineReached() {
        val clock = FakeClock()
        val pacer = RequestPacer(initialIntervalMs = 100L, maxIntervalMs = 800L, now = clock::now, sleeper = clock::sleep)

        assertTrue(pacer.acquire())
        // 下一次配额在 100ms 之后，但 deadline 只剩 40ms
        assertFalse(pacer.acquire(deadlineAt = 40L))
    }

    @Test
    fun recoversIntervalAfterSuccessStreak() {
        val clock = FakeClock()
        val pacer = RequestPacer(initialIntervalMs = 100L, maxIntervalMs = 800L, now = clock::now, sleeper = clock::sleep)

        pacer.onThrottled()
        assertEquals(200L, pacer.currentIntervalMs())
        repeat(7) { pacer.onSuccess() }
        assertEquals(200L, pacer.currentIntervalMs())
        pacer.onSuccess()
        assertEquals(150L, pacer.currentIntervalMs())
    }
}
