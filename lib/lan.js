/** LAN address detection mirroring the ys-sf scripts: default-route adapter with the lowest metric wins. */
import dgram from 'node:dgram'
import os from 'node:os'
import { execFile } from 'node:child_process'

const CACHE_TTL_MS = 20000
const POWERSHELL_TIMEOUT_MS = 6000
let cache = { at: 0, primary: null, candidates: [], source: 'none' }
let inflight = null

function isPrivate(address) {
  return /^10\./.test(address) || /^192\.168\./.test(address) || /^172\.(1[6-9]|2\d|3[01])\./.test(address)
}

function isVirtualName(name) {
  return /(loopback|vethernet|virtual|vmware|vbox|docker|wsl|hyper-v|tailscale|zerotier|utun|tun\d|tap\d|bluetooth)/i.test(name || '')
}

/**
 * Synchronous fallback candidates straight from the interface table.
 * @returns ordered candidate objects { ip, alias, hasRoute, metric, private }.
 */
export function fallbackCandidates() {
  const out = []
  try {
    for (const [name, entries] of Object.entries(os.networkInterfaces())) {
      for (const entry of entries ?? []) {
        if (!entry || entry.family !== 'IPv4' || entry.internal) continue
        if (entry.address.startsWith('169.254.')) continue
        const virtual = isVirtualName(name)
        const priv = isPrivate(entry.address)
        out.push({
          ip: entry.address,
          alias: name,
          hasRoute: false,
          metric: virtual ? 9000 : (priv ? 100 : 500),
          private: priv,
        })
      }
    }
  } catch {
    // interfaces are best effort
  }
  return out.sort((a, b) => a.metric - b.metric)
}

function udpRouteIp() {
  return new Promise((resolve) => {
    let socket
    let settled = false
    const finish = (value) => {
      if (settled) return
      settled = true
      try { socket?.close() } catch { /* already closed */ }
      resolve(value)
    }
    try {
      socket = dgram.createSocket('udp4')
      socket.on('error', () => finish(null))
      socket.connect(53, '1.1.1.1', () => {
        try {
          const address = socket.address()
          finish(address && address.address ? address.address : null)
        } catch {
          finish(null)
        }
      })
      setTimeout(() => finish(null), 800).unref?.()
    } catch {
      finish(null)
    }
  })
}

const PS_SCRIPT = [
  "$routes = @{}",
  "try { Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue | ForEach-Object { $idx = $_.InterfaceIndex; $m = [int]$_.InterfaceMetric; if (-not $routes.ContainsKey($idx) -or $routes[$idx] -gt $m) { $routes[$idx] = $m } } } catch {}",
  "$out = @()",
  "foreach ($ip in (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue)) {",
  "  $a = $ip.IPAddress",
  "  if ($ip.AddressState -ne 'Preferred') { continue }",
  "  if ($a -like '127.*' -or $a -like '169.254.*') { continue }",
  "  $ad = Get-NetAdapter -InterfaceIndex $ip.InterfaceIndex -ErrorAction SilentlyContinue",
  "  if ($null -eq $ad -or $ad.Status -ne 'Up') { continue }",
  "  if ($routes.ContainsKey($ip.InterfaceIndex)) { $metric = $routes[$ip.InterfaceIndex]; $hasRoute = $true } else { $metric = 99999; $hasRoute = $false }",
  "  $out += [pscustomobject]@{ ip = $a; metric = $metric; hasRoute = $hasRoute; alias = $ad.InterfaceAlias }",
  "}",
  "@($out | Sort-Object @{Expression={$_.hasRoute};Descending=$true}, @{Expression={$_.metric};Ascending=$true}) | ConvertTo-Json -Compress",
].join('\n')

function powershellCandidates() {
  return new Promise((resolve) => {
    if (process.platform !== 'win32') return resolve([])
    try {
      execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', PS_SCRIPT], {
        timeout: POWERSHELL_TIMEOUT_MS,
        windowsHide: true,
        maxBuffer: 256 * 1024,
      }, (error, stdout) => {
        if (error) return resolve([])
        try {
          const raw = String(stdout || '').trim()
          if (!raw) return resolve([])
          const parsed = JSON.parse(raw)
          const list = Array.isArray(parsed) ? parsed : [parsed]
          resolve(list
            .filter(item => item && typeof item.ip === 'string')
            .map(item => ({
              ip: item.ip,
              alias: String(item.alias ?? ''),
              hasRoute: item.hasRoute === true,
              metric: Number(item.metric ?? 99999) || 99999,
              private: isPrivate(item.ip),
            })))
        } catch {
          resolve([])
        }
      })
    } catch {
      resolve([])
    }
  })
}

async function detect() {
  const result = { at: Date.now(), primary: null, candidates: [], source: 'none' }
  const ps = await powershellCandidates()
  let candidates = ps.length > 0 ? ps : fallbackCandidates()
  if (candidates.length === 0) {
    const routeIp = await udpRouteIp()
    if (routeIp && !routeIp.startsWith('127.') && !routeIp.startsWith('169.254.')) {
      candidates = [{ ip: routeIp, alias: '', hasRoute: true, metric: 0, private: isPrivate(routeIp) }]
    }
  } else {
    const routeIp = await udpRouteIp()
    if (routeIp) {
      candidates = candidates.map(item => item.ip === routeIp ? { ...item, hasRoute: true, metric: Math.min(item.metric, 1) } : item)
      candidates.sort((a, b) => Number(b.hasRoute) - Number(a.hasRoute) || a.metric - b.metric)
    }
  }
  result.candidates = candidates
  result.primary = candidates.length > 0 ? candidates[0].ip : null
  result.source = ps.length > 0 ? 'powershell' : (candidates.length > 0 ? 'node' : 'none')
  return result
}

/**
 * Refresh the cached LAN view when stale (or forced).
 * @param options.force - ignore the cache.
 * @returns cached LAN view.
 */
export async function detectLan(options = {}) {
  const force = options.force === true
  if (!force && cache.at > 0 && Date.now() - cache.at < CACHE_TTL_MS) return cache
  if (inflight) return inflight
  inflight = detect().then((value) => { cache = value; return cache }).finally(() => { inflight = null })
  return inflight
}

/** @returns the last detected LAN view (may be empty before the first detection). */
export function currentLan() {
  return cache
}

export function resetLanCache() {
  cache = { at: 0, primary: null, candidates: [], source: 'none' }
}
