import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { AppSummaryVO } from '@/api/app';
import type { ModelConfigVO } from '@/api/model-config';
import { ApiError } from '@/api/client';
import { createApp, listApps } from '@/api/app';
import { listModelConfigs } from '@/api/model-config';
import { AppsHome } from '@/components/app/AppsHome';
import { routerMock } from '@/test/mocks/next-navigation';

vi.mock('@/api/app', () => ({
  listApps: vi.fn(),
  createApp: vi.fn(),
}));

vi.mock('@/api/model-config', () => ({
  listModelConfigs: vi.fn(),
}));

const mockedListApps = vi.mocked(listApps);
const mockedCreateApp = vi.mocked(createApp);
const mockedListModels = vi.mocked(listModelConfigs);

function summary(id: string, name: string, partial: Partial<AppSummaryVO> = {}): AppSummaryVO {
  return {
    id,
    name,
    template: 'vite-react-ts',
    activeVersionId: 'ver-1',
    activeVersionNo: 1,
    previewStatus: 'RUNNING',
    previewUrl: 'http://127.0.0.1:20001',
    latestRunStatus: 'SUCCEEDED',
    createTime: new Date(Date.now() - 2 * 3600_000).toISOString(),
    updateTime: new Date(Date.now() - 3600_000).toISOString(),
    ...partial,
  };
}

function model(partial: Partial<ModelConfigVO> = {}): ModelConfigVO {
  return {
    id: 'model-1',
    name: 'GPT-4o',
    provider: 'openai',
    endpointUrl: 'https://api.openai.com',
    modelName: 'gpt-4o',
    enabled: true,
    createTime: '2026-12-24T00:00:00Z',
    updateTime: '2026-12-24T00:00:00Z',
    ...partial,
  };
}

async function renderHome() {
  const utils = render(<AppsHome />);
  await screen.findByTestId('app-home');
  return utils;
}

describe('AppsHome', () => {
  beforeEach(() => {
    window.localStorage.clear();
    mockedListApps.mockReset();
    mockedCreateApp.mockReset();
    mockedListModels.mockReset();
    mockedListApps.mockResolvedValue([
      summary('app-1', '我的 2048', { activeVersionNo: 2 }),
      summary('app-2', '待办清单', { previewStatus: 'STOPPED', latestRunStatus: 'FAILED' }),
    ]);
    mockedListModels.mockResolvedValue([model()]);
    mockedCreateApp.mockResolvedValue({ appId: 'app-new', name: '新应用' });
  });

  it('renders the prompt-first hero, default model hint, recent app cards and only the generic starter template', async () => {
    await renderHome();

    expect(screen.getByTestId('hero-prompt-input')).toBeInTheDocument();
    expect(screen.getByTestId('hero-build-button')).toHaveTextContent('开始构建');

    await waitFor(() => expect(screen.getByTestId('default-model-hint')).toHaveTextContent('默认模型：GPT-4o'));
    expect(screen.queryByTestId('default-model-warning')).not.toBeInTheDocument();

    const grid = await screen.findByTestId('apps-grid');
    const cards = within(grid).getAllByTestId('app-card');
    expect(cards).toHaveLength(2);
    expect(cards[0]).toHaveAttribute('data-app-id', 'app-1');
    expect(cards[0]).toHaveAttribute('href', '/console/apps/app-1');
    expect(cards[0]).toHaveTextContent('我的 2048');
    expect(cards[0]).toHaveTextContent('v2');
    expect(cards[0]).toHaveTextContent('预览运行中');
    expect(cards[0]).toHaveTextContent('已完成');
    expect(cards[0]).toHaveTextContent('更新于');
    expect(cards[1]).toHaveAttribute('data-app-id', 'app-2');
    expect(cards[1]).toHaveTextContent('预览已停止');
    expect(cards[1]).toHaveTextContent('失败');
    expect(screen.queryByTestId('apps-empty-state')).not.toBeInTheDocument();

    // Template section: exactly one generic starter card, no scenario-specific templates.
    const template = screen.getByTestId('template-card-vite-react-ts');
    expect(template).toHaveTextContent('Vite + React + TypeScript');
    expect(template).toHaveTextContent('Vite');
    expect(template).toHaveTextContent('React 18');
    expect(template).toHaveTextContent('TypeScript');
    expect(within(template).getByTestId('template-use-button')).toHaveTextContent('使用模板');
    expect(screen.queryAllByTestId(/^template-card-/)).toHaveLength(1);
    expect(template.textContent).not.toContain('2048');
    expect(template.textContent).not.toContain('待办');
  });

  it('submits the hero prompt (with an optional name) and navigates to the new workbench', async () => {
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.change(screen.getByTestId('hero-prompt-input'), {
      target: { value: '做一个待办清单应用，支持添加、删除和完成勾选' },
    });
    fireEvent.change(screen.getByTestId('hero-name-input'), { target: { value: '我的待办' } });
    fireEvent.click(screen.getByTestId('hero-build-button'));

    await waitFor(() =>
      expect(mockedCreateApp).toHaveBeenCalledWith({
        prompt: '做一个待办清单应用，支持添加、删除和完成勾选',
        name: '我的待办',
      }),
    );
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('submits a prompt without a name when the optional name is empty', async () => {
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.change(screen.getByTestId('hero-prompt-input'), { target: { value: '做一个 2048 小游戏' } });
    fireEvent.click(screen.getByTestId('hero-build-button'));

    await waitFor(() => expect(mockedCreateApp).toHaveBeenCalledWith({ prompt: '做一个 2048 小游戏' }));
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('shows an empty state when the user has no apps yet', async () => {
    mockedListApps.mockResolvedValue([]);
    await renderHome();
    expect(await screen.findByTestId('apps-empty-state')).toHaveTextContent('还没有应用');
    expect(screen.queryByTestId('apps-grid')).not.toBeInTheDocument();
    expect(screen.queryAllByTestId('app-card')).toHaveLength(0);
  });

  it('shows the default-model warning and blocks creation when no model is enabled', async () => {
    mockedListModels.mockResolvedValue([model({ enabled: false })]);
    await renderHome();

    const warning = await screen.findByTestId('default-model-warning');
    expect(warning).toHaveTextContent('尚未启用默认模型');
    expect(within(warning).getByRole('link', { name: '模型配置' })).toHaveAttribute('href', '/console/models');
    expect(screen.getByTestId('default-model-hint')).toHaveTextContent('尚未启用默认模型');

    fireEvent.change(screen.getByTestId('hero-prompt-input'), { target: { value: '做一个待办清单' } });
    fireEvent.click(screen.getByTestId('hero-build-button'));

    expect(await screen.findByTestId('home-error')).toHaveTextContent('尚未启用默认模型');
    expect(mockedCreateApp).not.toHaveBeenCalled();
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('surfaces the model warning when POST /apps returns A020003', async () => {
    mockedCreateApp.mockRejectedValue(new ApiError('请先在模型配置中启用默认模型', 'A020003'));
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.change(screen.getByTestId('hero-prompt-input'), { target: { value: '做一个产品介绍页' } });
    fireEvent.click(screen.getByTestId('hero-build-button'));

    expect(await screen.findByTestId('default-model-warning')).toHaveTextContent('尚未启用默认模型');
    expect(await screen.findByTestId('home-error')).toHaveTextContent('尚未启用默认模型');
    expect(mockedCreateApp).toHaveBeenCalledTimes(1);
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('shows an inline error (no alert) when creation fails for another reason', async () => {
    mockedCreateApp.mockRejectedValue(new ApiError('模型服务暂时不可用', 'B020005'));
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.change(screen.getByTestId('hero-prompt-input'), { target: { value: '做一个数据看板' } });
    fireEvent.click(screen.getByTestId('hero-build-button'));

    expect(await screen.findByTestId('home-error')).toHaveTextContent('模型服务暂时不可用');
    expect(screen.queryByTestId('default-model-warning')).not.toBeInTheDocument();
    await waitFor(() => expect(screen.getByTestId('hero-build-button')).toBeEnabled());
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('validates an empty prompt without calling the API', async () => {
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.click(screen.getByTestId('hero-build-button'));
    expect(await screen.findByTestId('home-error')).toHaveTextContent('请先描述你想构建的应用');
    expect(mockedCreateApp).not.toHaveBeenCalled();
  });

  it('creates a blank app from the generic starter template', async () => {
    await renderHome();
    await screen.findByTestId('template-card-vite-react-ts');

    fireEvent.click(screen.getByTestId('template-use-button'));

    await waitFor(() => expect(mockedCreateApp).toHaveBeenCalledWith({ template: 'vite-react-ts' }));
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('blocks template creation with guidance when no default model is enabled', async () => {
    mockedListModels.mockResolvedValue([]);
    await renderHome();
    await screen.findByTestId('default-model-warning');

    fireEvent.click(screen.getByTestId('template-use-button'));

    expect(await screen.findByTestId('home-error')).toHaveTextContent('尚未启用默认模型');
    expect(mockedCreateApp).not.toHaveBeenCalled();
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('shows a list load error with a working retry', async () => {
    mockedListApps.mockRejectedValueOnce(new ApiError('网络连接失败', 'NETWORK_ERROR'));
    await renderHome();

    expect(await screen.findByTestId('apps-error')).toHaveTextContent('网络连接失败');
    mockedListApps.mockResolvedValue([summary('app-9', '恢复的应用')]);
    fireEvent.click(screen.getByRole('button', { name: '重新加载' }));

    const card = await screen.findByTestId('app-card');
    expect(card).toHaveAttribute('data-app-id', 'app-9');
    expect(screen.queryByTestId('apps-error')).not.toBeInTheDocument();
  });
});
