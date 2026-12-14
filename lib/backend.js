/** DSH-backed data source for the phone bridge. */
import { randomUUID } from 'node:crypto'
import { messageFromEvent, messagesFromRecords } from './wire.js'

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
      messages: linkToolNames(messagesFromRecords(page?.records, config.maxTextChars), id),
      hasMore: page?.hasMore === true,
      cursor: Number(page?.cursor ?? 0) || 0,
    }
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
    disposers.push(ctx.on('session/event', (session, event) => {
      const sessionId = String(session?.id ?? '')
      if (!sessionId || !event) return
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
    archive,
    unarchive,
    getSession,
    readMessages,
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
      if (listTimer) clearTimeout(listTimer)
      listTimer = null
      for (const dispose of disposers.splice(0)) {
        try { dispose() } catch { /* already disposed */ }
      }
      subscribers.clear()
    },
  }
}