import { Download, FileText, StickyNote } from 'lucide-react';
import { useState } from 'react';
import { downloadWorkspaceFileUrl, readWorkspaceFile, saveFileNote, type WorkspaceFileVO } from '../../api/workspace';
import { Modal } from '../../components/ui/Modal';
import { useFileTree } from '../../hooks/useFileTree';

interface WorkspacePanelProps {
  roomId?: string;
}

export default function WorkspacePanel({ roomId }: WorkspacePanelProps) {
  const { files, loading, refresh } = useFileTree(roomId);
  const [preview, setPreview] = useState<{ path: string; content: string } | null>(null);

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
    <aside style={{ width: 280, flexShrink: 0, borderLeft: '1px solid var(--color-border)', paddingLeft: 12 }}>
      <h2 style={{ marginBottom: 12, fontSize: 15, fontWeight: 600 }}>工作目录</h2>
      {!roomId ? (
        <div style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>未选择聊天室</div>
      ) : loading ? (
        <div style={{ color: 'var(--color-text-muted)', fontSize: 13 }}>加载中...</div>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
          {files.map((file) => (
            <FileRow key={file.path} file={file} roomId={roomId} onPreview={openPreview} onNote={note} />
          ))}
        </div>
      )}

      <Modal open={Boolean(preview)} title={preview?.path ?? '预览'} onClose={() => setPreview(null)}>
        <pre
          style={{
            maxHeight: '60vh',
            overflow: 'auto',
            whiteSpace: 'pre-wrap',
            wordBreak: 'break-word',
            fontSize: 13,
            background: '#f7f7f5',
            border: '1px solid var(--color-border)',
            borderRadius: 'var(--radius)',
            padding: 12,
          }}
        >
          {preview?.content}
        </pre>
      </Modal>
    </aside>
  );
}

function FileRow({
  file,
  roomId,
  onPreview,
  onNote,
}: {
  file: WorkspaceFileVO;
  roomId: string;
  onPreview: (file: WorkspaceFileVO) => void;
  onNote: (file: WorkspaceFileVO) => void;
}) {
  return (
    <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
      <button type="button" title={file.path} onClick={() => onPreview(file)} style={fileButtonStyle}>
        <FileText size={14} />
        <span style={{ minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{file.name}</span>
      </button>
      {!file.directory && (
        <a href={downloadWorkspaceFileUrl(roomId, file.path)} title="下载" style={iconLinkStyle}>
          <Download size={14} />
        </a>
      )}
      <button type="button" title="备注" onClick={() => onNote(file)} style={iconButtonStyle}>
        <StickyNote size={14} />
      </button>
    </div>
  );
}

const fileButtonStyle = {
  flex: 1,
  minWidth: 0,
  display: 'inline-flex',
  alignItems: 'center',
  gap: 6,
  padding: '6px 8px',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  cursor: 'pointer',
  color: 'var(--color-text-secondary)',
};

const iconButtonStyle = {
  width: 28,
  height: 28,
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  color: 'var(--color-text-secondary)',
  cursor: 'pointer',
};

const iconLinkStyle = {
  ...iconButtonStyle,
  textDecoration: 'none',
};
