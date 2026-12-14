# 手机遥控（dsh-remote）

在 DSH 进程内启动一个独立的局域网 HTTP + SSE 端口，把**所有会话**（含 subagent 会话）暴露给手机：浏览会话列表、翻历史、发消息、停止运行、改名、新建会话，并在生成时推送流式增量。

## 使用

1. 在 **插件** 页启用本插件。启动后会写入：
   `~/.dsh/dsh-remote/token`（token，首次生成后重启不变）与
   `~/.dsh/dsh-remote/status.json`（端口、局域网 URL 列表、token、启动时间）。
2. 手机与电脑同一局域网时，用手机浏览器打开 status.json 里 `urls` 的控制台地址，或打开 Android 客户端 `com.dsh.remote`。
3. 填写 IP / 端口 / token 即可连接。

## 设置页

DSH 的「设置」左侧会多出一栏「手机遥控」：启停服务、改端口、显示/刷新 token、看当前连接数与手机访问地址。它通过只监听 `127.0.0.1` 的控制端口（默认 `48766`，配置项 `controlPort`）操作插件，不需要重启 DSH。刷新 token 会让旧 token 立即失效。

## 配置

在 `cordis.patch.yml` 的 `dsh-remote` 行修改，改完重新加载插件生效：

| 字段 | 默认 | 说明 |
|---|---|---|
| `port` | `48765` | 监听端口 |
| `host` | `0.0.0.0` | 绑定地址；`127.0.0.1` 只允许本机 |
| `token` | 空 | 留空时自动生成并持久化；填写则用固定值 |
| `maxHistory` | `120` | 单次历史消息上限 |
| `maxTextChars` | `8000` | 单条消息文本上限（超出截断） |
| `heartbeatMs` | `25000` | SSE 心跳间隔 |
| `maxUploadBytes` | 26214400 | 单个附件字节上限（默认 25MB） |
| `enabled` | true | 插件加载时是否立即启动手机端口 |
| `controlPort` | 48766 | 设置页使用的本地控制端口（仅 127.0.0.1） |
| `publicUrl` | 空 | 仅用于展示的对外地址（反代/内网穿透时） |

新建会话（`POST /api/sessions`）不传 `cwd` 时，复用最近一个会话的目录，再退回 DSH 进程工作目录。

## 安全

- 除 `/api/ping` 与 `/` 控制台静态页外，所有接口都要 `Authorization: Bearer <token>`；SSE 可用 `?token=`。
- 默认绑定 `0.0.0.0`，仅在可信局域网使用；跨公网请放在 HTTPS 反向代理或内网穿透之后。
- token 是唯一凭据，泄露等于把本机 DSH 的全部会话读写权限交出去，请勿提交到仓库。

## 工作区与归档

- `GET /api/workspaces` 返回 DSH 工作区注册表（id / title / path / 成员会话）
- `GET /api/sessions` 默认只含工作区成员、排除归档；`?archived=1` 含归档，`?all=1` 含未分组
- `POST /api/sessions/{id}/archive`（运行中需 `stopActivity:true`）与 `/unarchive`
- `POST /api/sessions` 传 `workspaceId` 即可在该工作区新建会话，不传时使用第一个工作区

## 已知限制

- 支持发送图片与任意文件（`POST /messages` 的 `images`/`files`，单文件默认上限 25MB）；收到的附件在消息里以 `[图片]` / `[文件]` 文本占位，暂不做内联预览。
- 审批（approval）卡片、用户提问（ask_user）仍不支持，需在桌面端处理。
- SSE 不是双向通道，控制操作全部走 REST。
- 会话列表刷新为 200ms 防抖的整表推送，会话极多时可接受，但不如桌面端增量精细。
- 列表默认只返回**已归入工作区**的会话（与桌面侧栏一致），未分组会话需显式 `?all=1`；归档会话默认隐藏。

## 协议

完整接口与 SSE 帧定义见仓库的 `docs/PROTOCOL.md`；Android 客户端按同一契约实现。