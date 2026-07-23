import { ChevronDown, Download, FileText, Folder, FolderOpen, Plus, StickyNote } from 'lucide-react';
import { useEffect, useState, type CSSProperties } from 'react';
import { downloadWorkspaceFileUrl, readWorkspaceFile, saveFileNote, type WorkspaceFileVO } from '../../api/workspace';
import { Modal } from '../../components/ui/Modal';
import { useFileTree } from '../../hooks/useFileTree';

interface WorkspacePanelProps {
  roomId?: string;
}

export default function WorkspacePanel({ roomId }: WorkspacePanelProps) {
  const { files, loading, refresh } = useFileTree(roomId);
  const [preview, setPreview] = useState<{ path: string; content: string } | null>(null);
  const [expandedPaths, setExpandedPaths] = useState<Set<string>>(new Set());

  useEffect(() => {
    setExpandedPaths((prev) => {
      const next = new Set(prev);
      let changed = false;
      files.forEach((file) => {
        if (file.directory && file.name === 'output' && !next.has(file.path)) {
          next.add(file.path);
          changed = true;
        }
      });
      return changed ? next : prev;
    });
  }, [files]);

  const toggle = (path: string) => {
    setExpandedPaths((prev) => {
      const next = new Set(prev);
      if (next.has(path)) {
        next.delete(path);
      } else {
        next.add(path);
      }
      return next;
    });
  };

  const openPreview = async (file: WorkspaceFileVO) => {
    if (!roomId || file.directory) {
      return;
    }
    setPreview({ path: file.path, content: await readWorkspaceFile(roomId, file.path) });
  };

  const note = async (file: WorkspaceFileVO) => {
    if (!roomId) return;
    const value = prompt('备注', file.note ?? '');
    if (value == null) return;
    await saveFileNote(roomId, file.path, value);
    await refresh();
  };

  return (
    <aside style={panelStyle}>
      <h2 style={{ marginBottom: 12, fontSize: 15, fontWeight: 600 }}>工作目录</h2>
      {!roomId ? (
        <div style={emptyStyle}>未选择聊天室</div>
      ) : loading ? (
        <div style={emptyStyle}>加载中...</div>
      ) : (
        <div style={treeStyle}>
          {files.map((file) => (
            <FileRow
              key={file.path}
              file={file}
              roomId={roomId}
              depth={0}
              expandedPaths={expandedPaths}
              onToggle={toggle}
              onPreview={openPreview}
              onNote={note}
            />
          ))}
        </div>
      )}

      <Modal open={Boolean(preview)} title={preview?.path ?? '预览'} onClose={() => setPreview(null)}>
        <pre style={previewStyle}>{preview?.content}</pre>
      </Modal>
    </aside>
  );
}

function FileRow({
  file,
  roomId,
  depth,
  expandedPaths,
  onToggle,
  onPreview,
  onNote,
}: {
  file: WorkspaceFileVO;
  roomId: string;
  depth: number;
  expandedPaths: Set<string>;
  onToggle: (path: string) => void;
  onPreview: (file: WorkspaceFileVO) => void;
  onNote: (file: WorkspaceFileVO) => void;
}) {
  const isExpanded = expandedPaths.has(file.path);
  const hasChildren = Boolean(file.children?.length);
  const icon = file.directory ? (
    isExpanded ? (
      <FolderOpen size={14} />
    ) : (
      <Folder size={14} />
    )
  ) : (
    <FileText size={14} />
  );

  const handlePrimaryClick = () => {
    if (file.directory) {
      onToggle(file.path);
      return;
    }
    onPreview(file);
  };

  return (
    <div>
      <div style={{ ...rowStyle, paddingLeft: depth * 14 }}>
        <button type="button" title={file.path} onClick={handlePrimaryClick} style={fileButtonStyle}>
          {icon}
          <span style={fileNameStyle}>{file.name}</span>
        </button>
        {!file.directory && (
          <a href={downloadWorkspaceFileUrl(roomId, file.path)} title="下载" style={iconLinkStyle}>
            <Download size={14} />
          </a>
        )}
        <button type="button" title="备注" onClick={() => onNote(file)} style={iconButtonStyle}>
          <StickyNote size={14} />
        </button>
        {file.directory && (
          <button
            type="button"
            title={isExpanded ? '收起' : '展开'}
            onClick={() => onToggle(file.path)}
            disabled={!hasChildren}
            style={{ ...iconButtonStyle, opacity: hasChildren ? 1 : 0.45 }}
          >
            {isExpanded ? <ChevronDown size={14} /> : <Plus size={14} />}
          </button>
        )}
      </div>
      {file.directory && isExpanded && hasChildren && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 3 }}>
          {file.children.map((child) => (
            <FileRow
              key={child.path}
              file={child}
              roomId={roomId}
              depth={depth + 1}
              expandedPaths={expandedPaths}
              onToggle={onToggle}
              onPreview={onPreview}
              onNote={onNote}
            />
          ))}
        </div>
      )}
    </div>
  );
}

const panelStyle: CSSProperties = {
  width: 280,
  flexShrink: 0,
  borderLeft: '1px solid var(--color-border)',
  paddingLeft: 12,
  minHeight: 0,
  overflow: 'hidden',
  display: 'flex',
  flexDirection: 'column',
};

const emptyStyle: CSSProperties = {
  color: 'var(--color-text-muted)',
  fontSize: 13,
};

const treeStyle: CSSProperties = {
  display: 'flex',
  flexDirection: 'column',
  gap: 3,
  minHeight: 0,
  overflow: 'auto',
};

const rowStyle: CSSProperties = {
  display: 'flex',
  alignItems: 'center',
  gap: 6,
  minHeight: 32,
};

const fileButtonStyle: CSSProperties = {
  flex: 1,
  minWidth: 0,
  height: 30,
  display: 'inline-flex',
  alignItems: 'center',
  gap: 6,
  padding: '0 8px',
  border: '1px solid transparent',
  borderRadius: 'var(--radius)',
  background: 'transparent',
  cursor: 'pointer',
  color: 'var(--color-text-secondary)',
};

const fileNameStyle: CSSProperties = {
  minWidth: 0,
  overflow: 'hidden',
  textOverflow: 'ellipsis',
  whiteSpace: 'nowrap',
};

const iconButtonStyle: CSSProperties = {
  width: 28,
  height: 28,
  flexShrink: 0,
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  color: 'var(--color-text-secondary)',
  cursor: 'pointer',
};

const iconLinkStyle: CSSProperties = {
  ...iconButtonStyle,
  textDecoration: 'none',
};

const previewStyle: CSSProperties = {
  maxHeight: '60vh',
  overflow: 'auto',
  whiteSpace: 'pre-wrap',
  wordBreak: 'break-word',
  fontSize: 13,
  background: '#f7f7f5',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  padding: 12,
};
