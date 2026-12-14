/** QR code helper: renders a text payload as an SVG using the vendored encoder. */
import { createRequire } from 'node:module'

const require = createRequire(import.meta.url)
const QRCode = require('./qr/vendor/index.cjs')
const QRErrorCorrectLevel = require('./qr/vendor/QRErrorCorrectLevel.cjs')

/**
 * Compute the module matrix for one payload.
 * @param text - payload (ASCII recommended).
 * @param level - error correction level: L, M, Q, H.
 * @returns rows of 0/1 strings.
 */
export function qrMatrix(text, level = 'M') {
  const correction = QRErrorCorrectLevel[level] ?? QRErrorCorrectLevel.M
  const code = new QRCode(-1, correction)
  code.addData(String(text ?? ''))
  code.make()
  const count = code.getModuleCount()
  const rows = []
  for (let row = 0; row < count; row += 1) {
    let line = ''
    for (let col = 0; col < count; col += 1) line += code.isDark(row, col) ? '1' : '0'
    rows.push(line)
  }
  return rows
}

/**
 * Render the payload as a self-contained SVG (no scripts, no external resources).
 * @param text - payload.
 * @param options.size - rendered pixel size.
 * @param options.quiet - quiet-zone modules on every side.
 * @param options.level - error correction level.
 * @param options.dark - dark module color.
 * @param options.light - background color.
 * @returns SVG markup.
 */
export function qrSvg(text, options = {}) {
  const size = Math.max(64, Math.trunc(Number(options.size) || 220))
  const quiet = Math.max(0, Math.trunc(Number(options.quiet ?? 2)))
  const level = typeof options.level === 'string' ? options.level : 'M'
  const dark = typeof options.dark === 'string' ? options.dark : '#111111'
  const light = typeof options.light === 'string' ? options.light : '#ffffff'
  const rows = qrMatrix(text, level)
  const count = rows.length
  const total = count + quiet * 2
  let path = ''
  for (let row = 0; row < count; row += 1) {
    for (let col = 0; col < count; col += 1) {
      if (rows[row][col] === '1') path += 'M' + (col + quiet) + ' ' + (row + quiet) + 'h1v1h-1z'
    }
  }
  return '<svg xmlns="http://www.w3.org/2000/svg" width="' + size + '" height="' + size + '" viewBox="0 0 ' + total + ' ' + total + '" shape-rendering="crispEdges" role="img" aria-label="QR code">'
    + '<rect width="' + total + '" height="' + total + '" fill="' + light + '"/>'
    + '<path fill="' + dark + '" d="' + path + '"/>'
    + '</svg>'
}
