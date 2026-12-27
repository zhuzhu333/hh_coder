export function AuthLoading({ label = '正在加载…' }: { label?: string }) {
  return (
    <div className="auth-loading" role="status" aria-live="polite" data-testid="auth-loading">
      <span className="brand-mark brand-mark-lg" aria-hidden="true">
        HH
      </span>
      <span className="spinner" aria-hidden="true" />
      <span className="auth-loading-text">{label}</span>
    </div>
  );
}
