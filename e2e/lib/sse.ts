/**
 * SSE 事件流读取器：验证应用 run 事件经 Next.js 流式代理实时到达、终态回放、
 * Last-Event-ID / afterSeq 续传（契约 §3.1 / FR-6.2 / FR-10.4）。
 */
import { FRONT_BASE_URL } from './env';

export interface AppRunEvent {
  appId?: string;
  runId?: string;
  seq: number;
  type: string;
  agentId?: string;
  name?: string;
  payload?: Record<string, unknown>;
  timestamp?: string;
}

export interface SseEvent {
  id?: string;
  event?: string;
  data?: string;
  parsed?: AppRunEvent;
  receivedAt: number;
}

export interface CollectSseOptions {
  appId: string;
  runId: string;
  /** 平台 login token；作为 ?satoken= 传给 SSE（契约允许；预览 URL 不使用）。 */
  token?: string;
  afterSeq?: number;
  /** 通过 Last-Event-ID 请求头续传（与 afterSeq 二选一或同时）。 */
  lastEventId?: string;
  /** 默认经 Next.js 前端代理（FR-10.4 不缓冲验证）；可传后端直连地址对比。 */
  baseUrl?: string;
  timeoutMs?: number;
  stopWhen?: (event: SseEvent) => boolean;
  onEvent?: (event: SseEvent) => void;
}

export interface CollectSseResult {
  events: SseEvent[];
  endedBy: 'stop' | 'close' | 'timeout';
  durationMs: number;
  firstEventMs: number | null;
  httpStatus: number;
}

/**
 * 读取 SSE 直到：stopWhen 命中 / 服务端关闭 / 超时。
 * 事件帧格式：`id: {seq}`、`event: {type}`、`data: {AppRunEvent JSON}`；忽略 `: heartbeat` 注释。
 */
export async function collectSse(options: CollectSseOptions): Promise<CollectSseResult> {
  const baseUrl = (options.baseUrl ?? FRONT_BASE_URL).replace(/\/+$/, '');
  const params = new URLSearchParams();
  if (options.token) params.set('satoken', options.token);
  if (options.afterSeq !== undefined) params.set('afterSeq', String(options.afterSeq));
  const query = params.toString();
  const url = `${baseUrl}/api/hh/apps/${options.appId}/runs/${options.runId}/events${query ? `?${query}` : ''}`;
  const headers: Record<string, string> = { Accept: 'text/event-stream', 'Cache-Control': 'no-cache' };
  if (options.lastEventId !== undefined) {
    headers['Last-Event-ID'] = options.lastEventId;
  }

  const controller = new AbortController();
  let timedOut = false;
  const timeoutMs = options.timeoutMs ?? 60_000;
  const timer = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, timeoutMs);
  const startedAt = Date.now();
  const events: SseEvent[] = [];
  let firstEventMs: number | null = null;
  let endedBy: CollectSseResult['endedBy'] = 'close';
  let httpStatus = 0;

  try {
    const response = await fetch(url, { method: 'GET', headers, signal: controller.signal });
    httpStatus = response.status;
    if (!response.ok || !response.body) {
      const body = await response.text().catch(() => '');
      throw new Error(`SSE 请求失败：HTTP ${response.status} ${body.slice(0, 300)}（${url}）`);
    }
    const reader = response.body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    let pending: { id?: string; event?: string; dataLines: string[] } = { dataLines: [] };

    const dispatch = (): boolean => {
      if (pending.dataLines.length === 0 && !pending.id && !pending.event) {
        pending = { dataLines: [] };
        return false;
      }
      const data = pending.dataLines.join('\n');
      let parsed: AppRunEvent | undefined;
      try {
        parsed = data ? (JSON.parse(data) as AppRunEvent) : undefined;
      } catch {
        parsed = undefined;
      }
      const sseEvent: SseEvent = {
        id: pending.id,
        event: pending.event,
        data,
        parsed,
        receivedAt: Date.now(),
      };
      const now = Date.now();
      if (firstEventMs === null) {
        firstEventMs = now - startedAt;
      }
      events.push(sseEvent);
      options.onEvent?.(sseEvent);
      pending = { dataLines: [] };
      return options.stopWhen ? options.stopWhen(sseEvent) === true : false;
    };

    const processLine = (line: string): void => {
      if (line === '') {
        return;
      }
      if (line.startsWith(':')) {
        return; // 心跳/注释
      }
      const colon = line.indexOf(':');
      const field = colon === -1 ? line : line.slice(0, colon);
      let value = colon === -1 ? '' : line.slice(colon + 1);
      if (value.startsWith(' ')) value = value.slice(1);
      if (field === 'id') pending.id = value;
      else if (field === 'event') pending.event = value;
      else if (field === 'data') pending.dataLines.push(value);
    };

    let stop = false;
    while (!stop) {
      const { value, done } = await reader.read();
      if (done) {
        buffer += decoder.decode();
        break;
      }
      buffer += decoder.decode(value, { stream: true });
      buffer = buffer.replace(/\r\n/g, '\n');
      let boundary = buffer.indexOf('\n\n');
      while (boundary >= 0) {
        const frame = buffer.slice(0, boundary);
        buffer = buffer.slice(boundary + 2);
        for (const line of frame.split('\n')) {
          processLine(line);
        }
        // SSE 事件以空行结束：帧边界（\n\n）即事件结束，处理完本帧字段后派发。
        if (dispatch()) {
          stop = true;
          break;
        }
        boundary = buffer.indexOf('\n\n');
      }
    }
    if (!stop) {
      // 流结束时处理残留帧（极端情况下末尾没有空行）
      buffer += decoder.decode();
      buffer = buffer.replace(/\r\n/g, '\n');
      for (const line of buffer.split('\n')) {
        processLine(line);
      }
      if (dispatch()) {
        stop = true;
      }
    }
    try {
      await reader.cancel();
    } catch {
      // ignore
    }
    endedBy = stop ? 'stop' : 'close';
    controller.abort();
  } catch (error) {
    const err = error as Error;
    if (timedOut) {
      endedBy = 'timeout';
    } else if (err?.name === 'AbortError') {
      endedBy = 'close';
    } else {
      throw error;
    }
  } finally {
    clearTimeout(timer);
  }

  return { events, endedBy, durationMs: Date.now() - startedAt, firstEventMs, httpStatus };
}

/** 只保留 AppRunEvent（解析成功的），便于断言 seq/type。 */
export function parsedEvents(result: CollectSseResult): AppRunEvent[] {
  return result.events.map((event) => event.parsed).filter((event): event is AppRunEvent => Boolean(event));
}
