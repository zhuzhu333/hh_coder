import type { InputHTMLAttributes } from 'react';

export interface InputProps extends InputHTMLAttributes<HTMLInputElement> {
  label?: string;
  hint?: string;
}

export function Input({ label, hint, className = '', id, ...props }: InputProps) {
  const input = <input id={id} className={['input', className].filter(Boolean).join(' ')} {...props} />;
  if (!label && !hint) {
    return input;
  }
  return (
    <label className="field">
      {label ? <span className="field-label">{label}</span> : null}
      {input}
      {hint ? <span className="field-hint">{hint}</span> : null}
    </label>
  );
}
