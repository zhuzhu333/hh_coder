import type { InputHTMLAttributes } from 'react';

interface InputProps extends InputHTMLAttributes<HTMLInputElement> {
  label?: string;
}

export function Input({ label, style, ...props }: InputProps) {
  return (
    <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
      {label && <span style={{ fontSize: 13, color: 'var(--color-text-secondary)' }}>{label}</span>}
      <input
        style={{
          width: '100%',
          padding: '8px 12px',
          border: '1px solid var(--color-border)',
          borderRadius: 'var(--radius)',
          fontSize: 14,
          outline: 'none',
          background: 'var(--color-surface)',
          transition: 'border-color 0.15s',
          ...style,
        }}
        {...props}
      />
    </label>
  );
}
