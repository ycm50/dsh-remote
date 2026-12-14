/** dsh-remote: expose every DSH session over a LAN HTTP + SSE port for phone control. */
import { resolveConfig } from './lib/config.js'
import { createBackend } from './lib/backend.js'
import { createBridgeManager } from './lib/manager.js'
import { createControlServer } from './lib/control.js'

export const name = 'dsh-remote'
/** Host services the bridge cannot run without. */
export const inject = ['sessionController', 'sessionQuery', 'workspaceRegistry', 'fileUploads', 'tools']

/**
 * Activate the bridge on this Host.
 * @param ctx - plugin Host context.
 * @param config - row config from cordis.patch.yml.
 */
export function apply(ctx, config) {
  const resolved = resolveConfig(config)
  const backend = createBackend(ctx, resolved, ctx.logger)
  const manager = createBridgeManager(ctx, resolved, backend)
  const control = createControlServer(manager, { port: resolved.controlPort, logger: ctx.logger })

  const starting = (async () => {
    await manager.start()
    try {
      const bound = await control.start()
      ctx.logger?.info?.('[dsh-remote] settings control on 127.0.0.1:' + bound.port)
    } catch (error) {
      ctx.logger?.error?.('[dsh-remote] control listener failed: ' + String(error?.message ?? error))
    }
  })().catch((error) => {
    ctx.logger?.error?.('[dsh-remote] startup failed: ' + String(error?.message ?? error))
  })

  ctx.effect(() => async () => {
    await starting.catch(() => null)
    await control.close()
    await manager.close()
    backend.dispose()
  })
}