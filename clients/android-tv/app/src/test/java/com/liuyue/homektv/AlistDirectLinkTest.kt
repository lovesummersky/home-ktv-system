package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
