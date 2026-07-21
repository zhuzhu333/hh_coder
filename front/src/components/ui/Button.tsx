import type { ButtonHTMLAttributes, CSSProperties } from 'react';

interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'secondary' | 'danger';
  size?: 'sm' | 'md';
}

export function Button({ variant = 'primary', size = 'md', children, style, ...props }: ButtonProps) {
  const base: CSSProperties = {
    display: 'inline-flex',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 6,
    borderRadius: 'var(--radius)',
    cursor: props.disabled ? 'not-allowed' : 'pointer',
    fontWeight: 500,
    minHeight: size === 'sm' ? 30 : 38,
    padding: size === 'sm' ? '4px 12px' : '8px 18px',
    fontSize: size === 'sm' ? 13 : 14,
    opacity: props.disabled ? 0.6 : 1,
    transition: 'background 0.15s, border-color 0.15s, opacity 0.15s',
  };
  const variants: Record<NonNullable<ButtonProps['variant']>, CSSProperties> = {
    primary: { background: 'var(--color-primary)', color: '#ffffff' },
    secondary: {
      background: 'transparent',
      color: 'var(--color-text)',
      border: '1px solid var(--color-border)',
    },
    danger: { background: 'var(--color-danger)', color: '#ffffff' },
  };
  return (
    <button style={{ ...base, ...variants[variant], ...style }} {...props}>
      {children}
    </button>
  );
}
