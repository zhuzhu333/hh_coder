'use client';

import { useEffect, useRef } from 'react';
import type { AppRunEvent } from '@/api/app';
import { EVENT_TYPES, normalizeAppRunEvent } from '@/lib/app-events';

const EVENT_TYPE_LIST: string[] = [...EVENT_TYPES];

const MAX_ACTIVE_RECONNECT_ATTEMPTS = 30;
const MAX_REPLAY_RECONNECT_ATTEMPTS = 1;

export interface RunFinishedPayload {
  status?: string;
  resultVersionId?: string;
  versionNo?: number;
  errorCode?: string;
  errorMessage?: string;
  [key: string]: unknown;
}

export interface UseAppRunEventsOptions {
  appId: string | null | undefined;
  runId: string | null | undefined;
  enabled?: boolean;
  /** Sequence to resume from when the hook first connects (0 = full replay). */
  initialAfterSeq?: number;
  /** True when the run is already terminal and the stream is a replay. */
  replay?: boolean;
  onEvent: (event: AppRunEvent) => void;
  onFinished: (payload: RunFinishedPayload, event: AppRunEvent | null) => void;
  onStreamError?: (message: string) => void;
}

/**
 * Browser EventSource URL for app run events.
 *
 * `EventSource` cannot set request headers, so the Sa-Token travels as the
 * `satoken` query parameter (same convention as the backend contract); the SSE
 * Route Handler forwards it together with `afterSeq` / `Last-Event-ID`.
 */
export function buildAppRunEventsUrl(
  appId: string,
  runId: string,
  options: { satoken?: string | null; afterSeq?: number } = {},
): string {
  const params = new URLSearchParams();
  let token = options.satoken;
  if (token === undefined && typeof window !== 'undefined') {
    try {
      token = window.localStorage.getItem('satoken');
    } catch {
      token = null;
    }
  }
  if (token) {
    params.set('satoken', token);
  }
  params.set('afterSeq', String(Math.max(0, options.afterSeq ?? 0)));
  return `/api/hh/apps/${encodeURIComponent(appId)}/runs/${encodeURIComponent(runId)}/events?${params.toString()}`;
}

/**
 * Subscribe to one application run's SSE stream.
 *
 * - Registers a listener for every app event type (frames carry `event: {type}`).
 * - Tracks the last received `seq` and, when the connection drops, reconnects
 *   with `afterSeq={lastSeq}` so replay does not lose or duplicate events.
 * - Closes on `run_finished` (and stops reconnecting).
 * - Terminal runs are replayed once (`replay: true`); if the replay stream
 *   cannot be established the hook gives up after a single retry instead of
 *   reconnecting forever.
 * - Cleans up the EventSource and timers on unmount or when the run changes.
 */
export function useAppRunEvents(options: UseAppRunEventsOptions): void {
  const { appId, runId, enabled = true } = options;

  const latestRef = useRef({
    ...options,
    initialAfterSeq: options.initialAfterSeq ?? 0,
    replay: options.replay ?? false,
  });

  useEffect(() => {
    latestRef.current = {
      ...options,
      initialAfterSeq: options.initialAfterSeq ?? 0,
      replay: options.replay ?? false,
    };
  });

  useEffect(() => {
    if (!enabled || !appId || !runId) {
      return;
    }
    // jsdom / non-browser environments do not implement EventSource; skip
    // gracefully so component tests can render a running workbench.
    if (typeof EventSource === 'undefined') {
      return;
    }

    const { initialAfterSeq, replay } = latestRef.current;
    let disposed = false;
    let finished = false;
    let source: EventSource | null = null;
    let reconnectTimer: ReturnType<typeof setTimeout> | null = null;
    let lastSeq = Math.max(0, initialAfterSeq);
    let terminal = replay;
    let attempts = 0;

    const closeSource = () => {
      if (source) {
        try {
          source.close();
        } catch {
          // ignore close errors
        }
        source = null;
      }
    };

    const stop = () => {
      finished = true;
      closeSource();
      if (reconnectTimer) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
      }
    };

    const handleFrame = (raw: Event) => {
      if (disposed || finished) {
        return;
      }
      const message = raw as MessageEvent;
      let parsed: unknown;
      try {
        parsed = JSON.parse(String(message.data));
      } catch {
        return;
      }
      const event = normalizeAppRunEvent(parsed);
      if (!event) {
        return;
      }
      lastSeq = Math.max(lastSeq, event.seq);
      attempts = 0;
      latestRef.current.onEvent(event);
      if (event.type === 'run_finished') {
        terminal = true;
        stop();
        latestRef.current.onFinished((event.payload ?? {}) as RunFinishedPayload, event);
      }
    };

    const connect = () => {
      if (disposed || finished) {
        return;
      }
      let token: string | null = null;
      try {
        token = window.localStorage.getItem('satoken');
      } catch {
        token = null;
      }
      const url = buildAppRunEventsUrl(appId, runId, { satoken: token, afterSeq: lastSeq });
      let es: EventSource;
      try {
        es = new EventSource(url);
      } catch {
        // Construction can throw in unusual environments; treat as a drop.
        es = null as unknown as EventSource;
      }
      if (!es) {
        scheduleReconnect();
        return;
      }
      source = es;
      const listener = (event: Event) => handleFrame(event);
      for (const type of EVENT_TYPE_LIST) {
        es.addEventListener(type, listener);
      }
      // Fallback for frames without an `event:` field (the event type is still
      // read from the JSON payload).
      es.onmessage = listener;
      es.onerror = () => {
        if (disposed || finished) {
          return;
        }
        closeSource();
        scheduleReconnect();
      };
    };

    const scheduleReconnect = () => {
      if (disposed || finished || reconnectTimer) {
        return;
      }
      attempts += 1;
      if (terminal) {
        if (attempts > MAX_REPLAY_RECONNECT_ATTEMPTS) {
          stop();
          latestRef.current.onStreamError?.('事件回放连接失败');
          return;
        }
        reconnectTimer = setTimeout(() => {
          reconnectTimer = null;
          connect();
        }, 600 * attempts);
        return;
      }
      if (attempts > MAX_ACTIVE_RECONNECT_ATTEMPTS) {
        stop();
        latestRef.current.onStreamError?.('事件流连接中断，请检查网络后重试');
        return;
      }
      const delay = Math.min(600 * attempts, 4000);
      reconnectTimer = setTimeout(() => {
        reconnectTimer = null;
        connect();
      }, delay);
    };

    connect();

    return () => {
      disposed = true;
      stop();
    };
  }, [appId, runId, enabled]);
}
