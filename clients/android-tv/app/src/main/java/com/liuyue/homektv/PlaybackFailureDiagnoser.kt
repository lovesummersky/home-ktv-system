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
 *
 * 为了让 404 能区分来源，探测会同时记录：
 * - 首跳状态（判断是否 WebDAV 端点直接 404）
 * - 跟随重定向后的最终状态（判断是否在重定向后的直链 404）
 * - 不带 Range 的对照状态（判断是否是 OpenList 对 Range 请求处理有问题）
 */
sealed class PlaybackProbe {
    data class HttpStatus(
        val code: Int,
        val firstHopCode: Int = code,
        val noRangeCode: Int? = null,
        val finalUrl: String = "",
        val redirectCount: Int = 0,
    ) : PlaybackProbe()

    data class NetworkFailure(val error: Throwable, val url: String = "") : PlaybackProbe()
    data object Unknown : PlaybackProbe()
}

/**
 * 把播放失败的探测结果翻译成用户能看懂、且能直接给出解决方案的中文原因。
 * 映射逻辑是纯函数，便于单元测试。
 */
object PlaybackFailureDiagnoser {

    /** 探测请求只取开头一小段，避免下载整个媒体文件。 */
    private const val RANGE_HEADER = "bytes=0-1023"
    private const val MAX_REDIRECTS = 4

    fun describe(probe: PlaybackProbe, url: String): String {
        return when (probe) {
            is PlaybackProbe.HttpStatus -> describeHttp(probe, url)
            is PlaybackProbe.NetworkFailure ->
                "播放失败：${WebDavClient.friendlyError(rootCause(probe.error), probe.url.ifBlank { url })}"

            PlaybackProbe.Unknown ->
                "播放失败：原因未知，请检查网盘地址与媒体文件编码"
        }
    }

    /** 结合对照探测结果给出精准原因；信息不足时回退到单状态码映射。 */
    private fun describeHttp(probe: PlaybackProbe.HttpStatus, url: String): String {
        // 房间模式的服务端网关地址：文件在网盘上，但服务器本地文件系统找不到
        if (isGatewayUrl(probe.finalUrl) || isGatewayUrl(url)) {
            return "播放失败：服务端曲库找不到文件（404），请改用电视本地点歌，或在服务端重新导入歌曲"
        }
        if (probe.code != 404) return describeStatus(probe.code)

        // 带 Range 失败、不带 Range 成功：OpenList/AList 对分段请求处理有问题。
        // 注意：首跳探测也带 Range，所以「首跳 404 + noRange 成功」同样是 Range 问题，
        // 不能误判成路径不存在（文件其实存在，只是 Range 请求被拒）。
        if (probe.noRangeCode in 200..299) {
            return "播放失败：网盘不支持分段请求（Range 导致 404），请升级 OpenList/AList 或检查反向代理配置"
        }
        // 首跳就是 404，且不带 Range 也失败：WebDAV 端点确实拒绝该路径或认证
        if (probe.firstHopCode == 404) {
            return "播放失败：网盘路径不存在（404），请检查网盘设置里的搜索根目录与文件路径"
        }
        // 首跳是重定向、最终 404：问题出在重定向后的网盘直链
        if (probe.firstHopCode in 300..399) {
            return "播放失败：网盘下载地址失效（重定向后 404），请升级 OpenList/AList 或检查反向代理"
        }
        return describeStatus(probe.code)
    }

    /** 保留单状态码映射，供无对照信息时回退与单测使用。 */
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

    fun isGatewayUrl(url: String): Boolean {
        return url.contains("/media/nas/") || url.contains("/media/ktv-index/")
    }

    private data class Hop(val code: Int, val location: String?, val url: String, val redirects: Int = 0)

    /**
     * 在后台线程调用：做一次对照探测。
     * OkHttp 默认跟随重定向并在跨域时自动移除 Authorization，避免凭据泄漏。
     */
    fun probe(
        url: String,
        authHeader: String?,
        baseUrl: String,
        allowInsecureTls: Boolean,
        client: OkHttpClient = buildProbeClient(allowInsecureTls),
    ): PlaybackProbe {
        val target = OpenListConfig.stripUserInfo(url)
        // 统一手动跟随重定向，避免 OkHttp 自动跟随与手动跟随重复
        val manual = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        return try {
            // 首跳：不跟随重定向，看 WebDAV 端点直接返回什么
            val firstHop = probeOnce(manual, target, authHeader, baseUrl, withRange = true, maxRedirects = 0)
            // 带 Range、跟随重定向（贴近 libVLC 真实播放行为）
            val withRange = probeOnce(manual, target, authHeader, baseUrl, withRange = true, maxRedirects = MAX_REDIRECTS)
            // 不带 Range 的对照，判断是否是 Range 请求导致 404
            val noRange = probeOnce(manual, target, authHeader, baseUrl, withRange = false, maxRedirects = MAX_REDIRECTS)
            PlaybackProbe.HttpStatus(
                code = withRange.code,
                firstHopCode = firstHop.code,
                noRangeCode = noRange.code,
                finalUrl = OpenListConfig.maskCredentials(withRange.url),
                redirectCount = withRange.redirects,
            )
        } catch (error: IOException) {
            PlaybackProbe.NetworkFailure(error, OpenListConfig.maskCredentials(target))
        } catch (error: Throwable) {
            PlaybackProbe.NetworkFailure(error, OpenListConfig.maskCredentials(target))
        }
    }

    /** 单次探测：手动跟随重定向并计数，记录每一步的状态码。 */
    private fun probeOnce(
        client: OkHttpClient,
        startUrl: String,
        authHeader: String?,
        baseUrl: String,
        withRange: Boolean,
        maxRedirects: Int,
    ): Hop {
        var current = startUrl
        var redirects = 0
        while (true) {
            val request = Request.Builder()
                .url(current)
                .header("User-Agent", "HomeKTV-TV")
            if (withRange) request.header("Range", RANGE_HEADER)
            // 只在同源时带凭据，避免重定向到跨域直链时泄漏 Authorization
            if (authHeader != null && OpenListConfig.sameOrigin(current, baseUrl)) {
                request.header("Authorization", authHeader)
            }
            val hop = client.newCall(request.build()).execute().use { response ->
                Hop(response.code, response.header("Location"), current, redirects)
            }
            if (hop.code in 300..399 && !hop.location.isNullOrBlank() && redirects < maxRedirects) {
                current = OpenListConfig.resolveRedirect(current, hop.location)
                redirects++
                continue
            }
            return hop.copy(url = current)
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
