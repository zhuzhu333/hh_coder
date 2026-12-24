import { useCallback, useState } from 'react'
import { AppHeader } from './components/AppHeader'
import { IdeaStudio } from './components/IdeaStudio'
import type { Notice } from './components/IdeaStudio'
import { NextSteps } from './components/NextSteps'
import { ReadyPanel } from './components/ReadyPanel'

const STORAGE_KEY = 'hh-starter:idea'
const MAX_IDEA_LENGTH = 200

function readStoredIdea(): string {
  try {
    return window.localStorage.getItem(STORAGE_KEY) ?? ''
  } catch {
    return ''
  }
}

function App() {
  const [draft, setDraft] = useState<string>(() => readStoredIdea())
  const [notice, setNotice] = useState<Notice>(() => (readStoredIdea().trim() ? 'restored' : 'idle'))

  const handleDraftChange = useCallback((value: string) => {
    setDraft(value.slice(0, MAX_IDEA_LENGTH))
    setNotice('idle')
  }, [])

  const handlePickIdea = useCallback((value: string) => {
    setDraft(value.slice(0, MAX_IDEA_LENGTH))
    setNotice('idle')
  }, [])

  const handleSave = useCallback(() => {
    const idea = draft.trim()
    if (!idea) {
      setNotice('empty')
      return
    }
    try {
      window.localStorage.setItem(STORAGE_KEY, idea)
    } catch {
      // 本机存储不可用时，仅保留当前会话状态
    }
    setDraft(idea)
    setNotice('saved')
  }, [draft])

  const handleClear = useCallback(() => {
    try {
      window.localStorage.removeItem(STORAGE_KEY)
    } catch {
      // 忽略存储异常
    }
    setDraft('')
    setNotice('idle')
  }, [])

  return (
    <div className="page">
      <div className="backdrop" aria-hidden="true" />
      <AppHeader />
      <main className="shell">
        <section className="hero">
          <span className="eyebrow">
            <span className="eyebrow-dot" aria-hidden="true" />
            Vite · React 18 · TypeScript
          </span>
          <h1>
            你的想法，
            <br />
            <span className="hero-em">从一句话开始。</span>
          </h1>
          <p className="lede">
            这是 HH Coder 应用工坊的通用 starter：一个已就绪、可修改、可预览的 React
            应用起点。在构建面板里用自然语言描述你想做的产品，构建师会基于它写出真实代码，并通过校验后刷新预览。
          </p>
        </section>

        <section className="grid" aria-label="Starter 工作区">
          <IdeaStudio
            draft={draft}
            notice={notice}
            maxLength={MAX_IDEA_LENGTH}
            onChange={handleDraftChange}
            onPickIdea={handlePickIdea}
            onSave={handleSave}
            onClear={handleClear}
          />
          <aside className="side">
            <ReadyPanel />
            <NextSteps />
          </aside>
        </section>

        <footer className="page-footer">
          <span>
            想自己动手？编辑 <code>src/App.tsx</code> 与 <code>src/index.css</code>
            ，保存后预览会自动更新。
          </span>
          <span className="footer-meta">
            <span className="footer-pill">npm run build</span>
            构建校验
          </span>
        </footer>
      </main>
    </div>
  )
}

export default App
