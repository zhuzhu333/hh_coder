'use client';

import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, Globe, Loader2, Power, RefreshCw, RotateCcw } from 'lucide-react';
import type { PreviewVO } from '@/api/app';
import { previewOverlayState } from '@/lib/preview';

interface PreviewFrameProps {
  preview: PreviewVO | null;
  previewUrl: string | null;
  iframeKey: number;
  busy: boolean;
  onRetry: () => void;
}

/**
 * Browser-chrome framed iframe for the generated app.
 *
 * Sandbox: only scripts + same-origin storage + forms. No top navigation, no
 * popups, and the URL never carries `satoken` / platform cookies. Loading,
 * STARTING, ERROR and STOPPED states are covered by an in-frame overlay with a
 * retry button instead of a white screen.
 */
export function PreviewFrame({ preview, previewUrl, iframeKey, busy, onRetry }: PreviewFrameProps) {
  const [iframeLoaded, setIframeLoaded] = useState(false);

  useEffect(() => {
    setIframeLoaded(false);
  }, [iframeKey, previewUrl]);

  const handleLoad = useCallback(() => {
    setIframeLoaded(true);
  }, []);

  const overlay = previewOverlayState(preview, Boolean(previewUrl), iframeLoaded);
  const status = preview?.status ?? 'STOPPED';

  return (
    <div className="browser-frame" data-preview-status={status} data-overlay={overlay ?? 'none'}>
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
          {status === 'RUNNING'
            ? '实时预览'
            : status === 'STARTING'
              ? '启动中'
              : status === 'ERROR'
                ? '预览异常'
                : '已停止'}
        </span>
      </div>

      <div className="preview-viewport">
        {previewUrl ? (
          <iframe
            key={`${iframeKey}:${previewUrl}`}
            data-testid="preview-frame"
            className="preview-iframe"
            title="应用预览"
            src={previewUrl}
            sandbox="allow-scripts allow-same-origin allow-forms"
            referrerPolicy="no-referrer"
            onLoad={handleLoad}
          />
        ) : null}

        {overlay ? (
          <div
            className="preview-overlay"
            data-testid="preview-overlay"
            data-status={overlay}
            role="status"
            aria-live="polite"
          >
            <div className="overlay-card">
              <span className={`overlay-icon overlay-icon-${overlay.toLowerCase()}`} aria-hidden="true">
                {overlay === 'LOADING' || overlay === 'STARTING' ? (
                  <Loader2 size={22} className="spin" />
                ) : overlay === 'ERROR' ? (
                  <AlertTriangle size={22} />
                ) : (
                  <Power size={22} />
                )}
              </span>
              <h3 className="overlay-title">
                {overlay === 'LOADING'
                  ? '正在载入预览…'
                  : overlay === 'STARTING'
                    ? '预览启动中…'
                    : overlay === 'ERROR'
                      ? '预览暂不可用'
                      : '预览已停止'}
              </h3>
              <p className="overlay-desc">
                {overlay === 'LOADING'
                  ? '正在从应用运行时加载最新版本，请稍候。'
                  : overlay === 'STARTING'
                    ? '正在启动应用运行时并加载激活版本；首次启动可能需要安装依赖，请稍候…'
                    : overlay === 'ERROR'
                      ? preview?.lastError || '应用运行时启动失败，请重试。'
                      : '应用运行时当前未在运行，点击重试启动预览。'}
              </p>
              <button
                type="button"
                data-testid="preview-retry-button"
                className="btn btn-primary"
                onClick={onRetry}
                disabled={busy}
              >
                {busy ? (
                  <Loader2 size={15} className="spin" aria-hidden="true" />
                ) : overlay === 'LOADING' ? (
                  <RefreshCw size={15} aria-hidden="true" />
                ) : (
                  <RotateCcw size={15} aria-hidden="true" />
                )}
                {busy ? '正在重试…' : '重试'}
              </button>
              {preview?.lastError && overlay !== 'ERROR' ? (
                <p className="overlay-error-detail">{preview.lastError}</p>
              ) : null}
            </div>
          </div>
        ) : null}
      </div>
    </div>
  );
}
