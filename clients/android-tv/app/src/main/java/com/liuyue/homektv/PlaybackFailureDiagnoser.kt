package com.liuyue.homektv

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 播放失败的探测结果。
 *
 * libVLC 的 MediaPlayer.Event.EncounteredError 不携带任何错误码：
 * 401、404、限流、编码不支持都只会触发同一个事件，因此需要在失败后
 * 对媒体地址做一次轻量探测，才能拿到真实原因。
 */
sealed class PlaybackProbe {
    data class HttpStatus(val code: Int) : PlaybackProbe()
    data class NetworkFailure(val error: Throwable) : PlaybackProbe()
    data object Unknown : PlaybackProbe()
}

/**
 * 把播放失败的探测结果翻译成用户能看懂的中文原因。
 * 映射逻辑是纯函数，便于单元测试。
 */
object PlaybackFailureDiagnoser {

    /** 探测请求只取开头一小段，避免下载整个媒体文件。 */
    private const val RANGE_HEADER = "bytes=0-1023"

    fun describe(probe: PlaybackProbe, url: String): String {
        return when (probe) {
            is PlaybackProbe.HttpStatus -> describeStatus(probe.code)
            is PlaybackProbe.NetworkFailure ->
                "播放失败：${WebDavClient.friendlyError(rootCause(probe.error), url)}"

            PlaybackProbe.Unknown ->
                "播放失败：原因未知，请检查网盘地址与媒体文件编码"
        }
    }

    fun describeStatus(code: Int): String {
        return when (code) {
            200, 206, 416 -> "播放失败：文件可读取，但电视无法解码该格式，请换用 MP4/H.264 文件"
            401 -> "播放失败：网盘账号或密码错误（401），请检查网盘设置"
            403 -> "播放失败：没有权限访问该文件（403），请检查网盘权限或直链签名是否过期"
            404 -> "播放失败：文件不存在（404），可能已被移动或删除，请重新点歌"
            405 -> "播放失败：网盘不支持直接播放（405），请检查 WebDAV 地址是否正确"
            429 -> "播放失败：网盘请求过于频繁（429），请稍后再试"
            in 300..399 -> "播放失败：资源跳转异常（$code），请检查网盘地址与重定向设置"
            in 500..599 -> "播放失败：网盘服务器错误（$code），请稍后再试"
            else -> "播放失败：打开媒体出错（HTTP $code）"
        }
    }

    /**
     * 在后台线程调用：对媒体地址做一次带 Range 的 GET，只读响应状态。
     * OkHttp 默认跟随重定向，并在跨域时自动移除 Authorization，避免凭据泄漏。
     */
    fun probe(
        url: String,
        authHeader: String?,
        baseUrl: String,
        allowInsecureTls: Boolean,
        client: OkHttpClient = buildProbeClient(allowInsecureTls),
    ): PlaybackProbe {
        val target = OpenListConfig.stripUserInfo(url)
        val request = Request.Builder()
            .url(target)
            .header("Range", RANGE_HEADER)
            .header("User-Agent", "HomeKTV-TV")
        if (authHeader != null && OpenListConfig.sameOrigin(target, baseUrl)) {
            request.header("Authorization", authHeader)
        }
        return try {
            client.newCall(request.build()).execute().use { response ->
                PlaybackProbe.HttpStatus(response.code)
            }
        } catch (error: IOException) {
            PlaybackProbe.NetworkFailure(error)
        } catch (error: Throwable) {
            PlaybackProbe.NetworkFailure(error)
        }
    }

    /** 探测用短超时，避免失败后长时间等待；自签证书按配置放宽校验。 */
    fun buildProbeClient(allowInsecureTls: Boolean): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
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

    private fun rootCause(error: Throwable): Throwable {
        var current = error
        while (current.cause != null && current.cause !== current) {
            current = current.cause!!
        }
        return current
    }
}
