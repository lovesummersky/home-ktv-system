package com.liuyue.homektv

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class SearchOutcome(
    val items: List<WebDavEntry>,
    val scannedDirs: Int,
    val truncated: Boolean,
    val elapsedMs: Long,
    val error: String? = null,
)

/** 已转成中文可读文案的 WebDAV 错误。 */
class WebDavException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 极简 WebDAV 客户端：PROPFIND 列目录 + 广度优先遍历实现搜索，兼容 OpenList / AList / Nextcloud 等。
 * 目录结果带内存缓存，重复搜索只补扫新目录。
 * 同时支持局域网与公网远程地址：自动跟随 301/302/307/308 重定向，超时按远程网络放宽，可选忽略自签名证书。
 */
class WebDavClient(
    val config: OpenListConfig,
    private val http: OkHttpClient = defaultHttpClient(config.allowInsecureTls),
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val maxCachedDirs: Int = DEFAULT_MAX_CACHED_DIRS,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val pacer: RequestPacer = RequestPacer(),
) {
    private data class CachedListing(val entries: List<WebDavEntry>, val fetchedAt: Long)

    private data class ListingResult(
        val entries: List<WebDavEntry>? = null,
        val redirectTo: String? = null,
    )

    private val cache = ConcurrentHashMap<String, CachedListing>()

    fun list(path: String, forceRefresh: Boolean = false, deadlineAt: Long? = null): List<WebDavEntry> {
        val normalized = OpenListConfig.normalizeRootPath(path)
        if (!forceRefresh) {
            cache[normalized]?.takeIf { now() - it.fetchedAt < cacheTtlMs }?.let { return it.entries }
        }
        val entries = fetchListing(normalized, deadlineAt)
        if (cache.size >= maxCachedDirs) cache.clear()
        cache[normalized] = CachedListing(entries, now())
        return entries
    }

    fun clearCache() {
        cache.clear()
    }

    fun testConnection(): List<WebDavEntry> = list(config.rootPath, forceRefresh = true)

    /**
     * 在 rootPath 下按层并行扫描目录，返回路径或文件名命中关键词的媒体文件。
     */
    fun search(
        keyword: String,
        rootPath: String = config.rootPath,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        maxDirs: Int = DEFAULT_MAX_DIRS,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
        timeoutMs: Long = DEFAULT_SEARCH_TIMEOUT_MS,
    ): SearchOutcome {
        val started = now()
        val deadline = started + timeoutMs
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return SearchOutcome(emptyList(), 0, false, 0L)

        val root = OpenListConfig.normalizeRootPath(rootPath)
        val results = mutableListOf<WebDavEntry>()
        val seenDirs = HashSet<String>().apply { add(root) }
        var frontier = listOf(root)
        var scanned = 0
        var truncated = false
        var lastError: String? = null
        var depth = 0
        val pool = Executors.newFixedThreadPool(SEARCH_PARALLELISM) { runnable ->
            Thread(runnable, "webdav-search").apply { isDaemon = true }
        }

        try {
            while (frontier.isNotEmpty() && depth <= maxDepth) {
                if (results.size >= maxResults || scanned >= maxDirs || now() >= deadline) {
                    truncated = true
                    break
                }
                val remaining = maxDirs - scanned
                val batch = if (frontier.size > remaining) {
                    truncated = true
                    frontier.take(remaining)
                } else {
                    frontier
                }
                val futures = batch.map { dir ->
                    dir to pool.submit(Callable { runCatching { list(dir, deadlineAt = deadline) } })
                }
                val nextFrontier = mutableListOf<String>()
                var stop = false
                for ((dir, future) in futures) {
                    if (now() >= deadline) {
                        truncated = true
                        future.cancel(true)
                        continue
                    }
                    val waitMs = (deadline - now()).coerceAtLeast(1L)
                    val listing = runCatching { future.get(waitMs, TimeUnit.MILLISECONDS) }.getOrElse { error ->
                        future.cancel(true)
                        Result.failure<List<WebDavEntry>>(error)
                    }
                    scanned++
                    val entries = listing.getOrNull()
                    if (entries == null) {
                        if (lastError == null) {
                            lastError = listing.exceptionOrNull()?.let { readableErrorMessage(it) }
                        }
                        continue
                    }
                    for (entry in entries) {
                        if (entry.path == dir) continue
                        if (entry.isDirectory) {
                            if (seenDirs.size < maxDirs && seenDirs.add(entry.path)) {
                                nextFrontier.add(entry.path)
                            }
                            continue
                        }
                        if (!MediaFiles.isMedia(entry.name)) continue
                        if (!MediaFiles.matches(entry.path, trimmed)) continue
                        results.add(entry)
                        if (results.size >= maxResults) {
                            truncated = true
                            stop = true
                            break
                        }
                    }
                    if (stop) break
                }
                frontier = nextFrontier
                depth++
                if (stop) break
            }
        } finally {
            pool.shutdownNow()
        }

        val sorted = MediaFiles.sortForQuery(results, trimmed)
        val error = when {
            sorted.isEmpty() -> lastError
            // 部分目录被限流时结果可能不完整，提示用户但保留已扫到的内容
            lastError != null && isThrottleMessage(lastError) ->
                "部分目录被限流，结果可能不完整：$lastError"

            else -> null
        }
        return SearchOutcome(
            items = sorted,
            scannedDirs = scanned,
            truncated = truncated,
            elapsedMs = now() - started,
            error = error,
        )
    }

    private fun isThrottleMessage(message: String): Boolean {
        return message.contains("429") || message.contains("频繁") || message.contains("503")
    }

    private fun fetchListing(path: String, deadlineAt: Long?): List<WebDavEntry> {
        val effectiveDeadline = deadlineAt ?: (now() + DEFAULT_LIST_DEADLINE_MS)
        var currentUrl = OpenListConfig.buildFileUrl(config.baseUrl, path)
        var redirects = 0
        while (true) {
            val result = requestListing(currentUrl, path, effectiveDeadline)
            val target = result.redirectTo
            if (target == null) return result.entries.orEmpty()
            redirects++
            if (redirects > MAX_REDIRECTS) throw WebDavException("WebDAV 重定向次数过多，请检查地址")
            currentUrl = target
        }
    }

    private fun requestListing(url: String, path: String, deadlineAt: Long): ListingResult {
        var throttleAttempts = 0
        while (true) {
            if (!pacer.acquire(deadlineAt)) {
                throw WebDavException("WebDAV 请求排队超时：请稍后重试或缩小搜索根目录")
            }
            val requestBuilder = Request.Builder()
                .url(url)
                .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                .header("Depth", "1")
            // 跨域重定向时不带凭据，避免把账号密码发到别的站点
            if (OpenListConfig.sameOrigin(url, config.baseUrl)) {
                config.authorizationHeader()?.let { requestBuilder.header("Authorization", it) }
            }

            val response = try {
                http.newCall(requestBuilder.build()).execute()
            } catch (error: IOException) {
                throw WebDavException(friendlyError(error, url), error)
            }

            var retryAfterMs: Long? = null
            var throttled = false
            var errorMessage: String? = null
            var listing: ListingResult? = null

            response.use { res ->
                when {
                    res.code == 429 || res.code == 503 -> {
                        retryAfterMs = parseRetryAfterMs(res.header("Retry-After"))
                        errorMessage = friendlyHttpMessage(res.code, res.message)
                        throttled = true
                    }

                    res.code in REDIRECT_CODES -> {
                        val location = res.header("Location")
                        if (location.isNullOrBlank()) {
                            errorMessage = "WebDAV ${res.code} 重定向缺少 Location 响应头"
                        } else {
                            listing = ListingResult(redirectTo = OpenListConfig.resolveRedirect(url, location))
                        }
                    }

                    !res.isSuccessful -> errorMessage = friendlyHttpMessage(res.code, res.message)

                    else -> {
                        val body = res.body?.string().orEmpty()
                        val entries = WebDavXml.parseMultistatus(body, config.baseUrl)
                        listing = ListingResult(entries = entries.filterNot { it.path == path })
                    }
                }
            }

            listing?.let { result ->
                pacer.onSuccess()
                return result
            }

            if (throttled) {
                val waitMs = minOf(retryAfterMs ?: 0L, RequestPacer.MAX_RETRY_WAIT_MS)
                val canRetry = throttleAttempts < MAX_THROTTLE_RETRIES && now() + waitMs < deadlineAt
                pacer.onThrottled(retryAfterMs)
                if (canRetry) {
                    throttleAttempts++
                    continue
                }
            }
            throw WebDavException(errorMessage ?: "WebDAV 请求失败")
        }
    }

    private fun readableErrorMessage(error: Throwable): String {
        var current: Throwable? = error
        while (current != null) {
            if (current is WebDavException) {
                return current.message?.take(120) ?: "WebDAV 请求失败"
            }
            current = current.cause
        }
        return friendlyError(rootCause(error), config.baseUrl)
    }

    private fun rootCause(error: Throwable): Throwable {
        var current: Throwable = error
        while (current.cause != null && current.cause !== current) {
            current = current.cause!!
        }
        return current
    }

    companion object {
        const val DEFAULT_MAX_RESULTS = 200
        const val DEFAULT_MAX_DIRS = 240
        const val DEFAULT_MAX_DEPTH = 5
        const val DEFAULT_SEARCH_TIMEOUT_MS = 20_000L
        private const val DEFAULT_CACHE_TTL_MS = 5 * 60_000L
        private const val DEFAULT_MAX_CACHED_DIRS = 1500
        // 并发从 6 降到 3：配合 RequestPacer 节流，避免触发 OpenList 的 429 限流
        private const val SEARCH_PARALLELISM = 3
        private const val MAX_REDIRECTS = 4
        // 429/503 时最多重试次数（不含首次请求）
        private const val MAX_THROTTLE_RETRIES = 3
        private const val DEFAULT_LIST_DEADLINE_MS = 30_000L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
                "<d:resourcetype/><d:getcontentlength/><d:getcontenttype/><d:getlastmodified/><d:displayname/>" +
                "</d:prop></d:propfind>"

        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()

        fun defaultHttpClient(allowInsecureTls: Boolean = false): OkHttpClient {
            val builder = OkHttpClient.Builder()
                // 远程公网地址延迟明显高于局域网，超时放宽
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
            if (allowInsecureTls) {
                val trustAll = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
                builder.sslSocketFactory(sslContext.socketFactory, trustAll)
                builder.hostnameVerifier { _, _ -> true }
            }
            return builder.build()
        }

        fun friendlyHttpMessage(code: Int, statusMessage: String): String {
            return when (code) {
                401 -> "WebDAV 401 未授权：请检查用户名和密码"
                403 -> "WebDAV 403 无权限访问"
                404 -> "WebDAV 404 路径不存在：请检查 WebDAV 地址与搜索根目录"
                405 -> "WebDAV 405 不支持 PROPFIND：该地址可能不是 WebDAV 端点"
                429 -> "WebDAV 429 请求过于频繁：OpenList 限流，已自动退避重试仍失败，请稍后再试或把搜索根目录设小一些"
                503 -> "WebDAV 503 服务暂时不可用：已自动重试仍失败，请稍后再试"
                in 500..599 -> "WebDAV $code 服务器内部错误"
                else -> {
                    val detail = statusMessage.trim()
                    if (detail.isEmpty()) "WebDAV $code 请求失败" else "WebDAV $code $detail"
                }
            }
        }

        /** 解析 Retry-After 响应头：支持秒数与 HTTP-date，解析不出返回 null。 */
        fun parseRetryAfterMs(raw: String?): Long? {
            val value = raw?.trim().orEmpty()
            if (value.isEmpty()) return null
            value.toLongOrNull()?.let { seconds ->
                return (seconds.coerceAtLeast(0L) * 1000L).coerceAtMost(Long.MAX_VALUE)
            }
            return runCatching {
                val format = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
                format.timeZone = java.util.TimeZone.getTimeZone("GMT")
                val at = format.parse(value)?.time ?: return@runCatching null
                (at - System.currentTimeMillis()).coerceAtLeast(0L)
            }.getOrNull()
        }

        fun friendlyError(error: Throwable, url: String): String {
            val host = runCatching { URI(url).host }.getOrNull().orEmpty()
            return when (error) {
                is java.net.UnknownHostException ->
                    "无法解析域名 ${host.ifEmpty { "（地址有误）" }}：请检查网络或域名拼写"
                is java.net.SocketTimeoutException ->
                    "连接超时：远程服务器响应过慢或当前网络不可达"
                is java.net.ConnectException ->
                    "无法连接到 ${host.ifEmpty { "服务器" }}：请检查地址、端口与防火墙"
                is java.net.NoRouteToHostException ->
                    "网络不可达：请检查当前网络连接"
                is SSLException ->
                    "HTTPS 证书校验失败：自签名证书可在「网盘设置」勾选忽略证书校验"
                else -> error.message?.take(120) ?: error.javaClass.simpleName
            }
        }
    }
}
