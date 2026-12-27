import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type {
  AppAttachmentVO,
  AppConversationVO,
  AppDetailVO,
  AppRunEvent,
  AppRunVO,
  AppVersionVO,
  ChatMessageVO,
  DeleteVersionResult,
  PreviewVO,
  WorkspaceFileVO,
} from '@/api/app';
import { ApiError } from '@/api/client';
import {
  activateAppConversation,
  activateAppVersion,
  appAttachmentUrl,
  cancelAppRun,
  createAppConversation,
  createAppTemplateFromApp,
  deleteAppAttachment,
  deleteAppConversation,
  deleteAppVersion,
  getApp,
  getAppPreview,
  getAppRun,
  listAppConversations,
  listAppFiles,
  listAppMessages,
  listAppRuns,
  listAppVersions,
  readAppFile,
  saveAppFileNote,
  submitAppRun,
  updateApp,
  updateAppConversationCapabilities,
  uploadAppAttachment,
} from '@/api/app';
import { listMcpConfigs, type McpConfigVO } from '@/api/mcp-config';
import { listSkillPackages, type SkillPackageVO } from '@/api/skill-package';
import { RunsPanel } from '@/components/app/RunsPanel';
import { Workbench } from '@/components/app/Workbench';
import { applyRunEvent, createRunTimelineState, type RunTimelineState } from '@/lib/app-events';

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
    activateAppConversation: vi.fn(),
    createAppConversation: vi.fn(),
    deleteAppConversation: vi.fn(),
    deleteAppVersion: vi.fn(),
    listAppConversations: vi.fn(),
    updateApp: vi.fn(),
    createAppTemplateFromApp: vi.fn(),
    uploadAppAttachment: vi.fn(),
    deleteAppAttachment: vi.fn(),
    updateAppConversationCapabilities: vi.fn(),
  };
});

vi.mock('@/api/skill-package', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/skill-package')>();
  return { ...actual, listSkillPackages: vi.fn() };
});

vi.mock('@/api/mcp-config', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/mcp-config')>();
  return { ...actual, listMcpConfigs: vi.fn() };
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
const mockedActivateAppConversation = vi.mocked(activateAppConversation);
const mockedCreateAppConversation = vi.mocked(createAppConversation);
const mockedDeleteAppConversation = vi.mocked(deleteAppConversation);
const mockedDeleteAppVersion = vi.mocked(deleteAppVersion);
const mockedListAppConversations = vi.mocked(listAppConversations);
const mockedUpdateApp = vi.mocked(updateApp);
const mockedCreateAppTemplateFromApp = vi.mocked(createAppTemplateFromApp);
const mockedUploadAppAttachment = vi.mocked(uploadAppAttachment);
const mockedDeleteAppAttachment = vi.mocked(deleteAppAttachment);
const mockedUpdateAppConversationCapabilities = vi.mocked(updateAppConversationCapabilities);
const mockedListSkillPackages = vi.mocked(listSkillPackages);
const mockedListMcpConfigs = vi.mocked(listMcpConfigs);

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
    defaultModelSupportsVision: true,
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

function version(partial: Partial<AppVersionVO> & { id: string; versionNo: number }): AppVersionVO {
  return {
    summary: null,
    parentVersionId: null,
    runId: null,
    treeHash: 'hash',
    fileCount: 7,
    sizeBytes: 4096,
    active: false,
    createTime: T0,
    ...partial,
  };
}

function conversation(partial: Partial<AppConversationVO> & { id: string }): AppConversationVO {
  return {
    seqNo: 0,
    title: '初始会话',
    current: false,
    messageCount: 0,
    skillIds: [],
    mcpConfigIds: [],
    createTime: T0,
    updateTime: T0,
    ...partial,
  };
}

function skillPackage(partial: Partial<SkillPackageVO> & { id: string }): SkillPackageVO {
  return {
    name: `Skill ${partial.id}`,
    packagePath: `skills/${partial.id}`,
    hasScripts: false,
    hasReferences: false,
    hasMcp: false,
    mcpServerCount: 0,
    enabled: true,
    ...partial,
  };
}

function mcpConfig(partial: Partial<McpConfigVO> & { id: string }): McpConfigVO {
  return {
    name: `MCP ${partial.id}`,
    sourceType: 'json',
    serverCount: 1,
    enabled: true,
    ...partial,
  };
}

/** Build a File whose reported size can be overridden without allocating it. */
function fileOf(name: string, type: string, size?: number): File {
  const file = new File([new Uint8Array(8)], name, { type });
  if (size !== undefined) {
    Object.defineProperty(file, 'size', { value: size, configurable: true });
  }
  return file;
}

/** Drive the hidden `<input type="file">` with a synthetic selection. */
function chooseImages(files: File[]) {
  const input = screen.getByTestId('composer-image-input') as HTMLInputElement;
  Object.defineProperty(input, 'files', { value: files, configurable: true });
  fireEvent.change(input);
}

const LONG_TOOL_DETAIL =
  '写入 src/App.tsx 并整理组件结构：这是一段很长的工具结果摘要，用来确认时间线步骤在悬停或键盘聚焦时会完整展开，而不是只显示前 4 行。';

function timelineWithLongDetail(): RunTimelineState {
  const events: AppRunEvent[] = [
    {
      appId: 'app-1',
      runId: 'run-1',
      seq: 1,
      type: 'run_status',
      payload: { status: 'RUNNING', phase: 'BUILDING', message: '开始生成代码并读取已有文件结构' },
      timestamp: T0,
    },
    {
      appId: 'app-1',
      runId: 'run-1',
      seq: 2,
      type: 'tool_result',
      payload: {
        tool: 'app_write_file',
        toolCallId: 'call-1',
        ok: true,
        summary: LONG_TOOL_DETAIL,
        durationMs: 1200,
      },
      timestamp: T0,
    },
    {
      appId: 'app-1',
      runId: 'run-1',
      seq: 3,
      type: 'run_finished',
      payload: { status: 'SUCCEEDED', versionNo: 2 },
      timestamp: T0,
    },
  ];
  return events.reduce<RunTimelineState>((state, event) => applyRunEvent(state, event), createRunTimelineState('run-1'));
}

function defaultConversations(): AppConversationVO[] {
  return [
    conversation({
      id: 'app-1',
      seqNo: 0,
      title: '做一个可玩的 2048 网页游戏',
      current: true,
      messageCount: 2,
    }),
  ];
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
    mockedActivateAppConversation.mockReset();
    mockedCreateAppConversation.mockReset();
    mockedDeleteAppConversation.mockReset();
    mockedDeleteAppVersion.mockReset();
    mockedListAppConversations.mockReset();
    mockedUpdateApp.mockReset();
    mockedCreateAppTemplateFromApp.mockReset();
    mockedUploadAppAttachment.mockReset();
    mockedDeleteAppAttachment.mockReset();
    mockedUpdateAppConversationCapabilities.mockReset();
    mockedListSkillPackages.mockReset();
    mockedListMcpConfigs.mockReset();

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
    mockedListAppConversations.mockResolvedValue(defaultConversations());
    mockedCreateAppConversation.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '做一个可玩的 2048 网页游戏', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);
    mockedActivateAppConversation.mockResolvedValue(defaultConversations());
    mockedDeleteAppConversation.mockResolvedValue(defaultConversations());
    mockedDeleteAppVersion.mockResolvedValue({
      deletedVersionId: 'ver-0',
      deletedVersionNo: 0,
      activeVersionId: 'ver-1',
      activeVersionNo: 1,
      versions: defaultVersions(),
    });
    mockedUpdateApp.mockResolvedValue(detail({ name: '新的应用名称' }));
    mockedUploadAppAttachment.mockImplementation(async (_appId: string, file: File) => ({
      id: `att-${file.name}`,
      fileName: file.name,
      mimeType: file.type,
      sizeBytes: file.size,
    }));
    mockedDeleteAppAttachment.mockResolvedValue(undefined);
    mockedUpdateAppConversationCapabilities.mockImplementation(async (_appId, _conversationId, payload) => [
      conversation({
        id: 'app-1',
        seqNo: 0,
        title: '做一个可玩的 2048 网页游戏',
        current: true,
        messageCount: 2,
        skillIds: payload.skillIds,
        mcpConfigIds: payload.mcpConfigIds,
      }),
    ]);
    mockedListSkillPackages.mockResolvedValue([
      skillPackage({ id: 'sk-trip', name: 'trip-map-builder', description: '旅行地图生成' }),
      skillPackage({ id: 'sk-disabled', name: '已停用 Skill', enabled: false }),
    ]);
    mockedListMcpConfigs.mockResolvedValue([
      mcpConfig({ id: 'mcp-quote', name: '行情', description: '实时行情工具' }),
      mcpConfig({ id: 'mcp-disabled', name: '已停用 MCP', enabled: false }),
    ]);
    mockedCreateAppTemplateFromApp.mockResolvedValue({
      id: 'tpl-1',
      name: '我的 2048',
      sourceAppId: 'app-1',
      sourceAppName: '我的 2048',
      sourceVersionId: 'ver-1',
      sourceVersionNo: 1,
      fileCount: 7,
      sizeBytes: 4096,
      hasThumbnail: true,
    });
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
    expect(iframe).toHaveAttribute(
      'sandbox',
      'allow-scripts allow-same-origin allow-forms allow-pointer-lock',
    );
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

  it('ignores preview_status URLs from a replayed historical run and keeps the live preview origin', async () => {
    type Listener = (event: MessageEvent) => void;
    const instances: FakeEventSource[] = [];
    class FakeEventSource {
      static readonly OPEN = 1;
      static readonly CONNECTING = 0;
      static readonly CLOSED = 2;
      readyState = 1;
      onmessage: Listener | null = null;
      onerror: (() => void) | null = null;
      readonly url: string;
      private readonly listeners = new Map<string, Listener[]>();
      constructor(url: string) {
        this.url = url;
        instances.push(this);
      }
      addEventListener(type: string, callback: Listener) {
        const current = this.listeners.get(type) ?? [];
        current.push(callback);
        this.listeners.set(type, current);
      }
      removeEventListener() {
        // no-op for the test double
      }
      close() {
        this.readyState = 2;
      }
      emit(type: string, payload: unknown) {
        const event = { data: JSON.stringify(payload) } as MessageEvent;
        (this.listeners.get(type) ?? []).forEach((callback) => callback(event));
        this.onmessage?.(event);
      }
    }
    vi.stubGlobal('EventSource', FakeEventSource as unknown as typeof EventSource);
    try {
      await renderWorkbench();
      const iframe = await screen.findByTestId('preview-frame');
      // The current app detail says the preview lives on the updated local origin.
      expect(iframe).toHaveAttribute('src', 'http://localhost:20001');
      await waitFor(() => expect(instances.length).toBeGreaterThan(0));
      const stream = instances[instances.length - 1];
      // The selected (latest) run is terminal, so the stream is a historical replay.
      // Its persisted preview_status still carries a stale public-gateway origin.
      await act(async () => {
        stream.emit('preview_status', {
          appId: 'app-1',
          runId: 'run-0',
          seq: 1,
          type: 'preview_status',
          payload: { status: 'RUNNING', url: 'https://old-gateway.example.test', port: 20002 },
          timestamp: T0,
        });
      });
      fireEvent.click(screen.getByTestId('panel-tab-runs'));
      expect(await screen.findByTestId('run-timeline')).toBeInTheDocument();
      // The historical event must not replace the live preview URL/port or reload
      // the iframe onto the stale origin.
      expect(screen.getByTestId('preview-frame')).toHaveAttribute('src', 'http://localhost:20001');
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('adopts the server active version number for the badge after a switch renumbered by another tab', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0, summary: null });
    const v1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true, runId: 'run-0' });
    const v2 = version({ id: 'ver-2', versionNo: 2, summary: '深色主题 + 撤销', runId: 'run-2' });
    mockedListAppVersions.mockResolvedValue([v0, v1, v2]);

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    expect(items.map((item) => item.getAttribute('data-version-no'))).toEqual(['0', '1', '2']);
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1');
    await waitFor(() => expect(mockedGetAppPreview).toHaveBeenCalled());

    // While this tab activates v2, another tab deletes v0: the server's fresh
    // list has ver-2 active but renumbered to v1 (and ver-1 renumbered to v0).
    const freshVersions = [
      { ...v2, versionNo: 1, active: true },
      { ...v1, versionNo: 0, active: false },
    ];
    const freshDeferred = deferred<AppVersionVO[]>();
    mockedListAppVersions.mockResolvedValue(freshVersions);
    mockedListAppVersions.mockReturnValueOnce(freshDeferred.promise);
    mockedActivateAppVersion.mockResolvedValueOnce({
      activeVersionId: 'ver-2',
      preview: preview({ activeVersionId: 'ver-2' }),
    });

    fireEvent.click(within(items[2]).getByTestId('version-activate-button'));
    await waitFor(() => expect(mockedActivateAppVersion).toHaveBeenCalledWith('app-1', 'ver-2'));
    await waitFor(() => expect(mockedListAppVersions).toHaveBeenCalledTimes(2));

    // immediate optimistic badge uses the clicked version's number...
    await waitFor(() => expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '2'));

    // ...then the authoritative fresh list corrects it to the renumbered v1
    await act(async () => {
      freshDeferred.resolve(freshVersions);
    });
    await waitFor(() => expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1'));
    const badge = screen.getByTestId('active-version-badge');
    expect(badge).toHaveTextContent('v1');
    expect(badge).toHaveAttribute('aria-label', '当前激活版本 v1');
    await waitFor(() => {
      const refreshed = screen.getAllByTestId('version-item');
      expect(refreshed).toHaveLength(2);
      expect(refreshed[0]).toHaveAttribute('data-version-id', 'ver-1');
      expect(refreshed[0]).toHaveAttribute('data-version-no', '0');
      expect(refreshed[0]).toHaveAttribute('data-active', 'false');
      expect(refreshed[1]).toHaveAttribute('data-version-id', 'ver-2');
      expect(refreshed[1]).toHaveAttribute('data-version-no', '1');
      expect(refreshed[1]).toHaveAttribute('data-active', 'true');
      expect(refreshed[1]).toHaveTextContent('v1');
    });
  });

  it('keeps the clicked version values for the badge when the post-switch version refresh fails', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0, summary: null });
    const v1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true, runId: 'run-0' });
    const v2 = version({ id: 'ver-2', versionNo: 2, summary: '深色主题 + 撤销', runId: 'run-2' });
    mockedListAppVersions.mockResolvedValue([v0, v1, v2]);
    mockedActivateAppVersion.mockResolvedValueOnce({
      activeVersionId: 'ver-2',
      preview: preview({ activeVersionId: 'ver-2' }),
    });

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    await waitFor(() => expect(mockedListAppFiles).toHaveBeenCalledTimes(1));

    mockedListAppVersions.mockRejectedValueOnce(new Error('版本列表刷新失败'));
    fireEvent.click(within(items[2]).getByTestId('version-activate-button'));
    await waitFor(() => expect(mockedActivateAppVersion).toHaveBeenCalledWith('app-1', 'ver-2'));
    await waitFor(() => expect(mockedListAppVersions).toHaveBeenCalledTimes(2));

    // the switch still completes: optimistic active markers and clicked number stay
    await waitFor(() => {
      const refreshed = screen.getAllByTestId('version-item');
      expect(refreshed[2]).toHaveAttribute('data-version-id', 'ver-2');
      expect(refreshed[2]).toHaveAttribute('data-active', 'true');
    });
    await waitFor(() =>
      expect(within(screen.getAllByTestId('version-item')[0]).getByTestId('version-activate-button')).toBeEnabled(),
    );
    const badge = screen.getByTestId('active-version-badge');
    expect(badge).toHaveAttribute('data-version-no', '2');
    expect(badge).toHaveTextContent('v2');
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

  it('edits and saves the application name from the workbench header', async () => {
    mockedUpdateApp.mockResolvedValueOnce(detail({ name: '我的 2048 新名字' }));
    await renderWorkbench();

    fireEvent.click(screen.getByTestId('app-name-edit-button'));
    const input = screen.getByTestId('app-name-input');
    expect(input).toHaveValue('我的 2048');
    fireEvent.change(input, { target: { value: '  我的 2048   新名字  ' } });
    fireEvent.click(screen.getByTestId('app-name-save'));

    await waitFor(() => expect(mockedUpdateApp).toHaveBeenCalledWith('app-1', { name: '我的 2048 新名字' }));
    await waitFor(() => expect(screen.getByTestId('app-header-name')).toHaveTextContent('我的 2048 新名字'));
    expect(screen.queryByTestId('app-name-input')).not.toBeInTheDocument();
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('应用名称已更新');
  });

  it('rejects a blank application name and supports cancelling the rename', async () => {
    await renderWorkbench();

    fireEvent.click(screen.getByTestId('app-name-edit-button'));
    fireEvent.change(screen.getByTestId('app-name-input'), { target: { value: '   ' } });
    fireEvent.keyDown(screen.getByTestId('app-name-input'), { key: 'Enter' });

    expect(await screen.findByTestId('error-banner')).toHaveTextContent('应用名称不能为空');
    expect(mockedUpdateApp).not.toHaveBeenCalled();
    expect(screen.getByTestId('app-name-input')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('app-name-cancel'));
    expect(screen.queryByTestId('app-name-input')).not.toBeInTheDocument();
    expect(screen.getByTestId('app-header-name')).toHaveTextContent('我的 2048');
  });

  it('adds the current active version to app templates with a captured homepage thumbnail', async () => {
    await renderWorkbench();

    fireEvent.click(screen.getByTestId('add-template-button'));
    const modal = await screen.findByTestId('template-modal');
    expect(modal).toHaveTextContent('当前激活版本 v1');
    expect(modal).toHaveTextContent('自动截取应用首页作为模板卡片背景');
    const nameInput = screen.getByTestId('template-name-input');
    expect(nameInput).toHaveValue('我的 2048');

    fireEvent.change(nameInput, { target: { value: '我的 2048 模板' } });
    fireEvent.click(screen.getByTestId('template-confirm-button'));

    await waitFor(() =>
      expect(mockedCreateAppTemplateFromApp).toHaveBeenCalledWith('app-1', { name: '我的 2048 模板' }),
    );
    await waitFor(() => expect(screen.queryByTestId('template-modal')).not.toBeInTheDocument());
    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveTextContent('已添加为应用模板');
    expect(banner).toHaveTextContent('截取应用首页作为模板卡片背景');
  });

  it('keeps the template modal open with an inline error when adding a template fails', async () => {
    mockedCreateAppTemplateFromApp.mockRejectedValueOnce(new ApiError('保存应用模板失败', 'B020005'));
    await renderWorkbench();

    fireEvent.click(screen.getByTestId('add-template-button'));
    await screen.findByTestId('template-modal');
    fireEvent.click(screen.getByTestId('template-confirm-button'));

    expect(await screen.findByTestId('template-error')).toHaveTextContent('保存应用模板失败');
    expect(screen.getByTestId('template-modal')).toBeInTheDocument();
    expect(screen.getByTestId('template-confirm-button')).toBeEnabled();
  });

  it('reports when the template was saved without a homepage thumbnail', async () => {
    mockedCreateAppTemplateFromApp.mockResolvedValueOnce({
      id: 'tpl-2',
      name: '我的 2048',
      hasThumbnail: false,
    });
    await renderWorkbench();

    fireEvent.click(screen.getByTestId('add-template-button'));
    await screen.findByTestId('template-modal');
    fireEvent.click(screen.getByTestId('template-confirm-button'));

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveTextContent('缩略图生成失败');
    expect(banner).toHaveTextContent('默认封面');
  });

  /* ------------------------- version deletion ------------------------- */

  it('deletes a non-active version, applies the renumbered list and active badge, and does not reload the preview', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0, summary: null });
    const v1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true, runId: 'run-0' });
    const v2 = version({ id: 'ver-2', versionNo: 2, summary: '深色主题 + 撤销', runId: 'run-2' });
    mockedListAppVersions.mockResolvedValue([v1, v0, v2]);

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    expect(items).toHaveLength(3);
    expect(items.map((item) => item.getAttribute('data-version-no'))).toEqual(['0', '1', '2']);
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1');
    await waitFor(() => expect(mockedGetAppPreview).toHaveBeenCalled());
    await waitFor(() => expect(mockedListAppFiles).toHaveBeenCalledTimes(1));
    const previewCallsBefore = mockedGetAppPreview.mock.calls.length;
    const runsCallsBefore = mockedListAppRuns.mock.calls.length;

    // Server state after deleting v0: ver-1 (active) becomes v0, ver-2 becomes v1.
    const reordered = [
      { ...v1, versionNo: 0, active: true },
      { ...v2, versionNo: 1, active: false },
    ];
    mockedDeleteAppVersion.mockResolvedValueOnce({
      deletedVersionId: 'ver-0',
      deletedVersionNo: 0,
      activeVersionId: 'ver-1',
      activeVersionNo: 0,
      versions: reordered,
    });
    mockedListAppVersions.mockResolvedValue(reordered);

    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    const modal = await screen.findByTestId('version-delete-modal');
    expect(modal).toHaveTextContent('确定要删除版本');
    expect(modal).toHaveTextContent('v0');
    expect(modal).toHaveTextContent('删除后不可恢复');
    expect(modal).toHaveTextContent('剩余版本会自动重新编号');
    expect(screen.getByTestId('version-delete-confirm-button')).toHaveTextContent('确认删除');

    fireEvent.click(screen.getByTestId('version-delete-confirm-button'));
    await waitFor(() => expect(mockedDeleteAppVersion).toHaveBeenCalledWith('app-1', 'ver-0'));

    await waitFor(() => expect(screen.queryByTestId('version-delete-modal')).not.toBeInTheDocument());
    await waitFor(() => {
      const refreshed = screen.getAllByTestId('version-item');
      expect(refreshed).toHaveLength(2);
      expect(refreshed[0]).toHaveAttribute('data-version-no', '0');
      expect(refreshed[0]).toHaveAttribute('data-version-id', 'ver-1');
      expect(refreshed[0]).toHaveAttribute('data-active', 'true');
      expect(refreshed[0]).toHaveTextContent('v0');
      expect(refreshed[1]).toHaveAttribute('data-version-no', '1');
      expect(refreshed[1]).toHaveAttribute('data-version-id', 'ver-2');
      expect(refreshed[1]).toHaveAttribute('data-active', 'false');
    });

    // the active version badge follows the renumbered active version
    const badge = screen.getByTestId('active-version-badge');
    expect(badge).toHaveAttribute('data-version-no', '0');
    expect(badge).toHaveTextContent('v0');
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('aria-label', '当前激活版本 v0');

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'info');
    expect(banner).toHaveTextContent('已删除版本 v0，剩余版本已自动重新编号。');

    // runs and versions are refreshed from the server...
    await waitFor(() => expect(mockedListAppRuns.mock.calls.length).toBeGreaterThan(runsCallsBefore));
    await waitFor(() => expect(mockedListAppVersions.mock.calls.length).toBeGreaterThanOrEqual(2));
    // ...but the preview iframe and files are not reloaded, and nothing is activated
    expect(mockedGetAppPreview.mock.calls.length).toBe(previewCallsBefore);
    expect(mockedListAppFiles).toHaveBeenCalledTimes(1);
    expect(mockedActivateAppVersion).not.toHaveBeenCalled();
  });

  it('shows a deleting state and locks the modal buttons while the delete request is in flight', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0 });
    const v1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true });
    mockedListAppVersions.mockResolvedValue([v0, v1]);

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    await waitFor(() => expect(mockedGetAppPreview).toHaveBeenCalledTimes(1));

    const deleteDeferred = deferred<DeleteVersionResult>();
    mockedDeleteAppVersion.mockReturnValueOnce(deleteDeferred.promise);
    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    await screen.findByTestId('version-delete-modal');
    fireEvent.click(screen.getByTestId('version-delete-confirm-button'));

    await waitFor(() => expect(mockedDeleteAppVersion).toHaveBeenCalledWith('app-1', 'ver-0'));
    const confirm = screen.getByTestId('version-delete-confirm-button');
    expect(confirm).toBeDisabled();
    expect(confirm).toHaveTextContent('正在删除…');
    expect(screen.getByTestId('version-delete-cancel-button')).toBeDisabled();
    // the target version's panel button is locked while deleting; nothing changed yet
    const inFlightItems = screen.getAllByTestId('version-item');
    expect(within(inFlightItems[0]).getByTestId('version-delete-button')).toBeDisabled();
    expect(within(inFlightItems[0]).getByTestId('version-delete-button')).toHaveAttribute('title', '正在删除该版本…');
    expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1');
    expect(screen.queryByTestId('error-banner')).not.toBeInTheDocument();
    expect(mockedGetAppPreview).toHaveBeenCalledTimes(1);

    // the server now reports only the surviving version, renumbered to v0
    mockedListAppVersions.mockResolvedValue([{ ...v1, versionNo: 0, active: true }]);
    await act(async () => {
      deleteDeferred.resolve({
        deletedVersionId: 'ver-0',
        deletedVersionNo: 0,
        activeVersionId: 'ver-1',
        activeVersionNo: 0,
        versions: [{ ...v1, versionNo: 0, active: true }],
      });
    });

    await waitFor(() => expect(screen.queryByTestId('version-delete-modal')).not.toBeInTheDocument());
    await waitFor(() => {
      const remaining = screen.getAllByTestId('version-item');
      expect(remaining).toHaveLength(1);
      expect(remaining[0]).toHaveAttribute('data-version-id', 'ver-1');
      expect(remaining[0]).toHaveAttribute('data-version-no', '0');
    });
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '0');
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('已删除版本 v0，剩余版本已自动重新编号。');
  });

  it('keeps the delete modal open with a mapped error and leaves the versions unchanged on failure', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0 });
    const v1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true });
    mockedListAppVersions.mockResolvedValue([v0, v1]);

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    await screen.findByTestId('version-delete-modal');

    // A020014: the version became active in another tab
    mockedDeleteAppVersion.mockRejectedValueOnce(new ApiError('当前激活版本不可删除', 'A020014'));
    fireEvent.click(screen.getByTestId('version-delete-confirm-button'));

    const error = await screen.findByTestId('version-delete-error');
    expect(error).toHaveTextContent('当前激活版本不可删除，请先切换到其他版本');
    expect(error).toHaveClass('banner-error');
    expect(screen.getByTestId('version-delete-modal')).toBeInTheDocument();
    expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1');
    await waitFor(() => expect(screen.getByTestId('version-delete-confirm-button')).toBeEnabled());
    expect(screen.getByTestId('version-delete-cancel-button')).toBeEnabled();

    // A020001: a run started in another tab
    mockedDeleteAppVersion.mockRejectedValueOnce(new ApiError('应用正在运行', 'A020001'));
    fireEvent.click(screen.getByTestId('version-delete-confirm-button'));
    await waitFor(() => expect(screen.getByTestId('version-delete-error')).toHaveTextContent('应用正在构建中'));
    expect(screen.getByTestId('version-delete-modal')).toBeInTheDocument();
    expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    expect(mockedDeleteAppVersion).toHaveBeenCalledTimes(2);

    // cancelling closes the modal and clears the inline error
    await waitFor(() => expect(screen.getByTestId('version-delete-confirm-button')).toBeEnabled());
    fireEvent.click(screen.getByTestId('version-delete-cancel-button'));
    await waitFor(() => expect(screen.queryByTestId('version-delete-modal')).not.toBeInTheDocument());
    expect(screen.queryByTestId('version-delete-error')).not.toBeInTheDocument();
  });

  it('maps the remaining delete error codes and falls back to the API message', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0 });
    const v1 = version({ id: 'ver-1', versionNo: 1, active: true });
    mockedListAppVersions.mockResolvedValue([v0, v1]);

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    await screen.findByTestId('version-delete-modal');

    const cases: Array<{ error: unknown; expected: string }> = [
      { error: new ApiError('应用锁被占用', 'A020002'), expected: '应用正在执行其他操作，请稍后重试删除版本。' },
      { error: new ApiError('版本不存在', 'A020005'), expected: '版本不存在或已删除' },
      { error: new ApiError('数据库开小差了', 'B020099'), expected: '数据库开小差了' },
      { error: new Error(''), expected: '删除版本失败，请稍后重试。' },
    ];
    for (const item of cases) {
      mockedDeleteAppVersion.mockRejectedValueOnce(item.error);
      fireEvent.click(screen.getByTestId('version-delete-confirm-button'));
      await waitFor(() => expect(screen.getByTestId('version-delete-error')).toHaveTextContent(item.expected));
      await waitFor(() => expect(screen.getByTestId('version-delete-confirm-button')).toBeEnabled());
      expect(screen.getByTestId('version-delete-modal')).toBeInTheDocument();
      expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    }
    expect(mockedDeleteAppVersion).toHaveBeenCalledTimes(cases.length);
  });

  it('disables the delete button of the active version and never opens the modal for it', async () => {
    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    const activeDelete = within(items[1]).getByTestId('version-delete-button');
    expect(activeDelete).toBeDisabled();
    expect(activeDelete).toHaveAttribute('title', '当前激活版本不可删除，请先切换到其他版本');
    expect(activeDelete).toHaveAttribute('aria-label', '删除版本 v1');
    expect(within(items[0]).getByTestId('version-delete-button')).toBeEnabled();

    fireEvent.click(activeDelete);
    expect(screen.queryByTestId('version-delete-modal')).not.toBeInTheDocument();
    expect(mockedDeleteAppVersion).not.toHaveBeenCalled();
  });

  it('renders refreshed runs with a renumbered or null resultVersionNo after deleting a version', async () => {
    const v0 = version({ id: 'ver-0', versionNo: 0, summary: null });
    const v1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true, runId: 'run-0' });
    const v2 = version({ id: 'ver-2', versionNo: 2, summary: '深色主题 + 撤销', runId: 'run-2' });
    mockedListAppVersions.mockResolvedValue([v0, v1, v2]);
    mockedListAppRuns.mockResolvedValue([
      defaultLatestRun(),
      run({ id: 'run-2', prompt: '深色主题 + 撤销', status: 'SUCCEEDED', resultVersionId: 'ver-2', resultVersionNo: 2 }),
    ]);

    await renderWorkbench();
    const items = await screen.findAllByTestId('version-item');
    await waitFor(() => expect(mockedGetAppPreview).toHaveBeenCalled());

    const reordered = [
      { ...v1, versionNo: 0, active: true },
      { ...v2, versionNo: 1, active: false },
    ];
    // Runs refreshed after deleting v0: run-2's result was renumbered to v1,
    // while run-0's deleted result version now comes back as null.
    const refreshedRuns = [
      run({ id: 'run-2', prompt: '深色主题 + 撤销', status: 'SUCCEEDED', resultVersionId: 'ver-1', resultVersionNo: 1 }),
      run({ id: 'run-0', prompt: '做一个可玩的 2048 网页游戏', status: 'SUCCEEDED', resultVersionId: null, resultVersionNo: null }),
    ];
    mockedDeleteAppVersion.mockResolvedValueOnce({
      deletedVersionId: 'ver-0',
      deletedVersionNo: 0,
      activeVersionId: 'ver-1',
      activeVersionNo: 0,
      versions: reordered,
    });
    mockedListAppVersions.mockResolvedValue(reordered);
    mockedListAppRuns.mockResolvedValue(refreshedRuns);

    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    await screen.findByTestId('version-delete-modal');
    fireEvent.click(screen.getByTestId('version-delete-confirm-button'));
    await waitFor(() => expect(screen.queryByTestId('version-delete-modal')).not.toBeInTheDocument());
    await waitFor(() => expect(mockedListAppRuns.mock.calls.length).toBeGreaterThanOrEqual(2));

    fireEvent.click(screen.getByTestId('panel-tab-runs'));
    await screen.findByTestId('run-detail');
    // wait until the refreshed runs landed: the renumbered run shows v1
    await waitFor(() => {
      const historyItems = screen.getAllByTestId('run-history-item');
      const renumbered = historyItems.find((item) => item.getAttribute('data-run-id') === 'run-2');
      expect(renumbered?.querySelector('.version-pill')?.textContent).toBe('v1');
    });

    const history = screen.getAllByTestId('run-history-item');
    expect(history).toHaveLength(2);
    const renumberedRun = history.find((item) => item.getAttribute('data-run-id') === 'run-2');
    const deletedResultRun = history.find((item) => item.getAttribute('data-run-id') === 'run-0');
    expect(renumberedRun).toBeDefined();
    expect(deletedResultRun).toBeDefined();
    // null resultVersionNo renders no version pill instead of "vnull"/"vundefined"
    expect(deletedResultRun?.querySelector('.version-pill')).toBeNull();
    expect(document.body.textContent ?? '').not.toMatch(/vundefined|vnull/);
    // the selected run (run-0) has resultVersionNo null -> no "产出版本" pill
    expect(screen.getByTestId('run-detail')).not.toHaveTextContent('产出版本');
    expect(screen.getByTestId('run-detail')).toHaveTextContent('已完成');
  });

  /* -------------------------- build conversations ------------------------ */

  it('loads the conversation selector and creates a new conversation that clears messages and shows the new-session hint', async () => {
    await renderWorkbench();

    const select = screen.getByTestId('conversation-select');
    expect(select).toHaveValue('app-1');
    expect(select).toBeEnabled();
    expect(select).toHaveAttribute('aria-label', '切换会话');
    expect(within(select).getByRole('option', { name: '做一个可玩的 2048 网页游戏' })).toBeInTheDocument();
    expect(mockedListAppConversations).toHaveBeenCalledWith('app-1');

    const newButton = screen.getByTestId('new-conversation-button');
    expect(newButton).toBeEnabled();
    expect(newButton).toHaveAttribute('aria-label', '开启新会话');
    expect(newButton).toHaveTextContent('新会话');
    expect(newButton).toHaveAttribute(
      'title',
      '开启新会话：模型将不携带之前对话的上下文，应用与版本保留，历史会话可随时切换回',
    );
    expect(screen.getByTestId('message-user')).toBeInTheDocument();

    const newConversations = [
      conversation({ id: 'app-1', seqNo: 0, title: '做一个可玩的 2048 网页游戏', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ];
    mockedCreateAppConversation.mockResolvedValueOnce(newConversations);

    fireEvent.click(newButton);

    await waitFor(() => expect(mockedCreateAppConversation).toHaveBeenCalledWith('app-1'));
    await waitFor(() => expect(screen.queryByTestId('message-user')).not.toBeInTheDocument());
    expect(screen.queryByTestId('message-agent')).not.toBeInTheDocument();
    // the fresh conversation shows the dedicated empty hint
    expect(screen.getByTestId('messages-empty')).toHaveTextContent(
      '这是一个新会话，模型不会携带之前会话的上下文；应用当前文件与版本均保留。在下方描述你想修改或新增的内容即可。',
    );
    await waitFor(() => expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1'));
    expect(
      within(screen.getByTestId('conversation-select'))
        .getAllByRole('option')
        .map((option) => option.textContent),
    ).toEqual(['做一个可玩的 2048 网页游戏', '新会话 1']);
    // versions, active badge and preview are untouched by a conversation change
    expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    expect(screen.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1');
    expect(mockedGetAppPreview.mock.calls.length).toBe(1);
  });

  it('switches to a historical conversation, locks the controls while busy, and replaces the messages', async () => {
    const oldMessages: ChatMessageVO[] = [
      { id: 'old-user', senderType: 'USER', content: '旧会话里的需求', runId: 'run-0', createTime: T0 },
      { id: 'old-agent', senderType: 'AGENT', senderName: '应用构建师', content: '旧会话里的回复', runId: 'run-0', createTime: T0 },
    ];
    mockedListAppMessages
      .mockResolvedValueOnce([]) // initial load: the current new conversation is empty
      .mockResolvedValueOnce(oldMessages); // after activating the old conversation
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);
    const activatedList = [
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: true, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: false, messageCount: 0 }),
    ];
    const switchDeferred = deferred<AppConversationVO[]>();
    mockedActivateAppConversation.mockReturnValueOnce(switchDeferred.promise);

    await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('这是一个新会话');

    // a draft prompt exists; switching must lock the composer so it cannot be
    // submitted to the old conversation while the request is in flight
    const input = screen.getByTestId('build-prompt-input');
    const submitButton = screen.getByTestId('build-submit-button');
    fireEvent.change(input, { target: { value: '切会话期间不要提交' } });
    expect(input).toHaveValue('切会话期间不要提交');

    fireEvent.change(screen.getByTestId('conversation-select'), { target: { value: 'app-1' } });
    await waitFor(() => expect(mockedActivateAppConversation).toHaveBeenCalledWith('app-1', 'app-1'));

    // while the switch is in flight both conversation controls are disabled
    expect(screen.getByTestId('conversation-select')).toBeDisabled();
    expect(screen.getByTestId('new-conversation-button')).toBeDisabled();
    expect(screen.getByTestId('messages-empty')).toBeInTheDocument();
    // ...and so is the composer: neither Enter nor clicking send submits a run
    expect(input).toBeDisabled();
    expect(submitButton).toBeDisabled();
    expect(input).toHaveAttribute('placeholder', '正在切换会话，请稍候…');
    expect(submitButton).toHaveAttribute('title', '正在切换会话，请稍候');
    fireEvent.keyDown(input, { key: 'Enter' });
    fireEvent.click(submitButton);
    expect(mockedSubmitAppRun).not.toHaveBeenCalled();

    await act(async () => {
      switchDeferred.resolve(activatedList);
    });

    await waitFor(() => expect(mockedListAppMessages).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.getByTestId('message-user')).toHaveTextContent('旧会话里的需求'));
    expect(screen.getByTestId('message-agent')).toHaveTextContent('旧会话里的回复');
    expect(screen.queryByTestId('messages-empty')).not.toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('conversation-select')).toHaveValue('app-1'));
    expect(screen.getByTestId('conversation-select')).toBeEnabled();
    expect(screen.getByTestId('new-conversation-button')).toBeEnabled();
    // the composer becomes usable again and the switch cleared the draft prompt
    await waitFor(() => expect(input).toBeEnabled());
    expect(submitButton).toBeEnabled();
    expect(input).toHaveValue('');
    expect(input.getAttribute('placeholder')).toContain('继续描述');
    expect(submitButton).toHaveAttribute('title', '发送需求');
    expect(mockedSubmitAppRun).not.toHaveBeenCalled();
    // versions and preview selection are not reset by a conversation switch
    expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    expect(mockedGetAppPreview.mock.calls.length).toBe(1);
  });

  it('does not create another conversation when the current one is already empty and resets the composer instead', async () => {
    mockedListAppMessages.mockResolvedValue([]);
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);

    await renderWorkbench();
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('这是一个新会话');
    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '还没发送的草稿' } });
    expect(input).toHaveValue('还没发送的草稿');

    fireEvent.click(screen.getByTestId('new-conversation-button'));

    await waitFor(() => expect(input).toHaveValue(''));
    expect(mockedCreateAppConversation).not.toHaveBeenCalled();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(screen.getByTestId('messages-empty')).toBeInTheDocument();
    expect(document.activeElement).toBe(input);
  });

  it('creates a new conversation from an empty default conversation (seqNo 0) instead of only resetting the composer', async () => {
    mockedListAppMessages.mockResolvedValue([]);
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '初始会话', current: true, messageCount: 0 }),
    ]);
    mockedCreateAppConversation.mockResolvedValueOnce([
      conversation({ id: 'app-1', seqNo: 0, title: '初始会话', current: false, messageCount: 0 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);

    await renderWorkbench();
    // an empty default conversation keeps the default hint and is not a "fresh session"
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('在下方描述你想构建或修改的内容');
    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '默认会话里的草稿' } });
    expect(input).toHaveValue('默认会话里的草稿');

    fireEvent.click(screen.getByTestId('new-conversation-button'));

    await waitFor(() => expect(mockedCreateAppConversation).toHaveBeenCalledWith('app-1'));
    await waitFor(() => expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1'));
    await waitFor(() => expect(input).toHaveValue(''));
    expect(
      within(screen.getByTestId('conversation-select'))
        .getAllByRole('option')
        .map((option) => option.textContent),
    ).toEqual(['初始会话', '新会话 1']);
    expect(screen.getByTestId('messages-empty')).toHaveTextContent(
      '这是一个新会话，模型不会携带之前会话的上下文',
    );
  });

  it('shows an error banner with the fallback message when creating a new conversation fails', async () => {
    await renderWorkbench();
    mockedCreateAppConversation.mockRejectedValueOnce(new Error(''));

    fireEvent.click(screen.getByTestId('new-conversation-button'));

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(banner).toHaveTextContent('开启新会话失败，请稍后重试');
    // current conversation and its messages are kept
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1');
    expect(screen.getByTestId('message-user')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('new-conversation-button')).toBeEnabled());
    expect(screen.getByTestId('conversation-select')).toBeEnabled();
  });

  it('maps A020002 on conversation switch to a friendly message and keeps the current conversation', async () => {
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);
    mockedListAppMessages.mockResolvedValue([]);
    mockedActivateAppConversation.mockRejectedValueOnce(new ApiError('应用锁被占用，会话切换被拒绝', 'A020002'));

    await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');

    fireEvent.change(screen.getByTestId('conversation-select'), { target: { value: 'app-1' } });

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(banner).toHaveTextContent('应用正在执行其他操作，请稍后重试');
    expect(banner).not.toHaveTextContent('应用锁被占用');
    // selection stays on the current conversation and no messages are fetched
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('这是一个新会话');
    expect(mockedListAppMessages).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(screen.getByTestId('conversation-select')).toBeEnabled());
    expect(screen.getByTestId('new-conversation-button')).toBeEnabled();

    // other failures still use the API message / fallback
    mockedActivateAppConversation.mockRejectedValueOnce(new Error(''));
    fireEvent.change(screen.getByTestId('conversation-select'), { target: { value: 'app-1' } });
    await waitFor(() => expect(screen.getByTestId('error-banner')).toHaveTextContent('切换会话失败，请稍后重试'));
    expect(mockedActivateAppConversation).toHaveBeenCalledTimes(2);
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
  });

  it('maps A020002 on new conversation creation to a friendly message', async () => {
    await renderWorkbench();
    mockedCreateAppConversation.mockRejectedValueOnce(new ApiError('应用锁被占用，新建会话被拒绝', 'A020002'));

    fireEvent.click(screen.getByTestId('new-conversation-button'));

    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(banner).toHaveTextContent('应用正在执行其他操作，请稍后重试');
    expect(banner).not.toHaveTextContent('应用锁被占用');
    // current conversation and its messages are kept
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1');
    expect(screen.getByTestId('message-user')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('new-conversation-button')).toBeEnabled());
    expect(screen.getByTestId('conversation-select')).toBeEnabled();
  });

  it('disables conversation deletion on the default conversation and explains why', async () => {
    await renderWorkbench();

    const deleteButton = screen.getByTestId('delete-conversation-button');
    expect(deleteButton).toBeDisabled();
    expect(deleteButton).toHaveAttribute('title', '默认会话不可删除');
    expect(deleteButton).toHaveAttribute('aria-label', '删除当前会话');

    fireEvent.click(deleteButton);
    expect(screen.queryByTestId('conversation-delete-modal')).not.toBeInTheDocument();
    expect(mockedDeleteAppConversation).not.toHaveBeenCalled();
  });

  it('requires confirmation before deleting the current conversation and falls back to the default conversation', async () => {
    mockedListAppMessages
      .mockResolvedValueOnce([]) // initial load: c1 is empty
      .mockResolvedValueOnce(defaultMessages()); // after deletion: default conversation history
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);
    const deleteDeferred = deferred<AppConversationVO[]>();
    mockedDeleteAppConversation.mockReturnValueOnce(deleteDeferred.promise);

    await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '待删除会话里的草稿' } });

    const deleteButton = screen.getByTestId('delete-conversation-button');
    expect(deleteButton).toBeEnabled();
    expect(deleteButton).toHaveAttribute('title', '删除会话「新会话 1」');
    fireEvent.click(deleteButton);

    const modal = screen.getByTestId('conversation-delete-modal');
    expect(modal).toHaveTextContent('确定要删除会话「新会话 1」吗？删除后不可恢复。');
    expect(modal).toHaveTextContent('全部消息、上传图片');
    // opening the confirmation never deletes anything by itself
    expect(mockedDeleteAppConversation).not.toHaveBeenCalled();

    // cancel keeps the conversation, its messages and the draft untouched
    fireEvent.click(screen.getByTestId('conversation-delete-cancel-button'));
    expect(screen.queryByTestId('conversation-delete-modal')).not.toBeInTheDocument();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(input).toHaveValue('待删除会话里的草稿');
    expect(mockedDeleteAppConversation).not.toHaveBeenCalled();

    // open again and confirm
    fireEvent.click(deleteButton);
    fireEvent.click(screen.getByTestId('conversation-delete-confirm-button'));
    await waitFor(() => expect(mockedDeleteAppConversation).toHaveBeenCalledWith('app-1', 'app-1-c1'));

    // while the delete request is in flight the confirmation and conversation controls are locked
    expect(screen.getByTestId('conversation-delete-confirm-button')).toBeDisabled();
    expect(screen.getByTestId('conversation-delete-cancel-button')).toBeDisabled();
    expect(screen.getByTestId('conversation-select')).toBeDisabled();
    expect(screen.getByTestId('new-conversation-button')).toBeDisabled();
    expect(screen.getByTestId('delete-conversation-button')).toBeDisabled();
    expect(screen.getByTestId('build-prompt-input')).toBeDisabled();

    await act(async () => {
      deleteDeferred.resolve([
        conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: true, messageCount: 2 }),
      ]);
    });

    await waitFor(() => expect(screen.getByTestId('conversation-select')).toHaveValue('app-1'));
    await waitFor(() => expect(screen.getByTestId('message-user')).toHaveTextContent('做一个可玩的 2048 网页游戏'));
    expect(screen.queryByTestId('conversation-delete-modal')).not.toBeInTheDocument();
    expect(
      within(screen.getByTestId('conversation-select'))
        .getAllByRole('option')
        .map((option) => option.textContent),
    ).toEqual(['旧会话']);
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('已删除会话「新会话 1」，该会话不可恢复。');
    // the draft was cleared and the default conversation's delete button is disabled again
    await waitFor(() => expect(screen.getByTestId('build-prompt-input')).toHaveValue(''));
    expect(screen.getByTestId('delete-conversation-button')).toBeDisabled();
    // versions and preview are untouched by a conversation deletion
    expect(screen.getAllByTestId('version-item')).toHaveLength(2);
    expect(mockedGetAppPreview.mock.calls.length).toBe(1);
  });

  it('keeps the conversation when deletion fails and shows a mapped error inside the modal', async () => {
    mockedListAppMessages.mockResolvedValue([]);
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ]);
    mockedDeleteAppConversation.mockRejectedValueOnce(new ApiError('会话不存在', 'A020015'));

    await renderWorkbench();
    fireEvent.click(screen.getByTestId('delete-conversation-button'));
    fireEvent.click(screen.getByTestId('conversation-delete-confirm-button'));

    expect(await screen.findByTestId('conversation-delete-error')).toHaveTextContent('会话不存在或已删除');
    expect(screen.getByTestId('conversation-delete-modal')).toBeInTheDocument();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    await waitFor(() => expect(screen.getByTestId('conversation-delete-confirm-button')).toBeEnabled());
    expect(screen.getByTestId('new-conversation-button')).toBeEnabled();

    // a generic failure uses the fallback message and the modal stays open for retry
    mockedDeleteAppConversation.mockRejectedValueOnce(new Error(''));
    fireEvent.click(screen.getByTestId('conversation-delete-confirm-button'));
    await waitFor(() =>
      expect(screen.getByTestId('conversation-delete-error')).toHaveTextContent('删除会话失败，请稍后重试'),
    );
    // cancel closes the modal after an error
    fireEvent.click(screen.getByTestId('conversation-delete-cancel-button'));
    expect(screen.queryByTestId('conversation-delete-modal')).not.toBeInTheDocument();
  });

  it('locks version deletion and conversation controls while a run is active', async () => {
    const liveRun = run({ id: 'run-live', status: 'RUNNING', phase: 'BUILDING', prompt: '继续修改' });
    mockedGetApp.mockResolvedValue(detail({ currentRun: liveRun, latestRun: liveRun }));
    mockedListAppRuns.mockResolvedValue([liveRun]);
    mockedListAppMessages.mockResolvedValue([
      { id: 'u-live', senderType: 'USER', content: '继续修改', runId: 'run-live', createTime: T0 },
    ]);

    await renderWorkbench();
    await screen.findByTestId('run-stop-button');
    fireEvent.click(screen.getByTestId('panel-tab-versions'));
    const items = await screen.findAllByTestId('version-item');

    items.forEach((item) => {
      expect(within(item).getByTestId('version-delete-button')).toBeDisabled();
    });
    expect(within(items[0]).getByTestId('version-delete-button')).toHaveAttribute(
      'title',
      '应用正在运行，暂不能删除版本',
    );
    const hint = screen.getByTestId('version-lock-hint');
    expect(hint).toHaveTextContent('版本切换暂时锁定');
    expect(hint).toHaveTextContent('版本删除也不可用');
    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    expect(screen.queryByTestId('version-delete-modal')).not.toBeInTheDocument();
    expect(mockedDeleteAppVersion).not.toHaveBeenCalled();

    // conversation switching / new conversation are locked while running
    expect(screen.getByTestId('conversation-select')).toBeDisabled();
    expect(screen.getByTestId('new-conversation-button')).toBeDisabled();
    expect(screen.getByTestId('delete-conversation-button')).toBeDisabled();
  });

  it('restores the current conversation from the conversation list after a reload', async () => {
    const initial = [
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: true, messageCount: 0 }),
    ];
    mockedListAppConversations.mockResolvedValue(initial);
    mockedListAppMessages.mockResolvedValue([]);

    const first = await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('这是一个新会话');
    first.unmount();

    // re-render behaves like a page reload: detail + conversation list restore it
    mockedGetApp.mockResolvedValue(detail({ currentConversationId: 'app-1-c1' }));
    await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(
      within(screen.getByTestId('conversation-select')).getByRole('option', { name: '新会话 1' }),
    ).toBeInTheDocument();
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('这是一个新会话');
  });

  it('falls back to detail.currentConversationId and then the first conversation when no current flag is set', async () => {
    const list = [
      conversation({ id: 'app-1', seqNo: 0, title: '旧会话', current: false, messageCount: 2 }),
      conversation({ id: 'app-1-c1', seqNo: 1, title: '新会话 1', current: false, messageCount: 0 }),
    ];
    mockedListAppConversations.mockResolvedValue(list);
    mockedGetApp.mockResolvedValue(detail({ currentConversationId: 'app-1-c1' }));

    const first = await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    first.unmount();

    mockedGetApp.mockResolvedValue(detail());
    await renderWorkbench();
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1');
  });

  it('refreshes the conversation list after submitting a run so the conversation title updates immediately', async () => {
    await renderWorkbench();
    const select = screen.getByTestId('conversation-select');
    expect(within(select).getByRole('option', { name: '做一个可玩的 2048 网页游戏' })).toBeInTheDocument();
    expect(mockedListAppConversations).toHaveBeenCalledTimes(1);

    mockedListAppConversations.mockResolvedValueOnce([
      conversation({ id: 'app-1', seqNo: 0, title: '把界面改成深色主题', current: true, messageCount: 3 }),
    ]);

    fireEvent.change(screen.getByTestId('build-prompt-input'), { target: { value: '把界面改成深色主题' } });
    fireEvent.click(screen.getByTestId('build-submit-button'));

    await waitFor(() => expect(mockedListAppConversations).toHaveBeenCalledTimes(2));
    await waitFor(() =>
      expect(
        within(screen.getByTestId('conversation-select')).getByRole('option', { name: '把界面改成深色主题' }),
      ).toBeInTheDocument(),
    );
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1');
  });

  /* ------------------- right side panel collapse / expand ---------------- */

  it('collapses and expands the right panel, keeps the active tab label, and resets on app switch', async () => {
    const { rerender } = await renderWorkbench();
    const body = screen.getByTestId('workbench-body');
    expect(body).toHaveAttribute('data-side-collapsed', 'false');
    expect(body).toHaveAttribute('data-collapsed', 'false');
    expect(screen.getByTestId('side-panel')).not.toHaveClass('is-collapsed');

    // Expanded: tabs stay intact and the collapse control sits in the tab row.
    expect(screen.getByTestId('panel-tab-versions')).toBeInTheDocument();
    expect(screen.getByTestId('panel-tab-runs')).toBeInTheDocument();
    expect(screen.getByTestId('panel-tab-files')).toBeInTheDocument();
    const collapseButton = screen.getByTestId('side-panel-toggle');
    expect(collapseButton).toHaveAttribute('aria-label', '收起右侧面板');
    expect(collapseButton).toHaveAttribute('title', '收起右侧面板');
    expect(collapseButton.closest('.panel-tabs')).not.toBeNull();

    // Collapse while on the runs tab.
    fireEvent.click(screen.getByTestId('panel-tab-runs'));
    await screen.findByTestId('run-detail');
    fireEvent.click(collapseButton);

    await waitFor(() => expect(body).toHaveAttribute('data-side-collapsed', 'true'));
    expect(screen.getByTestId('side-panel')).toHaveClass('is-collapsed');
    expect(screen.queryByTestId('panel-tab-runs')).not.toBeInTheDocument();
    // Preview stays mounted and the app content is untouched.
    expect(await screen.findByTestId('preview-frame')).toBeInTheDocument();

    const collapsedRail = screen.getByTestId('side-panel-collapsed');
    expect(collapsedRail).toHaveTextContent('运行');
    const expandButton = within(collapsedRail).getByTestId('side-panel-toggle');
    expect(expandButton).toHaveAttribute('aria-label', '展开右侧面板');
    expect(expandButton).toHaveAttribute('title', '展开右侧面板');

    // Expand restores the tabs with the previously active tab still selected.
    fireEvent.click(expandButton);
    await waitFor(() => expect(body).toHaveAttribute('data-side-collapsed', 'false'));
    expect(screen.queryByTestId('side-panel-collapsed')).not.toBeInTheDocument();
    expect(screen.getByTestId('panel-tab-runs')).toHaveAttribute('aria-selected', 'true');

    // Both panels can be collapsed at the same time.
    fireEvent.click(screen.getByTestId('build-panel-toggle'));
    fireEvent.click(screen.getByTestId('side-panel-toggle'));
    await waitFor(() => {
      expect(body).toHaveAttribute('data-collapsed', 'true');
      expect(body).toHaveAttribute('data-side-collapsed', 'true');
    });
    expect(screen.getByTestId('side-panel-collapsed')).toBeInTheDocument();
    expect(screen.getByTestId('preview-frame')).toBeInTheDocument();

    // Switching the app resets the side panel to expanded.
    mockedGetApp.mockImplementation(async (id: string) =>
      detail({ id, name: id === 'app-2' ? '第二个应用' : '我的 2048' }),
    );
    rerender(<Workbench appId="app-2" />);
    await waitFor(() => expect(screen.getByTestId('app-header-name')).toHaveTextContent('第二个应用'));
    expect(screen.getByTestId('workbench-body')).toHaveAttribute('data-side-collapsed', 'false');
    expect(screen.getByTestId('side-panel')).not.toHaveClass('is-collapsed');
    expect(screen.getByTestId('side-panel-toggle')).toHaveAttribute('aria-label', '收起右侧面板');
  });

  it('shows a running indicator on the collapsed right-panel rail and disables the composer tools while running', async () => {
    const liveRun = run({ id: 'run-live', status: 'RUNNING', phase: 'BUILDING', prompt: '继续修改' });
    mockedGetApp.mockResolvedValue(detail({ currentRun: liveRun, latestRun: liveRun }));
    mockedListAppRuns.mockResolvedValue([liveRun]);
    mockedListAppMessages.mockResolvedValue([
      { id: 'u-live', senderType: 'USER', content: '继续修改', runId: 'run-live', createTime: T0 },
    ]);

    await renderWorkbench();
    await screen.findByTestId('run-stop-button');

    // Toolbar entries are locked together with the composer while a run is active.
    expect(screen.getByTestId('composer-skill-button')).toBeDisabled();
    expect(screen.getByTestId('composer-mcp-button')).toBeDisabled();
    expect(screen.getByTestId('composer-image-button')).toBeDisabled();

    // The active run selected the runs tab on load; collapsing keeps the label
    // and surfaces the running indicator on the rail.
    fireEvent.click(screen.getByTestId('side-panel-toggle'));
    const rail = await screen.findByTestId('side-panel-collapsed');
    expect(rail).toHaveTextContent('运行');
    expect(within(rail).getByTestId('side-collapsed-running')).toBeInTheDocument();
  });

  it('gives persisted tool cards a focusable full-detail title', async () => {
    mockedListAppMessages.mockResolvedValue([
      { id: 'u-hover', senderType: 'USER', content: '写一个很长的需求', runId: 'run-0', createTime: T0 },
      {
        id: 'a-hover',
        senderType: 'AGENT',
        senderName: '应用构建师',
        content: '处理完成',
        runId: 'run-0',
        createTime: T0,
        toolEvents: JSON.stringify([
          { type: 'tool_use', payload: { tool: 'app_write_file', toolCallId: 'c1', summary: LONG_TOOL_DETAIL } },
          {
            type: 'tool_result',
            payload: { tool: 'app_write_file', toolCallId: 'c1', ok: true, summary: LONG_TOOL_DETAIL, durationMs: 900 },
          },
        ]),
      },
    ]);

    await renderWorkbench();
    const card = screen.getByTestId('tool-call');
    expect(card).toHaveAttribute('tabindex', '0');
    expect(card).toHaveAttribute('title', `写入文件：${LONG_TOOL_DETAIL}`);
    // The full summary stays in the DOM; CSS handles the single-line clamp.
    expect(within(card).getByText(LONG_TOOL_DETAIL)).toBeInTheDocument();
  });

  /* ------------------- composer: Skill / MCP mounts --------------------- */

  it('mounts and removes Skills and MCP configs from the composer menus with optimistic chips and persisted capabilities', async () => {
    await renderWorkbench();
    expect(screen.queryByTestId('composer-mounts')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('composer-skill-button'));
    const skillMenu = await screen.findByTestId('composer-skill-menu');
    expect(skillMenu).toHaveAttribute('aria-label', '选择要挂载的 Skill');
    const skillOptions = await within(skillMenu).findAllByTestId('composer-skill-option');
    // Only `enabled !== false` options are listed.
    expect(skillOptions).toHaveLength(1);
    expect(skillOptions[0]).toHaveAttribute('data-skill-id', 'sk-trip');
    expect(skillOptions[0]).toHaveAttribute('aria-checked', 'false');
    expect(skillOptions[0]).toHaveTextContent('trip-map-builder');
    expect(within(skillMenu).getByTestId('composer-skill-manage')).toHaveAttribute('href', '/console/skills');

    fireEvent.click(skillOptions[0]);
    const skillChip = await screen.findByTestId('composer-skill-chip');
    expect(skillChip).toHaveAttribute('data-skill-id', 'sk-trip');
    expect(skillChip).toHaveTextContent('Skill · trip-map-builder');
    expect(skillOptions[0]).toHaveAttribute('aria-checked', 'true');
    // Clicking an option toggles selection but keeps the menu open.
    expect(screen.getByTestId('composer-skill-menu')).toBeInTheDocument();
    expect(screen.getByTestId('composer-skill-count')).toHaveTextContent('1');
    await waitFor(() =>
      expect(mockedUpdateAppConversationCapabilities).toHaveBeenCalledWith('app-1', 'app-1', {
        skillIds: ['sk-trip'],
        mcpConfigIds: [],
      }),
    );

    // Only one menu is open at a time.
    fireEvent.click(screen.getByTestId('composer-mcp-button'));
    expect(screen.queryByTestId('composer-skill-menu')).not.toBeInTheDocument();
    const mcpMenu = await screen.findByTestId('composer-mcp-menu');
    const mcpOptions = await within(mcpMenu).findAllByTestId('composer-mcp-option');
    expect(mcpOptions).toHaveLength(1);
    expect(mcpOptions[0]).toHaveAttribute('data-mcp-id', 'mcp-quote');
    expect(within(mcpMenu).getByTestId('composer-mcp-manage')).toHaveAttribute('href', '/console/mcp-configs');
    fireEvent.click(mcpOptions[0]);
    const mcpChip = await screen.findByTestId('composer-mcp-chip');
    expect(mcpChip).toHaveAttribute('data-mcp-id', 'mcp-quote');
    expect(mcpChip).toHaveTextContent('MCP · 行情');
    expect(screen.getByTestId('composer-mcp-count')).toHaveTextContent('1');
    await waitFor(() =>
      expect(mockedUpdateAppConversationCapabilities).toHaveBeenLastCalledWith('app-1', 'app-1', {
        skillIds: ['sk-trip'],
        mcpConfigIds: ['mcp-quote'],
      }),
    );

    // Clicking outside closes the open menu.
    fireEvent.mouseDown(screen.getByTestId('messages-panel'));
    expect(screen.queryByTestId('composer-mcp-menu')).not.toBeInTheDocument();

    // Esc closes an open menu.
    fireEvent.click(screen.getByTestId('composer-skill-button'));
    await screen.findByTestId('composer-skill-menu');
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByTestId('composer-skill-menu')).not.toBeInTheDocument();

    // Removing chips goes through the same optimistic save.
    fireEvent.click(screen.getByRole('button', { name: '移除 Skill trip-map-builder' }));
    await waitFor(() => expect(screen.queryByTestId('composer-skill-chip')).not.toBeInTheDocument());
    await waitFor(() =>
      expect(mockedUpdateAppConversationCapabilities).toHaveBeenLastCalledWith('app-1', 'app-1', {
        skillIds: [],
        mcpConfigIds: ['mcp-quote'],
      }),
    );
    fireEvent.click(screen.getByRole('button', { name: '移除 MCP 行情' }));
    await waitFor(() => expect(screen.queryByTestId('composer-mounts')).not.toBeInTheDocument());
    await waitFor(() =>
      expect(mockedUpdateAppConversationCapabilities).toHaveBeenLastCalledWith('app-1', 'app-1', {
        skillIds: [],
        mcpConfigIds: [],
      }),
    );
  });

  it('keeps the workbench usable when the Skill / MCP lists fail to load and shows menu error / empty states', async () => {
    mockedListSkillPackages.mockRejectedValueOnce(new Error('skill list down'));
    mockedListMcpConfigs.mockResolvedValueOnce([]);

    await renderWorkbench();
    expect(screen.getByTestId('app-header-name')).toHaveTextContent('我的 2048');
    expect(screen.getByTestId('composer-skill-button')).toBeEnabled();

    fireEvent.click(screen.getByTestId('composer-skill-button'));
    const skillEmpty = await screen.findByTestId('composer-skill-empty');
    expect(skillEmpty).toHaveTextContent('Skill 列表加载失败，请稍后重试');
    expect(screen.queryByTestId('composer-skill-option')).not.toBeInTheDocument();

    fireEvent.click(screen.getByTestId('composer-mcp-button'));
    expect(screen.queryByTestId('composer-skill-menu')).not.toBeInTheDocument();
    const mcpEmpty = await screen.findByTestId('composer-mcp-empty');
    expect(mcpEmpty).toHaveTextContent('暂无可用 MCP');
    expect(within(screen.getByTestId('composer-mcp-menu')).getByTestId('composer-mcp-manage')).toHaveAttribute(
      'href',
      '/console/mcp-configs',
    );
  });

  it('serializes capability saves, applies only the latest list result and rolls back to the last confirmed mounts on failure', async () => {
    mockedListSkillPackages.mockResolvedValue([
      skillPackage({ id: 'sk-a', name: 'Skill A' }),
      skillPackage({ id: 'sk-b', name: 'Skill B' }),
    ]);
    await renderWorkbench();

    const first = deferred<AppConversationVO[]>();
    const second = deferred<AppConversationVO[]>();
    mockedUpdateAppConversationCapabilities.mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise);

    fireEvent.click(screen.getByTestId('composer-skill-button'));
    await screen.findByTestId('composer-skill-menu');
    await within(screen.getByTestId('composer-skill-menu')).findAllByTestId('composer-skill-option');
    const optionOf = (id: string) =>
      within(screen.getByTestId('composer-skill-menu'))
        .getAllByTestId('composer-skill-option')
        .find((option) => option.getAttribute('data-skill-id') === id);

    fireEvent.click(optionOf('sk-a') as HTMLElement);
    fireEvent.click(optionOf('sk-b') as HTMLElement);

    // Both chips appear optimistically, but only the first save is in flight.
    await waitFor(() => expect(screen.getAllByTestId('composer-skill-chip')).toHaveLength(2));
    await waitFor(() => expect(mockedUpdateAppConversationCapabilities).toHaveBeenCalledTimes(1));
    expect(mockedUpdateAppConversationCapabilities).toHaveBeenNthCalledWith(1, 'app-1', 'app-1', {
      skillIds: ['sk-a'],
      mcpConfigIds: [],
    });

    // A stale (non-latest) response is ignored; the queued save runs afterwards.
    await act(async () => {
      first.resolve([
        conversation({ id: 'app-1', title: '中间结果不应生效', current: true, messageCount: 2, skillIds: ['sk-a'] }),
      ]);
    });
    await waitFor(() => expect(mockedUpdateAppConversationCapabilities).toHaveBeenCalledTimes(2));
    expect(mockedUpdateAppConversationCapabilities).toHaveBeenNthCalledWith(2, 'app-1', 'app-1', {
      skillIds: ['sk-a', 'sk-b'],
      mcpConfigIds: [],
    });
    expect(
      within(screen.getByTestId('conversation-select')).queryByRole('option', { name: '中间结果不应生效' }),
    ).not.toBeInTheDocument();

    // The last save fails: roll back to the last confirmed state (only sk-a).
    await act(async () => {
      second.reject(new ApiError('所选 Skill 不存在、已停用或无权访问', 'A020016'));
    });
    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(banner).toHaveTextContent('所选 Skill 不存在、已停用或无权访问');
    await waitFor(() => {
      const chips = screen.getAllByTestId('composer-skill-chip');
      expect(chips).toHaveLength(1);
      expect(chips[0]).toHaveAttribute('data-skill-id', 'sk-a');
    });
    expect(screen.getByTestId('composer-skill-count')).toHaveTextContent('1');
  });

  it('rolls back a single optimistic MCP mount and shows the error when saving fails', async () => {
    await renderWorkbench();
    const pending = deferred<AppConversationVO[]>();
    mockedUpdateAppConversationCapabilities.mockReturnValueOnce(pending.promise);

    fireEvent.click(screen.getByTestId('composer-mcp-button'));
    const menu = await screen.findByTestId('composer-mcp-menu');
    fireEvent.click(await within(menu).findByTestId('composer-mcp-option'));

    // Optimistic chip + count while the PUT is still in flight.
    const chip = await screen.findByTestId('composer-mcp-chip');
    expect(chip).toHaveAttribute('data-mcp-id', 'mcp-quote');
    expect(screen.getByTestId('composer-mcp-count')).toHaveTextContent('1');
    expect(screen.queryByTestId('error-banner')).not.toBeInTheDocument();

    await act(async () => {
      pending.reject(new ApiError('所选 MCP 配置不存在、已停用或无权访问', 'A020017'));
    });
    await waitFor(() => expect(screen.queryByTestId('composer-mcp-chip')).not.toBeInTheDocument());
    expect(screen.queryByTestId('composer-mounts')).not.toBeInTheDocument();
    expect(screen.queryByTestId('composer-mcp-count')).not.toBeInTheDocument();
    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveTextContent('所选 MCP 配置不存在、已停用或无权访问');
  });

  /* ----------------------- composer: image handling --------------------- */

  it('validates image format, size and count with the contract messages before uploading', async () => {
    await renderWorkbench();
    const input = screen.getByTestId('composer-image-input');
    expect(input).toHaveAttribute('type', 'file');
    expect(input).toHaveAttribute('multiple');
    expect(input).toHaveAttribute('accept', 'image/png,image/jpeg,image/webp,image/gif');

    // Format is checked first.
    chooseImages([fileOf('note.txt', 'text/plain')]);
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('仅支持 PNG、JPEG、WebP、GIF 格式的图片。');
    expect(mockedUploadAppAttachment).not.toHaveBeenCalled();
    expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument();

    // Size is checked next (5MB limit).
    chooseImages([fileOf('big.png', 'image/png', 5 * 1024 * 1024 + 1)]);
    await waitFor(() =>
      expect(screen.getByTestId('error-banner')).toHaveTextContent('单张图片不能超过 5MB。'),
    );
    expect(mockedUploadAppAttachment).not.toHaveBeenCalled();

    // At most 4 images per selection: the 5th is rejected.
    chooseImages([
      fileOf('1.png', 'image/png'),
      fileOf('2.png', 'image/png'),
      fileOf('3.jpeg', 'image/jpeg'),
      fileOf('4.webp', 'image/webp'),
      fileOf('5.gif', 'image/gif'),
    ]);
    await waitFor(() => expect(screen.getAllByTestId('composer-image-preview')).toHaveLength(4));
    await waitFor(() =>
      expect(screen.getByTestId('error-banner')).toHaveTextContent('每次最多添加 4 张图片。'),
    );
    expect(mockedUploadAppAttachment).toHaveBeenCalledTimes(4);
    expect(mockedUploadAppAttachment.mock.calls[4]).toBeUndefined();
  });

  it('blocks image selection with a model-config action when the default model lacks vision support', async () => {
    mockedGetApp.mockResolvedValue(detail({ defaultModelSupportsVision: false }));
    await renderWorkbench();

    chooseImages([fileOf('ref.png', 'image/png')]);
    const banner = await screen.findByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(banner).toHaveTextContent('当前默认模型不支持图片输入，无法添加图片。请先到「模型配置」开启“图片输入”。');
    expect(within(banner).getByRole('link', { name: '去配置模型' })).toHaveAttribute('href', '/console/models');
    expect(mockedUploadAppAttachment).not.toHaveBeenCalled();
    expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument();
  });

  it('uploads selected images with a loading state, blocks sending meanwhile and sends attachments with mounts in the payload', async () => {
    await renderWorkbench();
    // Mount a Skill so we can verify mounts survive a successful send.
    fireEvent.click(screen.getByTestId('composer-skill-button'));
    const skillMenu = await screen.findByTestId('composer-skill-menu');
    fireEvent.click(await within(skillMenu).findByTestId('composer-skill-option'));
    await screen.findByTestId('composer-skill-chip');

    const uploadDeferred = deferred<AppAttachmentVO>();
    mockedUploadAppAttachment.mockReturnValueOnce(uploadDeferred.promise);
    chooseImages([fileOf('参考图.png', 'image/png')]);

    // While uploading: thumbnail with loading indicator, remove available, send locked.
    const preview = await screen.findByTestId('composer-image-preview');
    expect(preview).toHaveAttribute('data-file-name', '参考图.png');
    expect(preview).toHaveAttribute('data-uploading', 'true');
    expect(within(preview).getByRole('status', { name: '图片上传中' })).toBeInTheDocument();
    expect(within(preview).getByTestId('composer-image-remove')).toBeEnabled();
    const submitButton = screen.getByTestId('build-submit-button');
    expect(submitButton).toBeDisabled();
    expect(submitButton).toHaveAttribute('title', '图片正在上传，请稍候');

    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '参考这张图做个落地页' } });
    // Enter is the fallback path: it must warn instead of submitting.
    fireEvent.keyDown(input, { key: 'Enter' });
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('图片正在上传，请稍候再发送');
    expect(mockedSubmitAppRun).not.toHaveBeenCalled();

    await act(async () => {
      uploadDeferred.resolve({ id: 'att-1', fileName: '参考图.png', mimeType: 'image/png', sizeBytes: 8 });
    });
    await waitFor(() => expect(screen.getByTestId('composer-image-preview')).toHaveAttribute('data-uploading', 'false'));
    expect(screen.queryByRole('status', { name: '图片上传中' })).not.toBeInTheDocument();
    await waitFor(() => expect(submitButton).toBeEnabled());

    fireEvent.click(submitButton);
    await waitFor(() =>
      expect(mockedSubmitAppRun).toHaveBeenCalledWith(
        'app-1',
        expect.objectContaining({
          prompt: '参考这张图做个落地页',
          skillIds: ['sk-trip'],
          mcpConfigIds: [],
          attachmentIds: ['att-1'],
        }),
      ),
    );

    // Sent images leave the composer (but are not deleted); mounts stay mounted.
    await waitFor(() => expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument());
    expect(mockedDeleteAppAttachment).not.toHaveBeenCalled();
    expect(screen.getByTestId('composer-skill-chip')).toHaveAttribute('data-skill-id', 'sk-trip');

    // Optimistic user bubble immediately shows the image + capability chip.
    await waitFor(() => {
      const users = screen.getAllByTestId('message-user');
      expect(users[users.length - 1]).toHaveTextContent('参考这张图做个落地页');
    });
    const users = screen.getAllByTestId('message-user');
    const optimisticBubble = users[users.length - 1];
    const img = within(optimisticBubble).getByTestId('message-attachment');
    expect(img).toHaveAttribute('alt', '参考图.png');
    expect(img).toHaveAttribute('src', appAttachmentUrl('app-1', 'att-1'));
    const capabilities = within(optimisticBubble).getByTestId('message-capabilities');
    expect(capabilities).toHaveTextContent('Skill · trip-map-builder');
    expect(within(capabilities).getAllByTestId('message-capability-chip')).toHaveLength(1);
  });

  it('removes a pending image and best-effort deletes its uploaded attachment, ignoring cleanup failures', async () => {
    await renderWorkbench();
    mockedUploadAppAttachment.mockResolvedValueOnce({
      id: 'att-rm',
      fileName: 'removed.png',
      mimeType: 'image/png',
      sizeBytes: 8,
    });
    mockedDeleteAppAttachment.mockRejectedValueOnce(new Error('cleanup failed'));

    chooseImages([fileOf('removed.png', 'image/png')]);
    const preview = await screen.findByTestId('composer-image-preview');
    await waitFor(() => expect(preview).toHaveAttribute('data-uploading', 'false'));
    const removeButton = within(preview).getByTestId('composer-image-remove');
    expect(removeButton).toHaveAttribute('aria-label', '移除图片 removed.png');
    fireEvent.click(removeButton);

    await waitFor(() => expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument());
    expect(mockedDeleteAppAttachment).toHaveBeenCalledWith('app-1', 'att-rm');
    // Cleanup failures are ignored and never surface as an error banner.
    expect(screen.queryByTestId('error-banner')).not.toBeInTheDocument();
  });

  it('cleans up a late upload when a pending image is removed while still uploading', async () => {
    await renderWorkbench();
    const pendingUpload = deferred<AppAttachmentVO>();
    mockedUploadAppAttachment.mockReturnValueOnce(pendingUpload.promise);
    chooseImages([fileOf('late.png', 'image/png')]);

    const preview = await screen.findByTestId('composer-image-preview');
    expect(preview).toHaveAttribute('data-uploading', 'true');
    fireEvent.click(within(preview).getByTestId('composer-image-remove'));
    await waitFor(() => expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument());

    await act(async () => {
      pendingUpload.resolve({ id: 'att-late', fileName: 'late.png', mimeType: 'image/png', sizeBytes: 8 });
    });
    await waitFor(() => expect(mockedDeleteAppAttachment).toHaveBeenCalledWith('app-1', 'att-late'));
    expect(screen.queryByTestId('composer-image-preview')).not.toBeInTheDocument();
    expect(screen.queryByTestId('error-banner')).not.toBeInTheDocument();
  });

  it('shows the upload error banner and drops the failed image while keeping the draft', async () => {
    await renderWorkbench();
    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '保留这段草稿' } });

    mockedUploadAppAttachment.mockRejectedValueOnce(new ApiError('图片格式不受支持', 'A020008'));
    chooseImages([fileOf('bad.png', 'image/png')]);
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('图片格式不受支持');
    await waitFor(() => expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument());
    expect(input).toHaveValue('保留这段草稿');

    // Fallback message when the error carries no readable message.
    mockedUploadAppAttachment.mockRejectedValueOnce(new Error(''));
    chooseImages([fileOf('bad2.png', 'image/png')]);
    await waitFor(() => expect(screen.getByTestId('error-banner')).toHaveTextContent('图片上传失败，请稍后重试'));
    await waitFor(() => expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument());
    expect(input).toHaveValue('保留这段草稿');
  });

  it('keeps the prompt and pending images when submitting fails and maps A020019 to a model-config banner', async () => {
    await renderWorkbench();
    mockedUploadAppAttachment.mockResolvedValueOnce({
      id: 'att-keep',
      fileName: 'keep.png',
      mimeType: 'image/png',
      sizeBytes: 8,
    });
    chooseImages([fileOf('keep.png', 'image/png')]);
    const preview = await screen.findByTestId('composer-image-preview');
    await waitFor(() => expect(preview).toHaveAttribute('data-uploading', 'false'));
    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '提交失败也要保留' } });

    // Generic failure (A020018): the draft and pending image are preserved.
    mockedSubmitAppRun.mockRejectedValueOnce(new ApiError('所选图片不存在或已失效，请重新上传', 'A020018'));
    fireEvent.click(screen.getByTestId('build-submit-button'));
    expect(await screen.findByTestId('error-banner')).toHaveTextContent('所选图片不存在或已失效，请重新上传');
    expect(input).toHaveValue('提交失败也要保留');
    expect(screen.getByTestId('composer-image-preview')).toHaveAttribute('data-file-name', 'keep.png');
    expect(mockedDeleteAppAttachment).not.toHaveBeenCalled();
    await waitFor(() => expect(screen.getByTestId('build-submit-button')).toBeEnabled());

    // A020019: the default model no longer accepts images -> error banner with
    // the 「去配置模型」 action, draft + pending images still preserved.
    mockedSubmitAppRun.mockRejectedValueOnce(
      new ApiError('当前默认模型不支持图片输入，请先启用支持图片输入的模型或移除图片', 'A020019'),
    );
    fireEvent.click(screen.getByTestId('build-submit-button'));
    await waitFor(() => expect(screen.getByTestId('error-banner')).toHaveTextContent('当前默认模型不支持图片输入'));
    const banner = screen.getByTestId('error-banner');
    expect(banner).toHaveAttribute('data-kind', 'error');
    expect(within(banner).getByRole('link', { name: '去配置模型' })).toHaveAttribute('href', '/console/models');
    expect(input).toHaveValue('提交失败也要保留');
    expect(screen.getByTestId('composer-image-preview')).toHaveAttribute('data-file-name', 'keep.png');
    expect(mockedSubmitAppRun).toHaveBeenCalledTimes(2);
    expect(mockedDeleteAppAttachment).not.toHaveBeenCalled();
  });

  it('renders persisted attachments and capability chips, restores saved mounts on load and drops unavailable IDs from saves', async () => {
    mockedListAppMessages.mockResolvedValue([
      {
        id: 'u-att',
        senderType: 'USER',
        content: '按参考图改造首页',
        runId: 'run-0',
        createTime: T0,
        attachments: [{ id: 'att-history', fileName: '历史图.png', mimeType: 'image/png', sizeBytes: 2048 }],
        capabilities: {
          skills: [{ id: 'sk-trip', name: 'trip-map-builder' }],
          mcpConfigs: [{ id: 'mcp-quote', name: '行情' }],
        },
      },
      {
        id: 'a-att',
        senderType: 'AGENT',
        senderName: '应用构建师',
        content: '已按图完成',
        runId: 'run-0',
        createTime: T0,
      },
    ]);
    mockedListAppConversations.mockResolvedValue([
      conversation({
        id: 'app-1',
        title: '做一个可玩的 2048 网页游戏',
        current: true,
        messageCount: 2,
        skillIds: ['sk-trip', 'sk-gone'],
        mcpConfigIds: ['mcp-quote', 'mcp-gone'],
      }),
    ]);

    await renderWorkbench();

    // Persisted user message: image grid + capability chips.
    const user = await screen.findByTestId('message-user');
    expect(user).toHaveTextContent('按参考图改造首页');
    const attachments = within(user).getByTestId('message-attachments');
    expect(within(attachments).getAllByTestId('message-attachment')).toHaveLength(1);
    const img = within(attachments).getByTestId('message-attachment');
    expect(img).toHaveAttribute('alt', '历史图.png');
    expect(img).toHaveAttribute('src', appAttachmentUrl('app-1', 'att-history'));
    const chips = within(user).getAllByTestId('message-capability-chip');
    expect(chips.map((chip) => chip.textContent)).toEqual(['Skill · trip-map-builder', 'MCP · 行情']);
    expect(chips[0]).toHaveAttribute('data-kind', 'skill');
    expect(chips[1]).toHaveAttribute('data-kind', 'mcp');

    // Saved mounts restore from the conversation; IDs missing from the enabled
    // lists (sk-gone / mcp-gone) are ignored.
    await waitFor(() =>
      expect(screen.getByTestId('composer-skill-chip')).toHaveAttribute('data-skill-id', 'sk-trip'),
    );
    expect(screen.getAllByTestId('composer-skill-chip')).toHaveLength(1);
    expect(screen.getByTestId('composer-mcp-chip')).toHaveAttribute('data-mcp-id', 'mcp-quote');
    expect(screen.getAllByTestId('composer-mcp-chip')).toHaveLength(1);

    // The next capability save only carries the available IDs.
    fireEvent.click(screen.getByTestId('composer-skill-button'));
    const menu = await screen.findByTestId('composer-skill-menu');
    fireEvent.click(await within(menu).findByTestId('composer-skill-option')); // toggles sk-trip off
    await waitFor(() =>
      expect(mockedUpdateAppConversationCapabilities).toHaveBeenCalledWith('app-1', 'app-1', {
        skillIds: [],
        mcpConfigIds: ['mcp-quote'],
      }),
    );
  });

  it('sends only available mounted IDs in the run payload', async () => {
    mockedListAppConversations.mockResolvedValue([
      conversation({
        id: 'app-1',
        title: '做一个可玩的 2048 网页游戏',
        current: true,
        messageCount: 2,
        skillIds: ['sk-trip', 'sk-gone'],
        mcpConfigIds: ['mcp-quote', 'mcp-gone'],
      }),
    ]);
    await renderWorkbench();
    await waitFor(() =>
      expect(screen.getByTestId('composer-skill-chip')).toHaveAttribute('data-skill-id', 'sk-trip'),
    );

    fireEvent.change(screen.getByTestId('build-prompt-input'), { target: { value: '沿用已挂载能力提交' } });
    fireEvent.click(screen.getByTestId('build-submit-button'));
    await waitFor(() =>
      expect(mockedSubmitAppRun).toHaveBeenCalledWith(
        'app-1',
        expect.objectContaining({
          prompt: '沿用已挂载能力提交',
          skillIds: ['sk-trip'],
          mcpConfigIds: ['mcp-quote'],
          attachmentIds: [],
        }),
      ),
    );
  });

  it('clears the draft and pending images when switching conversations, restores the target mounts and starts a new conversation with empty mounts', async () => {
    const baseConversations = [
      conversation({
        id: 'app-1',
        seqNo: 0,
        title: '当前会话',
        current: true,
        messageCount: 2,
        skillIds: ['sk-trip'],
      }),
      conversation({
        id: 'app-1-c1',
        seqNo: 1,
        title: '另一个会话',
        current: false,
        messageCount: 1,
        mcpConfigIds: ['mcp-quote'],
      }),
    ];
    mockedListAppConversations.mockResolvedValue(baseConversations);
    mockedListAppMessages.mockResolvedValue(defaultMessages());
    await renderWorkbench();
    await screen.findByTestId('composer-skill-chip');

    const input = screen.getByTestId('build-prompt-input');
    fireEvent.change(input, { target: { value: '切换前的草稿' } });
    mockedUploadAppAttachment.mockResolvedValueOnce({
      id: 'att-switch',
      fileName: 'switch.png',
      mimeType: 'image/png',
      sizeBytes: 8,
    });
    chooseImages([fileOf('switch.png', 'image/png')]);
    const preview = await screen.findByTestId('composer-image-preview');
    await waitFor(() => expect(preview).toHaveAttribute('data-uploading', 'false'));

    const activated = [
      conversation({
        id: 'app-1',
        seqNo: 0,
        title: '当前会话',
        current: false,
        messageCount: 2,
        skillIds: ['sk-trip'],
      }),
      conversation({
        id: 'app-1-c1',
        seqNo: 1,
        title: '另一个会话',
        current: true,
        messageCount: 1,
        mcpConfigIds: ['mcp-quote'],
      }),
    ];
    mockedActivateAppConversation.mockResolvedValueOnce(activated);
    mockedListAppMessages.mockResolvedValueOnce([
      { id: 'old-user', senderType: 'USER', content: '另一个会话的需求', runId: 'run-0', createTime: T0 },
    ]);

    fireEvent.change(screen.getByTestId('conversation-select'), { target: { value: 'app-1-c1' } });
    await waitFor(() => expect(screen.getByTestId('message-user')).toHaveTextContent('另一个会话的需求'));
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(input).toHaveValue('');
    expect(screen.queryByTestId('composer-images')).not.toBeInTheDocument();
    await waitFor(() => expect(screen.queryByTestId('composer-skill-chip')).not.toBeInTheDocument());
    expect(screen.getByTestId('composer-mcp-chip')).toHaveAttribute('data-mcp-id', 'mcp-quote');
    // The uploaded-but-unsent image is cleaned up when the draft is discarded.
    expect(mockedDeleteAppAttachment).toHaveBeenCalledWith('app-1', 'att-switch');

    // A new conversation never inherits the previous conversation's mounts.
    mockedCreateAppConversation.mockResolvedValueOnce([
      conversation({
        id: 'app-1',
        seqNo: 0,
        title: '当前会话',
        current: false,
        messageCount: 2,
        skillIds: ['sk-trip'],
      }),
      conversation({
        id: 'app-1-c1',
        seqNo: 1,
        title: '另一个会话',
        current: false,
        messageCount: 1,
        mcpConfigIds: ['mcp-quote'],
      }),
      conversation({ id: 'app-1-c2', seqNo: 2, title: '新会话 2', current: true, messageCount: 0 }),
    ]);
    fireEvent.click(screen.getByTestId('new-conversation-button'));
    await waitFor(() => expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c2'));
    await waitFor(() => expect(screen.queryByTestId('composer-mcp-chip')).not.toBeInTheDocument());
    expect(screen.queryByTestId('composer-mounts')).not.toBeInTheDocument();
    expect(screen.getByTestId('messages-empty')).toHaveTextContent('这是一个新会话');
    expect(input).toHaveValue('');
  });

  it('ignores a late capability save response from the previous conversation after switching', async () => {
    mockedListAppConversations.mockResolvedValue([
      conversation({ id: 'app-1', seqNo: 0, title: '当前会话', current: true, messageCount: 2 }),
      conversation({
        id: 'app-1-c1',
        seqNo: 1,
        title: '另一个会话',
        current: false,
        messageCount: 1,
        mcpConfigIds: ['mcp-quote'],
      }),
    ]);
    mockedListAppMessages.mockResolvedValue(defaultMessages());
    await renderWorkbench();

    const pendingSave = deferred<AppConversationVO[]>();
    mockedUpdateAppConversationCapabilities.mockReturnValueOnce(pendingSave.promise);
    fireEvent.click(screen.getByTestId('composer-skill-button'));
    const menu = await screen.findByTestId('composer-skill-menu');
    fireEvent.click(await within(menu).findByTestId('composer-skill-option'));
    await screen.findByTestId('composer-skill-chip');

    const activated = [
      conversation({ id: 'app-1', seqNo: 0, title: '当前会话', current: false, messageCount: 2, skillIds: ['sk-trip'] }),
      conversation({
        id: 'app-1-c1',
        seqNo: 1,
        title: '另一个会话',
        current: true,
        messageCount: 1,
        mcpConfigIds: ['mcp-quote'],
      }),
    ];
    mockedActivateAppConversation.mockResolvedValueOnce(activated);
    mockedListAppMessages.mockResolvedValueOnce([
      { id: 'old-user', senderType: 'USER', content: '另一个会话的需求', runId: 'run-0', createTime: T0 },
    ]);
    fireEvent.change(screen.getByTestId('conversation-select'), { target: { value: 'app-1-c1' } });
    await waitFor(() => expect(screen.getByTestId('message-user')).toHaveTextContent('另一个会话的需求'));

    // The previous conversation's save resolves late with a list that marks the
    // old conversation as current; it must not flip the selection back.
    await act(async () => {
      pendingSave.resolve([
        conversation({ id: 'app-1', seqNo: 0, title: '当前会话', current: true, messageCount: 2, skillIds: ['sk-trip'] }),
        conversation({
          id: 'app-1-c1',
          seqNo: 1,
          title: '另一个会话',
          current: false,
          messageCount: 1,
          mcpConfigIds: ['mcp-quote'],
        }),
      ]);
    });
    await waitFor(() =>
      expect(mockedUpdateAppConversationCapabilities).toHaveBeenCalledTimes(1),
    );
    expect(screen.getByTestId('conversation-select')).toHaveValue('app-1-c1');
    expect(screen.queryByTestId('composer-skill-chip')).not.toBeInTheDocument();
    expect(screen.getByTestId('composer-mcp-chip')).toHaveAttribute('data-mcp-id', 'mcp-quote');
  });
});

describe('RunsPanel detail affordances', () => {
  it('exposes full timeline details on focusable steps and the full prompt title on history runs', () => {
    const longPrompt =
      '把界面改成深色主题，并增加撤销上一步功能，同时保留历史记录与导出能力，再补充一个可切换的图表视图与数据导出入口，方便复盘。';
    const selected = run({ id: 'run-1', prompt: longPrompt, status: 'SUCCEEDED', resultVersionNo: 2 });
    render(
      <RunsPanel
        runs={[selected]}
        selectedRunId="run-1"
        activeRunId={null}
        timeline={timelineWithLongDetail()}
        selectedRun={selected}
        onSelectRun={() => undefined}
      />,
    );

    const steps = screen.getAllByTestId('timeline-item');
    expect(steps).toHaveLength(3);
    // Only steps with detail expose the detail paragraph / keyboard focus.
    expect(screen.getAllByTestId('timeline-detail')).toHaveLength(2);

    const toolStep = steps.find((step) => step.getAttribute('data-event-type') === 'tool_result');
    expect(toolStep).toBeDefined();
    expect(toolStep).toHaveAttribute('tabindex', '0');
    const toolTitle = toolStep?.getAttribute('title') ?? '';
    expect(toolTitle).toContain('工具完成：写入文件');
    expect(toolTitle).toContain(LONG_TOOL_DETAIL);

    const runStatusStep = steps.find((step) => step.getAttribute('data-event-type') === 'run_status');
    expect(runStatusStep).toHaveAttribute('tabindex', '0');
    expect(runStatusStep?.getAttribute('title')).toContain('开始生成代码并读取已有文件结构');

    const finishedStep = steps.find((step) => step.getAttribute('data-event-type') === 'run_finished');
    expect(finishedStep).not.toHaveAttribute('tabindex');

    // History prompt: truncated preview text but the complete prompt in title.
    const historyItem = screen.getByTestId('run-history-item');
    const promptSpan = historyItem.querySelector('.run-history-prompt');
    expect(promptSpan).toHaveAttribute('title', longPrompt);
    expect(promptSpan?.textContent).not.toBe(longPrompt);
    expect(promptSpan?.textContent).toContain('…');
  });
});
