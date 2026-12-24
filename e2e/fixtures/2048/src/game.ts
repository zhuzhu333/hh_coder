/**
 * 2048 纯逻辑模块（E2E fixture，不是产品预置模板）。
 *
 * 该文件同时被两类调用方使用：
 *  - fixture 应用 `src/App.tsx`（由脚本化模型写入生成应用根，在真实 Docker 运行时中经 Vite 编译）；
 *  - `fixtures/2048/game.test.ts`（Node 24 原生 TS 执行 `node --test`，验证合并/计分/终局/撤销/持久化规则）。
 *
 * 约束：
 *  - 只包含纯函数与类型，不访问 DOM / localStorage / 网络；随机性通过可选 `rng` 注入，便于确定性测试；
 *  - 仅使用可擦除 TypeScript 语法（无 enum / namespace / 参数属性），Node 24 可直接运行。
 */

export type Direction = 'left' | 'right' | 'up' | 'down';

export type Board = number[][];

export interface MoveResult {
  board: Board;
  moved: boolean;
  scoreGained: number;
}

/** 撤销栈中的一格：一次有效移动前的完整快照（不含 best，最高分永不回退）。 */
export interface MoveSnapshot {
  board: Board;
  score: number;
  won: boolean;
  hasWon: boolean;
  over: boolean;
}

export interface GameState {
  board: Board;
  score: number;
  best: number;
  /** 当前是否应显示“胜利”覆盖层（达到 2048 且尚未点继续）。 */
  won: boolean;
  /** 本局是否已经达成过 2048；达成后继续游戏不再重复弹出胜利。 */
  hasWon: boolean;
  /** 当前是否应显示“游戏结束”覆盖层（满盘且无相邻同值）。 */
  over: boolean;
  /** 撤销栈（最新在末尾）；v2 使用并持久化，v1 也写入同一键以保持同源状态兼容。 */
  undoStack: MoveSnapshot[];
}

export type GameAction =
  | { type: 'move'; dir: Direction }
  | { type: 'undo' }
  | { type: 'new-game' }
  | { type: 'keep-playing' };

export const BOARD_SIZE = 4;
export const WIN_VALUE = 2048;
export const UNDO_LIMIT = 20;
/** 应用专属、稳定的 localStorage 键名；v1/v2 共用，保证版本切换/刷新后状态可继续。 */
export const STORAGE_KEY = 'hh-2048-game-state';

export type Rng = () => number;

export function emptyBoard(): Board {
  return Array.from({ length: BOARD_SIZE }, () => Array<number>(BOARD_SIZE).fill(0));
}

export function cloneBoard(board: Board): Board {
  return board.map((row) => [...row]);
}

interface Cell {
  row: number;
  col: number;
}

export function emptyCells(board: Board): Cell[] {
  const cells: Cell[] = [];
  for (let row = 0; row < BOARD_SIZE; row += 1) {
    for (let col = 0; col < BOARD_SIZE; col += 1) {
      if ((board[row]?.[col] ?? 0) === 0) {
        cells.push({ row, col });
      }
    }
  }
  return cells;
}

/** 在随机空位生成 2（90%）或 4（10%）；无空位时原样返回副本。 */
export function spawnTile(board: Board, rng: Rng = Math.random): Board {
  const next = cloneBoard(board);
  const cells = emptyCells(next);
  if (cells.length === 0) {
    return next;
  }
  const pick = Math.min(cells.length - 1, Math.max(0, Math.floor(rng() * cells.length)));
  const cell = cells[pick];
  if (!cell) {
    return next;
  }
  const value = rng() < 0.9 ? 2 : 4;
  const row = next[cell.row];
  if (row) {
    row[cell.col] = value;
  }
  return next;
}

function lineCoord(line: number, pos: number, dir: Direction): [number, number] {
  switch (dir) {
    case 'left':
      return [line, pos];
    case 'right':
      return [line, BOARD_SIZE - 1 - pos];
    case 'up':
      return [pos, line];
    case 'down':
      return [BOARD_SIZE - 1 - pos, line];
  }
}

function readLine(board: Board, line: number, dir: Direction): number[] {
  const values: number[] = [];
  for (let pos = 0; pos < BOARD_SIZE; pos += 1) {
    const [row, col] = lineCoord(line, pos, dir);
    values.push(board[row]?.[col] ?? 0);
  }
  return values;
}

function writeLine(board: Board, line: number, dir: Direction, values: number[]): void {
  for (let pos = 0; pos < BOARD_SIZE; pos += 1) {
    const [row, col] = lineCoord(line, pos, dir);
    const target = board[row];
    if (target) {
      target[col] = values[pos] ?? 0;
    }
  }
}

/** 对单条线做“向 dir 方向压缩 + 合并”，同一块每步最多合并一次。 */
export function slideAndMerge(line: number[]): { line: number[]; gained: number } {
  const compact = line.filter((value) => value !== 0);
  const out: number[] = [];
  let gained = 0;
  let index = 0;
  while (index < compact.length) {
    const current = compact[index] ?? 0;
    const next = compact[index + 1];
    if (next !== undefined && next === current) {
      const merged = current * 2;
      out.push(merged);
      gained += merged;
      index += 2;
    } else {
      out.push(current);
      index += 1;
    }
  }
  while (out.length < BOARD_SIZE) {
    out.push(0);
  }
  return { line: out, gained };
}

/** 执行一次移动：压缩 + 单次合并；不生成新块（由 applyMove 负责）。 */
export function move(board: Board, dir: Direction): MoveResult {
  const next = emptyBoard();
  let scoreGained = 0;
  for (let line = 0; line < BOARD_SIZE; line += 1) {
    const merged = slideAndMerge(readLine(board, line, dir));
    writeLine(next, line, dir, merged.line);
    scoreGained += merged.gained;
  }
  let moved = false;
  for (let row = 0; row < BOARD_SIZE && !moved; row += 1) {
    for (let col = 0; col < BOARD_SIZE; col += 1) {
      if ((next[row]?.[col] ?? 0) !== (board[row]?.[col] ?? 0)) {
        moved = true;
        break;
      }
    }
  }
  return { board: next, moved, scoreGained };
}

export function hasWonTile(board: Board): boolean {
  for (let row = 0; row < BOARD_SIZE; row += 1) {
    for (let col = 0; col < BOARD_SIZE; col += 1) {
      if ((board[row]?.[col] ?? 0) >= WIN_VALUE) {
        return true;
      }
    }
  }
  return false;
}

/** 是否还有合法移动：存在空位，或存在上下/左右相邻同值。 */
export function canMove(board: Board): boolean {
  for (let row = 0; row < BOARD_SIZE; row += 1) {
    for (let col = 0; col < BOARD_SIZE; col += 1) {
      const value = board[row]?.[col] ?? 0;
      if (value === 0) {
        return true;
      }
      if (col + 1 < BOARD_SIZE && value === (board[row]?.[col + 1] ?? 0)) {
        return true;
      }
      if (row + 1 < BOARD_SIZE && value === (board[row + 1]?.[col] ?? 0)) {
        return true;
      }
    }
  }
  return false;
}

export function isGameOver(board: Board): boolean {
  return !canMove(board);
}

export function createInitialBoard(rng: Rng = Math.random): Board {
  return spawnTile(spawnTile(emptyBoard(), rng), rng);
}

export function createInitialState(rng: Rng = Math.random): GameState {
  return {
    board: createInitialBoard(rng),
    score: 0,
    best: 0,
    won: false,
    hasWon: false,
    over: false,
    undoStack: [],
  };
}

/**
 * 一次完整落子：有效移动才生成新块、累加分数、更新最高分、判定胜利/结束，并压入撤销栈。
 * 无效移动 / 已有胜利或结束覆盖层时返回原状态（不生成新块、不改变分数、不压栈）。
 */
export function applyMove(state: GameState, dir: Direction, rng: Rng = Math.random): GameState {
  if (state.won || state.over) {
    return state;
  }
  const outcome = move(state.board, dir);
  if (!outcome.moved) {
    return state;
  }
  const board = spawnTile(outcome.board, rng);
  const score = state.score + outcome.scoreGained;
  const best = Math.max(state.best, score);
  const reachedWin = hasWonTile(board);
  const won = reachedWin && !state.hasWon;
  const hasWon = state.hasWon || reachedWin;
  const over = isGameOver(board);
  const snapshot: MoveSnapshot = {
    board: cloneBoard(state.board),
    score: state.score,
    won: state.won,
    hasWon: state.hasWon,
    over: state.over,
  };
  const undoStack = [...(state.undoStack ?? []), snapshot].slice(-UNDO_LIMIT);
  return { board, score, best, won, hasWon, over, undoStack };
}

/** 撤销最近一次有效移动：恢复棋盘/分数/胜终态；最高分保持历史最大值；撤销栈持久化在 state 中。 */
export function undo(state: GameState): GameState {
  const stack = state.undoStack ?? [];
  if (stack.length === 0) {
    return state;
  }
  const snapshot = stack[stack.length - 1];
  if (!snapshot) {
    return state;
  }
  return {
    board: cloneBoard(snapshot.board),
    score: snapshot.score,
    best: Math.max(state.best, snapshot.score),
    won: snapshot.won,
    hasWon: snapshot.hasWon,
    over: snapshot.over,
    undoStack: stack.slice(0, -1),
  };
}

/** 胜利后选择继续：关闭胜利覆盖层，保留棋盘/分数/最高分与撤销栈。 */
export function continueAfterWin(state: GameState): GameState {
  if (!state.won) {
    return state;
  }
  return { ...state, won: false };
}

/** 重新开始：重置棋盘、分数、胜终态与撤销栈，保留最高分。 */
export function newGame(best: number, rng: Rng = Math.random): GameState {
  return {
    board: createInitialBoard(rng),
    score: 0,
    best: Math.max(0, best),
    won: false,
    hasWon: false,
    over: false,
    undoStack: [],
  };
}

/** useReducer 使用的 reducer；随机性来自 Math.random（浏览器内），规则由纯函数测试覆盖。 */
export function gameReducer(state: GameState, action: GameAction): GameState {
  switch (action.type) {
    case 'move':
      return applyMove(state, action.dir);
    case 'undo':
      return undo(state);
    case 'new-game':
      return newGame(state.best);
    case 'keep-playing':
      return continueAfterWin(state);
    default:
      return state;
  }
}

export function serializeState(state: GameState): string {
  return JSON.stringify({
    board: state.board,
    score: state.score,
    best: state.best,
    won: state.won,
    hasWon: state.hasWon,
    over: state.over,
    undoStack: state.undoStack ?? [],
  });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function parseBoard(value: unknown): Board | null {
  if (!Array.isArray(value) || value.length !== BOARD_SIZE) {
    return null;
  }
  const board: Board = [];
  for (const rawRow of value) {
    if (!Array.isArray(rawRow) || rawRow.length !== BOARD_SIZE) {
      return null;
    }
    const row: number[] = [];
    for (const rawCell of rawRow) {
      if (typeof rawCell !== 'number' || !Number.isFinite(rawCell) || rawCell < 0) {
        return null;
      }
      if (rawCell !== 0 && (rawCell < 2 || (rawCell & (rawCell - 1)) !== 0)) {
        return null;
      }
      row.push(rawCell);
    }
    board.push(row);
  }
  return board;
}

function parseSnapshot(value: unknown): MoveSnapshot | null {
  if (!isRecord(value)) {
    return null;
  }
  const board = parseBoard(value.board);
  if (!board) {
    return null;
  }
  const score = typeof value.score === 'number' && Number.isFinite(value.score) && value.score >= 0 ? value.score : 0;
  return {
    board,
    score,
    won: value.won === true,
    hasWon: value.hasWon === true,
    over: value.over === true,
  };
}

/**
 * 解析 localStorage 中的存档；损坏/越界数据返回 null（调用方回退到全新开局）。
 * 兼容：缺少 undoStack（v1 旧存档）、多余字段、被截断的撤销栈。
 */
export function parseStoredState(raw: string | null | undefined): GameState | null {
  if (typeof raw !== 'string' || raw.trim() === '') {
    return null;
  }
  let data: unknown;
  try {
    data = JSON.parse(raw) as unknown;
  } catch {
    return null;
  }
  if (!isRecord(data)) {
    return null;
  }
  const board = parseBoard(data.board);
  if (!board) {
    return null;
  }
  const score = typeof data.score === 'number' && Number.isFinite(data.score) && data.score >= 0 ? data.score : 0;
  const bestRaw = typeof data.best === 'number' && Number.isFinite(data.best) && data.best >= 0 ? data.best : 0;
  const best = Math.max(bestRaw, score);
  const hasWon = data.hasWon === true || hasWonTile(board);
  const won = data.won === true || false;
  const over = isGameOver(board);
  const undoStack: MoveSnapshot[] = [];
  if (Array.isArray(data.undoStack)) {
    for (const rawSnapshot of data.undoStack.slice(-UNDO_LIMIT)) {
      const snapshot = parseSnapshot(rawSnapshot);
      if (snapshot) {
        undoStack.push(snapshot);
      }
    }
  }
  return { board, score, best, won: won && hasWon, hasWon, over, undoStack };
}

/** 读取 localStorage 存档；不可用/损坏时返回 null。 */
export function loadState(): GameState | null {
  try {
    return parseStoredState(window.localStorage.getItem(STORAGE_KEY));
  } catch {
    return null;
  }
}

/** 写入 localStorage 存档；隐私模式等异常不阻塞游戏。 */
export function saveState(state: GameState): void {
  try {
    window.localStorage.setItem(STORAGE_KEY, serializeState(state));
  } catch {
    // 存储不可用（如配额/隐私模式）时忽略，游戏仍可在内存中继续。
  }
}
