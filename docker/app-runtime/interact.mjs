#!/usr/bin/env node
// HH Coder App Runtime - bounded browser interaction verification for a preview URL.
//
// Usage:
//   node /opt/app-runtime/interact.mjs <url> <plan.json> <out-dir> [--width=1280] [--height=800] [--json]
//
// Plan JSON (max 20 steps):
//   {
//     "steps": [ { "action": "...", ... }, ... ],
//     "screenshot": true,          // optional, default true: take final.png after the steps
//     "full_page": false           // optional, default false: full-page mode for screenshots
//   }
//
// Supported actions (validated before the browser is opened; unknown actions / bad
// types / out-of-range numbers reject the plan; runtime failures stop at the first
// failed step):
//   click          { target, timeout_ms? }                  timeout_ms default 5000, 0..15000
//   fill           { target, value }                        replaces the input value
//   type           { target, value }                        appends (pressSequentially)
//   press          { key, target? }                         target -> locator.press, else keyboard.press
//   wait_for       { target, timeout_ms? } | { ms }         target waits until visible; ms 0..10000
//   expect_text    { text, target?, exact?, timeout_ms? }   default target is page body; polls innerText
//   expect_visible { target, timeout_ms? }
//   expect_value   { target, value, timeout_ms? }           input value === value (polls)
//   expect_storage { key, contains?, timeout_ms? }          localStorage check via page.evaluate (polls)
//   screenshot     { name?, full_page? }                    name sanitized to [a-zA-Z0-9_-]{1,40}, default step-<index>;
//                                                           names without ASCII alnum fall back to step-<index>, duplicates get -<index>,
//                                                           and 'final' is reserved for the final screenshot when enabled
//   reload         { wait_ms? }                             page.reload({waitUntil:'load'}) then wait_ms (default 1000, 0..10000)
//   wait           { ms }                                   ms 0..10000
//
// Target forms (accepted both as a nested `target` and as step-level fields):
//   { "selector": "<css>" }   -> page.locator(selector).first()
//   { "text": "<visible>" }   -> page.getByText(text, { exact: false }).first()
//   { "role": "<role>", "name"?: "<name>" } -> page.getByRole(role, name ? { name } : undefined).first()
//   { "test_id": "<id>" }     -> page.getByTestId(id).first()   (testId is accepted as an alias)
//   A bare string target is treated as a CSS selector. For expect_text, `text` is the
//   expected text (not a target), so a text target must be written as {"text": "..."}.
//
// Behaviour:
//   * Opens <url> in headless Chromium (same executable discovery/args as console-check.mjs)
//     with the requested viewport (default 1280x800), waits `load` + 800ms.
//   * Never navigates to any other URL: only the given <url> and `reload` of that page.
//   * Collects pageerror / console.error / failed requests across the whole session
//     (same objects/limits as console-check.mjs; not deduped).
//   * Step screenshots go to <out-dir>/<name>.png; unless plan.screenshot === false a
//     final screenshot <out-dir>/final.png is appended with step:-1.
//   * Prints exactly one line of JSON to stdout and ALWAYS exits 0 (callers read JSON).
//
// Result shape (page loaded):
//   {
//     "ok": boolean,                 // page loaded && pageErrors empty && every executed step ok && every screenshot ok
//     "url": string,
//     "title": string,               // title captured after the initial load, <= 300 chars
//     "durationMs": number,
//     "pageErrors": string[],        // each <= 500 chars (fatal)
//     "consoleErrors": string[],     // each <= 500 chars (non-fatal)
//     "failedRequests": [{url,status,method,resourceType,error?}],
//     "steps": [{index,action,ok,error?}],          // index = 0-based plan step index; stops at first failure
//     "screenshots": [{path,step,ok,error?}]        // step = 0-based step index, -1 = final screenshot
//   }
//   A failed screenshot inside a `screenshot` step is recorded in both steps[] and
//   screenshots[], stops the step loop, and still prints the full shape.
//
// Hard-failure shape (missing/invalid args, unreadable/invalid plan, browser
// unavailable, navigation failed, main document HTTP >= 400, cannot prepare out-dir):
//   {"ok":false,"url":"...","error":"...","durationMs":number}
//   (compact form, same convention as console-check.mjs / check.mjs).
//
// Watchdog: HH_HARD_TIMEOUT_MS (default 100000) emits the compact hard-failure shape
// and exits 0 if the run hangs, mirroring console-check.mjs.

import { existsSync, mkdirSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { chromium } from 'playwright-core'

const MAX_TEXT = 500
const MAX_URL = 300
const MAX_TITLE = 300
const MAX_STEPS = 20
const MAX_NAME_LEN = 40
const INITIAL_WAIT_MS = 800
const NAV_TIMEOUT_MS = 20000
const LAUNCH_TIMEOUT_MS = 30000
const SCREENSHOT_TIMEOUT_MS = 30000
const DEFAULT_WIDTH = 1280
const DEFAULT_HEIGHT = 800
const MIN_DIM = 200
const MAX_DIM = 4096
const DEFAULT_TIMEOUT_MS = 5000
const MAX_TIMEOUT_MS = 15000
const MAX_WAIT_MS = 10000
const DEFAULT_RELOAD_WAIT_MS = 1000
const POLL_INTERVAL_MS = 100

const ACTIONS = new Set([
  'click',
  'fill',
  'type',
  'press',
  'wait_for',
  'expect_text',
  'expect_visible',
  'expect_value',
  'expect_storage',
  'screenshot',
  'reload',
  'wait',
])
const TARGET_KEYS = ['selector', 'text', 'role', 'name', 'test_id', 'testId']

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

// Error summary used for step/screenshot entries: message only (no JS stack noise),
// truncated. Non-Error throws are stringified.
function errorText(error) {
  if (error instanceof Error) return truncate(error.message || String(error), MAX_TEXT)
  return truncate(error, MAX_TEXT)
}

function parseIntArg(raw, fallback, min, max) {
  const n = Number.parseInt(String(raw), 10)
  if (!Number.isFinite(n) || n < min || n > max) return fallback
  return n
}

function isPlainObject(value) {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function isNonEmptyString(value) {
  return typeof value === 'string' && value.trim().length > 0
}

function isIntInRange(value, min, max) {
  return typeof value === 'number' && Number.isInteger(value) && value >= min && value <= max
}

function delay(ms) {
  return new Promise((resolveDelay) => setTimeout(resolveDelay, ms))
}

function sanitizeName(raw, fallback) {
  if (typeof raw !== 'string') return fallback
  if (raw.trim().length === 0) return fallback
  const cleaned = raw.replace(/[^a-zA-Z0-9_-]/g, '-').slice(0, MAX_NAME_LEN)
  // Names with no ASCII alphanumerics (e.g. purely non-Latin text) would collapse to
  // dashes and collide with each other; use the index-based default instead.
  if (!/[a-zA-Z0-9]/.test(cleaned)) return fallback
  return cleaned
}

// Keep screenshot file names unique within one run (and never let a step overwrite
// final.png when the final screenshot is enabled).
function uniqueShotName(base, index, used) {
  let name = base
  let attempt = 0
  while (used.has(name)) {
    attempt += 1
    const suffix = attempt === 1 ? `-${index}` : `-${index}-${attempt}`
    name = `${base.slice(0, Math.max(1, MAX_NAME_LEN - suffix.length))}${suffix}`
  }
  used.add(name)
  return name
}

function parseArgs(argv) {
  const out = { url: '', planPath: '', outDir: '', width: DEFAULT_WIDTH, height: DEFAULT_HEIGHT }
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
    if (arg.startsWith('--')) continue // unknown flags are tolerated (like console-check)
    positional.push(arg)
  }
  out.url = positional[0] || ''
  out.planPath = positional[1] || ''
  out.outDir = positional[2] || ''
  return out
}

// ---------------------------------------------------------------------------
// Target parsing
// ---------------------------------------------------------------------------

function parseTargetObject(raw) {
  if (!isPlainObject(raw)) {
    return { error: 'target must be an object with selector | text | role (+name) | test_id, or a CSS selector string' }
  }
  for (const key of Object.keys(raw)) {
    if (!TARGET_KEYS.includes(key)) return { error: `unknown target field: ${truncate(key, 40)}` }
  }
  if (raw.test_id !== undefined && raw.testId !== undefined) {
    return { error: 'target: use either test_id or testId, not both' }
  }
  const kinds = []
  if (raw.selector !== undefined) kinds.push('selector')
  if (raw.text !== undefined) kinds.push('text')
  if (raw.role !== undefined) kinds.push('role')
  if (raw.test_id !== undefined || raw.testId !== undefined) kinds.push('test_id')
  if (kinds.length !== 1) {
    return { error: 'target must specify exactly one of selector, text, role, test_id' }
  }
  const kind = kinds[0]
  if (kind === 'selector') {
    if (!isNonEmptyString(raw.selector)) return { error: 'target.selector must be a non-empty string' }
    if (raw.name !== undefined) return { error: 'target.name is only allowed together with target.role' }
    return { target: { kind: 'selector', selector: raw.selector } }
  }
  if (kind === 'text') {
    if (!isNonEmptyString(raw.text)) return { error: 'target.text must be a non-empty string' }
    if (raw.name !== undefined) return { error: 'target.name is only allowed together with target.role' }
    return { target: { kind: 'text', text: raw.text } }
  }
  if (kind === 'test_id') {
    const id = raw.test_id !== undefined ? raw.test_id : raw.testId
    if (!isNonEmptyString(id)) return { error: 'target.test_id must be a non-empty string' }
    if (raw.name !== undefined) return { error: 'target.name is only allowed together with target.role' }
    return { target: { kind: 'test_id', test_id: id } }
  }
  if (!isNonEmptyString(raw.role)) return { error: 'target.role must be a non-empty string' }
  if (raw.name !== undefined && !isNonEmptyString(raw.name)) {
    return { error: 'target.name must be a non-empty string' }
  }
  const target = { kind: 'role', role: raw.role }
  if (raw.name !== undefined) target.name = raw.name
  return { target }
}

// Resolve a step's target from (in priority order): nested `target`, or step-level
// selector/test_id/role/name (+text when allowFlatText). Returns {target: null} when
// the step has no target at all.
function parseTargetSpec(step, allowFlatText) {
  const flatKeys = ['selector', 'test_id', 'testId', 'role']
  if (allowFlatText) flatKeys.push('text')
  const flatPresent = flatKeys.filter((key) => step[key] !== undefined)
  const hasFlatName = step.name !== undefined

  if (step.target !== undefined) {
    if (flatPresent.length > 0) {
      return { error: 'ambiguous target: use either target or step-level selector/text/role/test_id, not both' }
    }
    let parsed
    if (typeof step.target === 'string') {
      if (step.target.trim().length === 0) return { error: 'target must be a non-empty CSS selector string' }
      parsed = { target: { kind: 'selector', selector: step.target } }
    } else {
      parsed = parseTargetObject(step.target)
      if (parsed.error) return parsed
    }
    if (hasFlatName) {
      if (parsed.target.kind !== 'role') return { error: 'name is only allowed together with a role target' }
      if (parsed.target.name !== undefined) {
        return { error: 'ambiguous target: name specified both inside target and on the step' }
      }
      if (!isNonEmptyString(step.name)) return { error: 'name must be a non-empty string' }
      return { target: { kind: 'role', role: parsed.target.role, name: step.name } }
    }
    return parsed
  }

  if (flatPresent.length === 0) {
    if (hasFlatName) return { error: 'name requires role' }
    return { target: null }
  }
  if (flatPresent.length > 1) {
    return { error: `ambiguous target: step specifies multiple target fields (${flatPresent.join(', ')})` }
  }
  const obj = {}
  obj[flatPresent[0]] = step[flatPresent[0]]
  if (hasFlatName) {
    if (obj.role === undefined) return { error: 'name requires role' }
    obj.name = step.name
  }
  return parseTargetObject(obj)
}

// ---------------------------------------------------------------------------
// Plan validation (strict, before the browser is opened)
// ---------------------------------------------------------------------------

function parseTimeoutMs(step) {
  if (step.timeout_ms === undefined) return { timeoutMs: DEFAULT_TIMEOUT_MS }
  // 0 is accepted but bounded to 1ms so Playwright never waits forever.
  if (typeof step.timeout_ms !== 'number' || !Number.isInteger(step.timeout_ms) || step.timeout_ms < 0 || step.timeout_ms > MAX_TIMEOUT_MS) {
    return { error: `timeout_ms must be an integer between 0 and ${MAX_TIMEOUT_MS}` }
  }
  return { timeoutMs: Math.max(1, step.timeout_ms) }
}

function validateStep(rawStep, index, planFullPage) {
  if (!isPlainObject(rawStep)) return { error: 'step must be an object' }
  const action = rawStep.action
  if (typeof action !== 'string' || !ACTIONS.has(action)) {
    return { error: `unsupported action: ${truncate(action, 60)}` }
  }
  const base = { index, action }
  const requireTarget = (allowFlatText) => {
    const parsed = parseTargetSpec(rawStep, allowFlatText)
    if (parsed.error) return parsed
    if (!parsed.target) return { error: `${action} requires a target` }
    return parsed
  }

  if (action === 'click') {
    const target = requireTarget(true)
    if (target.error) return target
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    return { step: { ...base, target: target.target, timeoutMs: timeout.timeoutMs } }
  }

  if (action === 'fill' || action === 'type') {
    const target = requireTarget(true)
    if (target.error) return target
    if (typeof rawStep.value !== 'string') return { error: `${action} requires a string "value"` }
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    return { step: { ...base, target: target.target, value: rawStep.value, timeoutMs: timeout.timeoutMs } }
  }

  if (action === 'press') {
    if (!isNonEmptyString(rawStep.key)) return { error: 'press requires a non-empty string "key"' }
    const parsed = parseTargetSpec(rawStep, true)
    if (parsed.error) return parsed
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    const step = { ...base, key: rawStep.key, timeoutMs: timeout.timeoutMs }
    if (parsed.target) step.target = parsed.target
    return { step }
  }

  if (action === 'wait_for') {
    const hasMs = rawStep.ms !== undefined
    const parsed = parseTargetSpec(rawStep, true)
    if (parsed.error) return parsed
    const hasTarget = parsed.target !== null
    if (hasMs && hasTarget) return { error: 'wait_for accepts either a target or "ms", not both' }
    if (!hasMs && !hasTarget) return { error: 'wait_for requires a target or "ms"' }
    if (hasMs) {
      if (!isIntInRange(rawStep.ms, 0, MAX_WAIT_MS)) {
        return { error: `wait_for "ms" must be an integer between 0 and ${MAX_WAIT_MS}` }
      }
      return { step: { ...base, ms: rawStep.ms } }
    }
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    return { step: { ...base, target: parsed.target, timeoutMs: timeout.timeoutMs } }
  }

  if (action === 'expect_text') {
    if (!isNonEmptyString(rawStep.text)) return { error: 'expect_text requires a non-empty string "text"' }
    if (rawStep.exact !== undefined && typeof rawStep.exact !== 'boolean') {
      return { error: 'expect_text "exact" must be a boolean' }
    }
    // For expect_text, `text` is the expected value; a text target must be nested.
    const parsed = parseTargetSpec(rawStep, false)
    if (parsed.error) return parsed
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    const step = { ...base, text: rawStep.text, exact: rawStep.exact === true, timeoutMs: timeout.timeoutMs }
    if (parsed.target) step.target = parsed.target
    return { step }
  }

  if (action === 'expect_visible') {
    const target = requireTarget(true)
    if (target.error) return target
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    return { step: { ...base, target: target.target, timeoutMs: timeout.timeoutMs } }
  }

  if (action === 'expect_value') {
    const target = requireTarget(true)
    if (target.error) return target
    if (typeof rawStep.value !== 'string') return { error: 'expect_value requires a string "value"' }
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    return { step: { ...base, target: target.target, value: rawStep.value, timeoutMs: timeout.timeoutMs } }
  }

  if (action === 'expect_storage') {
    if (!isNonEmptyString(rawStep.key)) return { error: 'expect_storage requires a non-empty string "key"' }
    if (rawStep.contains !== undefined && typeof rawStep.contains !== 'string') {
      return { error: 'expect_storage "contains" must be a string' }
    }
    const timeout = parseTimeoutMs(rawStep)
    if (timeout.error) return timeout
    const step = { ...base, key: rawStep.key, timeoutMs: timeout.timeoutMs }
    if (rawStep.contains !== undefined) step.contains = rawStep.contains
    return { step }
  }

  if (action === 'screenshot') {
    if (rawStep.name !== undefined && typeof rawStep.name !== 'string') {
      return { error: 'screenshot "name" must be a string' }
    }
    if (rawStep.full_page !== undefined && typeof rawStep.full_page !== 'boolean') {
      return { error: 'screenshot "full_page" must be a boolean' }
    }
    const name = sanitizeName(rawStep.name, `step-${index}`)
    const fullPage = rawStep.full_page !== undefined ? rawStep.full_page === true : planFullPage === true
    return { step: { ...base, name, fullPage } }
  }

  if (action === 'reload') {
    if (rawStep.wait_ms !== undefined && !isIntInRange(rawStep.wait_ms, 0, MAX_WAIT_MS)) {
      return { error: `reload "wait_ms" must be an integer between 0 and ${MAX_WAIT_MS}` }
    }
    const waitMs = rawStep.wait_ms !== undefined ? rawStep.wait_ms : DEFAULT_RELOAD_WAIT_MS
    return { step: { ...base, waitMs } }
  }

  if (action === 'wait') {
    if (!isIntInRange(rawStep.ms, 0, MAX_WAIT_MS)) {
      return { error: `wait requires "ms" as an integer between 0 and ${MAX_WAIT_MS}` }
    }
    return { step: { ...base, ms: rawStep.ms } }
  }

  return { error: `unsupported action: ${truncate(action, 60)}` }
}

function validatePlan(raw) {
  if (!isPlainObject(raw)) return { error: 'plan must be a JSON object' }
  if (!Array.isArray(raw.steps)) return { error: 'plan.steps must be an array' }
  if (raw.steps.length > MAX_STEPS) {
    return { error: `too many steps: ${raw.steps.length} (max ${MAX_STEPS})` }
  }
  if (raw.screenshot !== undefined && typeof raw.screenshot !== 'boolean') {
    return { error: 'plan.screenshot must be a boolean' }
  }
  if (raw.full_page !== undefined && typeof raw.full_page !== 'boolean') {
    return { error: 'plan.full_page must be a boolean' }
  }
  const fullPage = raw.full_page === true
  const steps = []
  for (let i = 0; i < raw.steps.length; i += 1) {
    const parsed = validateStep(raw.steps[i], i, fullPage)
    if (parsed.error) return { error: `invalid step ${i}: ${parsed.error}` }
    steps.push(parsed.step)
  }
  // Assign unique, safe file names: 'final' is reserved for the automatic final
  // screenshot; duplicate step names get a -<index> suffix.
  const usedNames = new Set(raw.screenshot !== false ? ['final'] : [])
  for (const step of steps) {
    if (step.action === 'screenshot') step.name = uniqueShotName(step.name, step.index, usedNames)
  }
  return { plan: { steps, screenshot: raw.screenshot !== false, fullPage } }
}

// ---------------------------------------------------------------------------
// Diagnostics (same shape/semantics as console-check.mjs)
// ---------------------------------------------------------------------------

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
  page.on('requestfailed', (request) => {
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
  })
}

// ---------------------------------------------------------------------------
// Actions
// ---------------------------------------------------------------------------

function resolveLocator(page, target) {
  if (target.kind === 'selector') return page.locator(target.selector).first()
  if (target.kind === 'test_id') return page.getByTestId(target.test_id).first()
  if (target.kind === 'text') return page.getByText(target.text, { exact: false }).first()
  if (target.kind === 'role') {
    return page.getByRole(target.role, target.name ? { name: target.name } : undefined).first()
  }
  throw new Error(`unsupported target kind: ${target.kind}`)
}

async function runExpectText(page, step) {
  const deadline = Date.now() + step.timeoutMs
  let locator = page.locator('body')
  if (step.target) {
    locator = resolveLocator(page, step.target)
    try {
      await locator.waitFor({ state: 'attached', timeout: Math.max(1, deadline - Date.now()) })
    } catch (waitError) {
      throw new Error(`expected text target not found: ${errorText(waitError)}`)
    }
  }
  const expected = step.text.trim()
  let lastText = null
  let lastReadError = null
  for (;;) {
    try {
      const actual = await locator.innerText({ timeout: Math.max(1, deadline - Date.now()) })
      lastText = actual.trim()
      lastReadError = null
      const matched = step.exact ? lastText === expected : lastText.includes(expected)
      if (matched) return
    } catch (readError) {
      lastReadError = readError
    }
    if (Date.now() >= deadline) {
      // Prefer the last text actually observed (actionable mismatch) over a
      // Playwright timeout caused by the remaining-time budget shrinking to 1ms.
      if (lastText !== null) {
        throw new Error(
          `expected text ${step.exact ? '(exact) ' : ''}${JSON.stringify(step.text)} not found; actual: ${JSON.stringify(truncate(lastText, 200))}`,
        )
      }
      throw new Error(
        `expected text ${JSON.stringify(step.text)} not found; could not read innerText: ${errorText(lastReadError || 'unknown error')}`,
      )
    }
    await delay(Math.min(POLL_INTERVAL_MS, Math.max(0, deadline - Date.now())))
  }
}

async function runExpectValue(page, step) {
  const deadline = Date.now() + step.timeoutMs
  const locator = resolveLocator(page, step.target)
  let lastActual = null
  let everRead = false
  let lastError = null
  for (;;) {
    try {
      const actual = await locator.inputValue({ timeout: Math.max(1, deadline - Date.now()) })
      everRead = true
      lastActual = actual
      lastError = null
      if (actual === step.value) return
    } catch (error) {
      lastError = error
    }
    if (Date.now() >= deadline) {
      if (everRead) {
        throw new Error(
          `expected value ${JSON.stringify(step.value)}, actual: ${JSON.stringify(truncate(lastActual, 200))}`,
        )
      }
      throw lastError || new Error(`expected value ${JSON.stringify(step.value)} not found`)
    }
    await delay(Math.min(POLL_INTERVAL_MS, Math.max(0, deadline - Date.now())))
  }
}

async function runExpectStorage(page, step) {
  const deadline = Date.now() + step.timeoutMs
  let lastError = ''
  for (;;) {
    let actual = null
    let readable = false
    try {
      actual = await page.evaluate((storageKey) => window.localStorage.getItem(storageKey), step.key)
      readable = true
      lastError = ''
    } catch (error) {
      lastError = errorText(error)
    }
    if (readable) {
      const exists = actual !== null && actual !== undefined
      const matched = step.contains !== undefined ? exists && String(actual).includes(step.contains) : exists
      if (matched) return
      if (Date.now() >= deadline) {
        if (!exists) throw new Error(`localStorage item ${JSON.stringify(step.key)} is missing`)
        throw new Error(
          `localStorage item ${JSON.stringify(step.key)} does not contain ${JSON.stringify(step.contains)}; actual: ${JSON.stringify(truncate(String(actual), 200))}`,
        )
      }
    } else if (Date.now() >= deadline) {
      throw new Error(`expect_storage failed: ${lastError || 'localStorage is not readable'}`)
    }
    await delay(Math.min(POLL_INTERVAL_MS, Math.max(0, deadline - Date.now())))
  }
}

async function executeStep(page, step, outDir, result) {
  switch (step.action) {
    case 'click': {
      await resolveLocator(page, step.target).click({ timeout: step.timeoutMs })
      return
    }
    case 'fill': {
      await resolveLocator(page, step.target).fill(step.value, { timeout: step.timeoutMs })
      return
    }
    case 'type': {
      // pressSequentially focuses the element and appends without clearing it.
      await resolveLocator(page, step.target).pressSequentially(step.value, { timeout: step.timeoutMs })
      return
    }
    case 'press': {
      if (step.target) {
        await resolveLocator(page, step.target).press(step.key, { timeout: step.timeoutMs })
      } else {
        await page.keyboard.press(step.key)
      }
      return
    }
    case 'wait_for': {
      if (step.ms !== undefined) {
        await page.waitForTimeout(step.ms)
      } else {
        await resolveLocator(page, step.target).waitFor({ state: 'visible', timeout: step.timeoutMs })
      }
      return
    }
    case 'expect_text': {
      await runExpectText(page, step)
      return
    }
    case 'expect_visible': {
      await resolveLocator(page, step.target).waitFor({ state: 'visible', timeout: step.timeoutMs })
      return
    }
    case 'expect_value': {
      await runExpectValue(page, step)
      return
    }
    case 'expect_storage': {
      await runExpectStorage(page, step)
      return
    }
    case 'screenshot': {
      const shotPath = resolve(outDir, `${step.name}.png`)
      let failure = ''
      try {
        await page.screenshot({
          path: shotPath,
          type: 'png',
          fullPage: step.fullPage === true,
          timeout: SCREENSHOT_TIMEOUT_MS,
        })
      } catch (screenshotError) {
        failure = errorText(screenshotError)
      }
      if (failure) {
        result.screenshots.push({ path: shotPath, step: step.index, ok: false, error: failure })
        throw new Error(failure)
      }
      result.screenshots.push({ path: shotPath, step: step.index, ok: true })
      return
    }
    case 'reload': {
      let response = null
      try {
        response = await page.reload({ waitUntil: 'load', timeout: NAV_TIMEOUT_MS })
      } catch (reloadError) {
        throw new Error(`reload failed: ${errorText(reloadError)}`)
      }
      const status = response ? response.status() : null
      if (status !== null && status >= 400) {
        throw new Error(`reload: main document returned HTTP ${status}`)
      }
      if (step.waitMs > 0) await page.waitForTimeout(step.waitMs)
      return
    }
    case 'wait': {
      await page.waitForTimeout(step.ms)
      return
    }
    default:
      throw new Error(`unsupported action: ${step.action}`)
  }
}

// ---------------------------------------------------------------------------
// Runner
// ---------------------------------------------------------------------------

function printResult(result) {
  // Single line JSON on stdout; nothing else is ever written to stdout.
  // Hard failures carry an `error` and use the compact shape; the full shape with
  // steps/screenshots is only emitted for a page that actually loaded.
  const output = result.error
    ? { ok: false, url: result.url || '', error: result.error, durationMs: result.durationMs || 0 }
    : result
  process.stdout.write(`${JSON.stringify(output)}\n`)
}

async function runInteract(args) {
  const result = {
    ok: false,
    url: args.url,
    title: '',
    durationMs: 0,
    pageErrors: [],
    consoleErrors: [],
    failedRequests: [],
    steps: [],
    screenshots: [],
  }
  const startedAt = Date.now()
  let browser = null
  try {
    if (!args.url) {
      result.error = 'missing <url> argument'
      return result
    }
    if (!args.planPath) {
      result.error = 'missing <plan.json> argument'
      return result
    }
    if (!args.outDir) {
      result.error = 'missing <out-dir> argument'
      return result
    }
    try {
      // eslint-disable-next-line no-new
      new URL(args.url)
    } catch {
      result.error = `invalid URL: ${truncate(args.url, 200)}`
      return result
    }
    const outDir = resolve(args.outDir)

    let planRaw
    try {
      planRaw = readFileSync(args.planPath, 'utf8')
    } catch (readError) {
      result.error = `cannot read plan file: ${truncate(readError)}`
      return result
    }
    let parsedPlan
    try {
      parsedPlan = JSON.parse(planRaw)
    } catch (parseError) {
      result.error = `invalid plan JSON: ${truncate(parseError)}`
      return result
    }
    const validated = validatePlan(parsedPlan)
    if (validated.error) {
      result.error = `invalid plan: ${validated.error}`
      return result
    }
    const plan = validated.plan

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

    const context = await browser.newContext({
      viewport: { width: args.width, height: args.height },
      deviceScaleFactor: 1,
      locale: 'zh-CN',
      timezoneId: 'Asia/Shanghai',
    })
    const page = await context.newPage()
    attachDiagnostics(page, result)

    let mainStatus = null
    try {
      const response = await page.goto(args.url, { waitUntil: 'load', timeout: NAV_TIMEOUT_MS })
      if (response) mainStatus = response.status()
    } catch (navigationError) {
      result.error = `navigation failed: ${truncate(navigationError)}`
      return result
    }
    if (mainStatus !== null && mainStatus >= 400) {
      result.error = `main document returned HTTP ${mainStatus}`
      return result
    }

    // Let the first render settle before the first step runs.
    try {
      await page.waitForTimeout(INITIAL_WAIT_MS)
    } catch {
      /* ignore */
    }
    try {
      result.title = truncate(await page.title(), MAX_TITLE)
    } catch {
      /* ignore */
    }

    for (const step of plan.steps) {
      try {
        await executeStep(page, step, outDir, result)
        result.steps.push({ index: step.index, action: step.action, ok: true })
      } catch (stepError) {
        // Stop at the first failed step; later steps are not executed.
        result.steps.push({
          index: step.index,
          action: step.action,
          ok: false,
          error: errorText(stepError),
        })
        break
      }
    }

    if (plan.screenshot) {
      const finalPath = resolve(outDir, 'final.png')
      let failure = ''
      try {
        await page.screenshot({
          path: finalPath,
          type: 'png',
          fullPage: plan.fullPage === true,
          timeout: SCREENSHOT_TIMEOUT_MS,
        })
      } catch (finalShotError) {
        failure = errorText(finalShotError)
      }
      if (failure) result.screenshots.push({ path: finalPath, step: -1, ok: false, error: failure })
      else result.screenshots.push({ path: finalPath, step: -1, ok: true })
    }

    // Reaching this point means the page loaded; ok additionally requires a clean
    // pageerror list and every executed step / screenshot to have succeeded.
    result.ok =
      result.pageErrors.length === 0 &&
      result.steps.every((step) => step.ok === true) &&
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
runInteract(args)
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
