package com.liuyue.homektv

/**
 * WebDAV 请求节流器。
 *
 * 目录扫描是并发发出的，OpenList / 反向代理容易按 IP 或频率限流（HTTP 429）。
 * 这里统一控制请求节奏：
 * - 正常时按 intervalMs 间隔放行（默认 180ms，约 5.5 req/s）；
 * - 收到 429/503 时指数退避（上限 maxIntervalMs），同一波并发失败只加倍一次；
 * - 连续成功后缓慢回落，避免长期过慢；
 * - acquire 支持 deadline，超时返回 false，让搜索按时收尾。
 */
class RequestPacer(
    private val initialIntervalMs: Long = DEFAULT_INITIAL_INTERVAL_MS,
    private val maxIntervalMs: Long = DEFAULT_MAX_INTERVAL_MS,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { ms ->
        if (ms > 0) {
            try {
                Thread.sleep(ms)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    },
) {
    private var intervalMs = initialIntervalMs.coerceAtLeast(1L)
    private var nextAllowedAt = 0L
    private var lastPenaltyAt = Long.MIN_VALUE
    private var successStreak = 0

    /** 申请一次请求配额。返回 false 表示到达 deadline 或被中断，调用方应放弃请求。 */
    fun acquire(deadlineAt: Long? = null): Boolean {
        while (true) {
            val sleepMs: Long
            synchronized(this) {
                if (Thread.currentThread().isInterrupted) return false
                val current = now()
                if (deadlineAt != null && current >= deadlineAt) return false
                val waitMs = nextAllowedAt - current
                if (waitMs <= 0) {
                    nextAllowedAt = current + intervalMs
                    return true
                }
                sleepMs = if (deadlineAt != null) minOf(waitMs, deadlineAt - current) else waitMs
            }
            if (sleepMs <= 0) return false
            sleeper(sleepMs)
            if (Thread.currentThread().isInterrupted) return false
            if (deadlineAt != null && now() >= deadlineAt) return false
        }
    }

    /** 收到 429/503 时调用：加倍间隔并推迟下一次放行；retryAfterMs 来自 Retry-After 响应头。 */
    @Synchronized
    fun onThrottled(retryAfterMs: Long? = null) {
        val current = now()
        val sameWave = lastPenaltyAt != Long.MIN_VALUE && current - lastPenaltyAt < PENALTY_WINDOW_MS
        if (!sameWave) {
            intervalMs = minOf(maxIntervalMs, intervalMs * 2)
        }
        lastPenaltyAt = current
        successStreak = 0
        val requested = (retryAfterMs ?: 0L).coerceAtLeast(0L)
        val waitMs = maxOf(intervalMs, minOf(requested, MAX_RETRY_WAIT_MS))
        nextAllowedAt = maxOf(nextAllowedAt, current + waitMs)
    }

    /** 请求成功时调用：连续成功若干次后小幅回落间隔。 */
    @Synchronized
    fun onSuccess() {
        successStreak++
        if (successStreak >= RECOVER_AFTER_SUCCESSES) {
            successStreak = 0
            if (intervalMs > initialIntervalMs) {
                intervalMs = maxOf(initialIntervalMs, intervalMs * 3 / 4)
            }
        }
    }

    /** 当前间隔（毫秒），用于测试与诊断。 */
    @Synchronized
    fun currentIntervalMs(): Long = intervalMs

    companion object {
        const val DEFAULT_INITIAL_INTERVAL_MS = 180L
        const val DEFAULT_MAX_INTERVAL_MS = 2_000L
        const val MAX_RETRY_WAIT_MS = 4_000L
        private const val PENALTY_WINDOW_MS = 1_000L
        private const val RECOVER_AFTER_SUCCESSES = 8
    }
}
