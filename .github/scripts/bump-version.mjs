#!/usr/bin/env node
/** Compute the next release version and optionally sync the version into plugin + Android files. */
import fs from 'node:fs'
import path from 'node:path'
import { pathToFileURL } from 'node:url'

/**
 * Self-incrementing version scheme: every component is capped at 9.
 * 1.0.0 -> 1.0.9 -> 1.1.0 -> 1.1.9 -> 1.2.0 ... -> 1.9.9 -> 2.0.0 -> ...
 * @param latestTag - latest existing tag (vX.Y.Z) or empty string when there is none.
 * @returns next version, Android versionCode and tag.
 */
export function nextVersion(latestTag) {
  let major = 1
  let minor = 0
  let patch = 0
  const text = String(latestTag ?? '').trim()
  if (text) {
    const match = /^v?(\d+)\.(\d+)\.(\d+)$/.exec(text)
    if (!match) throw new Error('Latest tag is not vX.Y.Z: ' + text)
    major = Number(match[1])
    minor = Number(match[2])
    patch = Number(match[3])
    if (!Number.isSafeInteger(major) || minor > 9 || patch > 9) {
      throw new Error('Latest tag does not follow the 0-9 auto-increment scheme: ' + text)
    }
    patch += 1
    if (patch > 9) { patch = 0; minor += 1 }
    if (minor > 9) { minor = 0; major += 1 }
  }
  const version = major.toString() + '.' + minor.toString() + '.' + patch.toString()
  const code = major * 10000 + minor * 100 + patch
  return { version, code, tag: 'v' + version }
}

function replaceRequired(file, pattern, replacement) {
  const full = path.resolve(file)
  const before = fs.readFileSync(full, 'utf8')
  const after = before.replace(pattern, replacement)
  if (after === before) {
    if (before.includes(replacement)) return
    throw new Error('Failed to update ' + file + ' with ' + replacement)
  }
  fs.writeFileSync(full, after)
}

function main() {
  const args = process.argv.slice(2)
  const dryRun = args.includes('--dry-run')
  const latest = args.find((arg) => !arg.startsWith('--')) ?? ''
  const info = nextVersion(latest)
  if (!dryRun) {
    const pkgFile = 'package.json'
    const pkg = JSON.parse(fs.readFileSync(pkgFile, 'utf8'))
    pkg.version = info.version
    fs.writeFileSync(pkgFile, JSON.stringify(pkg, null, 2) + '\n')
    replaceRequired('lib/config.js', /export const PLUGIN_VERSION = '[^']*'/, "export const PLUGIN_VERSION = '" + info.version + "'")
    replaceRequired('android/app/build.gradle.kts', /versionCode = \d+/, 'versionCode = ' + info.code)
    replaceRequired('android/app/build.gradle.kts', /versionName = "[^"]*"/, 'versionName = "' + info.version + '"')
    const config = fs.readFileSync('lib/config.js', 'utf8')
    const gradle = fs.readFileSync('android/app/build.gradle.kts', 'utf8')
    if (!config.includes("export const PLUGIN_VERSION = '" + info.version + "'")) throw new Error('PLUGIN_VERSION verification failed')
    if (!gradle.includes('versionName = "' + info.version + '"') || !gradle.includes('versionCode = ' + info.code)) {
      throw new Error('Android version verification failed')
    }
  }
  console.log('version=' + info.version)
  console.log('code=' + info.code)
  console.log('tag=' + info.tag)
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) main()
