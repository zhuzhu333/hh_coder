'use client';

import {
  AlertTriangle,
  CheckCircle2,
  CircleDot,
  FileCheck2,
  GitCommitHorizontal,
  Loader2,
  Monitor,
  RefreshCw,
  ShieldCheck,
  Wrench,
  XCircle,
} from 'lucide-react';
import type { AppRunVO, VerifyResult } from '@/api/app';
import {
  isTerminalRunStatus,
  normalizeVerifyResult,
  phaseLabel,
  previewStatusLabel,
  runStatusLabel,
  runStatusTone,
  runWaitingHint,
  toolLabel,
  verificationSummary,
  type RunTimelineState,
  type TimelineStep,
} from '@/lib/app-events';
import { formatClockTime, formatDateTime, formatDuration } from '@/lib/format';
import { summarizePrompt } from '@/lib/messages';

function runKey(run: AppRunVO): string {
  return run.runId || run.id || '';
}

interface RunsPanelProps {
  runs: AppRunVO[];
  selectedRunId: string | null;
  activeRunId: string | null;
  activeRunPrompt?: string | null;
  activeRunStatus?: string | null;
  timeline: RunTimelineState | null;
  selectedRun: AppRunVO | null;
  onSelectRun: (runId: string) => void;
  onRefresh?: () => void;
}

function VerifyCard({ verification }: { verification: VerifyResult }) {
  const buildOk = verification.buildOk;
  const previewOk = verification.previewOk;
  const consoleErrors = verification.consoleErrors ?? 0;
  const pageErrors = verification.pageErrors ?? 0;
  // The gate tolerates non-fatal console errors when the run succeeds; only a
  // failed build/preview or page errors mark the verification as failed.
  const failed = buildOk === false || previewOk === false || pageErrors > 0;
  const warned = !failed && consoleErrors > 0;
  const pageMessages = verification.pageErrorMessages ?? [];
  const consoleMessages = verification.consoleErrorMessages ?? [];
  const hasDetails = Boolean(verification.buildOutput) || pageMessages.length > 0 || consoleMessages.length > 0;

  return (
    <section
      className={`verify-card${failed ? ' verify-card-failed' : warned ? ' verify-card-warn' : ''}`}
      data-testid="verify-result"
      data-ok={failed ? 'false' : 'true'}
      data-warn={warned ? 'true' : 'false'}
      aria-label="验证结果"
    >
      <div className="verify-head">
        {failed ? (
          <AlertTriangle size={16} className="verify-icon-bad" aria-hidden="true" />
        ) : warned ? (
          <AlertTriangle size={16} className="verify-icon-warn" aria-hidden="true" />
        ) : (
          <ShieldCheck size={16} className="verify-icon-ok" aria-hidden="true" />
        )}
        <span className="verify-title">验证结果</span>
        <span className="verify-summary">{verificationSummary(verification)}</span>
        {typeof verification.durationMs === 'number' && verification.durationMs > 0 ? (
          <span className="verify-duration">{formatDuration(verification.durationMs)}</span>
        ) : null}
      </div>
      <div className="verify-grid">
        <VerifyCell label="构建" ok={buildOk} />
        <VerifyCell label="预览" ok={previewOk} />
        <span className={`verify-cell ${consoleErrors === 0 ? 'is-ok' : 'is-warn'}`}>
          控制台错误 <strong>{consoleErrors}</strong>
        </span>
        <span className={`verify-cell ${pageErrors === 0 ? 'is-ok' : 'is-bad'}`}>
          页面错误 <strong>{pageErrors}</strong>
        </span>
      </div>
      {hasDetails ? (
        <details className="verify-details">
          <summary>查看验证详情</summary>
          {verification.buildOutput ? (
            <div className="verify-detail-block">
              <span className="verify-detail-label">构建输出</span>
              <pre className="verify-detail-pre">{verification.buildOutput}</pre>
            </div>
          ) : null}
          {pageMessages.length > 0 ? (
            <div className="verify-detail-block">
              <span className="verify-detail-label">页面错误</span>
              <pre className="verify-detail-pre">{pageMessages.join('\n')}</pre>
            </div>
          ) : null}
          {consoleMessages.length > 0 ? (
            <div className="verify-detail-block">
              <span className="verify-detail-label">控制台错误</span>
              <pre className="verify-detail-pre">{consoleMessages.join('\n')}</pre>
            </div>
          ) : null}
        </details>
      ) : null}
    </section>
  );
}

function VerifyCell({ label, ok }: { label: string; ok?: boolean | null }) {
  if (ok === undefined || ok === null) {
    return (
      <span className="verify-cell is-neutral">
        {label} <strong>—</strong>
      </span>
    );
  }
  return (
    <span className={`verify-cell ${ok ? 'is-ok' : 'is-bad'}`}>
      {label} <strong>{ok ? '通过' : '失败'}</strong>
    </span>
  );
}

function stepTone(step: TimelineStep): 'neutral' | 'ok' | 'bad' | 'active' {
  switch (step.type) {
    case 'error':
      return 'bad';
    case 'run_finished':
      return step.status === 'SUCCEEDED' ? 'ok' : step.status === 'CANCELLED' ? 'neutral' : 'bad';
    case 'tool_result':
      return step.toolOk === false ? 'bad' : 'ok';
    case 'verify_result':
      return step.verification &&
        (step.verification.buildOk === false || step.verification.previewOk === false || (step.verification.pageErrors ?? 0) > 0)
        ? 'bad'
        : 'ok';
    case 'version_created':
      return 'ok';
    default:
      return 'neutral';
  }
}

function StepIcon({ step }: { step: TimelineStep }) {
  const tone = stepTone(step);
  switch (step.type) {
    case 'tool_use':
      return <Wrench size={14} aria-hidden="true" />;
    case 'tool_result':
      return tone === 'bad' ? <XCircle size={14} aria-hidden="true" /> : <CheckCircle2 size={14} aria-hidden="true" />;
    case 'verify_result':
      return tone === 'bad' ? <AlertTriangle size={14} aria-hidden="true" /> : <ShieldCheck size={14} aria-hidden="true" />;
    case 'preview_status':
      return <Monitor size={14} aria-hidden="true" />;
    case 'version_created':
      return <GitCommitHorizontal size={14} aria-hidden="true" />;
    case 'error':
      return <AlertTriangle size={14} aria-hidden="true" />;
    case 'run_finished':
      return tone === 'ok' ? <FileCheck2 size={14} aria-hidden="true" /> : tone === 'bad' ? <XCircle size={14} aria-hidden="true" /> : <CircleDot size={14} aria-hidden="true" />;
    default:
      return <CircleDot size={14} aria-hidden="true" />;
  }
}

function TimelineStepRow({ step }: { step: TimelineStep }) {
  const tone = stepTone(step);
  const time = formatClockTime(step.timestamp);
  let title = '';
  let detail = '';
  switch (step.type) {
    case 'run_status':
      title = `状态：${runStatusLabel(step.status)}${step.phase ? ` · ${phaseLabel(step.phase)}` : ''}`;
      detail = step.message ?? '';
      break;
    case 'tool_use':
      title = `调用工具：${toolLabel(step.tool)}`;
      detail = step.toolSummary ?? '';
      break;
    case 'tool_result':
      title = `工具${step.toolOk === false ? '失败' : '完成'}：${toolLabel(step.tool)}${step.durationMs !== null ? `（${formatDuration(step.durationMs)}）` : ''}`;
      detail = step.toolSummary ?? '';
      break;
    case 'verify_result':
      title = `验证结果：${verificationSummary(step.verification)}`;
      detail =
        step.verification && step.verification.buildOk !== undefined
          ? `构建 ${step.verification.buildOk ? '通过' : '失败'} · 预览 ${step.verification.previewOk === false ? '异常' : step.verification.previewOk === true ? '正常' : '—'}`
          : '';
      break;
    case 'preview_status':
      title = `预览状态：${previewStatusLabel(step.preview?.status)}`;
      detail = step.preview?.error ?? '';
      break;
    case 'version_created':
      title = `已保存版本 v${step.versionNo ?? '?'}`;
      detail = step.versionSummary ?? '';
      break;
    case 'error':
      title = `错误${step.errorCode ? `（${step.errorCode}）` : ''}`;
      detail = step.errorMessage ?? '';
      break;
    case 'run_finished':
      title = `运行结束：${runStatusLabel(step.status)}${step.versionNo !== null ? ` · 产出 v${step.versionNo}` : ''}`;
      detail = step.errorMessage ?? '';
      break;
    default:
      title = step.type;
  }
  const itemTitle = detail ? `${title}\n${detail}` : title;
  return (
    <div
      className={`timeline-item timeline-${tone}`}
      data-testid="timeline-item"
      data-event-type={step.type}
      data-seq={step.seq}
      tabIndex={detail ? 0 : undefined}
      title={itemTitle}
    >
      <span className="timeline-icon" aria-hidden="true">
        <StepIcon step={step} />
      </span>
      <div className="timeline-content">
        <div className="timeline-title-row">
          <span className="timeline-title">{title}</span>
          {time ? <span className="timeline-time">{time}</span> : null}
        </div>
        {detail ? (
          <p className="timeline-detail" data-testid="timeline-detail">
            {detail}
          </p>
        ) : null}
      </div>
    </div>
  );
}

/**
 * Run process panel: timeline of the selected/current run (status, tool calls,
 * verification, preview, version, errors) plus the history of recent runs.
 */
export function RunsPanel({
  runs,
  selectedRunId,
  activeRunId,
  activeRunPrompt = null,
  activeRunStatus = null,
  timeline,
  selectedRun,
  onSelectRun,
  onRefresh,
}: RunsPanelProps) {
  const isViewingActive = Boolean(activeRunId) && selectedRunId === activeRunId;
  const status = timeline?.status ?? selectedRun?.status ?? (isViewingActive ? activeRunStatus : null) ?? null;
  const phase = timeline?.phase ?? selectedRun?.phase ?? null;
  const verification = timeline?.verification ?? normalizeVerifyResult(selectedRun?.verification) ?? null;
  const errorMessage = timeline?.error?.message ?? selectedRun?.errorMessage ?? null;
  const errorCode = timeline?.error?.code ?? selectedRun?.errorCode ?? null;
  const prompt = selectedRun?.prompt ?? (isViewingActive ? activeRunPrompt : null) ?? '';
  const resultVersionNo = timeline?.resultVersionNo ?? selectedRun?.resultVersionNo ?? null;
  const steps = timeline?.steps ?? [];
  const active = Boolean(activeRunId);

  return (
    <div className="panel-body">
      <div className="panel-body-head">
        <div>
          <h3 className="panel-subtitle">运行过程</h3>
          <p className="panel-desc">实时展示运行阶段、工具调用摘要、验证结果与错误信息。</p>
        </div>
        {onRefresh ? (
          <button type="button" className="icon-btn" onClick={onRefresh} aria-label="刷新运行记录" title="刷新运行记录">
            <RefreshCw size={15} aria-hidden="true" />
          </button>
        ) : null}
      </div>

      {!selectedRunId ? (
        <div className="panel-empty">还没有运行记录。提交需求后，这里会实时展示构建过程。</div>
      ) : (
        <div className="run-detail" data-testid="run-detail" data-run-id={selectedRunId} data-status={status ?? undefined}>
          <div className="run-detail-head">
            <span className={`badge badge-${runStatusTone(status)}`} data-testid="run-detail-status">
              {!isTerminalRunStatus(status) && status ? <span className="dot dot-active pulse" aria-hidden="true" /> : null}
              {runStatusLabel(status)}
            </span>
            {phase ? <span className="run-phase">{phaseLabel(phase)}</span> : null}
            {resultVersionNo !== null ? <span className="version-pill">产出版本 v{resultVersionNo}</span> : null}
          </div>
          {prompt ? (
            <p className="run-prompt" title={prompt}>
              {prompt}
            </p>
          ) : null}
          <div className="run-meta">
            {selectedRun?.modelName ? <span>模型：{selectedRun.modelName}</span> : null}
            <span>创建：{formatDateTime(selectedRun?.createTime ?? timeline?.startedAt)}</span>
            {selectedRun?.endTime || timeline?.finishedAt ? (
              <span>结束：{formatDateTime(selectedRun?.endTime ?? timeline?.finishedAt)}</span>
            ) : null}
          </div>

          {errorMessage ? (
            <div className="run-error" data-testid="run-error" role="alert">
              <AlertTriangle size={15} aria-hidden="true" />
              <div className="run-error-body">
                <span className="run-error-msg">{errorMessage}</span>
                {errorCode ? <span className="run-error-code">{errorCode}</span> : null}
              </div>
            </div>
          ) : null}

          {verification ? <VerifyCard verification={verification} /> : null}

          <div className="timeline" data-testid="run-timeline" aria-label="运行事件时间线">
            {steps.length === 0 ? (
              <div className="panel-empty">
                {isViewingActive ? (
                  <>
                    <Loader2 size={14} className="spin" aria-hidden="true" /> 正在等待运行事件…
                  </>
                ) : (
                  '暂无事件记录。'
                )}
              </div>
            ) : (
              steps.map((step) => <TimelineStepRow key={`${step.seq}-${step.type}`} step={step} />)
            )}
          </div>
        </div>
      )}

      <div className="run-history-head">
        <h3 className="panel-subtitle">历史运行</h3>
        <span className="section-count">{runs.length} 次</span>
      </div>
      {runs.length === 0 ? (
        <div className="panel-empty">暂无历史运行。</div>
      ) : (
        <div className="run-history" data-testid="run-history">
          {runs.map((run) => {
            const key = runKey(run);
            const isActiveItem = key === activeRunId;
            const isSelected = key === (activeRunId ?? selectedRunId);
            const locked = active && !isActiveItem;
            const promptText = run.prompt || (isActiveItem ? activeRunPrompt ?? '' : '');
            return (
              <button
                key={key}
                type="button"
                className={`run-history-item${isSelected ? ' is-selected' : ''}`}
                data-testid="run-history-item"
                data-run-id={key}
                data-status={run.status}
                data-selected={isSelected ? 'true' : 'false'}
                disabled={locked}
                title={locked ? '当前有运行进行中，请等待结束后再查看历史运行' : '查看这次运行的过程'}
                onClick={() => onSelectRun(key)}
              >
                <span className="run-history-top">
                  <span className={`badge badge-${runStatusTone(run.status)}`}>
                    {!isTerminalRunStatus(run.status) ? <span className="dot dot-active pulse" aria-hidden="true" /> : null}
                    {runStatusLabel(run.status)}
                    {!isTerminalRunStatus(run.status) && isActiveItem ? ` · ${runWaitingHint(run.status, run.phase ?? null)}` : ''}
                  </span>
                  {run.resultVersionNo !== null && run.resultVersionNo !== undefined ? (
                    <span className="version-pill">v{run.resultVersionNo}</span>
                  ) : null}
                  <span className="run-history-time">{formatDateTime(run.createTime)}</span>
                </span>
                <span className="run-history-prompt" title={promptText}>
                  {summarizePrompt(promptText, 60)}
                </span>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
