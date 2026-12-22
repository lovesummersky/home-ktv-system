package com.liuyue.homektv

import java.util.Locale
import kotlin.math.roundToLong

/** 网盘曲库的媒体识别与搜索匹配规则，纯函数。 */
object MediaFiles {
    private val videoExtensions = setOf(
        "mkv", "mp4", "avi", "mov", "wmv", "flv", "ts", "m2ts", "mts", "mpg", "mpeg", "rmvb", "rm",
        "vob", "webm", "3gp", "m4v", "f4v", "divx", "dat", "ogm", "asf",
    )
    private val audioExtensions = setOf(
        "mp3", "flac", "wav", "ape", "aac", "m4a", "ogg", "wma", "dts", "ac3", "opus", "mka", "alac", "aiff",
    )

    fun extensionOf(name: String): String {
        val index = name.lastIndexOf('.')
        if (index <= 0 || index == name.length - 1) return ""
        return name.substring(index + 1).lowercase(Locale.ROOT)
    }

    fun isVideo(name: String): Boolean = extensionOf(name) in videoExtensions

    fun isAudio(name: String): Boolean = extensionOf(name) in audioExtensions

    fun isMedia(name: String): Boolean = isVideo(name) || isAudio(name)

    /** 关键词按空格拆词，要求每个词都出现在完整路径里（忽略大小写）。 */
    fun matches(path: String, keyword: String): Boolean {
        val tokens = keyword.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return false
        val lowerPath = path.lowercase(Locale.ROOT)
        return tokens.all { lowerPath.contains(it) }
    }

    fun sortForQuery(items: List<WebDavEntry>, keyword: String): List<WebDavEntry> {
        val tokens = keyword.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val primary = tokens.lastOrNull().orEmpty()
        fun rank(entry: WebDavEntry): Int {
            val name = entry.name.lowercase(Locale.ROOT)
            return when {
                primary.isNotEmpty() && name.startsWith(primary) -> 0
                primary.isNotEmpty() && name.contains(primary) -> 1
                else -> 2
            }
        }
        return items.sortedWith(
            compareBy<WebDavEntry> { rank(it) }
                .thenBy { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.path },
        )
    }

    fun sortEntries(items: List<WebDavEntry>): List<WebDavEntry> {
        return items.sortedWith(
            compareBy<WebDavEntry> { if (it.isDirectory) 0 else 1 }
                .thenBy { it.name.lowercase(Locale.ROOT) },
        )
    }

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val kb = 1024.0
        val mb = kb * 1024
        val gb = mb * 1024
        return when {
            bytes >= gb -> String.format(Locale.ROOT, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.ROOT, "%.1f MB", bytes / mb)
            bytes >= kb -> "${(bytes / kb).roundToLong()} KB"
            else -> "$bytes B"
        }
    }
}
