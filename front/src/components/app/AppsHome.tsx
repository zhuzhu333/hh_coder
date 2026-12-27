'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft,
  ArrowRight,
  AlertTriangle,
  ArrowUpRight,
  Check,
  CheckCircle2,
  Layers,
  Loader2,
  Plus,
  RefreshCw,
  Sparkles,
  Trash2,
} from 'lucide-react';
import { apiErrorCode, apiErrorMessage } from '@/api/client';
import {
  appTemplateThumbnailUrl,
  createApp,
  deleteApp,
  listApps,
  listAppTemplates,
  type AppSummaryVO,
  type AppTemplateVO,
  type CreateAppPayload,
} from '@/api/app';
import { listModelConfigs, type ModelConfigVO } from '@/api/model-config';
import { Modal } from '@/components/ui/Modal';
import {
  coverGradient,
  formatRelativeTime,
  initialOf,
} from '@/lib/format';
import {
  previewStatusLabel,
  previewStatusTone,
  runStatusLabel,
  runStatusTone,
} from '@/lib/app-events';

/** The home page shows the most recent applications (newest first). */
const RECENT_APP_LIMIT = 4;

const STARTER_TEMPLATE = {
  id: 'vite-react-ts',
  name: '灵感即应用',
  tagline: '一句话，把灵感变成应用',
  description:
    '直接写出你的灵感，应用构建师会把它变成可运行、可交互的应用；后续还能继续用自然语言陪你修改。',
  tags: ['写下灵感', '即刻创建'],
};

export function AppsHome() {
  const router = useRouter();
  const [apps, setApps] = useState<AppSummaryVO[]>([]);
  const [appsLoading, setAppsLoading] = useState(true);
  const [appsError, setAppsError] = useState<string | null>(null);
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [modelsLoaded, setModelsLoaded] = useState(false);
  const [modelMissingOverride, setModelMissingOverride] = useState(false);
  const [prompt, setPrompt] = useState('');
  const [name, setName] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [templateSubmitting, setTemplateSubmitting] = useState<string | null>(null);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [templates, setTemplates] = useState<AppTemplateVO[]>([]);
  const [templatesLoading, setTemplatesLoading] = useState(true);
  const [templatesError, setTemplatesError] = useState<string | null>(null);
  const [selectedTemplateId, setSelectedTemplateId] = useState<string | null>(null);
  const [templateActionError, setTemplateActionError] = useState<{ message: string; code: string | null } | null>(
    null,
  );
  const templateStripRef = useRef<HTMLDivElement>(null);
  /** Synchronous guard for the card "使用模板" shortcut: rapid clicks must not double-create. */
  const templateCreateRef = useRef(false);
  const [deleteTarget, setDeleteTarget] = useState<AppSummaryVO | null>(null);
  const [deleteSubmitting, setDeleteSubmitting] = useState(false);
  const [deleteError, setDeleteError] = useState<string | null>(null);
  const [homeNotice, setHomeNotice] = useState<string | null>(null);

  const loadApps = useCallback(async () => {
    setAppsLoading(true);
    setAppsError(null);
    try {
      const list = await listApps();
      setApps(Array.isArray(list) ? list : []);
    } catch (error) {
      setAppsError(apiErrorMessage(error, '应用列表加载失败，请稍后重试'));
    } finally {
      setAppsLoading(false);
    }
  }, []);

  const loadModels = useCallback(async () => {
    try {
      const list = await listModelConfigs();
      setModels(Array.isArray(list) ? list : []);
      setModelsLoaded(true);
    } catch {
      // The list is only used for the default-model hint; creation still gets a
      // definitive answer from POST /apps (code A020003).
      setModelsLoaded(false);
    }
  }, []);

  const loadTemplates = useCallback(async () => {
    setTemplatesLoading(true);
    setTemplatesError(null);
    try {
      const list = await listAppTemplates();
      setTemplates(Array.isArray(list) ? list : []);
    } catch (error) {
      setTemplatesError(apiErrorMessage(error, '应用模板加载失败，请稍后重试'));
    } finally {
      setTemplatesLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadApps();
    void loadModels();
    void loadTemplates();
  }, [loadApps, loadModels, loadTemplates]);

  useEffect(() => {
    if (selectedTemplateId && !templatesLoading && !templates.some((template) => template.id === selectedTemplateId)) {
      setSelectedTemplateId(null);
    }
  }, [selectedTemplateId, templates, templatesLoading]);

  const defaultModel = useMemo(() => models.find((model) => model.enabled) ?? null, [models]);
  const defaultModelMissing = modelMissingOverride || (modelsLoaded && !defaultModel);
  const recentApps = useMemo(() => apps.slice(0, RECENT_APP_LIMIT), [apps]);

  const handleBuild = async () => {
    if (submitting) {
      return;
    }
    const text = prompt.trim();
    if (defaultModelMissing) {
      setSubmitError('尚未启用默认模型，请先到「模型配置」启用默认模型后再构建。');
      return;
    }
    setSubmitting(true);
    setSubmitError(null);
    try {
      const payload: CreateAppPayload = {
        ...(text ? { prompt: text } : {}),
        ...(name.trim() ? { name: name.trim() } : {}),
        ...(selectedTemplateId ? { templateId: selectedTemplateId } : {}),
      };
      const result = await createApp(payload);
      router.push(`/console/apps/${encodeURIComponent(result.appId)}`);
    } catch (error) {
      if (apiErrorCode(error) === 'A020003') {
        setModelMissingOverride(true);
        setSubmitError('尚未启用默认模型，请先到「模型配置」启用默认模型后再构建。');
      } else if (apiErrorCode(error) === 'A020001') {
        setSubmitError(apiErrorMessage(error, '已有构建任务进行中，请稍后重试。'));
      } else if (apiErrorCode(error) === 'A020011') {
        setSelectedTemplateId(null);
        void loadTemplates();
        setSubmitError(apiErrorMessage(error, '所选应用模板不存在或已失效，请重新选择。'));
      } else {
        setSubmitError(apiErrorMessage(error, '创建应用失败，请稍后重试。'));
      }
    } finally {
      setSubmitting(false);
    }
  };

  const handleUseTemplate = async (templateId: string) => {
    if (templateSubmitting) {
      return;
    }
    if (defaultModelMissing) {
      setSubmitError('尚未启用默认模型，请先到「模型配置」启用默认模型后再创建应用。');
      return;
    }
    setTemplateSubmitting(templateId);
    setSubmitError(null);
    try {
      // The CTA says "写下灵感，开始创建": if the user already typed an
      // inspiration in the hero prompt, build from it immediately; an empty
      // prompt keeps the blank-app flow (write in the workbench dialog).
      const text = prompt.trim();
      const result = await createApp({
        template: templateId,
        ...(text ? { prompt: text } : {}),
        ...(name.trim() ? { name: name.trim() } : {}),
      });
      router.push(`/console/apps/${encodeURIComponent(result.appId)}`);
    } catch (error) {
      if (apiErrorCode(error) === 'A020003') {
        setModelMissingOverride(true);
        setSubmitError('尚未启用默认模型，请先到「模型配置」启用默认模型后再创建应用。');
      } else {
        setSubmitError(apiErrorMessage(error, '使用模板创建应用失败，请稍后重试。'));
      }
    } finally {
      setTemplateSubmitting(null);
    }
  };

  const handlePromptKeyDown = (event: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) {
      event.preventDefault();
      void handleBuild();
    }
  };

  /**
   * "使用模板" shortcut on a saved template card: creates the app directly from
   * the template snapshot (`createApp({ templateId })`). This is the only
   * creation path in the template strip; clicking the card itself only opens
   * the experience page.
   */
  const handleUseAppTemplateCreate = async (templateId: string) => {
    if (templateCreateRef.current || templateSubmitting !== null || submitting) {
      return;
    }
    templateCreateRef.current = true;
    setTemplateSubmitting(templateId);
    setTemplateActionError(null);
    try {
      const result = await createApp({ templateId });
      router.push(`/console/apps/${encodeURIComponent(result.appId)}`);
    } catch (error) {
      const code = apiErrorCode(error);
      if (code === 'A020003') {
        setModelMissingOverride(true);
        setTemplateActionError({
          code,
          message: '尚未启用默认模型，无法创建应用；请先启用默认模型后再试。',
        });
      } else if (code === 'A020011') {
        setSelectedTemplateId(null);
        void loadTemplates();
        setTemplateActionError({
          code,
          message: '所选应用模板不存在或已失效，请返回模板列表重新选择。',
        });
      } else if (code === 'A020001') {
        setTemplateActionError({ code, message: apiErrorMessage(error, '已有构建任务进行中，请稍后重试。') });
      } else {
        setTemplateActionError({ code, message: apiErrorMessage(error, '使用模板创建应用失败，请稍后重试。') });
      }
    } finally {
      templateCreateRef.current = false;
      setTemplateSubmitting(null);
    }
  };

  /** "选用 / 已选择" toggle: selects (and focuses the hero prompt) or clears. */
  const handleToggleAppTemplate = (templateId: string) => {
    setTemplateActionError(null);
    if (selectedTemplateId === templateId) {
      setSelectedTemplateId(null);
      return;
    }
    setSelectedTemplateId(templateId);
    setSubmitError(null);
    const input = document.getElementById('hero-prompt');
    if (input instanceof HTMLTextAreaElement) {
      input.scrollIntoView?.({ behavior: 'smooth', block: 'center' });
      input.focus();
    }
  };

  const scrollTemplates = (direction: -1 | 1) => {
    const strip = templateStripRef.current;
    if (!strip) {
      return;
    }
    const distance = Math.max(260, Math.round(strip.clientWidth * 0.8));
    if (typeof strip.scrollBy === 'function') {
      strip.scrollBy({ left: direction * distance, behavior: 'smooth' });
    } else {
      strip.scrollLeft += direction * distance;
    }
  };

  const handleOpenDelete = (app: AppSummaryVO) => {
    setDeleteTarget(app);
    setDeleteError(null);
    setHomeNotice(null);
  };

  const handleCloseDelete = () => {
    if (deleteSubmitting) {
      return;
    }
    setDeleteTarget(null);
    setDeleteError(null);
  };

  const handleConfirmDelete = async () => {
    if (!deleteTarget || deleteSubmitting) {
      return;
    }
    const target = deleteTarget;
    setDeleteSubmitting(true);
    setDeleteError(null);
    try {
      await deleteApp(target.id);
      setApps((prev) => prev.filter((app) => app.id !== target.id));
      setDeleteTarget(null);
      setHomeNotice(
        `已删除应用「${target.name || '未命名应用'}」，相关会话空间资源已清理；已保存的应用模板不受影响。`,
      );
    } catch (error) {
      if (apiErrorCode(error) === 'A020001') {
        setDeleteError('应用正在构建中，请先停止当前运行后再删除。');
      } else if (apiErrorCode(error) === 'A020002') {
        setDeleteError('应用正在执行其他操作，请稍后重试。');
      } else if (apiErrorCode(error) === 'A020004') {
        setDeleteError('应用不存在或已删除。');
      } else {
        setDeleteError(apiErrorMessage(error, '删除应用失败，请稍后重试。'));
      }
    } finally {
      setDeleteSubmitting(false);
    }
  };

  const modelHint = defaultModelMissing
    ? '尚未启用默认模型'
    : defaultModel
      ? `默认模型：${defaultModel.name}${defaultModel.modelName ? ` · ${defaultModel.modelName}` : ''}`
      : modelsLoaded
        ? '尚未启用默认模型'
        : '正在检查默认模型…';

  return (
    <div className="home-page" data-testid="app-home">
      <section className="home-hero" aria-labelledby="home-hero-title">
        <div className="hero-glow" aria-hidden="true" />
        <span className="hero-eyebrow">
          <Sparkles size={14} aria-hidden="true" />
          AI 应用工坊
        </span>
        <h1 className="hero-title" id="home-hero-title">
          你想构建什么？
        </h1>
        <p className="hero-sub">
          用一句话描述你的想法，应用构建师会生成可运行的应用，并支持实时预览、继续修改与版本回退。
        </p>

        <div className="composer">
          <label className="sr-only" htmlFor="hero-prompt">
            描述你想构建的应用
          </label>
          <textarea
            id="hero-prompt"
            data-testid="hero-prompt-input"
            className="composer-textarea"
            value={prompt}
            onChange={(event) => setPrompt(event.target.value)}
            onKeyDown={handlePromptKeyDown}
            rows={3}
            placeholder="例如：做一个可玩的 2048 网页游戏，支持方向键和滑动操作，带分数、最高分和重新开始，刷新后保留当前进度。"
            disabled={submitting || templateSubmitting !== null}
          />
          <div className="composer-footer">
            <div className="composer-name-field">
              <label className="composer-name-label" htmlFor="hero-app-name">
                应用名称（可选）
              </label>
              <input
                id="hero-app-name"
                data-testid="hero-name-input"
                className="composer-name-input"
                value={name}
                onChange={(event) => setName(event.target.value)}
                placeholder="不填则根据需求自动命名"
                disabled={submitting || templateSubmitting !== null}
                maxLength={60}
              />
              <AppTemplateSelect
                templates={templates}
                selectedTemplateId={selectedTemplateId}
                disabled={submitting || templateSubmitting !== null}
                onSelect={setSelectedTemplateId}
              />
            </div>
            <div className="composer-actions">
              <span
                className={`model-hint${defaultModelMissing ? ' model-hint-warn' : ''}`}
                data-testid="default-model-hint"
                title={modelHint}
              >
                {defaultModelMissing ? (
                  <AlertTriangle size={14} aria-hidden="true" />
                ) : (
                  <span className="model-dot" aria-hidden="true" />
                )}
                {modelHint}
              </span>
              <button
                type="button"
                data-testid="hero-build-button"
                className="btn btn-primary btn-lg"
                onClick={() => void handleBuild()}
                disabled={submitting || templateSubmitting !== null}
              >
                {submitting ? <Loader2 size={17} className="spin" aria-hidden="true" /> : <Sparkles size={17} aria-hidden="true" />}
                {submitting ? '正在创建…' : '开始构建'}
              </button>
            </div>
          </div>
        </div>

        {defaultModelMissing ? (
          <div className="model-warning" data-testid="default-model-warning" role="status">
            <AlertTriangle size={16} aria-hidden="true" />
            <span>
              尚未启用默认模型，暂时无法构建应用。请先到{' '}
              <Link href="/console/models" className="inline-link">
                模型配置
              </Link>{' '}
              启用一个默认模型。
            </span>
          </div>
        ) : null}

        {submitError ? (
          <div className="banner banner-error home-banner" role="alert" data-testid="home-error">
            <AlertTriangle size={16} aria-hidden="true" />
            <span className="banner-text">{submitError}</span>
            {defaultModelMissing ? (
              <Link href="/console/models" className="btn btn-secondary btn-sm">
                去配置模型
              </Link>
            ) : null}
            <button type="button" className="icon-btn" aria-label="关闭提示" onClick={() => setSubmitError(null)}>
              ×
            </button>
          </div>
        ) : null}
      </section>

      <section className="home-section" aria-labelledby="recent-apps-title">
        <div className="section-head">
          <div>
            <h2 className="section-title" id="recent-apps-title">
              最近应用
            </h2>
            <p className="section-desc">继续构建或查看你之前创建的应用。</p>
          </div>
          <div className="section-tools">
            <span className="section-count">
              {apps.length > RECENT_APP_LIMIT ? `最近 ${RECENT_APP_LIMIT} 个 / 共 ${apps.length} 个应用` : `${apps.length} 个应用`}
            </span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadApps()}
              disabled={appsLoading}
              aria-label="刷新应用列表"
            >
              <RefreshCw size={14} className={appsLoading ? 'spin' : undefined} aria-hidden="true" />
              刷新
            </button>
          </div>
        </div>

        {homeNotice ? (
          <div className="banner banner-info" role="status" data-testid="home-notice">
            <CheckCircle2 size={16} aria-hidden="true" />
            <span className="banner-text">{homeNotice}</span>
            <button
              type="button"
              className="icon-btn"
              aria-label="关闭提示"
              onClick={() => setHomeNotice(null)}
            >
              ×
            </button>
          </div>
        ) : null}

        {appsError ? (
          <div className="banner banner-error" role="alert" data-testid="apps-error">
            <AlertTriangle size={16} aria-hidden="true" />
            <span className="banner-text">{appsError}</span>
            <button type="button" className="btn btn-secondary btn-sm" onClick={() => void loadApps()}>
              重新加载
            </button>
          </div>
        ) : null}

        {appsLoading ? (
          <div className="apps-grid" aria-hidden="true">
            {[0, 1, 2].map((item) => (
              <div className="app-card app-card-skeleton" key={item}>
                <div className="app-cover skeleton-block" />
                <div className="app-card-body">
                  <div className="skeleton-line skeleton-line-lg" />
                  <div className="skeleton-line" />
                </div>
              </div>
            ))}
          </div>
        ) : apps.length === 0 && !appsError ? (
          <div className="empty-state" data-testid="apps-empty-state">
            <span className="empty-icon" aria-hidden="true">
              <Layers size={22} />
            </span>
            <h3 className="empty-title">还没有应用</h3>
            <p className="empty-desc">
              在上方描述你想构建的应用，或从灵感开始。创建后应用会出现在这里，随时继续对话修改。
            </p>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => {
                const input = document.getElementById('hero-prompt');
                if (input instanceof HTMLTextAreaElement) {
                  input.focus();
                }
              }}
            >
              <Plus size={15} aria-hidden="true" />
              开始第一个应用
            </button>
          </div>
        ) : (
          <div className="apps-grid" data-testid="apps-grid">
            {recentApps.map((app) => (
              <AppCard
                key={app.id}
                app={app}
                deleteDisabled={deleteSubmitting}
                onDelete={() => handleOpenDelete(app)}
              />
            ))}
          </div>
        )}
      </section>

      <section className="home-section" id="app-templates" aria-labelledby="app-templates-title">
        <div className="section-head">
          <div>
            <h2 className="section-title" id="app-templates-title">
              应用模板
            </h2>
            <p className="section-desc">
              由你的应用激活版本保存的可复用工程；点击卡片可先体验效果，选用后可在输入框描述修改需求，或直接使用模板创建应用。
            </p>
          </div>
          <div className="section-tools">
            <span className="section-count">{templates.length} 个应用模板</span>
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={() => void loadTemplates()}
              disabled={templatesLoading}
              aria-label="刷新应用模板"
            >
              <RefreshCw size={14} className={templatesLoading ? 'spin' : undefined} aria-hidden="true" />
              刷新
            </button>
          </div>
        </div>

        {templateActionError ? (
          <div
            className="banner banner-error template-action-error"
            role="alert"
            data-testid="app-template-use-error"
            data-code={templateActionError.code ?? 'UNKNOWN'}
          >
            <AlertTriangle size={16} aria-hidden="true" />
            <span className="banner-text">{templateActionError.message}</span>
            {templateActionError.code === 'A020003' ? (
              <Link
                href="/console/models"
                className="btn btn-secondary btn-sm"
                data-testid="app-template-use-models-link"
              >
                去配置模型
              </Link>
            ) : null}
            <button
              type="button"
              className="icon-btn"
              aria-label="关闭提示"
              title="关闭提示"
              onClick={() => setTemplateActionError(null)}
            >
              ×
            </button>
          </div>
        ) : null}

        {templatesError ? (
          <div className="banner banner-error" role="alert" data-testid="app-templates-error">
            <AlertTriangle size={16} aria-hidden="true" />
            <span className="banner-text">{templatesError}</span>
            <button type="button" className="btn btn-secondary btn-sm" onClick={() => void loadTemplates()}>
              重新加载
            </button>
          </div>
        ) : null}

        {templatesLoading ? (
          <div className="template-strip" aria-hidden="true">
            {[0, 1, 2].map((item) => (
              <div className="app-template-card app-template-card-skeleton" key={item}>
                <div className="app-template-card-cover skeleton-block" />
                <div className="app-template-card-body">
                  <div className="skeleton-line skeleton-line-lg" />
                  <div className="skeleton-line" />
                </div>
              </div>
            ))}
          </div>
        ) : templates.length === 0 && !templatesError ? (
          <div className="app-templates-empty" data-testid="app-templates-empty">
            <span className="empty-icon" aria-hidden="true">
              <Layers size={20} />
            </span>
            <div>
              <h3 className="empty-title">还没有应用模板</h3>
              <p className="empty-desc">
                打开任意应用，在工作台顶部点击「添加到应用模板」，即可将当前激活版本保存为可复用的应用模板。
              </p>
            </div>
          </div>
        ) : (
          <div className="template-strip-wrap">
            <button
              type="button"
              className="template-strip-nav"
              data-testid="app-templates-prev"
              aria-label="向左滚动应用模板"
              onClick={() => scrollTemplates(-1)}
            >
              <ArrowLeft size={16} aria-hidden="true" />
            </button>
            <div
              className="template-strip"
              data-testid="app-templates-strip"
              ref={templateStripRef}
              role="list"
              aria-label="应用模板列表"
            >
              {templates.map((template) => (
                <AppTemplateCard
                  key={template.id}
                  template={template}
                  selected={template.id === selectedTemplateId}
                  disabled={templateSubmitting !== null || submitting}
                  creating={templateSubmitting === template.id}
                  onToggleSelect={() => handleToggleAppTemplate(template.id)}
                  onUse={() => void handleUseAppTemplateCreate(template.id)}
                />
              ))}
            </div>
            <button
              type="button"
              className="template-strip-nav"
              data-testid="app-templates-next"
              aria-label="向右滚动应用模板"
              onClick={() => scrollTemplates(1)}
            >
              <ArrowRight size={16} aria-hidden="true" />
            </button>
          </div>
        )}
      </section>

      <section className="home-section" aria-labelledby="templates-title">
        <div className="section-head">
          <div>
            <h2 className="section-title" id="templates-title">
              从灵感开始
            </h2>
            <p className="section-desc">
              不需要懂代码，也不用挑选技术；直接把脑海里的灵感写出来，就能创建一个可运行的应用。
            </p>
          </div>
        </div>
        <div className="template-grid">
          <article className="template-card" data-testid="template-card-vite-react-ts" data-template="vite-react-ts">
            <div className="template-cover" aria-hidden="true">
              <div className="template-cover-glow" />
              <span className="template-cover-icon">
                <Sparkles size={26} />
              </span>
              <div className="template-cover-tags">
                {STARTER_TEMPLATE.tags.map((tag) => (
                  <span className="template-cover-tag" key={tag}>
                    {tag}
                  </span>
                ))}
              </div>
            </div>
            <div className="template-body">
              <span className="template-kicker">{STARTER_TEMPLATE.tagline}</span>
              <h3 className="template-title">{STARTER_TEMPLATE.name}</h3>
              <p className="template-desc">{STARTER_TEMPLATE.description}</p>
              <div className="template-actions">
                <button
                  type="button"
                  data-testid="template-use-button"
                  className="btn btn-primary"
                  onClick={() => void handleUseTemplate(STARTER_TEMPLATE.id)}
                  disabled={templateSubmitting !== null || submitting}
                >
                  {templateSubmitting === STARTER_TEMPLATE.id ? (
                    <Loader2 size={16} className="spin" aria-hidden="true" />
                  ) : (
                    <Sparkles size={16} aria-hidden="true" />
                  )}
                  {templateSubmitting === STARTER_TEMPLATE.id ? '正在创建…' : '写下灵感，开始创建'}
                </button>
                <span className="template-note">创建后直接进入工作台，在对话框里写下灵感即可生成</span>
              </div>
            </div>
          </article>
        </div>
      </section>

      <Modal open={deleteTarget !== null} title="删除应用" onClose={handleCloseDelete}>
        <div className="template-modal" data-testid="delete-modal">
          <p className="template-modal-desc">
            确定要删除应用「<strong>{deleteTarget?.name || '未命名应用'}</strong>」吗？
          </p>
          <ul className="delete-modal-list">
            <li>会清理该应用的对话消息、运行记录、版本快照、源码工作目录以及预览容器和依赖卷。</li>
            <li>已经保存为应用模板的快照不会被删除，仍可在首页「应用模板」中继续使用。</li>
          </ul>
          {deleteError ? (
            <div className="banner banner-error" role="alert" data-testid="delete-error">
              <AlertTriangle size={16} aria-hidden="true" />
              <span className="banner-text">{deleteError}</span>
            </div>
          ) : null}
          <div className="template-modal-actions">
            <button
              type="button"
              className="btn btn-secondary"
              data-testid="delete-cancel-button"
              onClick={handleCloseDelete}
              disabled={deleteSubmitting}
            >
              取消
            </button>
            <button
              type="button"
              className="btn btn-danger"
              data-testid="delete-confirm-button"
              onClick={() => void handleConfirmDelete()}
              disabled={deleteSubmitting}
            >
              {deleteSubmitting ? (
                <Loader2 size={15} className="spin" aria-hidden="true" />
              ) : (
                <Trash2 size={15} aria-hidden="true" />
              )}
              {deleteSubmitting ? '正在删除…' : '确认删除'}
            </button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

function AppCard({
  app,
  onDelete,
  deleteDisabled,
}: {
  app: AppSummaryVO;
  onDelete: () => void;
  deleteDisabled: boolean;
}) {
  const previewTone = previewStatusTone(app.previewStatus);
  const runTone = runStatusTone(app.latestRunStatus);
  const versionLabel = app.activeVersionNo === null || app.activeVersionNo === undefined ? 'v0' : `v${app.activeVersionNo}`;
  return (
    <div className="app-card-wrap" data-testid="app-card-wrap" data-app-id={app.id}>
      <Link
        href={`/console/apps/${encodeURIComponent(app.id)}`}
        className="app-card"
        data-testid="app-card"
        data-app-id={app.id}
        aria-label={`打开应用 ${app.name || '未命名应用'}`}
      >
        <div className="app-cover" style={{ background: coverGradient(`${app.id}:${app.name}`) }} aria-hidden="true">
          <span className="app-cover-initial">{initialOf(app.name)}</span>
          <span className="app-cover-template">{app.templateName || app.template || 'vite-react-ts'}</span>
        </div>
        <div className="app-card-body">
          <div className="app-card-top">
            <h3 className="app-card-name" title={app.name}>
              {app.name || '未命名应用'}
            </h3>
            <span className={`badge badge-${previewTone}`}>
              <span className={`dot dot-${previewTone}`} aria-hidden="true" />
              {previewStatusLabel(app.previewStatus)}
            </span>
          </div>
          <div className="app-card-meta">
            <span className="version-pill">{versionLabel}</span>
            {app.latestRunStatus ? (
              <span className={`badge badge-${runTone}`}>最近构建：{runStatusLabel(app.latestRunStatus)}</span>
            ) : (
              <span className="badge badge-idle">尚未构建</span>
            )}
          </div>
          <div className="app-card-foot">
            <span className="app-updated">更新于 {formatRelativeTime(app.updateTime)}</span>
            <span className="app-open">
              打开
              <ArrowUpRight size={14} aria-hidden="true" />
            </span>
          </div>
        </div>
      </Link>
      <button
        type="button"
        className="app-card-delete"
        data-testid="app-delete-button"
        data-app-id={app.id}
        aria-label={`删除应用 ${app.name || '未命名应用'}`}
        title="删除应用"
        onClick={onDelete}
        disabled={deleteDisabled}
      >
        <Trash2 size={14} aria-hidden="true" />
      </button>
    </div>
  );
}

function AppTemplateSelect({
  templates,
  selectedTemplateId,
  disabled,
  onSelect,
}: {
  templates: AppTemplateVO[];
  selectedTemplateId: string | null;
  disabled: boolean;
  onSelect: (templateId: string | null) => void;
}) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const selected = templates.find((template) => template.id === selectedTemplateId) ?? null;

  useEffect(() => {
    if (!open) {
      return;
    }
    const handlePointerDown = (event: MouseEvent) => {
      if (rootRef.current && !rootRef.current.contains(event.target as Node)) {
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', handlePointerDown);
    return () => document.removeEventListener('mousedown', handlePointerDown);
  }, [open]);

  useEffect(() => {
    if (disabled) {
      setOpen(false);
    }
  }, [disabled]);

  return (
    <div className="template-picker" ref={rootRef}>
      <button
        type="button"
        className={`template-picker-btn${selected ? ' is-selected' : ''}`}
        data-testid="template-select-button"
        aria-haspopup="listbox"
        aria-expanded={open}
        aria-label="选择应用模板"
        title={selected ? `当前应用模板：${selected.name}` : '选择应用模板'}
        onClick={() => setOpen((value) => !value)}
        disabled={disabled}
      >
        <Layers size={14} aria-hidden="true" />
        <span className="template-picker-label">{selected ? `模板：${selected.name}` : '选择应用模板'}</span>
      </button>
      {open ? (
        <div
          className="template-picker-menu"
          role="listbox"
          aria-label="选择应用模板"
          data-testid="template-select-menu"
        >
          <button
            type="button"
            role="option"
            aria-selected={selected === null}
            className="template-picker-option"
            data-testid="template-select-clear"
            onClick={() => {
              onSelect(null);
              setOpen(false);
            }}
          >
            <span className="template-picker-option-text">
              <span className="template-picker-option-name">不使用应用模板</span>
              <span className="template-picker-option-meta">从灵感开始，创建全新应用</span>
            </span>
            {selected === null ? <Check size={14} aria-hidden="true" /> : null}
          </button>
          {templates.length === 0 ? (
            <div className="template-picker-empty">还没有应用模板，可在应用工作台中添加。</div>
          ) : (
            templates.map((template) => (
              <button
                key={template.id}
                type="button"
                role="option"
                aria-selected={template.id === selectedTemplateId}
                className="template-picker-option"
                data-testid={`template-option-${template.id}`}
                onClick={() => {
                  onSelect(template.id);
                  setOpen(false);
                }}
              >
                {template.hasThumbnail ? (
                  <img
                    className="template-picker-thumb"
                    src={appTemplateThumbnailUrl(template.id, template.updateTime)}
                    alt=""
                    aria-hidden="true"
                  />
                ) : (
                  <span className="template-picker-thumb template-picker-thumb-fallback" aria-hidden="true">
                    {initialOf(template.name)}
                  </span>
                )}
                <span className="template-picker-option-text">
                  <span className="template-picker-option-name">{template.name}</span>
                  <span className="template-picker-option-meta">
                    {template.sourceVersionNo != null ? `基于 v${template.sourceVersionNo} · ` : ''}
                    {template.fileCount ?? 0} 个文件
                  </span>
                </span>
                {template.id === selectedTemplateId ? <Check size={14} aria-hidden="true" /> : null}
              </button>
            ))
          )}
        </div>
      ) : null}
    </div>
  );
}

function AppTemplateCard({
  template,
  selected,
  disabled,
  creating,
  onToggleSelect,
  onUse,
}: {
  template: AppTemplateVO;
  selected: boolean;
  disabled: boolean;
  creating: boolean;
  onToggleSelect: () => void;
  onUse: () => void;
}) {
  const coverStyle = template.hasThumbnail
    ? {
        backgroundImage: `url("${appTemplateThumbnailUrl(template.id, template.updateTime)}")`,
      }
    : { background: coverGradient(`${template.id}:${template.name}`) };
  return (
    <article
      className={`app-template-card${selected ? ' is-selected' : ''}`}
      data-testid="app-template-card"
      data-template-id={template.id}
      data-selected={selected ? 'true' : 'false'}
      role="listitem"
    >
      {/* Main region = experience entry: the whole cover/name/meta opens the experience page. */}
      <Link
        href={`/console/templates/${encodeURIComponent(template.id)}`}
        className="app-template-card-main"
        data-testid="app-template-card-link"
        aria-label={`体验模板 ${template.name}`}
      >
        <span className="app-template-card-cover" style={coverStyle} aria-hidden="true">
          {!template.hasThumbnail ? (
            <span className="app-template-card-initial">{initialOf(template.name)}</span>
          ) : null}
          <span className="app-template-card-shade" />
          <span className="app-template-card-source">
            {template.sourceAppName ? `来自 ${template.sourceAppName}` : '应用模板'}
          </span>
        </span>
        {/* Readable entry copy: deliberately outside the aria-hidden cover. */}
        <span className="app-template-card-enter" data-testid="app-template-card-enter">
          体验模板 <ArrowRight size={13} aria-hidden="true" />
        </span>
        <span className="app-template-card-body">
          <span className="app-template-card-name" title={template.name}>
            {template.name}
          </span>
          <span className="app-template-card-meta">
            {template.sourceVersionNo != null ? `v${template.sourceVersionNo} · ` : ''}
            {template.fileCount ?? 0} 个文件
            {selected ? ' · 已选择' : ''}
          </span>
        </span>
      </Link>

      {/* Secondary actions: select (keeps the original "select + focus prompt" path) and direct create. */}
      <div className="app-template-card-actions">
        <button
          type="button"
          className={`btn btn-sm app-template-card-select${selected ? ' btn-primary' : ' btn-secondary'}`}
          data-testid="app-template-select-toggle"
          aria-pressed={selected}
          aria-label={selected ? `取消选用模板 ${template.name}` : `选用模板 ${template.name}`}
          disabled={disabled}
          onClick={onToggleSelect}
        >
          {selected ? <Check size={13} aria-hidden="true" /> : null}
          {selected ? '已选择' : '选用'}
        </button>
        <button
          type="button"
          className="btn btn-secondary btn-sm app-template-card-use"
          data-testid="app-template-use-button"
          data-template-id={template.id}
          aria-label={`使用模板 ${template.name} 创建应用`}
          disabled={disabled}
          onClick={onUse}
        >
          {creating ? (
            <Loader2 size={13} className="spin" aria-hidden="true" />
          ) : (
            <Sparkles size={13} aria-hidden="true" />
          )}
          {creating ? '正在创建…' : '使用模板'}
        </button>
      </div>
    </article>
  );
}
