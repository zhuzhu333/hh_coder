#!/usr/bin/env node
// HH Coder App Runtime - headless screenshot of a preview URL.
//
// Usage:
//   node /opt/app-runtime/screenshot.mjs <url> <output.png> [--width=1280] [--height=800]
//        [--wait-ms=1500] [--full-page] [--scroll-y=0] [--selector=<css>]
//
// Behaviour:
//   * Opens <url> in headless Chromium (system Chromium via playwright-core) at the
//     requested viewport size, waits for `load` + --wait-ms settle (default 1500ms,
//     clamped to 0..30000), then writes a PNG screenshot to <output.png> (parent
//     directories are created). Without the optional flags this is a viewport
//     screenshot (same default behaviour and JSON shape as before).
//   * --full-page: capture the full scrollable page instead of the viewport.
//   * --scroll-y=N: scroll to vertical offset N (integer 0..20000, clamped) before
//     the screenshot; useful for long pages in viewport mode.
//   * --selector=<css>: capture only the first element matching the CSS selector;
//     if no element matches (within 5s) the check fails with a failure JSON.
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
const DEFAULT_WAIT_MS = 1500
const MIN_WAIT_MS = 0
const MAX_WAIT_MS = 30000
const MIN_SCROLL_Y = 0
const MAX_SCROLL_Y = 20000
const NAV_TIMEOUT_MS = 20000
const LAUNCH_TIMEOUT_MS = 30000
const SCREENSHOT_TIMEOUT_MS = 30000
const SELECTOR_TIMEOUT_MS = 5000
const SCROLL_SETTLE_MS = 150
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

// Used for --wait-ms / --scroll-y: values outside [min, max] are clamped.
function clampIntArg(raw, fallback, min, max) {
  const n = Number.parseInt(String(raw), 10)
  if (!Number.isFinite(n)) return fallback
  return Math.min(max, Math.max(min, n))
}

function parseArgs(argv) {
  const out = {
    url: '',
    output: '',
    width: DEFAULT_WIDTH,
    height: DEFAULT_HEIGHT,
    fullPage: false,
    scrollY: 0,
    selector: '',
    waitMs: DEFAULT_WAIT_MS,
  }
  const positional = []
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
    if (arg.startsWith('--scroll-y=')) {
      out.scrollY = clampIntArg(arg.slice('--scroll-y='.length), 0, MIN_SCROLL_Y, MAX_SCROLL_Y)
      continue
    }
    if (arg === '--scroll-y' && i + 1 < argv.length) {
      out.scrollY = clampIntArg(argv[i + 1], 0, MIN_SCROLL_Y, MAX_SCROLL_Y)
      i += 1
      continue
    }
    if (arg.startsWith('--selector=')) {
      out.selector = arg.slice('--selector='.length).trim()
      continue
    }
    if (arg === '--selector' && i + 1 < argv.length) {
      out.selector = String(argv[i + 1]).trim()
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
  out.output = positional[1] || ''
  return out
}

async function runScreenshot({ url, output, width, height, fullPage, scrollY, selector, waitMs }) {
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
      await page.waitForTimeout(waitMs)
    } catch {
      /* ignore */
    }

    if (scrollY > 0) {
      try {
        // behavior 'instant' bypasses CSS scroll-behavior: smooth so the offset is
        // reached before the screenshot is taken.
        await page.evaluate((y) => window.scrollTo({ top: y, left: 0, behavior: 'instant' }), scrollY)
        await page.waitForTimeout(SCROLL_SETTLE_MS)
      } catch (scrollError) {
        result.error = `scroll failed: ${truncate(scrollError)}`
        return result
      }
    }

    if (selector) {
      try {
        const element = page.locator(selector).first()
        await element.waitFor({ state: 'visible', timeout: SELECTOR_TIMEOUT_MS })
        await element.screenshot({ path: output, type: 'png', timeout: SCREENSHOT_TIMEOUT_MS })
      } catch (selectorError) {
        result.error = `element screenshot failed (selector: ${truncate(selector, 200)}): ${truncate(selectorError)}`
        return result
      }
    } else {
      await page.screenshot({ path: output, type: 'png', fullPage: fullPage === true, timeout: SCREENSHOT_TIMEOUT_MS })
    }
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
runScreenshot({
  url: args.url,
  output: outputPath,
  width: args.width,
  height: args.height,
  fullPage: args.fullPage,
  scrollY: args.scrollY,
  selector: args.selector,
  waitMs: args.waitMs,
})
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
