import { Send, Trash2 } from 'lucide-react';
import { useMemo, useRef, useState, type ChangeEvent, type KeyboardEvent } from 'react';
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

interface MentionState {
  start: number;
  end: number;
  options: AgentVO[];
}

export default function ChatView({ room, agents, messages, streaming, onSend, onClearMessages, onInterrupt }: ChatViewProps) {
  const [content, setContent] = useState('');
  const [selected, setSelected] = useState<string[]>([]);
  const [mention, setMention] = useState<MentionState | null>(null);
  const [mentionIndex, setMentionIndex] = useState(0);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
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
    setMention(null);
  };

  const updateMention = (value: string, caret: number) => {
    const start = value.lastIndexOf('@', Math.max(0, caret - 1));
    if (start < 0) {
      setMention(null);
      return;
    }
    const query = value.slice(start + 1, caret);
    if (/\s/.test(query)) {
      setMention(null);
      return;
    }
    const lowerQuery = query.toLowerCase();
    const options = invitedAgents.filter((agent) => agent.name.toLowerCase().includes(lowerQuery));
    setMention(options.length ? { start, end: caret, options } : null);
    setMentionIndex(0);
  };

  const handleChange = (event: ChangeEvent<HTMLTextAreaElement>) => {
    const value = event.target.value;
    setContent(value);
    updateMention(value, event.target.selectionStart ?? value.length);
  };

  const chooseMention = (agent: AgentVO) => {
    if (!mention) {
      return;
    }
    const replacement = `@${agent.name} `;
    const next = `${content.slice(0, mention.start)}${replacement}${content.slice(mention.end)}`;
    const caret = mention.start + replacement.length;
    setContent(next);
    setSelected((prev) => (prev.includes(agent.id) ? prev : [...prev, agent.id]));
    setMention(null);
    requestAnimationFrame(() => {
      textareaRef.current?.focus();
      textareaRef.current?.setSelectionRange(caret, caret);
    });
  };

  const handleKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.nativeEvent.isComposing) {
      return;
    }
    if (mention?.options.length) {
      if (event.key === 'ArrowDown') {
        event.preventDefault();
        setMentionIndex((prev) => (prev + 1) % mention.options.length);
        return;
      }
      if (event.key === 'ArrowUp') {
        event.preventDefault();
        setMentionIndex((prev) => (prev - 1 + mention.options.length) % mention.options.length);
        return;
      }
      if (event.key === 'Enter' || event.key === 'Tab') {
        event.preventDefault();
        chooseMention(mention.options[mentionIndex]);
        return;
      }
      if (event.key === 'Escape') {
        event.preventDefault();
        setMention(null);
        return;
      }
    }
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      void send();
    }
  };

  const handleKeyUp = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (['ArrowDown', 'ArrowUp', 'Enter', 'Tab', 'Escape'].includes(event.key)) {
      return;
    }
    updateMention(event.currentTarget.value, event.currentTarget.selectionStart ?? event.currentTarget.value.length);
  };

  if (!room) {
    return (
      <main style={{ flex: 1, minHeight: 0, display: 'flex', alignItems: 'center', justifyContent: 'center', color: 'var(--color-text-muted)' }}>
        选择或创建聊天室
      </main>
    );
  }

  return (
    <main style={{ flex: 1, minWidth: 0, minHeight: 0, display: 'flex', flexDirection: 'column' }}>
      <header style={{ flexShrink: 0, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, paddingBottom: 12, borderBottom: '1px solid var(--color-border)' }}>
        <h1 style={{ fontSize: 18, fontWeight: 600 }}>{room.title}</h1>
        <Button variant="secondary" size="sm" onClick={onClearMessages}>
          <Trash2 size={15} />
          清空
        </Button>
      </header>
      <section style={{ flex: 1, minHeight: 0, overflow: 'auto', padding: '16px 0' }}>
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
      <footer style={{ flexShrink: 0, borderTop: '1px solid var(--color-border)', paddingTop: 12 }}>
        <AgentPicker agents={invitedAgents} selectedIds={selected} onChange={setSelected} />
        <div style={{ position: 'relative', marginTop: 10 }}>
          {mention?.options.length ? (
            <div style={mentionListStyle}>
              {mention.options.map((agent, index) => (
                <button
                  key={agent.id}
                  type="button"
                  onMouseDown={(event) => {
                    event.preventDefault();
                    chooseMention(agent);
                  }}
                  style={{
                    ...mentionOptionStyle,
                    background: index === mentionIndex ? '#eeeeec' : 'transparent',
                  }}
                >
                  <span style={mentionAvatarStyle}>{agent.name.slice(0, 1).toUpperCase()}</span>
                  <span style={{ minWidth: 0, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>{agent.name}</span>
                </button>
              ))}
            </div>
          ) : null}
          <textarea
            ref={textareaRef}
            value={content}
            onChange={handleChange}
            onKeyDown={handleKeyDown}
            onClick={(event) => updateMention(event.currentTarget.value, event.currentTarget.selectionStart ?? event.currentTarget.value.length)}
            onKeyUp={handleKeyUp}
            rows={4}
            placeholder="输入消息，@ 呼叫 Agent，Enter 发送，Shift+Enter 换行"
            style={{
              width: '100%',
              height: 96,
              maxHeight: 120,
              resize: 'none',
              overflowY: 'auto',
              border: '1px solid var(--color-border)',
              borderRadius: 'var(--radius)',
              padding: '10px 12px',
              outline: 'none',
              background: 'var(--color-surface)',
            }}
          />
        </div>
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

const mentionListStyle = {
  position: 'absolute' as const,
  left: 0,
  right: 0,
  bottom: '100%',
  marginBottom: 6,
  maxHeight: 180,
  overflowY: 'auto' as const,
  border: '1px solid var(--color-border)',
  borderRadius: 'var(--radius)',
  background: 'var(--color-surface)',
  boxShadow: '0 10px 30px rgba(0, 0, 0, 0.10)',
  padding: 4,
  zIndex: 5,
};

const mentionOptionStyle = {
  width: '100%',
  minHeight: 34,
  display: 'flex',
  alignItems: 'center',
  gap: 8,
  padding: '6px 8px',
  borderRadius: 4,
  color: 'var(--color-text)',
  cursor: 'pointer',
  textAlign: 'left' as const,
};

const mentionAvatarStyle = {
  width: 22,
  height: 22,
  flexShrink: 0,
  display: 'inline-flex',
  alignItems: 'center',
  justifyContent: 'center',
  borderRadius: '50%',
  background: '#1a1a1a',
  color: '#ffffff',
  fontSize: 12,
  fontWeight: 600,
};
