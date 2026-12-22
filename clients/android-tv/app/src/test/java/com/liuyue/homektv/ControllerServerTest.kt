package com.liuyue.homektv

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ControllerServerTest {
    private class FakeActions : ControllerActions {
        val played = mutableListOf<Pair<String, String>>()
        val queued = mutableListOf<Pair<String, String>>()
        val controls = mutableListOf<Pair<String, Long?>>()
        val settingsCalls = mutableListOf<List<String>>()
        val settingsInsecureCalls = mutableListOf<Boolean>()
        val compatCalls = mutableListOf<Boolean>()
        var volume = 80
        var settingsResult = SettingsUpdateResult(true, "连接成功", 2)

        override fun status(): ControllerStatus = ControllerStatus(
            configured = true,
            baseUrl = "http://192.168.1.10:5244/dav",
            rootPath = "/音乐",
            username = "admin",
            title = "稻香.mkv",
            playing = true,
            paused = false,
            positionMs = 65_000L,
            lengthMs = 305_000L,
            volume = volume,
            queue = listOf("稻香.mkv", "江南.mp4"),
            currentIndex = 0,
            controllerUrl = "http://192.168.1.20:8686/",
            state = "正在播放",
            compatMode = true,
            allowInsecureTls = true,
        )

        override fun updateSettings(
            baseUrl: String,
            username: String,
            password: String,
            rootPath: String,
            allowInsecureTls: Boolean,
        ): SettingsUpdateResult {
            settingsCalls.add(listOf(baseUrl, username, password, rootPath))
            settingsInsecureCalls.add(allowInsecureTls)
            return settingsResult
        }

        override fun search(keyword: String): SearchOutcome = SearchOutcome(
            items = listOf(
                WebDavEntry("/音乐/周杰伦/稻香.mkv", "稻香.mkv", false, 104_857_600L, "video/x-matroska", null),
            ).filter { MediaFiles.matches(it.path, keyword) },
            scannedDirs = 4,
            truncated = false,
            elapsedMs = 320L,
        )

        override fun browse(path: String): List<WebDavEntry> = listOf(
            WebDavEntry("$path/周杰伦", "周杰伦", true, 0L, null, null),
            WebDavEntry("$path/稻香.mkv", "稻香.mkv", false, 1024L, "video/x-matroska", null),
        )

        override fun playNow(path: String, name: String): Boolean {
            played.add(path to name)
            return true
        }

        override fun enqueue(path: String, name: String): Boolean {
            queued.add(path to name)
            return true
        }

        override fun control(action: String, value: Long?): Boolean {
            controls.add(action to value)
            return action != "unknown"
        }

        override fun setVolume(percent: Int): Boolean {
            volume = percent
            return true
        }

        override fun queueRemove(index: Int): Boolean = index == 1

        override fun queueClear(): Boolean = true

        override fun setCompatMode(enabled: Boolean): Boolean {
            compatCalls.add(enabled)
            return true
        }
    }

    private lateinit var actions: FakeActions
    private lateinit var server: ControllerServer
    private val http = OkHttpClient()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val base: String get() = "http://127.0.0.1:${server.listeningPort}"

    @Before
    fun setUp() {
        actions = FakeActions()
        server = ControllerServer(actions, 0)
        server.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, true)
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun get(path: String): Pair<Int, String> {
        val response = http.newCall(Request.Builder().url(base + path).build()).execute()
        response.use { return it.code to it.body?.string().orEmpty() }
    }

    private fun post(path: String, body: String): Pair<Int, JSONObject> {
        val request = Request.Builder().url(base + path).post(body.toRequestBody(jsonMedia)).build()
        http.newCall(request).execute().use { response ->
            return response.code to JSONObject(response.body?.string().orEmpty())
        }
    }

    @Test
    fun servesPhonePage() {
        val (code, body) = get("/")
        assertEquals(200, code)
        assertTrue(body.contains("HomeKTV"))
        assertTrue(body.contains("搜索点歌"))
        assertTrue(body.contains("/api/search"))
        // 回归：postJson 必须声明 charset=utf-8，否则 NanoHTTPD 按 US-ASCII
        // 解码，中文歌名路径变 ? 后播放必然 object not found
        assertTrue(body.contains("application/json; charset=utf-8"))
    }

    @Test
    fun returnsStatusJson() {
        val (code, body) = get("/api/status")
        assertEquals(200, code)
        val json = JSONObject(body)
        assertEquals(true, json.getBoolean("configured"))
        assertEquals("稻香.mkv", json.getString("title"))
        assertEquals(65_000L, json.getLong("positionMs"))
        assertEquals(2, json.getJSONArray("queue").length())
        assertEquals(80, json.getInt("volume"))
        assertEquals(true, json.getBoolean("compatMode"))
        assertEquals(true, json.getBoolean("allowInsecureTls"))
        assertEquals("正在播放", json.getString("state"))
    }

    @Test
    fun searchAndBrowseEndpoints() {
        val (searchCode, searchBody) = get("/api/search?q=" + java.net.URLEncoder.encode("稻香", "UTF-8"))
        assertEquals(200, searchCode)
        val searchJson = JSONObject(searchBody)
        assertEquals(1, searchJson.getJSONArray("items").length())
        assertEquals("100.0 MB", searchJson.getJSONArray("items").getJSONObject(0).getString("sizeText"))
        assertEquals(true, searchJson.getJSONArray("items").getJSONObject(0).getBoolean("video"))
        assertEquals(4, searchJson.getInt("scannedDirs"))

        val (browseCode, browseBody) = get("/api/browse?path=" + java.net.URLEncoder.encode("/音乐", "UTF-8"))
        assertEquals(200, browseCode)
        val entries = JSONObject(browseBody).getJSONArray("entries")
        assertEquals(2, entries.length())
        assertEquals(true, entries.getJSONObject(0).getBoolean("dir"))
        assertEquals(false, entries.getJSONObject(1).getBoolean("dir"))
        assertEquals(true, entries.getJSONObject(1).getBoolean("playable"))
    }

    @Test
    fun playAndQueueEndpointsRecordCalls() {
        val (playCode, playJson) = post("/api/play", """{"path":"/音乐/稻香.mkv","name":"稻香.mkv"}""")
        assertEquals(200, playCode)
        assertEquals(true, playJson.getBoolean("ok"))
        assertEquals(listOf("/音乐/稻香.mkv" to "稻香.mkv"), actions.played)

        val (enqueueCode, enqueueJson) = post("/api/enqueue", """{"path":"/音乐/江南.mp4"}""")
        assertEquals(200, enqueueCode)
        assertEquals(true, enqueueJson.getBoolean("ok"))
        assertEquals(listOf("/音乐/江南.mp4" to "江南.mp4"), actions.queued)

        val (_, missingJson) = post("/api/play", """{"name":"没有路径"}""")
        assertFalse(missingJson.getBoolean("ok"))
    }

    @Test
    fun controlVolumeAndQueueEndpoints() {
        post("/api/control", """{"action":"next"}""")
        post("/api/control", """{"action":"seek","value":12345}""")
        assertEquals(listOf("next" to null, "seek" to 12_345L), actions.controls)

        val (_, volumeJson) = post("/api/volume", """{"value":55}""")
        assertEquals(true, volumeJson.getBoolean("ok"))
        assertEquals(55, actions.volume)

        val (_, removeJson) = post("/api/queue/remove", """{"index":1}""")
        assertEquals(true, removeJson.getBoolean("ok"))
        val (_, removeBadJson) = post("/api/queue/remove", """{"index":9}""")
        assertEquals(false, removeBadJson.getBoolean("ok"))

        val (_, clearJson) = post("/api/queue/clear", "{}")
        assertEquals(true, clearJson.getBoolean("ok"))
    }

    @Test
    fun settingsEndpointDelegatesAndReturnsMessage() {
        val (code, json) = post(
            "/api/settings",
            """{"baseUrl":"192.168.1.10:5244","username":"admin","password":"pw","rootPath":"/音乐/"}""",
        )
        assertEquals(200, code)
        assertEquals(true, json.getBoolean("ok"))
        assertEquals("连接成功", json.getString("message"))
        assertEquals(listOf(listOf("192.168.1.10:5244", "admin", "pw", "/音乐/")), actions.settingsCalls)
        assertEquals(listOf(false), actions.settingsInsecureCalls)

        val (remoteCode, remoteJson) = post(
            "/api/settings",
            """{"baseUrl":"https://pan.example.com/dav","username":"u","password":"p","rootPath":"/","allowInsecureTls":true}""",
        )
        assertEquals(200, remoteCode)
        assertEquals(true, remoteJson.getBoolean("ok"))
        assertEquals(listOf(false, true), actions.settingsInsecureCalls)
    }

    @Test
    fun compatEndpointTogglesMode() {
        val (code, json) = post("/api/compat", """{"enabled":true}""")
        assertEquals(200, code)
        assertEquals(true, json.getBoolean("ok"))
        assertEquals(true, json.getBoolean("enabled"))
        assertEquals(listOf(true), actions.compatCalls)

        val (_, offJson) = post("/api/compat", """{"enabled":false}""")
        assertEquals(false, offJson.getBoolean("enabled"))
        assertEquals(listOf(true, false), actions.compatCalls)
    }

    @Test
    fun phonePageExposesCompatAndRemoteTlsControls() {
        val (_, body) = get("/")
        assertTrue(body.contains("sInsecure"))
        assertTrue(body.contains("sCompat"))
        assertTrue(body.contains("/api/compat"))
        assertTrue(body.contains("allowInsecureTls"))
        assertTrue(body.contains("公网"))
        assertTrue(body.contains("stateLine"))
        assertTrue(body.contains("准备中"))
    }

    @Test
    fun unknownRouteReturns404() {
        val (code, body) = get("/api/nope")
        assertEquals(404, code)
        assertFalse(JSONObject(body).getBoolean("ok"))
    }
}
