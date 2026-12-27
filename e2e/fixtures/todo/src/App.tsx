import { useCallback, useEffect, useReducer, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import {
  MAX_TEXT_LENGTH,
  STORAGE_KEY,
  createInitialState,
  createTodoId,
  normalizeText,
  parseStoredState,
  remainingCount,
  serializeState,
  todoReducer,
} from './todo';
import type { Todo, TodoState } from './todo';

function loadStoredState(): TodoState | null {
  try {
    return parseStoredState(window.localStorage.getItem(STORAGE_KEY));
  } catch {
    return null;
  }
}

function TodoItem({
  todo,
  onToggle,
  onRemove,
}: {
  todo: Todo;
  onToggle: (id: string) => void;
  onRemove: (id: string) => void;
}) {
  return (
    <li
      className={`todo-item${todo.done ? ' is-done' : ''}`}
      data-testid="todo-item"
      data-id={todo.id}
      data-done={todo.done ? 'true' : 'false'}
    >
      <button
        type="button"
        className={`todo-toggle${todo.done ? ' is-checked' : ''}`}
        data-testid="todo-toggle"
        aria-pressed={todo.done}
        aria-label={todo.done ? `取消完成：${todo.text}` : `标记完成：${todo.text}`}
        onClick={() => onToggle(todo.id)}
      >
        <span className="todo-check-box" aria-hidden="true">
          {todo.done ? '✓' : ''}
        </span>
        <span className="todo-toggle-label">{todo.done ? '取消完成' : '完成'}</span>
      </button>
      <span className="todo-text" data-testid="todo-text">
        {todo.text}
      </span>
      <button
        type="button"
        className="todo-delete"
        data-testid="todo-delete"
        aria-label={`删除任务：${todo.text}`}
        onClick={() => onRemove(todo.id)}
      >
        删除
      </button>
    </li>
  );
}

function TodoList({
  todos,
  onToggle,
  onRemove,
}: {
  todos: Todo[];
  onToggle: (id: string) => void;
  onRemove: (id: string) => void;
}) {
  if (todos.length === 0) {
    return (
      <div className="todo-empty" data-testid="todo-empty">
        还没有任务，先添加第一条吧。
      </div>
    );
  }
  return (
    <ul className="todo-list" data-testid="todo-list" aria-label="任务列表">
      {todos.map((todo) => (
        <TodoItem key={todo.id} todo={todo} onToggle={onToggle} onRemove={onRemove} />
      ))}
    </ul>
  );
}

function App() {
  const [state, dispatch] = useReducer(todoReducer, null, () => loadStoredState() ?? createInitialState());
  const [text, setText] = useState('');
  const [error, setError] = useState<string | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const remaining = remainingCount(state.todos);
  const total = state.todos.length;
  const completed = total - remaining;

  useEffect(() => {
    try {
      window.localStorage.setItem(STORAGE_KEY, serializeState(state));
    } catch {
      // 存储不可用（隐私模式/配额）时忽略，任务仍可在当前页面内操作。
    }
  }, [state]);

  const handleChange = useCallback(
    (value: string) => {
      setText(value);
      if (error && normalizeText(value) !== '') {
        setError(null);
      }
    },
    [error],
  );

  const handleSubmit = useCallback(
    (event: FormEvent<HTMLFormElement>) => {
      event.preventDefault();
      const normalized = normalizeText(text);
      if (normalized === '') {
        setError('请输入任务内容后再添加');
        inputRef.current?.focus();
        return;
      }
      dispatch({ type: 'add', text: normalized, id: createTodoId(), now: Date.now() });
      setText('');
      setError(null);
      inputRef.current?.focus();
    },
    [text],
  );

  const handleToggle = useCallback((id: string) => {
    dispatch({ type: 'toggle', id });
  }, []);

  const handleRemove = useCallback((id: string) => {
    dispatch({ type: 'remove', id });
  }, []);

  return (
    <div className="app" data-testid="app-root" data-theme="light">
      <main className="shell">
        <header className="hero">
          <div className="hero-copy">
            <p className="eyebrow">待办清单</p>
            <h1 className="title">今天要做什么？</h1>
            <p className="subtitle">把要做的事记下来，完成一件勾掉一件；刷新后数据会自动保留。</p>
          </div>
          <div className="stats" aria-live="polite">
            <div className="stats-card">
              <span className="stats-label">未完成</span>
              <span className="stats-value" data-testid="todo-count" data-count={remaining}>
                未完成 {remaining}
              </span>
            </div>
            <div className="stats-card stats-card-muted">
              <span className="stats-label">进度</span>
              <span className="stats-value" data-testid="todo-progress">
                {completed}/{total}
              </span>
            </div>
          </div>
        </header>

        <form className="todo-form" data-testid="todo-form" onSubmit={handleSubmit} noValidate>
          <label className="sr-only" htmlFor="todo-input-field">
            任务内容
          </label>
          <input
            id="todo-input-field"
            ref={inputRef}
            className={`todo-input${error ? ' has-error' : ''}`}
            data-testid="todo-input"
            type="text"
            value={text}
            maxLength={MAX_TEXT_LENGTH}
            placeholder="添加一条任务，例如：整理周报"
            autoComplete="off"
            aria-invalid={error ? true : undefined}
            aria-describedby={error ? 'todo-error-message' : undefined}
            onChange={(event) => handleChange(event.target.value)}
          />
          <button type="submit" className="btn btn-primary" data-testid="todo-add">
            添加
          </button>
        </form>
        {error ? (
          <p className="todo-error" id="todo-error-message" data-testid="todo-error" role="alert">
            {error}
          </p>
        ) : null}

        <section className="panel" aria-label="任务列表">
          <TodoList todos={state.todos} onToggle={handleToggle} onRemove={handleRemove} />
        </section>

        <footer className="footnote">数据保存在本应用的 localStorage 中，刷新或重新打开页面都会保留。</footer>
      </main>
    </div>
  );
}

export default App;
