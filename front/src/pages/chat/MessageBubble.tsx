import { CheckCircle2, Terminal, Wrench } from 'lucide-react';
import { memo, useMemo } from 'react';
import type { ChatMessageVO } from '../../api/chat-room';
import type { GraphNodeResponse } from '../../hooks/useSSE';

interface MessageBubbleProps {
  message: ChatMessageVO;
  liveToolEvents?: GraphNodeResponse[];
}

interface ToolEvent {
  type: string;
  payload?: Record<string, unknown>;
}

interface ToolCallView {
  key: string;
  toolName: string;
  input: string;
  result: string;
  state: string;
}

function MessageBubble({ message, liveToolEvents }: MessageBubbleProps) {
  const user = message.senderType === 'USER';
  const displayName = message.senderName || message.senderId;
  const parsedToolEvents = useMemo(() => parseToolEvents(message.toolEvents), [message.toolEvents]);
  const toolEvents = liveToolEvents ?? parsedToolEvents;
  return (
    <div style={{ display: 'flex', justifyContent: user ? 'flex-end' : 'flex-start', gap: 8, marginBottom: 12 }}>
      {!user && <Avatar name={displayName} avatarUrl={message.senderAvatar} />}
      <div
        style={{
          maxWidth: '76%',
          border: '1px solid var(--color-border)',
          borderRadius: 6,
          background: user ? 'var(--color-primary)' : 'var(--color-surface)',
          color: user ? '#fff' : 'var(--color-text)',
          padding: '9px 12px',
          whiteSpace: 'pre-wrap',
          wordBreak: 'break-word',
          fontSize: 14,
        }}
      >
        {!user && (
          <div style={{ marginBottom: 4, color: 'var(--color-text-muted)', fontSize: 12 }}>
            {displayName}
          </div>
        )}
        {toolEvents.length > 0 && <ToolEventList events={toolEvents} />}
        {message.content}
      </div>
      {user && <Avatar name={displayName} avatarUrl={message.senderAvatar} />}
    </div>
  );
}

export default memo(MessageBubble);

function ToolEventList({ events }: { events: ToolEvent[] }) {
  const calls = useMemo(() => aggregateToolCalls(events), [events]);
  return (
    <div style={{ display: 'grid', gap: 8, marginBottom: 8 }}>
      {calls.map((call) => {
        const Icon = call.state === 'SUCCESS' ? CheckCircle2 : call.result ? Terminal : Wrench;
        const primaryText = call.input || call.result || call.state || 'started';
        return (
          <div
            key={call.key}
            style={{
              display: 'grid',
              gridTemplateColumns: '18px minmax(0, 1fr)',
              gap: 6,
              alignItems: 'start',
              border: '1px solid var(--color-border)',
              borderRadius: 4,
              padding: '6px 8px',
              background: 'rgba(0, 0, 0, 0.03)',
              color: 'var(--color-text)',
            }}
          >
            <Icon size={15} style={{ marginTop: 2, color: 'var(--color-text-muted)' }} />
            <div style={{ minWidth: 0 }}>
              <div style={{ fontSize: 12, fontWeight: 600, lineHeight: 1.35 }}>{call.toolName}</div>
              <div
                style={{
                  maxHeight: 220,
                  overflow: 'hidden',
                  fontFamily: 'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace',
                  fontSize: 12,
                  color: 'var(--color-text-secondary)',
                  whiteSpace: 'pre-wrap',
                  wordBreak: 'break-word',
                }}
              >
                {primaryText}
              </div>
              {call.input && call.result && (
                <div
                  style={{
                    marginTop: 6,
                    maxHeight: 160,
                    overflow: 'hidden',
                    borderTop: '1px solid var(--color-border)',
                    paddingTop: 6,
                    fontSize: 12,
                    color: 'var(--color-text-secondary)',
                    whiteSpace: 'pre-wrap',
                    wordBreak: 'break-word',
                  }}
                >
                  {call.result}
                </div>
              )}
            </div>
          </div>
        );
      })}
    </div>
  );
}

function aggregateToolCalls(events: ToolEvent[]): ToolCallView[] {
  const calls: ToolCallView[] = [];
  const indexByKey = new Map<string, number>();

  events.forEach((event) => {
    const payload = event.payload ?? {};
    const rawName = typeof payload.toolName === 'string' && payload.toolName ? payload.toolName : 'tool';
    const toolCallId = typeof payload.toolCallId === 'string' && payload.toolCallId ? payload.toolCallId : '';
    const key = toolCallId || rawName;
    let callIndex = indexByKey.get(key);

    if (callIndex === undefined) {
      callIndex = calls.length;
      indexByKey.set(key, callIndex);
      calls.push({
        key,
        toolName: displayToolName(rawName),
        input: '',
        result: '',
        state: '',
      });
    }

    const call = calls[callIndex];
    const delta = typeof payload.delta === 'string' ? payload.delta : '';
    const state = typeof payload.state === 'string' ? payload.state : '';

    if (event.type === 'tool_use') {
      call.input += delta;
    }
    if (event.type === 'tool_result') {
      call.result += delta;
      call.state = state || call.state;
    }
  });

  return calls;
}

function displayToolName(toolName: string) {
  return toolName === '__fragment__' ? 'stream fragment' : toolName;
}

function parseToolEvents(toolEvents?: string): ToolEvent[] {
  if (!toolEvents) {
    return [];
  }
  try {
    const parsed = JSON.parse(toolEvents);
    if (!Array.isArray(parsed)) {
      return [];
    }
    return parsed.filter((item): item is ToolEvent => item && typeof item === 'object' && typeof item.type === 'string');
  } catch {
    return [];
  }
}

function Avatar({ name, avatarUrl }: { name: string; avatarUrl?: string }) {
  const initial = name.trim().charAt(0).toUpperCase() || '?';
  return avatarUrl ? (
    <img
      src={avatarUrl}
      alt={name}
      style={{
        width: 32,
        height: 32,
        borderRadius: '50%',
        objectFit: 'cover',
        border: '1px solid var(--color-border)',
        flexShrink: 0,
      }}
    />
  ) : (
    <div
      style={{
        width: 32,
        height: 32,
        borderRadius: '50%',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        border: '1px solid var(--color-border)',
        background: 'var(--color-surface)',
        color: 'var(--color-text-secondary)',
        fontSize: 13,
        flexShrink: 0,
      }}
    >
      {initial}
    </div>
  );
}
