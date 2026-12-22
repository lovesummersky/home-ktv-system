package com.liuyue.homektv

import fi.iki.elonen.NanoHTTPD
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class ControllerStatus(
    val configured: Boolean,
    val baseUrl: String,
    val rootPath: String,
    val username: String,
    val title: String?,
    val playing: Boolean,
    val paused: Boolean,
    val positionMs: Long,
    val lengthMs: Long,
    val volume: Int,
    val queue: List<String>,
    val currentIndex: Int,
    val controllerUrl: String,
    val message: String? = null,
    val state: String = "",
    val compatMode: Boolean = false,
    val allowInsecureTls: Boolean = false,
)

data class SettingsUpdateResult(
    val ok: Boolean,
    val message: String,
    val entryCount: Int = 0,
)

/** TV 端需要暴露给手机遥控页的能力。 */
interface ControllerActions {
    fun status(): ControllerStatus
    fun updateSettings(
        baseUrl: String,
        username: String,
        password: String,
        rootPath: String,
        allowInsecureTls: Boolean,
    ): SettingsUpdateResult
    fun search(keyword: String): SearchOutcome
    fun browse(path: String): List<WebDavEntry>
    fun playNow(path: String, name: String): Boolean
    fun enqueue(path: String, name: String): Boolean
    fun control(action: String, value: Long?): Boolean
    fun setVolume(percent: Int): Boolean
    fun queueRemove(index: Int): Boolean
    fun queueClear(): Boolean
    fun setCompatMode(enabled: Boolean): Boolean
}

/**
 * TV 端内置的遥控服务：手机浏览器打开 http://<电视IP>:8686/ 即可搜索网盘、点歌、控制播放、配置 OpenList。
 */
class ControllerServer(
    private val actions: ControllerActions,
    port: Int,
) : NanoHTTPD("0.0.0.0", port) {

    override fun serve(session: IHTTPSession): Response {
        return try {
            val uri = session.uri.orEmpty()
            val method = session.method
            when {
                method == Method.GET && (uri == "/" || uri == "/index.html") ->
                    newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", PHONE_PAGE)
                        .noCache()

                method == Method.GET && uri == "/api/status" -> json(statusJson())
                method == Method.GET && uri == "/api/search" -> json(searchJson(queryParam(session, "q")))
                method == Method.GET && uri == "/api/browse" -> json(browseJson(queryParam(session, "path")))
                method == Method.POST && uri == "/api/settings" -> json(settingsJson(bodyJson(session)))
                method == Method.POST && uri == "/api/play" -> json(playJson(bodyJson(session), enqueue = false))
                method == Method.POST && uri == "/api/enqueue" -> json(playJson(bodyJson(session), enqueue = true))
                method == Method.POST && uri == "/api/control" -> json(controlJson(bodyJson(session)))
                method == Method.POST && uri == "/api/volume" -> json(volumeJson(bodyJson(session)))
                method == Method.POST && uri == "/api/queue/remove" -> json(queueRemoveJson(bodyJson(session)))
                method == Method.POST && uri == "/api/queue/clear" -> json(
                    JSONObject().put("ok", actions.queueClear()),
                )
                method == Method.POST && uri == "/api/compat" -> json(compatJson(bodyJson(session)))
                else -> errorJson(Response.Status.NOT_FOUND, "接口不存在")
            }
        } catch (e: Exception) {
            errorJson(Response.Status.INTERNAL_ERROR, e.message ?: "服务异常")
        }
    }

    private fun statusJson(): JSONObject {
        val status = actions.status()
        return JSONObject().apply {
            put("configured", status.configured)
            put("baseUrl", status.baseUrl)
            put("rootPath", status.rootPath)
            put("username", status.username)
            put("title", status.title ?: JSONObject.NULL)
            put("playing", status.playing)
            put("paused", status.paused)
            put("positionMs", status.positionMs)
            put("lengthMs", status.lengthMs)
            put("volume", status.volume)
            put("currentIndex", status.currentIndex)
            put("controllerUrl", status.controllerUrl)
            put("message", status.message ?: JSONObject.NULL)
            put("state", status.state)
            put("compatMode", status.compatMode)
            put("allowInsecureTls", status.allowInsecureTls)
            put("queue", JSONArray().apply { status.queue.forEach { put(it) } })
        }
    }

    private fun searchJson(keyword: String): JSONObject {
        val outcome = actions.search(keyword)
        return JSONObject().apply {
            put("keyword", keyword)
            put("scannedDirs", outcome.scannedDirs)
            put("truncated", outcome.truncated)
            put("elapsedMs", outcome.elapsedMs)
            put("error", outcome.error ?: JSONObject.NULL)
            put("items", entriesJson(outcome.items))
        }
    }

    private fun browseJson(path: String): JSONObject {
        val entries = runCatching { actions.browse(path) }.getOrElse { error ->
            return JSONObject().apply {
                put("path", OpenListConfig.normalizeRootPath(path))
                put("error", error.message ?: "读取目录失败")
                put("entries", JSONArray())
            }
        }
        val sorted = MediaFiles.sortEntries(entries)
        return JSONObject().apply {
            put("path", OpenListConfig.normalizeRootPath(path))
            put("error", JSONObject.NULL)
            put("entries", entriesJson(sorted))
        }
    }

    private fun entriesJson(entries: List<WebDavEntry>): JSONArray {
        val array = JSONArray()
        for (entry in entries) {
            array.put(
                JSONObject().apply {
                    put("path", entry.path)
                    put("name", entry.name)
                    put("dir", entry.isDirectory)
                    put("playable", !entry.isDirectory && MediaFiles.isMedia(entry.name))
                    put("sizeBytes", entry.sizeBytes)
                    put("sizeText", MediaFiles.formatSize(entry.sizeBytes))
                    put("video", MediaFiles.isVideo(entry.name))
                },
            )
        }
        return array
    }

    private fun settingsJson(body: JSONObject): JSONObject {
        val result = actions.updateSettings(
            baseUrl = body.optString("baseUrl"),
            username = body.optString("username"),
            password = body.optString("password"),
            rootPath = body.optString("rootPath"),
            allowInsecureTls = body.optBoolean("allowInsecureTls", false),
        )
        return JSONObject().apply {
            put("ok", result.ok)
            put("message", result.message)
            put("entryCount", result.entryCount)
        }
    }

    private fun compatJson(body: JSONObject): JSONObject {
        val enabled = body.optBoolean("enabled", false)
        val ok = actions.setCompatMode(enabled)
        return JSONObject().apply {
            put("ok", ok)
            put("enabled", enabled)
            put("message", if (ok) (if (enabled) "已开启兼容模式" else "已关闭兼容模式") else "切换失败")
        }
    }

    private fun playJson(body: JSONObject, enqueue: Boolean): JSONObject {
        val path = body.optString("path").trim()
        val name = body.optString("name").trim().ifEmpty { path.substringAfterLast('/') }
        if (path.isEmpty()) return JSONObject().put("ok", false).put("message", "缺少文件路径")
        val ok = if (enqueue) actions.enqueue(path, name) else actions.playNow(path, name)
        return JSONObject().apply {
            put("ok", ok)
            put("message", if (ok) "已加入" else "操作失败")
        }
    }

    private fun controlJson(body: JSONObject): JSONObject {
        val action = body.optString("action").trim().lowercase()
        val value = if (body.has("value") && !body.isNull("value")) body.optLong("value") else null
        val ok = actions.control(action, value)
        return JSONObject().apply {
            put("ok", ok)
            put("action", action)
        }
    }

    private fun volumeJson(body: JSONObject): JSONObject {
        val percent = body.optInt("value", -1)
        if (percent < 0) return JSONObject().put("ok", false).put("message", "缺少音量")
        val ok = actions.setVolume(percent.coerceIn(0, 100))
        return JSONObject().apply {
            put("ok", ok)
            put("volume", percent.coerceIn(0, 100))
        }
    }

    private fun queueRemoveJson(body: JSONObject): JSONObject {
        val index = body.optInt("index", -1)
        return JSONObject().put("ok", actions.queueRemove(index))
    }

    private fun queryParam(session: IHTTPSession, name: String): String {
        return session.parameters[name]?.firstOrNull().orEmpty()
    }

    // 注意：手机页 postJson 必须带 charset=utf-8。NanoHTTPD 在 Content-Type
    // 没写 charset 时按 US-ASCII 解码 body，中文路径会变成一串 ?，
    // 之后拿这个路径去 AList 取直链必然 object not found。
    private fun bodyJson(session: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        runCatching { session.parseBody(files) }
        val raw = files["postData"].orEmpty()
        if (raw.isBlank()) return JSONObject()
        return runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
    }

    private fun json(body: JSONObject): Response {
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body.toString()).noCache()
    }

    private fun errorJson(status: Response.IStatus, message: String): Response {
        val body = JSONObject().put("ok", false).put("message", message)
        return newFixedLengthResponse(status, "application/json; charset=utf-8", body.toString()).noCache()
    }

    private fun Response.noCache(): Response {
        addHeader("Cache-Control", "no-store")
        return this
    }

    companion object {
        val DEFAULT_PORTS = 8686..8692

        fun startOnAvailablePort(actions: ControllerActions, ports: IntRange = DEFAULT_PORTS): ControllerServer? {
            for (port in ports) {
                val server = ControllerServer(actions, port)
                try {
                    server.start(SOCKET_READ_TIMEOUT, true)
                    return server
                } catch (_: IOException) {
                    runCatching { server.stop() }
                }
            }
            return null
        }
    }
}

internal const val PHONE_PAGE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no">
<meta name="theme-color" content="#070b12">
<title>HomeKTV 手机遥控</title>
<style>
:root{color-scheme:dark}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#070b12;color:#e2e8f0;font:15px/1.5 -apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif;padding-bottom:34px}
header{display:flex;align-items:center;justify-content:space-between;padding:14px 16px 6px}
.brand{font-size:19px;font-weight:800;letter-spacing:.5px}
.brand span{font-size:12px;font-weight:600;color:#94a3b8;margin-left:6px}
.pill{font-size:12px;padding:3px 10px;border-radius:999px;background:#1e293b;color:#94a3b8;border:1px solid #334155}
.pill.ok{color:#34d399;border-color:#34d39955;background:#34d3991a}
.pill.bad{color:#f87171;border-color:#f8717155;background:#f871711a}
.card{margin:8px 14px;padding:16px;border-radius:14px;background:linear-gradient(180deg,#0f172a,#0b1220);border:1px solid #1e293b}
.title{font-size:17px;font-weight:700;min-height:24px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.progress{height:6px;border-radius:999px;background:#1e293b;margin-top:14px;overflow:hidden}
.bar{height:100%;width:0;background:linear-gradient(90deg,#22d3ee,#34d399);border-radius:999px;transition:width .3s linear}
.times{display:flex;justify-content:space-between;font-size:12px;color:#64748b;margin-top:6px}
.controls{display:flex;gap:10px;justify-content:center;margin-top:12px}
.controls button{flex:1;max-width:96px;height:46px;border-radius:12px;border:1px solid #334155;background:#111c2e;color:#e2e8f0;font-size:18px}
.controls button.primary{background:linear-gradient(135deg,#0891b2,#059669);border:none;color:#fff}
.vol{display:flex;align-items:center;gap:10px;margin-top:14px;font-size:12px;color:#94a3b8}
.vol input{flex:1;accent-color:#22d3ee}
.tabs{display:flex;gap:8px;padding:10px 14px 4px;overflow-x:auto}
.tab{flex:0 0 auto;padding:8px 14px;border-radius:999px;border:1px solid #1e293b;background:#0b1220;color:#94a3b8;font-size:13px}
.tab.active{color:#fff;border-color:#22d3ee66;background:#22d3ee1f}
.tabpane{padding:8px 14px}
.hidden{display:none}
.searchbar{display:flex;gap:8px}
input{width:100%;height:44px;border-radius:12px;border:1px solid #334155;background:#0b1220;color:#e2e8f0;padding:0 14px;font-size:15px;outline:none}
input:focus{border-color:#22d3ee}
button.primary{height:44px;padding:0 18px;border-radius:12px;border:none;background:linear-gradient(135deg,#0891b2,#059669);color:#fff;font-size:15px;font-weight:700}
button.wide{width:100%;margin-top:16px}
button.ghost{width:100%;height:42px;margin-top:10px;border-radius:12px;border:1px solid #334155;background:transparent;color:#94a3b8;font-size:14px}
.meta{font-size:12px;color:#64748b;margin:10px 2px;min-height:16px}
.list{display:flex;flex-direction:column;gap:8px;margin-top:6px}
.item{display:flex;align-items:center;gap:10px;padding:12px 14px;border-radius:12px;background:#0d1626;border:1px solid #17243a}
.item .info{flex:1;min-width:0}
.item .name{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
.item .sub{font-size:12px;color:#64748b;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;margin-top:2px}
.item .act{flex:0 0 auto;display:flex;gap:6px}
.item .act button{height:34px;padding:0 12px;border-radius:9px;border:1px solid #334155;background:#111c2e;color:#e2e8f0;font-size:13px}
.item .act button.play{background:#0891b2;border:none;color:#fff;font-weight:700}
.crumbs{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:8px}
.crumbs button{padding:4px 10px;border-radius:8px;border:1px solid #1e293b;background:#0b1220;color:#cbd5e1;font-size:12px}
label{display:block;font-size:12px;color:#94a3b8;margin:14px 0 6px}
.spinner{display:inline-block;width:12px;height:12px;border:2px solid #334155;border-top-color:#22d3ee;border-radius:50%;animation:spin .8s linear infinite;vertical-align:-2px;margin-right:6px}
@keyframes spin{to{transform:rotate(360deg)}}
.empty{padding:26px 0;text-align:center;color:#475569;font-size:13px}
label.check{display:flex;align-items:center;gap:9px;font-size:13px;color:#cbd5e1;margin:12px 0 0;line-height:1.4}
label.check input{width:18px;height:18px;flex:0 0 auto;padding:0;accent-color:#22d3ee}
.hint{font-size:11px;color:#64748b;margin-top:6px;line-height:1.5}
</style>
</head>
<body>
<header>
  <div class="brand">HomeKTV<span>手机遥控</span></div>
  <div id="conn" class="pill">连接中…</div>
</header>

<section class="card">
  <div id="title" class="title">未在播放</div>
  <div class="progress"><div id="bar" class="bar"></div></div>
  <div class="times"><span id="pos">00:00</span><span id="len">00:00</span></div>
  <div class="controls">
    <button id="btnPrev">⏮</button>
    <button id="btnToggle" class="primary">▶</button>
    <button id="btnNext">⏭</button>
    <button id="btnStop">⏹</button>
  </div>
  <div class="vol"><span>音量</span><input id="vol" type="range" min="0" max="100" value="80"><span id="volVal">80</span></div>
  <div id="stateLine" class="meta">待播放</div>
</section>

<nav class="tabs">
  <button class="tab active" data-tab="search">搜索点歌</button>
  <button class="tab" data-tab="browse">浏览网盘</button>
  <button class="tab" data-tab="queue">播放队列</button>
  <button class="tab" data-tab="settings">网盘设置</button>
</nav>

<section id="pane-search" class="tabpane">
  <div class="searchbar"><input id="q" placeholder="搜索歌名 / 歌手 / 路径" autocomplete="off"><button id="btnSearch" class="primary">搜索</button></div>
  <div id="searchMeta" class="meta"></div>
  <div id="results" class="list"></div>
</section>

<section id="pane-browse" class="tabpane hidden">
  <div id="crumbs" class="crumbs"></div>
  <div id="browseMeta" class="meta"></div>
  <div id="browseList" class="list"></div>
</section>

<section id="pane-queue" class="tabpane hidden">
  <div id="queueMeta" class="meta"></div>
  <div id="queueList" class="list"></div>
  <button id="btnClearQueue" class="ghost">清空队列</button>
</section>

<section id="pane-settings" class="tabpane hidden">
  <label>OpenList WebDAV 地址（支持局域网与公网远程地址）</label>
  <input id="sBase" placeholder="https://pan.example.com/dav" autocomplete="off">
  <div class="hint">公网地址填 https://域名:端口/dav；局域网填 http://192.168.x.x:5244/dav</div>
  <label>用户名</label>
  <input id="sUser" autocomplete="off">
  <label>密码</label>
  <input id="sPass" type="password" autocomplete="new-password" placeholder="保存后不会回显">
  <label>搜索根目录</label>
  <input id="sRoot" placeholder="/" autocomplete="off">
  <label class="check"><input id="sInsecure" type="checkbox"> 忽略 HTTPS 证书校验（自签名证书 / 内网反代）</label>
  <button id="btnSave" class="primary wide">保存并测试连接</button>
  <div id="saveMsg" class="meta"></div>
  <label>手机兼容模式</label>
  <label class="check"><input id="sCompat" type="checkbox"> 开启后使用竖排紧凑布局，二维码完整显示</label>
  <div class="hint">装在手机上时默认自动开启；电视端如遇小屏裁切也可手动打开。</div>
  <div id="compatMsg" class="meta"></div>
</section>

<script>
function el(id){return document.getElementById(id)}
function fmt(ms){if(!ms||ms<0){return '00:00'}var s=Math.floor(ms/1000);var m=Math.floor(s/60);s=s%60;return (m<10?'0':'')+m+':'+(s<10?'0':'')+s}
function getJson(url){return fetch(url).then(function(r){return r.json()})}
function postJson(url,body){return fetch(url,{method:'POST',headers:{'Content-Type':'application/json; charset=utf-8'},body:JSON.stringify(body||{})}).then(function(r){return r.json()})}
var lastStatus=null;
var settingsPrefilled=false;
var compatPrefilled=false;
var currentTab='search';
var browsePath='';
var searching=false;

function refreshStatus(){
  getJson('/api/status').then(function(s){
    lastStatus=s;
    var conn=el('conn');
    conn.textContent=s.configured?'网盘已连接':'未配置网盘';
    conn.className='pill '+(s.configured?'ok':'bad');
    el('title').textContent=s.title||'未在播放';
    var len=s.lengthMs||0;var pos=s.positionMs||0;
    el('pos').textContent=fmt(pos);
    el('len').textContent=fmt(len);
    el('bar').style.width=len>0?Math.min(100,pos/len*100)+'%':'0%';
    var state=s.state||'';
    var preparing=state.indexOf('正在打开')>=0 || state.indexOf('缓冲')>=0 || state.indexOf('准备中')>=0 || state.indexOf('正在读取')>=0;
    var extra=(s.message&&state.indexOf(s.message)<0)?' · '+s.message:'';
    el('stateLine').textContent=(state+extra)||'待播放';
    el('btnToggle').textContent=preparing?'准备中':(s.playing?'⏸':'▶');
    el('btnToggle').disabled=preparing;
    if(document.activeElement!==el('vol')){
      el('vol').value=s.volume;
      el('volVal').textContent=s.volume;
    }
    renderQueue(s.queue||[],s.currentIndex);
    if(!settingsPrefilled&&s.baseUrl){
      el('sBase').value=s.baseUrl;
      el('sUser').value=s.username||'';
      el('sRoot').value=s.rootPath||'/';
      el('sInsecure').checked=!!s.allowInsecureTls;
      settingsPrefilled=true;
    }
    if(!compatPrefilled){
      el('sCompat').checked=!!s.compatMode;
      compatPrefilled=true;
    }
  }).catch(function(){
    var c=el('conn');c.textContent='已断开';c.className='pill bad';
  });
}

function itemRow(item,onPlay,onQueue,subText){
  var row=document.createElement('div');row.className='item';
  var info=document.createElement('div');info.className='info';
  var name=document.createElement('div');name.className='name';name.textContent=item.name;
  var sub=document.createElement('div');sub.className='sub';sub.textContent=subText;
  info.appendChild(name);info.appendChild(sub);
  var act=document.createElement('div');act.className='act';
  if(onQueue){
    var bq=document.createElement('button');bq.textContent='+队列';
    bq.onclick=function(){onQueue(item)};act.appendChild(bq);
  }
  if(onPlay){
    var bp=document.createElement('button');bp.className='play';bp.textContent='播放';
    bp.onclick=function(){onPlay(item)};act.appendChild(bp);
  }
  row.appendChild(info);row.appendChild(act);
  return row;
}

function playItem(item){
  el('searchMeta').textContent='已在电视上发起播放：'+item.name+' · 正在等待电视打开媒体…';
  postJson('/api/play',{path:item.path,name:item.name}).then(function(r){
    el('searchMeta').textContent=r.ok?'已在电视上发起播放：'+item.name:'播放指令失败：'+(r.message||'');
    refreshStatus();
  }).catch(function(e){el('searchMeta').textContent='请求失败：'+e});
}
function queueItem(item){
  postJson('/api/enqueue',{path:item.path,name:item.name}).then(function(r){
    el('searchMeta').textContent=r.ok?'已加入队列：'+item.name:'加入失败';
  });
}

function doSearch(){
  var q=el('q').value.trim();
  if(!q||searching){return}
  searching=true;
  el('searchMeta').innerHTML='<span class="spinner"></span>正在扫描网盘…';
  el('results').innerHTML='';
  getJson('/api/search?q='+encodeURIComponent(q)).then(function(d){
    searching=false;
    var meta='扫描 '+d.scannedDirs+' 个目录 · 用时 '+(d.elapsedMs/1000).toFixed(1)+' 秒 · 命中 '+d.items.length+' 首';
    if(d.truncated){meta+=' · 结果已截断'}
    if(d.error){meta+=' · '+d.error}
    el('searchMeta').textContent=meta;
    var box=el('results');box.innerHTML='';
    if(!d.items.length){
      var empty=document.createElement('div');empty.className='empty';empty.textContent='没有找到匹配的媒体文件';box.appendChild(empty);
      return;
    }
    d.items.forEach(function(item){
      box.appendChild(itemRow(item,playItem,queueItem,(item.video?'视频':'音频')+' · '+item.sizeText+' · '+item.path));
    });
  }).catch(function(e){
    searching=false;
    el('searchMeta').textContent='搜索失败：'+e;
  });
}

function browse(path){
  browsePath=path||'';
  el('browseMeta').innerHTML='<span class="spinner"></span>正在读取目录…';
  el('browseList').innerHTML='';
  getJson('/api/browse?path='+encodeURIComponent(browsePath)).then(function(d){
    browsePath=d.path;
    renderCrumbs(browsePath);
    var list=el('browseList');list.innerHTML='';
    if(d.error){
      el('browseMeta').textContent='读取失败：'+d.error;
      return;
    }
    var entries=d.entries||[];
    el('browseMeta').textContent=browsePath+' · 共 '+entries.length+' 项';
    if(!entries.length){
      var empty=document.createElement('div');empty.className='empty';empty.textContent='空目录';list.appendChild(empty);
      return;
    }
    entries.forEach(function(entry){
      if(entry.dir){
        list.appendChild(itemRow(entry,function(e){browse(e.path)},null,'文件夹'));
      }else if(entry.playable){
        list.appendChild(itemRow(entry,playItem,queueItem,(entry.video?'视频':'音频')+' · '+entry.sizeText));
      }else{
        list.appendChild(itemRow(entry,null,null,'非媒体文件 · '+entry.sizeText));
      }
    });
  }).catch(function(e){
    el('browseMeta').textContent='读取失败：'+e;
  });
}

function renderCrumbs(path){
  var box=el('crumbs');box.innerHTML='';
  var root=document.createElement('button');root.textContent='根目录';
  root.onclick=function(){browse('')};box.appendChild(root);
  if(!path||path==='/'){return}
  var parts=path.split('/').filter(function(p){return p.length>0});
  var acc='';
  parts.forEach(function(part){
    acc=acc+'/'+part;
    var target=acc;
    var b=document.createElement('button');b.textContent=part;
    b.onclick=function(){browse(target)};box.appendChild(b);
  });
}

function renderQueue(queue,currentIndex){
  var list=el('queueList');
  if(!list){return}
  list.innerHTML='';
  el('queueMeta').textContent='共 '+queue.length+' 首';
  if(!queue.length){
    var empty=document.createElement('div');empty.className='empty';empty.textContent='队列为空，去搜索点歌吧';list.appendChild(empty);
    return;
  }
  queue.forEach(function(name,index){
    var row=document.createElement('div');row.className='item';
    var info=document.createElement('div');info.className='info';
    var n=document.createElement('div');n.className='name';n.textContent=(index===currentIndex?'▶ ':'')+name;
    var s=document.createElement('div');s.className='sub';s.textContent=index===currentIndex?'正在播放':'第 '+(index+1)+' 首';
    info.appendChild(n);info.appendChild(s);
    var act=document.createElement('div');act.className='act';
    var bp=document.createElement('button');bp.className='play';bp.textContent='播放';
    bp.onclick=function(){postJson('/api/control',{action:'select',value:index}).then(refreshStatus)};
    var br=document.createElement('button');br.textContent='移除';
    br.onclick=function(){postJson('/api/queue/remove',{index:index}).then(refreshStatus)};
    act.appendChild(bp);act.appendChild(br);
    row.appendChild(info);row.appendChild(act);
    list.appendChild(row);
  });
}

function control(action,value){
  postJson('/api/control',{action:action,value:value}).then(refreshStatus);
}

function saveSettings(){
  var payload={baseUrl:el('sBase').value,username:el('sUser').value,password:el('sPass').value,rootPath:el('sRoot').value,allowInsecureTls:el('sInsecure').checked};
  el('saveMsg').innerHTML='<span class="spinner"></span>正在连接 OpenList…';
  postJson('/api/settings',payload).then(function(r){
    el('saveMsg').textContent=r.message;
    el('saveMsg').style.color=r.ok?'#34d399':'#f87171';
    if(r.ok){el('sPass').value=''}
    refreshStatus();
  }).catch(function(e){el('saveMsg').textContent='保存失败：'+e;el('saveMsg').style.color='#f87171'});
}

el('btnToggle').onclick=function(){control('toggle')};
el('btnNext').onclick=function(){control('next')};
el('btnPrev').onclick=function(){control('prev')};
el('btnStop').onclick=function(){control('stop')};
el('btnSearch').onclick=doSearch;
el('q').addEventListener('keydown',function(e){if(e.key==='Enter'){doSearch()}});
el('btnClearQueue').onclick=function(){postJson('/api/queue/clear',{}).then(refreshStatus)};
el('btnSave').onclick=saveSettings;
el('sCompat').addEventListener('change',function(){
  var enabled=el('sCompat').checked;
  el('compatMsg').textContent='正在切换…';
  postJson('/api/compat',{enabled:enabled}).then(function(r){
    el('compatMsg').textContent=r.message||'已切换';
    refreshStatus();
  }).catch(function(e){
    el('compatMsg').textContent='切换失败：'+e;
    el('sCompat').checked=!enabled;
  });
});
el('vol').addEventListener('change',function(){
  var v=parseInt(el('vol').value,10);
  el('volVal').textContent=v;
  postJson('/api/volume',{value:v}).then(refreshStatus);
});

document.querySelectorAll('.tab').forEach(function(tab){
  tab.onclick=function(){
    document.querySelectorAll('.tab').forEach(function(t){t.className='tab'});
    tab.className='tab active';
    currentTab=tab.getAttribute('data-tab');
    ['search','browse','queue','settings'].forEach(function(name){
      el('pane-'+name).className='tabpane'+(name===currentTab?'':' hidden');
    });
    if(currentTab==='browse'&&!el('browseList').hasChildNodes()){browse('')}
  };
});

refreshStatus();
setInterval(refreshStatus,1000);
</script>
</body>
</html>
"""
