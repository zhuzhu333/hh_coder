import { describe, expect, it } from 'vitest';
import type { AppRunEvent, AppEventType } from '@/api/app';
import {
  applyRunEvent,
  createRunTimelineState,
  isActiveRunStatus,
  isTerminalRunStatus,
  normalizeAppRunEvent,
  normalizeVerifyResult,
  parseToolEvents,
  previewStatusLabel,
  reduceRunEvents,
  runStatusLabel,
  runStatusTone,
  runWaitingHint,
  toolLabel,
  verificationFailed,
  verificationSummary,
} from '@/lib/app-events';

function evt(
  seq: number,
  type: AppEventType,
  payload: Record<string, unknown> = {},
  extra: Partial<AppRunEvent> = {},
): AppRunEvent {
  return {
    appId: 'app-1',
    runId: 'run-1',
    seq,
    type,
    payload,
    timestamp: `2026-12-25T01:00:${String(seq).padStart(2, '0')}Z`,
    ...extra,
  };
}

function fold(events: AppRunEvent[], runId = 'run-1') {
  return events.reduce((state, event) => applyRunEvent(state, event), createRunTimelineState(runId));
}

describe('app run event reducer', () => {
  it('folds a successful run into status, streamed text, tool cards, verification, preview, version and timeline steps', () => {
    const events: AppRunEvent[] = [
      evt(1, 'run_status', { status: 'QUEUED', phase: 'QUEUED' }),
      evt(2, 'run_status', { status: 'PREPARING', phase: 'PREPARING_SANDBOX' }),
      evt(3, 'run_status', { status: 'RUNNING', phase: 'BUILDING' }),
      evt(4, 'text_delta', { text: '好的，' }),
      evt(5, 'text_delta', { text: '开始构建应用。' }),
      evt(6, 'tool_use', { tool: 'app_verify', toolCallId: 'c1', summary: '执行构建检查' }),
      evt(7, 'tool_result', { tool: 'app_verify', toolCallId: 'c1', ok: true, summary: '构建通过', durationMs: 1500 }),
      evt(8, 'verify_result', {
        origin: 'gate',
        buildOk: true,
        previewOk: true,
        consoleErrors: 0,
        pageErrors: 0,
        summary: '门禁通过',
      }),
      evt(9, 'preview_status', { status: 'RUNNING', url: 'http://127.0.0.1:20001', port: 20001 }),
      evt(10, 'version_created', { versionId: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏' }),
      evt(11, 'run_finished', { status: 'SUCCEEDED', resultVersionId: 'ver-1', versionNo: 1 }),
    ];

    const state = fold(events);

    expect(state.runId).toBe('run-1');
    expect(state.lastSeq).toBe(11);
    expect(state.events).toHaveLength(11);
    expect(state.status).toBe('SUCCEEDED');
    expect(state.phase).toBe('BUILDING');
    expect(state.finished).toBe(true);
    expect(state.finishedStatus).toBe('SUCCEEDED');
    expect(state.error).toBeNull();
    expect(state.text).toBe('好的，开始构建应用。');
    expect(state.statusHistory.map((item) => item.status)).toEqual(['QUEUED', 'PREPARING', 'RUNNING']);

    expect(state.tools).toHaveLength(1);
    expect(state.tools[0]).toMatchObject({
      id: 'c1',
      tool: 'app_verify',
      status: 'ok',
      summary: '执行构建检查',
      resultSummary: '构建通过',
      durationMs: 1500,
    });

    expect(state.verification).toMatchObject({ buildOk: true, previewOk: true, consoleErrors: 0, pageErrors: 0 });
    expect(state.preview).toMatchObject({ status: 'RUNNING', port: 20001, error: null });
    expect(state.version).toMatchObject({ versionId: 'ver-1', versionNo: 1 });
    expect(state.resultVersionId).toBe('ver-1');
    expect(state.resultVersionNo).toBe(1);
    expect(state.startedAt).toBe('2026-12-25T01:00:01Z');
    expect(state.finishedAt).toBe('2026-12-25T01:00:11Z');

    expect(state.steps.map((step) => step.type)).toEqual([
      'run_status',
      'run_status',
      'run_status',
      'tool_use',
      'tool_result',
      'verify_result',
      'preview_status',
      'version_created',
      'run_finished',
    ]);
    // text deltas are folded into `text` and do not create timeline steps
    expect(state.steps.some((step) => (step.type as string) === 'text_delta')).toBe(false);
    const finalStep = state.steps[state.steps.length - 1];
    expect(finalStep).toMatchObject({ type: 'run_finished', status: 'SUCCEEDED', versionNo: 1 });
  });

  it('ignores duplicate and out-of-order frames and never mutates the previous state', () => {
    const initial = createRunTimelineState('run-1');
    const s1 = applyRunEvent(initial, evt(1, 'run_status', { status: 'RUNNING' }));
    expect(s1).not.toBe(initial);

    // duplicate seq: same state object
    expect(applyRunEvent(s1, evt(1, 'text_delta', { text: 'dup' }))).toBe(s1);
    // older seq after a newer one: ignored
    const s3 = applyRunEvent(s1, evt(3, 'text_delta', { text: 'third' }));
    expect(applyRunEvent(s3, evt(2, 'text_delta', { text: 'second' }))).toBe(s3);
    expect(s3.text).toBe('third');
    expect(s3.lastSeq).toBe(3);
    expect(initial.events).toHaveLength(0);
    expect(initial.text).toBe('');
  });

  it('drops malformed frames (unknown type, missing seq, non-object payload)', () => {
    const state = createRunTimelineState('run-1');
    expect(applyRunEvent(state, null)).toBe(state);
    expect(applyRunEvent(state, { seq: 1, type: 'thinking', payload: {} })).toBe(state);
    expect(applyRunEvent(state, { seq: 0, type: 'run_status', payload: {} })).toBe(state);
    expect(applyRunEvent(state, { seq: 'oops', type: 'run_status', payload: {} })).toBe(state);
    expect(normalizeAppRunEvent({ seq: 1, type: 'run_status' })).toMatchObject({
      seq: 1,
      type: 'run_status',
      payload: {},
    });
    // payload delivered as a JSON string is still parsed
    const parsed = applyRunEvent(state, {
      seq: 1,
      type: 'run_status',
      payload: '{"status":"RUNNING","phase":"BUILDING"}',
    });
    expect(parsed.status).toBe('RUNNING');
    expect(parsed.phase).toBe('BUILDING');
  });

  it('records readable error state for a failed run (error event + run_finished)', () => {
    const state = fold([
      evt(1, 'run_status', { status: 'RUNNING', phase: 'BUILDING' }),
      evt(2, 'error', { code: 'B020002', message: '验证门禁未通过：构建失败' }),
      evt(3, 'run_finished', { status: 'FAILED', errorCode: 'B020002', errorMessage: '验证门禁未通过：构建失败' }),
    ]);
    expect(state.status).toBe('FAILED');
    expect(state.finished).toBe(true);
    expect(state.finishedStatus).toBe('FAILED');
    expect(state.error).toEqual({ code: 'B020002', message: '验证门禁未通过：构建失败' });
    expect(state.resultVersionId).toBeNull();
    expect(state.steps.map((step) => step.type)).toEqual(['run_status', 'error', 'run_finished']);
    expect(isTerminalRunStatus(state.status)).toBe(true);
    expect(isActiveRunStatus(state.status)).toBe(false);
  });

  it('derives an error from run_finished even when no error event was received', () => {
    const failed = fold([
      evt(1, 'run_status', { status: 'RUNNING' }),
      evt(2, 'run_finished', { status: 'FAILED', errorCode: 'B020001', errorMessage: '应用运行时不可用' }),
    ]);
    expect(failed.error).toEqual({ code: 'B020001', message: '应用运行时不可用' });

    const timedOut = fold([evt(1, 'run_finished', { status: 'TIMED_OUT' })]);
    expect(timedOut.finished).toBe(true);
    expect(timedOut.error?.message).toContain('运行超时');
  });

  it('shows a readable message when a run is cancelled without an error message', () => {
    const state = fold([
      evt(1, 'run_status', { status: 'RUNNING' }),
      evt(2, 'run_finished', { status: 'CANCELLED' }),
    ]);
    expect(state.finished).toBe(true);
    expect(state.finishedStatus).toBe('CANCELLED');
    expect(state.error).toEqual({ code: 'CANCELLED', message: '已停止构建，应用已恢复到上一个版本' });
    expect(state.status).toBe('CANCELLED');
  });

  it('pairs tool_use/tool_result by tool name when toolCallId is missing and keeps failure status', () => {
    const state = fold([
      evt(1, 'tool_use', { tool: 'app_verify', summary: '开始验证' }),
      evt(2, 'tool_result', { tool: 'app_verify', ok: false, summary: '构建输出包含错误', durationMs: 900 }),
    ]);
    expect(state.tools).toHaveLength(1);
    expect(state.tools[0]).toMatchObject({
      tool: 'app_verify',
      status: 'error',
      resultSummary: '构建输出包含错误',
      durationMs: 900,
    });
    expect(state.steps).toHaveLength(2);
    expect(state.steps[1]).toMatchObject({ type: 'tool_result', toolOk: false, durationMs: 900 });
  });

  it('tracks multiple tool calls independently and ignores invalid preview status', () => {
    const state = fold([
      evt(1, 'tool_use', { tool: 'app_verify', toolCallId: 'a', summary: '验证' }),
      evt(2, 'tool_use', { tool: 'app_console', toolCallId: 'b', summary: '控制台检查' }),
      evt(3, 'tool_result', { tool: 'app_verify', toolCallId: 'a', ok: true, durationMs: 500 }),
      evt(4, 'preview_status', { status: 'WEIRD' }),
    ]);
    expect(state.tools.map((tool) => [tool.id, tool.status])).toEqual([
      ['a', 'ok'],
      ['b', 'running'],
    ]);
    expect(state.preview).toBeNull();
  });

  it('reduces a replayed event list with reduceRunEvents', () => {
    const state = reduceRunEvents('run-9', [
      evt(1, 'run_status', { status: 'RUNNING' }, { runId: 'run-9' }),
      evt(2, 'text_delta', { text: 'hi' }, { runId: 'run-9' }),
      evt(3, 'run_finished', { status: 'SUCCEEDED' }, { runId: 'run-9' }),
    ]);
    expect(state.runId).toBe('run-9');
    expect(state.text).toBe('hi');
    expect(state.finished).toBe(true);
  });
});

describe('parseToolEvents (persisted ChatMessageVO.toolEvents)', () => {
  const toolCallId = 'call-1';
  it('parses the legacy GraphNodeResponse shape emitted by the backend', () => {
    const raw = JSON.stringify([
      { type: 'tool_use', agentId: 'a1', agentName: '应用构建师', payload: { tool: 'app_verify', toolCallId, summary: '构建验证' } },
      { type: 'tool_result', agentId: 'a1', agentName: '应用构建师', payload: { tool: 'app_verify', toolCallId, ok: true, summary: '构建通过', durationMs: 1200 } },
    ]);
    const tools = parseToolEvents(raw);
    expect(tools).toHaveLength(1);
    expect(tools[0]).toMatchObject({
      id: toolCallId,
      tool: 'app_verify',
      status: 'ok',
      summary: '构建验证',
      resultSummary: '构建通过',
      durationMs: 1200,
    });
  });

  it('parses flat tool records and tolerates garbage', () => {
    const tools = parseToolEvents([
      { type: 'tool_use', tool: 'app_console', toolCallId: 'c2', summary: '检查控制台' },
      { type: 'tool_result', tool: 'app_console', toolCallId: 'c2', ok: false, summary: '发现页面错误' },
      { type: 'agent_start', agentId: 'x' },
    ]);
    expect(tools).toHaveLength(1);
    expect(tools[0]).toMatchObject({ id: 'c2', status: 'error', resultSummary: '发现页面错误' });

    expect(parseToolEvents(null)).toEqual([]);
    expect(parseToolEvents('')).toEqual([]);
    expect(parseToolEvents('not-json')).toEqual([]);
    expect(parseToolEvents({ nope: true })).toEqual([]);
  });
});

describe('event/label helpers', () => {
  it('maps run statuses to Chinese labels, tones and waiting hints', () => {
    expect(runStatusLabel('RUNNING')).toBe('运行中');
    expect(runStatusLabel('SUCCEEDED')).toBe('已完成');
    expect(runStatusLabel('FAILED')).toBe('失败');
    expect(runStatusLabel('CANCELLED')).toBe('已取消');
    expect(runStatusLabel(null)).toBe('等待中');
    expect(runStatusLabel('CUSTOM')).toBe('CUSTOM');
    expect(runStatusTone('SUCCEEDED')).toBe('success');
    expect(runStatusTone('FAILED')).toBe('error');
    expect(runStatusTone('RUNNING')).toBe('active');
    expect(runStatusTone('CANCELLED')).toBe('warn');
    expect(runWaitingHint('QUEUED')).toContain('排队');
    expect(runWaitingHint('VERIFYING')).toContain('验证');
    expect(previewStatusLabel('RUNNING')).toBe('预览运行中');
    expect(previewStatusLabel('ERROR')).toBe('预览异常');
    expect(toolLabel('app_verify')).toBe('验证构建');
    expect(toolLabel('custom_tool')).toBe('custom_tool');
    expect(isTerminalRunStatus('SUCCEEDED')).toBe(true);
    expect(isTerminalRunStatus('SAVING')).toBe(false);
    expect(isActiveRunStatus('QUEUED')).toBe(true);
    expect(isActiveRunStatus('SUCCEEDED')).toBe(false);
  });

  it('normalizes verification objects (array error lists, missing fields) and summarizes them', () => {
    const failed = normalizeVerifyResult({
      buildOk: false,
      previewOk: true,
      consoleErrors: ['boom', 'again'],
      pageErrors: 2,
      pageErrorMessages: ['TypeError: x is not a function'],
      summary: '构建失败',
    });
    expect(failed).toMatchObject({
      buildOk: false,
      previewOk: true,
      consoleErrors: 2,
      pageErrors: 2,
      summary: '构建失败',
    });
    expect(verificationFailed(failed)).toBe(true);
    expect(verificationSummary(failed)).toBe('构建失败');

    const ok = normalizeVerifyResult({ buildOk: true, previewOk: true, consoleErrors: 0, pageErrors: 0 });
    expect(verificationFailed(ok)).toBe(false);
    expect(verificationSummary(ok)).toBe('构建通过 · 预览正常');
    expect(normalizeVerifyResult(null)).toBeNull();
    expect(verificationSummary(null)).toBe('暂无验证结果');
  });
});
