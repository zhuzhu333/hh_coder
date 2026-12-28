#!/usr/bin/env node
// HH Coder App Runtime - combined console/network check + screenshots in ONE
// Chromium session for a preview URL.
//
// Usage:
//   node /opt/app-runtime/check.mjs <url> --out-dir <dir> --devices=desktop[,mobile][,tablet]
//        [--wait-ms=1500] [--full-page] [--json]
//
// Args:
//   <url>              preview URL to open (required)
//   --out-dir <dir>    directory for <device>.png screenshots (required; created if missing)
//   --devices=a,b      comma list of desktop | tablet | mobile (default: desktop; deduped;
//                      unknown devices are rejected)
//   --wait-ms=N        settle wait after `load` for every page (default 1500, clamp 0..30000)
//   --full-page        capture full-page screenshots (default: viewport only)
//   --json             accepted for CLI compatibility; output is always JSON
//
// Behaviour:
//   * Launches headless Chromium ONCE (same executable discovery and launch args as
//     console-check.mjs).
//   * For each device, in order, creates a fresh browser context (viewport below,
//     deviceScaleFactor 1, locale zh-CN, timezone Asia/Shanghai) and page, attaches
//     pageerror / console.error / HTTP >= 400 / requestfailed listeners, navigates to
//     <url> (waitUntil 'load', 20s timeout), waits --wait-ms and saves a PNG to
//     <out-dir>/<device>.png.
//   * Device viewports: desktop 1280x800, tablet 768x1024, mobile 390x844.
//   * pageErrors / consoleErrors are aggregated across all pages and deduped by text;
//     failedRequests are aggregated as console-check objects; title comes from the
//     first (primary) page.
//   * Prints exactly one line of JSON to stdout and ALWAYS exits 0 (callers read JSON).
//
// Result shape (primary page loaded):
//   {
//     "ok": boolean,                 // primary page loaded && pageErrors empty && every screenshot ok
//     "url": string,
//     "title": string,               // title of the primary (first) page, <= 300 chars
//     "pageErrors": string[],        // aggregated + deduped, each <= 500 chars (fatal)
//     "consoleErrors": string[],     // aggregated + deduped, each <= 500 chars (non-fatal)
//     "failedRequests": [{url,status,method,resourceType,error?}],
//     "durationMs": number,
//     "screenshots": [{device,path,width,height,ok,error?}]
//   }
//   A tool error while handling one device (screenshot failure, or navigation/HTTP error
//   on a non-primary device) is reported in that device's screenshots[] entry
//   (ok:false + error); remaining devices still run and the full shape is still printed.
//   `ok` is then false. consoleErrors / failedRequests never make `ok` false by
//   themselves (same semantics as console-check.mjs).
//
// Hard-failure shape (browser unavailable / invalid URL / missing or invalid args /
// primary document HTTP >= 400 / primary navigation failed / cannot prepare out-dir):
//   {"ok":false,"url":"...","error":"...","durationMs":number}
//   (deliberately no arrays/screenshots, same convention as console-check.mjs).
//
// Watchdog: HH_HARD_TIMEOUT_MS (default 100000) emits the compact hard-failure shape
// and exits 0 if the run hangs, mirroring console-check.mjs.

import { existsSync, mkdirSync } from 'node:fs'
import { resolve } from 'node:path'
import { chromium } from 'playwright-core'

const MAX_TEXT = 500
const MAX_URL = 300
const DEFAULT_WAIT_MS = 1500
const MIN_WAIT_MS = 0
const MAX_WAIT_MS = 30000
const NAV_TIMEOUT_MS = 20000
const LAUNCH_TIMEOUT_MS = 30000
const SCREENSHOT_TIMEOUT_MS = 30000
const MAX_TITLE = 300
const DEVICES = {
  desktop: { width: 1280, height: 800 },
  tablet: { width: 768, height: 1024 },
  mobile: { width: 390, height: 844 },
}
const DEVICE_NAMES = Object.keys(DEVICES)

const CHROMIUM_CANDIDATES = [
  process.env.CHROMIUM_PATH,
  '/usr/bin/chromium',
  '/usr/bin/chromium-browser',
  '/usr/bin/google-chrome',
  '/usr/bin/google-chrome-stable',
].filter((p) => typeof p === 'string' && p.length > 0)

function truncate(value, max = MAX_TEXT) {
  let text
  if (typeof value === 'string') {
    text = value
  } else if (value instanceof Error) {
    text = value.stack || value.message || String(value)
  } else {
    try {
      text = typeof value === 'object' && value !== null ? JSON.stringify(value) : String(value)
    } catch {
      text = String(value)
    }
  }
  if (text.length <= max) return text
  return text.slice(0, max)
}

function clampIntArg(raw, fallback, min, max) {
  const n = Number.parseInt(String(raw), 10)
  if (!Number.isFinite(n)) return fallback
  return Math.min(max, Math.max(min, n))
}

function parseArgs(argv) {
  const out = {
    url: '',
    outDir: '',
    devices: ['desktop'],
    waitMs: DEFAULT_WAIT_MS,
    fullPage: false,
    error: '',
  }
  const positional = []
  let devicesRaw = ''
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    if (arg === '--json') continue
    if (arg === '--full-page') {
      out.fullPage = true
      continue
    }
    if (arg.startsWith('--full-page=')) {
      const value = arg.slice('--full-page='.length)
      out.fullPage = value !== 'false' && value !== '0'
      continue
    }
    if (arg.startsWith('--out-dir=')) {
      out.outDir = arg.slice('--out-dir='.length)
      continue
    }
    if (arg === '--out-dir' && i + 1 < argv.length) {
      out.outDir = argv[i + 1]
      i += 1
      continue
    }
    if (arg.startsWith('--devices=')) {
      devicesRaw = arg.slice('--devices='.length)
      continue
    }
    if (arg === '--devices' && i + 1 < argv.length) {
      devicesRaw = argv[i + 1]
      i += 1
      continue
    }
    if (arg.startsWith('--wait-ms=')) {
      out.waitMs = clampIntArg(arg.slice('--wait-ms='.length), DEFAULT_WAIT_MS, MIN_WAIT_MS, MAX_WAIT_MS)
      continue
    }
    if (arg === '--wait-ms' && i + 1 < argv.length) {
      out.waitMs = clampIntArg(argv[i + 1], DEFAULT_WAIT_MS, MIN_WAIT_MS, MAX_WAIT_MS)
      i += 1
      continue
    }
    if (arg.startsWith('--')) continue // unknown flags are tolerated
    positional.push(arg)
  }
  out.url = positional[0] || ''

  // --devices: omitted/empty -> desktop; comma list, deduped (first occurrence wins);
  // unknown names are rejected.
  const tokens = String(devicesRaw || '')
    .split(',')
    .map((token) => token.trim())
    .filter((token) => token.length > 0)
  if (tokens.length > 0) {
    const seen = new Set()
    const list = []
    for (const token of tokens) {
      if (!Object.prototype.hasOwnProperty.call(DEVICES, token)) {
        out.error = `unknown device: ${truncate(token, 40)} (allowed: ${DEVICE_NAMES.join(', ')})`
        out.devices = []
        break
      }
      if (!seen.has(token)) {
        seen.add(token)
        list.push(token)
      }
    }
    if (!out.error) out.devices = list
  }
  return out
}

function printResult(result) {
  // Single line JSON on stdout; nothing else is ever written to stdout.
  // Hard failures carry an `error` and are printed in the compact shape
  // {ok:false, url, error, durationMs}; the diagnostic arrays/screenshots are only
  // emitted for a page that actually loaded.
  const output = result.error
    ? { ok: false, url: result.url || '', error: result.error, durationMs: result.durationMs || 0 }
    : result
  process.stdout.write(`${JSON.stringify(output)}\n`)
}

function trackFailedRequest(diag, request) {
  try {
    const failure = request.failure()
    diag.failedRequests.push({
      url: truncate(request.url(), MAX_URL),
      status: 0,
      method: request.method(),
      resourceType: request.resourceType(),
      error: truncate(failure && failure.errorText ? failure.errorText : 'request failed', 200),
    })
  } catch {
    /* ignore listener errors */
  }
}

function attachDiagnostics(page, diag) {
  page.on('pageerror', (error) => {
    diag.pageErrors.push(truncate(error))
  })
  page.on('console', (message) => {
    if (message.type() !== 'error') return
    diag.consoleErrors.push(truncate(message.text()))
  })
  page.on('response', (response) => {
    try {
      const status = response.status()
      if (status >= 400) {
        const request = response.request()
        diag.failedRequests.push({
          url: truncate(response.url(), MAX_URL),
          status,
          method: request.method(),
          resourceType: request.resourceType(),
        })
      }
    } catch {
      /* ignore listener errors */
    }
  })
  page.on('requestfailed', (request) => trackFailedRequest(diag, request))
}

function pushUnique(target, seen, value) {
  if (seen.has(value)) return
  seen.add(value)
  target.push(value)
}

function mergeDiagnostics(merged, diag) {
  for (const text of diag.pageErrors) pushUnique(merged.pageErrors, merged.pageErrorSet, text)
  for (const text of diag.consoleErrors) pushUnique(merged.consoleErrors, merged.consoleErrorSet, text)
  for (const failed of diag.failedRequests) merged.failedRequests.push(failed)
}

async function runDevice(browser, device, url, outDir, waitMs, fullPage, isPrimary) {
  const cfg = DEVICES[device]
  const shot = {
    device,
    path: resolve(outDir, `${device}.png`),
    width: cfg.width,
    height: cfg.height,
    ok: false,
  }
  const diag = { pageErrors: [], consoleErrors: [], failedRequests: [], title: '' }
  let context = null
  try {
    context = await browser.newContext({
      viewport: { width: cfg.width, height: cfg.height },
      deviceScaleFactor: 1,
      locale: 'zh-CN',
      timezoneId: 'Asia/Shanghai',
    })
    const page = await context.newPage()
    attachDiagnostics(page, diag)

    let mainStatus = null
    try {
      const response = await page.goto(url, { waitUntil: 'load', timeout: NAV_TIMEOUT_MS })
      if (response) mainStatus = response.status()
    } catch (navigationError) {
      const message = `navigation failed: ${truncate(navigationError)}`
      return { shot: { ...shot, error: message }, diag, hardError: isPrimary ? message : '' }
    }
    if (mainStatus !== null && mainStatus >= 400) {
      const message = `main document returned HTTP ${mainStatus}`
      return { shot: { ...shot, error: message }, diag, hardError: isPrimary ? message : '' }
    }

    // Settle: allow effects, lazy requests and console output to surface.
    try {
      await page.waitForTimeout(waitMs)
    } catch {
      /* page closed/crashed */
    }
    try {
      diag.title = truncate(await page.title(), MAX_TITLE)
    } catch {
      /* ignore */
    }

    try {
      await page.screenshot({
        path: shot.path,
        type: 'png',
        fullPage: fullPage === true,
        timeout: SCREENSHOT_TIMEOUT_MS,
      })
      shot.ok = true
    } catch (screenshotError) {
      // Tool error inside one device: record it on the screenshot entry and keep
      // going with the remaining devices.
      shot.error = truncate(screenshotError)
    }
    return { shot, diag, hardError: '' }
  } catch (deviceError) {
    // Context/page creation or other device-level failure.
    const message = truncate(deviceError)
    return { shot: { ...shot, error: message }, diag, hardError: isPrimary ? message : '' }
  } finally {
    if (context) {
      try {
        await context.close()
      } catch {
        /* ignore close errors */
      }
    }
  }
}

async function runCheck(args) {
  const result = {
    ok: false,
    url: args.url,
    title: '',
    pageErrors: [],
    consoleErrors: [],
    failedRequests: [],
    durationMs: 0,
    screenshots: [],
  }
  const startedAt = Date.now()
  let browser = null
  try {
    if (!args.url) {
      result.error = 'missing <url> argument'
      return result
    }
    try {
      // Validate early so a malformed URL is reported as a check error.
      // eslint-disable-next-line no-new
      new URL(args.url)
    } catch {
      result.error = `invalid URL: ${truncate(args.url, 200)}`
      return result
    }
    if (!args.outDir) {
      result.error = 'missing --out-dir argument'
      return result
    }
    if (args.error) {
      result.error = args.error
      return result
    }
    const outDir = resolve(args.outDir)
    try {
      mkdirSync(outDir, { recursive: true })
    } catch (mkdirError) {
      result.error = `cannot create output directory: ${truncate(mkdirError)}`
      return result
    }

    const executablePath = CHROMIUM_CANDIDATES.find((candidate) => existsSync(candidate))
    if (!executablePath) {
      result.error = `chromium executable not found (tried: ${CHROMIUM_CANDIDATES.join(', ') || 'none'})`
      return result
    }

    try {
      browser = await chromium.launch({
        executablePath,
        headless: true,
        timeout: LAUNCH_TIMEOUT_MS,
        chromiumSandbox: false,
        args: [
          '--no-sandbox',
          '--disable-setuid-sandbox',
          '--disable-dev-shm-usage',
          '--disable-gpu',
          '--no-first-run',
          '--no-default-browser-check',
          '--disable-background-networking',
        ],
      })
    } catch (launchError) {
      result.error = `browser launch failed: ${truncate(launchError)}`
      return result
    }

    const merged = {
      pageErrors: [],
      pageErrorSet: new Set(),
      consoleErrors: [],
      consoleErrorSet: new Set(),
      failedRequests: [],
    }
    let primaryLoaded = false
    for (let i = 0; i < args.devices.length; i += 1) {
      const device = args.devices[i]
      const isPrimary = i === 0
      const { shot, diag, hardError } = await runDevice(
        browser,
        device,
        args.url,
        outDir,
        args.waitMs,
        args.fullPage,
        isPrimary,
      )
      mergeDiagnostics(merged, diag)
      if (isPrimary && diag.title) result.title = diag.title
      if (hardError) {
        // Primary page could not be loaded: compact hard-failure shape.
        result.ok = false
        result.error = hardError
        return result
      }
      if (isPrimary) primaryLoaded = true
      result.screenshots.push(shot)
    }

    result.pageErrors = merged.pageErrors
    result.consoleErrors = merged.consoleErrors
    result.failedRequests = merged.failedRequests
    result.ok =
      primaryLoaded &&
      result.pageErrors.length === 0 &&
      result.screenshots.length === args.devices.length &&
      result.screenshots.every((shot) => shot.ok === true)
    return result
  } catch (unexpected) {
    result.ok = false
    result.error = truncate(unexpected)
    return result
  } finally {
    result.durationMs = Math.max(0, Date.now() - startedAt)
    if (browser) {
      try {
        await browser.close()
      } catch {
        /* ignore close errors */
      }
    }
  }
}

const args = parseArgs(process.argv.slice(2))
// Hard watchdog: emit valid JSON and exit even if page/browser teardown hangs. The
// container wrapper (GNU timeout) terminates the whole process group as a backstop.
const hardTimeoutMs = Number.parseInt(process.env.HH_HARD_TIMEOUT_MS || '', 10) || 100000
setTimeout(() => {
  printResult({
    ok: false,
    url: args.url || '',
    durationMs: hardTimeoutMs,
    error: `hard timeout after ${hardTimeoutMs}ms`,
  })
  process.exit(0)
}, hardTimeoutMs).unref()
runCheck(args)
  .then((result) => {
    printResult(result)
    process.exit(0)
  })
  .catch((error) => {
    // Absolute last resort: still emit valid single-line JSON and exit 0.
    printResult({
      ok: false,
      url: args.url || '',
      durationMs: 0,
      error: truncate(error),
    })
    process.exit(0)
  })
