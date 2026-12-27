/**
 * 待办清单纯逻辑模块（E2E fixture，不是产品预置模板）。
 *
 * 由 fixture 应用 `src/App.tsx` 与 `fixtures/todo/todo.test.ts` 共用：
 *  - reducer / 计数 / 持久化解析均为纯函数，不访问 DOM / localStorage / 网络；
 *  - 仅使用可擦除 TypeScript 语法，Node 24 可直接运行 `node --test`。
 */

export interface Todo {
  id: string;
  text: string;
  done: boolean;
  createdAt: number;
}

export interface TodoState {
  todos: Todo[];
}

export type TodoAction =
  | { type: 'add'; text: string; id: string; now: number }
  | { type: 'toggle'; id: string }
  | { type: 'remove'; id: string }
  | { type: 'clear-completed' };

export const STORAGE_KEY = 'hh-todo-state-v1';
export const MAX_TEXT_LENGTH = 120;

export function createInitialState(): TodoState {
  return { todos: [] };
}

/** 规范化输入：去掉首尾空白，保留内部文本（不解析 HTML）。 */
export function normalizeText(raw: string): string {
  return raw.trim();
}

/** 未完成任务数量。 */
export function remainingCount(todos: Todo[]): number {
  let count = 0;
  for (const todo of todos) {
    if (!todo.done) {
      count += 1;
    }
  }
  return count;
}

export function todoReducer(state: TodoState, action: TodoAction): TodoState {
  switch (action.type) {
    case 'add': {
      const text = normalizeText(action.text);
      if (text === '') {
        return state;
      }
      const id = action.id.trim();
      if (id === '' || state.todos.some((todo) => todo.id === id)) {
        return state;
      }
      const todo: Todo = {
        id,
        text: text.slice(0, MAX_TEXT_LENGTH),
        done: false,
        createdAt: Number.isFinite(action.now) ? action.now : Date.now(),
      };
      return { todos: [...state.todos, todo] };
    }
    case 'toggle': {
      let changed = false;
      const todos = state.todos.map((todo) => {
        if (todo.id !== action.id) {
          return todo;
        }
        changed = true;
        return { ...todo, done: !todo.done };
      });
      return changed ? { todos } : state;
    }
    case 'remove': {
      const todos = state.todos.filter((todo) => todo.id !== action.id);
      return todos.length === state.todos.length ? state : { todos };
    }
    case 'clear-completed': {
      const todos = state.todos.filter((todo) => !todo.done);
      return todos.length === state.todos.length ? state : { todos };
    }
    default:
      return state;
  }
}

export function serializeState(state: TodoState): string {
  return JSON.stringify({ todos: state.todos });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/**
 * 解析 localStorage 存档；结构不合法返回 null（调用方回退为空清单）。
 * 单条损坏记录被丢弃，不影响其余合法任务；文本始终按普通字符串处理。
 */
export function parseStoredState(raw: string | null | undefined): TodoState | null {
  if (typeof raw !== 'string' || raw.trim() === '') {
    return null;
  }
  let data: unknown;
  try {
    data = JSON.parse(raw) as unknown;
  } catch {
    return null;
  }
  if (!isRecord(data) || !Array.isArray(data.todos)) {
    return null;
  }
  const todos: Todo[] = [];
  const seen = new Set<string>();
  for (const entry of data.todos) {
    if (!isRecord(entry)) {
      continue;
    }
    const id = typeof entry.id === 'string' ? entry.id.trim() : '';
    const text = typeof entry.text === 'string' ? normalizeText(entry.text) : '';
    if (id === '' || text === '' || seen.has(id)) {
      continue;
    }
    seen.add(id);
    todos.push({
      id,
      text: text.slice(0, MAX_TEXT_LENGTH),
      done: entry.done === true,
      createdAt:
        typeof entry.createdAt === 'number' && Number.isFinite(entry.createdAt) ? entry.createdAt : 0,
    });
  }
  return { todos };
}

/** 生成唯一任务 ID；优先 crypto.randomUUID，降级为时间戳 + 随机串。 */
export function createTodoId(): string {
  const cryptoApi = globalThis.crypto;
  if (cryptoApi && typeof cryptoApi.randomUUID === 'function') {
    return cryptoApi.randomUUID();
  }
  return `todo-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}
