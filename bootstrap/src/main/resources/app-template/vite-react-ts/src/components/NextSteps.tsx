const STEPS = [
  {
    title: '描述你的想法',
    detail: '在应用工坊的构建面板输入需求，越具体越好，比如页面结构、交互与视觉风格。',
  },
  {
    title: '构建师编写真实代码',
    detail: '它会基于当前 starter 修改 React 组件、样式与状态，并调用平台工具自检。',
  },
  {
    title: '预览刷新与版本留存',
    detail: '预览自动更新；每次成功修改都会保留一个版本，可随时切换或回退。',
  },
] as const

export function NextSteps() {
  return (
    <section className="card steps-card" aria-labelledby="steps-title">
      <h2 id="steps-title" className="steps-title">
        接下来会发生什么
      </h2>
      <ol className="steps-list">
        {STEPS.map((step, index) => (
          <li key={step.title} className="step-item">
            <span className="step-index" aria-hidden="true">
              {index + 1}
            </span>
            <span className="step-copy">
              <span className="step-title">{step.title}</span>
              <span className="step-detail">{step.detail}</span>
            </span>
          </li>
        ))}
      </ol>
    </section>
  )
}
