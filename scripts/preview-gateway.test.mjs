import assert from 'node:assert/strict'
import http from 'node:http'
import net from 'node:net'
import { after, before, describe, it } from 'node:test'
import {
  createPreviewGateway,
  parseGatewayConfig,
  parsePreviewHost,
} from './preview-gateway.mjs'

const DOMAIN = 'demo.example.com'
const TOKEN = 'test-gateway-token'

function listen(server) {
  return new Promise((resolve, reject) => {
    server.once('error', reject)
    server.listen(0, '127.0.0.1', () => resolve(server.address().port))
  })
}

function close(server) {
  return new Promise((resolve) => {
    if (typeof server.closeAllConnections === 'function') {
      server.closeAllConnections()
    }
    server.close(() => resolve())
  })
}

function request({ port, method = 'GET', path = '/', headers = {}, body }) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port, method, path, headers }, (res) => {
      const chunks = []
      res.on('data', (chunk) => chunks.push(chunk))
      res.on('end', () => resolve({
        statusCode: res.statusCode,
        headers: res.headers,
        body: Buffer.concat(chunks).toString('utf8'),
      }))
      res.on('error', reject)
    })
    req.on('error', reject)
    if (body !== undefined) {
      req.write(body)
    }
    req.end()
  })
}

describe('parsePreviewHost', () => {
  it('accepts a single label under the configured domain', () => {
    assert.equal(parsePreviewHost('20001.demo.example.com', DOMAIN), '20001')
    assert.equal(parsePreviewHost('20001.demo.example.com:443', DOMAIN), '20001')
    assert.equal(parsePreviewHost('APP-1.Demo.Example.Com.', DOMAIN), 'app-1')
    assert.equal(parsePreviewHost('a.demo.example.com', DOMAIN), 'a')
  })

  it('rejects apex, deeper labels, foreign domains and unsafe labels', () => {
    assert.equal(parsePreviewHost('demo.example.com', DOMAIN), null)
    assert.equal(parsePreviewHost('a.b.demo.example.com', DOMAIN), null)
    assert.equal(parsePreviewHost('20001.other.example.com', DOMAIN), null)
    assert.equal(parsePreviewHost('bad_label.demo.example.com', DOMAIN), null)
    assert.equal(parsePreviewHost('-bad.demo.example.com', DOMAIN), null)
    assert.equal(parsePreviewHost('demo.example.com.evil.test', DOMAIN), null)
    assert.equal(parsePreviewHost('', DOMAIN), null)
    assert.equal(parsePreviewHost('[::1]', DOMAIN), null)
    assert.equal(parsePreviewHost('20001.demo.example.com:abc', DOMAIN), null)
  })
})

describe('parseGatewayConfig', () => {
  const baseEnv = {
    HH_PREVIEW_GATEWAY_DOMAIN: DOMAIN,
    HH_PREVIEW_GATEWAY_TOKEN: TOKEN,
  }

  it('applies documented defaults', () => {
    const config = parseGatewayConfig(baseEnv)
    assert.equal(config.host, '127.0.0.1')
    assert.equal(config.port, 8080)
    assert.equal(config.backendOrigin, 'http://127.0.0.1:9090')
    assert.equal(config.domain, DOMAIN)
    assert.equal(config.token, TOKEN)
    assert.equal(config.cacheTtlMs, 15_000)
    assert.equal(config.platformLabel, '')
    assert.equal(config.platformPort, 3000)
  })

  it('normalizes wildcard domains, backend trailing slash and explicit values', () => {
    const config = parseGatewayConfig({
      ...baseEnv,
      HH_PREVIEW_GATEWAY_HOST: 'localhost',
      HH_PREVIEW_GATEWAY_PORT: '8090',
      HH_BACKEND_ORIGIN: 'http://127.0.0.1:9091/',
      HH_PREVIEW_GATEWAY_DOMAIN: '*.Demo.Example.com',
      HH_PREVIEW_GATEWAY_CACHE_TTL_MS: '5000',
      HH_PREVIEW_GATEWAY_PLATFORM_LABEL: 'Console',
      HH_PREVIEW_GATEWAY_PLATFORM_PORT: '3001',
    })
    assert.equal(config.host, 'localhost')
    assert.equal(config.port, 8090)
    assert.equal(config.backendOrigin, 'http://127.0.0.1:9091')
    assert.equal(config.domain, DOMAIN)
    assert.equal(config.cacheTtlMs, 5000)
    assert.equal(config.platformLabel, 'console')
    assert.equal(config.platformPort, 3001)
  })

  it('rejects missing domain/token and invalid values', () => {
    assert.throws(() => parseGatewayConfig({ HH_PREVIEW_GATEWAY_TOKEN: TOKEN }), /DOMAIN/)
    assert.throws(() => parseGatewayConfig({ HH_PREVIEW_GATEWAY_DOMAIN: DOMAIN }), /TOKEN/)
    assert.throws(() => parseGatewayConfig({ ...baseEnv, HH_PREVIEW_GATEWAY_PORT: '70000' }), /PORT/)
    assert.throws(() => parseGatewayConfig({ ...baseEnv, HH_PREVIEW_GATEWAY_DOMAIN: 'not a domain' }), /DOMAIN/)
    assert.throws(() => parseGatewayConfig({ ...baseEnv, HH_BACKEND_ORIGIN: 'ftp://x' }), /BACKEND_ORIGIN/)
    assert.throws(() => parseGatewayConfig({ ...baseEnv, HH_PREVIEW_GATEWAY_CACHE_TTL_MS: '50' }), /CACHE_TTL/)
    assert.throws(() => parseGatewayConfig({ ...baseEnv, HH_PREVIEW_GATEWAY_PLATFORM_LABEL: 'bad_label' }),
      /PLATFORM_LABEL/)
    assert.throws(() => parseGatewayConfig({ ...baseEnv, HH_PREVIEW_GATEWAY_PLATFORM_PORT: '70000' }),
      /PLATFORM_PORT/)
  })
})

describe('preview gateway', () => {
  let backend
  let backendPort
  let upstream
  let upstreamPort
  let gateway
  let gatewayPort
  const lookups = new Map()
  const receivedHost = []
  const upstreamSockets = new Set()
  let releaseStream = null

  before(async () => {
    upstream = http.createServer((req, res) => {
      receivedHost.push(req.headers.host)
      if (req.url.startsWith('/stream')) {
        res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache' })
        res.write('data: first\n\n')
        releaseStream = () => {
          res.write('data: second\n\n')
          res.end()
        }
        return
      }
      const chunks = []
      req.on('data', (chunk) => chunks.push(chunk))
      req.on('end', () => {
        res.writeHead(200, { 'content-type': 'application/json', 'x-upstream': 'yes' })
        res.end(JSON.stringify({
          method: req.method,
          url: req.url,
          body: Buffer.concat(chunks).toString('utf8'),
          host: req.headers.host,
          forwardedHost: req.headers['x-forwarded-host'],
        }))
      })
    })
    upstream.on('upgrade', (req, socket) => {
      upstreamSockets.add(socket)
      socket.on('close', () => upstreamSockets.delete(socket))
      socket.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\r\n')
      socket.on('data', (chunk) => socket.write(Buffer.concat([Buffer.from('echo:'), chunk])))
    })
    upstreamPort = await listen(upstream)

    backend = http.createServer((req, res) => {
      const match = /^\/api\/hh\/internal\/preview-target\/([^/?]+)$/.exec(req.url)
      if (!match || req.headers['x-hh-preview-gateway-token'] !== TOKEN) {
        res.writeHead(403, { 'content-type': 'application/json' })
        res.end(JSON.stringify({ error: 'forbidden' }))
        return
      }
      const id = decodeURIComponent(match[1])
      lookups.set(id, (lookups.get(id) || 0) + 1)
      const respond = (statusCode, body) => {
        res.writeHead(statusCode, { 'content-type': 'application/json' })
        res.end(JSON.stringify(body))
      }
      if (id === 'missing' || id === 'gone') {
        return respond(404, { error: 'not_found' })
      }
      if (id === 'denied') {
        return respond(403, { error: 'forbidden' })
      }
      if (id === 'starting') {
        return respond(200, { appId: id, hostPort: upstreamPort, status: 'STARTING', kind: 'app' })
      }
      if (id === 'dead') {
        return respond(200, { appId: id, hostPort: 1, status: 'RUNNING', kind: 'app' })
      }
      if (id === 'backend-error') {
        return respond(500, { error: 'boom' })
      }
      return respond(200, { appId: id, hostPort: upstreamPort, status: 'RUNNING', kind: 'app' })
    })
    backendPort = await listen(backend)

    gateway = createPreviewGateway({
      backendOrigin: `http://127.0.0.1:${backendPort}`,
      domain: DOMAIN,
      token: TOKEN,
      cacheTtlMs: 5_000,
      platformLabel: 'console',
      platformPort: upstreamPort,
      logger: { log() {}, warn() {}, error() {} },
    })
    gatewayPort = await listen(gateway)
  })

  after(async () => {
    await close(gateway)
    await close(backend)
    for (const socket of upstreamSockets) {
      socket.destroy()
    }
    await close(upstream)
  })

  it('serves /__health without touching the backend', async () => {
    const res = await request({ port: gatewayPort, path: '/__health' })
    assert.equal(res.statusCode, 200)
    assert.deepEqual(JSON.parse(res.body), { status: 'ok' })
  })

  it('proxies HTTP requests, preserves method/path/body and rewrites Host to loopback', async () => {
    const res = await request({
      port: gatewayPort,
      method: 'POST',
      path: '/api/items?x=1',
      headers: {
        host: `app-1.${DOMAIN}`,
        'content-type': 'text/plain',
        'x-forwarded-proto': 'https',
      },
      body: 'hello-body',
    })
    assert.equal(res.statusCode, 200)
    assert.equal(res.headers['x-upstream'], 'yes')
    const echoed = JSON.parse(res.body)
    assert.equal(echoed.method, 'POST')
    assert.equal(echoed.url, '/api/items?x=1')
    assert.equal(echoed.body, 'hello-body')
    assert.equal(echoed.host, `127.0.0.1:${upstreamPort}`)
    assert.equal(echoed.forwardedHost, `app-1.${DOMAIN}`)
    assert.ok(receivedHost.includes(`127.0.0.1:${upstreamPort}`))
  })

  it('routes the reserved platform label to the fixed platform port without backend lookup', async () => {
    const res = await request({
      port: gatewayPort,
      path: '/console/apps',
      headers: { host: `console.${DOMAIN}` },
    })
    assert.equal(res.statusCode, 200)
    const echoed = JSON.parse(res.body)
    assert.equal(echoed.url, '/console/apps')
    assert.equal(echoed.host, `127.0.0.1:${upstreamPort}`)
    assert.equal(echoed.forwardedHost, `console.${DOMAIN}`)
    assert.equal(lookups.get('console'), undefined, 'platform host must not hit the preview lookup')
  })

  it('caches RUNNING targets and de-duplicates concurrent lookups', async () => {
    const headers = { host: `cache-app.${DOMAIN}` }
    const results = await Promise.all(Array.from({ length: 5 }, () =>
      request({ port: gatewayPort, path: '/concurrent', headers })))
    assert.ok(results.every((res) => res.statusCode === 200))
    assert.equal(lookups.get('cache-app'), 1)

    await request({ port: gatewayPort, path: '/again', headers })
    assert.equal(lookups.get('cache-app'), 1, 'cached target must not hit the backend again')
  })

  it('maps missing ids, invalid hosts and non-ready previews to readable errors', async () => {
    const missing = await request({ port: gatewayPort, headers: { host: `missing.${DOMAIN}` } })
    assert.equal(missing.statusCode, 404)
    assert.equal(JSON.parse(missing.body).error, 'not_found')

    const wrongHost = await request({ port: gatewayPort, headers: { host: 'demo.example.com' } })
    assert.equal(wrongHost.statusCode, 404)

    const foreign = await request({ port: gatewayPort, headers: { host: 'a.other.example.com' } })
    assert.equal(foreign.statusCode, 404)
    assert.equal(lookups.get('a'), undefined, 'foreign hosts must never reach the backend')

    const starting = await request({ port: gatewayPort, headers: { host: `starting.${DOMAIN}` } })
    assert.equal(starting.statusCode, 503)
    assert.equal(JSON.parse(starting.body).error, 'preview_not_ready')
    assert.equal(starting.headers['retry-after'], '2')
    // not-ready targets are not cached: the next request asks the backend again
    await request({ port: gatewayPort, headers: { host: `starting.${DOMAIN}` } })
    assert.equal(lookups.get('starting'), 2)
  })

  it('maps backend auth/availability failures to 502/503 without leaking details', async () => {
    const denied = await request({ port: gatewayPort, headers: { host: `denied.${DOMAIN}` } })
    assert.equal(denied.statusCode, 502)
    assert.equal(JSON.parse(denied.body).error, 'backend_unavailable')
    assert.ok(!denied.body.includes(TOKEN))

    const backendError = await request({ port: gatewayPort, headers: { host: `backend-error.${DOMAIN}` } })
    assert.equal(backendError.statusCode, 502)
  })

  it('returns 502 when the upstream port is unreachable and invalidates the cache', async () => {
    const first = await request({ port: gatewayPort, headers: { host: `dead.${DOMAIN}` } })
    assert.equal(first.statusCode, 502)
    assert.equal(JSON.parse(first.body).error, 'upstream_unavailable')
    const second = await request({ port: gatewayPort, headers: { host: `dead.${DOMAIN}` } })
    assert.equal(second.statusCode, 502)
    assert.equal(lookups.get('dead'), 2, 'failed upstream must drop the cached target')
  })

  it('streams SSE chunks without buffering them until the upstream ends', async () => {
    const received = new Promise((resolve, reject) => {
      const req = http.request({
        host: '127.0.0.1',
        port: gatewayPort,
        path: '/stream',
        headers: { host: `stream-app.${DOMAIN}`, accept: 'text/event-stream' },
      }, (res) => {
        let buffer = ''
        res.on('data', (chunk) => {
          buffer += chunk.toString('utf8')
          if (buffer.includes('data: first') && releaseStream) {
            const release = releaseStream
            releaseStream = null
            resolve({ res, buffer, release })
          }
        })
        res.on('end', () => resolve({ res, buffer, ended: true }))
        res.on('error', reject)
      })
      req.on('error', reject)
      req.end()
    })
    const first = await received
    assert.equal(first.res.statusCode, 200)
    assert.match(first.res.headers['content-type'], /text\/event-stream/)
    assert.ok(!first.ended, 'first chunk must arrive before upstream closes the stream')
    first.release()
  })

  it('proxies websocket upgrades through the same host resolver', async () => {
    const response = await new Promise((resolve, reject) => {
      const socket = net.connect(gatewayPort, '127.0.0.1', () => {
        socket.write(
          `GET /hmr HTTP/1.1\r\n` +
          `Host: ws-app.${DOMAIN}\r\n` +
          `Connection: Upgrade\r\n` +
          `Upgrade: websocket\r\n\r\n`,
        )
      })
      let buffer = Buffer.alloc(0)
      let sent = false
      socket.on('data', (chunk) => {
        buffer = Buffer.concat([buffer, chunk])
        if (!sent && buffer.includes('101 Switching Protocols')) {
          sent = true
          socket.write('ping')
        }
        if (buffer.includes('echo:ping')) {
          socket.destroy()
          resolve(buffer.toString('utf8'))
        }
      })
      socket.on('error', reject)
      socket.setTimeout(5_000, () => {
        socket.destroy()
        reject(new Error('websocket proxy timed out'))
      })
    })
    assert.match(response, /101 Switching Protocols/)
    assert.match(response, /echo:ping/)
  })

  it('proxies websocket upgrades for the reserved platform label', async () => {
    const response = await new Promise((resolve, reject) => {
      const socket = net.connect(gatewayPort, '127.0.0.1', () => {
        socket.write(
          `GET /_next/webpack-hmr HTTP/1.1\r\n` +
          `Host: console.${DOMAIN}\r\n` +
          `Connection: Upgrade\r\n` +
          `Upgrade: websocket\r\n\r\n`,
        )
      })
      let buffer = Buffer.alloc(0)
      let sent = false
      socket.on('data', (chunk) => {
        buffer = Buffer.concat([buffer, chunk])
        if (!sent && buffer.includes('101 Switching Protocols')) {
          sent = true
          socket.write('ping')
        }
        if (buffer.includes('echo:ping')) {
          socket.destroy()
          resolve(buffer.toString('utf8'))
        }
      })
      socket.on('error', reject)
      socket.setTimeout(5_000, () => {
        socket.destroy()
        reject(new Error('platform websocket proxy timed out'))
      })
    })
    assert.match(response, /101 Switching Protocols/)
    assert.match(response, /echo:ping/)
    assert.equal(lookups.get('console'), undefined)
  })
})
