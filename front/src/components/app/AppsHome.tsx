'use client';

import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  AlertTriangle,
  ArrowUpRight,
  Code2,
  Layers,
  Loader2,
  Plus,
  RefreshCw,
  Sparkles,
} from 'lucide-react';
import { apiErrorCode, apiErrorMessage } from '@/api/client';
import { createApp, listApps, type AppSummaryVO } from '@/api/app';
import { listModelConfigs, type ModelConfigVO } from '@/api/model-config';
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
  name: 'Vite + React + TypeScript',
  tagline: '通用 Web 应用起步模板',
  description:
    '内置 React 18、TypeScript 与 Vite 开发服务器，适合从零开始构建任意可交互的网页应用。创建后可继续用自然语言修改。',
  tags: ['Vite', 'React 18', 'TypeScript'],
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

  useEffect(() => {
    void loadApps();
    void loadModels();
  }, [loadApps, loadModels]);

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
    if (!text) {
      setSubmitError('请先描述你想构建的应用。');
      return;
    }
    setSubmitting(true);
    setSubmitError(null);
    try {
      const result = await createApp({ prompt: text, ...(name.trim() ? { name: name.trim() } : {}) });
      router.push(`/console/apps/${encodeURIComponent(result.appId)}`);
    } catch (error) {
      if (apiErrorCode(error) === 'A020003') {
        setModelMissingOverride(true);
        setSubmitError('尚未启用默认模型，请先到「模型配置」启用默认模型后再构建。');
      } else if (apiErrorCode(error) === 'A020001') {
        setSubmitError(apiErrorMessage(error, '已有构建任务进行中，请稍后重试。'));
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
      const result = await createApp({ template: templateId, ...(name.trim() ? { name: name.trim() } : {}) });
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
              在上方描述你想构建的应用，或从通用模板开始。创建后应用会出现在这里，随时继续对话修改。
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
              <AppCard key={app.id} app={app} />
            ))}
          </div>
        )}
      </section>

      <section className="home-section" aria-labelledby="templates-title">
        <div className="section-head">
          <div>
            <h2 className="section-title" id="templates-title">
              从模板开始
            </h2>
            <p className="section-desc">使用内置的通用起步模板创建空白应用，再通过对话逐步构建。</p>
          </div>
        </div>
        <div className="template-grid">
          <article className="template-card" data-testid="template-card-vite-react-ts" data-template="vite-react-ts">
            <div className="template-cover" aria-hidden="true">
              <div className="template-cover-glow" />
              <span className="template-cover-icon">
                <Code2 size={26} />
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
                  {templateSubmitting === STARTER_TEMPLATE.id ? '正在创建…' : '使用模板'}
                </button>
                <span className="template-note">创建后即可在预览中查看 starter 页面</span>
              </div>
            </div>
          </article>
        </div>
      </section>
    </div>
  );
}

function AppCard({ app }: { app: AppSummaryVO }) {
  const previewTone = previewStatusTone(app.previewStatus);
  const runTone = runStatusTone(app.latestRunStatus);
  const versionLabel = app.activeVersionNo === null || app.activeVersionNo === undefined ? 'v0' : `v${app.activeVersionNo}`;
  return (
    <Link
      href={`/console/apps/${encodeURIComponent(app.id)}`}
      className="app-card"
      data-testid="app-card"
      data-app-id={app.id}
      aria-label={`打开应用 ${app.name || '未命名应用'}`}
    >
      <div className="app-cover" style={{ background: coverGradient(`${app.id}:${app.name}`) }} aria-hidden="true">
        <span className="app-cover-initial">{initialOf(app.name)}</span>
        <span className="app-cover-template">{app.template || 'vite-react-ts'}</span>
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
  );
}
