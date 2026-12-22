package com.liuyue.homektv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavXmlTest {
    private val base = "http://192.168.1.10:5244/dav"

    @Test
    fun parsesDirectoriesAndMediaFiles() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/</d:href>
                <d:propstat>
                  <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/%E9%9F%B3%E4%B9%90/</d:href>
                <d:propstat>
                  <d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/%E9%9F%B3%E4%B9%90/%E7%A8%BB%E9%A6%99.mkv</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype/>
                    <d:getcontentlength>104857600</d:getcontentlength>
                    <d:getcontenttype>video/x-matroska</d:getcontenttype>
                    <d:getlastmodified>Mon, 01 Jun 2026 08:00:00 GMT</d:getlastmodified>
                  </d:prop>
                  <d:status>HTTP/1.1 200 OK</d:status>
                </d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val entries = WebDavXml.parseMultistatus(xml, base)

        assertEquals(3, entries.size)
        assertEquals("/", entries[0].path)
        assertTrue(entries[0].isDirectory)

        assertEquals("/音乐", entries[1].path)
        assertEquals("音乐", entries[1].name)
        assertTrue(entries[1].isDirectory)

        val file = entries[2]
        assertEquals("/音乐/稻香.mkv", file.path)
        assertEquals("稻香.mkv", file.name)
        assertFalse(file.isDirectory)
        assertEquals(104857600L, file.sizeBytes)
        assertEquals("video/x-matroska", file.mimeType)
        assertEquals("Mon, 01 Jun 2026 08:00:00 GMT", file.lastModified)
    }

    @Test
    fun toleratesMissingNamespaceAndErrorPropstat() {
        val xml = """
            <multistatus xmlns="DAV:">
              <response>
                <href>/dav/a.flac</href>
                <propstat>
                  <prop><getcontentlength>0</getcontentlength></prop>
                  <status>HTTP/1.1 404 Not Found</status>
                </propstat>
                <propstat>
                  <prop><resourcetype/><getcontentlength>2048</getcontentlength></prop>
                  <status>HTTP/1.1 200 OK</status>
                </propstat>
              </response>
            </multistatus>
        """.trimIndent()

        val entries = WebDavXml.parseMultistatus(xml, base)
        assertEquals(1, entries.size)
        assertEquals("/a.flac", entries[0].path)
        assertEquals(2048L, entries[0].sizeBytes)
        assertFalse(entries[0].isDirectory)
    }

    @Test
    fun returnsEmptyOnInvalidXml() {
        assertTrue(WebDavXml.parseMultistatus("not xml", base).isEmpty())
        assertTrue(WebDavXml.parseMultistatus("", base).isEmpty())
    }
}
