const READY_ITEMS = [
  { title: '直接写下灵感', detail: '在对话框里描述你想做的产品，一句话就能开始' },
  { title: '应用构建师全程实现', detail: '从界面到交互由构建师编写、自检并修正' },
  { title: '预览实时可见', detail: '每次成功修改都会自动刷新右侧应用预览' },
  { title: '版本自动留存', detail: '满意就继续，不满意可随时切换或回退到历史版本' },
] as const

export function ReadyPanel() {
  return (
    <section className="card ready-card" aria-labelledby="ready-title">
      <div className="ready-head">
        <span className="ready-kicker">灵感已就绪</span>
        <span className="ready-badge">
          <span className="ready-dot" aria-hidden="true" />
          运行中
        </span>
      </div>
      <h2 id="ready-title">把灵感变成应用，从这里开始</h2>
      <p className="ready-sub">不用懂代码，也不用挑选技术；下面这些能力已经为你准备好。</p>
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
        <span className="mono-chip">灵感即应用</span>
        <span>写下即可创建</span>
        <span aria-hidden="true">·</span>
        <span>持续迭代</span>
      </p>
    </section>
  )
}
