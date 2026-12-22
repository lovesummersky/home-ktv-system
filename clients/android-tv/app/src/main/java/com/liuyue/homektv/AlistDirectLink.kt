package com.liuyue.homektv

import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 通过 AList / OpenList 原生 API 获取可直接播放的直链。
 *
 * 背景：电视端此前用 WebDAV 的 GET(/dav/文件) 取流，对夸克网盘在某些情况下
 * 会返回 404（列目录 PROPFIND 正常、网页播放正常，唯独 WebDAV GET 失败）。
 * 而 AList 网页播放走的是原生 API：先登录拿 token，再 POST /api/fs/link 拿
 * 带签名的直链。让电视端复用同一条链路即可绕开 WebDAV GET 的 404。
 *
 * 纯解析逻辑（apiRoot / apiPath / 响应字段提取）抽成静态函数，便于单元测试。
 */

/** 可直接交给 libVLC 播放的直链及随行请求头。 */
data class AlistDirectLink(
    val url: String,
    val userAgent: String? = null,
    val referer: String? = null,
)

/** 直链解析结果：成功带 link；失败带可直接显示的中文原因。 */
data class AlistResolveResult(
    val link: AlistDirectLink? = null,
    val error: String? = null,
)

object AlistDirectLinkResolver {

    private val JSON = "application/json; charset=utf-8".toMediaType()

    /**
     * 从 WebDAV baseUrl 推导 AList API 根地址。
     *
     * 关键：AList 的 WebDAV 端点固定在 /dav，而用户常把子目录也拼进 baseUrl，
     * 例如 https://host/dav/kuake。此时 API 根仍是 /dav 之前的部分（https://host），
     * 绝不能把 /dav/kuake 当根，否则登录请求发到 /dav/kuake/api/auth/login 直接 404。
     *
     * - https://host:5244/dav        -> https://host:5244
     * - https://host/dav/kuake       -> https://host
     * - https://host/openlist/dav/x  -> https://host/openlist
     */
    fun apiRoot(baseUrl: String): String? {
        val clean = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host ?: return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = uri.rawPath.orEmpty()
        val davIndex = path.lowercase().lastIndexOf("/dav")
        val rootPath = if (davIndex >= 0) path.substring(0, davIndex) else path.trimEnd('/')
        return "$scheme://$host$port${rootPath.trimEnd('/')}"
    }

    /**
     * 把 WebDAV 列目录得到的相对路径还原成 AList API 需要的完整路径。
     *
     * baseUrl 里 /dav 之后的部分是 WebDAV 挂载子目录，需要拼回 item.path 前面。
     * - baseUrl=https://host/dav,        item=/kuake/阿杜.mkv -> /kuake/阿杜.mkv
     * - baseUrl=https://host/dav/kuake,  item=/阿杜.mkv        -> /kuake/阿杜.mkv
     */
    fun apiPath(baseUrl: String, itemPath: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        val uri = runCatching { URI(clean) }.getOrNull() ?: return normalize(itemPath)
        val path = uri.rawPath.orEmpty()
        val davIndex = path.lowercase().lastIndexOf("/dav")
        val mountPrefix = if (davIndex >= 0) path.substring(davIndex + 4) else ""
        return normalize("$mountPrefix/${itemPath.trimStart('/')}")
    }

    private fun normalize(path: String): String {
        val collapsed = path.replace('\\', '/').replace(Regex("/+"), "/")
        val withLeading = if (collapsed.startsWith("/")) collapsed else "/$collapsed"
        return withLeading.trimEnd('/').ifEmpty { "/" }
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

    /**
     * 带详细错误原因的解析。任何一步失败都返回可显示的中文原因，
     * 让调用方不再静默回退 WebDAV、也不再显示误导性的「网盘路径不存在」。
     */
    fun resolveDetailed(config: OpenListConfig, path: String, client: OkHttpClient): AlistResolveResult {
        val root = apiRoot(config.baseUrl)
            ?: return AlistResolveResult(error = "网盘地址格式有误，请检查 WebDAV 地址")
        if (config.username.isBlank() && config.password.isBlank()) {
            return AlistResolveResult(error = "未填写网盘账号密码，请填入登录 AList 网页用的账号密码")
        }

        // 1) 登录拿 token
        val loginPayload = JSONObject()
            .put("username", config.username)
            .put("password", config.password)
            .toString()
        val token = try {
            client.newCall(
                Request.Builder().url("$root/api/auth/login").post(loginPayload.toRequestBody(JSON)).build()
            ).execute().use { response ->
                val body = response.body?.string()
                if (!response.isSuccessful) {
                    return AlistResolveResult(error = "AList 登录失败(HTTP ${response.code})，请检查账号密码")
                }
                parseToken(body) ?: return AlistResolveResult(error = "AList 登录失败：账号或密码错误")
            }
        } catch (e: Exception) {
            return AlistResolveResult(error = "连接 AList 失败：${e.message ?: "网络错误"}")
        }

        // 2) 用完整路径拿签名直链
        val apiPath = apiPath(config.baseUrl, path)
        val linkPayload = JSONObject()
            .put("path", apiPath)
            .put("password", "")
            .toString()
        val builder = Request.Builder().url("$root/api/fs/link")
        if (token.isNotBlank()) builder.header("Authorization", token)
        builder.post(linkPayload.toRequestBody(JSON))

        val link = try {
            client.newCall(builder.build()).execute().use { response ->
                val body = response.body?.string()
                if (!response.isSuccessful) {
                    return AlistResolveResult(error = "获取播放直链失败(HTTP ${response.code})")
                }
                val json = runCatching { JSONObject(body.orEmpty()) }.getOrNull()
                if (json == null || json.optInt("code", -1) != 200) {
                    val msg = json?.optString("message")?.takeIf { it.isNotBlank() } ?: "未知错误"
                    return AlistResolveResult(error = "获取播放直链失败：$msg")
                }
                parseLink(body) ?: return AlistResolveResult(error = "播放直链为空，请检查文件路径($apiPath)")
            }
        } catch (e: Exception) {
            return AlistResolveResult(error = "获取播放直链失败：${e.message ?: "网络错误"}")
        }
        return AlistResolveResult(link = link)
    }

    /** 兼容旧调用：只返回直链或 null。 */
    fun resolve(config: OpenListConfig, path: String, client: OkHttpClient): AlistDirectLink? =
        resolveDetailed(config, path, client).link

    /**
     * Android TV 上 IPv6 常解析成功但实际不通，连接会一直挂起直到超时——
     * 表现为「解析一直不超时」。这里强制优先 IPv4，并配合较短的超时快速失败/回退，
     * 避免卡在解析界面。
     */
    /** 纯函数：IPv4 优先，没有 IPv4 时退回原列表。便于单测。 */
    fun preferIPv4(all: List<InetAddress>): List<InetAddress> {
        val v4 = all.filterIsInstance<Inet4Address>()
        return if (v4.isNotEmpty()) v4 else all
    }

    private val IPv4FirstDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = runCatching { Dns.SYSTEM.lookup(hostname) }.getOrDefault(emptyList())
            return preferIPv4(all)
        }
    }

    /** 构造带配置超时与证书策略的客户端。IPv4 优先 + 合理超时，避免解析长时间挂起。 */
    fun buildClient(allowInsecureTls: Boolean): OkHttpClient {
        return WebDavClient.defaultHttpClient(allowInsecureTls).newBuilder()
            .dns(IPv4FirstDns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS)
            .build()
    }
}
