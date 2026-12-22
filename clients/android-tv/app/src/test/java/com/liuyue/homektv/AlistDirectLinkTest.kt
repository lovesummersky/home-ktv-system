package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

class AlistDirectLinkTest {

    @Test
    fun apiRoot_stripsDavSuffix() {
        assertEquals("http://192.168.1.10:5244", AlistDirectLinkResolver.apiRoot("http://192.168.1.10:5244/dav"))
        assertEquals("http://192.168.1.10:5244", AlistDirectLinkResolver.apiRoot("http://192.168.1.10:5244/dav/"))
        assertEquals("https://pan.example.com", AlistDirectLinkResolver.apiRoot("https://pan.example.com/dav"))
        assertEquals("https://pan.example.com", AlistDirectLinkResolver.apiRoot("https://pan.example.com"))
    }

    @Test
    fun apiRoot_keepsCustomMountPath() {
        assertEquals(
            "https://pan.example.com/openlist",
            AlistDirectLinkResolver.apiRoot("https://pan.example.com/openlist/dav"),
        )
    }

    @Test
    fun apiRoot_stripsSubdirectoryAfterDav() {
        // 用户把子目录拼进 baseUrl：API 根必须停在 /dav 之前，否则登录请求发到 /dav/kuake/api 会 404
        assertEquals(
            "https://alist.52088866.xyz",
            AlistDirectLinkResolver.apiRoot("https://alist.52088866.xyz/dav/kuake"),
        )
        assertEquals(
            "https://alist.52088866.xyz",
            AlistDirectLinkResolver.apiRoot("https://alist.52088866.xyz/dav/kuake/"),
        )
        assertEquals(
            "https://pan.example.com/openlist",
            AlistDirectLinkResolver.apiRoot("https://pan.example.com/openlist/dav/音乐/KTV"),
        )
    }

    @Test
    fun apiPath_restoresFullAlistPath() {
        // baseUrl 只到 /dav，item.path 已含子目录
        assertEquals(
            "/kuake/阿杜-Andy.mkv",
            AlistDirectLinkResolver.apiPath("https://alist.52088866.xyz/dav", "/kuake/阿杜-Andy.mkv"),
        )
        // baseUrl 拼进 /dav/kuake，item.path 不含子目录 -> 需补回 kuake
        assertEquals(
            "/kuake/阿杜-Andy.mkv",
            AlistDirectLinkResolver.apiPath("https://alist.52088866.xyz/dav/kuake", "/阿杜-Andy.mkv"),
        )
        // item.path 无前导斜杠
        assertEquals(
            "/kuake/阿杜-Andy.mkv",
            AlistDirectLinkResolver.apiPath("https://alist.52088866.xyz/dav/kuake", "阿杜-Andy.mkv"),
        )
    }

    @Test
    fun parseToken_extractsToken() {
        val body = """{"code":200,"message":"success","data":{"token":"eyJhbGciOi","expired":1700000000}}"""
        assertEquals("eyJhbGciOi", AlistDirectLinkResolver.parseToken(body))
    }

    @Test
    fun parseToken_rejectsFailure() {
        assertNull(AlistDirectLinkResolver.parseToken("""{"code":401,"message":"unauthorized"}"""))
        assertNull(AlistDirectLinkResolver.parseToken(null))
        assertNull(AlistDirectLinkResolver.parseToken("not json"))
    }

    @Test
    fun parseLink_extractsUrlAndRealHeaderShape() {
        // 真实 /api/fs/link 响应：字段是单数 header，值是数组（Go http.Header）
        val body = """{"code":200,"message":"success","data":{"url":"https://pan.quark.cn/xxx?sign=abc","header":{"User-Agent":["Quark/6.0"],"Referer":["https://pan.quark.cn/"],"Cookie":["__puus=abc"],"X-Ignore":["v"]}}}"""
        val link = AlistDirectLinkResolver.parseLink(body)
        assertEquals("https://pan.quark.cn/xxx?sign=abc", link?.url)
        assertEquals("Quark/6.0", link?.userAgent)
        assertEquals("https://pan.quark.cn/", link?.referer)
        assertEquals("__puus=abc", link?.cookie)
    }

    @Test
    fun parseLink_headerLookupIsCaseInsensitiveAndLegacyShape() {
        val body = """{"code":200,"data":{"url":"https://d/link","headers":{"user-agent":"UA","referer":"REF"}}}"""
        val link = AlistDirectLinkResolver.parseLink(body)
        assertEquals("UA", link?.userAgent)
        assertEquals("REF", link?.referer)
        assertNull(link?.cookie)
    }

    @Test
    fun parseFsGet_extractsRawUrlAndAbsolutizes() {
        val absolute = """{"code":200,"data":{"raw_url":"https://cdn.example.com/a.mkv?sign=1","sign":"s:0"}}"""
        assertEquals(
            "https://cdn.example.com/a.mkv?sign=1",
            AlistDirectLinkResolver.parseFsGet(absolute, "https://alist.example.com", "/kuake/a.mkv")?.url,
        )
        val relative = """{"code":200,"data":{"raw_url":"/p/kuake/a.mkv?sign=1","sign":"s:0"}}"""
        assertEquals(
            "https://alist.example.com/p/kuake/a.mkv?sign=1",
            AlistDirectLinkResolver.parseFsGet(relative, "https://alist.example.com", "/kuake/a.mkv")?.url,
        )
    }

    @Test
    fun parseFsGet_fallsBackToSignedProxyUrl() {
        val body = """{"code":200,"data":{"raw_url":"","sign":"abc=:0"}}"""
        assertEquals(
            "https://alist.example.com/p/kuake/%E9%98%BF%E5%AE%9D.mkv?sign=abc=:0",
            AlistDirectLinkResolver.parseFsGet(body, "https://alist.example.com", "/kuake/阿宝.mkv")?.url,
        )
        assertNull(AlistDirectLinkResolver.parseFsGet("""{"code":401,"message":"Guest user is disabled"}""", "https://h", "/a.mkv"))
        assertNull(AlistDirectLinkResolver.parseFsGet(null, "https://h", "/a.mkv"))
    }

    @Test
    fun apiRootAndPath_onlyStripWholeDavSegment() {
        // /davinci 不是 WebDAV 端点，不能误切
        assertEquals(
            "https://pan.example.com/davinci",
            AlistDirectLinkResolver.apiRoot("https://pan.example.com/davinci"),
        )
        // 没有 /dav 段时不拼挂载前缀，item.path 原样作为 API path
        assertEquals(
            "/a.mkv",
            AlistDirectLinkResolver.apiPath("https://pan.example.com/davinci", "/a.mkv"),
        )
        // baseUrl 子目录百分号编码时，API path 要解码
        assertEquals(
            "/音乐/a.mkv",
            AlistDirectLinkResolver.apiPath("https://pan.example.com/dav/%E9%9F%B3%E4%B9%90", "/a.mkv"),
        )
    }

    @Test
    fun parseLink_fallsBackToRawUrl() {
        val body = """{"code":200,"data":{"raw_url":"http://host:5244/d/file?sign=x"}}"""
        assertEquals("http://host:5244/d/file?sign=x", AlistDirectLinkResolver.parseLink(body)?.url)
    }

    @Test
    fun parseLink_rejectsFailureOrMissingUrl() {
        assertNull(AlistDirectLinkResolver.parseLink("""{"code":500,"message":"err"}"""))
        assertNull(AlistDirectLinkResolver.parseLink("""{"code":200,"data":{"header":{}}}"""))
        assertNull(AlistDirectLinkResolver.parseLink(null))
    }

    @Test
    fun preferIPv4_filtersOutIPv6WhenIPv4Present() {
        val v4 = InetAddress.getByName("192.168.1.10")
        val v6 = InetAddress.getByName("2001:db8::1")
        assertTrue(v4 is Inet4Address)
        assertTrue(v6 is Inet6Address)
        val result = AlistDirectLinkResolver.preferIPv4(listOf(v6, v4))
        assertEquals(1, result.size)
        assertTrue(result[0] is Inet4Address)
    }

    @Test
    fun preferIPv4_fallsBackToOriginalWhenNoIPv4() {
        val v6 = InetAddress.getByName("2001:db8::1")
        val result = AlistDirectLinkResolver.preferIPv4(listOf(v6))
        assertEquals(1, result.size)
        assertTrue(result[0] is Inet6Address)
    }

    /** 用拦截器模拟 AList 服务端，按路径返回预置响应，不走真实网络。 */
    private fun fakeClient(responses: Map<String, String>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val request = chain.request()
                val body = responses[request.url.encodedPath]
                    ?: """{"code":404,"message":"not found","data":null}"""
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

    private val config = OpenListConfig(
        baseUrl = "https://alist.example.com/dav/kuake",
        username = "user",
        password = "pass",
        rootPath = "/",
    )

    @Test
    fun resolveDetailed_nonAdminFallsBackToFsGetRawUrl() {
        // fs/link 只允许管理员：普通账号拿到 403 时必须改走 fs/get 的 raw_url
        val client = fakeClient(
            mapOf(
                "/api/auth/login" to """{"code":200,"data":{"token":"tok"}}""",
                "/api/fs/link" to """{"code":403,"message":"Permission denied","data":null}""",
                "/api/fs/get" to """{"code":200,"data":{"raw_url":"/p/kuake/a.mkv?sign=x","sign":"x"}}""",
            ),
        )
        val result = AlistDirectLinkResolver.resolveDetailed(config, "/a.mkv", client)
        assertEquals("https://alist.example.com/p/kuake/a.mkv?sign=x", result.link?.url)
        assertNull(result.error)
    }

    @Test
    fun resolveDetailed_cookieLinkPrefersFsGet() {
        // 直链要求 Cookie 时 libVLC 发不了，优先用 fs/get 的代理地址
        val client = fakeClient(
            mapOf(
                "/api/auth/login" to """{"code":200,"data":{"token":"tok"}}""",
                "/api/fs/link" to """{"code":200,"data":{"url":"https://pan.quark.cn/a?sign=1","header":{"User-Agent":["UA"],"Cookie":["__puus=abc"]}}}""",
                "/api/fs/get" to """{"code":200,"data":{"raw_url":"https://alist.example.com/p/kuake/a.mkv?sign=x"}}""",
            ),
        )
        val result = AlistDirectLinkResolver.resolveDetailed(config, "/a.mkv", client)
        assertEquals("https://alist.example.com/p/kuake/a.mkv?sign=x", result.link?.url)
    }

    @Test
    fun resolveDetailed_adminLinkCarriesUserAgentAndReferer() {
        val client = fakeClient(
            mapOf(
                "/api/auth/login" to """{"code":200,"data":{"token":"tok"}}""",
                "/api/fs/link" to """{"code":200,"data":{"url":"https://pan.quark.cn/a?sign=1","header":{"User-Agent":["Quark/6.0"],"Referer":["https://pan.quark.cn/"]}}}""",
            ),
        )
        val result = AlistDirectLinkResolver.resolveDetailed(config, "/a.mkv", client)
        assertEquals("https://pan.quark.cn/a?sign=1", result.link?.url)
        assertEquals("Quark/6.0", result.link?.userAgent)
        assertEquals("https://pan.quark.cn/", result.link?.referer)
    }

    @Test
    fun resolveDetailed_loginFailureShowsServerMessage() {
        val client = fakeClient(
            mapOf("/api/auth/login" to """{"code":401,"message":"Invalid username or password","data":null}"""),
        )
        val result = AlistDirectLinkResolver.resolveDetailed(config, "/a.mkv", client)
        assertNull(result.link)
        assertEquals(true, result.error?.contains("Invalid username or password"))
    }
}
