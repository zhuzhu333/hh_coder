/**
 * 2048 / 2048-dark-undo fixture 的 iframe 交互与断言助手。
 * 通过注入 localStorage 存档 + reload 构造确定性棋盘，再通过真实键盘/触屏事件驱动。
 */
import { expect } from '@playwright/test';
import type { FrameLocator, Page } from '@playwright/test';
import { GAME_STORAGE_KEY } from './env';
import { withFrameRetry } from './frame-retry';

export interface Tile {
  row: number;
  col: number;
  value: number;
}

export interface GameStateInput {
  board: number[][];
  score?: number;
  best?: number;
  won?: boolean;
  hasWon?: boolean;
  over?: boolean;
  undoStack?: unknown[];
}

export type RequiredGameState = Required<GameStateInput>;

export function emptyBoard(): number[][] {
  return Array.from({ length: 4 }, () => [0, 0, 0, 0]);
}

export function makeState(partial: Partial<Omit<GameStateInput, 'board'>> & { board: number[][] }): RequiredGameState {
  return {
    board: partial.board.map((row) => [...row]),
    score: partial.score ?? 0,
    best: partial.best ?? 0,
    won: partial.won ?? false,
    hasWon: partial.hasWon ?? false,
    over: partial.over ?? false,
    undoStack: partial.undoStack ?? [],
  };
}

export function boardFromTiles(tiles: Tile[]): number[][] {
  const board = emptyBoard();
  for (const tile of tiles) {
    const row = board[tile.row];
    if (row) row[tile.col] = tile.value;
  }
  return board;
}

export function tileCount(board: number[][]): number {
  return board.reduce((sum, row) => sum + row.filter((value) => value !== 0).length, 0);
}

export function formatBoard(board: number[][]): string {
  return board.map((row) => row.join(',')).join(' / ');
}

/** 构造 4x4 棋盘（便于阅读：board([2,2,2,2]) 只写第一行，其余补 0）。 */
export function board(...rows: number[][]): number[][] {
  const result = emptyBoard();
  for (let r = 0; r < 4; r += 1) {
    for (let c = 0; c < 4; c += 1) {
      const row = result[r];
      if (row) row[c] = rows[r]?.[c] ?? 0;
    }
  }
  return result;
}

// ---------------------------------------------------------------------------
// 读取
// ---------------------------------------------------------------------------

export async function readTiles(frame: FrameLocator): Promise<Tile[]> {
  return withFrameRetry(() =>
    frame.locator('[data-testid="tile"]').evaluateAll((elements) =>
      elements.map((element) => {
        const node = element as HTMLElement;
        return {
          row: Number(node.dataset.row),
          col: Number(node.dataset.col),
          value: Number(node.dataset.value),
        };
      }),
    ),
  );
}

export async function readBoard(frame: FrameLocator): Promise<number[][]> {
  return boardFromTiles(await readTiles(frame));
}

export async function readTileCount(frame: FrameLocator): Promise<number> {
  return withFrameRetry(() => frame.locator('[data-testid="tile"]').count());
}

export async function readScore(frame: FrameLocator): Promise<number> {
  const text = await withFrameRetry(async () => (await frame.getByTestId('score').innerText()).trim());
  const value = Number(text);
  if (!Number.isFinite(value)) throw new Error(`score 文本不是数字：${JSON.stringify(text)}`);
  return value;
}

export async function readBest(frame: FrameLocator): Promise<number> {
  const text = await withFrameRetry(async () => (await frame.getByTestId('best-score').innerText()).trim());
  const value = Number(text);
  if (!Number.isFinite(value)) throw new Error(`best-score 文本不是数字：${JSON.stringify(text)}`);
  return value;
}

export async function readTheme(frame: FrameLocator): Promise<string> {
  return withFrameRetry(async () => (await frame.getByTestId('app-root').getAttribute('data-theme')) ?? '');
}

/** 根元素计算背景色（fixture 同时设置 background-color，避免渐变导致透明）。 */
export async function readAppBackground(frame: FrameLocator): Promise<string> {
  return withFrameRetry(() => frame.getByTestId('app-root').evaluate((element) => getComputedStyle(element).backgroundColor));
}

export function rgbSum(color: string): number {
  const match = /rgba?\((\d+),\s*(\d+),\s*(\d+)/.exec(color);
  if (!match) return -1;
  return Number(match[1]) + Number(match[2]) + Number(match[3]);
}

async function safeRead<T>(fn: () => Promise<T>, fallback: T): Promise<T> {
  try {
    return await fn();
  } catch {
    return fallback;
  }
}

export async function isTestIdVisible(frame: FrameLocator, testId: string): Promise<boolean> {
  return safeRead(async () => {
    const locator = frame.getByTestId(testId);
    if ((await locator.count()) === 0) return false;
    return locator.first().isVisible();
  }, false);
}

// ---------------------------------------------------------------------------
// 注入存档（确定性棋盘）与等待
// ---------------------------------------------------------------------------

/**
 * 写入 localStorage 存档并 reload iframe；等待新状态水合完成（棋盘/分数/最高分一致）。
 * 用 window 标记确保 reload 真正发生，避免旧 DOM 误判。
 */
export async function injectGameState(
  frame: FrameLocator,
  state: GameStateInput,
  options: { timeoutMs?: number } = {},
): Promise<void> {
  const full = makeState(state);
  const timeoutMs = options.timeoutMs ?? 30_000;
  const token = `inject-${Date.now()}-${Math.random().toString(36).slice(2)}`;
  const raw = JSON.stringify(full);
  await withFrameRetry(() =>
    frame.locator('[data-testid="app-root"]').evaluate(
      (_element, payload) => {
        (window as unknown as Record<string, unknown>)['__e2eInjectMark'] = payload.token;
        window.localStorage.setItem(payload.key, payload.raw);
        window.setTimeout(() => window.location.reload(), 0);
      },
      { key: GAME_STORAGE_KEY, raw, token },
    ),
  );
  await expect
    .poll(
      async () => {
        try {
          return await frame.locator('[data-testid="app-root"]').evaluate(
            (_element, mark) => (window as unknown as Record<string, unknown>)['__e2eInjectMark'] === mark,
            token,
          );
        } catch {
          return false;
        }
      },
      { timeout: timeoutMs, intervals: [100, 200, 300], message: '注入后 iframe 应完成 reload' },
    )
    .toBe(false);
  await frame.getByTestId('board').waitFor({ state: 'visible', timeout: timeoutMs });
  await expect
    .poll(async () => safeRead(async () => JSON.stringify(await readBoard(frame)), 'PENDING'), {
      timeout: timeoutMs,
      intervals: [120, 200, 300, 500],
      message: `注入后棋盘应为 ${formatBoard(full.board)}`,
    })
    .toBe(JSON.stringify(full.board));
  await expect
    .poll(async () => safeRead(() => readScore(frame), -1), {
      timeout: timeoutMs,
      intervals: [120, 200, 300, 500],
      message: `注入后分数应为 ${full.score}`,
    })
    .toBe(full.score);
  await expect
    .poll(async () => safeRead(() => readBest(frame), -1), {
      timeout: timeoutMs,
      intervals: [120, 200, 300, 500],
      message: `注入后最高分应为 ${full.best}`,
    })
    .toBe(full.best);
}

/** 等待棋盘满足条件，返回满足时的棋盘。 */
export async function waitForBoard(
  frame: FrameLocator,
  predicate: (value: number[][]) => boolean,
  label = '棋盘条件',
  timeoutMs = 15_000,
): Promise<number[][]> {
  let last = emptyBoard();
  try {
    await expect
      .poll(
        async () => {
          try {
            last = await readBoard(frame);
            return predicate(last);
          } catch {
            return false;
          }
        },
        { timeout: timeoutMs, intervals: [100, 160, 240, 400], message: label },
      )
      .toBe(true);
  } catch {
    throw new Error(`${label} 超时；当前棋盘=${formatBoard(last)}`);
  }
  return last;
}

export async function waitForScore(frame: FrameLocator, expected: number, timeoutMs = 15_000): Promise<void> {
  await expect
    .poll(async () => safeRead(() => readScore(frame), -1), {
      timeout: timeoutMs,
      intervals: [100, 160, 240, 400],
      message: `分数应为 ${expected}`,
    })
    .toBe(expected);
}

export async function waitForBest(frame: FrameLocator, expected: number, timeoutMs = 15_000): Promise<void> {
  await expect
    .poll(async () => safeRead(() => readBest(frame), -1), {
      timeout: timeoutMs,
      intervals: [100, 160, 240, 400],
      message: `最高分应为 ${expected}`,
    })
    .toBe(expected);
}

export async function waitForTheme(frame: FrameLocator, theme: 'light' | 'dark', timeoutMs = 30_000): Promise<void> {
  await expect
    .poll(async () => safeRead(() => readTheme(frame), 'PENDING'), {
      timeout: timeoutMs,
      intervals: [150, 250, 400, 600],
      message: `主题 data-theme 应为 ${theme}`,
    })
    .toBe(theme);
}

/** 等待覆盖层（game-over / game-won）可见/不可见。 */
export async function waitForOverlay(
  frame: FrameLocator,
  testId: 'game-over' | 'game-won',
  visible: boolean,
  timeoutMs = 15_000,
): Promise<void> {
  await expect
    .poll(async () => safeRead(() => isTestIdVisible(frame, testId), false), {
      timeout: timeoutMs,
      intervals: [100, 180, 280, 450],
      message: `${testId} 应${visible ? '可见' : '不可见'}`,
    })
    .toBe(visible);
}

// ---------------------------------------------------------------------------
// 真实输入（键盘 / 触屏）
// ---------------------------------------------------------------------------

/** 点击 iframe 内非交互区域（app-root 左上 padding）使 iframe 获得焦点，然后发送按键。 */
export async function pressKey(page: Page, frame: FrameLocator, key: string): Promise<void> {
  await withFrameRetry(() => frame.locator('[data-testid="app-root"]').click({ position: { x: 8, y: 8 } }));
  await page.keyboard.press(key);
}

/** 按键并等待棋盘满足条件。 */
export async function pressKeyAndWait(
  page: Page,
  frame: FrameLocator,
  key: string,
  predicate: (value: number[][]) => boolean,
  label = `按 ${key} 后的棋盘`,
  timeoutMs = 15_000,
): Promise<number[][]> {
  await pressKey(page, frame, key);
  return waitForBoard(frame, predicate, label, timeoutMs);
}

export type SwipeDirection = 'left' | 'right' | 'up' | 'down';

/**
 * 触屏滑动：构造带 touches/changedTouches 的 touchstart/touchend（间隔 90ms 让 React 提交 state），
 * 事件冒泡到 board-frame 的 onTouchStart/onTouchEnd。
 */
export async function swipePreview(page: Page, frame: FrameLocator, direction: SwipeDirection): Promise<void> {
  await frame.getByTestId('board').evaluate((boardElement, dir) => {
    const rect = boardElement.getBoundingClientRect();
    const cx = rect.left + rect.width / 2;
    const cy = rect.top + rect.height / 2;
    const distance = Math.min(rect.width, rect.height) * 0.3;
    const deltaX = dir === 'left' ? -distance : dir === 'right' ? distance : 0;
    const deltaY = dir === 'up' ? -distance : dir === 'down' ? distance : 0;
    const startX = cx - deltaX / 2;
    const startY = cy - deltaY / 2;
    const endX = cx + deltaX / 2;
    const endY = cy + deltaY / 2;
    const makeEvent = (type: string, x: number, y: number): Event => {
      const event = new Event(type, { bubbles: true, cancelable: true });
      const points = [{ clientX: x, clientY: y, identifier: 1, target: boardElement }];
      Object.defineProperty(event, 'touches', { value: type === 'touchend' ? [] : points });
      Object.defineProperty(event, 'targetTouches', { value: type === 'touchend' ? [] : points });
      Object.defineProperty(event, 'changedTouches', { value: points });
      return event;
    };
    boardElement.dispatchEvent(makeEvent('touchstart', startX, startY));
    window.setTimeout(() => {
      boardElement.dispatchEvent(makeEvent('touchend', endX, endY));
    }, 90);
  }, direction);
  await page.waitForTimeout(280);
}

/**
 * 在 iframe 内派发可取消的 keydown 事件，返回各键是否被 preventDefault（验证方向键/WASD 不滚动页面）。
 * 注意：会真实触发 app 的按键处理，建议在不可移动/结束棋盘或断言末尾执行。
 */
export async function defaultPreventedKeys(frame: FrameLocator, keys: string[]): Promise<Record<string, boolean>> {
  return withFrameRetry(() =>
    frame.locator('[data-testid="app-root"]').evaluate((_element, keyList) => {
      const result: Record<string, boolean> = {};
      for (const key of keyList) {
        const event = new KeyboardEvent('keydown', { key, cancelable: true, bubbles: true });
        window.dispatchEvent(event);
        result[key] = event.defaultPrevented;
      }
      return result;
    }, keys),
  );
}

/** 读取 localStorage 中 2048 存档原文（验证平台未清空应用数据/切换保留）。 */
export async function readStoredGameState(frame: FrameLocator): Promise<Record<string, unknown> | null> {
  const raw = await withFrameRetry(() =>
    frame.locator('[data-testid="app-root"]').evaluate((_element, key) => window.localStorage.getItem(key), GAME_STORAGE_KEY),
  );
  if (!raw) return null;
  try {
    return JSON.parse(raw) as Record<string, unknown>;
  } catch {
    return null;
  }
}

/** 读取预览源 localStorage 中所有键（用于断言无 satoken / 平台 token 泄漏）。 */
export async function readPreviewStorageKeys(frame: FrameLocator): Promise<string[]> {
  return withFrameRetry(() => frame.locator('[data-testid="app-root"]').evaluate(() => Object.keys(window.localStorage)));
}
