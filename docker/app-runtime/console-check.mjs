#!/usr/bin/env node
// HH Coder App Runtime - headless page/console/network check for a preview URL.
//
// Usage:
//   node /opt/app-runtime/console-check.mjs <url> [--json] [--width=1280] [--height=800] [--wait-ms=1500]
//
// Behaviour:
//   * Opens <url> in headless Chromium (system Chromium via playwright-core).
//   * Waits for the `load` event, then lets the page settle for --wait-ms (default
//     1500ms, clamped to 0..30000) so runtime errors, failed requests and late
//     console errors are observed.
//   * Collects: pageerror (uncaught exceptions), console.error text, failed
//     requests (HTTP status >= 400 and network-level failures), document title.
//   * Prints exactly one line of JSON to stdout and ALWAYS exits 0; callers must
//     read the JSON result rather than the exit code.
//
// Result shape (page loaded):
//   {
//     "ok": boolean,                 // fatal check: page loaded and no pageerrors
//     "url": string,                 // requested URL
//     "title": string,               // document.title (truncated)
//     "pageErrors": string[],        // uncaught page errors (fatal), each <= 500 chars
//     "consoleErrors": string[],     // console.error texts (non-fatal diagnostics), each <= 500 chars
//     "failedRequests": [{url,status,method,resourceType,error?}], // HTTP >= 400 + network failures
//     "durationMs": number
//   }
//
// Hard-failure shape (browser unavailable / invalid args / navigation failed /
// main document HTTP >= 400):
//   {"ok":false,"url":"...","error":"...","durationMs":number}
//   The arrays are deliberately omitted here so that a consumer which decides
//   "console check available" from the presence of pageErrors/consoleErrors keys
//   (or from `ok`) cannot mistake a failed load for a clean page.
//
// Semantics of `ok` (important for platform gate integration):
//   ok === true  <=>  page loaded (main document HTTP < 400, no `error` field)
//                     AND pageErrors is empty.
//   consoleErrors / failedRequests are reported for the agent and the platform
//   verification summary; they do NOT by themselves make `ok` false. The platform
//   final gate per the plan (docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md
//   §3.2) is: buildOk && previewOk && pageErrors == 0.
//   A hard failure is signalled by `error` (and `ok:false`).

import { existsSync } from 'node:fs'
import { chromium } from 'playwright-core'

const MAX_TEXT = 500
const MAX_URL = 300
const DEFAULT_WAIT_MS = 1500
const MIN_WAIT_MS = 0
const MAX_WAIT_MS = 30000
const NAV_TIMEOUT_MS = 20000
const LAUNCH_TIMEOUT_MS = 30000
const DEFAULT_WIDTH = 1280
const DEFAULT_HEIGHT = 800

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

function parseIntArg(raw, fallback, min, max) {
  const n = Number.parseInt(String(raw), 10)
  if (!Number.isFinite(n) || n < min || n > max) return fallback
  return n
}

// Used for --wait-ms: values outside [min, max] are clamped (not ignored), so a
// caller asking for a longer/shorter settle always gets a bounded value back.
function clampIntArg(raw, fallback, min, max) {
  const n = Number.parseInt(String(raw), 10)
  if (!Number.isFinite(n)) return fallback
  return Math.min(max, Math.max(min, n))
}

function parseArgs(argv) {
  const out = { url: '', width: DEFAULT_WIDTH, height: DEFAULT_HEIGHT, waitMs: DEFAULT_WAIT_MS }
  const positional = []
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    if (arg === '--json') continue
    if (arg.startsWith('--width=')) {
      out.width = parseIntArg(arg.slice('--width='.length), DEFAULT_WIDTH, 200, 4096)
      continue
    }
    if (arg === '--width' && i + 1 < argv.length) {
      out.width = parseIntArg(argv[i + 1], DEFAULT_WIDTH, 200, 4096)
      i += 1
      continue
    }
    if (arg.startsWith('--height=')) {
      out.height = parseIntArg(arg.slice('--height='.length), DEFAULT_HEIGHT, 200, 4096)
      continue
    }
    if (arg === '--height' && i + 1 < argv.length) {
      out.height = parseIntArg(argv[i + 1], DEFAULT_HEIGHT, 200, 4096)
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
  return out
}

function printResult(result) {
  // Single line JSON on stdout; nothing else is ever written to stdout.
  // Hard failures (an `error` is present, i.e. the page could not be loaded or the
  // browser was unavailable) are reported in the compact shape
  // {ok:false, url, error, durationMs} without the three diagnostic arrays; arrays
  // are only emitted for an actually loaded page.
  const output = result.error
    ? { ok: false, url: result.url || '', error: result.error, durationMs: result.durationMs || 0 }
    : result
  process.stdout.write(`${JSON.stringify(output)}\n`)
}

async function runCheck(url, viewport, waitMs) {
  const result = {
    ok: false,
    url,
    title: '',
    pageErrors: [],
    consoleErrors: [],
    failedRequests: [],
    durationMs: 0,
  }
  const startedAt = Date.now()
  let browser = null
  try {
    if (!url) {
      result.error = 'missing <url> argument'
      return result
    }
    try {
      // Validate early so a malformed URL is reported as a check error.
      // eslint-disable-next-line no-new
      new URL(url)
    } catch {
      result.error = `invalid URL: ${truncate(url, 200)}`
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

    const context = await browser.newContext({
      viewport: { width: viewport.width, height: viewport.height },
      deviceScaleFactor: 1,
      locale: 'zh-CN',
      timezoneId: 'Asia/Shanghai',
    })
    const page = await context.newPage()

    page.on('pageerror', (error) => {
      result.pageErrors.push(truncate(error))
    })
    page.on('console', (message) => {
      if (message.type() !== 'error') return
      result.consoleErrors.push(truncate(message.text()))
    })
    page.on('response', (response) => {
      try {
        const status = response.status()
        if (status >= 400) {
          const request = response.request()
          result.failedRequests.push({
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
    page.on('requestfailed', (request) => {
      try {
        const failure = request.failure()
        result.failedRequests.push({
          url: truncate(request.url(), MAX_URL),
          status: 0,
          method: request.method(),
          resourceType: request.resourceType(),
          error: truncate(failure && failure.errorText ? failure.errorText : 'request failed', 200),
        })
      } catch {
        /* ignore listener errors */
      }
    })

    let mainStatus = null
    const navigationAttempts = 2
    for (let attempt = 1; attempt <= navigationAttempts; attempt += 1) {
      try {
        const response = await page.goto(url, { waitUntil: 'load', timeout: NAV_TIMEOUT_MS })
        if (response) mainStatus = response.status()
        break
      } catch (navigationError) {
        if (attempt < navigationAttempts) {
          // The dev server may still be starting or restarting (e.g. right after a
          // dependency/version switch). Give it one more chance and discard the
          // diagnostic noise collected during the failed attempt.
          result.pageErrors.length = 0
          result.consoleErrors.length = 0
          result.failedRequests.length = 0
          try {
            await page.waitForTimeout(800)
          } catch {
            /* ignore */
          }
          continue
        }
        result.error = `navigation failed: ${truncate(navigationError)}`
        try {
          result.title = truncate(await page.title(), 300)
        } catch {
          /* page may be unusable */
        }
        return result
      }
    }

    // Settle: allow effects, lazy requests and console output to surface.
    try {
      await page.waitForTimeout(waitMs)
    } catch {
      /* page closed/crashed */
    }
    try {
      result.title = truncate(await page.title(), 300)
    } catch {
      /* ignore */
    }

    if (mainStatus !== null && mainStatus >= 400) {
      result.error = `main document returned HTTP ${mainStatus}`
      return result
    }

    result.ok = result.pageErrors.length === 0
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
runCheck(args.url, { width: args.width, height: args.height }, args.waitMs)
  .then((result) => {
    printResult(result)
    process.exit(0)
  })
  .catch((error) => {
    // Absolute last resort: still emit valid single-line JSON and exit 0.
    printResult({
      ok: false,
      url: args.url || '',
      title: '',
      pageErrors: [],
      consoleErrors: [],
      failedRequests: [],
      durationMs: 0,
      error: truncate(error),
    })
    process.exit(0)
  })
