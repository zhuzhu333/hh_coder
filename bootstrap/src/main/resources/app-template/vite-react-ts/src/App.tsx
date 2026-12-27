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
            灵感即应用 · 写下就能创建
          </span>
          <h1>
            你的想法，
            <br />
            <span className="hero-em">从一句话开始。</span>
          </h1>
          <p className="lede">
            直接写出你的灵感，应用构建师就会把它变成可运行、可交互的应用。不用懂代码，也不用挑选技术；
            后续还能继续用自然语言陪你修改。
          </p>
        </section>

        <section className="grid" aria-label="灵感工作区">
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
            把灵感写进左侧对话框，应用构建师会为你实现；每次成功修改都会保存为新版本，可随时切换或回退。
          </span>
          <span className="footer-meta">
            <span className="footer-pill">写下灵感</span>
            即刻创建
          </span>
        </footer>
      </main>
    </div>
  )
}

export default App
