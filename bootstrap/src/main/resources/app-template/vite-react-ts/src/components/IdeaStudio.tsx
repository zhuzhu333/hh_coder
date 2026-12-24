// Kept inside the components/ folder (not imported from App.tsx) so that the
// starter's components stay self-contained: overwriting src/App.tsx alone never
// breaks `tsc -b` via a dangling import back into the old App module.
export type Notice = 'idle' | 'restored' | 'saved' | 'empty'

const IDEAS = [
  { label: '产品落地页', text: '做一个介绍新产品的落地页，包含核心亮点、价格方案和常见问题。' },
  { label: '数据看板', text: '做一个团队数据看板，用卡片和图表展示关键指标，并支持切换时间范围。' },
  { label: '活动报名页', text: '做一个活动报名页，展示活动流程、嘉宾信息和报名表单，提交后在本机保存报名记录。' },
  { label: '个人作品集', text: '做一个个人作品集页面，展示项目经历、技能标签和联系方式，支持浅色与深色两种主题。' },
] as const

const NOTICE_TEXT: Record<Notice, string> = {
  idle: '点选灵感标签，或直接写下你的想法。',
  restored: '已从本机恢复上次保存的想法。',
  saved: '已保存到本机，刷新页面后仍会保留。',
  empty: '先写一句想法，或点选上面的灵感标签。',
}

const NOTICE_CLASS: Record<Notice, string> = {
  idle: 'is-idle',
  restored: 'is-restored',
  saved: 'is-saved',
  empty: 'is-empty',
}

type IdeaStudioProps = {
  draft: string
  notice: Notice
  maxLength: number
  onChange: (value: string) => void
  onPickIdea: (value: string) => void
  onSave: () => void
  onClear: () => void
}

export function IdeaStudio({
  draft,
  notice,
  maxLength,
  onChange,
  onPickIdea,
  onSave,
  onClear,
}: IdeaStudioProps) {
  const activeLabel = IDEAS.find((idea) => idea.text === draft)?.label

  return (
    <section className="card idea-card" aria-labelledby="idea-title">
      <div className="card-head">
        <div className="card-head-copy">
          <p className="card-kicker">灵感工作台</p>
          <h2 id="idea-title">先写下你想做的产品</h2>
          <p className="card-sub">
            选一个方向作为起点，或者直接用一句话描述——这段想法会保存在本机，刷新后依然在。
          </p>
        </div>
        <span className="card-tag">{activeLabel ?? '自由描述'}</span>
      </div>

      <div className="idea-chips" role="group" aria-label="灵感标签">
        {IDEAS.map((idea) => {
          const active = idea.text === draft
          return (
            <button
              key={idea.label}
              type="button"
              className={`idea-chip${active ? ' is-active' : ''}`}
              aria-pressed={active}
              onClick={() => onPickIdea(idea.text)}
            >
              <span className="chip-dot" aria-hidden="true" />
              {idea.label}
            </button>
          )
        })}
      </div>

      <div className="idea-editor">
        <textarea
          id="idea-input"
          className="idea-input"
          aria-label="你的想法"
          value={draft}
          maxLength={maxLength}
          rows={4}
          placeholder="例如：做一个介绍我们新产品的落地页，包含亮点、价格方案和常见问题……"
          onChange={(event) => onChange(event.target.value)}
        />
        <div className="idea-meta">
          <span className={`idea-notice ${NOTICE_CLASS[notice]}`} role="status" aria-live="polite">
            <span className="notice-dot" aria-hidden="true" />
            {NOTICE_TEXT[notice]}
          </span>
          <span className="char-count" aria-hidden="true">
            {draft.length}/{maxLength}
          </span>
        </div>
      </div>

      <div className="idea-actions">
        <button type="button" className="btn btn-ghost" onClick={onClear} disabled={draft.length === 0}>
          清空
        </button>
        <button type="button" className="btn btn-primary" onClick={onSave}>
          保存到本机
        </button>
      </div>
    </section>
  )
}
