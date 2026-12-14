# DSH 遥控（Android 客户端）

Kotlin + Jetpack Compose 手机客户端，通过 REST + SSE 连接 DSH 插件启动的 HTTP 服务。服务端契约见 [`../docs/PROTOCOL.md`](../docs/PROTOCOL.md)。

## 构建

用 Android Studio 打开本目录直接 Sync / Run；或命令行：

```powershell
.\gradlew.bat assembleDebug
```

- Gradle wrapper 已包含（8.14.4），无需额外下载 wrapper jar。
- `local.properties` 指向本机 SDK（`A:\AndroidSDK`），换机器改这一行。
- 版本固定：AGP 8.13.2 / Kotlin 2.2.10 / compose compiler 2.2.10 / Compose BOM 2026.02.01 / compileSdk 36 / targetSdk 36 / minSdk 26 / JVM 17。
- 依赖只有 AndroidX + Compose + coroutines；网络用 `HttpURLConnection`，JSON 用 `org.json`，配置用 `SharedPreferences`。
- `androidx.core:core-ktx` 固定 `1.18.0`：1.19.x 要求 compileSdk 37 + AGP 9.1，与当前 AGP 8.13.2 / compileSdk 36 不兼容（已实测）。
- 已实测 `assembleDebug` 编译通过，并 `adb install -r` 到 PLU110 真机验证连接/列表/聊天。

## 目录结构

```
app/src/main/java/com/dsh/remote/
  MainActivity.kt            按 RemoteApp 状态切页（无 Navigation 库）
  data/Models.kt             Session / Workspace / SessionGroup / Message / ToolCall / PendingAttachment / DeliverableFile
  data/Prefs.kt              SharedPreferences（host/port/token/https/sendMode）
  data/RemoteApp.kt          单例状态 + SSE 帧分发 + 工作区分组 + 归档 + 全部网络动作
  net/Api.kt                 HttpURLConnection + Dispatchers.IO + Bearer + ApiException
  net/SseClient.kt           text/event-stream 解析 + 1s/2s/5s/10s 退避重连
  ui/Theme.kt  ui/Format.kt  主题；相对时间 / HH:mm / 轮次用时
  ui/ConnectScreen.kt        连接页（ping 探活 + token 校验）
  ui/SessionListScreen.kt    工作区分组的会话列表 + 已归档视图（长按归档）
  ui/SettingsScreen.kt       设置页（连接 / 发送方式 / 图片缓存 / 关于，全屏可滚动）
  ui/ChatScreen.kt           消息流 / markdown / 工具调用 / 轮次分隔 / 附件输入 / 发送 / 停止
  ui/ChatItems.kt            消息 -> 渲染项（轮次头、工具调用按 kind 分组、tool 输出配对）
  ui/Markdown.kt             轻量 markdown 渲染（**粗体**、`代码`、## 标题、- 列表、``` 代码块）
  data/ImageCache.kt         消息图片磁盘缓存（<filesDir>/tmp/graphs）
  data/DeliverableStore.kt   交付文件落盘（下载目录 / 打开前的缓存 + 文件名消毒）
```

## 与协议的对应

| 协议 | 客户端 |
|---|---|
| `GET /api/ping` | 连接页探活（不带 token） |
| `GET /api/info` | token 校验，401/403 提示「Token 无效」 |
| `GET /api/workspaces` | 列表页工作区分组，按 registry 顺序渲染 |
| `GET /api/sessions` | 进入列表拉取（默认不含归档），SSE `sessions` 覆盖 |
| `GET /api/sessions?archived=1` | 「已归档」视图，取 `archived=true` 的会话 |
| `POST /api/sessions` | 工作区行右侧 ＋，body `{"workspaceId":"…"}`；无工作区时 FAB 新建 `{}` |
| `POST /api/sessions/{id}/archive` | 会话行长按「归档」，body `{"stopActivity":true}` |
| `POST /api/sessions/{id}/unarchive` | 已归档视图长按「取消归档」 |
| `GET /api/sessions/{id}/messages?limit=60` | 进入聊天拉历史，按 `seq` 升序 |
| `POST /api/sessions/{id}/messages` | 发送，`{"text":…,"mode":"queue|steer","images":[…],"files":[…]}`，`mode` 取设置页的发送方式；本地乐观回显；附件 base64 直塞 JSON |
| `Message.images` + `POST /api/sessions/{id}/image` | 气泡内缩略图：内存 → 磁盘（tmp/graphs）→ 网络；点开全屏大图 |
| `Message.toolCalls[].kind/subtitle` | 工具行按 kind 分组，组头「运行命令 ×3」，组内显示 subtitle + 工具名 |
| `GET /api/sessions/{id}/deliverables` | 进入会话时拉取，SSE `message` 帧后节流 1s 刷新，顶栏「刷新」强制刷新；渲染在消息流末尾 |
| `GET /api/sessions/{id}/file?path=…` | 交付文件「下载」/「打开」时取原始字节（二进制，不走 JSON） |
| `POST /api/sessions/{id}/cancel` | 顶栏「停止」，仅 `running=true` 时出现 |
| `GET /api/events` | `SseClient`，处理 hello/sessions/session/removed/message/delta/delta-end/status/title/error；`sessions`/`session` 帧会同时重算分组与归档列表 |

## 附件（图片 / 任意文件）

- 输入框左侧「＋」→「图片」走 `ActivityResultContracts.PickVisualMedia`（ImageOnly，API 26 上自动回退系统文件选择器）；「文件」走 `ActivityResultContracts.OpenDocument` + `arrayOf("*/*")`。都是 SAF，不申请存储权限。
- 选中后在 IO 线程读字节 → base64（`Base64.NO_WRAP`）；单个超过 20MB、空文件、provider 拒绝访问都会用 Snackbar 给中文提示。一次最多 8 个。
- mediaType：先 `ContentResolver.getType`，拿不到或只给 `image/*` 时按扩展名推断，图片再兜底 `image/jpeg`；`image/*` 进 `images`，其余进 `files`。
- 已选附件显示在输入框上方的 chip 里（`图片 · a.png  1.2 MB ×`），点 × 移除；发送按钮在只有附件、没有文字时也可用。
- 发送成功才清空附件，失败保留（文字输入框在点发送时即清空）。本地回显按服务端占位约定拼 `[图片]` / `[文件]`。

## 消息图片

- 用户消息 `images` 非空时在气泡内渲染缩略图：每张最大 200dp、圆角 8dp、按服务端给的 width/height 等比缩放，一行最多两张，加载中显示 60dp 占位 + spinner，失败显示「重试」。
- 点任意缩略图弹全屏黑底大图，点任意处关闭；文本里的 `[图片]` 占位保留；`synthetic` 系统注入消息不渲染图片。
- 取图顺序：内存缓存（`RemoteApp` 内 40 张上限的 map）→ 磁盘 `<filesDir>/tmp/graphs`（文件名 = 安全化图片 id + 扩展名）→ 网络；网络取到的字节回填磁盘并静默忽略写失败。
- 设置页可看缓存占用/张数并一键清空；开启「仅在 Wi-Fi 下加载图片」后，非 Wi-Fi 只显示可点的占位。

## 设置页

- 会话列表右上角「设置」进入（原「断开」按钮移入设置页），全屏可滚动，返回键回列表。
- 连接：host / port / token / HTTPS，`保存并重连`（写 Prefs → disconnect → connect）、`断开`，并显示当前连接状态与控制地址。
- 图片：缓存占用与张数、`清空图片缓存`、`仅在 Wi-Fi 下加载图片`（Prefs `wifiOnlyImages`，默认关）。
- 关于：应用版本（PackageManager）、桥梁地址说明、GitHub 仓库地址文本。
- 发送方式：`队列等待（queue）` / `插入式（steer）` 单选，键 `sendMode`，默认 `queue`，切换即时写 Prefs。

## 交付文件

- 进入会话拉 `deliverables`，收到 SSE `message` 帧后节流 1s 再刷一次；顶栏「刷新」按钮强制刷新。
- 消息流末尾渲染「交付文件」区块：类型徽标（PDF 红底、DOC 蓝、表格绿、演示橙、图片紫、压缩棕）+ 文件名 + description（缺失时 `大小 · 第 N 轮`）+ `下载` / `打开`；`exists=false` 时整卡置灰、按钮禁用。
- `下载`：API 29+ 走 `MediaStore.Downloads` 写 `Download/DSH/`；API 26–28 写 `getExternalFilesDir("downloads")` 并在 Snackbar 里给出绝对路径。下载中按钮变进度圈，完成后 Snackbar「已保存：…」。
- `打开`：先缓存到 `getExternalFilesDir("deliverables")`，再用 `FileProvider`（authority `<applicationId>.files`）+ `ACTION_VIEW` + `createChooser` 打开，带 `FLAG_GRANT_READ_URI_PERMISSION`。
- 文件名消毒：去掉路径与 `: * ? " < > |` 等非法字符，同一目录重名时追加 ` (1)`、` (2)`。

## 已知限制

- 只显示最近 60 条历史，未做向前翻页。
- HTTPS 只切 scheme，不信任自签证书。
- 应用切后台不断开 SSE，由系统回收。
- 未处理审批卡片；收到的文件仍只显示 `[文件]` 占位，不做预览。
- 待发送附件只存在内存里：切会话、返回列表、断开连接都会清空，进程被杀也不恢复；base64 会让 20MB 文件占用约 27MB 字符串内存。
- markdown 只覆盖粗体、行内代码、标题、无序列表、围栏代码块；表格、链接、嵌套列表按原样文本显示。
- 工具输出展开上限 3000 字（超出截断并标注原始长度）。
- 图片磁盘缓存不做过期清理（只在设置页手动清空），单张解码最长边限制 2048px。
- 交付文件一次读进内存（单文件上限 128MB）；`getExternalFilesDir("deliverables")` 缓存不自动清理。
- API 29+ 的下载交给 `MediaStore.Downloads`，同名由系统追加 ` (1)`；`(1)` 规则只在旧系统与缓存目录里由客户端保证。
