export function AppHeader() {
  return (
    <header className="topbar">
      <div className="brand">
        <span className="brand-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path
              d="M12 3.4c.5 4.7 2.7 6.9 7.4 7.4-4.7.5-6.9 2.7-7.4 7.4-.5-4.7-2.7-6.9-7.4-7.4 4.7-.5 6.9-2.7 7.4-7.4Z"
              fill="currentColor"
            />
            <circle cx="18.7" cy="5.1" r="1.3" fill="currentColor" opacity="0.72" />
          </svg>
        </span>
        <span className="brand-text">
          <span className="brand-name">HH Coder</span>
          <span className="brand-divider" aria-hidden="true">
            /
          </span>
          <span className="brand-sub">应用工坊 · Starter</span>
        </span>
      </div>
      <span className="status-pill">
        <span className="status-dot" aria-hidden="true" />
        Starter 已就绪
      </span>
    </header>
  )
}
