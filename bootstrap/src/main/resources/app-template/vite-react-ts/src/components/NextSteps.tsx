const STEPS = [
  {
    title: '写下你的灵感',
    detail: '在左侧对话框描述产品、页面与交互，越具体越好；也可以先加上参考图片。',
  },
  {
    title: '应用构建师把它做出来',
    detail: '构建师会基于你的灵感实现界面、交互与本地数据保存，并自动完成构建与页面检查。',
  },
  {
    title: '预览确认，版本留存',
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
