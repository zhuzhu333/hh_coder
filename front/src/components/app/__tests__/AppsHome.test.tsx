import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import type { AppSummaryVO, AppTemplateVO, CreateAppResult } from '@/api/app';
import type { ModelConfigVO } from '@/api/model-config';
import { ApiError } from '@/api/client';
import { appTemplateThumbnailUrl, createApp, deleteApp, listAppTemplates, listApps } from '@/api/app';
import { listModelConfigs } from '@/api/model-config';
import { AppsHome } from '@/components/app/AppsHome';
import { routerMock } from '@/test/mocks/next-navigation';

vi.mock('@/api/app', () => ({
  listApps: vi.fn(),
  listAppTemplates: vi.fn(),
  createApp: vi.fn(),
  deleteApp: vi.fn(),
  appTemplateThumbnailUrl: vi.fn(
    (templateId: string, cacheKey?: string | null) =>
      `/api/hh/app-templates/${templateId}/thumbnail${cacheKey ? `?v=${cacheKey}` : ''}`,
  ),
}));

vi.mock('@/api/model-config', () => ({
  listModelConfigs: vi.fn(),
}));

const mockedListApps = vi.mocked(listApps);
const mockedListAppTemplates = vi.mocked(listAppTemplates);
const mockedCreateApp = vi.mocked(createApp);
const mockedDeleteApp = vi.mocked(deleteApp);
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

function appTemplate(id: string, name: string, partial: Partial<AppTemplateVO> = {}): AppTemplateVO {
  return {
    id,
    name,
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

async function renderHome() {
  const utils = render(<AppsHome />);
  await screen.findByTestId('app-home');
  return utils;
}

function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

describe('AppsHome', () => {
  beforeEach(() => {
    window.localStorage.clear();
    mockedListApps.mockReset();
    mockedListAppTemplates.mockReset();
    mockedCreateApp.mockReset();
    mockedDeleteApp.mockReset();
    mockedListModels.mockReset();
    mockedListApps.mockResolvedValue([
      summary('app-1', '我的 2048', { activeVersionNo: 2 }),
      summary('app-2', '待办清单', { previewStatus: 'STOPPED', latestRunStatus: 'FAILED' }),
    ]);
    mockedListAppTemplates.mockResolvedValue([]);
    mockedListModels.mockResolvedValue([model()]);
    mockedCreateApp.mockResolvedValue({ appId: 'app-new', name: '新应用' });
    mockedDeleteApp.mockResolvedValue(undefined);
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

    // Section order: recent apps -> app templates -> generic starter templates.
    expect(screen.getAllByRole('heading', { level: 2 }).map((heading) => heading.textContent)).toEqual([
      '最近应用',
      '应用模板',
      '从灵感开始',
    ]);
    expect(
      screen.getByText('不需要懂代码，也不用挑选技术；直接把脑海里的灵感写出来，就能创建一个可运行的应用。'),
    ).toBeInTheDocument();
    expect(await screen.findByTestId('app-templates-empty')).toHaveTextContent('还没有应用模板');

    // Template section: exactly one inspiration-first starter card, no scenario-specific
    // templates and no technology-stack copy (the starter is positioned as "write an
    // inspiration and create" rather than a Vite/React/TypeScript scaffold).
    const template = screen.getByTestId('template-card-vite-react-ts');
    expect(template).toHaveTextContent('灵感即应用');
    expect(template).toHaveTextContent('一句话，把灵感变成应用');
    expect(template).toHaveTextContent('直接写出你的灵感');
    expect(template).toHaveTextContent('写下灵感');
    expect(template).toHaveTextContent('即刻创建');
    expect(within(template).getByTestId('template-use-button')).toHaveTextContent('写下灵感，开始创建');
    expect(template.textContent).not.toMatch(/Vite|React|TypeScript/i);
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

  it('enters the workbench without a prompt when the textarea is empty', async () => {
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.click(screen.getByTestId('hero-build-button'));
    await waitFor(() => expect(mockedCreateApp).toHaveBeenCalledWith({}));
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
    expect(screen.queryByTestId('home-error')).not.toBeInTheDocument();
  });

  it('creates a blank app from the generic starter template', async () => {
    await renderHome();
    await screen.findByTestId('template-card-vite-react-ts');

    fireEvent.click(screen.getByTestId('template-use-button'));

    await waitFor(() => expect(mockedCreateApp).toHaveBeenCalledWith({ template: 'vite-react-ts' }));
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('uses the inspiration typed in the hero prompt when creating from the starter template CTA', async () => {
    await renderHome();
    await screen.findByTestId('template-card-vite-react-ts');

    fireEvent.change(screen.getByTestId('hero-prompt-input'), {
      target: { value: '做一个记录每日灵感的卡片墙，支持标签筛选' },
    });
    fireEvent.change(screen.getByTestId('hero-name-input'), { target: { value: '灵感卡片墙' } });
    fireEvent.click(screen.getByTestId('template-use-button'));

    await waitFor(() =>
      expect(mockedCreateApp).toHaveBeenCalledWith({
        template: 'vite-react-ts',
        prompt: '做一个记录每日灵感的卡片墙，支持标签筛选',
        name: '灵感卡片墙',
      }),
    );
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

  it('renders saved app templates as a horizontally scrollable strip with homepage thumbnail backgrounds', async () => {
    mockedListAppTemplates.mockResolvedValue([
      appTemplate('tpl-1', '我的 2048 模板'),
      appTemplate('tpl-2', '待办模板', {
        hasThumbnail: false,
        sourceVersionNo: null,
        sourceAppName: '待办清单',
        fileCount: 7,
      }),
    ]);
    await renderHome();

    const strip = await screen.findByTestId('app-templates-strip');
    expect(strip).toHaveClass('template-strip');
    // The template section is the anchor target for `/console/apps#app-templates`.
    expect(strip.closest('section')).toHaveAttribute('id', 'app-templates');
    expect(screen.getByTestId('app-templates-strip').closest('section')).toHaveAttribute(
      'aria-labelledby',
      'app-templates-title',
    );
    const cards = within(strip).getAllByTestId('app-template-card');
    expect(cards).toHaveLength(2);
    expect(cards[0]).toHaveAttribute('data-template-id', 'tpl-1');
    expect(cards[0]).toHaveTextContent('我的 2048 模板');
    expect(cards[0]).toHaveTextContent('来自 我的 2048');
    expect(cards[0]).toHaveTextContent('v2');
    expect(cards[0]).toHaveTextContent('12 个文件');
    const cover = cards[0].querySelector('.app-template-card-cover') as HTMLElement;
    expect(cover.style.backgroundImage).toContain('/api/hh/app-templates/tpl-1/thumbnail');
    expect(appTemplateThumbnailUrl).toHaveBeenCalledWith('tpl-1', '2026-12-25T00:00:00Z');

    expect(cards[1]).toHaveTextContent('待办模板');
    expect(cards[1]).toHaveTextContent('来自 待办清单');
    expect(cards[1]).toHaveTextContent('7 个文件');
    const fallbackCover = cards[1].querySelector('.app-template-card-cover') as HTMLElement;
    expect(fallbackCover.style.backgroundImage).not.toContain('/thumbnail');
    expect(fallbackCover).toHaveTextContent('待');

    expect(screen.getByTestId('app-templates-prev')).toHaveAttribute('aria-label', '向左滚动应用模板');
    expect(screen.getByTestId('app-templates-next')).toHaveAttribute('aria-label', '向右滚动应用模板');
    // No generic / scenario-specific cards leak into the saved-template strip.
    expect(within(strip).queryByTestId('template-card-vite-react-ts')).not.toBeInTheDocument();
  });

  it('selects a saved app template from the composer and creates the new app from that template project', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    await renderHome();
    await screen.findByTestId('app-templates-strip');

    fireEvent.click(screen.getByTestId('template-select-button'));
    expect(screen.getByTestId('template-select-menu')).toBeInTheDocument();
    fireEvent.click(screen.getByTestId('template-option-tpl-1'));

    expect(screen.getByTestId('template-select-button')).toHaveTextContent('模板：我的 2048 模板');
    expect(screen.queryByTestId('template-select-menu')).not.toBeInTheDocument();

    fireEvent.change(screen.getByTestId('hero-prompt-input'), {
      target: { value: '把主题改成深色主题，并增加撤销上一步功能' },
    });
    fireEvent.click(screen.getByTestId('hero-build-button'));

    await waitFor(() =>
      expect(mockedCreateApp).toHaveBeenCalledWith({
        prompt: '把主题改成深色主题，并增加撤销上一步功能',
        templateId: 'tpl-1',
      }),
    );
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('opens the template experience page from the card main link without creating an app', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    await renderHome();
    const strip = await screen.findByTestId('app-templates-strip');
    const card = within(strip).getByTestId('app-template-card');
    const link = within(card).getByTestId('app-template-card-link');

    expect(link).toHaveAttribute('href', '/console/templates/tpl-1');
    expect(link).toHaveAccessibleName('体验模板 我的 2048 模板');
    expect(link).toHaveTextContent('体验模板');
    expect(link).toHaveTextContent('我的 2048 模板');
    expect(link).toHaveTextContent('来自 我的 2048');
    expect(link).toHaveTextContent('v2');
    expect(link).toHaveTextContent('12 个文件');

    // The visible "体验模板" entry is readable (not inside the decorative aria-hidden cover).
    const enter = within(card).getByTestId('app-template-card-enter');
    expect(enter).toHaveTextContent('体验模板');
    expect(enter).not.toHaveAttribute('aria-hidden');
    const cover = card.querySelector('.app-template-card-cover') as HTMLElement;
    expect(cover).toHaveAttribute('aria-hidden', 'true');

    // No nested buttons/links: the main region is a Link, the actions are sibling buttons.
    expect(card).toHaveAttribute('role', 'listitem');
    expect(card.querySelector('a button, button a, button button')).toBeNull();

    // Clicking the link only navigates; jsdom has no router, so stop the real navigation.
    link.addEventListener('click', (event) => event.preventDefault());
    fireEvent.click(link);
    expect(mockedCreateApp).not.toHaveBeenCalled();
    expect(routerMock.push).not.toHaveBeenCalled();
    expect(mockedListAppTemplates).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('app-template-use-error')).not.toBeInTheDocument();
  });

  it('selects and clears a saved app template from the card toggle and keeps the composer picker in sync', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    await renderHome();
    const strip = await screen.findByTestId('app-templates-strip');
    const card = within(strip).getByTestId('app-template-card');
    expect(card).toHaveAttribute('data-selected', 'false');

    const toggle = within(card).getByTestId('app-template-select-toggle');
    expect(toggle).toHaveTextContent('选用');
    expect(toggle).toHaveAttribute('aria-pressed', 'false');
    expect(toggle).toHaveAccessibleName('选用模板 我的 2048 模板');

    fireEvent.click(toggle);
    expect(card).toHaveClass('is-selected');
    expect(card).toHaveAttribute('data-selected', 'true');
    expect(card).toHaveTextContent('已选择');
    expect(toggle).toHaveAttribute('aria-pressed', 'true');
    expect(toggle).toHaveTextContent('已选择');
    expect(toggle).toHaveAccessibleName('取消选用模板 我的 2048 模板');
    expect(screen.getByTestId('template-select-button')).toHaveTextContent('模板：我的 2048 模板');
    expect(screen.getByTestId('hero-prompt-input')).toHaveFocus();
    // Selecting only changes component state: nothing is created or written.
    expect(mockedCreateApp).not.toHaveBeenCalled();
    expect(mockedListAppTemplates).toHaveBeenCalledTimes(1);

    // Clicking the selected toggle again clears the selection.
    fireEvent.click(toggle);
    expect(card).not.toHaveClass('is-selected');
    expect(card).toHaveAttribute('data-selected', 'false');
    expect(toggle).toHaveAttribute('aria-pressed', 'false');
    expect(toggle).toHaveTextContent('选用');
    expect(card).not.toHaveTextContent('已选择');
    expect(screen.getByTestId('template-select-button')).toHaveTextContent('选择应用模板');
    expect(mockedCreateApp).not.toHaveBeenCalled();

    // Selecting from the composer picker reflects on the card, clearing it too.
    fireEvent.click(screen.getByTestId('template-select-button'));
    fireEvent.click(screen.getByTestId('template-option-tpl-1'));
    expect(card).toHaveClass('is-selected');
    expect(card).toHaveTextContent('已选择');
    fireEvent.click(screen.getByTestId('template-select-button'));
    fireEvent.click(screen.getByTestId('template-select-clear'));
    expect(card).not.toHaveClass('is-selected');
    expect(card).toHaveAttribute('data-selected', 'false');
    expect(screen.getByTestId('template-select-button')).toHaveTextContent('选择应用模板');
  });

  it('creates an app directly from a template card with { templateId } and navigates to the workbench', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    const pending = deferred<CreateAppResult>();
    mockedCreateApp.mockReturnValueOnce(pending.promise);
    await renderHome();
    const card = await screen.findByTestId('app-template-card');
    const useButton = within(card).getByTestId('app-template-use-button');
    expect(useButton).toHaveTextContent('使用模板');
    expect(useButton).toHaveAttribute('data-template-id', 'tpl-1');
    expect(useButton).toHaveAccessibleName('使用模板 我的 2048 模板 创建应用');

    fireEvent.click(useButton);
    expect(useButton).toBeDisabled();
    expect(useButton).toHaveTextContent('正在创建…');
    expect(mockedCreateApp).toHaveBeenCalledTimes(1);
    expect(mockedCreateApp).toHaveBeenCalledWith({ templateId: 'tpl-1' });
    expect(Object.keys(mockedCreateApp.mock.calls[0][0])).toEqual(['templateId']);
    // An in-flight create disables the starter card and the select toggle as well.
    expect(screen.getByTestId('template-use-button')).toBeDisabled();
    expect(within(card).getByTestId('app-template-select-toggle')).toBeDisabled();
    expect(routerMock.push).not.toHaveBeenCalled();

    await act(async () => {
      pending.resolve({ appId: 'app-new' });
      await pending.promise;
    });
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('shows the template-area error banner when direct creation hits A020003 (no default model)', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    mockedCreateApp.mockRejectedValue(new ApiError('请先在模型配置中启用默认模型', 'A020003'));
    await renderHome();
    const card = await screen.findByTestId('app-template-card');
    const useButton = within(card).getByTestId('app-template-use-button');

    fireEvent.click(useButton);

    const banner = await screen.findByTestId('app-template-use-error');
    expect(banner).toHaveTextContent('尚未启用默认模型，无法创建应用；请先启用默认模型后再试。');
    expect(banner).toHaveAttribute('data-code', 'A020003');
    expect(within(banner).getByRole('link', { name: '去配置模型' })).toHaveAttribute('href', '/console/models');
    expect(routerMock.push).not.toHaveBeenCalled();
    await waitFor(() => expect(useButton).toBeEnabled());
    expect(await screen.findByTestId('default-model-warning')).toBeInTheDocument();
    expect(mockedCreateApp).toHaveBeenCalledTimes(1);
  });

  it('refreshes the template list and clears the selection when direct creation hits A020011', async () => {
    mockedListAppTemplates.mockResolvedValueOnce([appTemplate('tpl-1', '我的 2048 模板')]);
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-2', '另一个模板', { sourceAppName: '待办清单' })]);
    mockedCreateApp.mockRejectedValue(new ApiError('所选应用模板不存在或已失效', 'A020011'));
    await renderHome();
    const strip = await screen.findByTestId('app-templates-strip');
    let card = within(strip).getByTestId('app-template-card');
    fireEvent.click(within(card).getByTestId('app-template-select-toggle'));
    expect(card).toHaveClass('is-selected');
    expect(screen.getByTestId('template-select-button')).toHaveTextContent('模板：我的 2048 模板');

    fireEvent.click(within(card).getByTestId('app-template-use-button'));

    const banner = await screen.findByTestId('app-template-use-error');
    expect(banner).toHaveTextContent('所选应用模板不存在或已失效，请返回模板列表重新选择。');
    expect(banner).toHaveAttribute('data-code', 'A020011');
    await waitFor(() => expect(mockedListAppTemplates).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(screen.queryByTestId('app-template-card')).toHaveAttribute('data-template-id', 'tpl-2'));
    card = screen.getByTestId('app-template-card');
    expect(card).not.toHaveClass('is-selected');
    expect(screen.getByTestId('template-select-button')).toHaveTextContent('选择应用模板');
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('shows A020001 and generic errors from direct template creation in the template-area banner', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    await renderHome();
    const card = await screen.findByTestId('app-template-card');
    const useButton = within(card).getByTestId('app-template-use-button');

    mockedCreateApp.mockRejectedValueOnce(new ApiError('应用正在构建中，请稍后重试', 'A020001'));
    fireEvent.click(useButton);
    let banner = await screen.findByTestId('app-template-use-error');
    expect(banner).toHaveTextContent('应用正在构建中，请稍后重试');
    expect(banner).toHaveAttribute('data-code', 'A020001');
    expect(routerMock.push).not.toHaveBeenCalled();
    await waitFor(() => expect(useButton).toBeEnabled());

    mockedCreateApp.mockRejectedValueOnce(new ApiError('服务暂时不可用', 'B020005'));
    fireEvent.click(useButton);
    await waitFor(() => expect(screen.getByTestId('app-template-use-error')).toHaveTextContent('服务暂时不可用'));
    banner = screen.getByTestId('app-template-use-error');
    expect(banner).toHaveAttribute('data-code', 'B020005');
    expect(routerMock.push).not.toHaveBeenCalled();
    // The banner can be dismissed without creating anything.
    fireEvent.click(within(banner).getByRole('button', { name: '关闭提示' }));
    expect(screen.queryByTestId('app-template-use-error')).not.toBeInTheDocument();

    // Network failures surface the API message and keep the button usable for a retry.
    mockedCreateApp.mockRejectedValueOnce(new ApiError('网络连接失败，请确认后端服务已启动', 'NETWORK_ERROR'));
    await waitFor(() => expect(useButton).toBeEnabled());
    fireEvent.click(useButton);
    await waitFor(() =>
      expect(screen.getByTestId('app-template-use-error')).toHaveTextContent('网络连接失败，请确认后端服务已启动'),
    );
    expect(routerMock.push).not.toHaveBeenCalled();
  });

  it('enters with a selected app template and no prompt so the user can preview it first', async () => {
    mockedListAppTemplates.mockResolvedValue([appTemplate('tpl-1', '我的 2048 模板')]);
    await renderHome();
    await screen.findByTestId('app-templates-strip');

    fireEvent.click(screen.getByTestId('template-select-button'));
    fireEvent.click(screen.getByTestId('template-option-tpl-1'));
    fireEvent.click(screen.getByTestId('hero-build-button'));

    await waitFor(() => expect(mockedCreateApp).toHaveBeenCalledWith({ templateId: 'tpl-1' }));
    await waitFor(() => expect(routerMock.push).toHaveBeenCalledWith('/console/apps/app-new'));
  });

  it('deletes a recent app after confirmation and keeps saved app templates', async () => {
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.click(screen.getByRole('button', { name: '删除应用 我的 2048' }));
    const modal = await screen.findByTestId('delete-modal');
    expect(modal).toHaveTextContent('我的 2048');
    expect(modal).toHaveTextContent('已经保存为应用模板的快照不会被删除');

    fireEvent.click(screen.getByTestId('delete-confirm-button'));

    await waitFor(() => expect(mockedDeleteApp).toHaveBeenCalledWith('app-1'));
    await waitFor(() => expect(screen.queryByTestId('delete-modal')).not.toBeInTheDocument());
    const grid = screen.getByTestId('apps-grid');
    const remaining = within(grid).getAllByTestId('app-card');
    expect(remaining).toHaveLength(1);
    expect(remaining[0]).toHaveAttribute('data-app-id', 'app-2');
    expect(screen.getByTestId('home-notice')).toHaveTextContent('已删除应用「我的 2048」');
    expect(screen.getByTestId('home-notice')).toHaveTextContent('已保存的应用模板不受影响');
    expect(mockedListAppTemplates).toHaveBeenCalled();
  });

  it('cancels deletion without calling the API', async () => {
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.click(screen.getByRole('button', { name: '删除应用 我的 2048' }));
    await screen.findByTestId('delete-modal');
    fireEvent.click(screen.getByTestId('delete-cancel-button'));

    expect(screen.queryByTestId('delete-modal')).not.toBeInTheDocument();
    expect(mockedDeleteApp).not.toHaveBeenCalled();
    expect(within(screen.getByTestId('apps-grid')).getAllByTestId('app-card')).toHaveLength(2);
  });

  it('keeps the delete dialog open with an inline error when the app is busy', async () => {
    mockedDeleteApp.mockRejectedValueOnce(new ApiError('应用正在构建中，请等待当前运行结束或先停止', 'A020001'));
    await renderHome();
    await screen.findByTestId('apps-grid');

    fireEvent.click(screen.getByRole('button', { name: '删除应用 我的 2048' }));
    await screen.findByTestId('delete-modal');
    fireEvent.click(screen.getByTestId('delete-confirm-button'));

    expect(await screen.findByTestId('delete-error')).toHaveTextContent('请先停止当前运行后再删除');
    expect(screen.getByTestId('delete-modal')).toBeInTheDocument();
    expect(screen.getByTestId('delete-confirm-button')).toBeEnabled();
    expect(within(screen.getByTestId('apps-grid')).getAllByTestId('app-card')).toHaveLength(2);
  });
});
