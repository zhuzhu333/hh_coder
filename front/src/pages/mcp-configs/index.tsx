import type { CSSProperties, ReactNode } from 'react';
import { CheckCircle2, FileJson, FolderInput, Pencil, Plus, ShieldCheck, Trash2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import {
  createMcpConfig,
  deleteMcpConfig,
  importMcpConfig,
  listMcpConfigs,
  type McpConfigVO,
  updateMcpConfig,
  validateMcpConfig,
} from '../../api/mcp-config';
import { Button } from '../../components/ui/Button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';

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
  const [jsonModalOpen, setJsonModalOpen] = useState(false);
  const [importModalOpen, setImportModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [form, setForm] = useState<JsonForm>({ ...EMPTY_FORM });
  const [importForm, setImportForm] = useState<ImportForm>({ ...EMPTY_IMPORT_FORM });
  const [saving, setSaving] = useState(false);
  const [validationMessage, setValidationMessage] = useState<string>('');

  const fetchList = async () => {
    setConfigs(await listMcpConfigs());
  };

  useEffect(() => {
    fetchList();
  }, []);

  const openCreate = () => {
    setEditingId(null);
    setForm({ ...EMPTY_FORM });
    setValidationMessage('');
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
    setJsonModalOpen(true);
  };

  const handleSaveJson = async () => {
    if (!form.name.trim()) {
      alert('请输入配置名称');
      return;
    }
    setSaving(true);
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
    } finally {
      setSaving(false);
    }
  };

  const handleValidate = async () => {
    const result = await validateMcpConfig(form.configJson);
    setValidationMessage(result.valid ? `校验通过，检测到 ${result.serverCount} 个 MCP server` : result.message || '校验失败');
  };

  const handleImport = async () => {
    if (!importForm.name.trim() || !importForm.path.trim()) {
      alert('请输入名称和导入路径');
      return;
    }
    setSaving(true);
    try {
      await importMcpConfig({
        name: importForm.name.trim(),
        description: importForm.description.trim(),
        path: importForm.path.trim(),
      });
      setImportModalOpen(false);
      setImportForm({ ...EMPTY_IMPORT_FORM });
      await fetchList();
    } finally {
      setSaving(false);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个 MCP 配置吗？')) {
      return;
    }
    await deleteMcpConfig(id);
    await fetchList();
  };

  return (
    <div>
      <header style={headerStyle}>
        <div>
          <h1 style={titleStyle}>MCP 配置</h1>
          <p style={subtitleStyle}>维护可复用的工具服务配置，Agent 可以按需绑定多个 MCP 能力。</p>
        </div>
        <div style={{ display: 'flex', gap: 8 }}>
          <Button variant="secondary" onClick={() => setImportModalOpen(true)}>
            <FolderInput size={16} />
            文件夹导入
          </Button>
          <Button onClick={openCreate}>
            <Plus size={16} />
            JSON 配置
          </Button>
        </div>
      </header>

      {configs.length === 0 ? (
        <EmptyState text="暂无 MCP 配置" />
      ) : (
        <div style={gridStyle}>
          {configs.map((config) => (
            <Card key={config.id} style={cardStyle}>
              <div style={{ display: 'flex', justifyContent: 'space-between', gap: 12 }}>
                <div style={{ minWidth: 0 }}>
                  <h2 style={cardTitleStyle}>{config.name}</h2>
                  <p style={mutedStyle}>{config.description || '无描述'}</p>
                </div>
                <span style={config.sourceType === 'folder' ? folderBadgeStyle : jsonBadgeStyle}>
                  {config.sourceType === 'folder' ? 'Folder' : 'JSON'}
                </span>
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                <Tag>Server {config.serverCount}</Tag>
                <Tag>{config.enabled ? '已启用' : '已停用'}</Tag>
                {config.sourcePath && <Tag>{config.sourcePath}</Tag>}
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, marginTop: 'auto' }}>
                <Button variant="secondary" size="sm" onClick={() => openEdit(config)}>
                  <Pencil size={14} />
                  编辑
                </Button>
                <Button variant="danger" size="sm" onClick={() => handleDelete(config.id)}>
                  <Trash2 size={14} />
                  删除
                </Button>
              </div>
            </Card>
          ))}
        </div>
      )}

      <Modal open={jsonModalOpen} title={editingId ? '编辑 MCP 配置' : '新增 MCP 配置'} onClose={() => setJsonModalOpen(false)}>
        <div style={formStackStyle}>
          <Input label="名称" value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} />
          <Input label="描述" value={form.description} onChange={(event) => setForm({ ...form, description: event.target.value })} />
          <TextArea label="Tools JSON" value={form.configJson} minRows={10} onChange={(value) => setForm({ ...form, configJson: value })} />
          {validationMessage && (
            <div style={validationStyle}>
              <ShieldCheck size={16} />
              <span>{validationMessage}</span>
            </div>
          )}
          <div style={actionsStyle}>
            <Button variant="secondary" onClick={handleValidate}>
              <CheckCircle2 size={16} />
              校验
            </Button>
            <Button variant="secondary" onClick={() => setJsonModalOpen(false)}>
              取消
            </Button>
            <Button onClick={handleSaveJson} disabled={saving}>
              <FileJson size={16} />
              {saving ? '保存中...' : '保存'}
            </Button>
          </div>
        </div>
      </Modal>

      <Modal open={importModalOpen} title="从文件夹导入 MCP" onClose={() => setImportModalOpen(false)}>
        <div style={formStackStyle}>
          <Input label="名称" value={importForm.name} onChange={(event) => setImportForm({ ...importForm, name: event.target.value })} />
          <Input label="描述" value={importForm.description} onChange={(event) => setImportForm({ ...importForm, description: event.target.value })} />
          <Input label="文件夹路径" value={importForm.path} onChange={(event) => setImportForm({ ...importForm, path: event.target.value })} placeholder="相对 MCP 根目录，例如 finance-tools" />
          <div style={actionsStyle}>
            <Button variant="secondary" onClick={() => setImportModalOpen(false)}>
              取消
            </Button>
            <Button onClick={handleImport} disabled={saving}>
              <FolderInput size={16} />
              {saving ? '导入中...' : '导入'}
            </Button>
          </div>
        </div>
      </Modal>
    </div>
  );
}

function TextArea({ label, value, minRows, onChange }: { label: string; value: string; minRows: number; onChange: (value: string) => void }) {
  return (
    <label style={fieldStyle}>
      <span style={labelStyle}>{label}</span>
      <textarea value={value} rows={minRows} onChange={(event) => onChange(event.target.value)} style={textareaStyle} />
    </label>
  );
}

function Tag({ children }: { children: ReactNode }) {
  return <span style={tagStyle}>{children}</span>;
}

function EmptyState({ text }: { text: string }) {
  return <div style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>{text}</div>;
}

const headerStyle = { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 16, marginBottom: 24 } satisfies CSSProperties;
const titleStyle = { fontSize: 22, fontWeight: 700 } satisfies CSSProperties;
const subtitleStyle = { marginTop: 4, fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const gridStyle = { display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(300px, 1fr))', gap: 16 } satisfies CSSProperties;
const cardStyle = { display: 'flex', flexDirection: 'column', gap: 14, minHeight: 184 } satisfies CSSProperties;
const cardTitleStyle = { fontSize: 16, fontWeight: 700, wordBreak: 'break-word' } satisfies CSSProperties;
const mutedStyle = { marginTop: 6, color: 'var(--color-text-secondary)', fontSize: 13 } satisfies CSSProperties;
const jsonBadgeStyle = { flexShrink: 0, height: 22, padding: '2px 8px', borderRadius: 4, background: '#edf7ff', color: '#0369a1', fontSize: 11, fontWeight: 700 } satisfies CSSProperties;
const folderBadgeStyle = { ...jsonBadgeStyle, background: '#fff7ed', color: '#c2410c' } satisfies CSSProperties;
const formStackStyle = { display: 'flex', flexDirection: 'column', gap: 14 } satisfies CSSProperties;
const fieldStyle = { display: 'flex', flexDirection: 'column', gap: 4 } satisfies CSSProperties;
const labelStyle = { fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const textareaStyle = { width: '100%', resize: 'vertical', padding: '8px 12px', border: '1px solid var(--color-border)', borderRadius: 'var(--radius)', outline: 'none', background: 'var(--color-surface)', fontFamily: 'monospace', fontSize: 13 } satisfies CSSProperties;
const actionsStyle = { display: 'flex', justifyContent: 'flex-end', flexWrap: 'wrap', gap: 8, marginTop: 8 } satisfies CSSProperties;
const validationStyle = { display: 'flex', alignItems: 'center', gap: 8, padding: '10px 12px', borderRadius: 4, background: '#e8f5e9', color: 'var(--color-success)', fontSize: 13 } satisfies CSSProperties;
const tagStyle = { maxWidth: '100%', borderRadius: 4, background: '#f0f0f0', color: 'var(--color-text-secondary)', padding: '2px 8px', fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
