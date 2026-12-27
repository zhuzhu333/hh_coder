import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, createEvent, fireEvent, render, screen, within } from '@testing-library/react';
import type { AppTemplatePreviewVO, AppTemplateVO, CreateAppResult } from '@/api/app';
import { ApiError } from '@/api/client';
import { createApp, getAppTemplate, getAppTemplatePreview } from '@/api/app';
import { TemplateExperience } from '@/components/app/TemplateExperience';
import {
  NETWORK_BACKOFF_MS,
  POLL_INTERVAL_MS,
  RENEW_INTERVAL_MS,
  START_TIMEOUT_MS,
} from '@/hooks/useTemplatePreview';
import { routerMock } from '@/test/mocks/next-navigation';

vi.mock('@/api/app', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/app')>();
  return {
    ...actual,
    createApp: vi.fn(),
    getAppTemplate: vi.fn(),
    getAppTemplatePreview: vi.fn(),
  };
});

const mockedGetAppTemplate = vi.mocked(getAppTemplate);
const mockedGetAppTemplatePreview = vi.mocked(getAppTemplatePreview);
const mockedCreateApp = vi.mocked(createApp);

const TEMPLATE_ID = 'tpl-1';
const PREVIEW_URL = 'http://127.0.0.1:20998';
/** `resolvePreviewUrl` rewrites the loopback backend URL to the current host. */
const RESOLVED_PREVIEW_URL = 'http://localhost:20998';
const READY_TEXT =
  '当前为模板体验环境：可自由试玩，不会创建应用或出现在最近应用；试玩数据保存在当前浏览器，同一浏览器多标签共享。';

function meta(partial: Partial<AppTemplateVO> = {}): AppTemplateVO {
  return {
    id: TEMPLATE_ID,
    name: '我的 2048 模板',
    sourceAppId: 'app-1',
    sourceAppName: '我的 2048',
    sourceVersionId: 'ver-1',
    sourceVersionNo: 2,
    fileCount: 12,
    sizeBytes: 4096,
    hasThumbnail: true,
    createTime: '2026-12-25T00:00:00Z',
    updateTime: '2026-12-25T00:00:00Z',
    ...partial,
  };
}

function tplPreview(partial: Partial<AppTemplatePreviewVO> = {}): AppTemplatePreviewVO {
  return {
    templateId: TEMPLATE_ID,
    status: 'RUNNING',
    url: PREVIEW_URL,
    port: 20998,
    lastError: null,
    errorCode: null,
    ...partial,
  };
}

function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

/** Flush pending microtasks inside `act` (fake timers do not advance here). */
async function flushMicrotasks(): Promise<void> {
  await act(async () => {
    for (let i = 0; i < 6; i += 1) {
      await Promise.resolve();
    }
  });
}

/** Advance fake timers and let the resulting async state machine settle. */
async function advance(ms: number): Promise<void> {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms);
  });
  await flushMicrotasks();
}

async function renderExperience(props: Partial<React.ComponentProps<typeof TemplateExperience>> = {}) {
  const utils = render(<TemplateExperience templateId={TEMPLATE_ID} {...props} />);
  await flushMicrotasks();
  return utils;
}

function page(): HTMLElement {
  return screen.getByTestId('template-experience-page');
}

beforeEach(() => {
  vi.useFakeTimers();
  routerMock.push.mockReset();
  mockedGetAppTemplate.mockReset();
  mockedGetAppTemplatePreview.mockReset();
  mockedCreateApp.mockReset();
  mockedGetAppTemplate.mockResolvedValue(meta());
  mockedGetAppTemplatePreview.mockResolvedValue(tplPreview({ status: 'RUNNING' }));
  mockedCreateApp.mockResolvedValue({ appId: 'app-new' });
});

afterEach(() => {
  vi.useRealTimers();
});

describe('TemplateExperience', () => {
  it('exposes the design constants for poll, renew, start timeout and network backoff', () => {
    expect(POLL_INTERVAL_MS).toBe(1500);
    expect(RENEW_INTERVAL_MS).toBe(60_000);
    expect(START_TIMEOUT_MS).toBe(420_000);
    expect(NETWORK_BACKOFF_MS).toEqual([5_000, 10_000]);
  });

  it('1. renders the loading state while meta + first ensure are in flight', async () => {
    mockedGetAppTemplate.mockReturnValue(new Promise<AppTemplateVO>(() => {}));
    mockedGetAppTemplatePreview.mockReturnValue(new Promise<AppTemplatePreviewVO>(() => {}));
    render(<TemplateExperience templateId={TEMPLATE_ID} />);
    await flushMicrotasks();

    expect(page()).toHaveAttribute('data-phase', 'loading');
    expect(screen.getByTestId('template-experience-title')).toHaveTextContent('模板体验');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('正在准备模板体验环境…');
    expect(overlay).toHaveTextContent('正在准备模板体验环境，请稍候…');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-use')).toBeDisabled();
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('aria-disabled', 'true');

    expect(mockedGetAppTemplate).toHaveBeenCalledTimes(1);
    expect(mockedGetAppTemplate.mock.calls[0][0]).toBe(TEMPLATE_ID);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(1);
    expect(mockedGetAppTemplatePreview.mock.calls[0][0]).toBe(TEMPLATE_ID);
    expect(mockedGetAppTemplatePreview.mock.calls[0][1]).toBe(true);
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('2. transitions STARTING -> RUNNING, renders the preview iframe and shows the ready banner after load', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'starting');
    let overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STARTING');
    expect(overlay).toHaveTextContent('正在启动模板预览…');
    expect(overlay).toHaveTextContent('首次启动需要安装依赖，可能需要 1–2 分钟，请稍候…');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByTestId('template-experience-use')).toBeEnabled();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(1);

    // No poll before 1.5s.
    await advance(1499);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(1);

    await advance(1);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    expect(mockedGetAppTemplatePreview.mock.calls[1][0]).toBe(TEMPLATE_ID);
    expect(mockedGetAppTemplatePreview.mock.calls[1][1]).toBe(false);
    expect(page()).toHaveAttribute('data-phase', 'running');

    const iframe = screen.getByTestId('preview-frame');
    expect(iframe.tagName).toBe('IFRAME');
    expect(iframe).toHaveAttribute('src', RESOLVED_PREVIEW_URL);
    expect(iframe.getAttribute('src')).not.toContain('satoken');
    expect(iframe).toHaveAttribute(
      'sandbox',
      'allow-scripts allow-same-origin allow-forms allow-pointer-lock',
    );
    expect(iframe).toHaveAttribute('allow', 'pointer-lock');
    expect(iframe).toHaveAttribute('referrerpolicy', 'no-referrer');
    expect(iframe).toHaveAttribute('title', '模板体验预览');
    expect(iframe.getAttribute('sandbox')).not.toContain('allow-top-navigation');

    // RUNNING but not loaded yet: loading overlay, no ready banner yet.
    overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'LOADING');
    expect(overlay).toHaveTextContent('正在载入模板预览…');
    expect(screen.queryByTestId('template-experience-ready')).not.toBeInTheDocument();

    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    const ready = screen.getByTestId('template-experience-ready');
    expect(ready).toHaveTextContent(READY_TEXT);
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('3. covers the iframe with a loading overlay until load fires, then hides it', async () => {
    await renderExperience();
    expect(page()).toHaveAttribute('data-phase', 'running');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('正在载入模板预览…');
    expect(overlay).toHaveTextContent('正在加载模板工程，请稍候。');
    expect(screen.queryByTestId('template-experience-ready')).not.toBeInTheDocument();

    const iframe = screen.getByTestId('preview-frame');
    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBe(iframe);
  });

  it('4. pauses when the 60s renew returns STOPPED and resumes via 继续体验 (ensure, refresh=true)', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'STOPPED', url: PREVIEW_URL, port: 20998 }))
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }));
    await renderExperience();
    await advance(1500);
    fireEvent.load(screen.getByTestId('preview-frame'));
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();

    await advance(60_000);
    expect(page()).toHaveAttribute('data-phase', 'paused');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板体验已暂停');
    expect(overlay).toHaveTextContent('模板预览已暂停，点击「继续体验」可重新启动并回到同一预览地址。');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(overlay).toHaveAttribute('data-paused', 'true');
    const continueButton = screen.getByTestId('preview-retry-button');
    expect(continueButton).toHaveTextContent('继续体验');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-ready')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('aria-disabled', 'true');
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(3);

    // Paused does not auto-poll or auto-ensure.
    await advance(60_000);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(3);

    fireEvent.click(continueButton);
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(4);
    expect(mockedGetAppTemplatePreview.mock.calls[3][0]).toBe(TEMPLATE_ID);
    expect(mockedGetAppTemplatePreview.mock.calls[3][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'starting');
    expect(screen.getByTestId('preview-overlay')).toHaveTextContent('正在启动模板预览…');
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('5a. shows a retryable error overlay when the first ensure returns a runtime ERROR and recovers on retry', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(
        tplPreview({ status: 'ERROR', lastError: 'Docker 不可用：未检测到 Docker', errorCode: 'B020001' }),
      )
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }));
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'error');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'ERROR');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('Docker 不可用：未检测到 Docker');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-network-notice')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-use')).toBeEnabled();
    const retry = screen.getByTestId('preview-retry-button');
    expect(retry).toHaveTextContent('重试');

    fireEvent.click(retry);
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    expect(mockedGetAppTemplatePreview.mock.calls[1][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'starting');
    expect(screen.getByTestId('preview-overlay')).toHaveTextContent('正在启动模板预览…');
  });

  it('5b. shows a retryable error overlay when the running renew returns a transient ERROR and recovers via ensure', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }))
      .mockResolvedValueOnce(
        tplPreview({
          status: 'ERROR',
          lastError: '模板预览健康检查失败，请点击重试恢复',
          errorCode: 'B020001',
        }),
      )
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();
    await advance(1500);
    fireEvent.load(screen.getByTestId('preview-frame'));

    await advance(60_000);
    expect(page()).toHaveAttribute('data-phase', 'error');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('模板预览健康检查失败，请点击重试恢复');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-network-notice')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');

    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(4);
    expect(mockedGetAppTemplatePreview.mock.calls[3][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toHaveAttribute('src', RESOLVED_PREVIEW_URL);
  });

  it('6. renders a page-level unavailable card for ERROR/A020012 without iframe, retry or usable create button', async () => {
    mockedGetAppTemplatePreview.mockResolvedValue(
      tplPreview({
        status: 'ERROR',
        url: null,
        port: null,
        lastError: '模板暂不可用：模板快照缺失或已损坏',
        errorCode: 'A020012',
      }),
    );
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'unavailable');
    const card = screen.getByTestId('template-experience-error');
    expect(card).toHaveAttribute('data-error-kind', 'unavailable');
    expect(within(card).getByTestId('template-error-title')).toHaveTextContent('模板暂不可用');
    expect(within(card).getByTestId('template-error-desc')).toHaveTextContent(
      '模板快照缺失或损坏，暂时无法体验。请返回模板列表，或稍后重试。',
    );
    expect(within(card).getByTestId('template-error-detail')).toHaveTextContent('模板暂不可用：模板快照缺失或已损坏');
    expect(within(card).getByTestId('template-error-back')).toHaveAttribute('href', '/console/apps#app-templates');
    expect(within(card).getByTestId('template-error-back')).toHaveTextContent('返回应用模板');

    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-ready')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-use')).toBeDisabled();
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByTestId('template-experience-back')).toHaveAttribute('href', '/console/apps#app-templates');
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('7a. treats an A020011 from the template detail call as notFound (no iframe, retry or create button)', async () => {
    mockedGetAppTemplate.mockRejectedValue(new ApiError('模板不存在或无权访问', 'A020011'));
    mockedGetAppTemplatePreview.mockResolvedValue(tplPreview({ status: 'RUNNING' }));
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'notFound');
    const card = screen.getByTestId('template-experience-error');
    expect(card).toHaveAttribute('data-error-kind', 'notFound');
    expect(within(card).getByTestId('template-error-title')).toHaveTextContent('模板不存在或无权访问');
    expect(within(card).getByTestId('template-error-desc')).toHaveTextContent('模板不存在或无权访问');
    expect(within(card).getByTestId('template-error-back')).toHaveAttribute('href', '/console/apps#app-templates');
    expect(screen.getByTestId('template-experience-back')).toHaveAttribute('href', '/console/apps#app-templates');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-use')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-new-window')).not.toBeInTheDocument();
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('7b. treats an A020011 thrown by the preview ensure as notFound', async () => {
    mockedGetAppTemplatePreview.mockRejectedValue(new ApiError('模板不存在或无权访问', 'A020011'));
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'notFound');
    const card = screen.getByTestId('template-experience-error');
    expect(within(card).getByTestId('template-error-title')).toHaveTextContent('模板不存在或无权访问');
    expect(screen.queryByTestId('template-experience-use')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-back')).toHaveAttribute('href', '/console/apps#app-templates');
  });

  it('8. creates the app with { templateId } only, disables the button while creating and navigates on success', async () => {
    const pending = deferred<CreateAppResult>();
    mockedCreateApp.mockReturnValueOnce(pending.promise);
    await renderExperience();
    const useButton = screen.getByTestId('template-experience-use');
    expect(useButton).toBeEnabled();
    expect(useButton).toHaveTextContent('使用此模板');

    fireEvent.click(useButton);
    expect(useButton).toBeDisabled();
    expect(useButton).toHaveTextContent('正在创建应用…');
    expect(mockedCreateApp).toHaveBeenCalledTimes(1);
    expect(mockedCreateApp).toHaveBeenCalledWith({ templateId: TEMPLATE_ID });
    expect(Object.keys(mockedCreateApp.mock.calls[0][0])).toEqual(['templateId']);
    expect(routerMock.push).not.toHaveBeenCalled();

    // Double click while creating must not create a second app.
    fireEvent.click(useButton);
    expect(mockedCreateApp).toHaveBeenCalledTimes(1);

    await act(async () => {
      pending.resolve({ appId: 'app-new' });
      await pending.promise;
    });
    await flushMicrotasks();
    expect(routerMock.push).toHaveBeenCalledTimes(1);
    expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new');
  });

  it('9. keeps the preview and shows the A020003 banner with a models link when no default model is enabled', async () => {
    mockedCreateApp.mockRejectedValue(new ApiError('请先在模型配置中启用默认模型', 'A020003'));
    await renderExperience();
    const useButton = screen.getByTestId('template-experience-use');

    fireEvent.click(useButton);
    await flushMicrotasks();

    const banner = screen.getByTestId('template-use-error');
    expect(banner).toHaveAttribute('role', 'alert');
    expect(banner).toHaveAttribute('data-code', 'A020003');
    expect(banner).toHaveTextContent('尚未启用默认模型，无法创建应用；请先启用默认模型后再试。');
    const modelsLink = within(banner).getByRole('link', { name: '去配置模型' });
    expect(modelsLink).toHaveAttribute('href', '/console/models');
    expect(routerMock.push).not.toHaveBeenCalled();
    // The experience itself keeps running and the button is usable again.
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(useButton).toBeEnabled();

    fireEvent.click(useButton);
    await flushMicrotasks();
    expect(mockedCreateApp).toHaveBeenCalledTimes(2);
    expect(screen.getByTestId('template-use-error')).toHaveTextContent('尚未启用默认模型');
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('10a. maps A020011 from POST /apps to a banner with a return link and keeps the preview alive', async () => {
    mockedCreateApp.mockRejectedValue(new ApiError('所选应用模板不存在或已失效', 'A020011'));
    await renderExperience();
    fireEvent.click(screen.getByTestId('template-experience-use'));
    await flushMicrotasks();

    const banner = screen.getByTestId('template-use-error');
    expect(banner).toHaveAttribute('data-code', 'A020011');
    expect(banner).toHaveTextContent('所选应用模板不存在或已失效，请返回模板列表重新选择。');
    expect(within(banner).getByRole('link', { name: '返回模板列表' })).toHaveAttribute(
      'href',
      '/console/apps#app-templates',
    );
    expect(routerMock.push).not.toHaveBeenCalled();
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(page()).toHaveAttribute('data-phase', 'running');
  });

  it('10b. maps A020001, generic and timeout failures from POST /apps to readable banners without navigating', async () => {
    await renderExperience();
    const useButton = screen.getByTestId('template-experience-use');

    // A020001 (build busy): backend/fallback message.
    mockedCreateApp.mockRejectedValueOnce(new ApiError('应用正在构建中，请稍后重试', 'A020001'));
    fireEvent.click(useButton);
    await flushMicrotasks();
    expect(screen.getByTestId('template-use-error')).toHaveAttribute('data-code', 'A020001');
    expect(screen.getByTestId('template-use-error')).toHaveTextContent('应用正在构建中，请稍后重试');
    expect(routerMock.push).not.toHaveBeenCalled();

    // Generic error: apiErrorMessage message.
    mockedCreateApp.mockRejectedValueOnce(new ApiError('服务暂时不可用，请稍后重试', 'B020005'));
    fireEvent.click(useButton);
    await flushMicrotasks();
    expect(screen.getByTestId('template-use-error')).toHaveAttribute('data-code', 'B020005');
    expect(screen.getByTestId('template-use-error')).toHaveTextContent('服务暂时不可用，请稍后重试');

    // Network failure: apiErrorMessage message.
    mockedCreateApp.mockRejectedValueOnce(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'));
    fireEvent.click(useButton);
    await flushMicrotasks();
    expect(screen.getByTestId('template-use-error')).toHaveTextContent('网络连接失败，请确认后端服务已启动');

    // Timeout: dedicated copy + "查看最近应用" link, never auto-retried.
    mockedCreateApp.mockRejectedValueOnce(new ApiError('请求超时，请稍后重试', 'NETWORK_ERROR'));
    fireEvent.click(useButton);
    await flushMicrotasks();
    const banner = screen.getByTestId('template-use-error');
    expect(banner).toHaveAttribute('data-code', 'CREATE_TIMEOUT');
    expect(banner).toHaveTextContent('创建耗时较长，请先返回/刷新最近应用确认，避免重复创建。');
    expect(within(banner).getByRole('link', { name: '查看最近应用' })).toHaveAttribute('href', '/console/apps');
    expect(mockedCreateApp).toHaveBeenCalledTimes(4);
    expect(routerMock.push).not.toHaveBeenCalled();
    // The preview survives every failed creation attempt.
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(page()).toHaveAttribute('data-phase', 'running');
  });

  it('11. enables the new-window link only while RUNNING and points it at the token-free preview URL', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();

    const back = screen.getByTestId('template-experience-back');
    expect(back).toHaveAttribute('href', '/console/apps#app-templates');
    expect(back).toHaveAccessibleName('返回应用模板列表');

    let newWindow = screen.getByTestId('template-experience-new-window');
    expect(newWindow).toHaveTextContent('在新窗口打开');
    expect(newWindow).toHaveAttribute('aria-disabled', 'true');
    expect(newWindow).toHaveAttribute('href', '#');
    const blockedClick = createEvent.click(newWindow);
    fireEvent(newWindow, blockedClick);
    expect(blockedClick.defaultPrevented).toBe(true);

    await advance(1500);
    newWindow = screen.getByTestId('template-experience-new-window');
    expect(newWindow).toHaveAttribute('href', RESOLVED_PREVIEW_URL);
    expect(newWindow).toHaveAttribute('target', '_blank');
    expect(newWindow).toHaveAttribute('rel', 'noopener noreferrer');
    expect(newWindow).not.toHaveAttribute('aria-disabled');
    expect(newWindow.getAttribute('href')).not.toContain('satoken');
    expect(screen.getByTestId('template-experience-back')).toHaveAttribute('href', '/console/apps#app-templates');
  });

  it('12a. shows a retryable error when the first ensure fails with a network error and recovers via retry', async () => {
    mockedGetAppTemplatePreview
      .mockRejectedValueOnce(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'))
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'error');
    let overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('网络连接失败，请确认后端服务已启动');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');

    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    expect(mockedGetAppTemplatePreview.mock.calls[1][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'starting');
    overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('正在启动模板预览…');

    await advance(1500);
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
  });

  it('12b. shows a retryable error when a starting poll fails with a network error and recovers via retry', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockRejectedValueOnce(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();
    expect(page()).toHaveAttribute('data-phase', 'starting');

    await advance(1500);
    expect(page()).toHaveAttribute('data-phase', 'error');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('网络连接失败，请确认后端服务已启动');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');

    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
  });

  it('13a. keeps the iframe and shows a non-blocking notice on renew network failures (5s/10s backoff), then clears it', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }))
      .mockRejectedValueOnce(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'))
      .mockRejectedValueOnce(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'));
    await renderExperience();
    await advance(1500);
    const iframe = screen.getByTestId('preview-frame');
    fireEvent.load(iframe);
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();

    await advance(60_000);
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toBe(iframe);
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();
    let notice = screen.getByTestId('template-experience-network-notice');
    expect(notice).toHaveTextContent('预览服务连接中断，正在重试…');
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(3);

    // First retry after 5s: still failing, iframe is not torn down.
    await advance(5_000);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(4);
    notice = screen.getByTestId('template-experience-network-notice');
    expect(notice).toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBe(iframe);
    expect(page()).toHaveAttribute('data-phase', 'running');

    // Second retry after 10s: recovers, notice disappears, iframe identity is kept (no reload).
    await advance(10_000);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(5);
    expect(screen.queryByTestId('template-experience-network-notice')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBe(iframe);
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();
    expect(page()).toHaveAttribute('data-phase', 'running');

    // Back to the normal 60s renewal cadence after recovery.
    await advance(60_000);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(6);
    expect(screen.queryByTestId('template-experience-network-notice')).not.toBeInTheDocument();
  });

  it('13b. enters the error state (not networkTrouble) when the renew returns a non-network ERROR', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }))
      .mockResolvedValueOnce(
        tplPreview({ status: 'ERROR', lastError: 'Docker 不可用：未检测到 Docker', errorCode: 'B020001' }),
      );
    await renderExperience();
    await advance(1500);
    fireEvent.load(screen.getByTestId('preview-frame'));

    await advance(60_000);
    expect(page()).toHaveAttribute('data-phase', 'error');
    expect(screen.queryByTestId('template-experience-network-notice')).not.toBeInTheDocument();
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('Docker 不可用：未检测到 Docker');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
  });

  it('14a. aborts in-flight requests, clears timers and stops polling after unmount', async () => {
    mockedGetAppTemplatePreview.mockResolvedValue(tplPreview({ status: 'STARTING' }));
    const { unmount } = await renderExperience();
    expect(page()).toHaveAttribute('data-phase', 'starting');
    await advance(1500);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    const lastSignal = mockedGetAppTemplatePreview.mock.calls.at(-1)?.[2]?.signal as AbortSignal | undefined;
    expect(lastSignal?.aborted).toBe(false);

    unmount();
    expect(lastSignal?.aborted).toBe(true);
    const callsAtUnmount = mockedGetAppTemplatePreview.mock.calls.length;
    await advance(30_000);
    expect(mockedGetAppTemplatePreview.mock.calls.length).toBe(callsAtUnmount);
  });

  it('14b. resets state and refetches when templateId changes', async () => {
    mockedGetAppTemplate.mockImplementation((id: string) =>
      Promise.resolve(
        meta({
          id,
          name: id === 'tpl-2' ? '模板二' : '模板一',
          sourceAppName: id === 'tpl-2' ? '来源二' : '来源一',
        }),
      ),
    );
    mockedGetAppTemplatePreview.mockResolvedValueOnce(tplPreview({ status: 'STARTING', templateId: 'tpl-1' }));
    const { rerender } = await renderExperience();
    expect(page()).toHaveAttribute('data-phase', 'starting');
    expect(screen.getByTestId('template-experience-title')).toHaveTextContent('模板一');

    await act(async () => {
      rerender(<TemplateExperience templateId="tpl-2" />);
    });
    await flushMicrotasks();

    expect(mockedGetAppTemplate).toHaveBeenCalledTimes(2);
    expect(mockedGetAppTemplate.mock.calls[1][0]).toBe('tpl-2');
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    expect(mockedGetAppTemplatePreview.mock.calls[1][0]).toBe('tpl-2');
    expect(mockedGetAppTemplatePreview.mock.calls[1][1]).toBe(true);
    expect(screen.getByTestId('template-experience-title')).toHaveTextContent('模板二');
    expect(screen.getByTestId('template-experience-source')).toHaveTextContent('来自 来源二');
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toHaveAttribute('src', RESOLVED_PREVIEW_URL);
    expect(screen.queryByTestId('template-experience-ready')).not.toBeInTheDocument();
  });

  it('15. fails with 模板预览启动超时，请重试 after staying STARTING for 420s, stops polling and retries via ensure', async () => {
    // Shorten only the poll cadence (keeps the default 420s timeout under test).
    mockedGetAppTemplatePreview.mockResolvedValue(tplPreview({ status: 'STARTING' }));
    await renderExperience({ pollIntervalMs: 30_000 });
    expect(page()).toHaveAttribute('data-phase', 'starting');

    await advance(419_000);
    expect(page()).toHaveAttribute('data-phase', 'starting');
    // ensure + polls at 30s, 60s, ..., 390s.
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(1 + 13);

    await advance(1_000);
    expect(page()).toHaveAttribute('data-phase', 'error');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('模板预览启动超时，请重试');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');

    const callsAtTimeout = mockedGetAppTemplatePreview.mock.calls.length;
    await advance(120_000);
    expect(mockedGetAppTemplatePreview.mock.calls.length).toBe(callsAtTimeout);

    mockedGetAppTemplatePreview.mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview.mock.calls.at(-1)?.[1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
  });

  it('16. pauses on a transient STOPPED renew (template updated), then rebuilds via ensure -> STARTING -> RUNNING', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'STOPPED', url: PREVIEW_URL, port: 20998 }))
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }));
    await renderExperience();
    await advance(1500);
    const firstIframe = screen.getByTestId('preview-frame');
    fireEvent.load(firstIframe);
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();

    await advance(60_000);
    expect(page()).toHaveAttribute('data-phase', 'paused');
    expect(screen.getByTestId('preview-overlay')).toHaveTextContent('模板体验已暂停');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(3);

    // Explicit user action only: paused never auto-ensures.
    await advance(60_000);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(3);

    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(4);
    expect(mockedGetAppTemplatePreview.mock.calls[3][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'starting');

    await advance(1500);
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(5);
    expect(mockedGetAppTemplatePreview.mock.calls[4][1]).toBe(false);
    expect(page()).toHaveAttribute('data-phase', 'running');
    const iframe = screen.getByTestId('preview-frame');
    expect(iframe).toHaveAttribute('src', RESOLVED_PREVIEW_URL);
    expect(iframe).not.toBe(firstIframe);
    expect(screen.getByTestId('preview-overlay')).toHaveTextContent('正在载入模板预览…');
    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('17. moves to notFound and stops polling when the template is deleted during renewal', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }))
      .mockRejectedValueOnce(new ApiError('模板不存在或无权访问', 'A020011'));
    await renderExperience();
    await advance(1500);
    fireEvent.load(screen.getByTestId('preview-frame'));
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();

    await advance(60_000);
    expect(page()).toHaveAttribute('data-phase', 'notFound');
    const card = screen.getByTestId('template-experience-error');
    expect(card).toHaveAttribute('data-error-kind', 'notFound');
    expect(within(card).getByTestId('template-error-title')).toHaveTextContent('模板不存在或无权访问');
    expect(within(card).getByTestId('template-error-desc')).toHaveTextContent('模板不存在或无权访问');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-use')).not.toBeInTheDocument();
    expect(screen.queryByTestId('template-experience-ready')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-back')).toHaveAttribute('href', '/console/apps#app-templates');

    const callsAfterNotFound = mockedGetAppTemplatePreview.mock.calls.length;
    await advance(120_000);
    expect(mockedGetAppTemplatePreview.mock.calls.length).toBe(callsAfterNotFound);
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('18a. renders the unavailable state without crashing when ERROR/A020012 has null url/port and no lastError', async () => {
    mockedGetAppTemplatePreview.mockResolvedValue(
      tplPreview({ status: 'ERROR', url: null, port: null, lastError: null, errorCode: 'A020012' }),
    );
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'unavailable');
    const card = screen.getByTestId('template-experience-error');
    expect(within(card).getByTestId('template-error-title')).toHaveTextContent('模板暂不可用');
    expect(within(card).getByTestId('template-error-desc')).toHaveTextContent(
      '模板快照缺失或损坏，暂时无法体验。请返回模板列表，或稍后重试。',
    );
    // A synthesized/default detail is shown for A020012; the page never crashes on null url/port.
    expect(within(card).getByTestId('template-error-detail')).toHaveTextContent('模板暂不可用：模板快照缺失或已损坏');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.queryByTestId('preview-retry-button')).not.toBeInTheDocument();
  });

  it('18b. renders the retryable error state without crashing when ERROR/A020013 has null url/port', async () => {
    mockedGetAppTemplatePreview.mockResolvedValue(
      tplPreview({
        status: 'ERROR',
        url: null,
        port: null,
        lastError: '模板预览资源已达上限，请稍后重试',
        errorCode: 'A020013',
      }),
    );
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'error');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('模板预览资源已达上限，请稍后重试');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-use')).toBeEnabled();
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('href', '#');

    // Retrying A020013 goes through ensure (capacity may have been freed).
    mockedGetAppTemplatePreview.mockResolvedValueOnce(tplPreview({ status: 'STARTING' }));
    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview.mock.calls.at(-1)?.[1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'starting');
  });

  it('falls back to a default title and non-blocking meta banner when the detail call fails but the preview works', async () => {
    mockedGetAppTemplate.mockRejectedValue(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'));
    await renderExperience();

    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('template-experience-title')).toHaveTextContent('模板体验');
    const banner = screen.getByTestId('template-experience-meta-error');
    expect(banner).toHaveTextContent('模板信息加载失败，请稍后重试');
    expect(screen.queryByTestId('template-experience-source')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
    expect(screen.getByTestId('template-experience-use')).toBeEnabled();
    expect(screen.getByTestId('template-experience-new-window')).toHaveAttribute('href', RESOLVED_PREVIEW_URL);
  });

  it('moves a starting poll STOPPED result to paused (recovery stays an explicit user action)', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STARTING' }))
      .mockResolvedValueOnce(tplPreview({ status: 'STOPPED', url: PREVIEW_URL, port: 20998 }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();
    expect(page()).toHaveAttribute('data-phase', 'starting');

    await advance(1500);
    expect(page()).toHaveAttribute('data-phase', 'paused');
    expect(screen.getByTestId('preview-overlay')).toHaveTextContent('模板体验已暂停');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('继续体验');
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);

    fireEvent.click(screen.getByTestId('preview-retry-button'));
    await flushMicrotasks();
    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(3);
    expect(mockedGetAppTemplatePreview.mock.calls[2][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'running');
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();
  });

  it('re-ensures while still loading when the first ensure returns STOPPED, and errors after a second STOPPED', async () => {
    mockedGetAppTemplatePreview.mockResolvedValue(tplPreview({ status: 'STOPPED', url: null, port: null }));
    await renderExperience();

    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    expect(mockedGetAppTemplatePreview.mock.calls[0][1]).toBe(true);
    expect(mockedGetAppTemplatePreview.mock.calls[1][1]).toBe(true);
    expect(page()).toHaveAttribute('data-phase', 'error');
    const overlay = screen.getByTestId('preview-overlay');
    expect(overlay).toHaveTextContent('模板预览暂不可用');
    expect(overlay).toHaveTextContent('模板体验环境启动失败，请重试。');
    expect(screen.getByTestId('preview-retry-button')).toHaveTextContent('重试');
  });

  it('recovers during loading when the second ensure after a STOPPED first response returns RUNNING', async () => {
    mockedGetAppTemplatePreview
      .mockResolvedValueOnce(tplPreview({ status: 'STOPPED', url: null, port: null }))
      .mockResolvedValueOnce(tplPreview({ status: 'RUNNING' }));
    await renderExperience();

    expect(mockedGetAppTemplatePreview).toHaveBeenCalledTimes(2);
    expect(page()).toHaveAttribute('data-phase', 'running');
    const iframe = screen.getByTestId('preview-frame');
    expect(iframe).toHaveAttribute('src', RESOLVED_PREVIEW_URL);
    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.getByTestId('template-experience-ready')).toBeInTheDocument();
  });
});
