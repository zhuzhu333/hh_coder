'use client';

import { useCallback, useEffect, useState } from 'react';
import {
  AlertCircle,
  CheckCircle2,
  Pencil,
  Plus,
  Power,
  RefreshCw,
  Trash2,
  Wifi,
} from 'lucide-react';
import { apiErrorMessage } from '@/api/client';
import {
  createModelConfig,
  deleteModelConfig,
  enableModelConfig,
  listModelConfigs,
  testConnectivity,
  updateModelConfig,
  type ModelConfigPayload,
  type ModelConfigVO,
} from '@/api/model-config';
import { Button } from '@/components/ui/Button';
import { Input } from '@/components/ui/Input';
import { Modal } from '@/components/ui/Modal';

type FormData = Required<ModelConfigPayload>;
type TestResult = { ok: boolean; models?: string[]; error?: string } | null;

const EMPTY_FORM: FormData = {
  name: '',
  provider: 'openai',
  apiKey: '',
  endpointUrl: 'https://api.openai.com',
  modelName: '',
  supportsVision: false,
};

export default function ModelsPage() {
  const [models, setModels] = useState<ModelConfigVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [pageError, setPageError] = useState<string | null>(null);

  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<FormData>({ ...EMPTY_FORM });
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [enablingId, setEnablingId] = useState<string | null>(null);

  const [testTarget, setTestTarget] = useState<ModelConfigVO | null>(null);
  const [testing, setTesting] = useState(false);
  const [testResult, setTestResult] = useState<TestResult>(null);

  const fetchList = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const list = await listModelConfigs();
      setModels(Array.isArray(list) ? list : []);
    } catch (error) {
      setLoadError(apiErrorMessage(error, '模型配置加载失败，请稍后重试'));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void fetchList();
  }, [fetchList]);

  const openAdd = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM });
    setFormError(null);
    setModalOpen(true);
  };

  const openEdit = (model: ModelConfigVO) => {
    setEditingId(model.id);
    setForm({
      name: model.name,
      provider: model.provider,
      apiKey: '',
      endpointUrl: model.endpointUrl,
      modelName: model.modelName,
      supportsVision: model.supportsVision ?? false,
    });
    setFormError(null);
    setModalOpen(true);
  };

  const handleSave = async () => {
    if (!form.name.trim()) {
      setFormError('请输入配置名称。');
      return;
    }
    if (!form.endpointUrl.trim()) {
      setFormError('请输入 Endpoint URL。');
      return;
    }
    if (!form.modelName.trim()) {
      setFormError('请输入模型名称。');
      return;
    }
    setSaving(true);
    setFormError(null);
    try {
      if (editingId) {
        const payload: Partial<ModelConfigPayload> = {
          name: form.name.trim(),
          provider: form.provider,
          endpointUrl: form.endpointUrl.trim(),
          modelName: form.modelName.trim(),
          supportsVision: form.supportsVision,
        };
        if (form.apiKey.trim()) {
          payload.apiKey = form.apiKey.trim();
        }
        await updateModelConfig(editingId, payload);
      } else {
        await createModelConfig({
          ...form,
          name: form.name.trim(),
          endpointUrl: form.endpointUrl.trim(),
          modelName: form.modelName.trim(),
          supportsVision: form.supportsVision,
          apiKey: form.apiKey.trim(),
        });
      }
      setModalOpen(false);
      await fetchList();
    } catch (error) {
      setFormError(apiErrorMessage(error, '保存失败，请稍后重试'));
    } finally {
      setSaving(false);
    }
  };

  const handleEnable = async (id: string) => {
    setEnablingId(id);
    setPageError(null);
    try {
      await enableModelConfig(id);
      await fetchList();
    } catch (error) {
      setPageError(apiErrorMessage(error, '启用默认模型失败，请稍后重试'));
    } finally {
      setEnablingId(null);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个模型配置吗？')) {
      return;
    }
    setPageError(null);
    try {
      await deleteModelConfig(id);
      await fetchList();
    } catch (error) {
      setPageError(apiErrorMessage(error, '删除失败，请稍后重试'));
    }
  };

  const openTest = (model: ModelConfigVO) => {
    setTestTarget(model);
    setTestResult(null);
  };

  const handleTest = async () => {
    if (!testTarget) {
      return;
    }
    setTesting(true);
    setTestResult(null);
    try {
      const modelList = await testConnectivity(testTarget.id);
      setTestResult({ ok: true, models: modelList });
    } catch (error) {
      setTestResult({ ok: false, error: apiErrorMessage(error, '连接失败') });
    } finally {
      setTesting(false);
    }
  };

  const enabledModel = models.find((model) => model.enabled) ?? null;

  return (
    <div className="page">
      <header className="page-header">
        <div>
          <h1 className="page-title">模型配置</h1>
          <p className="page-subtitle">
            每个用户只能启用一个默认模型；应用工坊的构建师与 AI 员工未单独指定模型时都会使用默认模型。
          </p>
        </div>
        <div className="page-actions">
          <Button variant="secondary" onClick={() => void fetchList()} loading={loading} aria-label="刷新模型配置">
            <RefreshCw size={15} />
            刷新
          </Button>
          <Button onClick={openAdd}>
            <Plus size={16} />
            添加配置
          </Button>
        </div>
      </header>

      {enabledModel ? (
        <div className="banner banner-success" role="status">
          <CheckCircle2 size={16} aria-hidden="true" />
          <span className="banner-text">
            当前默认模型：<strong>{enabledModel.name}</strong>
            {enabledModel.modelName ? `（${enabledModel.modelName}）` : ''}，应用工坊可直接创建应用。
            {enabledModel.supportsVision ? '' : '当前未开启图片输入，应用构建师只能拿到截图路径、无法看图验收样式。'}
          </span>
        </div>
      ) : (
        <div className="banner banner-info" role="status">
          <AlertCircle size={16} aria-hidden="true" />
          <span className="banner-text">尚未启用默认模型。请添加模型配置并点击「启用」，之后才能创建应用和运行 AI 员工。</span>
        </div>
      )}

      {pageError ? (
        <div className="banner banner-error" role="alert">
          <AlertCircle size={16} aria-hidden="true" />
          <span className="banner-text">{pageError}</span>
          <button type="button" className="icon-btn" aria-label="关闭提示" onClick={() => setPageError(null)}>
            ×
          </button>
        </div>
      ) : null}

      {loadError ? (
        <div className="banner banner-error" role="alert">
          <AlertCircle size={16} aria-hidden="true" />
          <span className="banner-text">{loadError}</span>
          <Button variant="secondary" size="sm" onClick={() => void fetchList()}>
            重新加载
          </Button>
        </div>
      ) : null}

      {loading && models.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="spinner" aria-hidden="true" />
          <p className="empty-desc">正在加载模型配置…</p>
        </div>
      ) : models.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="empty-icon" aria-hidden="true">
            <Wifi size={22} />
          </span>
          <h3 className="empty-title">暂无模型配置</h3>
          <p className="empty-desc">点击右上角「添加配置」，填入 OpenAI 兼容的 Endpoint、API Key 与模型名称，并启用为默认模型。</p>
          <Button onClick={openAdd}>
            <Plus size={15} />
            添加配置
          </Button>
        </div>
      ) : (
        <div className="card-grid">
          {models.map((model) => (
            <article className="card mgmt-card" key={model.id}>
              <div className="mgmt-card-head">
                <div className="mgmt-card-title-wrap">
                  <h2 className="mgmt-title">{model.name}</h2>
                  <p className="mgmt-desc">{model.modelName || '未填写模型名称'}</p>
                  {model.supportsVision ? <span className="badge badge-success">支持图片</span> : null}
                </div>
                <span className={model.enabled ? 'badge badge-success' : 'badge badge-idle'}>
                  {model.enabled ? '启用中' : model.provider}
                </span>
              </div>
              <p className="mgmt-url" title={model.endpointUrl}>
                {model.endpointUrl}
              </p>
              <div className="mgmt-actions">
                {!model.enabled ? (
                  <Button
                    variant="secondary"
                    size="sm"
                    onClick={() => void handleEnable(model.id)}
                    disabled={enablingId === model.id}
                  >
                    <Power size={14} />
                    {enablingId === model.id ? '启用中...' : '启用'}
                  </Button>
                ) : null}
                <Button variant="secondary" size="sm" onClick={() => openTest(model)}>
                  <Wifi size={14} />
                  测试
                </Button>
                <Button variant="secondary" size="sm" onClick={() => openEdit(model)}>
                  <Pencil size={14} />
                  编辑
                </Button>
                <Button variant="danger" size="sm" onClick={() => void handleDelete(model.id)}>
                  <Trash2 size={14} />
                  删除
                </Button>
              </div>
            </article>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title={editingId ? '编辑配置' : '添加配置'} onClose={() => setModalOpen(false)}>
        <div className="form-stack">
          {formError ? (
            <div className="banner banner-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{formError}</span>
            </div>
          ) : null}
          <Input label="配置名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} placeholder="例如：GPT-4o 默认模型" />
          <label className="field">
            <span className="field-label">提供商</span>
            <select value={form.provider} onChange={(event) => setForm({ ...form, provider: event.target.value })} className="select">
              <option value="openai">OpenAI 兼容</option>
            </select>
          </label>
          <Input
            label="API Key"
            type="password"
            value={form.apiKey}
            onChange={(event) => setForm({ ...form, apiKey: event.target.value })}
            placeholder={editingId ? '留空则不修改' : '请输入 API Key'}
            autoComplete="off"
          />
          <Input label="Endpoint URL" value={form.endpointUrl} onChange={(event) => setForm({ ...form, endpointUrl: event.target.value })} placeholder="https://api.openai.com" />
          <Input label="模型名称" value={form.modelName} onChange={(event) => setForm({ ...form, modelName: event.target.value })} placeholder="例如：gpt-4o-mini" />
          <label className="field">
            <span className="field-label">图片输入</span>
            <select
              value={form.supportsVision ? 'yes' : 'no'}
              onChange={(event) => setForm({ ...form, supportsVision: event.target.value === 'yes' })}
              className="select"
            >
              <option value="no">不支持（纯文本模型）</option>
              <option value="yes">支持（多模态，应用构建师可查看截图）</option>
            </select>
          </label>
          <div className="actions-row">
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
              取消
            </Button>
            <Button onClick={() => void handleSave()} disabled={saving}>
              {saving ? '保存中...' : '保存'}
            </Button>
          </div>
        </div>
      </Modal>

      <Modal open={Boolean(testTarget)} title="连通性测试" onClose={() => setTestTarget(null)}>
        <div className="form-stack">
          <Input label="Endpoint URL" value={testTarget?.endpointUrl ?? ''} readOnly />
          {testResult ? (
            <div
              className={`banner ${testResult.ok ? 'banner-success' : 'banner-error'}`}
              role={testResult.ok ? 'status' : 'alert'}
            >
              {testResult.ok ? <CheckCircle2 size={16} aria-hidden="true" /> : <AlertCircle size={16} aria-hidden="true" />}
              <span className="banner-text">
                {testResult.ok
                  ? `连通成功，可用模型：${(testResult.models ?? []).join(', ') || '无'}`
                  : `连通失败：${testResult.error}`}
              </span>
            </div>
          ) : null}
          <div className="actions-row">
            <Button variant="secondary" onClick={() => setTestTarget(null)}>
              关闭
            </Button>
            <Button onClick={() => void handleTest()} disabled={testing}>
              <Wifi size={16} />
              {testing ? '测试中...' : '开始测试'}
            </Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}
