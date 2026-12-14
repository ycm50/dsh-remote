# dsh-remote 协议 v1

插件在 DSH 进程内启动独立 HTTP 服务，手机端（Android App 或内置 Web 控制台）通过 REST + SSE 查看并控制所有会话。

## 连接

- Base URL：`http(s)://<host>:<port>`，端口默认 `48765`。
- 鉴权：请求头 `Authorization: Bearer <token>`；SSE 也接受 `?token=<token>`（EventSource 无法自定义头）。
- 除 `/api/ping` 与 `/`（控制台静态页）外，所有接口都要求鉴权。
- 请求 / 响应均为 UTF-8 JSON；错误响应：`{"error":{"code":"unauthorized","message":"..."}}`，HTTP 4xx/5xx。

## 数据结构

### Session

```json
{
  "id": "sess_abc",
  "title": "会话标题（可能为空字符串）",
  "cwd": "A:\\Downloads\\dsh-remote",
  "updatedAt": 1766000000000,
  "running": true,
  "blank": false,
  "available": true,
  "origin": "user",
  "parentId": null,
  "preset": "default",
  "workspaceId": "w-uuid",
  "archived": false
}
```

- `running`：当前是否有活跃 turn（用于列表状态点与“停止”按钮）。
- `available`：是否存在可读 Agent（冷会话为 false，仍可发消息，服务端会自动恢复）。
- `updatedAt`：毫秒时间戳，列表按它倒序。
- `workspaceId`：所属工作区（来自 DSH 工作区注册表），可空。
- `archived`：是否已归档；默认列表不含归档会话。

### Message

```json
{
  "id": "msg_1",
  "seq": 42,
  "role": "assistant",
  "text": "正文纯文本",
  "reasoning": "思考文本（可缺省）",
  "time": 1766000000000,
  "synthetic": false,
  "toolCalls": [{ "id": "call_1", "name": "bash", "arguments": "{\\"command\\":\\"ls\\"}" }],
  "toolCallId": null,
  "toolName": null,
  "isError": false,
  "interrupted": false,
  "turn": 3,
  "toolName": "bash",
  "toolTitle": "运行命令",
  "images": [{ "id": "sha256:…", "mediaType": "image/png", "bytes": 61382, "width": 910, "height": 1287, "name": "" }]
}
```

- `role`：`user` / `assistant` / `tool` / `notice`。
- `synthetic=true`：系统注入的 user 消息（非人类输入），客户端可折叠显示。
- `notice`：turn 失败 / 中止等提示，`text` 为给人看的说明。
- `seq`：会话内单调递增的事件序号，用于历史分页游标。
- `turn`：所属轮次编号，0 表示未知；客户端用它插入「第 N 轮」分隔。
- `toolName`：工具结果消息回填的调用名（按 toolCallId 与助手消息配对）。
- `toolTitle`：工具结果消息回填的类别标题（如「运行命令」）。
- `images`：消息里的图片附件引用（用户消息常见），客户端用下面的 `/image` 接口取字节。
- `toolCalls[]` 每项：`{id, name, title, kind, subtitle, arguments}`；`kind` 取 `command/web/read/edit/search/todo/agent/file/tool`，`subtitle` 是这次调用干了什么。

## REST 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/ping` | 无需鉴权，返回 `{"name","protocol":1,"version","authRequired","time"}` |
| GET | `/api/info` | 服务端信息：`{"name","protocol","version","host","port","time"}` |
| GET | `/api/connect` | 连接二维码信息：`{lanIp, lanIps, port, baseUrl, webUrl, token, qrSvg}`（需鉴权） |
| GET | `/api/workspaces` | `{"workspaces":[{"id","title","path","sessionIds":[]}]}`，按注册表顺序 |
| GET | `/api/sessions` | `{"sessions":[Session]}`，按 `updatedAt` 倒序；默认不含归档，`?archived=1` 返回全部 |
| POST | `/api/sessions` | 新建会话，body `{"workspaceId"?,"cwd"?,"agentPreset"?}`，返回 `{"session":Session}` |
| GET | `/api/sessions/{id}` | `{"session":Session}` |
| GET | `/api/sessions/{id}/messages?limit=100&before=<seq>` | 历史分页，`{"messages":[Message],"hasMore":bool,"cursor":number}` |
| POST | `/api/sessions/{id}/messages` | 发消息，body `{"text":"...","mode":"queue","images":[...],"files":[...]}`（`mode` 可省略，`steer` 表示插话），返回 `{"accepted":true}` |
| POST | `/api/sessions/{id}/cancel` | 停止当前 turn，返回 `{"accepted":true}` |
| POST | `/api/sessions/{id}/rename` | body `{"title":"新标题"}`，返回 `{"title":"..."}` |
| GET | `/api/sessions/{id}/deliverables` | `{"files":[{"path","name","description","turn","size","exists","mediaType"}]}`，按 path 去重、最新轮次优先 |
| GET | `/api/sessions/{id}/file?path=` | 下载该会话的交付文件字节；非本会话交付文件返回 403 |
| POST | `/api/sessions/{id}/image` | body 为 Message.images 里的一项，返回 `{"mediaType","data"(base64)}` |
| POST | `/api/sessions/{id}/archive` | body `{"stopActivity":true}`，归档会话；运行中的会话需 `stopActivity` |
| POST | `/api/sessions/{id}/unarchive` | 取消归档 |
| GET | `/api/events` | SSE 实时流，见下 |

`/api/events` 查询参数：

- `sessions=id1,id2`：只推送这些会话的 `message`/`delta` 帧（`sessions`/`status`/`title` 等列表帧不受限）；
- `all=1`：推送所有会话的消息帧（默认行为）。

## 附件（图片 / 任意文件）

`POST /api/sessions/{id}/messages` 的 body 支持附件，`text` 可为空但 `images`/`files` 至少要有一个：

```json
{
  "text": "看下这两份",
  "images": [{ "name": "a.png", "mediaType": "image/png", "data": "<base64>" }],
  "files":  [{ "name": "report.pdf", "data": "<base64>" }]
}
```

- `images`：作为 prompt 的 image part 直接进入消息（`mediaType` 必须在部署允许的图片类型内）。
- `files`：服务端落盘并生成 receipt，再以 file part 进入消息；任意文件类型。
- 单文件上限由插件 `maxUploadBytes` 控制（默认 25MB），超过返回 `413 payload-too-large`。
- 消息回流时附件以文本占位呈现：图片为 `[图片]`，文件为 `[文件]`。

## 二维码与自适应局域网 IP

- 局域网 IP 的选法与 `ys-sf` 脚本一致：Windows 上取「默认路由所在、状态 Up、metric 最小」的 IPv4（PowerShell 探测），失败或非 Windows 时退回网卡枚举 + 默认出站地址，每 20 秒缓存、每分钟刷新一次。
- 二维码内容是一条可直接打开的地址：`http(s)://<局域网IP或公网域名>:<端口>/?token=<token>`（配置了 `publicUrl` 时优先用它）。
- 手机 App 扫码后解析出 host / port / token / https；也支持 `dshremote://connect?host=&port=&token=&https=0|1`。
- 电脑端入口：DSH 设置 → 手机遥控（二维码卡片，可刷新 IP）；插件自带的网页控制台 `/` 也会显示二维码，带 `?token=` 打开时自动连接。

## 交付文件

模型通过 `present` 工具声明的最终文件会记在会话日志里。服务端从完整日志提取，按路径去重后返回：

```json
{ "files": [{ "path": "A:\\out\\report.pdf", "name": "report.pdf", "description": "最终报告", "turn": 5, "size": 266210, "exists": true, "mediaType": "application/pdf" }] }
```

下载走 `GET /api/sessions/{id}/file?path=<urlencoded>`，服务端会校验该路径确实出现在本会话的交付文件列表中（防任意文件读取），并以文件原始字节响应。

## SSE 帧

每帧格式：`event: <type>\ndata: <json>\n\n`。连接建立后先发 `hello` + 一次 `sessions` 全量快照，此后增量推送。

| 事件 | data | 说明 |
|---|---|---|
| `hello` | `{"protocol":1,"time":ms}` | 连接就绪 |
| `sessions` | `{"sessions":[Session]}` | 全量快照（连接时与列表变化后） |
| `session` | `{"session":Session}` | 单条会话 upsert |
| `removed` | `{"id":"sess"}` | 会话被移除 |
| `message` | `{"sessionId":"sess","message":Message}` | 新增一条持久消息 |
| `delta` | `{"sessionId":"sess","attemptId":"a1","index":3,"text":"增量"}` | 正在生成的文本增量 |
| `delta-end` | `{"sessionId":"sess","attemptId":"a1"}` | 本次生成结束（随后会到达持久 `message`） |
| `status` | `{"sessionId":"sess","running":true}` | 运行状态变化 |
| `title` | `{"sessionId":"sess","title":"..."}` | 标题变化 |
| `error` | `{"sessionId":"sess","message":"..."}` | 非致命错误提示 |
| `ping` | `{}` | 心跳（默认 25s） |

## 客户端实现要求

1. 连接页填写 host、port、token（可选 https 开关），能 `GET /api/ping` 探活并区分“网络不通”与“token 错误”。
2. 会话列表订阅 `/api/events`，用 `sessions` 覆盖、`session` upsert、`removed` 删除，`status`/`title` 就地更新。
3. 进入会话：先拉一页历史（`limit=60`），再接收 `message` 追加；收到 `delta` 时渲染“正在输入”气泡，收到该会话的持久 `assistant` 消息后清空该气泡。
4. 发送：`POST /messages`；发送后输入框清空，消息回流后刷新。
5. 停止：`POST /cancel`；仅 `running=true` 时可用。
6. 断线重连：指数退避（1s、2s、5s、10s，上限 10s），重连后重新拉一次列表与当前会话历史。