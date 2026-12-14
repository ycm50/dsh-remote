/** Bridge lifecycle: start/stop the phone server, change its port, refresh its token. */
import fs from 'node:fs'
import path from 'node:path'
import { randomBytes } from 'node:crypto'
import { createRemoteServer } from './server.js'
import { dshHome } from './config.js'
import { currentLan, detectLan, fallbackCandidates } from './lan.js'
import { qrSvg } from './qr.js'

function normalizePublicUrl(value) {
  const text = String(value ?? '').trim()
  if (!text) return ''
  return text.endsWith('/') ? text : text + '/'
}

function withToken(url, token) {
  if (!url) return url
  const join = url.includes('?') ? '&' : '?'
  return url + join + 'token=' + encodeURIComponent(token)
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

  function lanView() {
    const live = currentLan()
    if (live && live.candidates && live.candidates.length > 0) {
      return { primary: live.primary, candidates: live.candidates.map(item => item.ip), source: live.source }
    }
    const fallback = fallbackCandidates()
    return {
      primary: fallback.length > 0 ? fallback[0].ip : null,
      candidates: fallback.map(item => item.ip),
      source: fallback.length > 0 ? 'fallback' : 'none',
    }
  }

  function lanHost() {
    return lanView().primary || '127.0.0.1'
  }

  function currentPort() {
    return info ? info.port : port
  }

  function urls() {
    if (!info) return []
    if (config.host === '0.0.0.0' || config.host === '::') {
      return ['http://' + lanHost() + ':' + info.port + '/']
    }
    return ['http://' + config.host + ':' + info.port + '/']
  }

  function baseUrl() {
    const publicUrl = normalizePublicUrl(config.publicUrl)
    if (publicUrl) return publicUrl
    const direct = urls()[0]
    if (direct) return direct
    return 'http://' + lanHost() + ':' + currentPort() + '/'
  }

  /**
   * Connection details for QR codes and the settings page.
   * @returns LAN view, web URL (with token) and QR markup.
   */
  function connectInfo() {
    const view = lanView()
    const base = baseUrl()
    const webUrl = withToken(base, token)
    let svg = ''
    try {
      svg = qrSvg(webUrl, { size: 220 })
    } catch {
      svg = ''
    }
    return {
      running: Boolean(server),
      lanIp: view.primary,
      lanIps: view.candidates,
      lanSource: view.source,
      port: currentPort(),
      baseUrl: base,
      webUrl,
      token,
      qrSvg: svg,
    }
  }

  async function refreshLan(force = false) {
    try {
      await detectLan({ force })
    } catch {
      // keep previous view
    }
    writeStatus()
    return connectInfo()
  }

  function state() {
    const view = lanView()
    return {
      enabled,
      running: Boolean(server),
      host: config.host,
      port: currentPort(),
      configuredPort: port,
      token,
      tokenFile: tokenFile(),
      urls: urls(),
      webUrl: withToken(baseUrl(), token),
      lanIp: view.primary,
      lanIps: view.candidates,
      lanSource: view.source,
      clients: server ? server.clientCount : 0,
      requests: server ? server.stats().requests : 0,
      lastRequest: server ? server.stats().last : null,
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
        lanIp: lanView().primary,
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
      connectInfo,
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
    connectInfo,
    refreshLan,
    start,
    stop,
    apply,
    refreshToken,
    async close() { await stop() },
  }
}