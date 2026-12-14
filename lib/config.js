/** Configuration resolution for the dsh-remote bridge. */
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { randomBytes } from 'node:crypto'

export const PLUGIN_VERSION = '1.0.1'
export const PROTOCOL_VERSION = 1
export const DEFAULT_PORT = 48765

/**
 * DSH home directory used for the generated token.
 * @returns absolute directory path.
 */
export function dshHome() {
  const fromEnv = process.env.DSH_HOME
  return fromEnv && fromEnv.trim() ? fromEnv : path.join(os.homedir(), '.dsh')
}

function boundedInt(value, fallback, min, max) {
  const n = typeof value === 'number' ? Math.trunc(value) : Number.parseInt(String(value ?? ''), 10)
  if (!Number.isFinite(n)) return fallback
  return Math.min(max, Math.max(min, n))
}

function boundedString(value, fallback, max) {
  if (typeof value !== 'string') return fallback
  const trimmed = value.trim()
  if (!trimmed) return fallback
  return trimmed.slice(0, max)
}

/**
 * Read or create the access token kept outside the bundle.
 * @param home - DSH home directory.
 * @returns token text and its file path.
 */
export function loadOrCreateToken(home) {
  const dir = path.join(home, 'dsh-remote')
  const file = path.join(dir, 'token')
  try {
    const existing = fs.readFileSync(file, 'utf8').trim()
    if (existing) return { token: existing, path: file, generated: false }
  } catch {
    // missing file: generate below
  }
  const token = randomBytes(24).toString('base64url')
  fs.mkdirSync(dir, { recursive: true })
  fs.writeFileSync(file, token + '\n', { encoding: 'utf8', mode: 0o600 })
  return { token, path: file, generated: true }
}

/**
 * Normalize the loader-provided config object.
 * @param raw - config value from cordis.patch.yml.
 * @returns resolved settings plus the token used for authentication.
 */
export function resolveConfig(raw) {
  const input = raw && typeof raw === 'object' && !Array.isArray(raw) ? raw : {}
  const host = boundedString(input.host, '0.0.0.0', 255)
  const port = boundedInt(input.port, DEFAULT_PORT, 1, 65535)
  const maxHistory = boundedInt(input.maxHistory, 120, 10, 500)
  const maxTextChars = boundedInt(input.maxTextChars, 8000, 500, 200000)
  const heartbeatMs = boundedInt(input.heartbeatMs, 25000, 5000, 120000)
  const maxUploadBytes = boundedInt(input.maxUploadBytes, 25 * 1024 * 1024, 1024, 200 * 1024 * 1024)
  const controlPort = boundedInt(input.controlPort, 48766, 1, 65535)
  const enabled = input.enabled !== false
  const configuredToken = typeof input.token === 'string' ? input.token.trim() : ''
  const generated = configuredToken ? null : loadOrCreateToken(dshHome())
  return {
    host,
    port,
    token: configuredToken || generated.token,
    tokenFile: generated ? generated.path : null,
    tokenGenerated: Boolean(generated?.generated),
    maxHistory,
    maxTextChars,
    heartbeatMs,
    maxUploadBytes,
    controlPort,
    enabled,
    publicUrl: boundedString(input.publicUrl, '', 500),
  }
}