import type { ChatMessageVO } from '../../api/chat-room';

interface MessageBubbleProps {
  message: ChatMessageVO;
}

export default function MessageBubble({ message }: MessageBubbleProps) {
  const user = message.senderType === 'USER';
  return (
    <div style={{ display: 'flex', justifyContent: user ? 'flex-end' : 'flex-start', marginBottom: 12 }}>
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
            {message.senderName || message.senderId}
          </div>
        )}
        {message.content}
      </div>
    </div>
  );
}
