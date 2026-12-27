import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render } from '@testing-library/react';
import type { AppRunEvent } from '@/api/app';
import {
  buildAppRunEventsUrl,
  useAppRunEvents,
  type RunFinishedPayload,
} from '@/hooks/useAppRunEvents';
import { EVENT_TYPES } from '@/lib/app-events';

class FakeEventSource {
  static instances: FakeEventSource[] = [];

  url: string;
  onmessage: ((event: MessageEvent) => void) | null = null;
  onerror: ((event: Event) => void) | null = null;
  closed = false;
  private listeners = new Map<string, Array<(event: Event) => void>>();

  constructor(url: string) {
    this.url = url;
    FakeEventSource.instances.push(this);
  }

  addEventListener(type: string, listener: EventListenerOrEventListenerObject) {
    const fn =
      typeof listener === 'function'
        ? (listener as (event: Event) => void)
        : (event: Event) => listener.handleEvent(event);
    const list = this.listeners.get(type) ?? [];
    list.push(fn);
    this.listeners.set(type, list);
  }

  listenerTypes(): string[] {
    return Array.from(this.listeners.keys());
  }

  close() {
    this.closed = true;
  }

  emit(type: string, data: unknown) {
    const event = { data: JSON.stringify(data), type } as MessageEvent;
    for (const listener of this.listeners.get(type) ?? []) {
      listener(event);
    }
  }

  emitUnnamed(data: unknown) {
    this.onmessage?.({ data: JSON.stringify(data) } as MessageEvent);
  }

  fail() {
    this.onerror?.(new Event('error'));
  }
}

interface HarnessProps {
  onEvent: (event: AppRunEvent) => void;
  onFinished: (payload: RunFinishedPayload, event: AppRunEvent | null) => void;
  onStreamError?: (message: string) => void;
  replay?: boolean;
  initialAfterSeq?: number;
  enabled?: boolean;
}

function Harness({ onEvent, onFinished, onStreamError, replay = false, initialAfterSeq = 0, enabled = true }: HarnessProps) {
  useAppRunEvents({ appId: 'app-1', runId: 'run-1', enabled, replay, initialAfterSeq, onEvent, onFinished, onStreamError });
  return <div data-testid="harness" />;
}

function event(seq: number, type: AppRunEvent['type'], payload: Record<string, unknown> = {}): AppRunEvent {
  return { appId: 'app-1', runId: 'run-1', seq, type, payload, timestamp: '2026-12-25T01:00:00Z' };
}

function setup() {
  const onEvent = vi.fn<(event: AppRunEvent) => void>();
  const onFinished = vi.fn<(payload: RunFinishedPayload, event: AppRunEvent | null) => void>();
  const onStreamError = vi.fn<(message: string) => void>();
  const utils = render(
    <Harness onEvent={onEvent} onFinished={onFinished} onStreamError={onStreamError} />,
  );
  return { ...utils, onEvent, onFinished, onStreamError };
}

describe('buildAppRunEventsUrl', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('adds satoken as a query parameter (EventSource cannot send headers) and afterSeq', () => {
    expect(buildAppRunEventsUrl('app-1', 'run-1', { satoken: 'tok-secret', afterSeq: 5 })).toBe(
      '/api/hh/apps/app-1/runs/run-1/events?satoken=tok-secret&afterSeq=5',
    );
  });

  it('omits satoken when absent and always includes afterSeq', () => {
    expect(buildAppRunEventsUrl('app-1', 'run-1', { satoken: null })).toBe(
      '/api/hh/apps/app-1/runs/run-1/events?afterSeq=0',
    );
    expect(buildAppRunEventsUrl('app-1', 'run-1', { satoken: 't', afterSeq: -3 })).toBe(
      '/api/hh/apps/app-1/runs/run-1/events?satoken=t&afterSeq=0',
    );
  });

  it('falls back to localStorage.satoken and URL-encodes ids', () => {
    window.localStorage.setItem('satoken', 'a b&c');
    expect(buildAppRunEventsUrl('app/1', 'run 2', { afterSeq: 2 })).toBe(
      '/api/hh/apps/app%2F1/runs/run%202/events?satoken=a+b%26c&afterSeq=2',
    );
  });
});

describe('useAppRunEvents', () => {
  beforeEach(() => {
    FakeEventSource.instances = [];
    vi.stubGlobal('EventSource', FakeEventSource);
    window.localStorage.clear();
    window.localStorage.setItem('satoken', 'tok-secret');
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('connects with satoken + afterSeq, listens for every app event type, and closes on run_finished', () => {
    const { onEvent, onFinished, onStreamError, unmount } = setup();

    expect(FakeEventSource.instances).toHaveLength(1);
    const source = FakeEventSource.instances[0];
    expect(source.url).toBe('/api/hh/apps/app-1/runs/run-1/events?satoken=tok-secret&afterSeq=0');
    expect(source.listenerTypes().sort()).toEqual([...EVENT_TYPES].sort());

    act(() => {
      source.emit('run_status', event(1, 'run_status', { status: 'RUNNING', phase: 'BUILDING' }));
      source.emit('text_delta', event(2, 'text_delta', { text: '开始构建' }));
    });
    expect(onEvent).toHaveBeenCalledTimes(2);
    expect(onEvent.mock.calls[0][0]).toMatchObject({ seq: 1, type: 'run_status', payload: { status: 'RUNNING' } });
    expect(onEvent.mock.calls[1][0]).toMatchObject({ seq: 2, type: 'text_delta', payload: { text: '开始构建' } });

    act(() => {
      source.emit('run_finished', event(3, 'run_finished', { status: 'SUCCEEDED', versionNo: 1 }));
    });
    expect(onFinished).toHaveBeenCalledTimes(1);
    expect(onFinished.mock.calls[0][0]).toMatchObject({ status: 'SUCCEEDED', versionNo: 1 });
    expect(source.closed).toBe(true);
    expect(onStreamError).not.toHaveBeenCalled();

    // terminal stream: no reconnect even if the browser reports an error after close
    act(() => {
      source.fail();
      vi.advanceTimersByTime(10_000);
    });
    expect(FakeEventSource.instances).toHaveLength(1);
    unmount();
  });

  it('reconnects with afterSeq=lastSeq after a drop so missed events are replayed', () => {
    const { onEvent, onFinished } = setup();
    const first = FakeEventSource.instances[0];

    act(() => {
      first.emit('run_status', event(1, 'run_status', { status: 'RUNNING' }));
      first.emit('text_delta', event(2, 'text_delta', { text: '第一段' }));
      first.fail();
    });
    expect(first.closed).toBe(true);
    expect(FakeEventSource.instances).toHaveLength(1);

    act(() => {
      vi.advanceTimersByTime(600);
    });
    expect(FakeEventSource.instances).toHaveLength(2);
    const second = FakeEventSource.instances[1];
    expect(second.url).toContain('afterSeq=2');
    expect(second.url).toContain('satoken=tok-secret');

    act(() => {
      second.emit('text_delta', event(3, 'text_delta', { text: '第二段' }));
      second.emit('run_finished', event(4, 'run_finished', { status: 'SUCCEEDED' }));
    });
    // 2 events before the drop + text_delta(seq 3) + run_finished(seq 4) after reconnect
    expect(onEvent).toHaveBeenCalledTimes(4);
    expect(onEvent.mock.calls[2][0]).toMatchObject({ seq: 3, type: 'text_delta', payload: { text: '第二段' } });
    expect(onEvent.mock.calls[3][0]).toMatchObject({ seq: 4, type: 'run_finished' });
    expect(onFinished).toHaveBeenCalledTimes(1);
    expect(second.closed).toBe(true);
  });

  it('keeps retrying an active run with bounded backoff until the stream recovers', () => {
    const { onEvent } = setup();
    const first = FakeEventSource.instances[0];

    act(() => {
      first.fail();
      vi.advanceTimersByTime(600);
    });
    expect(FakeEventSource.instances).toHaveLength(2);
    const second = FakeEventSource.instances[1];
    act(() => {
      second.fail();
      vi.advanceTimersByTime(1200);
    });
    expect(FakeEventSource.instances).toHaveLength(3);
    const third = FakeEventSource.instances[2];
    expect(third.url).toContain('afterSeq=0');

    act(() => {
      third.emit('run_status', event(1, 'run_status', { status: 'RUNNING' }));
    });
    expect(onEvent).toHaveBeenCalledTimes(1);
  });

  it('closes the EventSource and cancels pending reconnects on unmount', () => {
    const { unmount } = setup();
    const source = FakeEventSource.instances[0];
    act(() => {
      source.fail();
    });
    unmount();
    act(() => {
      vi.advanceTimersByTime(10_000);
    });
    expect(FakeEventSource.instances).toHaveLength(1);
    expect(source.closed).toBe(true);
  });

  it('replays a terminal run once and gives up after a single retry instead of looping forever', () => {
    const onEvent = vi.fn();
    const onFinished = vi.fn();
    const onStreamError = vi.fn();
    render(
      <Harness onEvent={onEvent} onFinished={onFinished} onStreamError={onStreamError} replay initialAfterSeq={0} />,
    );
    expect(FakeEventSource.instances).toHaveLength(1);
    const first = FakeEventSource.instances[0];
    act(() => {
      first.fail();
      vi.advanceTimersByTime(600);
    });
    expect(FakeEventSource.instances).toHaveLength(2);
    const second = FakeEventSource.instances[1];
    act(() => {
      second.fail();
      vi.advanceTimersByTime(5000);
    });
    expect(FakeEventSource.instances).toHaveLength(2);
    expect(onStreamError).toHaveBeenCalledTimes(1);
  });

  it('handles frames without an event: field through the onmessage fallback', () => {
    const { onEvent } = setup();
    const source = FakeEventSource.instances[0];
    act(() => {
      source.emitUnnamed(event(1, 'run_status', { status: 'PREPARING' }));
      source.emitUnnamed({ nonsense: true });
    });
    expect(onEvent).toHaveBeenCalledTimes(1);
    expect(onEvent.mock.calls[0][0]).toMatchObject({ type: 'run_status', seq: 1 });
  });

  it('does not connect when disabled or when EventSource is unavailable', () => {
    const onEvent = vi.fn();
    const onFinished = vi.fn();
    const { rerender } = render(
      <Harness onEvent={onEvent} onFinished={onFinished} enabled={false} />,
    );
    expect(FakeEventSource.instances).toHaveLength(0);

    rerender(<Harness onEvent={onEvent} onFinished={onFinished} enabled />);
    expect(FakeEventSource.instances).toHaveLength(1);

    // simulate an environment without EventSource (jsdom)
    vi.stubGlobal('EventSource', undefined);
    rerender(<Harness onEvent={onEvent} onFinished={onFinished} enabled />);
    expect(FakeEventSource.instances).toHaveLength(1);
  });
});
