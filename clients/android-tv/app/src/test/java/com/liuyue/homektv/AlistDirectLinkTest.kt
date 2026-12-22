package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun parseLink_extractsUrlAndHeaders() {
        val body = """{"code":200,"data":{"url":"https://pan.quark.cn/xxx?sign=abc","headers":{"User-Agent":"Quark/6.0","Referer":"https://pan.quark.cn/","X-Ignore":"v"}}}"""
        val link = AlistDirectLinkResolver.parseLink(body)
        assertEquals("https://pan.quark.cn/xxx?sign=abc", link?.url)
        assertEquals("Quark/6.0", link?.userAgent)
        assertEquals("https://pan.quark.cn/", link?.referer)
    }

    @Test
    fun parseLink_headerLookupIsCaseInsensitive() {
        val body = """{"code":200,"data":{"url":"https://d/link","headers":{"user-agent":"UA","referer":"REF"}}}"""
        val link = AlistDirectLinkResolver.parseLink(body)
        assertEquals("UA", link?.userAgent)
        assertEquals("REF", link?.referer)
    }

    @Test
    fun parseLink_fallsBackToRawUrl() {
        val body = """{"code":200,"data":{"raw_url":"http://host:5244/d/file?sign=x"}}"""
        assertEquals("http://host:5244/d/file?sign=x", AlistDirectLinkResolver.parseLink(body)?.url)
    }

    @Test
    fun parseLink_rejectsFailureOrMissingUrl() {
        assertNull(AlistDirectLinkResolver.parseLink("""{"code":500,"message":"err"}"""))
        assertNull(AlistDirectLinkResolver.parseLink("""{"code":200,"data":{"headers":{}}}"""))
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
}
