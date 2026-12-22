package com.liuyue.homektv

import okio.ByteString.Companion.encodeUtf8
import java.io.ByteArrayOutputStream
import java.net.URI

/**
 * OpenList / AList WebDAV 挂载配置。
 *
 * baseUrl 规范化后不带尾斜杠，例如 `http://192.168.1.10:5244/dav`。
 * rootPath 是搜索/浏览的起点，例如 `/` 或 `/音乐/KTV`。
 */
data class OpenListConfig(
    val baseUrl: String,
    val username: String,
    val password: String,
    val rootPath: String,
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank()

    val displayHost: String
        get() = runCatching { URI(baseUrl).let { it.host + (if (it.port > 0) ":${it.port}" else "") } }
            .getOrDefault(baseUrl)

    fun authorizationHeader(): String? {
        if (username.isBlank() && password.isBlank()) return null
        val raw = "$username:$password".encodeUtf8().base64()
        return "Basic $raw"
    }

    fun streamUrl(path: String): String {
        val encodedPath = encodePath(path)
        val cleanBase = baseUrl.trimEnd('/')
        if (username.isBlank() && password.isBlank()) return cleanBase + encodedPath
        val uri = runCatching { URI(cleanBase) }.getOrNull() ?: return cleanBase + encodedPath
        val host = uri.host ?: return cleanBase + encodedPath
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val basePath = uri.rawPath.orEmpty().trimEnd('/')
        val userInfo = "${encodeUserInfo(username)}:${encodeUserInfo(password)}"
        return "${uri.scheme ?: "http"}://$userInfo@$host$port$basePath$encodedPath"
    }

    companion object {
        val EMPTY = OpenListConfig("", "", "", "/")

        fun normalizeBaseUrl(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val withScheme = if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else {
                "http://$trimmed"
            }
            val uri = runCatching { URI(withScheme) }.getOrNull() ?: return withScheme.trimEnd('/')
            val scheme = uri.scheme?.lowercase() ?: "http"
            val host = uri.host?.lowercase() ?: return withScheme.trimEnd('/')
            val port = if (uri.port > 0) ":${uri.port}" else ""
            val rawPath = uri.rawPath.orEmpty().trimEnd('/')
            val path = if (rawPath.isEmpty()) "/dav" else rawPath
            return "$scheme://$host$port$path"
        }

        fun normalizeRootPath(raw: String?): String {
            val replaced = raw?.trim().orEmpty().replace('\\', '/')
            if (replaced.isEmpty()) return "/"
            val collapsed = replaced.replace(Regex("/+"), "/")
            val withLeading = if (collapsed.startsWith("/")) collapsed else "/$collapsed"
            val trimmed = withLeading.trimEnd('/')
            return if (trimmed.isEmpty()) "/" else trimmed
        }

        fun joinPath(parent: String, name: String): String {
            val cleanParent = normalizeRootPath(parent)
            val cleanName = name.trim().trim('/')
            if (cleanName.isEmpty()) return cleanParent
            return if (cleanParent == "/") "/$cleanName" else "$cleanParent/$cleanName"
        }

        fun encodePath(path: String): String {
            val normalized = normalizeRootPath(path)
            if (normalized == "/") return "/"
            val encodedSegments = normalized.split('/').filter { it.isNotEmpty() }.joinToString("/") { encodeSegment(it) }
            return "/$encodedSegments"
        }

        fun decodePercent(value: String): String {
            if (!value.contains('%')) return value
            val out = ByteArrayOutputStream(value.length)
            var index = 0
            while (index < value.length) {
                val ch = value[index]
                if (ch == '%' && index + 2 < value.length) {
                    val hex = value.substring(index + 1, index + 3)
                    val byteValue = hex.toIntOrNull(16)
                    if (hex.length == 2 && byteValue != null) {
                        out.write(byteValue)
                        index += 3
                        continue
                    }
                }
                val bytes = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(bytes, 0, bytes.size)
                index++
            }
            return out.toString("UTF-8")
        }

        /**
         * 把 PROPFIND 返回的 href 转成相对 WebDAV 根的逻辑路径。
         * 例如 baseUrl=http://host:5244/dav、href=http://host:5244/dav/%E9%9F%B3%E4%B9%90/a.mkv
         * 得到 `/音乐/a.mkv`。href 不在 baseUrl 路径下时返回 null。
         */
        fun relativePathFromHref(href: String, baseUrl: String): String? {
            val rawHref = href.trim()
            if (rawHref.isEmpty()) return null
            val hrefPath = runCatching { URI(rawHref).rawPath }.getOrNull()
                ?: rawHref.substringBefore('?').substringBefore('#')
            if (hrefPath.isEmpty()) return null
            val basePath = runCatching { URI(baseUrl).rawPath }.getOrNull().orEmpty().trimEnd('/')
            var relative = hrefPath
            if (basePath.isNotEmpty()) {
                if (!relative.startsWith(basePath)) return null
                relative = relative.substring(basePath.length)
            }
            val decoded = decodePercent(relative)
            val normalized = ("/" + decoded.trimStart('/')).replace(Regex("/+"), "/")
            val trimmed = normalized.trimEnd('/')
            return if (trimmed.isEmpty()) "/" else trimmed
        }

        fun buildFileUrl(baseUrl: String, path: String): String {
            val base = baseUrl.trimEnd('/')
            return base + encodePath(path)
        }

        /** 仅保留 RFC 3986 unreserved 字符，用于 userinfo 编码。 */
        fun encodeUserInfo(value: String): String {
            val builder = StringBuilder()
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val intValue = byte.toInt() and 0xFF
                val ch = intValue.toChar()
                if (intValue < 0x80 && (ch.isLetterOrDigit() || ch == '-' || ch == '.' || ch == '_' || ch == '~')) {
                    builder.append(ch)
                } else {
                    builder.append('%')
                    builder.append(HEX[(intValue shr 4) and 0xF])
                    builder.append(HEX[intValue and 0xF])
                }
            }
            return builder.toString()
        }

        /** 日志脱敏：去掉 URL 中的 user:pass 部分。 */
        fun maskCredentials(url: String): String {
            val schemeIndex = url.indexOf("://")
            if (schemeIndex < 0) return url
            val authorityStart = schemeIndex + 3
            val atIndex = url.indexOf('@', authorityStart)
            if (atIndex < 0) return url
            val slashIndex = url.indexOf('/', authorityStart)
            if (slashIndex in 0 until atIndex) return url
            return url.substring(0, authorityStart) + "***" + url.substring(atIndex)
        }

        private fun encodeSegment(segment: String): String {
            val builder = StringBuilder()
            for (byte in segment.toByteArray(Charsets.UTF_8)) {
                val value = byte.toInt() and 0xFF
                val ch = value.toChar()
                val allowed = value < 0x80 && (
                    ch.isLetterOrDigit() || ch in "-._~" || ch in "!\$&'()*+,;=" || ch == '@' || ch == ':'
                    )
                if (allowed) {
                    builder.append(ch)
                } else {
                    builder.append('%')
                    builder.append(HEX[(value shr 4) and 0xF])
                    builder.append(HEX[value and 0xF])
                }
            }
            return builder.toString()
        }

        private const val HEX = "0123456789ABCDEF"
    }
}
