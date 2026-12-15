/** DSH-backed data source for the phone bridge. */
import fs from 'node:fs'
import path from 'node:path'
import { randomUUID } from 'node:crypto'
import zlib from 'node:zlib'
import { messageFromEvent, messagesFromRecords } from './wire.js'
import { dshHome } from './config.js'

const LIST_DEBOUNCE_MS = 200

function titleOf(result) {
  if (!result || result.status !== 'fulfilled') return ''
  const value = result.value
  if (!value || typeof value !== 'object') return ''
  const snapshot = value.title
  if (snapshot && typeof snapshot === 'object' && typeof snapshot.title === 'string') return snapshot.title
  if (typeof snapshot === 'string') return snapshot
  return ''
}

function toSession(item, title, workspaceId, archived) {
  return {
    id: String(item.sessionId ?? item.id ?? ''),
    title: title || '',
    workspaceId: workspaceId ?? null,
    archived: archived === true,
    cwd: typeof item.cwd === 'string' ? item.cwd : null,
    updatedAt: Number(item.updatedAt ?? 0) || 0,
    running: item.running === true,
    blank: item.blank === true,
    available: item.agentAvailable === true,
    origin: typeof item.origin === 'string' ? item.origin : null,
    parentId: item.parentSessionId ? String(item.parentSessionId) : null,
    preset: null,
  }
}

function abortSignal() {
  return new AbortController().signal
}

function locateSessionFile(id) {
  if (!id || id.length > 300 || path.basename(id) !== id || id === '.' || id === '..') return null
  const sessionsRoot = path.join(dshHome(), 'sessions')
  let entries = []
  try {
    entries = fs.readdirSync(sessionsRoot, { withFileTypes: true })
  } catch {
    return null
  }
  for (const entry of entries) {
    if (!entry.isDirectory()) continue
    const candidate = path.join(sessionsRoot, entry.name, id, 'session.v4.jsonl.zstd')
    try {
      if (fs.statSync(candidate).isFile()) return candidate
    } catch {
      // try the next workspace bucket
    }
  }
  return null
}

function readSessionLogEvents(file) {
  if (!file || typeof zlib.zstdDecompressSync !== 'function') return null
  try {
    const text = zlib.zstdDecompressSync(fs.readFileSync(file)).toString('utf8')
    const events = []
    for (const line of text.split('\n')) {
      const trimmed = line.trim()
      if (!trimmed) continue
      try {
        const value = JSON.parse(trimmed)
        if (!value || typeof value !== 'object') continue
        events.push(value)
      } catch {
        // ignore a partial trailing line
      }
    }
    return events
  } catch {
    return null
  }
}

/**
 * Build the bridge backend over the next-to-it Host services.
 * @param ctx - plugin Host context.
 * @param config - resolved plugin config.
 * @param logger - optional Cordis logger.
 * @returns backend facade used by the HTTP layer.
 */
export function createBackend(ctx, config, logger) {
  const subscribers = new Set()
  const disposers = []
  let listTimer = null
  let disposed = false
  let cached = null
  let cachedAt = 0
  const toolNames = new Map()
  const toolTitles = new Map()
  const agentsById = new Map()

  const TOOL_KINDS = {
    run_code: 'command',
    bash: 'command',
    pwsh: 'command',
    job_output: 'command',
    job_kill: 'command',
    web_search: 'web',
    web_fetch: 'web',
    read: 'read',
    write: 'edit',
    edit: 'edit',
    'str-replace-editor': 'edit',
    grep: 'search',
    glob: 'search',
    todo_write: 'todo',
    subagent: 'agent',
    subagent_fork: 'agent',
    send_message: 'agent',
    present: 'file',
  }

  const KIND_TITLES = {
    command: '运行命令',
    web: '网络搜索',
    read: '读取文件',
    edit: '编辑文件',
    search: '搜索文件',
    todo: '更新任务',
    agent: '派生智能体',
    file: '展示文件',
    tool: '工具调用',
  }

  const TOOL_TITLES = {
    run_code: '运行代码',
    bash: '执行命令',
    pwsh: '执行命令',
    read: '读取文件',
    write: '写入文件',
    edit: '编辑文件',
    'str-replace-editor': '编辑文件',
    grep: '搜索内容',
    glob: '查找文件',
    web_search: '搜索网页',
    web_fetch: '抓取网页',
    todo_write: '更新任务列表',
    subagent: '派生智能体',
    subagent_fork: '派生智能体',
    send_message: '发送消息',
    present: '展示文件',
    job_output: '读取后台任务',
    job_kill: '结束后台任务',
    ask_user_question: '询问用户',
    schedule_create: '创建定时任务',
    skill: '加载技能',
  }

  function toolSubtitle(name, argumentsText) {
    if (!argumentsText) return ''
    try {
      const args = JSON.parse(argumentsText)
      const pick = (key) => (typeof args?.[key] === 'string' ? args[key] : '')
      const value = pick('description')
        || pick('command')
        || pick('file_path')
        || pick('path')
        || pick('pattern')
        || pick('url')
        || pick('prompt')
        || pick('query')
      if (value) return String(value).split('\n')[0].slice(0, 80)
      if (Array.isArray(args?.queries) && args.queries.length > 0) return args.queries.join(' / ').slice(0, 80)
      if (name === 'run_code' && typeof args?.code === 'string') return args.code.split('\n')[0].slice(0, 80)
    } catch {
      // unparsable arguments: no subtitle
    }
    return ''
  }

  function presentTitle(name, argumentsText, sessionId) {
    if (!name) return ''
    try {
      const agent = agentsById.get(sessionId)
      const definition = agent?.ctx?.tools?.get?.(name)
      if (definition && typeof definition.presentCall === 'function') {
        const args = argumentsText ? JSON.parse(argumentsText) : {}
        const view = definition.presentCall(args)
        if (view && typeof view.title === 'string' && view.title) return view.title
      }
    } catch {
      // agent-scoped presentation is best effort; fall through to the local map
    }
    return TOOL_TITLES[name] ?? ''
  }

  function enrichToolTitles(messages, sessionId) {
    if (!sessionId) return messages
    let titles = toolTitles.get(sessionId)
    if (!titles) {
      titles = new Map()
      toolTitles.set(sessionId, titles)
    }
    for (const message of messages) {
      if (message.role === 'assistant' && Array.isArray(message.toolCalls)) {
        for (const call of message.toolCalls) {
          const kind = TOOL_KINDS[call.name] ?? 'tool'
          call.kind = kind
          if (!call.title) call.title = KIND_TITLES[kind] ?? presentTitle(call.name, call.arguments, sessionId)
          if (!call.subtitle) call.subtitle = toolSubtitle(call.name, call.arguments)
          if (call.id && call.title) titles.set(call.id, call.title)
        }
      }
    }
    for (const message of messages) {
      if (message.role === 'tool' && message.toolCallId && !message.toolTitle) {
        message.toolTitle = titles.get(message.toolCallId) ?? ''
      }
    }
    return messages
  }

  function linkToolNames(messages, sessionId) {
    if (!sessionId) return messages
    let names = toolNames.get(sessionId)
    if (!names) {
      names = new Map()
      toolNames.set(sessionId, names)
    }
    for (const message of messages) {
      if (message.role === 'assistant' && Array.isArray(message.toolCalls)) {
        for (const call of message.toolCalls) if (call.id) names.set(call.id, call.name)
      }
    }
    for (const message of messages) {
      if (message.role === 'tool' && message.toolCallId && !message.toolName) {
        const name = names.get(message.toolCallId)
        if (name) message.toolName = name
      }
    }
    return messages
  }

  const log = (level, message) => {
    try { logger?.[level]?.('[dsh-remote] ' + message) } catch {
      // logging must never break a request
    }
  }

  function emit(frame) {
    if (disposed) return
    for (const subscriber of subscribers) {
      try {
        subscriber(frame)
      } catch (error) {
        log('warn', 'subscriber failed: ' + (error && error.message ? error.message : String(error)))
      }
    }
  }

  function workspaceIndex() {
    const index = new Map()
    for (const workspace of listWorkspaces()) {
      for (const id of workspace.sessionIds) index.set(id, workspace.id)
    }
    return index
  }

  function archivedIds() {
    const registry = ctx.workspaceRegistry
    if (!registry) return new Set()
    try {
      return new Set((registry.archivedSessionIds ?? []).map(String))
    } catch {
      return new Set()
    }
  }

  function listWorkspaces() {
    const registry = ctx.workspaceRegistry
    if (!registry) return []
    let workspaces = []
    try {
      workspaces = registry.list() ?? []
    } catch {
      return []
    }
    return workspaces.map(workspace => ({
      id: String(workspace.id ?? ''),
      title: String(workspace.title ?? ''),
      path: String(workspace.path ?? ''),
      sessionIds: Array.isArray(workspace.sessionIds) ? workspace.sessionIds.map(String) : [],
    })).filter(workspace => workspace.id)
  }

  async function listSessions(includeArchived = false, includeUngrouped = false) {
    const controller = ctx.sessionController
    if (!controller) throw new Error('sessionController is not available in this profile')
    const value = await controller.list({}, abortSignal())
    const items = Array.isArray(value?.items) ? value.items : []
    const ids = items.map(item => String(item.sessionId ?? item.id ?? '')).filter(Boolean)
    let titles = []
    if (ids.length > 0 && ctx.sessionQuery) {
      try {
        titles = await ctx.sessionQuery.readTitleSnapshots(ids, abortSignal())
      } catch (error) {
        log('warn', 'title read failed: ' + (error && error.message ? error.message : String(error)))
      }
    }
    const workspaceOf = workspaceIndex()
    const archived = archivedIds()
    const sessions = items
      .map((item, index) => {
        const id = String(item.sessionId ?? item.id ?? '')
        return toSession(item, titleOf(titles[index]), workspaceOf.get(id) ?? null, archived.has(id))
      })
      .filter(session => session.id && (includeArchived || !session.archived) && (includeUngrouped || session.workspaceId !== null))
    sessions.sort((a, b) => b.updatedAt - a.updatedAt)
    cached = sessions
    cachedAt = Date.now()
    return sessions
  }

  function patchCached(id, patch) {
    if (!cached) return
    const hit = cached.find(session => session.id === id)
    if (!hit) return
    Object.assign(hit, patch)
    cachedAt = Date.now()
  }

  function scheduleList() {
    if (disposed || listTimer) return
    listTimer = setTimeout(async () => {
      listTimer = null
      try {
        emit({ type: 'sessions', sessions: await listSessions() })
      } catch (error) {
        log('warn', 'session refresh failed: ' + (error && error.message ? error.message : String(error)))
      }
    }, LIST_DEBOUNCE_MS)
    if (typeof listTimer.unref === 'function') listTimer.unref()
  }

  async function getSession(id) {
    if (cached && Date.now() - cachedAt < 1500) {
      const hit = cached.find(session => session.id === id)
      if (hit) return hit
    }
    const sessions = await listSessions()
    return sessions.find(session => session.id === id) ?? null
  }

  async function readMessages(id, options) {
    const limit = Math.max(1, Math.min(500, Number(options?.limit) || config.maxHistory))
    const before = Number(options?.before)
    const request = {
      address: { kind: 'session', sessionId: id },
      maxMessages: limit,
    }
    if (Number.isFinite(before) && before > 0) request.beforeSeq = before
    const page = await ctx.sessionController.events(request, abortSignal())
    return {
      messages: enrichToolTitles(linkToolNames(messagesFromRecords(page?.records, config.maxTextChars), id), id),
      hasMore: page?.hasMore === true,
      cursor: Number(page?.cursor ?? 0) || 0,
    }
  }

  async function sessionFile(id) {
    const file = locateSessionFile(id)
    if (!file) {
      throw Object.assign(new Error('找不到该会话的会话文件'), { status: 404, code: 'session/file-not-found' })
    }
    const info = fs.statSync(file)
    return { path: file, size: info.size, name: 'session.v4.jsonl.zstd' }
  }

  async function sessionEvents(id, after, limit) {
    const from = Number.isFinite(Number(after)) && Number(after) > 0 ? Number(after) : 0
    const max = Math.max(1, Math.min(5000, Number(limit) || 2000))
    const file = locateSessionFile(id)
    let events = readSessionLogEvents(file)
    if (events === null) {
      const snapshot = await ctx.sessionQuery.readSession(id)
      const raw = Array.isArray(snapshot?.events) ? snapshot.events : []
      events = raw.filter(event => event && typeof event === 'object')
    }
    const filtered = events
      .filter(event => Number.isFinite(Number(event.seq)) && Number(event.seq) > from)
      .sort((a, b) => Number(a.seq) - Number(b.seq))
    const page = filtered.slice(0, max)
    const cursor = page.length > 0 ? Number(page[page.length - 1].seq) : from
    return { events: page, cursor, hasMore: filtered.length > page.length }
  }

  async function stageFile(id, file) {
    if (!ctx.fileUploads) throw Object.assign(new Error('当前 profile 不支持文件附件'), { code: 'bad-request' })
    const bytes = Buffer.from(String(file.data ?? ''), 'base64')
    if (bytes.length === 0) throw Object.assign(new Error('附件内容为空：' + String(file.name ?? '')), { code: 'bad-request' })
    if (bytes.length > config.maxUploadBytes) {
      throw Object.assign(new Error('附件超过上限（' + bytes.length + ' 字节）'), { code: 'payload-too-large' })
    }
    const name = typeof file.name === 'string' && file.name.trim() ? file.name.trim() : undefined
    const staged = await ctx.fileUploads.uploadStream({
      sessionId: id,
      ...(name === undefined ? {} : { name }),
      data: (async function* chunks() {
        yield bytes
      })(),
    })
    return {
      receiptId: String(staged.receiptId),
      name: name ?? '',
      size: bytes.length,
    }
  }

  const deliverableCache = new Map()

  function mediaTypeOf(file) {
    const ext = path.extname(file).toLowerCase()
    return ({
      '.pdf': 'application/pdf',
      '.png': 'image/png',
      '.jpg': 'image/jpeg',
      '.jpeg': 'image/jpeg',
      '.webp': 'image/webp',
      '.gif': 'image/gif',
      '.docx': 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
      '.doc': 'application/msword',
      '.xlsx': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
      '.pptx': 'application/vnd.openxmlformats-officedocument.presentationml.presentation',
      '.txt': 'text/plain; charset=utf-8',
      '.md': 'text/markdown; charset=utf-8',
      '.json': 'application/json',
      '.zip': 'application/zip',
      '.csv': 'text/csv; charset=utf-8',
    })[ext] ?? 'application/octet-stream'
  }

  async function deliverables(id) {
    const cached = deliverableCache.get(id)
    if (cached && Date.now() - cached.at < 5000) return cached.value
    const snapshot = await ctx.sessionQuery.readSession(id)
    const events = Array.isArray(snapshot?.events) ? snapshot.events : []
    const seen = new Set()
    const files = []
    for (let index = events.length - 1; index >= 0; index -= 1) {
      const event = events[index]
      if (!event || event.type !== 'deliverables/presented') continue
      const list = Array.isArray(event.data?.files) ? event.data.files : []
      for (const file of list) {
        const full = String(file?.path ?? '')
        if (!full || seen.has(full)) continue
        seen.add(full)
        let size = 0
        let exists = false
        try {
          const info = fs.statSync(full)
          size = info.size
          exists = info.isFile()
        } catch {
          exists = false
        }
        files.push({
          path: full,
          name: path.basename(full),
          description: typeof file?.description === 'string' ? file.description : '',
          turn: Number(event.data?.turn ?? 0) || 0,
          size,
          exists,
          mediaType: mediaTypeOf(full),
        })
      }
    }
    const value = { files }
    deliverableCache.set(id, { at: Date.now(), value })
    return value
  }

  async function deliverableFile(id, filePath) {
    const listed = await deliverables(id)
    const hit = listed.files.find(file => file.path === filePath)
    if (!hit) throw Object.assign(new Error('该文件不是本次会话的交付文件'), { code: 'not-allowed', status: 403 })
    if (!hit.exists) throw Object.assign(new Error('文件不存在或已被移动'), { code: 'not-found', status: 404 })
    const info = fs.statSync(hit.path)
    if (!info.isFile()) throw Object.assign(new Error('不是普通文件'), { code: 'bad-request' })
    return { path: hit.path, name: hit.name, size: info.size, mediaType: hit.mediaType }
  }

  async function image(id, ref) {
    if (!ref || !ref.id) throw Object.assign(new Error('图片引用不合法'), { code: 'bad-request' })
    const attachment = {
      attachmentId: String(ref.id),
      mediaType: String(ref.mediaType || 'image/png'),
      bytes: Number(ref.bytes ?? 0) || 0,
      width: Number(ref.width ?? 0) || 0,
      height: Number(ref.height ?? 0) || 0,
      ...(typeof ref.name === 'string' && ref.name ? { name: ref.name } : {}),
    }
    const value = await ctx.sessionController.attachment({ sessionId: id, attachment }, abortSignal())
    return { mediaType: String(value?.attachment?.mediaType ?? attachment.mediaType), data: String(value?.data ?? '') }
  }

  async function prompt(id, text, mode, attachments) {
    const body = String(text ?? '')
    const images = Array.isArray(attachments?.images) ? attachments.images : []
    const files = Array.isArray(attachments?.files) ? attachments.files : []
    if (!body.trim() && images.length === 0 && files.length === 0) {
      throw Object.assign(new Error('消息内容不能为空'), { code: 'bad-request' })
    }
    const content = []
    if (body.trim()) content.push({ type: 'text', text: body })
    for (const image of images) {
      const data = String(image.data ?? '')
      if (!data) continue
      content.push({
        type: 'image',
        mediaType: String(image.mediaType || 'image/png'),
        data,
        ...(typeof image.name === 'string' && image.name.trim() ? { name: image.name.trim() } : {}),
      })
    }
    for (const file of files) {
      const staged = await stageFile(id, file)
      content.push({ type: 'file', receiptId: staged.receiptId })
    }
    await ctx.sessionController.prompt({
      sessionId: id,
      requestId: 'remote-' + randomUUID(),
      mode: mode === 'steer' ? 'steer' : 'queue',
      content,
    }, abortSignal())
    return { accepted: true }
  }

  async function cancel(id) {
    await ctx.sessionController.cancel({ sessionId: id })
    return { accepted: true }
  }

  async function rename(id, title) {
    const value = await ctx.sessionController.rename({ sessionId: id, title: String(title ?? '') })
    const next = typeof value?.title === 'string' ? value.title : String(title ?? '')
    patchCached(id, { title: next })
    return { title: next }
  }

  async function archive(id, stopActivity) {
    const registry = ctx.workspaceRegistry
    if (!registry) throw new Error('当前 profile 不支持归档')
    await registry.archiveSession(id, { stopActivity: stopActivity === true })
    cachedAt = 0
    scheduleList()
    return { archived: true }
  }

  async function unarchive(id) {
    const registry = ctx.workspaceRegistry
    if (!registry) throw new Error('当前 profile 不支持归档')
    await registry.unarchiveSession(id)
    cachedAt = 0
    scheduleList()
    return { archived: false }
  }

  async function createSession(options) {
    const request = {}
    if (options && typeof options.workspaceId === 'string' && options.workspaceId.trim()) request.workspaceId = options.workspaceId.trim()
    if (options && typeof options.cwd === 'string' && options.cwd.trim()) request.cwd = options.cwd.trim()
    if (options && typeof options.agentPreset === 'string' && options.agentPreset.trim()) request.agentPreset = options.agentPreset.trim()
    if (!request.cwd && !request.workspaceId) {
      // A bare create belongs to the first workspace, matching the desktop sidebar's default.
      const first = listWorkspaces()[0]
      if (first) request.workspaceId = first.id
      else request.cwd = process.cwd()
    }
    const value = await ctx.sessionController.create(request)
    const id = String(value?.sessionId ?? '')
    const session = await getSession(id).catch(() => null)
    return session ?? {
      id,
      title: '',
      workspaceId: request.workspaceId ?? null,
      archived: false,
      cwd: request.cwd ?? null,
      updatedAt: Date.now(),
      running: false,
      blank: true,
      available: true,
      origin: null,
      parentId: null,
      preset: value?.agentPreset ?? null,
    }
  }

  function attach() {
    disposers.push(ctx.on('agent/created', ({ agent }) => { agentsById.set(String(agent.id), agent) }))
    disposers.push(ctx.on('agent/disposed', ({ agent }) => { agentsById.delete(String(agent.id)) }))
    disposers.push(ctx.on('session/event', (session, event) => {
      const sessionId = String(session?.id ?? '')
      if (!sessionId || !event) return
      // 原始事件帧：手机端按序增量追加到 tmp/sessions 的会话文件（与 DSH 日志同构）。
      emit({ type: 'session-event', sessionId, event })
      if (event.type === 'session/title') {
        const title = String(event.data?.title ?? '')
        patchCached(sessionId, { title })
        emit({ type: 'title', sessionId, title })
        scheduleList()
        return
      }
      const message = messageFromEvent(event, config.maxTextChars)
      if (message) {
        linkToolNames([message], sessionId)
        enrichToolTitles([message], sessionId)
        emit({ type: 'message', sessionId, message })
      }
      if (event.type === 'user/message' || event.type === 'assistant/message') scheduleList()
    }))
    disposers.push(ctx.on('api-session/status', (sessionId, running) => {
      patchCached(String(sessionId), { running: running === true })
      emit({ type: 'status', sessionId: String(sessionId), running: running === true })
      scheduleList()
    }))
    disposers.push(ctx.on('api-session/added', () => scheduleList()))
    disposers.push(ctx.on('api-session/activity', () => scheduleList()))
    disposers.push(ctx.on('api-session/removed', (sessionId) => {
      emit({ type: 'removed', id: String(sessionId) })
      scheduleList()
    }))
    disposers.push(ctx.on('api-session/error', (sessionId, message) => {
      emit({ type: 'error', sessionId: String(sessionId), message: String(message ?? '') })
    }))
    disposers.push(ctx.on('agent/assistant-stream', (payload) => {
      const frame = payload?.frame
      const agent = payload?.agent
      if (!frame || !agent) return
      const sessionId = String(agent.id ?? '')
      if (!sessionId) return
      if (frame.type === 'end') {
        emit({ type: 'delta-end', sessionId, attemptId: String(frame.attemptId ?? '') })
        return
      }
      if (frame.type !== 'chunk') return
      const chunk = frame.chunk
      if (!chunk || chunk.type !== 'text-delta' || typeof chunk.text !== 'string') return
      emit({
        type: 'delta',
        sessionId,
        attemptId: String(frame.attemptId ?? ''),
        index: Number(frame.index ?? 0) || 0,
        text: chunk.text,
      })
    }))
  }

  attach()

  return {
    listSessions,
    listWorkspaces,
    deliverables,
    deliverableFile,
    image,
    archive,
    unarchive,
    getSession,
    readMessages,
    sessionFile,
    sessionEvents,
    prompt,
    cancel,
    rename,
    createSession,
    subscribe(fn) {
      subscribers.add(fn)
      return () => subscribers.delete(fn)
    },
    dispose() {
      disposed = true
      deliverableCache.clear()
      if (listTimer) clearTimeout(listTimer)
      listTimer = null
      for (const dispose of disposers.splice(0)) {
        try { dispose() } catch { /* already disposed */ }
      }
      subscribers.clear()
      agentsById.clear()
    },
  }
}
