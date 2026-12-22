package com.liuyue.homektv

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 通过 AList / OpenList 原生 API 获取可直接播放的直链。
 *
 * 背景：电视端此前用 WebDAV 的 GET(/dav/文件) 取流，对夸克网盘在某些情况下
 * 会返回 404（列目录 PROPFIND 正常、网页播放正常，唯独 WebDAV GET 失败）。
 * 而 AList 网页播放走的是原生 API：先登录拿 token，再 POST /api/fs/link 拿
 * 带签名的直链和随行请求头（User-Agent / Referer）。这条链路网页已验证可用，
 * 让电视端复用同一条链路即可绕开 WebDAV GET 的 404。
 *
 * 纯解析逻辑（apiRoot / 响应字段提取）抽成静态函数，便于单元测试。
 */

/** 可直接交给 libVLC 播放的直链及随行请求头。 */
data class AlistDirectLink(
    val url: String,
    val userAgent: String? = null,
    val referer: String? = null,
)

object AlistDirectLinkResolver {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    /**
     * 从 WebDAV baseUrl 推导 AList API 根地址。
     * baseUrl 形如 http://host:5244/dav 或 https://pan.example.com/openlist/dav，
     * 去掉末尾的 /dav 段得到 API 根 http://host:5244 或 https://pan.example.com/openlist。
     */
    fun apiRoot(baseUrl: String): String? {
        val clean = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        var path = uri.rawPath.orEmpty().trimEnd('/')
        if (path.equals("/dav", ignoreCase = true)) {
            path = ""
        } else if (path.endsWith("/dav", ignoreCase = true)) {
            path = path.removeSuffix("/dav")
        }
        return "$scheme://$host$port$path"
    }

    /** 从 /api/auth/login 响应里提取 token；失败返回 null。 */
    fun parseToken(body: String?): String? {
        if (body.isNullOrBlank()) return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optInt("code", -1) != 200) return null
            json.optJSONObject("data")?.optString("token")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /** 从 /api/fs/link 响应里提取直链与随行 headers；失败返回 null。 */
    fun parseLink(body: String?): AlistDirectLink? {
        if (body.isNullOrBlank()) return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optInt("code", -1) != 200) return null
            val data = json.optJSONObject("data") ?: return null
            // 新版本返回 url，老版本可能返回 raw_url
            val url = listOf("url", "raw_url")
                .mapNotNull { data.optString(it).takeIf { v -> v.isNotBlank() } }
                .firstOrNull() ?: return null
            val headers = data.optJSONObject("headers")
            AlistDirectLink(
                url = url,
                userAgent = optHeaderIgnoreCase(headers, "User-Agent"),
                referer = optHeaderIgnoreCase(headers, "Referer"),
            )
        }.getOrNull()
    }

    private fun optHeaderIgnoreCase(headers: JSONObject?, name: String): String? {
        if (headers == null) return null
        headers.keys().forEach { key ->
            if (key.equals(name, ignoreCase = true)) {
                return headers.opt(key)?.toString()?.takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    /** 登录拿 token。无账号密码时返回 null（匿名访问）。 */
    private fun login(root: String, config: OpenListConfig, client: OkHttpClient): String? {
        if (config.username.isBlank() && config.password.isBlank()) return null
        val payload = JSONObject()
            .put("username", config.username)
            .put("password", config.password)
            .toString()
        val request = Request.Builder()
            .url("$root/api/auth/login")
            .post(payload.toRequestBody(JSON))
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            parseToken(response.body?.string())
        }
    }

    /** 解析文件的可播放直链。任一步失败返回 null，调用方回退 WebDAV。 */
    fun resolve(config: OpenListConfig, path: String, client: OkHttpClient): AlistDirectLink? {
        val root = apiRoot(config.baseUrl) ?: return null
        val token = login(root, config, client)
        val payload = JSONObject()
            .put("path", path)
            .put("password", "")
            .toString()
        val builder = Request.Builder().url("$root/api/fs/link")
        if (!token.isNullOrBlank()) builder.header("Authorization", token)
        builder.post(payload.toRequestBody(JSON))
        return client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) return null
            parseLink(response.body?.string())
        }
    }

    /** 构造带配置超时与证书策略的客户端。 */
    fun buildClient(allowInsecureTls: Boolean): OkHttpClient {
        return WebDavClient.defaultHttpClient(allowInsecureTls).newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
