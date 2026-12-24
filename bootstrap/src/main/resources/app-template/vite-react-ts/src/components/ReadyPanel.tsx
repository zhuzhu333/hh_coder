const READY_ITEMS = [
  { title: 'React 18 函数组件', detail: '组件拆分清晰，使用 useState 管理状态' },
  { title: 'Vite 5 开发服务器', detail: '保存即热更新，HMR 走独立预览端口' },
  { title: 'TypeScript 严格模式', detail: '构建前执行 tsc -b 类型检查' },
  { title: 'localStorage 持久化示例', detail: '把想法存在本机，刷新后自动恢复' },
] as const

export function ReadyPanel() {
  return (
    <section className="card ready-card" aria-labelledby="ready-title">
      <div className="ready-head">
        <span className="ready-kicker">Starter 就绪</span>
        <span className="ready-badge">
          <span className="ready-dot" aria-hidden="true" />
          运行中
        </span>
      </div>
      <h2 id="ready-title">这个起点已经准备好</h2>
      <p className="ready-sub">无需配置，直接开始构建；下面这些能力在预览里已经可用。</p>
      <ul className="ready-list">
        {READY_ITEMS.map((item) => (
          <li key={item.title} className="ready-item">
            <span className="ready-check" aria-hidden="true">
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path
                  d="m5 12.5 4.2 4.2L19 6.8"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="2.4"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                />
              </svg>
            </span>
            <span className="ready-copy">
              <span className="ready-item-title">{item.title}</span>
              <span className="ready-item-detail">{item.detail}</span>
            </span>
          </li>
        ))}
      </ul>
      <p className="ready-foot">
        <span className="mono-chip">Node 24</span>
        <span>沙箱容器运行</span>
        <span aria-hidden="true">·</span>
        <span>独立预览端口</span>
      </p>
    </section>
  )
}
