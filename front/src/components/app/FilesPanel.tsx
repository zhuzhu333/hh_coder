'use client';

import { useMemo, useState } from 'react';
import {
  ChevronDown,
  ChevronRight,
  Download,
  FileCode2,
  FileText,
  Folder,
  FolderOpen,
  Loader2,
  RefreshCw,
  Save,
} from 'lucide-react';
import type { WorkspaceFileVO } from '@/api/app';
import { downloadAppFileUrl } from '@/api/app';

interface FilesPanelProps {
  appId: string;
  files: WorkspaceFileVO[];
  loading: boolean;
  error: string | null;
  selectedPath: string | null;
  content: string | null;
  contentLoading: boolean;
  contentError: string | null;
  note: string;
  noteSaving: boolean;
  noteMessage: string | null;
  noteError: string | null;
  onSelectFile: (file: WorkspaceFileVO) => void;
  onRefresh: () => void;
  onNoteChange: (value: string) => void;
  onSaveNote: () => void;
}

function sortFiles(nodes: WorkspaceFileVO[]): WorkspaceFileVO[] {
  return [...nodes].sort((a, b) => {
    if (a.directory !== b.directory) {
      return a.directory ? -1 : 1;
    }
    return a.name.localeCompare(b.name, 'zh-CN');
  });
}

interface TreeNodeProps {
  node: WorkspaceFileVO;
  depth: number;
  collapsed: Set<string>;
  selectedPath: string | null;
  onToggleDir: (path: string) => void;
  onSelectFile: (file: WorkspaceFileVO) => void;
}

function TreeNode({ node, depth, collapsed, selectedPath, onToggleDir, onSelectFile }: TreeNodeProps) {
  const indent = { paddingLeft: 8 + depth * 14 };
  if (node.directory) {
    const isCollapsed = collapsed.has(node.path);
    const children = sortFiles(node.children ?? []);
    return (
      <div className="file-node">
        <button
          type="button"
          className="file-row file-dir"
          style={indent}
          data-testid="file-tree-dir"
          data-path={node.path}
          aria-expanded={!isCollapsed}
          onClick={() => onToggleDir(node.path)}
        >
          {isCollapsed ? <ChevronRight size={13} aria-hidden="true" /> : <ChevronDown size={13} aria-hidden="true" />}
          {isCollapsed ? (
            <Folder size={14} className="file-icon" aria-hidden="true" />
          ) : (
            <FolderOpen size={14} className="file-icon" aria-hidden="true" />
          )}
          <span className="file-name">{node.name}</span>
        </button>
        {!isCollapsed
          ? children.map((child) => (
              <TreeNode
                key={child.path || `${node.path}/${child.name}`}
                node={child}
                depth={depth + 1}
                collapsed={collapsed}
                selectedPath={selectedPath}
                onToggleDir={onToggleDir}
                onSelectFile={onSelectFile}
              />
            ))
          : null}
      </div>
    );
  }
  const isSelected = selectedPath === node.path;
  const isCode = /\.(tsx?|jsx?|css|json|html|md|mjs|cjs|yml|yaml)$/i.test(node.name);
  return (
    <button
      type="button"
      className={`file-row file-item${isSelected ? ' is-selected' : ''}`}
      style={indent}
      data-testid="file-tree-item"
      data-path={node.path}
      title={node.path}
      aria-current={isSelected ? 'true' : undefined}
      onClick={() => onSelectFile(node)}
    >
      {isCode ? (
        <FileCode2 size={14} className="file-icon" aria-hidden="true" />
      ) : (
        <FileText size={14} className="file-icon" aria-hidden="true" />
      )}
      <span className="file-name">{node.name}</span>
    </button>
  );
}

/** Application files: source tree, read-only text preview and optional note. */
export function FilesPanel({
  appId,
  files,
  loading,
  error,
  selectedPath,
  content,
  contentLoading,
  contentError,
  note,
  noteSaving,
  noteMessage,
  noteError,
  onSelectFile,
  onRefresh,
  onNoteChange,
  onSaveNote,
}: FilesPanelProps) {
  const [collapsed, setCollapsed] = useState<Set<string>>(() => new Set());
  const sorted = useMemo(() => sortFiles(files), [files]);
  const tree = useMemo(() => {
    const walk = (nodes: WorkspaceFileVO[]): WorkspaceFileVO[] =>
      nodes.map((node) => (node.directory ? { ...node, children: walk(node.children ?? []) } : node));
    return walk(sorted);
  }, [sorted]);

  const toggleDir = (path: string) => {
    setCollapsed((prev) => {
      const next = new Set(prev);
      if (next.has(path)) {
        next.delete(path);
      } else {
        next.add(path);
      }
      return next;
    });
  };

  return (
    <div className="panel-body">
      <div className="panel-body-head">
        <div>
          <h3 className="panel-subtitle">应用文件</h3>
          <p className="panel-desc">应用根目录下的源码文件（已隐藏 node_modules、.vite、dist 等内部目录）。</p>
        </div>
        <button
          type="button"
          className="icon-btn"
          onClick={onRefresh}
          aria-label="刷新应用文件"
          title="刷新应用文件"
          disabled={loading}
        >
          <RefreshCw size={15} className={loading ? 'spin' : undefined} aria-hidden="true" />
        </button>
      </div>

      {error ? (
        <div className="banner banner-error" role="alert">
          <span className="banner-text">{error}</span>
          <button type="button" className="btn btn-secondary btn-sm" onClick={onRefresh}>
            重新加载
          </button>
        </div>
      ) : null}

      {loading && tree.length === 0 ? (
        <div className="panel-empty">
          <Loader2 size={15} className="spin" aria-hidden="true" /> 正在加载文件列表…
        </div>
      ) : tree.length === 0 && !error ? (
        <div className="panel-empty">应用目录中暂无可显示的文件。</div>
      ) : tree.length > 0 ? (
        <div className="file-tree" data-testid="file-tree" role="tree" aria-label="应用文件树">
          {tree.map((node) => (
            <TreeNode
              key={node.path || node.name}
              node={node}
              depth={0}
              collapsed={collapsed}
              selectedPath={selectedPath}
              onToggleDir={toggleDir}
              onSelectFile={onSelectFile}
            />
          ))}
        </div>
      ) : null}

      {selectedPath ? (
        <div className="file-preview-wrap">
          <div className="file-preview-head">
            <span className="file-preview-path" title={selectedPath}>
              {selectedPath}
            </span>
            <a
              className="btn btn-ghost btn-sm"
              href={downloadAppFileUrl(appId, selectedPath)}
              target="_blank"
              rel="noreferrer"
              title="下载文件"
            >
              <Download size={13} aria-hidden="true" />
              下载
            </a>
          </div>
          <div className="file-note-row">
            <input
              className="input input-sm"
              value={note}
              onChange={(event) => onNoteChange(event.target.value)}
              placeholder="为这个文件添加备注（可选）"
              aria-label="文件备注"
              data-testid="file-note-input"
              maxLength={500}
            />
            <button
              type="button"
              className="btn btn-secondary btn-sm"
              onClick={onSaveNote}
              disabled={noteSaving}
              data-testid="file-note-save"
            >
              {noteSaving ? <Loader2 size={13} className="spin" aria-hidden="true" /> : <Save size={13} aria-hidden="true" />}
              {noteSaving ? '保存中…' : '保存备注'}
            </button>
          </div>
          {noteMessage ? (
            <p className="file-note-msg file-note-ok" role="status">
              {noteMessage}
            </p>
          ) : null}
          {noteError ? (
            <p className="file-note-msg file-note-err" role="alert">
              {noteError}
            </p>
          ) : null}
          <div className="file-preview" data-testid="file-preview" data-path={selectedPath}>
            {contentLoading ? (
              <div className="panel-empty">
                <Loader2 size={15} className="spin" aria-hidden="true" /> 正在读取文件内容…
              </div>
            ) : contentError ? (
              <div className="panel-empty file-preview-error" role="alert">
                {contentError}
              </div>
            ) : (
              <pre className="code-block">{content ?? ''}</pre>
            )}
          </div>
        </div>
      ) : (
        <div className="panel-empty">选择上方文件查看内容。</div>
      )}
    </div>
  );
}
