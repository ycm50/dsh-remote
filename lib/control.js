/** Loopback control API used by the DSH settings section. */
import http from 'node:http'

const MAX_BODY_BYTES = 64 * 1024

function json(res, status, value) {
  const body = JSON.stringify(value)
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET,POST,OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type',
  })
  res.end(body)
}

function readBody(req) {
  return new Promise((resolve, reject) => {
    let size = 0
    const chunks = []
    req.on('data', (chunk) => {
      size += chunk.length
      if (size > MAX_BODY_BYTES) {
        reject(Object.assign(new Error('请求体过大'), { status: 413 }))
        req.destroy()
        return
      }
      chunks.push(chunk)
    })
    req.on('end', () => {
      const raw = Buffer.concat(chunks).toString('utf8').trim()
      if (!raw) return resolve({})
      try {
        resolve(JSON.parse(raw))
      } catch {
        reject(Object.assign(new Error('请求体不是合法 JSON'), { status: 400 }))
      }
    })
    req.on('error', reject)
  })
}

/**
 * Start the loopback-only control listener.
 * @param manager - bridge manager.
 * @param options.port - control port.
 * @param options.logger - optional logger.
 * @returns listener facade.
 */
export function createControlServer(manager, options) {
  const log = options.logger
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url ?? '/', 'http://127.0.0.1')
    if (req.method === 'OPTIONS') {
      res.writeHead(204, { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET,POST,OPTIONS', 'Access-Control-Allow-Headers': 'Content-Type' })
      res.end()
      return
    }
    try {
      if (url.pathname === '/dsh-remote/state' && req.method === 'GET') return json(res, 200, manager.state())
      if (url.pathname === '/dsh-remote/connect' && req.method === 'GET') {
        const refresh = url.searchParams.get('refresh') === '1'
        const info = typeof manager.refreshLan === 'function' ? await manager.refreshLan(refresh) : manager.connectInfo()
        return json(res, 200, info)
      }
      if (url.pathname === '/dsh-remote/config' && req.method === 'POST') {
        const body = await readBody(req)
        return json(res, 200, await manager.apply(body))
      }
      if (url.pathname === '/dsh-remote/token' && req.method === 'POST') {
        return json(res, 200, await manager.refreshToken())
      }
      json(res, 404, { error: { code: 'not-found', message: '未知接口' } })
    } catch (error) {
      const status = Number(error?.status) || (String(error?.code ?? '') === 'bad-request' ? 400 : 500)
      log?.warn?.('[dsh-remote] control error: ' + String(error?.message ?? error))
      json(res, status, { error: { code: String(error?.code ?? 'internal'), message: String(error?.message ?? error) } })
    }
  })
  return {
    start() {
      return new Promise((resolve, reject) => {
        server.once('error', reject)
        server.listen(options.port, '127.0.0.1', () => {
          server.removeListener('error', reject)
          resolve({ port: server.address().port })
        })
      })
    },
    close() {
      return new Promise((resolve) => {
        server.close(() => resolve())
        if (typeof server.closeAllConnections === 'function') server.closeAllConnections()
      })
    },
  }
}