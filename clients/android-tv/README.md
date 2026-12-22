# HomeKTV Android TV

`clients/android-tv` 是 HomeKTV 的正式 TV 播放端。它是 Android TV 项目，使用 Kotlin 和 libVLC 播放真实 KTV MV。

Web TV 端保留为调试客户端；真实电视播放、真实 MV 解码和原唱/伴唱音轨切换以本项目为准。浏览器 autoplay 或浏览器音轨支持限制不作为 Android TV 产品体验的判断依据。

## 职责

- 向后端注册 TV 播放器并保持心跳。
- 空闲时展示二维码，供手机扫码进入控制器。
- 播放当前队列歌曲，支持 HTTP Range 媒体流。
- 切换原唱/伴唱音轨。
- 应用手机控制器下发的房间音量。
- 上报播放状态、失败、结束和切换结果。

## 技术栈

```text
Kotlin
Android TV
libVLC
Gradle
```

## 关键目录

```text
clients/android-tv/app/src/main/java/com/liuyue/homektv/
clients/android-tv/app/src/main/res/
clients/android-tv/app/src/test/
```

## 构建

从项目根目录运行：

```bash
cd clients/android-tv
./gradlew :app:testDebugUnitTest :app:assembleDebug --no-daemon
```

APK 输出：

```text
clients/android-tv/app/build/outputs/apk/debug/app-debug.apk
```

## 安装到电视

电视需要开启开发者模式和 ADB 调试。

当前发布策略是手动打包 APK 后覆盖安装，不做应用内自动更新。

```bash
adb connect <TV_IP>:5555
adb install -r clients/android-tv/app/build/outputs/apk/debug/app-debug.apk
```

启动。默认以**本地模式**启动：不连接房间、不注册电视、不显示点歌二维码，打开直接进入本地主界面：

```bash
adb shell am start -W -n com.liuyue.homektv/.MainActivity
```

如需启用房间连接（注册电视 + 手机扫码点歌 + 队列播放），显式传入 `roomConnect`：

```bash
adb shell am start -W \
  -n com.liuyue.homektv/.MainActivity \
  --ez roomConnect true \
  --es room living-room \
  --es deviceName "Living Room TV"
```

如需连接本地开发后端，可以显式指定 `apiBaseUrl`：

```bash
adb shell am start -W \
  -n com.liuyue.homektv/.MainActivity \
  --ez roomConnect true \
  --es apiBaseUrl http://<LAN_IP>:4000 \
  --es room living-room \
  --es deviceName "Living Room TV"
```

本地开发时，`apiBaseUrl` 必须是电视能访问的电脑局域网地址。

## 启动模式

| 模式 | 触发方式 | 行为 |
| --- | --- | --- |
| 本地模式（默认） | 直接启动 | 进入本地主界面并启动手机遥控服务（8686 起），不发起任何房间注册、心跳、轮询或 WebSocket 连接；手机扫码后可搜索 OpenList 网盘并点歌 |
| 房间模式 | `--ez roomConnect true` | 注册电视、展示点歌二维码、接收房间快照与实时事件，行为与之前一致 |
| 直连媒体 | `--es mediaUrl <url>` | 跳过房间与首页，直接播放指定媒体地址 |

默认值由 `LaunchConfig.DEFAULT_ROOM_CONNECT` 控制，需要恢复“启动即连房间”时把它改为 `true` 即可。

## 手机安装与兼容模式

APK 同样可以直接装在手机上（已把 `android.software.leanback` 改为 `required=false`，不强制 TV 设备）。

手机屏幕短边通常只有 360-430dp，横屏电视布局会把首页卡片和二维码裁掉一半，因此新增**兼容模式**：

- 判定：屏幕短边 < 480dp 自动开启；也可用 `--ez compatMode true|false` 强制，或在手机遥控页「网盘设置 → 手机兼容模式」里手动开关（写入 SharedPreferences，重启保留）。
- 布局：竖排紧凑卡片（HomeKTV 标题 + 状态胶囊 + 白色二维码卡片 + 遥控地址 + 「打开遥控页」按钮 + 提示），外层是可滚动容器，二维码边长按屏幕宽高实时计算（`CompatLayout.qrSizePx`：宽度 62%、高度 34%，限制在 104-216dp），横竖屏都不会溢出。
- 交互：允许跟随系统旋转（`onConfigurationChanged` 重新计算尺寸与二维码），点击「打开遥控页」直接调起系统浏览器打开遥控地址，长按地址可复制。
- 播放 HUD 同步收紧字号与内边距，避免小屏文字互相挤压。

```bash
# 手机上强制关闭兼容模式（按电视横屏布局渲染）
adb shell am start -W -n com.liuyue.homektv/.MainActivity --ez compatMode false
```

## 手机遥控 + OpenList 网盘

本地模式下 TV 端内置一个轻量 HTTP 服务（默认 `8686`，被占用时顺延到 `8692`），首页右侧卡片会展示遥控地址与二维码。手机与电视在同一局域网时，扫码或浏览器打开 `http://<电视IP>:8686/` 即可：

- **搜索点歌**：输入歌名 / 歌手 / 路径关键词，TV 端用 WebDAV PROPFIND 按层并行扫描网盘目录（结果缓存 5 分钟），命中后可直接播放或加入队列。
- **浏览网盘**：按目录浏览，文件夹进入、媒体文件播放。
- **播放队列**：查看队列、点播、移除、清空；当前歌曲播完自动接下一首。
- **播放控制**：播放 / 暂停 / 上一首 / 下一首 / 停止 / 音量 / 进度（页面每秒轮询 `/api/status`）。
- **网盘设置**：填写 OpenList WebDAV 地址、用户名、密码、搜索根目录，保存时立即测试连接；配置写入 SharedPreferences，重启后保留。

实现要点：

- 列目录用 WebDAV：`PROPFIND Depth: 1` + Basic Auth（凭据写入 URL userinfo 与 `:http-user` / `:http-pwd`，日志脱敏）。
- 播放优先走 AList 原生 API：`POST /api/auth/login` 拿 token → `POST /api/fs/link` 拿带签名的直链及随行请求头（真实响应字段是单数 `header` 且值为数组，`User-Agent` / `Referer` 写入 libVLC 的 `:http-user-agent` / `:http-referrer`）。`fs/link` 只允许管理员账号，非管理员或直链要求 Cookie（libVLC 发不了）时改用普通用户接口 `POST /api/fs/get` 的 `raw_url`（网页播放同款，可能是 `/p/...` 代理签名地址）。这是为了绕开 WebDAV GET 对夸克等网盘返回 404 的问题（列目录正常、网页能播、WebDAV GET 却 404）；解析在后台线程进行，带竞态保护，解析失败时回退到 WebDAV 文件地址，直链起播失败/超时也会自动改走 WebDAV 重试一次。
- 搜索限制：最多 200 条结果、240 个目录、5 层深度、20 秒超时，超出会返回 `truncated=true`。
- 限流保护：目录扫描并发 3 路，所有 PROPFIND 请求经 `RequestPacer` 节流（默认 180ms 间隔 ≈ 5.5 req/s）；遇到 429/503 时按 `Retry-After` 与指数退避（间隔最多翻倍到 2s）自动重试 3 次，连续成功后缓慢恢复。多次重试仍被限流会提示「429 请求过于频繁」，此时把搜索根目录设小一些即可。
- 媒体过滤：常见视频（mkv/mp4/avi/mov/ts/mpg/rmvb 等）与音频（mp3/flac/wav/m4a 等）扩展名。
- 默认密码以明文存于应用私有 SharedPreferences，仅面向家庭局域网使用。
- 音轨显示：起播后每 400ms 轮询一次 `audioTracks`（最多 4.8 秒），读到就显示「音轨 x/y」；libVLC 对 WebDAV 流一直不给轨道列表时回落为「默认音轨」，不会卡在「正在读取音轨」。
- 手机遥控页会同步电视端的真实状态（含「准备中」与错误信息）；媒体打开期间播放按钮显示「准备中」并禁用，避免对尚未打开的流重复发播放指令；60 秒仍未开始播放会先自动回退 WebDAV 重试，仍失败才提示「播放失败：打开超时」。
- 播放失败诊断：libVLC 的 `EncounteredError` 事件不带错误码，401/404/限流/编码不支持都会触发同一事件。失败后 TV 端在后台对媒体地址做一组轻量探测（同源才带 Basic Auth、按配置放宽证书）：首跳状态、跟随重定向后的最终状态、以及「不带 Range」的对照状态。据此把结果转成中文原因，电视 HUD 与手机状态行同步显示。
  - 404 会进一步区分来源：`网盘路径不存在`（带/不带 Range 均 404，请检查搜索根目录与文件路径）、`下载地址失效（重定向后 404）`（AList 直链/反代问题，升级 OpenList 或检查反向代理）、`网盘不支持分段请求（Range 导致 404）`（带 Range 失败、不带 Range 成功，此时文件其实存在）、`服务端曲库找不到文件`（房间模式 `/media/nas/...`，文件未导入到服务器 NAS 目录）。
  - 判定顺序：先用「不带 Range 的对照结果」排除 Range 误判，再区分路径/重定向问题，避免把 AList 拒绝 Range 请求误报成「文件不存在」。
  - 这是 AList/OpenList 已知问题：WebDAV 能列目录但读文件 404 常由反向代理未正确转发 `Location`/`Depth` 头、或存储驱动的直链模式引起（参见 alist issue #4335）。
  - 其余网络错误（域名解析失败、连接超时、证书校验失败）与 401/403/405/429/5xx 也会转成对应中文提示。
- 勾选「忽略 HTTPS 证书校验」时，libVLC 取流也会跳过 TLS 校验（`:http-verify-cert=0`），避免列目录成功但播放卡住。

### 远程（公网）OpenList WebDAV

除了局域网地址，也支持公网域名 / 反代 / 自定义端口的远程 OpenList：

- 地址支持 `https://pan.example.com/dav`、`https://pan.example.com:8443/openlist/dav`、IPv6 字面量等；不写协议时，局域网地址默认 `http://`，公网域名默认 `https://`。
- 自动跟随 `301/302/303/307/308` 重定向（保留 `PROPFIND` 方法与 `Depth` 头，最多 4 跳）；跨域重定向不再携带 `Authorization`，避免凭据外泄。
- 超时按公网延迟放宽：连接 10s、读取 25s、整体 45s。
- 失败原因给出中文可读提示：域名解析失败、连接超时、端口不可达、401/403/404/405、429 限流、503 不可用、HTTPS 证书校验失败等。
- 自签名证书或内网反代：在「网盘设置」勾选「忽略 HTTPS 证书校验（自签名证书）」，配置项为 `OpenListConfig.allowInsecureTls`（默认关闭）。

## 播放规则

真实单文件 MV 使用双音轨模型：

```text
original     原唱
instrumental 伴唱/伴奏
```

后端给 TV 下发 `selectedTrackRef`，Android 端会按音轨顺序优先匹配 libVLC 的运行时音轨。左下角会显示当前模式和音轨编号。

当前播放同一时间只启用一条音轨。手机控制器上的音量是房间级单音量，会应用到当前正在播放的音轨。

## 基线验证

完整步骤见 [部署说明](../../docs/deployment.md) 的“真实 Android TV 基线验证”。每次修改 Android TV 播放、后端播放状态、手机控制器或部署脚本后，至少回归：

- 空闲页二维码。
- 手机扫码进入控制器。
- 搜索真实歌曲并点歌。
- Android TV 播放真实 MV。
- 切歌、顶歌、删除。
- 双音轨歌曲的原唱/伴唱切换。
- 房间音量控制。
- 手机控制器关闭后重新进入。

## 相关文档

- [部署说明](../../docs/deployment.md)
- [当前架构](../../docs/KTV-ARCHITECTURE.md)
- [真实曲库索引](../../docs/KTV-FULL-INDEX.md)
