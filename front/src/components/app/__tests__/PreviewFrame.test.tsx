import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import type { AppTemplatePreviewVO, PreviewVO } from '@/api/app';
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
const TEMPLATE_URL = 'http://localhost:20998';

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

function templatePreview(partial: Partial<AppTemplatePreviewVO> = {}): AppTemplatePreviewVO {
  return {
    templateId: 'tpl-1',
    status: 'RUNNING',
    url: 'http://127.0.0.1:20998',
    port: 20998,
    lastError: null,
    errorCode: null,
    ...partial,
  };
}

function renderTemplateFrame(props: Partial<React.ComponentProps<typeof PreviewFrame>> = {}) {
  const onRetry = vi.fn();
  const onIframeLoad = vi.fn();
  const utils = render(
    <PreviewFrame
      variant="template"
      preview={templatePreview()}
      previewUrl={TEMPLATE_URL}
      iframeKey={0}
      busy={false}
      onRetry={onRetry}
      onIframeLoad={onIframeLoad}
      {...props}
    />,
  );
  return { ...utils, onRetry, onIframeLoad };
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
    expect(iframe).toHaveAttribute(
      'sandbox',
      'allow-scripts allow-same-origin allow-forms allow-pointer-lock',
    );
    expect(iframe).toHaveAttribute('allow', 'pointer-lock');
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

  it('keeps the default app variant free of template-only attributes and copy', () => {
    renderFrame();
    const frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).not.toHaveAttribute('data-preview-kind');
    expect(screen.getByTestId('preview-frame')).toHaveAttribute('title', '应用预览');
    expect(screen.getByText('实时预览')).toBeInTheDocument();
  });
});

describe('PreviewFrame (template variant)', () => {
  it('marks the frame as a template preview and shows the loading overlay until the iframe loads', () => {
    const { onIframeLoad } = renderTemplateFrame();
    const frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).toHaveAttribute('data-preview-kind', 'template');
    expect(frame).toHaveAttribute('data-preview-status', 'RUNNING');
    expect(frame).toHaveAttribute('data-overlay', 'LOADING');

    const iframe = screen.getByTestId('preview-frame');
    expect(iframe).toHaveAttribute('title', '模板体验预览');
    expect(iframe).toHaveAttribute('src', TEMPLATE_URL);
    expect(iframe).toHaveAttribute(
      'sandbox',
      'allow-scripts allow-same-origin allow-forms allow-pointer-lock',
    );
    expect(iframe).toHaveAttribute('allow', 'pointer-lock');
    expect(iframe).toHaveAttribute('referrerpolicy', 'no-referrer');
    expect(iframe.getAttribute('src')).not.toContain('satoken');
    expect(iframe.getAttribute('sandbox')).not.toContain('allow-top-navigation');

    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'LOADING');
    expect(overlay).toHaveTextContent('正在载入模板预览…');
    expect(overlay).toHaveTextContent('正在加载模板工程，请稍候。');
    // Loading overlay has no retry button in the template variant.
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(onIframeLoad).not.toHaveBeenCalled();

    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(onIframeLoad).toHaveBeenCalledTimes(1);
  });

  it('shows the STARTING overlay without an iframe or retry button', () => {
    renderTemplateFrame({
      preview: templatePreview({ status: 'STARTING' }),
      previewUrl: TEMPLATE_URL,
    });
    const frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).toHaveAttribute('data-preview-status', 'STARTING');
    expect(frame).toHaveAttribute('data-overlay', 'STARTING');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STARTING');
    expect(overlay).toHaveTextContent('正在启动模板预览…');
    expect(overlay).toHaveTextContent('首次启动需要安装依赖，可能需要 1–2 分钟，请稍候…');
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.getByText('启动中')).toBeInTheDocument();
  });

  it('shows the preparing overlay for STOPPED without paused, with no iframe and no button', () => {
    renderTemplateFrame({
      preview: templatePreview({ status: 'STOPPED' }),
      previewUrl: TEMPLATE_URL,
    });
    const frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).toHaveAttribute('data-preview-status', 'STOPPED');
    expect(frame).toHaveAttribute('data-overlay', 'STOPPED');
    expect(frame).not.toHaveAttribute('data-paused');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(overlay).not.toHaveAttribute('data-paused');
    expect(overlay).toHaveTextContent('正在准备模板体验环境…');
    expect(overlay).toHaveTextContent('正在准备模板体验环境，请稍候…');
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.getByText('准备中')).toBeInTheDocument();
  });

  it('shows the paused overlay with 继续体验 wired to onRetry', () => {
    const { onRetry } = renderTemplateFrame({
      preview: templatePreview({ status: 'STOPPED' }),
      previewUrl: TEMPLATE_URL,
      paused: true,
    });
    const frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).toHaveAttribute('data-preview-status', 'STOPPED');
    expect(frame).toHaveAttribute('data-overlay', 'STOPPED');
    expect(frame).toHaveAttribute('data-paused', 'true');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(overlay).toHaveAttribute('data-paused', 'true');
    expect(overlay).toHaveTextContent('模板体验已暂停');
    expect(overlay).toHaveTextContent('模板预览已暂停，点击「继续体验」可重新启动并回到同一预览地址。');
    expect(screen.getByText('已暂停')).toBeInTheDocument();
    const action = screen.getByTestId('preview-retry-button');
    expect(action).toHaveTextContent('继续体验');
    fireEvent.click(action);
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('shows the ERROR overlay with lastError, retry and busy state', () => {
    const { onRetry, rerender } = renderTemplateFrame({
      preview: templatePreview({ status: 'ERROR', lastError: 'Docker 不可用：未检测到 Docker' }),
      previewUrl: TEMPLATE_URL,
    });
    let frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).toHaveAttribute('data-preview-status', 'ERROR');
    expect(frame).toHaveAttribute('data-overlay', 'ERROR');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    let overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'ERROR');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('Docker 不可用：未检测到 Docker');
    const retry = screen.getByTestId('preview-retry-button');
    expect(retry).toHaveTextContent('重试');
    fireEvent.click(retry);
    expect(onRetry).toHaveBeenCalledTimes(1);

    rerender(
      <PreviewFrame
        variant="template"
        preview={templatePreview({ status: 'ERROR', lastError: 'Docker 不可用：未检测到 Docker' })}
        previewUrl={TEMPLATE_URL}
        iframeKey={0}
        busy
        onRetry={onRetry}
      />,
    );
    frame = document.querySelector('.browser-frame') as HTMLElement;
    expect(frame).toHaveAttribute('data-preview-status', 'ERROR');
    overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'ERROR');
    const busyRetry = screen.getByTestId('preview-retry-button');
    expect(busyRetry).toBeDisabled();
    expect(busyRetry).toHaveTextContent('正在重试…');
  });

  it('falls back to the default error copy and handles a null template URL without crashing', () => {
    renderTemplateFrame({
      preview: templatePreview({ status: 'ERROR', url: null, port: null, lastError: null }),
      previewUrl: null,
    });
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'ERROR');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('模板体验环境启动失败，请重试。');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');
  });

  it('renders no iframe for a RUNNING template preview without a URL (preparing overlay fallback)', () => {
    renderTemplateFrame({
      preview: templatePreview({ status: 'RUNNING', url: null, port: null }),
      previewUrl: null,
    });
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(overlay).toHaveTextContent('正在准备模板体验环境…');
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
  });
});
