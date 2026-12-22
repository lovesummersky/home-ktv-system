package com.liuyue.homektv

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class SearchOutcome(
    val items: List<WebDavEntry>,
    val scannedDirs: Int,
    val truncated: Boolean,
    val elapsedMs: Long,
    val error: String? = null,
)

/**
 * 极简 WebDAV 客户端：PROPFIND 列目录 + 广度优先遍历实现搜索，兼容 OpenList / AList / Nextcloud 等。
 * 目录结果带内存缓存，重复搜索只补扫新目录。
 */
class WebDavClient(
    val config: OpenListConfig,
    private val http: OkHttpClient = defaultHttpClient(),
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val maxCachedDirs: Int = DEFAULT_MAX_CACHED_DIRS,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedListing(val entries: List<WebDavEntry>, val fetchedAt: Long)

    private val cache = ConcurrentHashMap<String, CachedListing>()

    fun list(path: String, forceRefresh: Boolean = false): List<WebDavEntry> {
        val normalized = OpenListConfig.normalizeRootPath(path)
        if (!forceRefresh) {
            cache[normalized]?.takeIf { now() - it.fetchedAt < cacheTtlMs }?.let { return it.entries }
        }
        val entries = fetchListing(normalized)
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
                    dir to pool.submit(Callable { runCatching { list(dir) } })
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
                            lastError = listing.exceptionOrNull()?.let { rootCauseMessage(it) }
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
        return SearchOutcome(
            items = sorted,
            scannedDirs = scanned,
            truncated = truncated,
            elapsedMs = now() - started,
            error = if (sorted.isEmpty()) lastError else null,
        )
    }

    private fun fetchListing(path: String): List<WebDavEntry> {
        val url = OpenListConfig.buildFileUrl(config.baseUrl, path)
        val requestBuilder = Request.Builder()
            .url(url)
            .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
            .header("Depth", "1")
        config.authorizationHeader()?.let { requestBuilder.header("Authorization", it) }

        http.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("WebDAV ${response.code} ${response.message}".trim())
            }
            val body = response.body?.string().orEmpty()
            val entries = WebDavXml.parseMultistatus(body, config.baseUrl)
            return entries.filterNot { it.path == path }
        }
    }

    private fun rootCauseMessage(error: Throwable): String {
        var current: Throwable = error
        while (current.cause != null && current.cause !== current) {
            current = current.cause!!
        }
        return current.message?.take(120) ?: current.javaClass.simpleName
    }

    companion object {
        const val DEFAULT_MAX_RESULTS = 200
        const val DEFAULT_MAX_DIRS = 240
        const val DEFAULT_MAX_DEPTH = 5
        const val DEFAULT_SEARCH_TIMEOUT_MS = 12_000L
        private const val DEFAULT_CACHE_TTL_MS = 5 * 60_000L
        private const val DEFAULT_MAX_CACHED_DIRS = 1500
        private const val SEARCH_PARALLELISM = 6
        private const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
                "<d:resourcetype/><d:getcontentlength/><d:getcontenttype/><d:getlastmodified/><d:displayname/>" +
                "</d:prop></d:propfind>"

        private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
