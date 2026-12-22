package com.liuyue.homektv

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Collections

class WebDavClientTest {
    private data class FakeEntry(val name: String, val isDir: Boolean, val size: Long = 0L)

    private class FakeWebDavServer(
        private val tree: Map<String, List<FakeEntry>>,
        private val expectedAuth: String? = null,
    ) : AutoCloseable {
        val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val baseUrl: String get() = "http://127.0.0.1:${server.address.port}/dav"

        init {
            server.createContext("/dav") { exchange ->
                val method = exchange.requestMethod
                val rawPath = exchange.requestURI.rawPath
                requests.add("$method $rawPath")
                exchange.requestBody.readBytes()
                if (method != "PROPFIND") {
                    exchange.sendResponseHeaders(405, -1)
                    exchange.close()
                    return@createContext
                }
                if (expectedAuth != null && exchange.requestHeaders.getFirst("Authorization") != expectedAuth) {
                    exchange.sendResponseHeaders(401, -1)
                    exchange.close()
                    return@createContext
                }
                if (exchange.requestHeaders.getFirst("Depth") != "1") {
                    exchange.sendResponseHeaders(400, -1)
                    exchange.close()
                    return@createContext
                }
                val relative = OpenListConfig.relativePathFromHref(rawPath, baseUrl)
                val children = relative?.let { tree[it] }
                if (children == null) {
                    exchange.sendResponseHeaders(404, -1)
                    exchange.close()
                    return@createContext
                }
                val xml = buildMultistatus(relative, children)
                val bytes = xml.toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
                exchange.sendResponseHeaders(207, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            server.start()
        }

        private fun buildMultistatus(dirPath: String, children: List<FakeEntry>): String {
            val builder = StringBuilder()
            builder.append("""<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">""")
            builder.append(responseXml(dirPath, isDir = true, size = 0L))
            for (child in children) {
                val path = OpenListConfig.joinPath(dirPath, child.name)
                builder.append(responseXml(path, child.isDir, child.size))
            }
            builder.append("</d:multistatus>")
            return builder.toString()
        }

        private fun responseXml(path: String, isDir: Boolean, size: Long): String {
            val encoded = OpenListConfig.encodePath(path) + if (isDir && path != "/") "/" else ""
            val resourceType = if (isDir) "<d:collection/>" else ""
            return """
                <d:response>
                  <d:href>/dav$encoded</d:href>
                  <d:propstat>
                    <d:prop>
                      <d:resourcetype>$resourceType</d:resourcetype>
                      <d:getcontentlength>$size</d:getcontentlength>
                    </d:prop>
                    <d:status>HTTP/1.1 200 OK</d:status>
                  </d:propstat>
                </d:response>
            """.trimIndent()
        }

        override fun close() {
            server.stop(0)
        }
    }

    private fun sampleTree(): Map<String, List<FakeEntry>> = mapOf(
        "/" to listOf(
            FakeEntry("音乐", isDir = true),
            FakeEntry("电影", isDir = true),
            FakeEntry("readme.txt", isDir = false, size = 100),
        ),
        "/音乐" to listOf(
            FakeEntry("周杰伦", isDir = true),
            FakeEntry("林俊杰", isDir = true),
        ),
        "/音乐/周杰伦" to listOf(
            FakeEntry("稻香.mkv", isDir = false, size = 104857600),
            FakeEntry("稻香.lrc", isDir = false, size = 2048),
        ),
        "/音乐/林俊杰" to listOf(
            FakeEntry("江南.mp4", isDir = false, size = 52428800),
        ),
        "/电影" to listOf(
            FakeEntry("测试影片.mp4", isDir = false, size = 734003200),
        ),
    )

    @Test
    fun listsDirectoryWithAuthAndSkipsSelfEntry() {
        val auth = OpenListConfig("http://x/dav", "admin", "123456", "/").authorizationHeader()
        FakeWebDavServer(sampleTree(), expectedAuth = auth).use { server ->
            val config = OpenListConfig(server.baseUrl, "admin", "123456", "/")
            val client = WebDavClient(config)

            val entries = client.list("/")
            assertEquals(listOf("音乐", "电影", "readme.txt"), entries.map { it.name })
            assertTrue(entries[0].isDirectory)
            assertEquals(100L, entries[2].sizeBytes)
            assertEquals(1, server.requests.size)
            assertTrue(server.requests[0].startsWith("PROPFIND /dav"))

            val music = client.list("/音乐")
            assertEquals(listOf("周杰伦", "林俊杰"), music.map { it.name })
        }
    }

    @Test
    fun throwsOnUnauthorized() {
        FakeWebDavServer(sampleTree(), expectedAuth = "Basic bogus").use { server ->
            val client = WebDavClient(OpenListConfig(server.baseUrl, "admin", "wrong", "/"))
            val error = runCatching { client.list("/") }.exceptionOrNull()
            assertTrue(error is IOException)
            assertTrue(error!!.message!!.contains("401"))
        }
    }

    @Test
    fun searchesNestedMediaByFileNameAndPath() {
        FakeWebDavServer(sampleTree()).use { server ->
            val client = WebDavClient(OpenListConfig(server.baseUrl, "", "", "/"))

            val byName = client.search("稻香")
            assertEquals(listOf("/音乐/周杰伦/稻香.mkv"), byName.items.map { it.path })
            assertEquals(0, byName.items.count { it.name.endsWith(".lrc") })
            assertEquals(null, byName.error)
            assertFalse(byName.truncated)

            val byPath = client.search("周杰伦")
            assertEquals(listOf("/音乐/周杰伦/稻香.mkv"), byPath.items.map { it.path })

            val multiToken = client.search("音乐 江南")
            assertEquals(listOf("/音乐/林俊杰/江南.mp4"), multiToken.items.map { it.path })

            val none = client.search("不存在的歌")
            assertTrue(none.items.isEmpty())
            assertEquals(null, none.error)
        }
    }

    @Test
    fun cachesDirectoryListingsAcrossSearches() {
        FakeWebDavServer(sampleTree()).use { server ->
            val client = WebDavClient(OpenListConfig(server.baseUrl, "", "", "/"))

            val first = client.search("稻香")
            assertEquals(1, first.items.size)
            val afterFirst = server.requests.size
            assertTrue(afterFirst >= 2)

            val second = client.search("稻香")
            assertEquals(1, second.items.size)
            assertEquals("目录列表应命中缓存，不重复请求", afterFirst, server.requests.size)

            client.clearCache()
            client.search("稻香")
            assertTrue(server.requests.size > afterFirst)
        }
    }

    @Test
    fun reportsErrorWhenRootMissing() {
        FakeWebDavServer(sampleTree()).use { server ->
            val client = WebDavClient(OpenListConfig(server.baseUrl, "", "", "/不存在的根"))
            val outcome = client.search("稻香")
            assertTrue(outcome.items.isEmpty())
            assertNotNull(outcome.error)
            assertTrue(outcome.error!!.contains("404"))
        }
    }

    @Test
    fun respectsResultLimitAndMarksTruncated() {
        val bigTree = mutableMapOf<String, List<FakeEntry>>()
        bigTree["/"] = (0 until 30).map { FakeEntry("目录$it", isDir = true) }
        for (i in 0 until 30) {
            bigTree["/目录$i"] = (0 until 10).map { FakeEntry("歌曲$i-$it.mp4", isDir = false, size = 1024L) }
        }
        FakeWebDavServer(bigTree).use { server ->
            val client = WebDavClient(OpenListConfig(server.baseUrl, "", "", "/"))
            val outcome = client.search("歌曲", maxResults = 12, maxDirs = 100, maxDepth = 3)
            assertEquals(12, outcome.items.size)
            assertTrue(outcome.truncated)
        }
    }

    @Test
    fun followsRedirectWithoutLosingPropfindMethod() {
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        val xml = """<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">
            <d:response><d:href>/dav/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
            <d:response><d:href>/dav/%E7%A8%BB%E9%A6%99.mkv</d:href><d:propstat><d:prop><d:resourcetype/><d:getcontentlength>1024</d:getcontentlength></d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>
        </d:multistatus>"""
        server.createContext("/dav/") { exchange ->
            paths.add("${exchange.requestMethod} ${exchange.requestURI.rawPath}")
            exchange.requestBody.readBytes()
            exchange.responseHeaders.add("Location", "/dav")
            exchange.sendResponseHeaders(301, -1)
            exchange.close()
        }
        server.createContext("/dav") { exchange ->
            paths.add("${exchange.requestMethod} ${exchange.requestURI.rawPath}")
            exchange.requestBody.readBytes()
            val bytes = xml.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
            exchange.sendResponseHeaders(207, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val client = WebDavClient(OpenListConfig("http://127.0.0.1:$port/dav", "", "", "/"))
            val entries = client.list("/")
            assertEquals(listOf("稻香.mkv"), entries.map { it.name })
            assertEquals(listOf("PROPFIND /dav/", "PROPFIND /dav"), paths.toList())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun mapsNetworkErrorsToReadableMessages() {
        assertTrue(WebDavClient.friendlyHttpMessage(401, "Unauthorized").contains("401"))
        assertTrue(WebDavClient.friendlyHttpMessage(401, "Unauthorized").contains("用户名"))
        assertTrue(WebDavClient.friendlyHttpMessage(404, "Not Found").contains("404"))
        assertTrue(WebDavClient.friendlyHttpMessage(405, "Method Not Allowed").contains("PROPFIND"))
        assertTrue(
            WebDavClient.friendlyError(
                java.net.UnknownHostException("pan.example.com"),
                "https://pan.example.com/dav",
            ).contains("域名"),
        )
        assertTrue(
            WebDavClient.friendlyError(
                java.net.SocketTimeoutException("timeout"),
                "https://pan.example.com/dav",
            ).contains("超时"),
        )
        assertTrue(
            WebDavClient.friendlyError(
                java.net.ConnectException("refused"),
                "http://192.168.1.10:5244/dav",
            ).contains("无法连接"),
        )
        assertTrue(
            WebDavClient.friendlyError(
                javax.net.ssl.SSLHandshakeException("bad cert"),
                "https://pan.example.com/dav",
            ).contains("证书"),
        )
    }

    @Test
    fun reportsUnreachableServerWithFriendlyMessage() {
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val client = WebDavClient(OpenListConfig("http://127.0.0.1:$closedPort/dav", "", "", "/"))
        val outcome = client.search("稻香")
        assertTrue(outcome.items.isEmpty())
        assertNotNull(outcome.error)
        assertTrue(outcome.error!!, outcome.error!!.contains("无法连接") || outcome.error!!.contains("连接"))
    }

    @Test
    fun buildsClientForInsecureTlsConfig() {
        val config = OpenListConfig("https://pan.example.com/dav", "u", "p", "/", allowInsecureTls = true)
        assertTrue(config.allowInsecureTls)
        // 构造过程会初始化 trust-all SSLContext，确保不会抛异常
        WebDavClient(config)
    }
}
