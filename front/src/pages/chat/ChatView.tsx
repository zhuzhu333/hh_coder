import { Send, Trash2 } from 'lucide-react';
import { useMemo, useState } from 'react';
import type { AgentVO } from '../../api/agent';
import type { ChatMessageVO, ChatRoomVO } from '../../api/chat-room';
import { Button } from '../../components/ui/Button';
import AgentPicker from './AgentPicker';
import MessageBubble from './MessageBubble';

interface ChatViewProps {
  room?: ChatRoomVO;
  agents: AgentVO[];
  messages: ChatMessageVO[];
  streaming: Record<string, string>;
  onSend(content: string, agentIds: string[]): Promise<void>;
  onClearMessages(): Promise<void>;
  onInterrupt(agentId: string, message: string): Promise<void>;
}

export default function ChatView({ room, agents, messages, streaming, onSend, onClearMessages, onInterrupt }: ChatViewProps) {
  const [content, setContent] = useState('');
  const [selected, setSelected] = useState<string[]>([]);
  const invitedAgents = useMemo(
    () => agents.filter((agent) => room?.agentIds.includes(agent.id)),
    [agents, room?.agentIds],
  );

  const send = async () => {
    if (!content.trim()) {
      return;
    }
    await onSend(content.trim(), selected);
    setContent('');
    setSelected([]);
  };

  if (!room) {
    return (
      <main style={{ flex: 1, display: 'flex', alignItems: 'center', justifyContent: 'center', color: 'var(--color-text-muted)' }}>
        选择或创建聊天室
      </main>
    );
  }

  return (
    <main style={{ flex: 1, minWidth: 0, display: 'flex', flexDirection: 'column' }}>
      <header style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, paddingBottom: 12, borderBottom: '1px solid var(--color-border)' }}>
        <h1 style={{ fontSize: 18, fontWeight: 600 }}>{room.title}</h1>
        <Button variant="secondary" size="sm" onClick={onClearMessages}>
          <Trash2 size={15} />
          清空
        </Button>
      </header>
      <section style={{ flex: 1, overflow: 'auto', padding: '16px 0' }}>
        {messages.map((message) => (
          <MessageBubble key={message.id} message={message} />
        ))}
        {Object.entries(streaming).map(([agentId, text]) => {
          const agent = agents.find((item) => item.id === agentId);
          return (
            <MessageBubble
              key={`stream-${agentId}`}
              message={{
                id: `stream-${agentId}`,
                roomId: room.id,
                senderType: 'AGENT',
                senderId: agentId,
                senderName: agent?.name ?? agentId,
                senderAvatar: agent?.avatarUrl,
                content: text,
              }}
            />
          );
        })}
      </section>
      <footer style={{ borderTop: '1px solid var(--color-border)', paddingTop: 12 }}>
        <AgentPicker agents={invitedAgents} selectedIds={selected} onChange={setSelected} />
        <textarea
          value={content}
          onChange={(event) => setContent(event.target.value)}
          rows={3}
          style={{
            width: '100%',
            marginTop: 10,
            resize: 'vertical',
            border: '1px solid var(--color-border)',
            borderRadius: 'var(--radius)',
            padding: '10px 12px',
            outline: 'none',
            background: 'var(--color-surface)',
          }}
        />
        <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, marginTop: 10 }}>
          <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
            {Object.keys(streaming).map((agentId) => (
              <Button
                key={agentId}
                variant="secondary"
                size="sm"
                onClick={() => {
                  const message = prompt('干预指令');
                  if (message) onInterrupt(agentId, message);
                }}
              >
                干预 {agents.find((agent) => agent.id === agentId)?.name ?? agentId}
              </Button>
            ))}
          </div>
          <Button onClick={send}>
            <Send size={16} />
            发送
          </Button>
        </div>
      </footer>
    </main>
  );
}
