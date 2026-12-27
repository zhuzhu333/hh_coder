'use client';

import { useCallback, useEffect, useState, type ReactNode } from 'react';
import {
  AlertCircle,
  Boxes,
  FileText,
  FolderInput,
  RefreshCw,
  ScrollText,
  ServerCog,
  TerminalSquare,
  Trash2,
} from 'lucide-react';
import { apiErrorMessage } from '@/api/client';
import {
  deleteSkillPackage,
  importSkillPackage,
  listSkillPackages,
  refreshSkillPackage,
  type SkillPackageVO,
} from '@/api/skill-package';
import { Button } from '@/components/ui/Button';
import { Input } from '@/components/ui/Input';
import { Modal } from '@/components/ui/Modal';

export default function SkillPackagesPage() {
  const [skills, setSkills] = useState<SkillPackageVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [pageError, setPageError] = useState<string | null>(null);

  const [modalOpen, setModalOpen] = useState(false);
  const [path, setPath] = useState('');
  const [saving, setSaving] = useState(false);
  const [importError, setImportError] = useState<string | null>(null);
  const [refreshingId, setRefreshingId] = useState<string | null>(null);

  const fetchList = useCallback(async () => {
    setLoading(true);
    setLoadError(null);
    try {
      const list = await listSkillPackages();
      setSkills(Array.isArray(list) ? list : []);
    } catch (error) {
      setLoadError(apiErrorMessage(error, 'Skill 列表加载失败，请稍后重试'));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void fetchList();
  }, [fetchList]);

  const openImport = () => {
    setImportError(null);
    setModalOpen(true);
  };

  const handleImport = async () => {
    if (!path.trim()) {
      setImportError('请输入 Skill 文件夹路径。');
      return;
    }
    setSaving(true);
    setImportError(null);
    try {
      await importSkillPackage(path.trim());
      setPath('');
      setModalOpen(false);
      await fetchList();
    } catch (error) {
      setImportError(apiErrorMessage(error, '导入失败，请检查路径与 SKILL.md 是否存在'));
    } finally {
      setSaving(false);
    }
  };

  const handleRefresh = async (id: string) => {
    setRefreshingId(id);
    setPageError(null);
    try {
      await refreshSkillPackage(id);
      await fetchList();
    } catch (error) {
      setPageError(apiErrorMessage(error, '刷新 Skill 失败，请稍后重试'));
    } finally {
      setRefreshingId(null);
    }
  };

  const handleDelete = async (id: string) => {
    if (!confirm('确定删除这个 Skill 包吗？')) {
      return;
    }
    setPageError(null);
    try {
      await deleteSkillPackage(id);
      await fetchList();
    } catch (error) {
      setPageError(apiErrorMessage(error, '删除失败，请稍后重试'));
    }
  };

  return (
    <div className="page">
      <header className="page-header">
        <div>
          <h1 className="page-title">Skill 中心</h1>
          <p className="page-subtitle">以文件夹导入复杂 Skill，支持脚本、参考资料和 Skill 自带 MCP 配置。</p>
        </div>
        <div className="page-actions">
          <Button variant="secondary" onClick={() => void fetchList()} loading={loading} aria-label="刷新 Skill 列表">
            <RefreshCw size={15} />
            刷新
          </Button>
          <Button onClick={openImport}>
            <FolderInput size={16} />
            导入 Skill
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

      {loading && skills.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="spinner" aria-hidden="true" />
          <p className="empty-desc">正在加载 Skill 包…</p>
        </div>
      ) : skills.length === 0 && !loadError ? (
        <div className="empty-state">
          <span className="empty-icon" aria-hidden="true">
            <Boxes size={22} />
          </span>
          <h3 className="empty-title">暂无 Skill 包</h3>
          <p className="empty-desc">点击「导入 Skill」，填写 Skill 根目录下的文件夹名称，即可导入脚本、参考资料与 Skill 自带 MCP。</p>
          <Button onClick={openImport}>
            <FolderInput size={15} />
            导入 Skill
          </Button>
        </div>
      ) : (
        <div className="card-grid">
          {skills.map((skill) => (
            <article className="card mgmt-card" key={skill.id}>
              <div className="mgmt-card-head">
                <div className="mgmt-card-title-wrap">
                  <div className="mgmt-title-row">
                    <span className="icon-tile" aria-hidden="true">
                      <Boxes size={18} />
                    </span>
                    <h2 className="mgmt-title">{skill.name}</h2>
                  </div>
                </div>
                <span className={skill.enabled ? 'badge badge-success' : 'badge badge-idle'}>
                  {skill.enabled ? '已启用' : '已停用'}
                </span>
              </div>
              <p className="mgmt-desc">{skill.description || '无描述'}</p>
              <p className="mgmt-url" title={skill.packagePath}>
                {skill.packagePath}
              </p>
              <div className="tag-row">
                {skill.hasScripts ? (
                  <Tag icon={<TerminalSquare size={13} />}>scripts</Tag>
                ) : null}
                {skill.hasReferences ? (
                  <Tag icon={<ScrollText size={13} />}>references</Tag>
                ) : null}
                {skill.hasMcp ? (
                  <Tag icon={<ServerCog size={13} />}>MCP {skill.mcpServerCount}</Tag>
                ) : null}
                <Tag icon={<FileText size={13} />}>{skill.entryFile || 'SKILL.md'}</Tag>
              </div>
              <div className="mgmt-actions">
                <Button
                  variant="secondary"
                  size="sm"
                  onClick={() => void handleRefresh(skill.id)}
                  disabled={refreshingId === skill.id}
                >
                  <RefreshCw size={14} className={refreshingId === skill.id ? 'spin' : undefined} />
                  {refreshingId === skill.id ? '刷新中...' : '刷新'}
                </Button>
                <Button variant="danger" size="sm" onClick={() => void handleDelete(skill.id)}>
                  <Trash2 size={14} />
                  删除
                </Button>
              </div>
            </article>
          ))}
        </div>
      )}

      <Modal open={modalOpen} title="导入 Skill 文件夹" onClose={() => setModalOpen(false)}>
        <div className="form-stack">
          {importError ? (
            <div className="banner banner-error" role="alert">
              <AlertCircle size={16} aria-hidden="true" />
              <span className="banner-text">{importError}</span>
            </div>
          ) : null}
          <Input
            label="文件夹路径"
            value={path}
            onChange={(event) => setPath(event.target.value)}
            placeholder="相对 Skill 根目录，例如 finance-analysis"
          />
          <p className="field-hint">目录中必须包含 SKILL.md，可选 scripts/、references/、tools.json 或 mcp/tools.json。</p>
          <div className="actions-row">
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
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

function Tag({ children, icon }: { children: ReactNode; icon?: ReactNode }) {
  return (
    <span className="tag">
      {icon}
      {children}
    </span>
  );
}
