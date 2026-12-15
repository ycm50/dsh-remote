/** HTTP + SSE transport for the phone bridge. */
import fs from 'node:fs'
import http from 'node:http'
import { createHash, timingSafeEqual } from 'node:crypto'
import { PLUGIN_VERSION, PROTOCOL_VERSION } from './config.js'
import { renderConsole } from './console.js'

const BODY_OVERHEAD_BYTES = 1024 * 1024
const JSON_LIMIT = 1024 * 1024
const MESSAGE_FRAMES = new Set(['message', 'delta', 'delta-end', 'session-event'])

function digest(value) {
  return createHash('sha256').update(String(value ?? ''), 'utf8').digest()
}

function sameToken(provided, expected) {
  return timingSafeEqual(digest(provided), digest(expected))
}

function httpError(status, code, message) {
  return Object.assign(new Error(message), { status, code })
}

function statusOf(error) {
  if (error && Number.isInteger(error.status)) return error.status
  const code = String(error?.code ?? '')
  if (code === 'bad-request' || code === 'bad-json' || code === 'payload-too-large') return 400
  if (code.startsWith('session/') || code === 'agent-preset/conflict') return 409
  if (error?.name === 'RemoteError') return 400
  return 500
}

function codeOf(error) {
  if (error && typeof error.code === 'string' && error.code) return error.code
  return 'internal'
}

/**
 * Create the bridge server (not yet listening).
 * @param options.backend - backend facade.
 * @param options.config - resolved config.
 * @param options.token - access token.
 * @param options.logger - optional logger.
 * @returns server facade.
 */
export function createRemoteServer(options) {
  const { backend, config, token, logger } = options
  const connectInfo = typeof options.connectInfo === 'function' ? options.connectInfo : null
  const clients = new Set()
  let server = null
  let heartbeat = null
  let unsubscribe = null
  const stats = { requests: 0, last: null }

  const log = (level, message) => {
    try { logger?.[level]?.('[dsh-remote] ' + message) } catch {
      // logging is best effort
    }
  }

  function cors(res) {
    res.setHeader('Access-Control-Allow-Origin', '*')
    res.setHeader('Access-Control-Allow-Methods', 'GET,POST,OPTIONS')
    res.setHeader('Access-Control-Allow-Headers', 'Authorization,Content-Type')
    res.setHeader('Access-Control-Max-Age', '600')
  }

  function sendJson(res, status, value) {
    if (res.writableEnded || res.destroyed) return
    const body = JSON.stringify(value)
    cors(res)
    res.writeHead(status, {
      'Content-Type': 'application/json; charset=utf-8',
      'Content-Length': Buffer.byteLength(body),
      'Cache-Control': 'no-store',
    })
    res.end(body)
  }

  function sendError(res, status, code, message) {
    sendJson(res, status, { error: { code, message } })
  }

  function providedToken(req, url) {
    const header = req.headers.authorization
    if (typeof header === 'string' && header.toLowerCase().startsWith('bearer ')) return header.slice(7).trim()
    return (url.searchParams.get('token') ?? '').trim()
  }

  function maxBodyBytes() {
    return (Number(config.maxUploadBytes) || 25 * 1024 * 1024) + BODY_OVERHEAD_BYTES
  }

  async function readJson(req) {
    return new Promise((resolve, reject) => {
      let size = 0
      const chunks = []
      req.on('data', (chunk) => {
        size += chunk.length
        if (size > maxBodyBytes()) {
          reject(httpError(413, 'payload-too-large', '请求体过大'))
          req.destroy()
          return
        }
        chunks.push(chunk)
      })
      req.on('end', () => {
        const raw = Buffer.concat(chunks).toString('utf8')
        if (!raw.trim()) {
          resolve({})
          return
        }
        try {
          const value = JSON.parse(raw)
          resolve(value && typeof value === 'object' && !Array.isArray(value) ? value : {})
        } catch {
          reject(httpError(400, 'bad-json', '请求体不是合法 JSON'))
        }
      })
      req.on('error', reject)
    })
  }

  function writeEvent(client, event, data) {
    if (client.res.destroyed || client.res.writableEnded) {
      clients.delete(client)
      return
    }
    try {
      client.res.write('event: ' + event + '\ndata: ' + JSON.stringify(data) + '\n\n')
    } catch (error) {
      clients.delete(client)
      try { client.res.destroy() } catch { /* already gone */ }
    }
  }

  function parseFilter(url) {
    const raw = url.searchParams.get('sessions')
    if (!raw) return null
    const ids = raw.split(',').map(item => item.trim()).filter(Boolean)
    return new Set(ids)
  }

  function broadcast(frame) {
    for (const client of [...clients]) {
      if (client.filter && MESSAGE_FRAMES.has(frame.type) && !client.filter.has(frame.sessionId)) continue
      writeEvent(client, frame.type, frame)
    }
  }

  async function openStream(req, res, url) {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-transform',
      Connection: 'keep-alive',
      'X-Accel-Buffering': 'no',
      'Access-Control-Allow-Origin': '*',
    })
    res.write(': connected\n\n')
    const client = { res, filter: parseFilter(url) }
    clients.add(client)
    writeEvent(client, 'hello', { protocol: PROTOCOL_VERSION, time: Date.now() })
    try {
      writeEvent(client, 'sessions', { sessions: await backend.listSessions() })
    } catch (error) {
      writeEvent(client, 'error', { message: '会话列表读取失败：' + String(error?.message ?? error) })
    }
    req.on('close', () => { clients.delete(client) })
    res.on('close', () => { clients.delete(client) })
  }

  async function route(req, res) {
    const url = new URL(req.url ?? '/', 'http://dsh-remote.local')
    const pathname = url.pathname.replace(/\/+$/, '') || '/'
    cors(res)
    if (req.method === 'OPTIONS') {
      res.writeHead(204)
      res.end()
      return
    }
    if (req.method === 'GET' && (pathname === '/' || pathname === '/console')) {
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-store',
      })
      let info = null
      try { info = connectInfo ? connectInfo() : null } catch { info = null }
      res.end(renderConsole(info))
      return
    }
    if (pathname === '/api/ping') {
      sendJson(res, 200, {
        name: 'dsh-remote',
        protocol: PROTOCOL_VERSION,
        version: PLUGIN_VERSION,
        authRequired: true,
        time: Date.now(),
      })
      return
    }
    if (!pathname.startsWith('/api/')) {
      sendError(res, 404, 'not-found', '未知路径')
      return
    }
    if (!sameToken(providedToken(req, url), token)) {
      sendError(res, 401, 'unauthorized', 'token 无效，请重新填写')
      return
    }
    if (req.method === 'GET' && pathname === '/api/info') {
      sendJson(res, 200, {
        name: 'dsh-remote',
        protocol: PROTOCOL_VERSION,
        version: PLUGIN_VERSION,
        host: config.host,
        port: config.port,
        time: Date.now(),
      })
      return
    }
    if (req.method === 'GET' && pathname === '/api/connect') {
      let info = null
      try { info = connectInfo ? connectInfo() : null } catch { info = null }
      sendJson(res, 200, info ?? {})
      return
    }
    if (pathname === '/api/events' && req.method === 'GET') {
      await openStream(req, res, url)
      return
    }
    if (pathname === '/api/workspaces' && req.method === 'GET') {
      sendJson(res, 200, { workspaces: backend.listWorkspaces() })
      return
    }
    if (pathname === '/api/sessions') {
      if (req.method === 'GET') {
        sendJson(res, 200, { sessions: await backend.listSessions(url.searchParams.get('archived') === '1', url.searchParams.get('all') === '1') })
        return
      }
      if (req.method === 'POST') {
        const body = await readJson(req)
        sendJson(res, 200, { session: await backend.createSession(body) })
        return
      }
      sendError(res, 405, 'method-not-allowed', '方法不允许')
      return
    }
    const parts = pathname.split('/').filter(Boolean)
    if (parts[0] === 'api' && parts[1] === 'sessions' && parts[2]) {
      const id = decodeURIComponent(parts[2])
      if (!id || id.length > 300) {
        sendError(res, 400, 'bad-request', '会话 id 不合法')
        return
      }
      if (parts.length === 3 && req.method === 'GET') {
        const session = await backend.getSession(id)
        if (!session) {
          sendError(res, 404, 'session/not-found', '找不到该会话')
          return
        }
        sendJson(res, 200, { session })
        return
      }
      if (parts.length === 4 && parts[3] === 'session-file' && req.method === 'GET') {
        const target = await backend.sessionFile(id)
        const bytes = fs.readFileSync(target.path)
        cors(res)
        res.writeHead(200, {
          'Content-Type': 'application/zstd',
          'Content-Length': bytes.length,
          'Content-Disposition': 'inline; filename*=UTF-8\'\'' + encodeURIComponent(target.name),
          'Cache-Control': 'no-store',
        })
        res.end(bytes)
        return
      }
      if (parts.length === 4 && parts[3] === 'session-events' && req.method === 'GET') {
        const after = Number(url.searchParams.get('after') ?? 0) || 0
        const limit = Number(url.searchParams.get('limit') ?? 0) || 2000
        sendJson(res, 200, await backend.sessionEvents(id, after, limit))
        return
      }
      if (parts.length === 4 && parts[3] === 'messages') {
        if (req.method === 'GET') {
          const result = await backend.readMessages(id, {
            limit: url.searchParams.get('limit'),
            before: url.searchParams.get('before'),
          })
          sendJson(res, 200, result)
          return
        }
        if (req.method === 'POST') {
          const body = await readJson(req)
          sendJson(res, 200, await backend.prompt(id, body.text, body.mode, { images: body.images, files: body.files }))
          return
        }
      }
      if (parts.length === 4 && parts[3] === 'deliverables' && req.method === 'GET') {
        sendJson(res, 200, await backend.deliverables(id))
        return
      }
      if (parts.length === 4 && parts[3] === 'file' && req.method === 'GET') {
        const target = await backend.deliverableFile(id, url.searchParams.get('path') || '')
        cors(res)
        res.writeHead(200, {
          'Content-Type': target.mediaType,
          'Content-Length': target.size,
          'Content-Disposition': 'inline; filename*=UTF-8\'\'' + encodeURIComponent(target.name),
          'Cache-Control': 'no-store',
        })
        if (req.method === 'HEAD') { res.end(); return }
        fs.createReadStream(target.path).pipe(res)
        return
      }
      if (parts.length === 4 && parts[3] === 'image' && req.method === 'POST') {
        const body = await readJson(req)
        sendJson(res, 200, await backend.image(id, body))
        return
      }
      if (parts.length === 4 && parts[3] === 'archive' && req.method === 'POST') {
        const body = await readJson(req)
        sendJson(res, 200, await backend.archive(id, body.stopActivity === true))
        return
      }
      if (parts.length === 4 && parts[3] === 'unarchive' && req.method === 'POST') {
        sendJson(res, 200, await backend.unarchive(id))
        return
      }
      if (parts.length === 4 && parts[3] === 'cancel' && req.method === 'POST') {
        sendJson(res, 200, await backend.cancel(id))
        return
      }
      if (parts.length === 4 && parts[3] === 'rename' && req.method === 'POST') {
        const body = await readJson(req)
        sendJson(res, 200, await backend.rename(id, body.title))
        return
      }
    }
    sendError(res, 404, 'not-found', '未知接口')
  }

  async function handle(req, res) {
    stats.requests += 1
    stats.last = {
      method: req.method,
      path: req.url,
      host: req.headers.host ?? '',
      at: Date.now(),
    }
    try {
      await route(req, res)
    } catch (error) {
      const status = statusOf(error)
      if (status >= 500) log('error', 'request failed: ' + String(error?.stack ?? error))
      else log('warn', 'request rejected: ' + String(error?.message ?? error))
      sendError(res, status, codeOf(error), String(error?.message ?? '服务内部错误'))
    }
  }

  return {
    /**
     * Start listening on the configured address.
     * @returns actual bound port and host.
     */
    start() {
      return new Promise((resolve, reject) => {
        server = http.createServer((req, res) => { void handle(req, res) })
        server.once('error', reject)
        server.listen(config.port, config.host, () => {
          server.removeListener('error', reject)
          server.on('error', (error) => { log('error', 'server error: ' + String(error?.message ?? error)) })
          unsubscribe = backend.subscribe(broadcast)
          heartbeat = setInterval(() => {
            for (const client of [...clients]) writeEvent(client, 'ping', {})
          }, config.heartbeatMs)
          if (typeof heartbeat.unref === 'function') heartbeat.unref()
          const address = server.address()
          resolve({
            host: config.host,
            port: typeof address === 'object' && address ? address.port : config.port,
          })
        })
      })
    },
    /**
     * Stop listening and release every stream.
     * @returns completion promise.
     */
    async close() {
      if (heartbeat) clearInterval(heartbeat)
      heartbeat = null
      if (unsubscribe) unsubscribe()
      unsubscribe = null
      for (const client of [...clients]) {
        try { client.res.end() } catch { /* already closed */ }
      }
      clients.clear()
      if (!server) return
      const closing = server
      server = null
      await new Promise((resolve) => {
        closing.close(() => resolve())
        if (typeof closing.closeAllConnections === 'function') closing.closeAllConnections()
      })
    },
    get clientCount() {
      return clients.size
    },
    stats() {
      return stats
    },
  }
}
