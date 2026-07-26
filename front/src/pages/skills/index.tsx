import type { CSSProperties, ReactNode } from 'react';
import { Boxes, FileText, FolderInput, RefreshCw, ScrollText, ServerCog, TerminalSquare, Trash2 } from 'lucide-react';
import { useEffect, useState } from 'react';
import {
  deleteSkillPackage,
  importSkillPackage,
  listSkillPackages,
  refreshSkillPackage,
  type SkillPackageVO,
} from '../../api/skill-package';
import { Button } from '../../components/ui/Button';
import { Card } from '../../components/ui/Card';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';

export default function SkillPackagesPage() {
  const [skills, setSkills] = useState<SkillPackageVO[]>([]);
  const [modalOpen, setModalOpen] = useState(false);
  const [path, setPath] = useState('');
  const [saving, setSaving] = useState(false);
  const [refreshingId, setRefreshingId] = useState<string | null>(null);

  const fetchList = async () => {
    setSkills(await listSkillPackages());
  };

  useEffect(() => {
    fetchList();
  }, []);

  const handleImport = async () => {
    if (!path.trim()) {
      alert('请输入 Skill 文件夹路径');
      return;
    }
    setSaving(true);
    try {
      await importSkillPackage(path.trim());
      setPath('');
      setModalOpen(false);
      await fetchList();
    } finally {
      setSaving(false);
    }
  };

  const handleRefresh = async (id: string) => {
    setRefreshingId(id);
    try {
      await refreshSkillPackage(id);
      await fetchList();
    } finally {
      setRefreshingId(null);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个 Skill 包吗？')) {
      return;
    }
    await deleteSkillPackage(id);
    await fetchList();
  };

  return (
    <div>
      <header style={headerStyle}>
        <div>
          <h1 style={titleStyle}>Skill 中心</h1>
          <p style={subtitleStyle}>以文件夹导入复杂 Skill，支持脚本、参考资料和 Skill 自带 MCP 配置。</p>
        </div>
        <Button onClick={() => setModalOpen(true)}>
          <FolderInput size={16} />
          导入 Skill
        </Button>
      </header>

      {skills.length === 0 ? (
        <EmptyState text="暂无 Skill 包" />
      ) : (
        <div style={gridStyle}>
          {skills.map((skill) => (
            <Card key={skill.id} style={cardStyle}>
              <div style={{ display: 'flex', gap: 12 }}>
                <div style={iconTileStyle}>
                  <Boxes size={20} />
                </div>
                <div style={{ minWidth: 0, flex: 1 }}>
                  <h2 style={cardTitleStyle}>{skill.name}</h2>
                  <p style={mutedStyle}>{skill.description || '无描述'}</p>
                  <p title={skill.packagePath} style={pathStyle}>
                    {skill.packagePath}
                  </p>
                </div>
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                {skill.hasScripts && (
                  <Tag icon={<TerminalSquare size={13} />}>scripts</Tag>
                )}
                {skill.hasReferences && (
                  <Tag icon={<ScrollText size={13} />}>references</Tag>
                )}
                {skill.hasMcp && (
                  <Tag icon={<ServerCog size={13} />}>MCP {skill.mcpServerCount}</Tag>
                )}
                <Tag icon={<FileText size={13} />}>{skill.entryFile || 'SKILL.md'}</Tag>
                <Tag>{skill.enabled ? '已启用' : '已停用'}</Tag>
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8, marginTop: 'auto' }}>
                <Button variant="secondary" size="sm" onClick={() => handleRefresh(skill.id)} disabled={refreshingId === skill.id}>
                  <RefreshCw size={14} />
                  {refreshingId === skill.id ? '刷新中...' : '刷新'}
                </Button>
                <Button variant="danger" size="sm" onClick={() => handleDelete(skill.id)}>
                  <Trash2 size={14} />
                  删除
                </Button>
              </div>
            </Card>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title="导入 Skill 文件夹" onClose={() => setModalOpen(false)}>
        <div style={formStackStyle}>
          <Input label="文件夹路径" value={path} onChange={(event) => setPath(event.target.value)} placeholder="相对 Skill 根目录，例如 finance-analysis" />
          <p style={helpStyle}>目录中必须包含 SKILL.md，可选 scripts/、references/、tools.json 或 mcp/tools.json。</p>
          <div style={actionsStyle}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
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

function Tag({ children, icon }: { children: ReactNode; icon?: ReactNode }) {
  return (
    <span style={tagStyle}>
      {icon}
      {children}
    </span>
  );
}

function EmptyState({ text }: { text: string }) {
  return <div style={{ color: 'var(--color-text-muted)', textAlign: 'center', marginTop: 80 }}>{text}</div>;
}

const headerStyle = { display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 16, marginBottom: 24 } satisfies CSSProperties;
const titleStyle = { fontSize: 22, fontWeight: 700 } satisfies CSSProperties;
const subtitleStyle = { marginTop: 4, fontSize: 13, color: 'var(--color-text-secondary)' } satisfies CSSProperties;
const gridStyle = { display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(300px, 1fr))', gap: 16 } satisfies CSSProperties;
const cardStyle = { display: 'flex', flexDirection: 'column', gap: 14, minHeight: 210 } satisfies CSSProperties;
const iconTileStyle = { flex: '0 0 42px', width: 42, height: 42, display: 'grid', placeItems: 'center', borderRadius: 8, background: '#eef8f6', color: '#0f766e' } satisfies CSSProperties;
const cardTitleStyle = { fontSize: 16, fontWeight: 700, wordBreak: 'break-word' } satisfies CSSProperties;
const mutedStyle = { marginTop: 6, color: 'var(--color-text-secondary)', fontSize: 13 } satisfies CSSProperties;
const pathStyle = { marginTop: 8, color: 'var(--color-text-muted)', fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
const tagStyle = { display: 'inline-flex', alignItems: 'center', gap: 4, maxWidth: '100%', borderRadius: 4, background: '#f0f0f0', color: 'var(--color-text-secondary)', padding: '2px 8px', fontSize: 12, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' } satisfies CSSProperties;
const formStackStyle = { display: 'flex', flexDirection: 'column', gap: 14 } satisfies CSSProperties;
const helpStyle = { color: 'var(--color-text-muted)', fontSize: 13 } satisfies CSSProperties;
const actionsStyle = { display: 'flex', justifyContent: 'flex-end', gap: 8, marginTop: 8 } satisfies CSSProperties;
