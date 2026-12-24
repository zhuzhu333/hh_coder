import type {
  AppRunEvent,
  AppRunStatus,
  AppRunVO,
  PreviewStatus,
  VerifyResult,
} from '@/api/app';

/**
 * Pure reducer utilities for application run events (SSE + replay).
 *
 * Nothing in this module touches browser APIs, so it is fully unit-testable and
 * safe to import from any component. The workbench keeps a
 * `Record<runId, RunTimelineState>` and folds every incoming SSE frame through
 * `applyRunEvent`; the run timeline / streaming bubble are rendered from it.
 */

export const EVENT_TYPES = [
  'run_status',
  'text_delta',
  'tool_use',
  'tool_result',
  'verify_result',
  'preview_status',
  'version_created',
  'error',
  'run_finished',
] as const;

export type AppEventTypeName = (typeof EVENT_TYPES)[number];

const EVENT_TYPE_SET = new Set<string>(EVENT_TYPES);
const ACTIVE_STATUSES = new Set<string>(['QUEUED', 'PREPARING', 'RUNNING', 'VERIFYING', 'SAVING']);
const TERMINAL_STATUSES = new Set<string>(['SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED']);
const PREVIEW_STATUSES = new Set<string>(['STOPPED', 'STARTING', 'RUNNING', 'ERROR']);

/**
 * Canonical run id for API paths, SSE subscriptions and timeline keys: the
 * backend `runId` is authoritative (`POST /runs` returns it, SSE frames carry
 * it, `/runs/{runId}` addresses runs by it); `id` is only a fallback.
 */
export function runIdOf(run: Pick<AppRunVO, 'id' | 'runId'> | null | undefined): string {
  if (!run) {
    return '';
  }
  return run.runId || run.id || '';
}

export function isTerminalRunStatus(status?: string | null): boolean {
  return Boolean(status) && TERMINAL_STATUSES.has(String(status));
}

export function isActiveRunStatus(status?: string | null): boolean {
  return Boolean(status) && ACTIVE_STATUSES.has(String(status));
}

export const RUN_STATUS_LABELS: Record<string, string> = {
  QUEUED: '排队中',
  PREPARING: '准备环境',
  RUNNING: '运行中',
  VERIFYING: '验证中',
  SAVING: '保存版本',
  SUCCEEDED: '已完成',
  FAILED: '失败',
  TIMED_OUT: '已超时',
  CANCELLED: '已取消',
};

export function runStatusLabel(status?: string | null): string {
  if (!status) {
    return '等待中';
  }
  return RUN_STATUS_LABELS[status] ?? status;
}

/** Tone used by status badges / pills. */
export type StatusTone = 'idle' | 'active' | 'success' | 'error' | 'warn';

export function runStatusTone(status?: string | null): StatusTone {
  switch (status) {
    case 'SUCCEEDED':
      return 'success';
    case 'FAILED':
    case 'TIMED_OUT':
      return 'error';
    case 'CANCELLED':
      return 'warn';
    case 'QUEUED':
      return 'idle';
    case 'PREPARING':
    case 'RUNNING':
    case 'VERIFYING':
    case 'SAVING':
      return 'active';
    default:
      return 'idle';
  }
}

export const RUN_PHASE_LABELS: Record<string, string> = {
  QUEUED: '排队中',
  PREPARING: '准备环境',
  PREPARING_SANDBOX: '准备沙箱',
  PREPARING_RUNTIME: '准备运行时',
  BUILDING: '生成代码',
  GENERATING: '生成代码',
  RUNNING: '生成代码',
  VERIFYING: '验证构建',
  SAVING: '保存版本',
  DONE: '完成',
};

export function phaseLabel(phase?: string | null): string {
  if (!phase) {
    return '';
  }
  return RUN_PHASE_LABELS[phase] ?? phase;
}

/** Short "what is happening" hint shown in the waiting/live bubble. */
export function runWaitingHint(status?: string | null, phase?: string | null): string {
  switch (status) {
    case 'QUEUED':
      return '已排队，等待构建开始…';
    case 'PREPARING':
      return '正在准备应用运行环境…';
    case 'RUNNING':
      return phaseLabel(phase) ? `正在${phaseLabel(phase)}…` : '正在理解需求并生成应用…';
    case 'VERIFYING':
      return '正在验证构建与预览…';
    case 'SAVING':
      return '正在保存新版本…';
    default:
      return '正在处理…';
  }
}

export const PREVIEW_STATUS_LABELS: Record<string, string> = {
  STOPPED: '预览已停止',
  STARTING: '预览启动中',
  RUNNING: '预览运行中',
  ERROR: '预览异常',
};

export function previewStatusLabel(status?: string | null): string {
  if (!status) {
    return '预览未知';
  }
  return PREVIEW_STATUS_LABELS[status] ?? status;
}

export function previewStatusTone(status?: string | null): StatusTone {
  switch (status) {
    case 'RUNNING':
      return 'success';
    case 'STARTING':
      return 'active';
    case 'ERROR':
      return 'error';
    case 'STOPPED':
      return 'warn';
    default:
      return 'idle';
  }
}

export const TOOL_LABELS: Record<string, string> = {
  app_verify: '验证构建',
  app_console: '控制台检查',
  app_screenshot: '页面截图',
  app_preview: '预览检查',
  app_run_command: '执行命令',
  app_read_file: '读取文件',
  app_write_file: '写入文件',
  app_list_files: '列出文件',
  execute: '执行命令',
  shell_execute: '执行命令',
  run_command: '执行命令',
  bash: '执行命令',
  read_file: '读取文件',
  write_file: '写入文件',
  list_files: '列出文件',
};

export function toolLabel(tool?: string | null): string {
  if (!tool) {
    return '工具调用';
  }
  return TOOL_LABELS[tool] ?? tool;
}

/* -------------------------------------------------------------------------- */
/* Payload helpers                                                             */
/* -------------------------------------------------------------------------- */

function asRecord(value: unknown): Record<string, unknown> {
  if (typeof value === 'string') {
    try {
      const parsed = JSON.parse(value) as unknown;
      return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
        ? (parsed as Record<string, unknown>)
        : {};
    } catch {
      return {};
    }
  }
  return value && typeof value === 'object' && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function asString(value: unknown): string | null {
  if (typeof value === 'string') {
    return value.length > 0 ? value : null;
  }
  if (typeof value === 'number' && Number.isFinite(value)) {
    return String(value);
  }
  return null;
}

function asNumber(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value;
  }
  if (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))) {
    return Number(value);
  }
  return null;
}

function asBoolean(value: unknown): boolean | null {
  if (typeof value === 'boolean') {
    return value;
  }
  if (value === 'true') {
    return true;
  }
  if (value === 'false') {
    return false;
  }
  return null;
}

function asCount(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value;
  }
  if (Array.isArray(value)) {
    return value.length;
  }
  if (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))) {
    return Number(value);
  }
  return null;
}

function asStringArray(value: unknown): string[] | null {
  if (Array.isArray(value)) {
    return value.map((item) => (typeof item === 'string' ? item : JSON.stringify(item))).filter(Boolean);
  }
  return null;
}

export function normalizeVerifyResult(raw: unknown): VerifyResult | null {
  const record = asRecord(raw);
  if (Object.keys(record).length === 0) {
    return null;
  }
  const result: VerifyResult = { ...record };
  const buildOk = asBoolean(record.buildOk);
  const previewOk = asBoolean(record.previewOk);
  const consoleErrors = asCount(record.consoleErrors);
  const pageErrors = asCount(record.pageErrors);
  if (buildOk !== null) {
    result.buildOk = buildOk;
  }
  if (previewOk !== null) {
    result.previewOk = previewOk;
  }
  if (consoleErrors !== null) {
    result.consoleErrors = consoleErrors;
  }
  if (pageErrors !== null) {
    result.pageErrors = pageErrors;
  }
  if (record.summary !== undefined) {
    result.summary = asString(record.summary);
  }
  if (record.buildOutput !== undefined) {
    result.buildOutput = asString(record.buildOutput);
  }
  if (record.origin !== undefined) {
    result.origin = asString(record.origin);
  }
  if (record.durationMs !== undefined) {
    result.durationMs = asNumber(record.durationMs);
  }
  const pageErrorMessages = asStringArray(record.pageErrorMessages);
  if (pageErrorMessages) {
    result.pageErrorMessages = pageErrorMessages;
  }
  const consoleErrorMessages = asStringArray(record.consoleErrorMessages);
  if (consoleErrorMessages) {
    result.consoleErrorMessages = consoleErrorMessages;
  }
  return result;
}

/** True when the verification result reports a hard failure. */
export function verificationFailed(verification: VerifyResult | null | undefined): boolean {
  if (!verification) {
    return false;
  }
  if (verification.buildOk === false || verification.previewOk === false) {
    return true;
  }
  return false;
}

/** Human-readable one-line summary of a verification result. */
export function verificationSummary(verification: VerifyResult | null | undefined): string {
  if (!verification) {
    return '暂无验证结果';
  }
  if (verification.summary) {
    return verification.summary;
  }
  const parts: string[] = [];
  if (verification.buildOk !== undefined && verification.buildOk !== null) {
    parts.push(verification.buildOk ? '构建通过' : '构建失败');
  }
  if (verification.previewOk !== undefined && verification.previewOk !== null) {
    parts.push(verification.previewOk ? '预览正常' : '预览异常');
  }
  if (verification.pageErrors) {
    parts.push(`页面错误 ${verification.pageErrors}`);
  }
  if (verification.consoleErrors) {
    parts.push(`控制台错误 ${verification.consoleErrors}`);
  }
  return parts.join(' · ') || '验证完成';
}

/* -------------------------------------------------------------------------- */
/* Tool call tracking                                                          */
/* -------------------------------------------------------------------------- */

export interface ToolCallState {
  id: string;
  tool: string;
  summary: string | null;
  status: 'running' | 'ok' | 'error';
  durationMs: number | null;
  resultSummary: string | null;
  startedAt: string | null;
  finishedAt: string | null;
}

function toolIdOf(payload: Record<string, unknown>, fallback: string): string {
  return asString(payload.toolCallId) ?? asString(payload.id) ?? asString(payload.callId) ?? fallback;
}

function toolNameOf(payload: Record<string, unknown>): string {
  return (
    asString(payload.tool) ??
    asString(payload.toolName) ??
    asString(payload.name) ??
    asString(payload.function) ??
    'tool'
  );
}

function applyToolUse(
  tools: ToolCallState[],
  payload: Record<string, unknown>,
  fallbackId: string,
  timestamp: string | null,
): ToolCallState[] {
  const id = toolIdOf(payload, fallbackId);
  const tool = toolNameOf(payload);
  const summary = asString(payload.summary) ?? asString(payload.message);
  const existingIndex = tools.findIndex((item) => item.id === id);
  if (existingIndex >= 0) {
    const next = [...tools];
    next[existingIndex] = {
      ...next[existingIndex],
      tool: tool === 'tool' ? next[existingIndex].tool : tool,
      summary: summary ?? next[existingIndex].summary,
      status: 'running',
    };
    return next;
  }
  return [
    ...tools,
    {
      id,
      tool,
      summary,
      status: 'running',
      durationMs: null,
      resultSummary: null,
      startedAt: timestamp,
      finishedAt: null,
    },
  ];
}

function applyToolResult(
  tools: ToolCallState[],
  payload: Record<string, unknown>,
  fallbackId: string,
  timestamp: string | null,
): ToolCallState[] {
  const id = toolIdOf(payload, fallbackId);
  const tool = toolNameOf(payload);
  const ok = asBoolean(payload.ok);
  const durationMs = asNumber(payload.durationMs);
  const summary = asString(payload.summary) ?? asString(payload.message);
  const status: ToolCallState['status'] = ok === false ? 'error' : 'ok';

  let index = tools.findIndex((item) => item.id === id);
  if (index < 0) {
    // Backend omitted/shifted toolCallId: fall back to the latest running call
    // for the same tool, then to the latest running call overall.
    for (let i = tools.length - 1; i >= 0; i -= 1) {
      if (tools[i].status === 'running' && tools[i].tool === tool) {
        index = i;
        break;
      }
    }
  }
  if (index < 0) {
    for (let i = tools.length - 1; i >= 0; i -= 1) {
      if (tools[i].status === 'running') {
        index = i;
        break;
      }
    }
  }
  if (index >= 0) {
    const next = [...tools];
    const current = next[index];
    next[index] = {
      ...current,
      tool: tool === 'tool' ? current.tool : tool,
      status,
      durationMs: durationMs ?? current.durationMs,
      resultSummary: summary ?? current.resultSummary,
      finishedAt: timestamp,
    };
    return next;
  }
  return [
    ...tools,
    {
      id,
      tool,
      summary: null,
      status,
      durationMs,
      resultSummary: summary,
      startedAt: null,
      finishedAt: timestamp,
    },
  ];
}

/**
 * Parse `ChatMessageVO.toolEvents` (a JSON string produced by the backend, or an
 * already-parsed array) into tool call cards. Accepts both the legacy
 * `GraphNodeResponse` shape `{type, agentId, payload:{tool, toolCallId, ...}}`
 * and flat `{type, tool, summary, ok}` objects.
 */
export function parseToolEvents(raw: unknown): ToolCallState[] {
  let list: unknown = raw;
  if (typeof raw === 'string') {
    if (!raw.trim()) {
      return [];
    }
    try {
      list = JSON.parse(raw) as unknown;
    } catch {
      return [];
    }
  }
  if (!Array.isArray(list)) {
    return [];
  }
  let tools: ToolCallState[] = [];
  list.forEach((item, index) => {
    const record = asRecord(item);
    if (Object.keys(record).length === 0) {
      return;
    }
    const type = asString(record.type);
    // GraphNodeResponse keeps the payload nested; flat recordings put the
    // fields at the top level.
    const nested = record.payload !== undefined ? asRecord(record.payload) : {};
    const payload: Record<string, unknown> = { ...record, ...nested };
    delete payload.payload;
    const fallbackId = `tool-${index}`;
    if (type === 'tool_result' || (type === null && (payload.ok !== undefined || payload.durationMs !== undefined))) {
      tools = applyToolResult(tools, payload, fallbackId, null);
    } else if (type === 'tool_use' || type === null) {
      if (payload.tool !== undefined || payload.toolName !== undefined || payload.name !== undefined) {
        tools = applyToolUse(tools, payload, fallbackId, null);
      }
    }
  });
  return tools;
}

/* -------------------------------------------------------------------------- */
/* Timeline state + reducer                                                    */
/* -------------------------------------------------------------------------- */

export interface RunPreviewState {
  status: PreviewStatus;
  url: string | null;
  port: number | null;
  error: string | null;
}

export interface TimelineStep {
  seq: number;
  type: Exclude<AppEventTypeName, 'text_delta'>;
  timestamp: string | null;
  status: string | null;
  phase: string | null;
  message: string | null;
  tool: string | null;
  toolCallId: string | null;
  toolOk: boolean | null;
  toolSummary: string | null;
  durationMs: number | null;
  verification: VerifyResult | null;
  preview: RunPreviewState | null;
  versionId: string | null;
  versionNo: number | null;
  versionSummary: string | null;
  errorCode: string | null;
  errorMessage: string | null;
}

export interface RunTimelineState {
  runId: string | null;
  lastSeq: number;
  /** Raw events in seq order (deduped, capped). */
  events: AppRunEvent[];
  /** Display timeline (all non-text events, in seq order). */
  steps: TimelineStep[];
  status: AppRunStatus | null;
  phase: string | null;
  statusMessage: string | null;
  statusHistory: Array<{ status: AppRunStatus | null; phase: string | null; message: string | null; timestamp: string | null }>;
  text: string;
  tools: ToolCallState[];
  verification: VerifyResult | null;
  preview: RunPreviewState | null;
  version: { versionId: string | null; versionNo: number | null; summary: string | null } | null;
  error: { code: string | null; message: string } | null;
  finished: boolean;
  finishedStatus: AppRunStatus | null;
  resultVersionId: string | null;
  resultVersionNo: number | null;
  startedAt: string | null;
  finishedAt: string | null;
}

const MAX_EVENTS = 2000;

export function createRunTimelineState(runId: string | null = null): RunTimelineState {
  return {
    runId,
    lastSeq: 0,
    events: [],
    steps: [],
    status: null,
    phase: null,
    statusMessage: null,
    statusHistory: [],
    text: '',
    tools: [],
    verification: null,
    preview: null,
    version: null,
    error: null,
    finished: false,
    finishedStatus: null,
    resultVersionId: null,
    resultVersionNo: null,
    startedAt: null,
    finishedAt: null,
  };
}

function defaultTerminalError(status: string, code: string | null, message: string | null): { code: string | null; message: string } {
  if (message) {
    return { code, message };
  }
  switch (status) {
    case 'CANCELLED':
      return { code: code ?? 'CANCELLED', message: '已停止构建，应用已恢复到上一个版本' };
    case 'TIMED_OUT':
      return { code: code ?? 'TIMED_OUT', message: '运行超时，应用已恢复到上一个版本，可重新提交' };
    case 'FAILED':
      return { code: code ?? 'FAILED', message: '构建失败，应用已恢复到上一个版本，请查看运行过程后重试' };
    default:
      return { code, message: '运行未成功完成，请重试' };
  }
}

/** Coerce a raw SSE frame into a well-formed event, ignoring unknown shapes. */
export function normalizeAppRunEvent(raw: unknown): AppRunEvent | null {
  const record = asRecord(raw);
  if (Object.keys(record).length === 0) {
    return null;
  }
  const type = asString(record.type);
  if (!type || !EVENT_TYPE_SET.has(type)) {
    return null;
  }
  const seq = asNumber(record.seq);
  if (seq === null || seq < 1) {
    return null;
  }
  return {
    appId: asString(record.appId) ?? undefined,
    runId: asString(record.runId) ?? undefined,
    seq,
    type: type as AppEventTypeName,
    agentId: asString(record.agentId) ?? undefined,
    name: asString(record.name) ?? asString(record.agentName) ?? undefined,
    payload: asRecord(record.payload),
    timestamp: asString(record.timestamp) ?? undefined,
  };
}

/**
 * Fold one run event into the timeline state.
 * - Out-of-order / duplicate frames (`seq <= lastSeq`) are ignored.
 * - Pure: returns the same state object when nothing changed.
 */
export function applyRunEvent(state: RunTimelineState, rawEvent: unknown): RunTimelineState {
  const event = normalizeAppRunEvent(rawEvent);
  if (!event || event.seq <= state.lastSeq) {
    return state;
  }
  const payload = event.payload;
  const timestamp = event.timestamp ?? null;
  const events = [...state.events, event];
  if (events.length > MAX_EVENTS) {
    events.splice(0, events.length - MAX_EVENTS);
  }
  let next: RunTimelineState = {
    ...state,
    lastSeq: event.seq,
    events,
    runId: state.runId ?? event.runId ?? null,
  };
  const steps = [...state.steps];

  switch (event.type) {
    case 'run_status': {
      const status = (asString(payload.status) as AppRunStatus | null) ?? next.status;
      const phase = asString(payload.phase) ?? next.phase;
      const message = asString(payload.message);
      const terminal = isTerminalRunStatus(status);
      next = {
        ...next,
        status,
        phase,
        statusMessage: message ?? next.statusMessage,
        statusHistory: [...state.statusHistory, { status, phase, message, timestamp }],
        startedAt: state.startedAt ?? timestamp,
        finished: state.finished || terminal,
        finishedStatus: state.finishedStatus ?? (terminal ? status : null),
        finishedAt: state.finishedAt ?? (terminal ? timestamp : null),
      };
      if (terminal && status !== 'SUCCEEDED' && !state.error && !state.finished) {
        next.error = defaultTerminalError(status ?? 'FAILED', null, message);
      }
      steps.push({
        seq: event.seq,
        type: 'run_status',
        timestamp,
        status,
        phase,
        message,
        tool: null,
        toolCallId: null,
        toolOk: null,
        toolSummary: null,
        durationMs: null,
        verification: null,
        preview: null,
        versionId: null,
        versionNo: null,
        versionSummary: null,
        errorCode: null,
        errorMessage: null,
      });
      break;
    }
    case 'text_delta': {
      const delta = asString(payload.text) ?? '';
      if (delta) {
        next = { ...next, text: state.text + delta };
      }
      break;
    }
    case 'tool_use': {
      const fallbackId = `tool-${event.seq}`;
      const tools = applyToolUse(state.tools, payload, fallbackId, timestamp);
      const tool = toolNameOf(payload);
      const summary = asString(payload.summary) ?? null;
      next = { ...next, tools };
      steps.push({
        seq: event.seq,
        type: 'tool_use',
        timestamp,
        status: null,
        phase: null,
        message: null,
        tool,
        toolCallId: toolIdOf(payload, fallbackId),
        toolOk: null,
        toolSummary: summary,
        durationMs: null,
        verification: null,
        preview: null,
        versionId: null,
        versionNo: null,
        versionSummary: null,
        errorCode: null,
        errorMessage: null,
      });
      break;
    }
    case 'tool_result': {
      const fallbackId = `tool-${event.seq}`;
      const tools = applyToolResult(state.tools, payload, fallbackId, timestamp);
      const tool = toolNameOf(payload);
      const ok = asBoolean(payload.ok);
      const summary = asString(payload.summary) ?? null;
      next = { ...next, tools };
      steps.push({
        seq: event.seq,
        type: 'tool_result',
        timestamp,
        status: null,
        phase: null,
        message: null,
        tool,
        toolCallId: toolIdOf(payload, fallbackId),
        toolOk: ok,
        toolSummary: summary,
        durationMs: asNumber(payload.durationMs),
        verification: null,
        preview: null,
        versionId: null,
        versionNo: null,
        versionSummary: null,
        errorCode: null,
        errorMessage: null,
      });
      break;
    }
    case 'verify_result': {
      const verification = normalizeVerifyResult(payload) ?? state.verification;
      next = { ...next, verification };
      steps.push({
        seq: event.seq,
        type: 'verify_result',
        timestamp,
        status: null,
        phase: null,
        message: asString(payload.summary) ?? null,
        tool: null,
        toolCallId: null,
        toolOk: asBoolean(payload.buildOk),
        toolSummary: null,
        durationMs: asNumber(payload.durationMs),
        verification,
        preview: null,
        versionId: null,
        versionNo: null,
        versionSummary: null,
        errorCode: null,
        errorMessage: null,
      });
      break;
    }
    case 'preview_status': {
      const statusRaw = asString(payload.status);
      const status = statusRaw && PREVIEW_STATUSES.has(statusRaw) ? (statusRaw as PreviewStatus) : state.preview?.status ?? null;
      if (status) {
        const preview: RunPreviewState = {
          status,
          url: asString(payload.url) ?? state.preview?.url ?? null,
          port: asNumber(payload.port) ?? state.preview?.port ?? null,
          error: asString(payload.error) ?? asString(payload.lastError) ?? null,
        };
        next = { ...next, preview };
        steps.push({
          seq: event.seq,
          type: 'preview_status',
          timestamp,
          status: null,
          phase: null,
          message: preview.error,
          tool: null,
          toolCallId: null,
          toolOk: null,
          toolSummary: null,
          durationMs: null,
          verification: null,
          preview,
          versionId: null,
          versionNo: null,
          versionSummary: null,
          errorCode: null,
          errorMessage: null,
        });
      }
      break;
    }
    case 'version_created': {
      const versionId = asString(payload.versionId);
      const versionNo = asNumber(payload.versionNo);
      const summary = asString(payload.summary);
      const version = { versionId, versionNo, summary };
      next = {
        ...next,
        version,
        resultVersionId: versionId ?? state.resultVersionId,
        resultVersionNo: versionNo ?? state.resultVersionNo,
      };
      steps.push({
        seq: event.seq,
        type: 'version_created',
        timestamp,
        status: null,
        phase: null,
        message: summary,
        tool: null,
        toolCallId: null,
        toolOk: null,
        toolSummary: null,
        durationMs: null,
        verification: null,
        preview: null,
        versionId,
        versionNo,
        versionSummary: summary,
        errorCode: null,
        errorMessage: null,
      });
      break;
    }
    case 'error': {
      const code = asString(payload.code);
      const message = asString(payload.message) ?? asString(payload.errorMessage) ?? '运行出错，请稍后重试';
      next = { ...next, error: { code, message } };
      steps.push({
        seq: event.seq,
        type: 'error',
        timestamp,
        status: null,
        phase: null,
        message,
        tool: null,
        toolCallId: null,
        toolOk: null,
        toolSummary: null,
        durationMs: null,
        verification: null,
        preview: null,
        versionId: null,
        versionNo: null,
        versionSummary: null,
        errorCode: code,
        errorMessage: message,
      });
      break;
    }
    case 'run_finished': {
      const rawStatus = asString(payload.status);
      const status = (rawStatus as AppRunStatus | null) ?? state.status ?? 'FAILED';
      const errorCode = asString(payload.errorCode);
      const errorMessage = asString(payload.errorMessage);
      const resultVersionId = asString(payload.resultVersionId) ?? state.resultVersionId;
      const resultVersionNo = asNumber(payload.versionNo) ?? state.resultVersionNo;
      const failed = status !== 'SUCCEEDED';
      let error = state.error;
      if (failed) {
        if (errorCode || errorMessage) {
          error = defaultTerminalError(status, errorCode, errorMessage);
        } else if (!error) {
          error = defaultTerminalError(status, null, null);
        }
      }
      next = {
        ...next,
        status: status ?? state.status,
        finished: true,
        finishedStatus: status,
        finishedAt: state.finishedAt ?? timestamp,
        resultVersionId,
        resultVersionNo,
        error,
      };
      steps.push({
        seq: event.seq,
        type: 'run_finished',
        timestamp,
        status,
        phase: null,
        message: errorMessage,
        tool: null,
        toolCallId: null,
        toolOk: null,
        toolSummary: null,
        durationMs: null,
        verification: null,
        preview: null,
        versionId: resultVersionId,
        versionNo: resultVersionNo,
        versionSummary: null,
        errorCode,
        errorMessage,
      });
      break;
    }
    default:
      break;
  }

  next = { ...next, steps };
  return next;
}

/** Fold a list of events (e.g. replay) into a fresh state. */
export function reduceRunEvents(runId: string | null, events: unknown[]): RunTimelineState {
  return events.reduce<RunTimelineState>((state, event) => applyRunEvent(state, event), createRunTimelineState(runId));
}
