/**
 * 2048 fixture 纯逻辑单元测试。
 * 运行：`node --test fixtures/2048/game.test.ts`（Node 24 原生 TypeScript 执行；e2e `npm run test:fixtures`）。
 *
 * 覆盖：开局/合并一次/计分/有效移动才生成/最高分/结束/胜利可继续/撤销（含跨刷新持久化）/解析容错。
 * 这些断言保证 E2E 浏览器交互所依赖的规则本身正确；E2E 再通过真实 iframe + localStorage 验证集成行为。
 */
import assert from 'node:assert/strict';
import { test } from 'node:test';

import {
  BOARD_SIZE,
  STORAGE_KEY,
  UNDO_LIMIT,
  WIN_VALUE,
  applyMove,
  canMove,
  continueAfterWin,
  createInitialBoard,
  createInitialState,
  emptyBoard,
  gameReducer,
  hasWonTile,
  isGameOver,
  move,
  newGame,
  parseStoredState,
  serializeState,
  slideAndMerge,
  spawnTile,
  undo,
} from './src/game.ts';
import type { Board, GameState, MoveSnapshot } from './src/game.ts';

const ZERO_ROW = [0, 0, 0, 0];

function board(...rows: number[][]): Board {
  const result = emptyBoard();
  for (let r = 0; r < BOARD_SIZE; r += 1) {
    for (let c = 0; c < BOARD_SIZE; c += 1) {
      const row = result[r];
      if (row) {
        row[c] = rows[r]?.[c] ?? 0;
      }
    }
  }
  return result;
}

function makeState(partial: Partial<GameState> & { board: Board }): GameState {
  return {
    score: 0,
    best: 0,
    won: false,
    hasWon: false,
    over: false,
    undoStack: [],
    ...partial,
  };
}

/** 按顺序返回给定值；耗尽后重复最后一个，便于确定性构造随机源。 */
function seq(...values: number[]): () => number {
  let index = 0;
  return () => {
    const fallback = values[values.length - 1] ?? 0;
    const value = values[index] ?? fallback;
    index += 1;
    return value;
  };
}

/** 若被调用则失败的 rng：用于证明无效移动/无空位时不会生成新块。 */
function forbiddenRng(): () => number {
  return () => {
    throw new Error('rng should not be called');
  };
}

function tilesOf(b: Board): { row: number; col: number; value: number }[] {
  const tiles: { row: number; col: number; value: number }[] = [];
  for (let r = 0; r < BOARD_SIZE; r += 1) {
    for (let c = 0; c < BOARD_SIZE; c += 1) {
      const value = b[r]?.[c] ?? 0;
      if (value !== 0) {
        tiles.push({ row: r, col: c, value });
      }
    }
  }
  return tiles;
}

function tileCount(b: Board): number {
  return tilesOf(b).length;
}

const DEAD_BOARD = board(
  [2, 4, 8, 16],
  [4, 8, 16, 32],
  [8, 16, 32, 64],
  [16, 32, 64, 128],
);

// ---------------------------------------------------------------------------
// 常量与开局
// ---------------------------------------------------------------------------

test('常量：4x4、2048 胜利、稳定存储键、撤销上限', () => {
  assert.equal(BOARD_SIZE, 4);
  assert.equal(WIN_VALUE, 2048);
  assert.equal(STORAGE_KEY, 'hh-2048-game-state');
  assert.equal(UNDO_LIMIT, 20);
});

test('开局：4x4 棋盘、恰好 2 块、值为 2 或 4、位置不重叠', () => {
  const initial = createInitialBoard(seq(0, 0));
  assert.equal(initial.length, 4);
  assert.ok(initial.every((row) => row.length === 4));
  const tiles = tilesOf(initial);
  assert.equal(tiles.length, 2);
  for (const tile of tiles) {
    assert.ok(tile.value === 2 || tile.value === 4, `unexpected tile value ${tile.value}`);
  }
  assert.notDeepEqual([tiles[0]?.row, tiles[0]?.col], [tiles[1]?.row, tiles[1]?.col]);

  const high = createInitialBoard(seq(0.95, 0.95, 0.95, 0.95));
  const highTiles = tilesOf(high);
  assert.equal(highTiles.length, 2);
  assert.deepEqual(
    highTiles.map((tile) => tile.value),
    [4, 4],
  );

  const state = createInitialState(seq(0, 0));
  assert.equal(state.score, 0);
  assert.equal(state.best, 0);
  assert.equal(state.won, false);
  assert.equal(state.hasWon, false);
  assert.equal(state.over, false);
  assert.deepEqual(state.undoStack, []);
});

test('spawnTile：2/4 概率区间、无空位不变且不调用 rng', () => {
  const two = spawnTile(emptyBoard(), seq(0, 0));
  assert.deepEqual(tilesOf(two), [{ row: 0, col: 0, value: 2 }]);

  const four = spawnTile(emptyBoard(), seq(0, 0.95));
  assert.deepEqual(tilesOf(four), [{ row: 0, col: 0, value: 4 }]);

  const full = spawnTile(DEAD_BOARD, forbiddenRng());
  assert.deepEqual(full, DEAD_BOARD);
  assert.notEqual(full, DEAD_BOARD, '应返回副本而不是同一引用');

  const last = spawnTile(emptyBoard(), seq(1, 0));
  assert.deepEqual(tilesOf(last), [{ row: 3, col: 3, value: 2 }]);
});

// ---------------------------------------------------------------------------
// 合并与移动
// ---------------------------------------------------------------------------

test('单线合并：2 2 2 2 左移为 4 4（同一块每步只合并一次，不产生 8）', () => {
  assert.deepEqual(slideAndMerge([2, 2, 2, 2]), { line: [4, 4, 0, 0], gained: 8 });
  assert.deepEqual(slideAndMerge([2, 2, 4, 0]), { line: [4, 4, 0, 0], gained: 4 });
  assert.deepEqual(slideAndMerge([4, 4, 4, 0]), { line: [8, 4, 0, 0], gained: 8 });
  assert.deepEqual(slideAndMerge([2, 0, 2, 0]), { line: [4, 0, 0, 0], gained: 4 });
  assert.deepEqual(slideAndMerge([2, 4, 8, 16]), { line: [2, 4, 8, 16], gained: 0 });
  assert.deepEqual(slideAndMerge([0, 0, 0, 0]), { line: [0, 0, 0, 0], gained: 0 });
});

test('move：2 2 2 2 向左 → 4 4 0 0；向右 → 0 0 4 4；上下同理', () => {
  const row = board([2, 2, 2, 2]);
  const left = move(row, 'left');
  assert.deepEqual(left.board, board([4, 4, 0, 0]));
  assert.equal(left.moved, true);
  assert.equal(left.scoreGained, 8);
  assert.deepEqual(row, board([2, 2, 2, 2]), '不得原地修改输入棋盘');

  const right = move(row, 'right');
  assert.deepEqual(right.board, board([0, 0, 4, 4]));
  assert.equal(right.moved, true);
  assert.equal(right.scoreGained, 8);

  const col = board([2, 0, 0, 0], [2, 0, 0, 0], [2, 0, 0, 0], [2, 0, 0, 0]);
  const up = move(col, 'up');
  assert.deepEqual(up.board, board([4, 0, 0, 0], [4, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0]));
  assert.equal(up.moved, true);
  assert.equal(up.scoreGained, 8);

  const down = move(col, 'down');
  assert.deepEqual(down.board, board([0, 0, 0, 0], [0, 0, 0, 0], [4, 0, 0, 0], [4, 0, 0, 0]));
  assert.equal(down.moved, true);
  assert.equal(down.scoreGained, 8);
});

test('move：跨行/跨列互不影响，合计得分正确', () => {
  const b = board([2, 2, 4, 0], [4, 4, 4, 0], [2, 0, 2, 0], [0, 0, 0, 0]);
  const result = move(b, 'left');
  assert.deepEqual(
    result.board,
    board([4, 4, 0, 0], [8, 4, 0, 0], [4, 0, 0, 0], [0, 0, 0, 0]),
  );
  assert.equal(result.scoreGained, 4 + 8 + 4);
  assert.equal(result.moved, true);
});

test('move：已压缩且无相邻同值时 moved=false', () => {
  const result = move(DEAD_BOARD, 'left');
  assert.equal(result.moved, false);
  assert.equal(result.scoreGained, 0);
  assert.deepEqual(result.board, DEAD_BOARD);
});

// ---------------------------------------------------------------------------
// 有效移动才生成新块 + 计分 + 最高分
// ---------------------------------------------------------------------------

test('有效移动才生成新块：合并后空位生成 2 或 4，tile 数正确', () => {
  const base = makeState({ board: board([2, 2, 2, 2]) });
  // rng: 选第一个空位 (0,2)，值为 2
  const spawnedTwo = applyMove(base, 'left', seq(0, 0));
  assert.deepEqual(
    spawnedTwo.board,
    board([4, 4, 2, 0]),
  );
  assert.equal(spawnedTwo.score, 8);
  assert.equal(spawnedTwo.best, 8);
  assert.equal(tileCount(spawnedTwo.board), 3);
  assert.equal(spawnedTwo.undoStack.length, 1);

  // rng: 选第一个空位 (0,2)，值为 4
  const spawnedFour = applyMove(base, 'left', seq(0, 0.95));
  assert.deepEqual(
    spawnedFour.board,
    board([4, 4, 4, 0]),
  );
  assert.equal(spawnedFour.score, 8);
  assert.equal(tileCount(spawnedFour.board), 3);
});

test('无效移动不生成新块、不加分、不压撤销栈、不调用 rng', () => {
  const state = makeState({ board: DEAD_BOARD, score: 20, best: 20 });
  const afterLeft = applyMove(state, 'left', forbiddenRng());
  assert.equal(afterLeft, state, '无效移动应原样返回状态');
  assert.deepEqual(afterLeft.board, DEAD_BOARD);
  assert.equal(afterLeft.score, 20);
  assert.equal(afterLeft.undoStack.length, 0);

  const afterUp = applyMove(state, 'up', forbiddenRng());
  assert.equal(afterUp, state);
  assert.deepEqual(afterUp.board, DEAD_BOARD);
});

test('计分累加与最高分：两连步分数 8 → 16；最高分取历史最大', () => {
  const start = makeState({ board: board([2, 2, 0, 0], [2, 2, 0, 0]) });
  const step1 = applyMove(start, 'left', seq(0, 0));
  assert.equal(step1.score, 8);
  assert.equal(step1.best, 8);
  assert.deepEqual(step1.board, board([4, 2, 0, 0], [4, 0, 0, 0]));
  assert.equal(step1.undoStack.length, 1);

  const step2 = applyMove(step1, 'down', seq(0, 0));
  assert.equal(step2.score, 16);
  assert.equal(step2.best, 16);
  assert.deepEqual(step2.board, board([2, 0, 0, 0], ZERO_ROW, ZERO_ROW, [8, 2, 0, 0]));
  assert.equal(step2.undoStack.length, 2);

  // 此前最高分更高时不被超越前覆盖
  const withHigh = makeState({ board: board([2, 2, 0, 0]), score: 20, best: 50 });
  const kept = applyMove(withHigh, 'left', seq(0, 0));
  assert.equal(kept.score, 24);
  assert.equal(kept.best, 50);

  // 超过后更新最高分
  const exceed = makeState({ board: board([2, 2, 0, 0]), score: 48, best: 50 });
  const updated = applyMove(exceed, 'left', seq(0, 0));
  assert.equal(updated.score, 52);
  assert.equal(updated.best, 52);
});

// ---------------------------------------------------------------------------
// 结束与胜利
// ---------------------------------------------------------------------------

test('结束判定：满盘无相邻同值结束；有相邻同值/空位/纵向同值可继续', () => {
  assert.equal(canMove(DEAD_BOARD), false);
  assert.equal(isGameOver(DEAD_BOARD), true);

  const horizontalPair = board([2, 2, 8, 16], [4, 8, 16, 32], [8, 16, 32, 64], [16, 32, 64, 128]);
  assert.equal(canMove(horizontalPair), true);
  assert.equal(isGameOver(horizontalPair), false);

  const verticalPair = board([2, 4, 8, 16], [2, 8, 16, 32], [8, 16, 32, 64], [16, 32, 64, 128]);
  assert.equal(canMove(verticalPair), true);
  assert.equal(isGameOver(verticalPair), false);

  const withGap = board([2, 4, 8, 16], [4, 8, 16, 32], [8, 16, 32, 64], [16, 32, 0, 128]);
  assert.equal(canMove(withGap), true);
  assert.equal(isGameOver(withGap), false);
});

test('触发结束：唯一可合并的一步落子后满盘且无相邻同值 → over=true，覆盖层语义正确', () => {
  // 左移前：row0 = 8 8 8 32（唯一合并 8+8=16），其余行已左压缩且无相邻同值。
  // 左移后 row0 = 16 8 32 0，唯一空位 (0,3)；生成 2 或 4 后满盘无相邻同值 → 结束。
  const preOver = board([8, 8, 8, 32], [8, 32, 16, 32], [32, 16, 8, 16], [16, 8, 32, 8]);
  assert.equal(isGameOver(preOver), false);

  for (const spawnValue of [2, 4]) {
    const rng = spawnValue === 2 ? seq(0, 0) : seq(0, 0.95);
    const state = applyMove(makeState({ board: preOver }), 'left', rng);
    assert.equal(state.over, true);
    assert.equal(state.won, false);
    assert.equal(state.score, 16);
    assert.equal(tileCount(state.board), 16);
    assert.deepEqual(state.board[0], [16, 8, 32, spawnValue]);
    assert.equal(isGameOver(state.board), true);
    // 已结束后再操作应被忽略
    assert.equal(applyMove(state, 'left', forbiddenRng()), state);
    assert.equal(applyMove(state, 'down', forbiddenRng()), state);
  }
});

test('胜利：合并出 2048 时 won=true 且 hasWon=true；继续后可继续玩且不重复弹胜利', () => {
  const nearWin = makeState({ board: board([1024, 1024, 0, 0]) });
  const won = applyMove(nearWin, 'left', seq(0, 0));
  assert.equal(won.won, true);
  assert.equal(won.hasWon, true);
  assert.equal(hasWonTile(won.board), true);
  assert.equal(won.score, 2048);
  assert.equal(won.best, 2048);
  assert.deepEqual(won.board[0], [2048, 2, 0, 0]);
  // 胜利覆盖层显示期间棋盘操作被忽略
  assert.equal(applyMove(won, 'right', forbiddenRng()), won);

  const continued = continueAfterWin(won);
  assert.equal(continued.won, false);
  assert.equal(continued.hasWon, true);
  assert.equal(continued.board, won.board, '继续游戏不应改动棋盘');
  assert.equal(continueAfterWin(continued), continued, '未处于胜利态时幂等');

  // 继续后仍可正常移动；再次合成 2048 也不重复弹胜利
  const again = applyMove(
    makeState({
      board: board([1024, 1024, 0, 0]),
      hasWon: true,
      best: 2048,
      score: 100,
    }),
    'left',
    seq(0, 0),
  );
  assert.equal(again.won, false);
  assert.equal(again.hasWon, true);
  assert.equal(again.score, 100 + 2048);
  assert.equal(again.best, 2148);
});

test('newGame：重置棋盘/分数/胜终态/撤销栈，保留最高分', () => {
  const old = makeState({
    board: board([1024, 1024, 0, 0]),
    score: 4096,
    best: 8192,
    won: true,
    hasWon: true,
    undoStack: [
      { board: board([2, 2, 0, 0]), score: 4, won: false, hasWon: false, over: false },
    ],
  });
  const fresh = newGame(old.best, seq(0, 0));
  assert.equal(fresh.best, 8192);
  assert.equal(fresh.score, 0);
  assert.equal(fresh.won, false);
  assert.equal(fresh.hasWon, false);
  assert.equal(fresh.over, false);
  assert.deepEqual(fresh.undoStack, []);
  assert.equal(tileCount(fresh.board), 2);
  assert.deepEqual(fresh.board, createInitialBoard(seq(0, 0)));
});

// ---------------------------------------------------------------------------
// 撤销（v2 深色主题 fixture 使用；规则与 v1 共用本模块）
// ---------------------------------------------------------------------------

test('撤销：恢复最近一次有效移动前的棋盘/分数/结束态，最高分不回退', () => {
  const start = makeState({
    board: board([2, 2, 0, 0]),
    score: 12,
    best: 12,
    undoStack: [],
  });
  const moved = applyMove(start, 'left', seq(0, 0));
  assert.equal(moved.score, 16);
  assert.equal(moved.best, 16);
  assert.deepEqual(moved.board, board([4, 2, 0, 0]));
  assert.equal(moved.undoStack.length, 1);

  const restored = undo(moved);
  assert.deepEqual(restored.board, board([2, 2, 0, 0]));
  assert.equal(restored.score, 12);
  assert.equal(restored.best, 16, '最高分保留历史最大值');
  assert.equal(restored.over, false);
  assert.equal(restored.won, false);
  assert.deepEqual(restored.undoStack, []);
  assert.deepEqual(moved.board, board([4, 2, 0, 0]), 'undo 不修改原状态');

  // 空栈时幂等返回原状态
  assert.equal(undo(restored), restored);
});

test('撤销：可撤销结束步（复活）且最高分保留、结束覆盖层消失', () => {
  const preOver = board([8, 8, 8, 32], [8, 32, 16, 32], [32, 16, 8, 16], [16, 8, 32, 8]);
  const moved = applyMove(makeState({ board: preOver, best: 0 }), 'left', seq(0, 0));
  assert.equal(moved.over, true);
  assert.equal(moved.best, 16);

  const revived = undo(moved);
  assert.deepEqual(revived.board, preOver);
  assert.equal(revived.over, false);
  assert.equal(revived.score, 0);
  assert.equal(revived.best, 16);
  assert.equal(isGameOver(revived.board), false);
  // 复活后可继续移动
  const next = applyMove(revived, 'left', seq(0, 0));
  assert.equal(next.score, 16);
  assert.equal(next.over, true);
});

test('撤销：撤销胜利步回到未胜利态；多步撤销按栈后进先出', () => {
  const nearWin = makeState({ board: board([1024, 1024, 0, 0]) });
  const won = applyMove(nearWin, 'left', seq(0, 0));
  assert.equal(won.won, true);
  const back = undo(won);
  assert.deepEqual(back.board, board([1024, 1024, 0, 0]));
  assert.equal(back.won, false);
  assert.equal(back.hasWon, false);
  assert.equal(back.score, 0);
  assert.equal(back.best, 2048);

  const s0 = makeState({ board: board([2, 2, 0, 0], [2, 2, 0, 0]) });
  const s1 = applyMove(s0, 'left', seq(0, 0));
  const s2 = applyMove(s1, 'down', seq(0, 0));
  assert.equal(s2.undoStack.length, 2);
  const u1 = undo(s2);
  assert.deepEqual(u1.board, s1.board);
  assert.equal(u1.score, s1.score);
  assert.equal(u1.undoStack.length, 1);
  const u2 = undo(u1);
  assert.deepEqual(u2.board, s0.board);
  assert.equal(u2.score, 0);
  assert.equal(u2.undoStack.length, 0);
});

test('撤销栈：最多保留 UNDO_LIMIT 条，超出丢弃最旧快照', () => {
  const snapshots: MoveSnapshot[] = [];
  for (let i = 0; i < UNDO_LIMIT + 5; i += 1) {
    snapshots.push({
      board: board([2, 2, 0, 0]),
      score: i,
      won: false,
      hasWon: false,
      over: false,
    });
  }
  const state = makeState({ board: board([2, 2, 0, 0]), score: 100, best: 100, undoStack: snapshots });
  const moved = applyMove(state, 'left', seq(0, 0));
  assert.equal(moved.undoStack.length, UNDO_LIMIT);
  // 共 26 条（0..24 + 本次 100），保留最后 20 条：最旧 6 条被丢弃
  assert.equal(moved.undoStack[0]?.score, 6);
  assert.equal(moved.undoStack[UNDO_LIMIT - 1]?.score, 100);
  assert.deepEqual(moved.undoStack[UNDO_LIMIT - 1]?.board, board([2, 2, 0, 0]));
});

// ---------------------------------------------------------------------------
// 持久化（localStorage 存档序列化/容错）
// ---------------------------------------------------------------------------

test('持久化：serialize/parse 往返一致，含撤销栈与胜终态', () => {
  const state = makeState({
    board: board([4, 4, 2, 0], [0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0]),
    score: 8,
    best: 16,
    won: false,
    hasWon: false,
    over: false,
    undoStack: [{ board: board([2, 2, 2, 2]), score: 0, won: false, hasWon: false, over: false }],
  });
  const raw = serializeState(state);
  assert.equal(typeof raw, 'string');
  const parsed = parseStoredState(raw);
  assert.deepEqual(parsed, state);

  const won = applyMove(makeState({ board: board([1024, 1024, 0, 0]) }), 'left', seq(0, 0));
  const parsedWon = parseStoredState(serializeState(won));
  assert.deepEqual(parsedWon, won);
  assert.equal(parsedWon?.won, true);
});

test('持久化容错：缺失/损坏/非法数据回退 null；旧版缺 undoStack 兼容；非法撤销栈条目被丢弃', () => {
  assert.equal(parseStoredState(null), null);
  assert.equal(parseStoredState(''), null);
  assert.equal(parseStoredState('{not json'), null);
  assert.equal(parseStoredState('[]'), null);
  assert.equal(parseStoredState(JSON.stringify({ board: [[1, 2, 3, 4]] })), null);
  assert.equal(
    parseStoredState(JSON.stringify({ board: [[2, 2, 2, 2], [0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 5]] })),
    null,
    '非 2 的幂/非法值应拒绝',
  );
  assert.equal(
    parseStoredState(JSON.stringify({ board: [[-2, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0]] })),
    null,
  );

  // v1 旧存档：没有 undoStack，best 缺失时回退 0
  const legacy = parseStoredState(
    JSON.stringify({ board: board([2, 4, 0, 0]), score: 12, best: 30, won: false, hasWon: false, over: false }),
  );
  assert.deepEqual(legacy, {
    board: board([2, 4, 0, 0]),
    score: 12,
    best: 30,
    won: false,
    hasWon: false,
    over: false,
    undoStack: [],
  });

  // 额外字段忽略；撤销栈中损坏条目被丢弃，合法条目保留
  const mixed = parseStoredState(
    JSON.stringify({
      board: board([2, 2, 0, 0]),
      score: 0,
      best: 0,
      won: false,
      hasWon: false,
      over: false,
      extra: 'ignored',
      undoStack: [
        'garbage',
        { board: board([4, 4, 0, 0]), score: 8, won: false, hasWon: false, over: false },
        { board: [[2]], score: 0 },
      ],
    }),
  );
  assert.equal(mixed?.undoStack.length, 1);
  assert.deepEqual(mixed?.undoStack[0]?.board, board([4, 4, 0, 0]));

  // 结束状态按棋盘重算：满盘无相邻同值 → over=true
  const recomputed = parseStoredState(
    JSON.stringify({ board: DEAD_BOARD, score: 4, best: 4, won: false, hasWon: false, over: false }),
  );
  assert.equal(recomputed?.over, true);
  assert.equal(recomputed?.best, 4);

  // 已有 2048 棋子时 hasWon 自动为 true，且 best 不低于 score
  const withWinTile = parseStoredState(
    JSON.stringify({ board: board([2048, 0, 0, 0]), score: 3000, best: 10, won: false, hasWon: false, over: false }),
  );
  assert.equal(withWinTile?.hasWon, true);
  assert.equal(withWinTile?.best, 3000);
});

// ---------------------------------------------------------------------------
// reducer
// ---------------------------------------------------------------------------

test('gameReducer：move/undo/new-game/keep-playing 行为', () => {
  const initial = makeState({ board: board([2, 2, 2, 2]), best: 40 });
  const moved = gameReducer(initial, { type: 'move', dir: 'left' });
  assert.equal(moved.score, 8);
  assert.equal(moved.best, 40, '未超过历史最高分时保持 40');
  assert.equal(moved.board[0]?.[0], 4);
  assert.equal(moved.board[0]?.[1], 4);
  assert.equal(moved.undoStack.length, 1);

  const undone = gameReducer(moved, { type: 'undo' });
  assert.deepEqual(undone.board, board([2, 2, 2, 2]));
  assert.equal(undone.score, 0);
  assert.equal(undone.best, 40);

  const restarted = gameReducer({ ...moved, best: 123 }, { type: 'new-game' });
  assert.equal(restarted.best, 123);
  assert.equal(restarted.score, 0);
  assert.equal(tileCount(restarted.board), 2);
  assert.equal(restarted.undoStack.length, 0);

  const wonState = makeState({ board: board([2048, 2, 0, 0]), won: true, hasWon: true, best: 2048, score: 2048 });
  const kept = gameReducer(wonState, { type: 'keep-playing' });
  assert.equal(kept.won, false);
  assert.equal(kept.hasWon, true);
  assert.equal(kept.score, 2048);
});
