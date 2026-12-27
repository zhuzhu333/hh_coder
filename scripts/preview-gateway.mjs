#!/usr/bin/env node
/**
 * HH Coder local preview gateway.
 *
 * Cloudflare Tunnel sends `*.demo.example.com` here; the gateway resolves the subdomain
 * label (appId or templateId) through the loopback-only backend endpoint
 * `GET /api/hh/internal/preview-target/{id}` and streams the request to
 * `http://127.0.0.1:{hostPort}` (the per-app Vite container port). It never accepts an
 * upstream address from the client and never proxies to anything but 127.0.0.1.
 *
 * Environment:
 *   HH_PREVIEW_GATEWAY_HOST          listen host (default 127.0.0.1)
 *   HH_PREVIEW_GATEWAY_PORT          listen port (default 8080)
 *   HH_BACKEND_ORIGIN                backend origin (default http://127.0.0.1:9090)
 *   HH_PREVIEW_GATEWAY_DOMAIN        preview base domain, required (e.g. demo.example.com)
 *   HH_PREVIEW_GATEWAY_TOKEN         shared token with the backend, required
 *   HH_PREVIEW_GATEWAY_CACHE_TTL_MS  target cache TTL (default 15000, 10-30s recommended)
 *   HH_PREVIEW_GATEWAY_LOOKUP_TIMEOUT_MS  backend lookup timeout (default 3000)
 *   HH_PREVIEW_GATEWAY_PLATFORM_LABEL  reserved label for the platform frontend (optional, e.g. console)
 *   HH_PREVIEW_GATEWAY_PLATFORM_PORT   platform frontend loopback port (default 3000)
 *
 * Usage: node scripts/preview-gateway.mjs
 */
import http from 'node:http'
import path from 'node:path'
import { fileURLToPath, pathToFileURL } from 'node:url'

const DEFAULT_HOST = '127.0.0.1'
const DEFAULT_PORT = 8080
const DEFAULT_BACKEND_ORIGIN = 'http://127.0.0.1:9090'
const DEFAULT_CACHE_TTL_MS = 15_000
const DEFAULT_LOOKUP_TIMEOUT_MS = 3_000
const DEFAULT_PLATFORM_PORT = 3000
const MAX_LOOKUP_TIMEOUT_MS = 30_000
const MAX_CACHE_TTL_MS = 60_000
const SAFE_LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/
const SAFE_DOMAIN = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$/
const HOP_BY_HOP = new Set([
  'connection',
  'keep-alive',
  'proxy-authenticate',
  'proxy-authorization',
  'te',
  'trailer',
  'trailers',
  'transfer-encoding',
  'upgrade',
])

function parseInteger(raw, fallback, name, min, max) {
  const text = raw === undefined || raw === null ? '' : String(raw).trim()
  if (!text) {
    return fallback
  }
  if (!/^\d+$/.test(text)) {
    throw new Error(`${name} 必须是整数`)
  }
  const value = Number(text)
  if (!Number.isSafeInteger(value) || value < min || value > max) {
    throw new Error(`${name} 必须在 ${min}-${max} 之间`)
  }
  return value
}

function normalizeDomain(raw) {
  let domain = String(raw ?? '').trim().toLowerCase()
  domain = domain.replace(/^\*\./, '').replace(/\.$/, '')
  if (!domain) {
    throw new Error('HH_PREVIEW_GATEWAY_DOMAIN 不能为空（例如 demo.example.com）')
  }
  if (!SAFE_DOMAIN.test(domain)) {
    throw new Error('HH_PREVIEW_GATEWAY_DOMAIN 不是合法的域名')
  }
  return domain
}

function normalizeBackendOrigin(raw) {
  const text = String(raw ?? '').trim().replace(/\/+$/, '')
  if (!text) {
    throw new Error('HH_BACKEND_ORIGIN 不能为空')
  }
  let parsed
  try {
    parsed = new URL(text)
  } catch {
    throw new Error('HH_BACKEND_ORIGIN 不是合法的 http(s) 地址')
  }
  if ((parsed.protocol !== 'http:' && parsed.protocol !== 'https:') || parsed.search || parsed.hash) {
    throw new Error('HH_BACKEND_ORIGIN 只支持不带查询参数的 http(s) 地址')
  }
  return parsed.origin
}

/**
 * Parse gateway environment configuration. Throws a readable Error when invalid.
 */
export function parseGatewayConfig(env = process.env) {
  const host = String(env.HH_PREVIEW_GATEWAY_HOST ?? '').trim() || DEFAULT_HOST
  const port = parseInteger(env.HH_PREVIEW_GATEWAY_PORT, DEFAULT_PORT, 'HH_PREVIEW_GATEWAY_PORT', 1, 65535)
  const backendOrigin = normalizeBackendOrigin(env.HH_BACKEND_ORIGIN ?? DEFAULT_BACKEND_ORIGIN)
  const domain = normalizeDomain(env.HH_PREVIEW_GATEWAY_DOMAIN)
  const token = String(env.HH_PREVIEW_GATEWAY_TOKEN ?? '').trim()
  if (!token) {
    throw new Error('HH_PREVIEW_GATEWAY_TOKEN 不能为空，且必须与后端 HH_APP_PREVIEW_GATEWAY_TOKEN 一致')
  }
  const cacheTtlMs = parseInteger(env.HH_PREVIEW_GATEWAY_CACHE_TTL_MS, DEFAULT_CACHE_TTL_MS,
    'HH_PREVIEW_GATEWAY_CACHE_TTL_MS', 1000, MAX_CACHE_TTL_MS)
  const lookupTimeoutMs = parseInteger(env.HH_PREVIEW_GATEWAY_LOOKUP_TIMEOUT_MS, DEFAULT_LOOKUP_TIMEOUT_MS,
    'HH_PREVIEW_GATEWAY_LOOKUP_TIMEOUT_MS', 500, MAX_LOOKUP_TIMEOUT_MS)
  const platformLabel = String(env.HH_PREVIEW_GATEWAY_PLATFORM_LABEL ?? '').trim().toLowerCase()
  if (platformLabel && !SAFE_LABEL.test(platformLabel)) {
    throw new Error('HH_PREVIEW_GATEWAY_PLATFORM_LABEL 不是合法的子域名标签')
  }
  const platformPort = parseInteger(env.HH_PREVIEW_GATEWAY_PLATFORM_PORT, DEFAULT_PLATFORM_PORT,
    'HH_PREVIEW_GATEWAY_PLATFORM_PORT', 1, 65535)
  return { host, port, backendOrigin, domain, token, cacheTtlMs, lookupTimeoutMs, platformLabel, platformPort }
}

/**
 * Extract the preview id from a Host header (`{id}.{domain}`) or return null.
 * Only a single DNS label right below the configured domain is accepted.
 */
export function parsePreviewHost(hostHeader, domain) {
  if (!hostHeader || !domain) {
    return null
  }
  let host = String(hostHeader).trim().toLowerCase()
  if (host.startsWith('[')) {
    return null
  }
  const colon = host.lastIndexOf(':')
  if (colon > 0) {
    const port = host.slice(colon + 1)
    if (!/^\d{1,5}$/.test(port)) {
      return null
    }
    host = host.slice(0, colon)
  }
  host = host.replace(/\.$/, '')
  const suffix = `.${domain.toLowerCase()}`
  if (!host.endsWith(suffix)) {
    return null
  }
  const label = host.slice(0, -suffix.length)
  return SAFE_LABEL.test(label) ? label : null
}

function safePathname(rawUrl) {
  const text = typeof rawUrl === 'string' ? rawUrl : '/'
  const index = text.indexOf('?')
  return index >= 0 ? text.slice(0, index) : text
}

function sendJson(res, statusCode, body, extraHeaders = {}) {
  const payload = JSON.stringify(body)
  const headers = {
    'content-type': 'application/json; charset=utf-8',
    'cache-control': 'no-store',
    'content-length': String(Buffer.byteLength(payload)),
    ...extraHeaders,
  }
  res.writeHead(statusCode, headers)
  res.end(payload)
}

function buildUpstreamHeaders(req) {
  const headers = {}
  for (const [key, value] of Object.entries(req.headers)) {
    const lower = key.toLowerCase()
    if (HOP_BY_HOP.has(lower)) {
      continue
    }
    headers[lower] = value
  }
  // Preserve the public host so dev servers / apps see the origin the browser used.
  if (req.headers.host) {
    headers.host = req.headers.host
  }
  return headers
}

function stripHopByHop(headers) {
  const connectionTokens = String(headers.connection ?? '')
    .split(',')
    .map((token) => token.trim().toLowerCase())
    .filter(Boolean)
  const out = {}
  for (const [key, value] of Object.entries(headers)) {
    const lower = key.toLowerCase()
    if (HOP_BY_HOP.has(lower) || connectionTokens.includes(lower)) {
      continue
    }
    out[key] = value
  }
  return out
}

function createLogger(logger) {
  const write = (level, message, fields) => {
    const line = `[preview-gateway] ${level} ${message}${fields ? ` ${JSON.stringify(fields)}` : ''}`
    if (level === 'error' && typeof logger.error === 'function') {
      logger.error(line)
    } else if (level === 'warn' && typeof logger.warn === 'function') {
      logger.warn(line)
    } else if (typeof logger.log === 'function') {
      logger.log(line)
    }
  }
  return {
    info: (message, fields) => write('info', message, fields),
    warn: (message, fields) => write('warn', message, fields),
    error: (message, fields) => write('error', message, fields),
  }
}

/**
 * Resolver for appId/templateId -> loopback preview port, with a short TTL cache and
 * in-flight de-duplication so concurrent static asset requests share one backend lookup.
 */
function createTargetResolver({ backendOrigin, token, cacheTtlMs, lookupTimeoutMs, log, fetchImpl = fetch }) {
  const cache = new Map()
  const inFlight = new Map()

  async function lookup(id) {
    const controller = new AbortController()
    const timer = setTimeout(() => controller.abort(), lookupTimeoutMs)
    try {
      const response = await fetchImpl(
        `${backendOrigin}/api/hh/internal/preview-target/${encodeURIComponent(id)}`,
        {
          method: 'GET',
          headers: {
            accept: 'application/json',
            'x-hh-preview-gateway-token': token,
          },
          redirect: 'error',
          signal: controller.signal,
        },
      )
      if (response.status === 404) {
        await discardBody(response)
        cache.delete(id)
        return { kind: 'not-found' }
      }
      if (response.status === 401 || response.status === 403) {
        await discardBody(response)
        cache.delete(id)
        log.error('backend rejected the gateway token or caller', { id, status: response.status })
        return { kind: 'error', statusCode: 502 }
      }
      if (!response.ok) {
        await discardBody(response)
        cache.delete(id)
        log.warn('backend target lookup failed', { id, status: response.status })
        return { kind: 'error', statusCode: 502 }
      }
      let body
      try {
        body = await response.json()
      } catch {
        log.warn('backend target lookup returned invalid json', { id })
        return { kind: 'error', statusCode: 502 }
      }
      const port = Number(body?.hostPort)
      const status = typeof body?.status === 'string' ? body.status : 'UNKNOWN'
      const targetKind = typeof body?.kind === 'string' ? body.kind : ''
      if (status !== 'RUNNING') {
        cache.delete(id)
        return { kind: 'not-ready', status, targetKind }
      }
      if (!Number.isInteger(port) || port < 1 || port > 65535) {
        cache.delete(id)
        return { kind: 'not-ready', status, targetKind }
      }
      const entry = { id, port, status, kind: targetKind, expiresAt: Date.now() + cacheTtlMs }
      cache.set(id, entry)
      return { kind: 'ok', entry }
    } catch (error) {
      cache.delete(id)
      log.warn('backend target lookup unavailable', {
        id,
        reason: error?.name === 'AbortError' ? 'timeout' : (error?.code || 'network_error'),
      })
      return { kind: 'error', statusCode: 503 }
    } finally {
      clearTimeout(timer)
    }
  }

  async function resolve(id) {
    const now = Date.now()
    const cached = cache.get(id)
    if (cached && cached.expiresAt > now) {
      return { kind: 'ok', entry: cached }
    }
    cache.delete(id)
    let pending = inFlight.get(id)
    if (!pending) {
      pending = lookup(id).finally(() => inFlight.delete(id))
      inFlight.set(id, pending)
    }
    return pending
  }

  function invalidate(id) {
    cache.delete(id)
  }

  return { resolve, invalidate }
}

async function discardBody(response) {
  try {
    await response.body?.cancel()
  } catch {
    // best effort: the connection is dropped when the body cannot be drained
  }
}

/**
 * Create the preview gateway HTTP server. Caller is responsible for `listen`/`close`.
 */
export function createPreviewGateway(options) {
  const {
    host = DEFAULT_HOST,
    port = DEFAULT_PORT,
    backendOrigin = DEFAULT_BACKEND_ORIGIN,
    domain,
    token,
    cacheTtlMs = DEFAULT_CACHE_TTL_MS,
    lookupTimeoutMs = DEFAULT_LOOKUP_TIMEOUT_MS,
    platformLabel = '',
    platformPort = DEFAULT_PLATFORM_PORT,
    logger = console,
    fetchImpl = fetch,
  } = options
  if (!domain) {
    throw new Error('domain is required')
  }
  if (!token) {
    throw new Error('token is required')
  }
  if (platformLabel && !SAFE_LABEL.test(platformLabel)) {
    throw new Error('platformLabel is invalid')
  }
  const log = createLogger(logger)
  const resolver = createTargetResolver({
    backendOrigin,
    token,
    cacheTtlMs,
    lookupTimeoutMs,
    log,
    fetchImpl,
  })

  function unavailable(req, res, id, outcome) {
    if (outcome.kind === 'not-found') {
      return sendJson(res, 404, { error: 'not_found', message: '未找到对应的应用预览' })
    }
    if (outcome.kind === 'not-ready') {
      return sendJson(res, 503, {
        error: 'preview_not_ready',
        message: '应用预览尚未就绪，请稍后重试',
        status: outcome.status,
      }, { 'retry-after': '2' })
    }
    return sendJson(res, outcome.statusCode || 503, {
      error: 'backend_unavailable',
      message: '预览服务暂时不可用，请稍后重试',
    }, { 'retry-after': '2' })
  }

  async function handleRequest(req, res) {
    if (safePathname(req.url) === '/__health') {
      if (req.method !== 'GET' && req.method !== 'HEAD') {
        return sendJson(res, 405, { error: 'method_not_allowed' }, { allow: 'GET, HEAD' })
      }
      if (req.method === 'HEAD') {
        res.writeHead(200, { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store' })
        return res.end()
      }
      return sendJson(res, 200, { status: 'ok' })
    }

    const id = parsePreviewHost(req.headers.host, domain)
    if (!id) {
      return sendJson(res, 404, { error: 'not_found', message: '未找到对应的应用预览' })
    }
    let entry
    if (platformLabel && id === platformLabel) {
      entry = { id, port: platformPort, status: 'RUNNING', kind: 'platform' }
    } else {
      const outcome = await resolver.resolve(id)
      if (outcome.kind !== 'ok') {
        if (outcome.kind === 'not-found' || outcome.kind === 'not-ready') {
          log.warn('preview request rejected', { id, reason: outcome.kind, status: outcome.status, path: safePathname(req.url) })
        }
        return unavailable(req, res, id, outcome)
      }
      entry = outcome.entry
    }

    const headers = buildUpstreamHeaders(req)
    headers.host = `127.0.0.1:${entry.port}`
    headers['x-forwarded-host'] = req.headers.host || `${id}.${domain}`
    if (req.headers['x-forwarded-proto']) {
      headers['x-forwarded-proto'] = req.headers['x-forwarded-proto']
    }

    const proxyReq = http.request({
      host: '127.0.0.1',
      port: entry.port,
      method: req.method,
      path: req.url,
      headers,
    })

    proxyReq.on('response', (upstreamRes) => {
      const responseHeaders = stripHopByHop(upstreamRes.headers)
      res.writeHead(upstreamRes.statusCode || 502, upstreamRes.statusMessage, responseHeaders)
      upstreamRes.on('error', () => {
        res.destroy()
      })
      upstreamRes.pipe(res)
    })

    proxyReq.on('error', (error) => {
      resolver.invalidate(id)
      log.warn('upstream preview request failed', {
        id,
        port: entry.port,
        reason: error?.code || 'error',
      })
      if (!res.headersSent) {
        sendJson(res, 502, {
          error: 'upstream_unavailable',
          message: '应用预览暂时无法连接，请稍后重试',
        }, { 'retry-after': '2' })
      } else {
        res.destroy()
      }
    })

    res.on('close', () => {
      if (!res.writableEnded) {
        proxyReq.destroy()
      }
    })
    req.on('error', () => proxyReq.destroy())
    req.pipe(proxyReq)
  }

  function rejectUpgrade(socket, statusCode, reason) {
    const statusText = statusCode === 404 ? 'Not Found' : statusCode === 503 ? 'Service Unavailable' : 'Bad Gateway'
    const payload = JSON.stringify({
      error: statusCode === 404 ? 'not_found' : 'upstream_unavailable',
      message: statusCode === 404 ? '未找到对应的应用预览' : '应用预览暂时无法连接，请稍后重试',
    })
    try {
      socket.write(
        `HTTP/1.1 ${statusCode} ${statusText}\r\n` +
        `Connection: close\r\n` +
        `Content-Type: application/json; charset=utf-8\r\n` +
        `Content-Length: ${Buffer.byteLength(payload)}\r\n` +
        `\r\n${payload}`,
      )
    } catch {
      // socket already gone
    }
    socket.destroy()
  }

  async function handleUpgrade(req, socket, head) {
    const id = parsePreviewHost(req.headers.host, domain)
    if (!id) {
      return rejectUpgrade(socket, 404)
    }
    let entry
    if (platformLabel && id === platformLabel) {
      entry = { id, port: platformPort, status: 'RUNNING', kind: 'platform' }
    } else {
      const outcome = await resolver.resolve(id)
      if (outcome.kind !== 'ok') {
        const statusCode = outcome.kind === 'not-found' ? 404 : 503
        log.warn('websocket upgrade rejected', { id, reason: outcome.kind, path: safePathname(req.url) })
        return rejectUpgrade(socket, statusCode)
      }
      entry = outcome.entry
    }
    const headers = buildUpstreamHeaders(req)
    headers.host = `127.0.0.1:${entry.port}`
    headers.connection = 'Upgrade'
    headers.upgrade = req.headers.upgrade || 'websocket'

    const upstreamReq = http.request({
      host: '127.0.0.1',
      port: entry.port,
      method: req.method,
      path: req.url,
      headers,
    })

    upstreamReq.on('upgrade', (upstreamRes, upstreamSocket, upstreamHead) => {
      let responseHead = `HTTP/1.1 ${upstreamRes.statusCode} ${upstreamRes.statusMessage}\r\n`
      for (let i = 0; i < upstreamRes.rawHeaders.length; i += 2) {
        responseHead += `${upstreamRes.rawHeaders[i]}: ${upstreamRes.rawHeaders[i + 1]}\r\n`
      }
      responseHead += '\r\n'
      socket.write(responseHead)
      if (upstreamHead?.length) {
        socket.write(upstreamHead)
      }
      if (head?.length) {
        upstreamSocket.write(head)
      }
      upstreamSocket.pipe(socket)
      socket.pipe(upstreamSocket)
      const destroyBoth = () => {
        socket.destroy()
        upstreamSocket.destroy()
      }
      socket.on('error', destroyBoth)
      upstreamSocket.on('error', destroyBoth)
      socket.on('close', () => upstreamSocket.destroy())
      upstreamSocket.on('close', () => socket.destroy())
    })

    upstreamReq.on('response', (upstreamRes) => {
      // Upstream refused the upgrade; discard its body and report a bad gateway.
      upstreamRes.resume()
      rejectUpgrade(socket, 502)
    })
    upstreamReq.on('error', (error) => {
      resolver.invalidate(id)
      log.warn('upstream websocket failed', { id, port: entry.port, reason: error?.code || 'error' })
      rejectUpgrade(socket, 502)
    })
    socket.on('error', () => upstreamReq.destroy())
    upstreamReq.end()
  }

  const server = http.createServer((req, res) => {
    handleRequest(req, res).catch((error) => {
      log.error('unexpected gateway error', { reason: error?.code || error?.name || 'error' })
      if (!res.headersSent) {
        sendJson(res, 500, { error: 'gateway_error', message: '预览网关内部错误' })
      } else {
        res.destroy()
      }
    })
  })
  const upgradedSockets = new Set()
  server.on('upgrade', (req, socket, head) => {
    upgradedSockets.add(socket)
    socket.on('close', () => upgradedSockets.delete(socket))
    socket.on('error', () => upgradedSockets.delete(socket))
    handleUpgrade(req, socket, head).catch(() => socket.destroy())
  })
  const closeServer = server.close.bind(server)
  server.close = (callback) => {
    // Node's closeAllConnections() does not cover sockets upgraded away from HTTP, so a
    // graceful shutdown must destroy them explicitly or close() would wait forever.
    for (const socket of upgradedSockets) {
      socket.destroy()
    }
    upgradedSockets.clear()
    return closeServer(callback)
  }
  server.requestTimeout = 0
  server.keepAliveTimeout = 65_000

  return server
}

function isMainModule() {
  const entry = process.argv[1]
  if (!entry) {
    return false
  }
  try {
    return pathToFileURL(path.resolve(entry)).href === import.meta.url
  } catch {
    return false
  }
}

function main() {
  let config
  try {
    config = parseGatewayConfig(process.env)
  } catch (error) {
    console.error(`[preview-gateway] 配置错误: ${error.message}`)
    process.exit(1)
  }
  const log = createLogger(console)
  if (config.host !== '127.0.0.1' && config.host !== '::1' && config.host !== 'localhost') {
    log.warn('gateway is not bound to loopback', { host: config.host })
  }
  const server = createPreviewGateway({ ...config, logger: console })
  server.on('error', (error) => {
    log.error('gateway failed to start', { reason: error?.code || 'error' })
    process.exit(1)
  })
  server.listen(config.port, config.host, () => {
    log.info('listening', {
      host: config.host,
      port: config.port,
      domain: config.domain,
      backendOrigin: config.backendOrigin,
      cacheTtlMs: config.cacheTtlMs,
      tokenConfigured: Boolean(config.token),
      platformLabel: config.platformLabel || undefined,
      platformPort: config.platformLabel ? config.platformPort : undefined,
    })
  })
  const shutdown = () => {
    server.close(() => process.exit(0))
    setTimeout(() => process.exit(0), 3_000).unref()
  }
  process.on('SIGINT', shutdown)
  process.on('SIGTERM', shutdown)
}

if (isMainModule()) {
  main()
}
