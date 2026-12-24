import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type {
  AppDetailVO,
  AppRunVO,
  AppVersionVO,
  ChatMessageVO,
  PreviewVO,
  WorkspaceFileVO,
} from '@/api/app';
import { ApiError } from '@/api/client';
import {
  activateAppVersion,
  cancelAppRun,
  getApp,
  getAppPreview,
  getAppRun,
  listAppFiles,
  listAppMessages,
  listAppRuns,
  listAppVersions,
  readAppFile,
  saveAppFileNote,
  submitAppRun,
} from '@/api/app';
import { Workbench } from '@/components/app/Workbench';

vi.mock('@/api/app', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/app')>();
  return {
    ...actual,
    getApp: vi.fn(),
    getAppPreview: vi.fn(),
    getAppRun: vi.fn(),
    listAppFiles: vi.fn(),
    listAppMessages: vi.fn(),
    listAppRuns: vi.fn(),
    listAppVersions: vi.fn(),
    readAppFile: vi.fn(),
    saveAppFileNote: vi.fn(),
    submitAppRun: vi.fn(),
    cancelAppRun: vi.fn(),
    activateAppVersion: vi.fn(),
  };
});

const mockedGetApp = vi.mocked(getApp);
const mockedGetAppPreview = vi.mocked(getAppPreview);
const mockedGetAppRun = vi.mocked(getAppRun);
const mockedListAppFiles = vi.mocked(listAppFiles);
const mockedListAppMessages = vi.mocked(listAppMessages);
const mockedListAppRuns = vi.mocked(listAppRuns);
const mockedListAppVersions = vi.mocked(listAppVersions);
const mockedReadAppFile = vi.mocked(readAppFile);
const mockedSaveAppFileNote = vi.mocked(saveAppFileNote);
const mockedSubmitAppRun = vi.mocked(submitAppRun);
const mockedCancelAppRun = vi.mocked(cancelAppRun);
const mockedActivateAppVersion = vi.mocked(activateAppVersion);

const T0 = '2026-12-25T01:00:00Z';

function preview(partial: Partial<PreviewVO> = {}): PreviewVO {
  return {
    status: 'RUNNING',
    url: 'http://127.0.0.1:20001',
    port: 20001,
    activeVersionId: 'ver-1',
    lastError: null,
    ...partial,
  };
}

function run(partial: Partial<AppRunVO> & { id: string }): AppRunVO {
  return {
    runId: partial.id,
    appId: 'app-1',
    prompt: '做一个可玩的 2048 网页游戏',
    status: 'SUCCEEDED',
    phase: null,
    baseVersionId: null,
    resultVersionId: null,
    resultVersionNo: null,
    errorCode: null,
    errorMessage: null,
    modelName: 'gpt-4o',
    verification: null,
    createTime: T0,
    startTime: T0,
    endTime: T0,
    ...partial,
  };
}

function defaultLatestRun(): AppRunVO {
  return run({
    id: 'run-0',
    prompt: '做一个可玩的 2048 网页游戏',
    status: 'SUCCEEDED',
    resultVersionId: 'ver-1',
    resultVersionNo: 1,
    verification: { buildOk: true, previewOk: true, consoleErrors: 0, pageErrors: 0, summary: '门禁通过' },
  });
}

function detail(partial: Partial<AppDetailVO> = {}): AppDetailVO {
  return {
    id: 'app-1',
    name: '我的 2048',
    template: 'vite-react-ts',
    activeVersionId: 'ver-1',
    activeVersionNo: 1,
    defaultModelReady: true,
    currentRun: null,
    latestRun: defaultLatestRun(),
    preview: preview(),
    createTime: T0,
    updateTime: T0,
    ...partial,
  };
}

function defaultMessages(): ChatMessageVO[] {
  return [
    {
      id: 'msg-user-1',
      senderType: 'USER',
      content: '做一个可玩的 2048 网页游戏',
      runId: 'run-0',
      createTime: T0,
    },
    {
      id: 'msg-agent-1',
      senderType: 'AGENT',
      senderName: '应用构建师',
      content: '已完成 2048 小游戏，支持方向键与滑动操作。',
      runId: 'run-0',
      createTime: T0,
      toolEvents: JSON.stringify([
        { type: 'tool_use', payload: { tool: 'app_verify', toolCallId: 'c1', summary: '验证构建' } },
        { type: 'tool_result', payload: { tool: 'app_verify', toolCallId: 'c1', ok: true, summary: '构建通过', durationMs: 800 } },
      ]),
    },
  ];
}

function defaultVersions(): AppVersionVO[] {
  return [
    {
      id: 'ver-1',
      versionNo: 1,
      summary: '完成 2048 小游戏',
      parentVersionId: 'ver-0',
      runId: 'run-0',
      treeHash: 'h1',
      fileCount: 7,
      sizeBytes: 4096,
      active: true,
      createTime: T0,
    },
    {
      id: 'ver-0',
      versionNo: 0,
      summary: null,
      parentVersionId: null,
      runId: null,
      treeHash: 'h0',
      fileCount: 5,
      sizeBytes: 2048,
      active: false,
      createTime: T0,
    },
  ];
}

function defaultRuns(): AppRunVO[] {
  return [defaultLatestRun()];
}

function defaultFiles(): WorkspaceFileVO[] {
  return [
    {
      name: 'src',
      path: 'src',
      directory: true,
      size: 0,
      children: [{ name: 'App.tsx', path: 'src/App.tsx', directory: false, size: 120, note: '' }],
    },
    { name: 'index.html', path: 'index.html', directory: false, size: 300, note: '' },
  ];
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

async function renderWorkbench() {
  const utils = render(<Workbench appId="app-1" />);
  await waitFor(() => expect(screen.getByTestId('app-header-name')).toBeInTheDocument());
  return utils;
}

describe('Workbench', () => {
  beforeEach(() => {
    // jsdom has no EventSource; the real hook skips its connection gracefully.
    vi.stubGlobal('EventSource', undefined);
    mockedGetApp.mockReset();
    mockedGetAppPreview.mockReset();
    mockedGetAppRun.mockReset();
    mockedListAppFiles.mockReset();
    mockedListAppMessages.mockReset();
    mockedListAppRuns.mockReset();
    mockedListAppVersions.mockReset();
    mockedReadAppFile.mockReset();
    mockedSaveAppFileNote.mockReset();
    mockedSubmitAppRun.mockReset();
    mockedCancelAppRun.mockReset();
    mockedActivateAppVersion.mockReset();

    mockedGetApp.mockResolvedValue(detail());
    mockedGetAppPreview.mockResolvedValue(preview());
    mockedGetAppRun.mockResolvedValue(run({ id: 'run-0' }));
    mockedListAppMessages.mockResolvedValue(defaultMessages());
    mockedListAppVersions.mockResolvedValue(defaultVersions());
    mockedListAppRuns.mockResolvedValue(defaultRuns());
    mockedListAppFiles.mockResolvedValue(defaultFiles());
    mockedReadAppFile.mockResolvedValue("export default function App() {\n  return <main>hello</main>;\n}\n");
    mockedSaveAppFileNote.mockResolvedValue(undefined);
    mockedSubmitAppRun.mockResolvedValue({ runId: 'run-new', status: 'QUEUED', created: true });
    mockedCancelAppRun.mockResolvedValue({ runId: 'run-live', status: 'CANCELLED' });
    mockedActivateAppVersion.mockResolvedValue({ activeVersionId: 'ver-0', preview: preview() });
    window.localStorage.setItem('satoken', 'tok-secret');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('restores the app header, messages, versions, preview and file panel from the backend', async () => {
    await renderWorkbench();

    expect(screen.getByTestId('app-workbench')).toHaveAttribute('data-app-id', 'app-1');
    const headerName = screen.getByTestId('app-header-name');
    expect(headerName).toHaveTextContent('我的 2048');
    const versionBadge = screen.getByTestId('active-version-badge');
    expect(versionBadge).toHaveTextContent('v1');
    expect(versionBadge).toHaveAttribute('data-version-no', '1');

    // preview iframe: sandboxed, same hostname + stable port, never carries satoken
    const iframe = await screen.findByTestId('preview-frame');
    expect(iframe).toHaveAttribute('src', 'http://localhost:20001');
    expect(iframe).toHaveAttribute('sandbox', 'allow-scripts allow-same-origin allow-forms');
    expect(iframe).toHaveAttribute('referrerpolicy', 'no-referrer');
    expect(iframe.getAttribute('src')).not.toContain('satoken');
    fireEvent.load(iframe);
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();

    // restored conversation with persisted tool card
    expect(screen.getByTestId('messages-panel')).toBeInTheDocument();
    expect(screen.getByTestId('message-user')).toHaveTextContent('做一个可玩的 2048 网页游戏');
    const agentBubble = screen.getByTestId('message-agent');
    expect(agentBubble).toHaveTextContent('已完成 2048 小游戏');
    expect(within(agentBubble).getByTestId('tool-call')).toHaveAttribute('data-tool', 'app_verify');

    // versions tab is the default panel: active marker + disabled active button
    const versionItems = await screen.findAllByTestId('version-item');
    expect(versionItems).toHaveLength(2);
    expect(versionItems[0]).toHaveAttribute('data-version-no', '0');
    expect(versionItems[1]).toHaveAttribute('data-active', 'true');
    expect(within(versionItems[1]).getByTestId('version-activate-button')).toBeDisabled();
    expect(within(versionItems[0]).getByTestId('version-activate-button')).toBeEnabled();

    // runs tab: restored latest run with verification summary
    fireEvent.click(screen.getByTestId('panel-tab-runs'));
    const runDetail = await screen.findByTestId('run-detail');
    expect(runDetail).toHaveAttribute('data-run-id', 'run-0');
    expect(within(runDetail).getByTestId('run-detail-status')).toHaveTextContent('已完成');
    expect(within(runDetail).getByTestId('verify-result')).toHaveTextContent('门禁通过');
    expect(within(runDetail).getByTestId('verify-result')).toHaveTextContent('构建');
    const historyItems = screen.getAllByTestId('run-history-item');
    expect(historyItems).toHaveLength(1);
    expect(historyItems[0]).toHaveAttribute('data-run-id', 'run-0');
    expect(historyItems[0]).toHaveAttribute('data-selected', 'true');
    expect(historyItems[0]).toHaveTextContent('已完成');

    // files tab: tree -> content preview -> save note
    fireEvent.click(screen.getByTestId('panel-tab-files'));
    const fileItems = await screen.findAllByTestId('file-tree-item');
    const fileItem = fileItems.find((item) => item.getAttribute('data-path') === 'src/App.tsx');
    expect(fileItem).toBeDefined();
    expect(fileItems.map((item) => item.getAttribute('data-path'))).toEqual(['src/App.tsx', 'index.html']);
    fireEvent.click(fileItem as HTMLElement);
    const filePreview = await screen.findByTestId('file-preview');
    await waitFor(() => expect(filePreview).toHaveTextContent('export default function App()'));
    expect(mockedReadAppFile).toHaveBeenCalledWith('app-1', 'src/App.tsx');

    fireEvent.change(screen.getByTestId('file-note-input'), { target: { value: '入口组件' } });
    fireEvent.click(screen.getByTestId('file-note-save'));
    await waitFor(() => expect(mockedSaveAppFileNote).toHaveBeenCalledWith('app-1', 'src/App.tsx', '入口组件'));
    expect(await screen.findByText('备注已保存')).toBeInTheDocument();
  });

  it('disables the composer and shows the stop button while a run is active, and stop cancels that run', async () => {
    const liveRun = run({
      id: 'run-live',
      prompt: '把界面改成深色主题',
      status: 'RUNNING',
      phase: 'BUILDING',
      resultVersionId: null,
      resultVersionNo: null,
    });
    mockedGetApp.mockResolvedValue(
      detail({ currentRun: liveRun, latestRun: liveRun, preview: preview({ status: 'RUNNING' }) }),
    );
    mockedListAppRuns.mockResolvedValue([liveRun, ...defaultRuns()]);
    mockedListAppMessages.mockResolvedValue([
      { id: 'u-live', senderType: 'USER', content: '把界面改成深色主题', runId: 'run-live', createTime: T0 },
    ]);

    const cancelDeferred = deferred<{ runId: string; status: 'CANCELLED' }>();
    mockedCancelAppRun.mockReturnValue(cancelDeferred.promise);

    await renderWorkbench();

    const stopButton = await screen.findByTestId('run-stop-button');
    const input = screen.getByTestId('build-prompt-input');
    const submitButton = screen.getByTestId('build-submit-button');
    expect(input).toBeDisabled();
    expect(submitButton).toBeDisabled();
    expect(stopButton).toBeEnabled();

    // status badge reflects the active run and its phase
    const badge = screen.getByTestId('run-status-badge');
    expect(badge).toHaveAttribute('data-status', 'RUNNING');
    expect(badge).toHaveTextContent('运行中');
    expect(badge).toHaveTextContent('生成代码');

    // restored user prompt + live waiting bubble for the in-flight run
    expect(screen.getByTestId('message-user')).toHaveTextContent('把界面改成深色主题');
    const liveBubble = screen.getAllByTestId('message-agent').find((node) => node.getAttribute('data-live') === 'true');
    expect(liveBubble).toBeDefined();
    expect(liveBubble).toHaveAttribute('data-run-id', 'run-live');
    expect(liveBubble).toHaveTextContent('正在生成代码');

    fireEvent.click(stopButton);
    await waitFor(() => expect(mockedCancelAppRun).toHaveBeenCalledWith('app-1', 'run-live'));
    // while cancellation is in flight the stop button shows progress and is disabled
    expect(screen.getByTestId('run-stop-button')).toBeDisabled();
    expect(screen.getByTestId('run-stop-button')).toHaveTextContent('停止中');

    await act(async () => {
      cancelDeferred.resolve({ runId: 'run-live', status: 'CANCELLED' });
    });
    await waitFor(() => expect(screen.getByTestId('run-stop-button')).toBeEnabled());
    expect(screen.getByTestId('run-stop-button')).toHaveTextContent('停止');
    // still considered running until the run reaches a terminal state
    expect(screen.getByTestId('build-prompt-input')).toBeDisabled();
  });

  it('submits a follow-up prompt, shows the optimistic user bubble and switches to the stop state', async () => {
    await renderWorkbench();
    await screen.findAllByTestId('version-item');

    const input = screen.getByTestId('build-prompt-input');
    const submitButton = screen.getByTestId('build-submit-button');
    // idle: the submit button stays clickable (empty input is validated inline
    // with an in-page error rather than a disabled button)
    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('请先描述你想构建或修改的内容');
    expect(mockedSubmitAppRun).not.toHaveBeenCalled();
    fireEvent.click(within(screen.getByTestId('error-banner')).getByRole('button', { name: '关闭提示' }));
    expect(screen.queryByTestId('error-banner')).not.toBeInTheDocument();

    fireEvent.change(input, { target: { value: '把界面改成深色主题，并增加撤销上一步功能' } });
    expect(submitButton).toBeEnabled();
    fireEvent.click(submitButton);

    await waitFor(() =>
      expect(mockedSubmitAppRun).toHaveBeenCalledWith(
        'app-1',
        expect.objectContaining({
          prompt: '把界面改成深色主题，并增加撤销上一步功能',
          baseVersionId: 'ver-1',
          clientRequestId: expect.any(String),
        }),
      ),
    );

    // immediately: user bubble, waiting state, disabled input, visible stop button
    await waitFor(() => {
      const users = screen.getAllByTestId('message-user');
      expect(users[users.length - 1]).toHaveTextContent('把界面改成深色主题，并增加撤销上一步功能');
    });
    const stopButton = await screen.findByTestId('run-stop-button');
    expect(stopButton).toBeEnabled();
    expect(screen.getByTestId('build-prompt-input')).toBeDisabled();
    expect(screen.getByTestId('build-submit-button')).toBeDisabled();
    expect(screen.getByTestId('build-prompt-input')).toHaveValue('');

    const badge = screen.getByTestId('run-status-badge');
    expect(badge).toHaveAttribute('data-status', 'QUEUED');
    expect(badge).toHaveTextContent('排队中');

    // run history includes the optimistic active run
    fireEvent.click(screen.getByTestId('panel-tab-runs'));
    const historyItems = await screen.findAllByTestId('run-history-item');
    expect(historyItems).toHaveLength(2);
    const activeHistory = historyItems.find((item) => item.getAttribute('data-run-id') === 'run-new');
    expect(activeHistory).toBeDefined();
    expect(activeHistory).toHaveAttribute('data-selected', 'true');
    expect(activeHistory).toHaveTextContent('排队中');
    // historical runs are locked while the new run is active
    const oldHistory = historyItems.find((item) => item.getAttribute('data-run-id') === 'run-0');
    expect(oldHistory).toBeDisabled();
  });

  it('switches versions with a loading state, disables buttons meanwhile and reloads the iframe on success', async () => {
    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    const v0Button = within(items[0]).getByTestId('version-activate-button');
    expect(v0Button).toBeEnabled();

    const switchDeferred = deferred<{ activeVersionId: string; preview: PreviewVO }>();
    mockedActivateAppVersion.mockReturnValue(switchDeferred.promise);
    // after the switch the backend reports v0 as active
    mockedListAppVersions.mockResolvedValue([
      { ...defaultVersions()[0], active: false },
      { ...defaultVersions()[1], active: true },
    ]);

    fireEvent.click(v0Button);

    await waitFor(() => expect(mockedActivateAppVersion).toHaveBeenCalledWith('app-1', 'ver-0'));
    // switching state: all buttons disabled, clicked one shows "切换中…"
    const switchingButton = screen
      .getAllByTestId('version-activate-button')
      .find((button) => button.getAttribute('data-version-no') === '0');
    expect(switchingButton).toBeDisabled();
    expect(switchingButton).toHaveTextContent('切换中');
    screen.getAllByTestId('version-activate-button').forEach((button) => expect(button).toBeDisabled());

    await act(async () => {
      switchDeferred.resolve({ activeVersionId: 'ver-0', preview: preview({ status: 'RUNNING' }) });
    });

    await waitFor(() => {
      const refreshed = screen.getAllByTestId('version-item');
      expect(refreshed[0]).toHaveAttribute('data-active', 'true');
      expect(refreshed[1]).toHaveAttribute('data-active', 'false');
    });
    const refreshed = screen.getAllByTestId('version-item');
    expect(within(refreshed[0]).getByTestId('version-activate-button')).toBeDisabled();
    expect(within(refreshed[0]).getByTestId('version-activate-button')).toHaveTextContent('当前版本');
    expect(within(refreshed[1]).getByTestId('version-activate-button')).toBeEnabled();
    // preview is re-confirmed and the iframe is reloaded at the same origin/port
    expect(mockedGetAppPreview.mock.calls.length).toBeGreaterThanOrEqual(2);
    expect(await screen.findByTestId('preview-frame')).toHaveAttribute('src', 'http://localhost:20001');
  });

  it('locks version switching with a hint while a run is active', async () => {
    const liveRun = run({ id: 'run-live', status: 'RUNNING', phase: 'BUILDING', prompt: '继续修改' });
    mockedGetApp.mockResolvedValue(detail({ currentRun: liveRun, latestRun: liveRun }));
    mockedListAppRuns.mockResolvedValue([liveRun]);
    mockedListAppMessages.mockResolvedValue([]);

    await renderWorkbench();
    await screen.findByTestId('run-stop-button');

    fireEvent.click(screen.getByTestId('panel-tab-versions'));
    const items = await screen.findAllByTestId('version-item');
    expect(screen.getByTestId('version-lock-hint')).toHaveTextContent('版本切换暂时锁定');
    items.forEach((item) => {
      expect(within(item).getByTestId('version-activate-button')).toBeDisabled();
    });
    fireEvent.click(within(items[0]).getByTestId('version-activate-button'));
    expect(mockedActivateAppVersion).not.toHaveBeenCalled();
  });

  it('shows an inline error banner when version activation fails and re-enables the controls', async () => {
    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    mockedActivateAppVersion.mockRejectedValue(new ApiError('应用正在构建中，请等待当前运行结束或先停止', 'A020001'));

    fireEvent.click(within(items[0]).getByTestId('version-activate-button'));

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(banner).toHaveTextContent('应用正在构建中');

    await waitFor(() => {
      const refreshed = screen.getAllByTestId('version-item');
      expect(within(refreshed[0]).getByTestId('version-activate-button')).toBeEnabled();
    });
  });

  it('shows the STOPPED overlay and recovers the preview via the retry button', async () => {
    const stopped = preview({ status: 'STOPPED', lastError: null });
    mockedGetApp.mockResolvedValue(detail({ preview: stopped }));
    mockedGetAppPreview.mockResolvedValueOnce(stopped).mockResolvedValue(preview({ status: 'RUNNING' }));

    await renderWorkbench();

    const overlay = await screen.findByTestId('preview-overlay');
    expect(overlay).toHaveAttribute('data-status', 'STOPPED');
    expect(overlay).toHaveTextContent('预览已停止');
    const retry = screen.getByTestId('preview-retry-button');
    await waitFor(() => expect(retry).toBeEnabled());

    fireEvent.click(retry);

    await waitFor(() => expect(mockedGetAppPreview.mock.calls.length).toBeGreaterThanOrEqual(2));
    // RUNNING + fresh iframe -> loading overlay until the iframe fires load
    await waitFor(() => expect(screen.getByTestId('preview-overlay')).toHaveAttribute('data-status', 'LOADING'));
    fireEvent.load(screen.getByTestId('preview-frame'));
    expect(screen.queryByTestId('preview-overlay')).not.toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toHaveAttribute('src', 'http://localhost:20001');
  });

  it('surfaces a failed latest run as a readable error banner and run error', async () => {
    const failed = run({
      id: 'run-failed',
      prompt: '把界面改成深色主题',
      status: 'FAILED',
      errorCode: 'B020002',
      errorMessage: '验证门禁未通过：构建失败',
      resultVersionId: null,
      resultVersionNo: 0,
      verification: { buildOk: false, previewOk: true, consoleErrors: 0, pageErrors: 0, summary: '构建失败' },
    });
    mockedGetApp.mockResolvedValue(detail({ latestRun: failed }));
    mockedListAppRuns.mockResolvedValue([failed]);

    const { unmount } = await renderWorkbench();

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveTextContent('验证门禁未通过：构建失败');
    expect(screen.getByTestId('run-status-badge')).toHaveAttribute('data-status', 'FAILED');

    fireEvent.click(screen.getByTestId('panel-tab-runs'));
    const runError = await screen.findByTestId('run-error');
    expect(runError).toHaveTextContent('验证门禁未通过：构建失败');
    expect(screen.getByTestId('run-detail')).toHaveTextContent('失败');

    fireEvent.click(within(banner).getByRole('button', { name: '关闭提示' }));
    expect(screen.queryByTestId('error-banner')).not.toBeInTheDocument();
    unmount();
  });

  it('guides to model configuration instead of submitting when no default model is ready', async () => {
    mockedGetApp.mockResolvedValue(detail({ defaultModelReady: false }));

    await renderWorkbench();
    expect(await screen.findByTestId('default-model-warning')).toHaveTextContent('尚未启用默认模型');

    fireEvent.change(screen.getByTestId('build-prompt-input'), { target: { value: '做一个待办清单' } });
    fireEvent.click(screen.getByTestId('build-submit-button'));

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveTextContent('尚未启用默认模型');
    expect(within(banner).getByRole('link', { name: '去配置模型' })).toHaveAttribute('href', '/console/models');
    expect(mockedSubmitAppRun).not.toHaveBeenCalled();
  });

  it('shows an in-page error when loading the app fails, with retry and a way back', async () => {
    mockedGetApp.mockRejectedValueOnce(new ApiError('应用不存在或无权访问', 'A020004'));
    render(<Workbench appId="app-1" />);

    expect(await screen.findByRole('heading', { name: '应用不存在或无权访问' })).toBeInTheDocument();
    expect(screen.getByTestId('app-workbench')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '返回应用工坊' })).toHaveAttribute('href', '/console/apps');
    expect(screen.queryByTestId('preview-frame')).not.toBeInTheDocument();
  });
});
