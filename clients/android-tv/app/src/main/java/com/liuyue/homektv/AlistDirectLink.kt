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
 * 而 AList 网页播放走的是原生 API：先登录拿 token，再拿带签名的直链。
 * 让电视端复用同一条链路即可绕开 WebDAV GET 的 404。
 *
 * 注意两个接口的区别：
 * - POST /api/fs/link 只允许管理员账号，返回驱动直链 + 随行请求头；
 * - POST /api/fs/get 普通用户可用，返回 raw_url（可能是直链，也可能是
 *   服务端代理的 /p/... 签名地址，网页播放用的就是它）。
 * 因此先试 fs/link（带 UA/Referer），失败或直链要求 Cookie（libVLC 发不了
 * Cookie）时改用 fs/get 的 raw_url。
 *
 * 纯解析逻辑（apiRoot / apiPath / 响应字段提取）抽成静态函数，便于单元测试。
 */

/** 可直接交给 libVLC 播放的直链及随行请求头。 */
data class AlistDirectLink(
    val url: String,
    val userAgent: String? = null,
    val referer: String? = null,
    /** 直链要求携带的 Cookie。libVLC 无法发送，带 Cookie 的直链不能直接播。 */
    val cookie: String? = null,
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
        val davIndex = davSegmentIndex(path)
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
        val davIndex = davSegmentIndex(path)
        // baseUrl 里的子目录可能是百分号编码的，API 的 path 要传解码后的原文
        val mountPrefix = if (davIndex >= 0) {
            OpenListConfig.decodePercent(path.substring(davIndex + 4))
        } else {
            ""
        }
        return normalize("$mountPrefix/${itemPath.trimStart('/')}")
    }

    /**
     * 找路径里作为完整段出现的最后一个 /dav 的起始下标。
     * 不能用 lastIndexOf("/dav")：/davinci、/dav-backup 这类目录名会被误切。
     */
    private fun davSegmentIndex(path: String): Int {
        var index = path.lowercase().lastIndexOf("/dav")
        while (index >= 0) {
            val after = index + 4
            if (after == path.length || path[after] == '/') return index
            index = path.lowercase().lastIndexOf("/dav", index - 1)
        }
        return -1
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
            // 真实响应字段是单数 header，且值是数组（Go 的 http.Header 序列化）：
            // {"header":{"User-Agent":["..."],"Referer":["..."]}}
            // 早期代码只认 headers + 字符串值，UA/Referer 永远解析不到，
            // 夸克等网盘的签名直链缺了这两个头就会 403/404。
            val headers = data.optJSONObject("header") ?: data.optJSONObject("headers")
            AlistDirectLink(
                url = url,
                userAgent = optHeaderIgnoreCase(headers, "User-Agent"),
                referer = optHeaderIgnoreCase(headers, "Referer"),
                cookie = optHeaderIgnoreCase(headers, "Cookie"),
            )
        }.getOrNull()
    }

    private fun optHeaderIgnoreCase(headers: JSONObject?, name: String): String? {
        if (headers == null) return null
        headers.keys().forEach { key ->
            if (!key.equals(name, ignoreCase = true)) return@forEach
            val value = headers.opt(key)
            // http.Header 的值是数组，取第一个非空元素；也兼容纯字符串
            val text = when (value) {
                is org.json.JSONArray -> (0 until value.length())
                    .firstNotNullOfOrNull { value.optString(it).takeIf { v -> v.isNotBlank() } }
                is String -> value.takeIf { it.isNotBlank() }
                else -> null
            }
            if (text != null) return text
        }
        return null
    }

    /**
     * 从 /api/fs/get 响应里提取 raw_url。raw_url 可能是相对地址，要补全成绝对地址；
     * 没有 raw_url 但有 sign 时，拼服务端代理地址 /p<path>?sign=...（代理会替客户端
     * 带上驱动要求的请求头，是最稳的播放地址）。
     */
    fun parseFsGet(body: String?, apiRoot: String, apiPath: String): AlistDirectLink? {
        if (body.isNullOrBlank()) return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optInt("code", -1) != 200) return null
            val data = json.optJSONObject("data") ?: return null
            val rawUrl = data.optString("raw_url").takeIf { it.isNotBlank() }
            if (rawUrl != null) {
                return AlistDirectLink(url = absolutize(apiRoot, rawUrl))
            }
            val sign = data.optString("sign").takeIf { it.isNotBlank() } ?: return null
            AlistDirectLink(
                url = apiRoot.trimEnd('/') + "/p" + OpenListConfig.encodePath(apiPath) + "?sign=" + sign,
            )
        }.getOrNull()
    }

    private fun absolutize(apiRoot: String, url: String): String {
        val clean = url.trim()
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        val root = apiRoot.trimEnd('/')
        return if (clean.startsWith("/")) root + clean else "$root/$clean"
    }

    private fun apiErrorMessage(body: String?): String? {
        if (body.isNullOrBlank()) return null
        return runCatching {
            JSONObject(body).optString("message").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * 带详细错误原因的解析。任何一步失败都返回可显示的中文原因，
     * 让调用方不再静默回退 WebDAV、也不再显示误导性的「网盘路径不存在」。
     *
     * 顺序：登录 -> /api/fs/link（管理员，带 UA/Referer 的驱动直链）
     *      -> /api/fs/get 的 raw_url（普通用户可用，网页播放同款）
     * fs/link 失败（非管理员账号最常见）或直链要求 Cookie 时走 fs/get。
     */
    fun resolveDetailed(config: OpenListConfig, path: String, client: OkHttpClient): AlistResolveResult {
        val root = apiRoot(config.baseUrl)
            ?: return AlistResolveResult(error = "网盘地址格式有误，请检查 WebDAV 地址")
        if (config.username.isBlank() && config.password.isBlank()) {
            return AlistResolveResult(error = "未填写网盘账号密码，请填入登录 AList 网页用的账号密码")
        }

        // 1) 登录拿 token（访客被禁用时不登录什么都拿不到）
        val loginPayload = JSONObject()
            .put("username", config.username)
            .put("password", config.password)
            .put("otp_code", "")
            .toString()
        val (loginBody, loginError) = postJson(client, "$root/api/auth/login", loginPayload, token = null)
        if (loginError != null) {
            return AlistResolveResult(error = "连接 AList 失败：$loginError")
        }
        val token = parseToken(loginBody)
            ?: return AlistResolveResult(
                error = "AList 登录失败：${apiErrorMessage(loginBody) ?: "账号或密码错误"}",
            )

        val apiPath = apiPath(config.baseUrl, path)
        val pathPayload = JSONObject()
            .put("path", apiPath)
            .put("password", "")
            .toString()

        // 2) 管理员直链：带随行请求头，夸克等网盘必须带 UA/Referer 才能播
        var linkError: String? = null
        var cookieLink: AlistDirectLink? = null
        val (linkBody, linkNetError) = postJson(client, "$root/api/fs/link", pathPayload, token)
        if (linkNetError != null) {
            linkError = linkNetError
        } else {
            val link = parseLink(linkBody)
            when {
                link == null -> linkError = apiErrorMessage(linkBody) ?: "直链为空"
                link.cookie.isNullOrBlank() -> return AlistResolveResult(link = link)
                // libVLC 发不了 Cookie，这条直链直接播大概率 403，先留作最后手段
                else -> cookieLink = link
            }
        }

        // 3) 普通用户接口：raw_url 是网页播放同款地址（直链或 /p 代理签名地址）
        val (getBody, getNetError) = postJson(client, "$root/api/fs/get", pathPayload, token)
        if (getNetError == null) {
            parseFsGet(getBody, root, apiPath)?.let { return AlistResolveResult(link = it) }
        }
        if (cookieLink != null) return AlistResolveResult(link = cookieLink)

        val getError = getNetError ?: apiErrorMessage(getBody) ?: "raw_url 为空"
        return AlistResolveResult(
            error = "获取播放地址失败：$getError" +
                (linkError?.let { "（直链接口：$it）" } ?: "") +
                "，请检查文件路径($apiPath)",
        )
    }

    /** POST JSON，返回 (响应体, 网络错误)。HTTP 非 2xx 也把响应体带回，错误原因在 body 里。 */
    private fun postJson(
        client: OkHttpClient,
        url: String,
        payload: String,
        token: String?,
    ): Pair<String?, String?> {
        val builder = Request.Builder().url(url).post(payload.toRequestBody(JSON))
        if (!token.isNullOrBlank()) builder.header("Authorization", token)
        return try {
            client.newCall(builder.build()).execute().use { response ->
                val body = response.body?.string()
                if (body.isNullOrBlank() && !response.isSuccessful) {
                    null to "HTTP ${response.code}"
                } else {
                    body to null
                }
            }
        } catch (e: Exception) {
            null to (e.message ?: "网络错误")
        }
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
