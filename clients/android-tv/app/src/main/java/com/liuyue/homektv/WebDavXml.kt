package com.liuyue.homektv

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

data class WebDavEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String?,
    val lastModified: String?,
)

/** 解析 WebDAV PROPFIND 的 multistatus 响应，纯函数，便于单测。 */
object WebDavXml {
    fun parseMultistatus(xml: String, baseUrl: String): List<WebDavEntry> {
        if (xml.isBlank()) return emptyList()
        val document = runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
        }.getOrNull() ?: return emptyList()

        val root = document.documentElement ?: return emptyList()
        return root.childElements("response").mapNotNull { parseResponse(it, baseUrl) }
    }

    private fun parseResponse(response: Element, baseUrl: String): WebDavEntry? {
        val href = response.childText("href") ?: return null
        val path = OpenListConfig.relativePathFromHref(href, baseUrl) ?: return null

        val propStats = response.childElements("propstat")
        var prop: Element? = null
        for (propStat in propStats) {
            val status = propStat.childText("status").orEmpty()
            if (status.isEmpty() || status.contains(" 200 ")) {
                prop = propStat.childElements("prop").firstOrNull()
                if (prop != null) break
            }
        }
        if (prop == null) {
            prop = response.childElements("prop").firstOrNull()
        }

        val isDirectory = prop?.childElements("resourcetype")
            ?.firstOrNull()
            ?.childElements("collection")
            ?.isNotEmpty() == true
        val sizeBytes = prop?.childText("getcontentlength")?.toLongOrNull() ?: 0L
        val mimeType = prop?.childText("getcontenttype")
        val lastModified = prop?.childText("getlastmodified")
        val name = path.substringAfterLast('/').ifEmpty { "/" }
        return WebDavEntry(
            path = path,
            name = name,
            isDirectory = isDirectory,
            sizeBytes = sizeBytes,
            mimeType = mimeType,
            lastModified = lastModified,
        )
    }

    private fun Node.childElements(localName: String? = null): List<Element> {
        val result = mutableListOf<Element>()
        var child: Node? = firstChild
        while (child != null) {
            if (child is Element) {
                val name = child.localName ?: child.nodeName.substringAfter(':')
                if (localName == null || name.equals(localName, ignoreCase = true)) {
                    result.add(child)
                }
            }
            child = child.nextSibling
        }
        return result
    }

    private fun Element.childText(localName: String): String? {
        return childElements(localName).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }
}
