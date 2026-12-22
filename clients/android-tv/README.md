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

## 手机遥控 + OpenList 网盘

本地模式下 TV 端内置一个轻量 HTTP 服务（默认 `8686`，被占用时顺延到 `8692`），首页右侧卡片会展示遥控地址与二维码。手机与电视在同一局域网时，扫码或浏览器打开 `http://<电视IP>:8686/` 即可：

- **搜索点歌**：输入歌名 / 歌手 / 路径关键词，TV 端用 WebDAV PROPFIND 按层并行扫描网盘目录（结果缓存 5 分钟），命中后可直接播放或加入队列。
- **浏览网盘**：按目录浏览，文件夹进入、媒体文件播放。
- **播放队列**：查看队列、点播、移除、清空；当前歌曲播完自动接下一首。
- **播放控制**：播放 / 暂停 / 上一首 / 下一首 / 停止 / 音量 / 进度（页面每秒轮询 `/api/status`）。
- **网盘设置**：填写 OpenList WebDAV 地址（如 `http://192.168.1.10:5244/dav`）、用户名、密码、搜索根目录，保存时立即测试连接；配置写入 SharedPreferences，重启后保留。

实现要点：

- 协议只用 WebDAV：`PROPFIND Depth: 1` 列目录 + Basic Auth；播放直接走 WebDAV 文件地址，由 libVLC 取流（凭据同时写入 URL userinfo 与 `:http-user` / `:http-pwd` 媒体选项，日志会脱敏）。
- 搜索限制：最多 200 条结果、240 个目录、5 层深度、12 秒超时，超出会返回 `truncated=true`。
- 媒体过滤：常见视频（mkv/mp4/avi/mov/ts/mpg/rmvb 等）与音频（mp3/flac/wav/m4a 等）扩展名。
- 默认密码以明文存于应用私有 SharedPreferences，仅面向家庭局域网使用。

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
