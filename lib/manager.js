/** Bridge lifecycle: start/stop the phone server, change its port, refresh its token. */
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { randomBytes } from 'node:crypto'
import { createRemoteServer } from './server.js'
import { dshHome } from './config.js'

function lanAddresses() {
  const out = []
  try {
    for (const list of Object.values(os.networkInterfaces())) {
      for (const entry of list ?? []) {
        if (entry && entry.family === 'IPv4' && !entry.internal) out.push(entry.address)
      }
    }
  } catch {
    // interfaces are best effort
  }
  return out
}

function tokenFile() {
  return path.join(dshHome(), 'dsh-remote', 'token')
}

function writeTokenFile(token) {
  const file = tokenFile()
  fs.mkdirSync(path.dirname(file), { recursive: true })
  fs.writeFileSync(file, token + '\n', { encoding: 'utf8', mode: 0o600 })
  return file
}

/**
 * Create the controllable bridge.
 * @param ctx - plugin Host context.
 * @param config - resolved plugin config.
 * @param backend - backend facade.
 * @returns manager with state and mutation methods.
 */
export function createBridgeManager(ctx, config, backend) {
  let server = null
  let info = null
  let token = config.token
  let port = config.port
  let enabled = config.enabled !== false
  let lastError = ''
  const log = ctx.logger

  function urls() {
    if (!info) return []
    const hosts = config.host === '0.0.0.0' || config.host === '::' ? lanAddresses() : [config.host]
    return (hosts.length > 0 ? hosts : ['127.0.0.1']).map(address => 'http://' + address + ':' + info.port + '/')
  }

  function state() {
    return {
      enabled,
      running: Boolean(server),
      host: config.host,
      port: info ? info.port : port,
      configuredPort: port,
      token,
      tokenFile: tokenFile(),
      urls: urls(),
      clients: server ? server.clientCount : 0,
      error: lastError,
      controlPort: config.controlPort,
    }
  }

  function writeStatus() {
    try {
      const dir = path.join(dshHome(), 'dsh-remote')
      fs.mkdirSync(dir, { recursive: true })
      fs.writeFileSync(path.join(dir, 'status.json'), JSON.stringify({
        name: 'dsh-remote',
        enabled,
        running: Boolean(server),
        host: config.host,
        port: info ? info.port : port,
        urls: urls(),
        token,
        tokenFile: tokenFile(),
        controlPort: config.controlPort,
        startedAt: Date.now(),
      }, null, 2) + '\n', { encoding: 'utf8', mode: 0o600 })
    } catch {
      // status file is best effort
    }
  }

  async function start() {
    if (!enabled || server) return
    const candidate = createRemoteServer({
      backend,
      config: { ...config, port },
      token,
      logger: log,
    })
    try {
      const bound = await candidate.start()
      server = candidate
      info = bound
      lastError = ''
      writeStatus()
      log?.info?.('[dsh-remote] listening on ' + bound.host + ':' + bound.port)
    } catch (error) {
      lastError = String(error?.message ?? error)
      log?.error?.('[dsh-remote] listen failed: ' + lastError)
      try { await candidate.close() } catch { /* already closed */ }
    }
  }

  async function stop() {
    const closing = server
    server = null
    info = null
    if (closing) await closing.close()
    writeStatus()
  }

  async function apply(next) {
    const wantEnabled = next?.enabled === undefined ? enabled : next.enabled === true
    const wantPort = next?.port === undefined ? port : Number(next.port)
    if (!Number.isInteger(wantPort) || wantPort < 1 || wantPort > 65535) {
      throw Object.assign(new Error('端口必须是 1—65535 的整数'), { code: 'bad-request' })
    }
    const portChanged = wantPort !== port
    const enabledChanged = wantEnabled !== enabled
    enabled = wantEnabled
    port = wantPort
    if (!enabled) {
      await stop()
      return state()
    }
    if (portChanged || enabledChanged || !server) {
      await stop()
      await start()
    }
    return state()
  }

  async function refreshToken() {
    token = randomBytes(24).toString('base64url')
    const file = writeTokenFile(token)
    writeStatus()
    if (server) {
      await stop()
      await start()
    }
    return { token, tokenFile: file, ...state() }
  }

  return {
    state,
    start,
    stop,
    apply,
    refreshToken,
    async close() { await stop() },
  }
}