package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenListConfigTest {
    @Test
    fun normalizesBaseUrlVariants() {
        assertEquals("http://192.168.1.10:5244/dav", OpenListConfig.normalizeBaseUrl("192.168.1.10:5244"))
        assertEquals("http://192.168.1.10:5244/dav", OpenListConfig.normalizeBaseUrl("http://192.168.1.10:5244/"))
        assertEquals("http://192.168.1.10:5244/dav", OpenListConfig.normalizeBaseUrl(" http://192.168.1.10:5244/dav/ "))
        assertEquals("https://pan.example.com/dav", OpenListConfig.normalizeBaseUrl("https://pan.example.com/dav"))
        assertEquals("http://nas.local:8080/custom/dav", OpenListConfig.normalizeBaseUrl("http://nas.local:8080/custom/dav/"))
        assertEquals("", OpenListConfig.normalizeBaseUrl("   "))
    }

    @Test
    fun normalizesRootPath() {
        assertEquals("/", OpenListConfig.normalizeRootPath(null))
        assertEquals("/", OpenListConfig.normalizeRootPath(""))
        assertEquals("/音乐/KTV", OpenListConfig.normalizeRootPath("音乐\\KTV/"))
        assertEquals("/音乐/KTV", OpenListConfig.normalizeRootPath("//音乐//KTV//"))
    }

    @Test
    fun encodesPathSegmentsForRequests() {
        assertEquals("/", OpenListConfig.encodePath("/"))
        assertEquals("/music/a%20b.mkv", OpenListConfig.encodePath("/music/a b.mkv"))
        assertEquals(
            "/%E5%91%A8%E6%9D%B0%E4%BC%A6/%E7%A8%BB%E9%A6%99%20(Live).mkv",
            OpenListConfig.encodePath("/周杰伦/稻香 (Live).mkv"),
        )
    }

    @Test
    fun decodesHrefToRelativePath() {
        val base = "http://192.168.1.10:5244/dav"
        assertEquals("/", OpenListConfig.relativePathFromHref("$base/", base))
        assertEquals("/音乐", OpenListConfig.relativePathFromHref("$base/%E9%9F%B3%E4%B9%90/", base))
        assertEquals(
            "/音乐/周杰伦/稻香 (Live).mkv",
            OpenListConfig.relativePathFromHref("$base/%E9%9F%B3%E4%B9%90/%E5%91%A8%E6%9D%B0%E4%BC%A6/%E7%A8%BB%E9%A6%99%20(Live).mkv", base),
        )
        assertEquals("/a/b.mkv", OpenListConfig.relativePathFromHref("/dav/a/b.mkv", base))
        // 绝对地址只按路径前缀判断，容忍反向代理改写 host
        assertEquals("/a.mkv", OpenListConfig.relativePathFromHref("http://other/dav/a.mkv", base))
        assertNull(OpenListConfig.relativePathFromHref("http://other/other/a.mkv", base))
        assertNull(OpenListConfig.relativePathFromHref("/other/a.mkv", base))
        assertNull(OpenListConfig.relativePathFromHref("", base))
    }

    @Test
    fun buildsStreamUrlWithEncodedPath() {
        val config = OpenListConfig("http://192.168.1.10:5244/dav", "admin", "secret", "/")
        assertEquals(
            "http://admin:secret@192.168.1.10:5244/dav/%E6%AD%8C%E6%9B%B2/%E7%A8%BB%E9%A6%99.mkv",
            config.streamUrl("/歌曲/稻香.mkv"),
        )
        assertEquals("Basic YWRtaW46c2VjcmV0", config.authorizationHeader())
        assertEquals("192.168.1.10:5244", config.displayHost)
        assertEquals(false, OpenListConfig.EMPTY.isConfigured)
        assertEquals(null, OpenListConfig("http://x/dav", "", "", "/").authorizationHeader())
    }

    @Test
    fun streamUrlWithoutCredentialsStaysClean() {
        val config = OpenListConfig("http://192.168.1.10:5244/dav", "", "", "/")
        assertEquals(
            "http://192.168.1.10:5244/dav/%E6%AD%8C%E6%9B%B2/%E7%A8%BB%E9%A6%99.mkv",
            config.streamUrl("/歌曲/稻香.mkv"),
        )
    }

    @Test
    fun encodesSpecialCharactersInCredentials() {
        val config = OpenListConfig("http://nas.local:5244/dav", "us er", "p@ss:w/rd", "/")
        val url = config.streamUrl("/a b.mkv")
        assertEquals("http://us%20er:p%40ss%3Aw%2Frd@nas.local:5244/dav/a%20b.mkv", url)
        assertEquals("http://***@nas.local:5244/dav/a%20b.mkv", OpenListConfig.maskCredentials(url))
        assertEquals("http://nas.local:5244/dav/a.mkv", OpenListConfig.maskCredentials("http://nas.local:5244/dav/a.mkv"))
    }
}
