import type { NextRequest } from 'next/server';

/**
 * Streaming SSE proxy for application run events.
 *
 * Public path (same-origin, consumed by the browser EventSource):
 *   GET /api/hh/apps/[appId]/runs/[runId]/events?satoken=...&afterSeq=...
 *
 * This Route Handler forwards the request to Spring Boot and pipes the upstream
 * response body straight through to the browser without buffering. It exists
 * because the generic `/api/hh/**` rewrite in `next.config.ts` cannot guarantee
 * unbuffered streaming (and because `EventSource` cannot send custom headers,
 * so `satoken` travels as a query parameter).
 *
 * Forwarded: method GET, query string (`satoken`, `afterSeq`, ...),
 * `Last-Event-ID` request header, `Accept: text/event-stream`.
 * Response headers: `Cache-Control: no-cache, no-transform`,
 * `X-Accel-Buffering: no`, `Content-Type: text/event-stream`.
 */
export const dynamic = 'force-dynamic';
export const revalidate = 0;
export const runtime = 'nodejs';

const BACKEND_ORIGIN = process.env.HH_BACKEND_ORIGIN ?? 'http://127.0.0.1:9090';

const SSE_HEADERS: Record<string, string> = {
  'Content-Type': 'text/event-stream; charset=utf-8',
  'Cache-Control': 'no-cache, no-transform',
  'X-Accel-Buffering': 'no',
  // Marks the response as coming from this Route Handler (never the rewrite).
  'X-HH-Proxy': 'sse',
};

export async function GET(
  request: NextRequest,
  context: { params: Promise<{ appId: string; runId: string }> },
) {
  const { appId, runId } = await context.params;

  const target = new URL(
    `/api/hh/apps/${encodeURIComponent(appId)}/runs/${encodeURIComponent(runId)}/events`,
    BACKEND_ORIGIN,
  );
  request.nextUrl.searchParams.forEach((value, key) => {
    target.searchParams.append(key, value);
  });

  const upstreamHeaders = new Headers();
  upstreamHeaders.set('Accept', 'text/event-stream');
  upstreamHeaders.set('Cache-Control', 'no-cache');
  // Ask for an uncompressed stream so nothing between us and the browser
  // (including Node's fetch) has to buffer compressed chunks.
  upstreamHeaders.set('Accept-Encoding', 'identity');
  const satoken = request.headers.get('satoken') ?? request.nextUrl.searchParams.get('satoken');
  if (satoken) {
    upstreamHeaders.set('satoken', satoken);
  }
  const lastEventId = request.headers.get('last-event-id');
  if (lastEventId) {
    upstreamHeaders.set('Last-Event-ID', lastEventId);
  }

  const abortController = new AbortController();
  let clientGone = false;
  const onAbort = () => {
    clientGone = true;
    abortController.abort();
  };
  if (request.signal.aborted) {
    onAbort();
  } else {
    request.signal.addEventListener('abort', onAbort, { once: true });
  }

  let upstream: Response;
  try {
    upstream = await fetch(target, {
      method: 'GET',
      headers: upstreamHeaders,
      cache: 'no-store',
      redirect: 'manual',
      signal: abortController.signal,
    });
  } catch (error) {
    if (clientGone || request.signal.aborted) {
      return new Response(null, { status: 499 });
    }
    console.error('[sse-proxy] failed to reach backend', {
      appId,
      runId,
      message: error instanceof Error ? error.message : String(error),
    });
    return new Response(
      JSON.stringify({ code: 'PROXY_UNAVAILABLE', message: '事件流服务暂时不可用，请稍后重试' }),
      {
        status: 502,
        headers: { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' },
      },
    );
  }

  if (!upstream.ok || !upstream.body) {
    // Forward auth/busy/not-found errors verbatim so the browser can react.
    const contentType = upstream.headers.get('content-type') ?? 'application/json; charset=utf-8';
    let body: BodyInit | null = null;
    try {
      body = await upstream.text();
    } catch {
      body = null;
    }
    return new Response(body, {
      status: upstream.status || 502,
      headers: { 'Content-Type': contentType, 'Cache-Control': 'no-store' },
    });
  }

  // Pipe the upstream ReadableStream directly. No `await upstream.text()`,
  // no TransformStream that buffers, no compression.
  const body = upstream.body;
  return new Response(body, {
    status: 200,
    headers: SSE_HEADERS,
  });
}
