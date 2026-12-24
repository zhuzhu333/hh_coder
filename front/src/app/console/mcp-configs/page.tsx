'use client';

import { useCallback, useEffect, useState, type ReactNode } from 'react';
import {
  AlertCircle,
  CheckCircle2,
  FileJson,
  FolderInput,
  Pencil,
  Plus,
  RefreshCw,
  ShieldCheck,
  Trash2,
} from 'lucide-react';
import { apiErrorMessage } from '@/api/client';
import {
  createMcpConfig,
  deleteMcpConfig,
  importMcpConfig,
  listMcpConfigs,
  updateMcpConfig,
  validateMcpConfig,
  type McpConfigVO,
} from '@/api/mcp-config';
import { Button } from '@/components/ui/Button';
import { Input } from '@/components/ui/Input';
import { Modal } from '@/components/ui/Modal';

const EMPTY_JSON = '{\n  "mcpServers": {}\n}';

type JsonForm = {
  name: string;
  description: string;
  configJson: string;
};

type ImportForm = {
  name: string;
  description: string;
  path: string;
};

const EMPTY_FORM: JsonForm = { name: '', description: '', configJson: EMPTY_JSON };
const EMPTY_IMPORT_FORM: ImportForm = { name: '', description: '', path: '' };

export default function McpConfigsPage() {
  const [configs, setConfigs] = useState<McpConfigVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [pageError, setPageError] = useState<string | null>(null);

  const [jsonModalOpen, setJsonModalOpen] = useState(false);
  const [importModalOpen, setImportModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<JsonForm>({ ...EMPTY_FORM });
  const [importForm, setImportForm] = useState<ImportForm>({ ...EMPTY_IMPORT_FORM });
  const [saving, setSaving] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [importError, setImportError] = useState<string | null>(null);
  const [validationMessage, setValidationMessage] = useState<string>('');
  const [validationOk, setValidationOk] = useState<boolean>(true);
  const [validating, setValidating] = useState(false);

  const fetchList = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const list = await listMcpConfigs();
      setConfigs(Array.isArray(list) ? list : []);
    } catch (error) {
      setLoadError(apiErrorMessage(error, 'MCP 配置加载失败，请稍后重试'));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void fetchList();
  }, [fetchList]);

  const openCreate = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM });
    setValidationMessage('');
    setFormError(null);
    setJsonModalOpen(true);
  };

  const openEdit = (config: McpConfigVO) => {
    setEditingId(config.id);
    setForm({
      name: config.name,
      description: config.description ?? '',
      configJson: config.configJson || EMPTY_JSON,
    });
    setValidationMessage('');
    setFormError(null);
    setJsonModalOpen(true);
  };

  const handleSaveJson = async () => {
    if (!form.name.trim()) {
      setFormError('请输入配置名称。');
      return;
    }
    setSaving(true);
    setFormError(null);
    try {
      if (editingId) {
        await updateMcpConfig(editingId, {
          name: form.name.trim(),
          description: form.description.trim(),
          configJson: form.configJson,
        });
      } else {
        await createMcpConfig({
          name: form.name.trim(),
          description: form.description.trim(),
          configJson: form.configJson,
        });
      }
      setJsonModalOpen(false);
      await fetchList();
    } catch (error) {
      setFormError(apiErrorMessage(error, '保存失败，请稍后重试'));
    } finally {
      setSaving(false);
    }
  };

  const handleValidate = async () => {
    setValidating(true);
    setFormError(null);
    try {
      const result = await validateMcpConfig(form.configJson);
      setValidationOk(Boolean(result.valid));
      setValidationMessage(
        result.valid ? `校验通过，检测到 ${result.serverCount} 个 MCP server` : result.message || '校验失败',
      );
    } catch (error) {
      setValidationOk(false);
      setValidationMessage(apiErrorMessage(error, '校验失败，请检查 JSON 格式'));
    } finally {
      setValidating(false);
    }
  };

  const handleImport = async () => {
    if (!importForm.name.trim() || !importForm.path.trim()) {
      setImportError('请输入名称和导入路径。');
      return;
    }
    setSaving(true);
    setImportError(null);
    try {
      await importMcpConfig({
        name: importForm.name.trim(),
        description: importForm.description.trim(),
        path: importForm.path.trim(),
      });
      setImportModalOpen(false);
      setImportForm({ ...EMPTY_IMPORT_FORM });
      await fetchList();
    } catch (error) {
      setImportError(apiErrorMessage(error, '导入失败，请检查路径后重试'));
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个 MCP 配置吗？')) {
      return;
    }
    setPageError(null);
    try {
      await deleteMcpConfig(id);
      await fetchList();
    } catch (error) {
      setPageError(apiErrorMessage(error, '删除失败，请稍后重试'));
    }
  };

  return (
    <div className="page">
      <header className="page-header">
        <div>
          <h1 className="page-title">MCP 配置</h1>
          <p className="page-subtitle">维护可复用的工具服务配置，AI 员工可以按需绑定多个 MCP 能力。</p>
        </div>
        <div className="page-actions">
          <Button variant="secondary" onClick={() => void fetchList()} loading={loading} aria-label="刷新 MCP 配置">
            <RefreshCw size={15} />
            刷新
          </Button>
          <Button variant="secondary" onClick={() => { setImportError(null); setImportModalOpen(true); }}>
            <FolderInput size={16} />
            文件夹导入
          </Button>
          <Button onClick={openCreate}>
            <Plus size={16} />
            JSON 配置
          </Button>
        </div>
      </header>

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

      {loading && configs.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="spinner" aria-hidden="true" />
          <p className="empty-desc">正在加载 MCP 配置…</p>
        </div>
      ) : configs.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="empty-icon" aria-hidden="true">
            <FileJson size={22} />
          </span>
          <h3 className="empty-title">暂无 MCP 配置</h3>
          <p className="empty-desc">直接粘贴 MCP Tools JSON 创建配置，或从 MCP 根目录下的文件夹导入。</p>
          <Button onClick={openCreate}>
            <Plus size={15} />
            JSON 配置
          </Button>
        </div>
      ) : (
        <div className="card-grid">
          {configs.map((config) => (
            <article className="card mgmt-card" key={config.id}>
              <div className="mgmt-card-head">
                <div className="mgmt-card-title-wrap">
                  <h2 className="mgmt-title">{config.name}</h2>
                  <p className="mgmt-desc">{config.description || '无描述'}</p>
                </div>
                <span className={config.sourceType === 'folder' ? 'badge badge-warn' : 'badge badge-info'}>
                  {config.sourceType === 'folder' ? 'Folder' : 'JSON'}
                </span>
              </div>
              <div className="tag-row">
                <Tag>Server {config.serverCount}</Tag>
                <Tag>{config.enabled ? '已启用' : '已停用'}</Tag>
                {config.sourcePath ? <Tag>{config.sourcePath}</Tag> : null}
              </div>
              <div className="mgmt-actions">
                <Button variant="secondary" size="sm" onClick={() => openEdit(config)}>
                  <Pencil size={14} />
                  编辑
                </Button>
                <Button variant="danger" size="sm" onClick={() => void handleDelete(config.id)}>
                  <Trash2 size={14} />
                  删除
                </Button>
              </div>
            </article>
          ))}
        </div>
      )}

      <Modal open={jsonModalOpen} title={editingId ? '编辑 MCP 配置' : '新增 MCP 配置'} onClose={() => setJsonModalOpen(false)} wide>
        <div className="form-stack">
          {formError ? (
            <div className="banner banner-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{formError}</span>
            </div>
          ) : null}
          <Input label="名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} placeholder="例如：财务工具集" />
          <Input label="描述" value={form.description} onChange={(event) => setForm({ ...form, description: event.target.value })} placeholder="这个 MCP 配置提供哪些能力（可选）" />
          <TextArea label="Tools JSON" value={form.configJson} minRows={10} onChange={(value) => setForm({ ...form, configJson: value })} />
          {validationMessage ? (
            <div className={`banner ${validationOk ? 'banner-success' : 'banner-error'}`} role={validationOk ? 'status' : 'alert'}>
              {validationOk ? <ShieldCheck size={16} aria-hidden="true" /> : <AlertCircle size={16} aria-hidden="true" />}
              <span className="banner-text">{validationMessage}</span>
            </div>
          ) : null}
          <div className="actions-row">
            <Button variant="secondary" onClick={() => void handleValidate()} disabled={validating}>
              <CheckCircle2 size={16} />
              {validating ? '校验中...' : '校验'}
            </Button>
            <Button variant="secondary" onClick={() => setJsonModalOpen(false)}>
              取消
            </Button>
            <Button onClick={() => void handleSaveJson()} disabled={saving}>
              <FileJson size={16} />
              {saving ? '保存中...' : '保存'}
            </Button>
          </div>
        </div>
      </Modal>

      <Modal open={importModalOpen} title="从文件夹导入 MCP" onClose={() => setImportModalOpen(false)}>
        <div className="form-stack">
          {importError ? (
            <div className="banner banner-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{importError}</span>
            </div>
          ) : null}
          <Input label="名称" value={importForm.name} onChange={(event) => setImportForm({ ...importForm, name: event.target.value })} />
          <Input label="描述" value={importForm.description} onChange={(event) => setImportForm({ ...importForm, description: event.target.value })} />
          <Input
            label="文件夹路径"
            value={importForm.path}
            onChange={(event) => setImportForm({ ...importForm, path: event.target.value })}
            placeholder="相对 MCP 根目录，例如 finance-tools"
          />
          <div className="actions-row">
            <Button variant="secondary" onClick={() => setImportModalOpen(false)}>
              取消
            </Button>
            <Button onClick={() => void handleImport()} disabled={saving}>
              <FolderInput size={16} />
              {saving ? '导入中...' : '导入'}
            </Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

function TextArea({
  label,
  value,
  minRows,
  onChange,
}: {
  label: string;
  value: string;
  minRows: number;
  onChange: (value: string) => void;
}) {
  return (
    <label className="field">
      <span className="field-label">{label}</span>
      <textarea
        value={value}
        rows={minRows}
        onChange={(event) => onChange(event.target.value)}
        className="textarea textarea-mono"
        spellCheck={false}
      />
    </label>
  );
}

function Tag({ children }: { children: ReactNode }) {
  return <span className="tag">{children}</span>;
}
