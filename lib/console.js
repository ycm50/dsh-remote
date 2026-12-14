/* eslint-disable */
/** Embedded mobile-first console served at / for quick checks without the Android app. */
import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const here = path.dirname(fileURLToPath(import.meta.url))
const TEMPLATE = fs.readFileSync(path.join(here, 'console.html'), 'utf8')

/**
 * Render the console page with the connection QR boot data injected.
 * @param info - connect info ({ webUrl, qrSvg }) or null.
 * @returns HTML document.
 */
export function renderConsole(info) {
  const boot = {
    webUrl: info && typeof info.webUrl === 'string' ? info.webUrl : '',
    qrSvg: info && typeof info.qrSvg === 'string' ? info.qrSvg : '',
  }
  const json = JSON.stringify(boot)
    .replace(/</g, '\\u003c')
    .replace(/\u2028/g, '\\u2028')
    .replace(/\u2029/g, '\\u2029')
  return TEMPLATE.replace('__DSH_BOOT_JSON__', json)
}

export const CONSOLE_HTML = renderConsole(null)
