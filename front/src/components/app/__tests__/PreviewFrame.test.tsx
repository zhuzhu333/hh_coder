import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import type { PreviewVO } from '@/api/app';
import { PreviewFrame } from '@/components/app/PreviewFrame';
import { previewOverlayState } from '@/lib/preview';

function preview(partial: Partial<PreviewVO>): PreviewVO {
  return {
    status: 'RUNNING',
    url: 'http://127.0.0.1:20001',
    port: 20001,
    activeVersionId: 'v1',
    lastError: null,
    ...partial,
  };
}

const PREVIEW_URL = 'http://localhost:20001';

function renderFrame(props: Partial<React.ComponentProps<typeof PreviewFrame>> = {}) {
  const onRetry = vi.fn();
  const utils = render(
    <PreviewFrame
      preview={preview({})}
      previewUrl={PREVIEW_URL}
      iframeKey={0}
      busy={false}
      onRetry={onRetry}
      {...props}
    />,
  );
  return { ...utils, onRetry };
}

describe('previewOverlayState', () => {
  it('derives the overlay state from the preview status, URL and iframe load state', () => {
    expect(previewOverlayState(null, false, false)).toBe('LOADING');
    expect(previewOverlayState(preview({ status: 'STARTING' }), false, false)).toBe('STARTING');
    expect(previewOverlayState(preview({ status: 'ERROR' }), true, false)).toBe('ERROR');
    expect(previewOverlayState(preview({ status: 'STOPPED' }), true, false)).toBe('STOPPED');
    expect(previewOverlayState(preview({ status: 'RUNNING' }), true, false)).toBe('LOADING');
    expect(previewOverlayState(preview({ status: 'RUNNING' }), true, true)).toBeNull();
    expect(previewOverlayState(preview({ status: 'RUNNING' }), false, false)).toBe('STOPPED');
  });
});

describe('PreviewFrame', () => {
  it('shows the STARTING overlay and retry button while the runtime starts', () => {
    const { onRetry } = renderFrame({ preview: preview({ status: 'STARTING', lastError: null }) });
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STARTING');
    expect(overlay).toHaveTextContent('预览启动中');
    const retry = screen.getByTestId('preview-retry-button');
    expect(retry).toBeEnabled();
    fireEvent.click(retry);
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('shows the ERROR overlay with the backend error message and retries', () => {
    const { onRetry } = renderFrame({
      preview: preview({ status: 'ERROR', lastError: '应用运行时不可用：端口被占用' }),
    });
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'ERROR');
    expect(overlay).toHaveTextContent('预览暂不可用');
    expect(overlay).toHaveTextContent('应用运行时不可用：端口被占用');
    const retry = screen.getByTestId('preview-retry-button');
    fireEvent.click(retry);
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('shows the STOPPED overlay with a retry button', () => {
    const { onRetry } = renderFrame({ preview: preview({ status: 'STOPPED', lastError: null }) });
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(overlay).toHaveTextContent('预览已停止');
    fireEvent.click(screen.getByTestId('preview-retry-button'));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('disables the retry button while a retry is in flight', () => {
    renderFrame({ preview: preview({ status: 'ERROR', lastError: 'boom' }), busy: true });
    expect(screen.getByTestId('preview-retry-button')).toBeDisabled();
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('正在重试');
  });

  it('renders a sandboxed iframe without platform credentials and hides the overlay once loaded', () => {
    renderFrame();
    const iframe = screen.getByTestId('preview-frame');
    expect(iframe.tagName).toBe('IFRAME');
    expect(iframe).toHaveAttribute('src', PREVIEW_URL);
    expect(iframe).toHaveAttribute('sandbox', 'allow-scripts allow-same-origin allow-forms');
    expect(iframe).toHaveAttribute('referrerpolicy', 'no-referrer');
    expect(iframe.getAttribute('sandbox')).not.toContain('allow-top-navigation');
    expect(iframe.getAttribute('src')).not.toContain('satoken');

    // RUNNING but the iframe has not fired load yet -> loading overlay
    expect(screen.getByTestId('preview-overlay')).toHaveAttribute('data-status', 'LOADING');

    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
  });

  it('treats a RUNNING preview without a URL as unavailable (STOPPED overlay) and renders no iframe', () => {
    renderFrame({ preview: preview({ status: 'RUNNING', url: '', port: null }), previewUrl: null });
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-overlay')).toHaveAttribute('data-status', 'STOPPED');
    expect(screen.getByTestId('preview-retry-button')).toBeInTheDocument();
  });

  it('re-shows the loading overlay when the iframe key changes (version switch / preview refresh)', () => {
    const { rerender, onRetry } = renderFrame();
    fireEvent.load(screen.getByTestId('preview-frame'));
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();

    rerender(
      <PreviewFrame
        preview={preview({})}
        previewUrl={PREVIEW_URL}
        iframeKey={1}
        busy={false}
        onRetry={onRetry}
      />,
    );
    expect(screen.getByTestId('preview-overlay')).toHaveAttribute('data-status', 'LOADING');
    expect(screen.getByTestId('preview-frame')).toHaveAttribute('src', PREVIEW_URL);
  });
});
