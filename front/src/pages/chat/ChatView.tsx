import { Send, Trash2 } from 'lucide-react';
import { useEffect, useMemo, useRef, useState, type ChangeEvent, type KeyboardEvent } from 'react';
import type { AgentVO } from '../../api/agent';
import type { ChatMessageVO, ChatRoomVO } from '../../api/chat-room';
import { Button } from '../../components/ui/Button';
import type { GraphNodeResponse } from '../../hooks/useSSE';
import AgentPicker from './AgentPicker';
import MessageBubble from './MessageBubble';

interface ChatViewProps {
  room?: ChatRoomVO;
  agents: AgentVO[];
  messages: ChatMessageVO[];
  streaming: Record<string, string>;
  streamingToolEvents: Record<string, GraphNodeResponse[]>;
  pendingInterruptMessages: ChatMessageVO[];
  onSend(content: string, agentIds: string[]): Promise<void>;
  onClearMessages(): Promise<void>;
  onInterrupt(agentId: string, message: string): Promise<void>;
}

interface MentionState {
  start: number;
  end: number;
  options: AgentVO[];
}

interface InterruptCommand {
  agentName?: string;
  message: string;
}

export default function ChatView({
  room,
  agents,
  messages,
  streaming,
  streamingToolEvents,
  pendingInterruptMessages,
  onSend,
  onClearMessages,
  onInterrupt,
}: ChatViewProps) {
  const [content, setContent] = useState('');
  const [selected, setSelected] = useState<string[]>([]);
  const [mention, setMention] = useState<MentionState | null>(null);
  const [mentionIndex, setMentionIndex] = useState(0);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const messageListRef = useRef<HTMLElement | null>(null);
  const invitedAgents = useMemo(
    () => agents.filter((agent) => room?.agentIds.includes(agent.id)),
    [agents, room?.agentIds],
  );
  const agentById = useMemo(() => new Map(agents.map((agent) => [agent.id, agent])), [agents]);
  const activeStreamAgentIds = useMemo(
    () => Array.from(new Set([...Object.keys(streaming), ...Object.keys(streamingToolEvents)])),
    [streaming, streamingToolEvents],
  );

  useEffect(() => {
    const list = messageListRef.current;
    if (!list) {
      return;
    }
    const frame = window.requestAnimationFrame(() => {
      list.scrollTop = list.scrollHeight;
    });
    return () => window.cancelAnimationFrame(frame);
  }, [messages, streaming, streamingToolEvents, pendingInterruptMessages]);

  const send = async () => {
    const trimmed = content.trim();
    if (!trimmed) {
      return;
    }

    const interrupt = parseInterruptCommand(trimmed);
    if (interrupt) {
      const agentId = resolveInterruptAgent(interrupt, activeStreamAgentIds, selected, invitedAgents);
      if (!agentId) {
        alert('\u5f53\u524d\u6709\u591a\u4e2a\u6216\u6ca1\u6709\u6b63\u5728\u8f93\u51fa\u7684 Agent\uff0c\u8bf7\u70b9\u51fb\u5bf9\u5e94 Agent \u7684\u201c\u5e72\u9884\u201d\u6309\u94ae\u3002');
        return;
      }
      await onInterrupt(agentId, interrupt.message);
      setContent('');
      setSelected([]);
      setMention(null);
      return;
    }

    await onSend(trimmed, selected);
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
        {'\u9009\u62e9\u6216\u521b\u5efa\u804a\u5929\u5ba4'}
      </main>
    );
  }

  return (
    <main style={{ flex: 1, minWidth: 0, minHeight: 0, display: 'flex', flexDirection: 'column' }}>
      <header style={{ flexShrink: 0, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, paddingBottom: 12, borderBottom: '1px solid var(--color-border)' }}>
        <h1 style={{ fontSize: 18, fontWeight: 600 }}>{room.title}</h1>
        <Button variant="secondary" size="sm" onClick={onClearMessages}>
          <Trash2 size={15} />
          {'\u6e05\u7a7a'}
        </Button>
      </header>
      <section ref={messageListRef} style={{ flex: 1, minHeight: 0, overflow: 'auto', padding: '16px 0' }}>
        {messages.map((message) => (
          <MessageBubble key={message.id} message={message} />
        ))}
        {activeStreamAgentIds.map((agentId) => {
          const agent = agentById.get(agentId);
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
                content: streaming[agentId] ?? '',
              }}
              liveToolEvents={streamingToolEvents[agentId]}
            />
          );
        })}
        {pendingInterruptMessages.map((message) => (
          <MessageBubble key={message.id} message={message} />
        ))}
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
            placeholder="Type a message. Use @Agent /interrupt to stop and revise an active reply."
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
            {activeStreamAgentIds.map((agentId) => (
              <Button
                key={agentId}
                variant="secondary"
                size="sm"
                onClick={() => {
                  const message = prompt('\u5e72\u9884\u6307\u4ee4');
                  if (message) onInterrupt(agentId, message);
                }}
              >
                {'\u5e72\u9884'} {agentById.get(agentId)?.name ?? agentId}
              </Button>
            ))}
          </div>
          <Button onClick={send}>
            <Send size={16} />
            {'\u53d1\u9001'}
          </Button>
        </div>
      </footer>
    </main>
  );
}

function parseInterruptCommand(value: string): InterruptCommand | null {
  const match = value.match(/^(?:@(.+?)\s+)?\/interrup(?:t)?(?:\s+([\s\S]+))?$/);
  if (!match) {
    return null;
  }
  const message = (match[2] ?? '').trim();
  if (!message) {
    return null;
  }
  return {
    agentName: match[1]?.trim(),
    message,
  };
}

function resolveInterruptAgent(command: InterruptCommand, activeAgentIds: string[], selectedIds: string[], invitedAgents: AgentVO[]) {
  if (command.agentName) {
    return invitedAgents.find((agent) => agent.name === command.agentName)?.id;
  }
  if (activeAgentIds.length === 1) {
    return activeAgentIds[0];
  }
  if (selectedIds.length === 1) {
    return selectedIds[0];
  }
  return null;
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
