import type { ChatMessageVO } from '../../api/chat-room';

interface MessageBubbleProps {
  message: ChatMessageVO;
}

export default function MessageBubble({ message }: MessageBubbleProps) {
  const user = message.senderType === 'USER';
  const displayName = message.senderName || message.senderId;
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
        {message.content}
      </div>
      {user && <Avatar name={displayName} avatarUrl={message.senderAvatar} />}
    </div>
  );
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
