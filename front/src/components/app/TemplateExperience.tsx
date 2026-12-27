'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useRef, useState } from 'react';
import {
  AlertTriangle,
  ArrowLeft,
  CheckCircle2,
  ExternalLink,
  Loader2,
  Sparkles,
  X,
} from 'lucide-react';
import { createApp } from '@/api/app';
import { apiErrorCode, apiErrorMessage } from '@/api/client';
import { PreviewFrame, type PreviewFrameData } from '@/components/app/PreviewFrame';
import { useTemplatePreview } from '@/hooks/useTemplatePreview';

const BACK_HREF = '/console/apps#app-templates';
const MODELS_HREF = '/console/models';
const APPS_HREF = '/console/apps';

/** Overlay payload used while the first ensure is still in flight (`loading`). */
const LOADING_PREVIEW: PreviewFrameData = {
  status: 'STOPPED',
  url: null,
  port: null,
  lastError: null,
};

const READY_TEXT =
  '当前为模板体验环境：可自由试玩，不会创建应用或出现在最近应用；试玩数据保存在当前浏览器，同一浏览器多标签共享。';

interface UseErrorState {
  message: string;
  code: string | null;
}

export interface TemplateExperienceProps {
  templateId: string;
  /** Test-only overrides forwarded to `useTemplatePreview`; the route uses defaults. */
  pollIntervalMs?: number;
  renewIntervalMs?: number;
  startTimeoutMs?: number;
  networkBackoffMs?: readonly [number, number];
}

/** `createApp` maps an axios timeout to a readable "请求超时" message (no dedicated code). */
function isCreateTimeout(error: unknown): boolean {
  const code = apiErrorCode(error);
  if (code === 'ECONNABORTED' || code === 'ETIMEDOUT') {
    return true;
  }
  return error instanceof Error && /超时/.test(error.message);
}

/**
 * Template experience page (`/console/templates/{templateId}`).
 *
 * The preview iframe runs on the template's own preview origin (never the
 * platform origin and never with a `satoken`), while "使用此模板" is the only
 * action that creates application data: it calls `POST /apps { templateId }`
 * without a prompt/name and navigates to the new app's workbench.
 */
export function TemplateExperience({
  templateId,
  pollIntervalMs,
  renewIntervalMs,
  startTimeoutMs,
  networkBackoffMs,
}: TemplateExperienceProps) {
  const router = useRouter();
  const {
    meta,
    metaError,
    preview,
    phase,
    iframeLoaded,
    iframeKey,
    refreshing,
    networkTrouble,
    iframeUrl,
    notFoundMessage,
    onIframeLoad,
    retry,
    continueExperience,
  } = useTemplatePreview({
    templateId,
    pollIntervalMs,
    renewIntervalMs,
    startTimeoutMs,
    networkBackoffMs,
  });

  const [creating, setCreating] = useState(false);
  const [useError, setUseError] = useState<UseErrorState | null>(null);
  /** Synchronous re-entry guard: two rapid clicks must never create two apps. */
  const creatingRef = useRef(false);

  const pageError = phase === 'unavailable' || phase === 'notFound';
  const showUseButton = phase !== 'notFound';
  const showNewWindow = phase !== 'notFound';
  const useDisabled = creating || phase === 'loading' || phase === 'unavailable';
  const canOpenNewWindow = phase === 'running' && Boolean(iframeUrl);
  const newWindowHref = canOpenNewWindow && iframeUrl ? iframeUrl : '#';
  const showReady = phase === 'running' && iframeLoaded;
  const title = meta?.name || '模板体验';
  const framePreview: PreviewFrameData = preview ?? LOADING_PREVIEW;

  const handleRetry = () => {
    // A retry / continue is a fresh preview attempt: clear any previous
    // "使用此模板" error banner first (design §7.4 step 5).
    setUseError(null);
    if (phase === 'paused') {
      continueExperience();
    } else {
      retry();
    }
  };

  const handleUseTemplate = async () => {
    if (creatingRef.current || creating) {
      return;
    }
    if (phase === 'loading' || phase === 'unavailable' || phase === 'notFound') {
      return;
    }
    creatingRef.current = true;
    setCreating(true);
    setUseError(null);
    try {
      // Use the template only: no prompt / name so the backend writes the
      // "需要为你来做点什么！" greeting and derives the default app title.
      const result = await createApp({ templateId });
      router.push(`/console/apps/${encodeURIComponent(result.appId)}`);
    } catch (error) {
      const code = apiErrorCode(error);
      if (code === 'A020003') {
        setUseError({ code, message: '尚未启用默认模型，无法创建应用；请先启用默认模型后再试。' });
      } else if (code === 'A020011') {
        setUseError({ code, message: '所选应用模板不存在或已失效，请返回模板列表重新选择。' });
      } else if (code === 'A020001') {
        setUseError({ code, message: apiErrorMessage(error, '已有构建任务进行中，请稍后重试。') });
      } else if (isCreateTimeout(error)) {
        // The backend may still finish creation: never auto-retry, ask the user
        // to check recent apps first to avoid duplicate applications.
        setUseError({ code: 'CREATE_TIMEOUT', message: '创建耗时较长，请先返回/刷新最近应用确认，避免重复创建。' });
      } else {
        setUseError({ code, message: apiErrorMessage(error, '使用模板创建应用失败，请稍后重试。') });
      }
    } finally {
      creatingRef.current = false;
      setCreating(false);
    }
  };

  return (
    <div
      className="workbench-page template-experience-page"
      data-testid="template-experience-page"
      data-phase={phase}
      data-template-id={templateId}
    >
      <header className="workbench-header">
        <div className="wb-title-group">
          <Link
            href={BACK_HREF}
            className="icon-btn wb-back"
            data-testid="template-experience-back"
            aria-label="返回应用模板列表"
            title="返回应用模板列表"
          >
            <ArrowLeft size={18} aria-hidden="true" />
          </Link>
          <div className="wb-title-text">
            <h1 className="wb-name" data-testid="template-experience-title" title={title}>
              {title}
            </h1>
            <div className="wb-sub">
              <span className="badge badge-info template-experience-badge">模板体验</span>
              {meta ? (
                <span className="wb-template" data-testid="template-experience-source">
                  来自 {meta.sourceAppName || '应用模板'}
                </span>
              ) : null}
              {meta && meta.sourceVersionNo != null ? (
                <span className="badge badge-success wb-version-badge" data-testid="template-experience-version">
                  v{meta.sourceVersionNo}
                </span>
              ) : null}
              {meta ? (
                <span className="wb-template" data-testid="template-experience-file-count">
                  {meta.fileCount ?? 0} 个文件
                </span>
              ) : null}
            </div>
          </div>
        </div>
        <div className="wb-actions">
          {showUseButton ? (
            <button
              type="button"
              className="btn btn-primary btn-sm"
              data-testid="template-experience-use"
              onClick={() => void handleUseTemplate()}
              disabled={useDisabled}
              title={
                creating
                  ? '正在创建应用…'
                  : phase === 'loading'
                    ? '正在准备模板体验环境…'
                    : phase === 'unavailable'
                      ? '模板暂不可用，无法使用此模板创建应用'
                      : '使用此模板创建应用'
              }
            >
              {creating ? (
                <Loader2 size={14} className="spin" aria-hidden="true" />
              ) : (
                <Sparkles size={14} aria-hidden="true" />
              )}
              {creating ? '正在创建应用…' : '使用此模板'}
            </button>
          ) : null}
          {showNewWindow ? (
            <a
              className="btn btn-secondary btn-sm"
              data-testid="template-experience-new-window"
              href={newWindowHref}
              target="_blank"
              rel="noopener noreferrer"
              aria-disabled={canOpenNewWindow ? undefined : true}
              title={canOpenNewWindow ? '在新窗口打开模板预览' : '模板预览就绪后可在新窗口打开'}
              onClick={(event) => {
                if (!canOpenNewWindow) {
                  event.preventDefault();
                }
              }}
            >
              <ExternalLink size={14} aria-hidden="true" />
              在新窗口打开
            </a>
          ) : null}
        </div>
      </header>

      <div className="template-experience-body">
        {metaError && !pageError ? (
          <div
            className="banner banner-error template-experience-meta-error"
            role="status"
            data-testid="template-experience-meta-error"
          >
            <AlertTriangle size={16} aria-hidden="true" />
            <span className="banner-text">{metaError}</span>
          </div>
        ) : null}

        {showReady ? (
          <div
            className="banner banner-info template-experience-ready"
            role="status"
            data-testid="template-experience-ready"
          >
            <CheckCircle2 size={16} aria-hidden="true" />
            <span className="banner-text">{READY_TEXT}</span>
          </div>
        ) : null}

        {networkTrouble ? (
          <div
            className="banner banner-info template-experience-notice"
            role="status"
            data-testid="template-experience-network-notice"
          >
            <Loader2 size={16} className="spin" aria-hidden="true" />
            <span className="banner-text">预览服务连接中断，正在重试…</span>
          </div>
        ) : null}

        {useError ? (
          <div
            className="banner banner-error template-use-error"
            role="alert"
            data-testid="template-use-error"
            data-code={useError.code ?? 'UNKNOWN'}
          >
            <AlertTriangle size={16} aria-hidden="true" />
            <span className="banner-text">{useError.message}</span>
            {useError.code === 'A020003' ? (
              <Link href={MODELS_HREF} className="btn btn-secondary btn-sm" data-testid="template-use-models-link">
                去配置模型
              </Link>
            ) : null}
            {useError.code === 'A020011' ? (
              <Link href={BACK_HREF} className="btn btn-secondary btn-sm" data-testid="template-use-back-link">
                返回模板列表
              </Link>
            ) : null}
            {useError.code === 'CREATE_TIMEOUT' ? (
              <Link href={APPS_HREF} className="btn btn-secondary btn-sm" data-testid="template-use-recent-link">
                查看最近应用
              </Link>
            ) : null}
            <button
              type="button"
              className="icon-btn"
              aria-label="关闭提示"
              title="关闭提示"
              onClick={() => setUseError(null)}
            >
              <X size={15} aria-hidden="true" />
            </button>
          </div>
        ) : null}

        {pageError ? (
          <div
            className="workbench-error template-experience-error"
            role="alert"
            data-testid="template-experience-error"
            data-error-kind={phase === 'unavailable' ? 'unavailable' : 'notFound'}
          >
            <span className="template-experience-error-icon" aria-hidden="true">
              <AlertTriangle size={26} />
            </span>
            <h2 className="workbench-error-title" data-testid="template-error-title">
              {phase === 'unavailable' ? '模板暂不可用' : '模板不存在或无权访问'}
            </h2>
            {phase === 'unavailable' ? (
              <p className="workbench-error-desc" data-testid="template-error-desc">
                模板快照缺失或损坏，暂时无法体验。请返回模板列表，或稍后重试。
              </p>
            ) : (
              <p className="workbench-error-desc" data-testid="template-error-desc">
                {notFoundMessage || '该模板可能已被删除，或不属于当前账号。'}
              </p>
            )}
            {phase === 'unavailable' && preview?.lastError ? (
              <p className="overlay-error-detail" data-testid="template-error-detail">
                {preview.lastError}
              </p>
            ) : null}
            <div className="workbench-error-actions">
              <Link
                href={BACK_HREF}
                className="btn btn-secondary"
                data-testid="template-error-back"
                aria-label="返回应用模板列表"
              >
                <ArrowLeft size={15} aria-hidden="true" />
                返回应用模板
              </Link>
            </div>
          </div>
        ) : (
          <PreviewFrame
            variant="template"
            preview={framePreview}
            previewUrl={iframeUrl}
            iframeKey={iframeKey}
            busy={refreshing}
            paused={phase === 'paused'}
            onRetry={handleRetry}
            onIframeLoad={onIframeLoad}
            iframeTitle="模板体验预览"
          />
        )}
      </div>
    </div>
  );
}
