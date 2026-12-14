/** dsh-remote: expose every DSH session over a LAN HTTP + SSE port for phone control. */
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { dshHome, resolveConfig } from './lib/config.js'
import { createBackend } from './lib/backend.js'
import { createRemoteServer } from './lib/server.js'

export const name = 'dsh-remote'
/** Host services the bridge cannot run without. */
export const inject = ['sessionController', 'sessionQuery', 'workspaceRegistry', 'fileUploads']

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

/**
 * Activate the bridge on this Host.
 * @param ctx - plugin Host context.
 * @param config - row config from cordis.patch.yml.
 */
export function apply(ctx, config) {
  const resolved = resolveConfig(config)
  const backend = createBackend(ctx, resolved, ctx.logger)
  const server = createRemoteServer({ backend, config: resolved, token: resolved.token, logger: ctx.logger })
  const starting = server
    .start()
    .then(({ host, port }) => {
      const hosts = resolved.host === '0.0.0.0' || resolved.host === '::' ? lanAddresses() : [resolved.host]
      const urls = (hosts.length > 0 ? hosts : ['127.0.0.1']).map(address => 'http://' + address + ':' + port + '/')
      const tokenHint = resolved.tokenFile ? 'token file: ' + resolved.tokenFile : 'token from plugin config'
      const lines = [
        '[dsh-remote] listening on ' + host + ':' + port,
        '[dsh-remote] console: ' + urls[0],
        '[dsh-remote] ' + tokenHint,
      ]
      try {
        const statusDir = path.join(dshHome(), 'dsh-remote')
        fs.mkdirSync(statusDir, { recursive: true })
        fs.writeFileSync(path.join(statusDir, 'status.json'), JSON.stringify({
          name: 'dsh-remote',
          port,
          host,
          urls,
          token: resolved.token,
          tokenFile: resolved.tokenFile,
          startedAt: Date.now(),
        }, null, 2) + '\n', { encoding: 'utf8', mode: 0o600 })
      } catch (error) {
        lines.push('[dsh-remote] failed to write status file: ' + String(error?.message ?? error))
      }
      if (typeof ctx.logger?.info === 'function') ctx.logger.info(lines.join('\n'))
      else for (const line of lines) console.log(line)
      return { host, port }
    })
    .catch((error) => {
      const detail = '[dsh-remote] failed to listen on ' + resolved.host + ':' + resolved.port + ': ' + String(error?.message ?? error)
      if (typeof ctx.logger?.error === 'function') ctx.logger.error(detail)
      else console.error(detail)
      return null
    })

  ctx.effect(() => async () => {
    await starting.catch(() => null)
    backend.dispose()
    await server.close()
  })
}