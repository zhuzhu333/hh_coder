#!/usr/bin/env node
// HH Coder App Runtime - headless screenshot of a preview URL.
//
// Usage:
//   node /opt/app-runtime/screenshot.mjs <url> <output.png> [--width=1280] [--height=800]
//
// Behaviour:
//   * Opens <url> in headless Chromium (system Chromium via playwright-core) at the
//     requested viewport size, waits for `load` + 1.5s settle, then writes a PNG
//     viewport screenshot to <output.png> (parent directories are created).
//   * Prints exactly one line of JSON to stdout:
//       success: {"ok":true,"path":"<absolute output path>","width":1280,"height":800,"url":"...","durationMs":...}
//       failure: {"ok":false,"path":"<absolute output path>","width":...,"height":...,"url":"...","durationMs":...,"error":"..."}
//   * Exit code: 0 on success, 1 on failure (the JSON result is still printed).
//     Callers that only inspect JSON can ignore the exit code; callers that check
//     the exit code get a non-zero status on failure.

import { existsSync, mkdirSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { chromium } from 'playwright-core'

const MAX_TEXT = 500
const SETTLE_MS = 1500
const NAV_TIMEOUT_MS = 20000
const LAUNCH_TIMEOUT_MS = 30000
const SCREENSHOT_TIMEOUT_MS = 30000
const DEFAULT_WIDTH = 1280
const DEFAULT_HEIGHT = 800
const MIN_DIM = 200
const MAX_DIM = 4096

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

function parseArgs(argv) {
  const out = { url: '', output: '', width: DEFAULT_WIDTH, height: DEFAULT_HEIGHT }
  const positional = []
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    if (arg === '--json') continue
    if (arg.startsWith('--width=')) {
      out.width = parseIntArg(arg.slice('--width='.length), DEFAULT_WIDTH, MIN_DIM, MAX_DIM)
      continue
    }
    if (arg === '--width' && i + 1 < argv.length) {
      out.width = parseIntArg(argv[i + 1], DEFAULT_WIDTH, MIN_DIM, MAX_DIM)
      i += 1
      continue
    }
    if (arg.startsWith('--height=')) {
      out.height = parseIntArg(arg.slice('--height='.length), DEFAULT_HEIGHT, MIN_DIM, MAX_DIM)
      continue
    }
    if (arg === '--height' && i + 1 < argv.length) {
      out.height = parseIntArg(argv[i + 1], DEFAULT_HEIGHT, MIN_DIM, MAX_DIM)
      i += 1
      continue
    }
    if (arg.startsWith('--')) continue // unknown flags are tolerated
    positional.push(arg)
  }
  out.url = positional[0] || ''
  out.output = positional[1] || ''
  return out
}

async function runScreenshot({ url, output, width, height }) {
  const result = { ok: false, path: output, width, height, url }
  const startedAt = Date.now()
  let browser = null
  try {
    if (!url) {
      result.error = 'missing <url> argument'
      return result
    }
    if (!output) {
      result.error = 'missing <output.png> argument'
      return result
    }
    try {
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
      mkdirSync(dirname(output), { recursive: true })
    } catch (mkdirError) {
      result.error = `cannot create output directory: ${truncate(mkdirError)}`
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
      viewport: { width, height },
      deviceScaleFactor: 1,
      locale: 'zh-CN',
      timezoneId: 'Asia/Shanghai',
    })
    const page = await context.newPage()

    let mainStatus = null
    try {
      const response = await page.goto(url, { waitUntil: 'load', timeout: NAV_TIMEOUT_MS })
      if (response) mainStatus = response.status()
    } catch (navigationError) {
      result.error = `navigation failed: ${truncate(navigationError)}`
      return result
    }
    if (mainStatus !== null && mainStatus >= 400) {
      result.error = `main document returned HTTP ${mainStatus}`
      return result
    }

    try {
      await page.waitForTimeout(SETTLE_MS)
    } catch {
      /* ignore */
    }

    await page.screenshot({ path: output, type: 'png', fullPage: false, timeout: SCREENSHOT_TIMEOUT_MS })
    result.ok = true
    result.width = width
    result.height = height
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
const outputPath = args.output ? resolve(args.output) : ''
// Hard watchdog: the container wrapper (GNU timeout) is the ultimate guarantee, but a
// script-level deadline lets us emit valid JSON and exit even if browser.close() hangs.
const hardTimeoutMs = Number.parseInt(process.env.HH_HARD_TIMEOUT_MS || '', 10) || 100000
const hardTimeout = setTimeout(() => {
  process.stdout.write(
    `${JSON.stringify({
      ok: false,
      path: outputPath,
      width: args.width,
      height: args.height,
      url: args.url || '',
      durationMs: hardTimeoutMs,
      error: `hard timeout after ${hardTimeoutMs}ms`,
    })}\n`,
  )
  process.exit(1)
}, hardTimeoutMs)
hardTimeout.unref()
runScreenshot({ url: args.url, output: outputPath, width: args.width, height: args.height })
  .then((result) => {
    process.stdout.write(`${JSON.stringify(result)}\n`)
    process.exit(result.ok ? 0 : 1)
  })
  .catch((error) => {
    process.stdout.write(
      `${JSON.stringify({
        ok: false,
        path: outputPath,
        width: args.width,
        height: args.height,
        url: args.url || '',
        durationMs: 0,
        error: truncate(error),
      })}\n`,
    )
    process.exit(1)
  })
