# DSH 遥控（dsh-remote）

用手机查看并控制 **所有 DSH 会话**：一个零依赖的 DSH Host 插件在独立端口上提供 HTTP + SSE 接口，配一个 Kotlin/Compose 安卓客户端（另附手机浏览器控制台）。

```
┌──────────── 电脑：DSH 进程 ────────────┐        ┌──── 手机 ────┐
│ 会话/Agent/标题/事件                    │        │ Android App  │
│        │                                │  LAN   │ 或 浏览器     │
│  dsh-remote 插件 ─ HTTP :48765 ─────────────────▶│ 连接页        │
│        │   REST + SSE（Bearer token）    │        │ 会话列表      │
│   sessionController / sessionQuery      │        │ 聊天/流式/停止 │
└────────────────────────────────────────┘        └──────────────┘
```

## 目录

| 路径 | 内容 |
|---|---|
| 仓库根目录 | DSH 插件本体（Host-only bundle，零第三方依赖）：`index.js`、`lib/`、`cordis.patch.yml`、`locale/`、`icon.svg` |
| `android/` | 安卓客户端（Kotlin 2.2.10 + Compose，已带 Gradle wrapper） |
| `docs/PROTOCOL.md` | 服务端 ↔ 客户端协议 v1（REST + SSE 帧定义） |
| `docs/DETAIL.md` | 插件详情页说明（功能、配置、安全、限制） |
| `tmpscripts/` | 本地自测脚本，`.gitignore` 排除，不入库 |

## 快速开始

### 1. 安装插件

DSH 里打开 **插件 → 添加插件（Add plugin）**，选择**本仓库根目录**（DSH 把根目录当插件包）；启用 `dsh-remote`（手机遥控）这一行。

插件立即监听 `0.0.0.0:48765`，并写入：

```
~/.dsh/dsh-remote/token        # 访问 token（首次启动生成，重启不变）
~/.dsh/dsh-remote/status.json  # 端口、局域网 URL、token、启动时间
```

想把端口或 token 固定下来，在 profile 的 `cordis.patch.yml` 里改这一行的 `config`：

```yaml
- id: dsh-remote
  name: '@local/dsh-remote'
  config:
    port: 48765
    host: 0.0.0.0
    token: ''        # 留空 = 使用 ~/.dsh/dsh-remote/token
```

可选配置：`maxHistory`（单次历史条数，默认 120）、`maxTextChars`（单条文本上限，默认 8000）、`heartbeatMs`（SSE 心跳，默认 25000）、`publicUrl`（展示用对外地址）。

### 2. 设置里开关 / 改端口 / 刷新 token

DSH **设置 → 手机遥控**：启停服务、修改端口、显示或刷新 token、查看当前连接数与手机访问地址。控制通道只监听 `127.0.0.1:48766`（`controlPort` 可改），不影响手机端口。

### 3. 手机连接

两种客户端任选：

- **浏览器**：手机打开 `http://<电脑局域网IP>:48765/`，填 IP / 端口 / token。
- **安卓 App**：安装 APK 后打开，同样填 IP（或域名）、端口、token，可选 HTTPS。

从 `status.json` 的 `urls` 里可以直接抄局域网地址。

### 4. 安卓构建

用 Android Studio 打开 `android/` 目录，Sync 后 Run 即可；命令行：

```powershell
cd android
.\gradlew.bat assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

`android/local.properties` 已指向本机 SDK（`A:\AndroidSDK`），换机器时改这一行即可。版本固定为 AGP 8.13.2 / Gradle 8.14.4 / Kotlin 2.2.10 / Compose BOM 2026.02.01 / compileSdk 36 / minSdk 26。

## 能做什么

- 会话列表按**工作区**分组（与桌面侧栏一致）：文件夹标题、状态点、相对时间、工作区内新建会话
- 归档 / 取消归档，默认隐藏归档会话；未分组会话默认不显示（`?all=1` 可查）
- 聊天页按轮次展示：用户气泡 + 时间、助手正文（轻量 markdown）、工具调用行（可展开输出）、「第 N 轮 · 用时」分隔
- 聊天：历史消息、思考摘要、工具调用与工具结果、错误提示
- 流式输出：模型生成中的增量文本实时推到手机
- 控制：发消息（排队 / 插话）、停止当前 turn、改名、新建会话
- 附件：手机相册选图或 SAF 选任意文件，随消息一起发送（单文件默认 25MB）
- 断线自动重连（1s/2s/5s/10s 退避），重连后自动补齐列表与当前会话

## 协议

完整契约见 [`docs/PROTOCOL.md`](docs/PROTOCOL.md)。要点：

- 鉴权：`Authorization: Bearer <token>`；SSE 也可用 `?token=`
- `GET /api/ping` 无需鉴权，用于探活；`GET /api/workspaces`、`GET /api/sessions`（`?archived=1` / `?all=1`）、`/messages`、`POST /messages`、`/cancel`、`/rename`、`/archive`、`/unarchive`、`POST /api/sessions`
- `GET /api/events` 为 SSE：`hello` / `sessions` / `session` / `removed` / `message` / `delta` / `delta-end` / `status` / `title` / `error` / `ping`

## 安全

- 端口默认绑定 `0.0.0.0`，**只在可信局域网使用**；跨公网请套 HTTPS 反向代理或内网穿透，并把 `host` 改成 `127.0.0.1`。
- token 是唯一凭据，等价于本机全部会话的读写权限；`~/.dsh/dsh-remote/` 下的文件不要提交、不要外发。
- 服务端不下发模型凭据、不暴露文件系统，只暴露会话文本与上面列出的控制接口。

## 发布与 CI

`.github/workflows/android-release.yml` 在推送 `v*` 标签（或手动 workflow_dispatch）时构建 release APK，并把产物挂到 GitHub Release。

- 配了 `ANDROID_KEYSTORE_BASE64` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` 四个 Secrets 时用真签名；
- 没配置时回退到 debug 签名，产物可直接侧载安装（不可上架）。

## 验证情况

- 插件自测 19 项（`node --test`）：事件映射、HTTP/SSE、鉴权、分页、prompt/cancel/rename、列表防抖、卸载清理
- 真实 DSH 实例联调（独立 profile `remote-test`，真实模型）：ping/info、10+ 会话列表与标题、历史分页、新建会话、发消息、流式 `delta`、停止、改名、网页控制台，全部通过
- 安卓端已用 `gradlew assembleDebug` **实际编译通过**（37 个任务），并已 `adb install -r` 安装到已连接设备（PLU110）
- 真机验证：连接页 → 会话列表（真实 12 个会话、运行中/冷会话标记）→ 聊天页（历史渲染）全部正常

## 已知限制

- 附件可发送，但收到的图片/文件以 `[图片]`/`[文件]` 文本占位，未做内联预览。
- 审批卡片、ask_user 提问暂不支持（仍在桌面端处理）。
- 聊天页只加载最近 60 条，未做向前翻页（协议已支持 `before` 游标）。
- 服务端是明文 HTTP；安卓只切换 scheme，不信任自签证书。
- 新建会话不指定目录时，服务端复用最近一个会话的目录，再退回进程工作目录。

## 测试

```powershell
node --test tmpscripts/test-wire.mjs tmpscripts/test-server.mjs tmpscripts/test-backend.mjs
```

真实实例联调脚本：`tmpscripts/probe.mjs`、`probe2.mjs`、`sse-probe.mjs`（先启动一个带插件的测试 profile，再设置 `DSH_REMOTE_TOKEN`）。