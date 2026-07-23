import { Plus, Trash2, Users } from 'lucide-react';
import { useState } from 'react';
import { NavLink } from 'react-router-dom';
import type { AgentVO } from '../../api/agent';
import type { ChatRoomVO } from '../../api/chat-room';
import { Button } from '../../components/ui/Button';
import { Input } from '../../components/ui/Input';
import { Modal } from '../../components/ui/Modal';

interface RoomListProps {
  rooms: ChatRoomVO[];
  currentRoomId?: string;
  agents: AgentVO[];
  onCreate(title: string, agentIds: string[]): Promise<void>;
  onUpdateAgents(roomId: string, agentIds: string[]): Promise<void>;
  onDelete(roomId: string): Promise<void>;
}

export default function RoomList({ rooms, currentRoomId, agents, onCreate, onUpdateAgents, onDelete }: RoomListProps) {
  const [modalOpen, setModalOpen] = useState(false);
  const [editingRoom, setEditingRoom] = useState<ChatRoomVO | null>(null);
  const [title, setTitle] = useState('');
  const [selected, setSelected] = useState<string[]>([]);

  const openCreate = () => {
    setEditingRoom(null);
    setTitle('');
    setSelected([]);
    setModalOpen(true);
  };

  const openAgents = (room: ChatRoomVO) => {
    setEditingRoom(room);
    setTitle(room.title);
    setSelected(room.agentIds);
    setModalOpen(true);
  };

  const toggle = (id: string) => {
    setSelected((prev) => (prev.includes(id) ? prev.filter((item) => item !== id) : [...prev, id]));
  };

  const save = async () => {
    if (editingRoom) {
      await onUpdateAgents(editingRoom.id, selected);
    } else if (title.trim()) {
      await onCreate(title.trim(), selected);
    }
    setModalOpen(false);
  };

  return (
    <aside
      style={{
        width: 220,
        flexShrink: 0,
        borderRight: '1px solid var(--color-border)',
        paddingRight: 12,
        minHeight: 0,
        overflow: 'hidden',
        display: 'flex',
        flexDirection: 'column',
      }}
    >
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 12 }}>
        <h2 style={{ fontSize: 15, fontWeight: 600 }}>聊天室</h2>
        <button type="button" title="新建聊天室" onClick={openCreate} style={iconButtonStyle}>
          <Plus size={16} />
        </button>
      </div>
      <nav style={{ display: 'flex', flexDirection: 'column', gap: 4, minHeight: 0, overflow: 'auto' }}>
        {rooms.map((room) => (
          <div key={room.id} style={{ display: 'flex', alignItems: 'center', gap: 4 }}>
            <NavLink
              to={`/console/chat/${room.id}`}
              style={{
                flex: 1,
                minWidth: 0,
                padding: '8px 10px',
                borderRadius: 4,
                background: room.id === currentRoomId ? '#eeeeec' : 'transparent',
                textDecoration: 'none',
                fontSize: 13,
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                whiteSpace: 'nowrap',
              }}
            >
              {room.title}
            </NavLink>
            <button type="button" title="调整 Agent" onClick={() => openAgents(room)} style={smallIconButtonStyle}>
              <Users size={14} />
            </button>
            <button type="button" title="删除聊天室" onClick={() => onDelete(room.id)} style={dangerIconButtonStyle}>
              <Trash2 size={14} />
            </button>
          </div>
        ))}
      </nav>

      <Modal open={modalOpen} title={editingRoom ? '调整 Agent' : '新建聊天室'} onClose={() => setModalOpen(false)}>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          {!editingRoom && <Input label="标题" value={title} onChange={(event) => setTitle(event.target.value)} />}
          <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
            <span style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>Agent</span>
            {agents.map((agent) => (
              <label key={agent.id} style={{ display: 'flex', alignItems: 'center', gap: 8, fontSize: 14 }}>
                <input type="checkbox" checked={selected.includes(agent.id)} onChange={() => toggle(agent.id)} />
                {agent.name}
              </label>
            ))}
          </div>
          <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 8 }}>
            <Button variant="secondary" onClick={() => setModalOpen(false)}>
              取消
            </Button>
            <Button onClick={save} disabled={!editingRoom && !title.trim()}>
              保存
            </Button>
          </div>
        </div>
      </Modal>
    </aside>
  );
}

const iconButtonStyle = {
  width: 32,
  height: 32,
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  cursor: 'pointer',
};

const smallIconButtonStyle = { ...iconButtonStyle, width: 28, height: 28 };

const dangerIconButtonStyle = {
  ...smallIconButtonStyle,
  color: 'var(--color-danger)',
};
