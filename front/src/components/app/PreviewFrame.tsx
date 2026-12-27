'use client';

import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, Globe, Loader2, Pause, Play, Power, RefreshCw, RotateCcw } from 'lucide-react';
import type { PreviewStatus } from '@/api/app';
import { previewOverlayState } from '@/lib/preview';

/**
 * Compatible with both the app `PreviewVO` (`url: string`) and the template
 * `AppTemplatePreviewVO` (`url: string | null`): both are directly assignable.
 */
export type PreviewFrameData = {
  status: PreviewStatus;
  url?: string | null;
  port: number | null;
  lastError?: string | null;
};

export type PreviewFrameVariant = 'app' | 'template';

interface PreviewFrameProps {
  preview: PreviewFrameData | null;
  previewUrl: string | null;
  iframeKey: number;
  busy: boolean;
  onRetry: () => void;
  /** 'app' (default) keeps the existing workbench copy/behaviour untouched. */
  variant?: PreviewFrameVariant;
  /** Only for `variant='template'`: distinguishes "preparing" from "paused". */
  paused?: boolean;
  /** Defaults: `应用预览` (app) / `模板体验预览` (template). */
  iframeTitle?: string;
  /** Called after the preview iframe fires `load` (template experience ready state). */
  onIframeLoad?: () => void;
}

type TemplateOverlay = 'LOADING' | 'STARTING' | 'STOPPED' | 'PAUSED' | 'ERROR';

/**
 * Template-variant overlay mapping (see docs/体验模板体验应用模块设计.md §7.3).
 * The iframe is only mounted while RUNNING with a URL; a RUNNING preview that
 * lost its URL falls back to the preparing overlay.
 */
function templateOverlayState(
  preview: PreviewFrameData | null,
  hasUrl: boolean,
  iframeLoaded: boolean,
  paused: boolean,
): TemplateOverlay | null {
  if (!preview) {
    return 'STOPPED';
  }
  switch (preview.status) {
    case 'ERROR':
      return 'ERROR';
    case 'STARTING':
      return 'STARTING';
    case 'STOPPED':
      return paused ? 'PAUSED' : 'STOPPED';
    case 'RUNNING':
      if (!hasUrl) {
        return 'STOPPED';
      }
      return iframeLoaded ? null : 'LOADING';
    default:
      return null;
  }
}

/**
 * Browser-chrome framed iframe for the generated app or a template preview.
 *
 * Sandbox: scripts + same-origin storage + forms + pointer lock (needed by 3D /
 * FPS previews such as Voxelcraft and Operation Ironhold, which gate movement
 * and mouse look on Pointer Lock). No top navigation, no popups, and the URL
 * never carries `satoken` / platform cookies. Loading, STARTING, ERROR and
 * STOPPED states are covered by an in-frame overlay instead of a white screen.
 *
 * `variant='app'` (default) keeps the original workbench copy and always offers
 * the retry button. `variant='template'` adds the template experience copy,
 * never mounts an iframe outside `RUNNING`, and only offers an action for the
 * paused (`继续体验`) and error (`重试`) overlays.
 */
export function PreviewFrame({
  preview,
  previewUrl,
  iframeKey,
  busy,
  onRetry,
  variant = 'app',
  paused = false,
  iframeTitle,
  onIframeLoad,
}: PreviewFrameProps) {
  const [iframeLoaded, setIframeLoaded] = useState(false);
  const isTemplate = variant === 'template';

  useEffect(() => {
    setIframeLoaded(false);
  }, [iframeKey, previewUrl]);

  const handleLoad = useCallback(() => {
    setIframeLoaded(true);
    onIframeLoad?.();
  }, [onIframeLoad]);

  const status = preview?.status ?? 'STOPPED';
  const hasUrl = Boolean(previewUrl);
  const appOverlay = previewOverlayState(preview, hasUrl, iframeLoaded);
  const templateOverlay = isTemplate ? templateOverlayState(preview, hasUrl, iframeLoaded, paused) : null;

  // `data-overlay` / overlay `data-status` keep the existing value vocabulary;
  // the paused overlay is reported as STOPPED plus `data-paused="true"`.
  const overlayData = isTemplate
    ? templateOverlay === 'PAUSED'
      ? 'STOPPED'
      : templateOverlay
    : appOverlay;
  const overlayKind: TemplateOverlay | 'LOADING' | 'STARTING' | 'STOPPED' | 'ERROR' | null = isTemplate
    ? templateOverlay
    : appOverlay;
  const showOverlay = overlayKind !== null;
  const showIframe = isTemplate ? status === 'RUNNING' && hasUrl : hasUrl;
  const title = iframeTitle ?? (isTemplate ? '模板体验预览' : '应用预览');

  const browserStatusLabel = isTemplate
    ? status === 'RUNNING'
      ? '模板体验中'
      : status === 'STARTING'
        ? '启动中'
        : status === 'ERROR'
          ? '预览异常'
          : paused
            ? '已暂停'
            : '准备中'
    : status === 'RUNNING'
      ? '实时预览'
      : status === 'STARTING'
        ? '启动中'
        : status === 'ERROR'
          ? '预览异常'
          : '已停止';

  let overlayIcon: React.ReactNode;
  let overlayTitle = '';
  let overlayDesc = '';
  let overlayAction: 'retry' | 'continue' | null = null;

  if (isTemplate) {
    switch (overlayKind) {
      case 'LOADING':
        overlayIcon = <Loader2 size={22} className="spin" />;
        overlayTitle = '正在载入模板预览…';
        overlayDesc = '正在加载模板工程，请稍候。';
        break;
      case 'STARTING':
        overlayIcon = <Loader2 size={22} className="spin" />;
        overlayTitle = '正在启动模板预览…';
        overlayDesc = '首次启动需要安装依赖，可能需要 1–2 分钟，请稍候…';
        break;
      case 'STOPPED':
        overlayIcon = <Loader2 size={22} className="spin" />;
        overlayTitle = '正在准备模板体验环境…';
        overlayDesc = '正在准备模板体验环境，请稍候…';
        break;
      case 'PAUSED':
        overlayIcon = <Pause size={22} />;
        overlayTitle = '模板体验已暂停';
        overlayDesc = '模板预览已暂停，点击「继续体验」可重新启动并回到同一预览地址。';
        overlayAction = 'continue';
        break;
      case 'ERROR':
        overlayIcon = <AlertTriangle size={22} />;
        overlayTitle = '模板预览暂不可用';
        overlayDesc = preview?.lastError || '模板体验环境启动失败，请重试。';
        overlayAction = 'retry';
        break;
      default:
        overlayIcon = null;
        break;
    }
  } else if (appOverlay) {
    overlayIcon =
      appOverlay === 'LOADING' || appOverlay === 'STARTING' ? (
        <Loader2 size={22} className="spin" />
      ) : appOverlay === 'ERROR' ? (
        <AlertTriangle size={22} />
      ) : (
        <Power size={22} />
      );
    overlayTitle =
      appOverlay === 'LOADING'
        ? '正在载入预览…'
        : appOverlay === 'STARTING'
          ? '预览启动中…'
          : appOverlay === 'ERROR'
            ? '预览暂不可用'
            : '预览已停止';
    overlayDesc =
      appOverlay === 'LOADING'
        ? '正在从应用运行时加载最新版本，请稍候。'
        : appOverlay === 'STARTING'
          ? '正在启动应用运行时并加载激活版本；首次启动可能需要安装依赖，请稍候…'
          : appOverlay === 'ERROR'
            ? preview?.lastError || '应用运行时启动失败，请重试。'
            : '应用运行时当前未在运行，点击重试启动预览。';
    overlayAction = 'retry';
  }

  return (
    <div
      className="browser-frame"
      data-preview-kind={isTemplate ? 'template' : undefined}
      data-preview-status={status}
      data-overlay={overlayData ?? 'none'}
      data-paused={isTemplate && paused ? 'true' : undefined}
    >
      <div className="browser-bar">
        <span className="browser-dots" aria-hidden="true">
          <span />
          <span />
          <span />
        </span>
        <div className="browser-addr" title={previewUrl ?? '预览地址尚未就绪'}>
          <Globe size={13} aria-hidden="true" />
          <span className="browser-addr-text">{previewUrl ?? '预览地址尚未就绪'}</span>
        </div>
        <span className={`browser-status browser-status-${status.toLowerCase()}`}>
          <span className="dot" aria-hidden="true" />
          {browserStatusLabel}
        </span>
      </div>

      <div className="preview-viewport">
        {showIframe && previewUrl ? (
          <iframe
            key={`${iframeKey}:${previewUrl}`}
            data-testid="preview-frame"
            className="preview-iframe"
            title={title}
            src={previewUrl}
            sandbox="allow-scripts allow-same-origin allow-forms allow-pointer-lock"
            allow="pointer-lock"
            referrerPolicy="no-referrer"
            onLoad={handleLoad}
          />
        ) : null}

        {showOverlay ? (
          <div
            className="preview-overlay"
            data-testid="preview-overlay"
            data-status={overlayData ?? undefined}
            data-paused={isTemplate && overlayKind === 'PAUSED' ? 'true' : undefined}
            role="status"
            aria-live="polite"
          >
            <div className="overlay-card">
              <span
                className={`overlay-icon overlay-icon-${(overlayKind ?? 'stopped').toLowerCase()}${overlayKind === 'PAUSED' ? ' overlay-icon-paused' : ''}`}
                aria-hidden="true"
              >
                {overlayIcon}
              </span>
              <h3 className="overlay-title">{overlayTitle}</h3>
              <p className="overlay-desc">{overlayDesc}</p>
              {overlayAction ? (
                <button
                  type="button"
                  data-testid="preview-retry-button"
                  className="btn btn-primary"
                  onClick={onRetry}
                  disabled={busy}
                >
                  {busy ? (
                    <Loader2 size={15} className="spin" aria-hidden="true" />
                  ) : overlayAction === 'continue' ? (
                    <Play size={15} aria-hidden="true" />
                  ) : appOverlay === 'LOADING' ? (
                    <RefreshCw size={15} aria-hidden="true" />
                  ) : (
                    <RotateCcw size={15} aria-hidden="true" />
                  )}
                  {busy ? '正在重试…' : overlayAction === 'continue' ? '继续体验' : '重试'}
                </button>
              ) : null}
              {preview?.lastError && overlayKind !== 'ERROR' ? (
                <p className="overlay-error-detail">{preview.lastError}</p>
              ) : null}
            </div>
          </div>
        ) : null}
      </div>
    </div>
  );
}
