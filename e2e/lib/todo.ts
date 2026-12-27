/**
 * 待办清单 fixture 的 iframe 交互与断言助手。
 */
import { expect } from '@playwright/test';
import type { FrameLocator, Locator } from '@playwright/test';
import { TODO_STORAGE_KEY } from './env';
import { withFrameRetry } from './frame-retry';

export interface TodoView {
  id: string;
  done: boolean;
  text: string;
}

export async function readTodos(frame: FrameLocator): Promise<TodoView[]> {
  return withFrameRetry(() =>
    frame.locator('[data-testid="todo-item"]').evaluateAll((elements) =>
      elements.map((element) => {
        const node = element as HTMLElement;
        const textNode = node.querySelector('[data-testid="todo-text"]');
        return {
          id: node.dataset.id ?? '',
          done: node.dataset.done === 'true',
          text: textNode?.textContent ?? '',
        };
      }),
    ),
  );
}

export async function readTodoTexts(frame: FrameLocator): Promise<string[]> {
  return (await readTodos(frame)).map((todo) => todo.text);
}

/** 未完成计数：优先 data-count 属性，其次解析 “未完成 N” 文本。 */
export async function readRemaining(frame: FrameLocator): Promise<number> {
  return withFrameRetry(async () => {
    const locator = frame.getByTestId('todo-count');
    const dataCount = await locator.getAttribute('data-count');
    if (dataCount !== null && /^\d+$/.test(dataCount)) {
      return Number(dataCount);
    }
    const text = (await locator.innerText()).trim();
    const match = /(\d+)/.exec(text);
    if (!match) throw new Error(`todo-count 无法解析数量：${JSON.stringify(text)}`);
    return Number(match[1]);
  });
}

export async function readTodoCountText(frame: FrameLocator): Promise<string> {
  return withFrameRetry(async () => (await frame.getByTestId('todo-count').innerText()).trim());
}

export async function readTodoError(frame: FrameLocator): Promise<string | null> {
  return withFrameRetry(async () => {
    const locator = frame.getByTestId('todo-error');
    if ((await locator.count()) === 0) return null;
    if (!(await locator.first().isVisible())) return null;
    return (await locator.first().innerText()).trim();
  });
}

export function todoItemByText(frame: FrameLocator, text: string): Locator {
  return frame.locator('[data-testid="todo-item"]').filter({ hasText: text });
}

export function todoItemByIndex(frame: FrameLocator, index: number): Locator {
  return frame.locator('[data-testid="todo-item"]').nth(index);
}

// ---------------------------------------------------------------------------
// 操作（真实 UI 事件）
// ---------------------------------------------------------------------------

export async function fillTodoInput(frame: FrameLocator, text: string): Promise<void> {
  const input = frame.getByTestId('todo-input');
  await input.click();
  await input.fill(text);
}

export async function clickAdd(frame: FrameLocator): Promise<void> {
  await frame.getByTestId('todo-add').click();
}

/** 通过输入框 + 添加按钮新增任务。 */
export async function addTodo(frame: FrameLocator, text: string): Promise<void> {
  await fillTodoInput(frame, text);
  await clickAdd(frame);
}

/** 通过输入框回车新增任务。 */
export async function addTodoViaEnter(frame: FrameLocator, text: string): Promise<void> {
  await fillTodoInput(frame, text);
  await frame.getByTestId('todo-input').press('Enter');
}

export async function clickTodoToggle(frame: FrameLocator, text: string): Promise<void> {
  await todoItemByText(frame, text).first().getByTestId('todo-toggle').click();
}

export async function clickTodoDelete(frame: FrameLocator, text: string): Promise<void> {
  await todoItemByText(frame, text).first().getByTestId('todo-delete').click();
}

// ---------------------------------------------------------------------------
// 等待（避免固定 sleep）
// ---------------------------------------------------------------------------

export async function waitForTodoCount(frame: FrameLocator, expected: number, timeoutMs = 10_000): Promise<void> {
  await expect
    .poll(
      async () => {
        try {
          return await readRemaining(frame);
        } catch {
          return -1;
        }
      },
      { timeout: timeoutMs, intervals: [100, 160, 240, 400], message: `未完成计数应为 ${expected}` },
    )
    .toBe(expected);
}

export async function waitForTodoItems(frame: FrameLocator, expected: number, timeoutMs = 10_000): Promise<void> {
  await expect
    .poll(
      async () => {
        try {
          return await frame.locator('[data-testid="todo-item"]').count();
        } catch {
          return -1;
        }
      },
      { timeout: timeoutMs, intervals: [100, 160, 240, 400], message: `待办条目数应为 ${expected}` },
    )
    .toBe(expected);
}

/** 等待某任务到达指定完成状态。 */
export async function waitForTodoDone(frame: FrameLocator, text: string, done: boolean, timeoutMs = 10_000): Promise<void> {
  await expect
    .poll(
      async () => {
        try {
          const todos = await readTodos(frame);
          return todos.find((todo) => todo.text === text)?.done ?? null;
        } catch {
          return null;
        }
      },
      { timeout: timeoutMs, intervals: [100, 160, 240, 400], message: `任务「${text}」done 应为 ${done}` },
    )
    .toBe(done);
}

export async function waitForTodoError(frame: FrameLocator, visible: boolean, timeoutMs = 8_000): Promise<void> {
  await expect
    .poll(
      async () => {
        try {
          return (await readTodoError(frame)) !== null;
        } catch {
          return false;
        }
      },
      { timeout: timeoutMs, intervals: [80, 140, 220], message: `空白校验提示应${visible ? '出现' : '消失'}` },
    )
    .toBe(visible);
}

export async function waitForTodoTexts(frame: FrameLocator, expected: string[], timeoutMs = 10_000): Promise<void> {
  await expect
    .poll(
      async () => {
        try {
          return JSON.stringify(await readTodoTexts(frame));
        } catch {
          return 'PENDING';
        }
      },
      { timeout: timeoutMs, intervals: [100, 160, 240, 400], message: `任务顺序应为 ${JSON.stringify(expected)}` },
    )
    .toBe(JSON.stringify(expected));
}

/** 读取预览源 localStorage 中待办存档原文。 */
export async function readStoredTodoState(frame: FrameLocator): Promise<Record<string, unknown> | null> {
  const raw = await withFrameRetry(() =>
    frame.locator('[data-testid="app-root"]').evaluate((_element, key) => window.localStorage.getItem(key), TODO_STORAGE_KEY),
  );
  if (!raw) return null;
  try {
    return JSON.parse(raw) as Record<string, unknown>;
  } catch {
    return null;
  }
}
