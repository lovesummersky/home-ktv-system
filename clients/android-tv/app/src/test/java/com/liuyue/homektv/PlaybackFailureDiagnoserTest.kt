package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class PlaybackFailureDiagnoserTest {

    @Test
    fun mapsHttpStatusToReadableReason() {
        assertTrue(PlaybackFailureDiagnoser.describeStatus(401).contains("密码"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(403).contains("权限"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(404).contains("不存在"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(405).contains("不支持"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(429).contains("频繁"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(500).contains("服务器"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(302).contains("跳转"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(206).contains("解码"))
        assertTrue(PlaybackFailureDiagnoser.describeStatus(418).contains("418"))
    }

    @Test
    fun describeHttpProbeUsesStatusMapping() {
        val result = PlaybackFailureDiagnoser.describe(
            PlaybackProbe.HttpStatus(401),
            "https://pan.example.com/dav/a.mp4",
        )
        assertEquals(PlaybackFailureDiagnoser.describeStatus(401), result)
    }

    @Test
    fun describeUnknownProbeIsExplicit() {
        val result = PlaybackFailureDiagnoser.describe(
            PlaybackProbe.Unknown,
            "https://pan.example.com/dav/a.mp4",
        )
        assertTrue(result.contains("原因未知"))
    }

    @Test
    fun describeNetworkFailureUsesFriendlyError() {
        val timeout = PlaybackFailureDiagnoser.describe(
            PlaybackProbe.NetworkFailure(SocketTimeoutException("timeout")),
            "https://pan.example.com/dav/a.mp4",
        )
        assertTrue(timeout.contains("连接超时"))

        val unknownHost = PlaybackFailureDiagnoser.describe(
            PlaybackProbe.NetworkFailure(UnknownHostException("pan.example.com")),
            "https://pan.example.com/dav/a.mp4",
        )
        assertTrue(unknownHost.contains("无法解析域名"))
        assertTrue(unknownHost.contains("pan.example.com"))
    }

    @Test
    fun stripUserInfoRemovesCredentialsButKeepsPath() {
        val url = "https://alice:p%40ss@pan.example.com:5244/dav/%E9%9F%B3%E4%B9%90/a.mp4"
        assertEquals(
            "https://pan.example.com:5244/dav/%E9%9F%B3%E4%B9%90/a.mp4",
            OpenListConfig.stripUserInfo(url),
        )
    }

    @Test
    fun stripUserInfoKeepsUrlWithoutCredentials() {
        val url = "http://192.168.1.10:5244/dav/a.mp4"
        assertEquals(url, OpenListConfig.stripUserInfo(url))
    }

    @Test
    fun probeClientHonorsInsecureTlsSetting() {
        val strict = PlaybackFailureDiagnoser.buildProbeClient(false)
        val relaxed = PlaybackFailureDiagnoser.buildProbeClient(true)
        // 忽略证书时 hostnameVerifier 对任意 session 都放行（这里传 null 也不应抛异常）
        assertTrue(relaxed.hostnameVerifier.verify("host", null))
        assertFalse(strict.connectTimeoutMillis <= 0)
        assertTrue(strict.connectTimeoutMillis <= 10_000L)
        assertTrue(strict.callTimeoutMillis <= 15_000L)
    }
}
