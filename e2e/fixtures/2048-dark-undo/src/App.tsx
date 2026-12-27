import { useCallback, useEffect, useReducer, useState } from 'react';
import type { TouchEvent as ReactTouchEvent } from 'react';
import {
  createInitialState,
  gameReducer,
  loadState,
  saveState,
} from './game';
import type { Board as BoardModel, Direction } from './game';

const SWIPE_THRESHOLD = 24;

interface Point {
  x: number;
  y: number;
}

function directionForKey(event: KeyboardEvent): Direction | null {
  switch (event.key.toLowerCase()) {
    case 'arrowleft':
    case 'a':
      return 'left';
    case 'arrowright':
    case 'd':
      return 'right';
    case 'arrowup':
    case 'w':
      return 'up';
    case 'arrowdown':
    case 's':
      return 'down';
    default:
      return null;
  }
}

function swipeDirection(start: Point, end: Point): Direction | null {
  const dx = end.x - start.x;
  const dy = end.y - start.y;
  if (Math.abs(dx) < SWIPE_THRESHOLD && Math.abs(dy) < SWIPE_THRESHOLD) {
    return null;
  }
  if (Math.abs(dx) >= Math.abs(dy)) {
    return dx > 0 ? 'right' : 'left';
  }
  return dy > 0 ? 'down' : 'up';
}

function tileClass(value: number): string {
  return value > 4096 ? 'tile tile-big' : `tile tile-${value}`;
}

function formatValue(value: number): string {
  return value > 4096 ? `${Math.round(value / 1024)}k` : String(value);
}

function Tile({ row, col, value }: { row: number; col: number; value: number }) {
  return (
    <div
      className={tileClass(value)}
      data-testid="tile"
      data-row={row}
      data-col={col}
      data-value={value}
      style={{ gridRow: row + 1, gridColumn: col + 1 }}
      aria-label={`第 ${row + 1} 行第 ${col + 1} 列，数字 ${value}`}
    >
      {formatValue(value)}
    </div>
  );
}

function Board({ board }: { board: BoardModel }) {
  const tiles: { row: number; col: number; value: number }[] = [];
  for (let row = 0; row < board.length; row += 1) {
    const cells = board[row] ?? [];
    for (let col = 0; col < cells.length; col += 1) {
      const value = cells[col] ?? 0;
      if (value !== 0) {
        tiles.push({ row, col, value });
      }
    }
  }
  return (
    <div className="board" data-testid="board" role="grid" aria-label="2048 棋盘">
      {tiles.map((tile) => (
        <Tile key={`${tile.row}-${tile.col}`} row={tile.row} col={tile.col} value={tile.value} />
      ))}
    </div>
  );
}

function ScorePanel({ score, best }: { score: number; best: number }) {
  return (
    <div className="score-panel">
      <div className="score-card">
        <span className="score-label">分数</span>
        <span className="score-value" data-testid="score">
          {score}
        </span>
      </div>
      <div className="score-card score-card-best">
        <span className="score-label">最高分</span>
        <span className="score-value" data-testid="best-score">
          {best}
        </span>
      </div>
    </div>
  );
}

function Controls({
  onNewGame,
  onUndo,
  undoCount,
}: {
  onNewGame: () => void;
  onUndo: () => void;
  undoCount: number;
}) {
  return (
    <div className="controls">
      <button
        type="button"
        className="btn btn-ghost"
        data-testid="undo"
        data-undo-count={undoCount}
        onClick={onUndo}
        disabled={undoCount === 0}
        title={undoCount === 0 ? '还没有可撤销的移动' : `可撤销 ${undoCount} 步`}
      >
        撤销一步
      </button>
      <button type="button" className="btn btn-primary" data-testid="new-game" onClick={onNewGame}>
        重新开始
      </button>
    </div>
  );
}

function GameOverlay({
  won,
  over,
  onKeepPlaying,
}: {
  won: boolean;
  over: boolean;
  onKeepPlaying: () => void;
}) {
  if (!won && !over) {
    return null;
  }
  return (
    <div
      className={`overlay ${won ? 'overlay-win' : 'overlay-over'}`}
      data-testid={won ? 'game-won' : 'game-over'}
      role="status"
      aria-live="polite"
    >
      <p className="overlay-title">{won ? '你赢了！' : '游戏结束'}</p>
      <p className="overlay-desc">
        {won
          ? '已拼出 2048 方块，可以继续挑战更高分，或重新开始。'
          : '棋盘已满且没有可合并的方块了，撤销一步或重新开始吧。'}
      </p>
      {won ? (
        <button
          type="button"
          className="btn btn-primary"
          data-testid="keep-playing"
          onClick={onKeepPlaying}
        >
          继续游戏
        </button>
      ) : null}
    </div>
  );
}

function App() {
  const [state, dispatch] = useReducer(gameReducer, null, () => loadState() ?? createInitialState());
  const [touchStart, setTouchStart] = useState<Point | null>(null);
  const undoCount = state.undoStack.length;

  useEffect(() => {
    saveState(state);
  }, [state]);

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey) {
        return;
      }
      const direction = directionForKey(event);
      if (!direction) {
        return;
      }
      // 方向键 / WASD 均阻止默认行为，避免页面随按键滚动。
      event.preventDefault();
      dispatch({ type: 'move', dir: direction });
    };
    window.addEventListener('keydown', handleKeyDown, { passive: false });
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, []);

  const handleNewGame = useCallback(() => {
    dispatch({ type: 'new-game' });
  }, []);

  const handleUndo = useCallback(() => {
    dispatch({ type: 'undo' });
  }, []);

  const handleKeepPlaying = useCallback(() => {
    dispatch({ type: 'keep-playing' });
  }, []);

  const handleTouchStart = useCallback((event: ReactTouchEvent<HTMLDivElement>) => {
    const touch = event.touches[0] ?? event.changedTouches[0];
    if (touch) {
      setTouchStart({ x: touch.clientX, y: touch.clientY });
    }
  }, []);

  const handleTouchEnd = useCallback(
    (event: ReactTouchEvent<HTMLDivElement>) => {
      const start = touchStart;
      setTouchStart(null);
      if (!start) {
        return;
      }
      const touch = event.changedTouches[0] ?? event.touches[0];
      if (!touch) {
        return;
      }
      const direction = swipeDirection(start, { x: touch.clientX, y: touch.clientY });
      if (direction) {
        event.preventDefault();
        dispatch({ type: 'move', dir: direction });
      }
    },
    [touchStart],
  );

  return (
    <div className="app" data-testid="app-root" data-theme="dark">
      <div className="shell">
        <header className="hero">
          <div className="hero-copy">
            <p className="eyebrow">2048 · 深色主题</p>
            <h1 className="title">2048</h1>
            <p className="subtitle">方向键、WASD 或触屏滑动合并相同数字，拼出 2048。</p>
          </div>
          <ScorePanel score={state.score} best={state.best} />
        </header>
        <div className="toolbar">
          <p className="hint">相同数字相遇即合并，同一方块每步只合并一次；可撤销上一步，进度自动保存。</p>
          <Controls onNewGame={handleNewGame} onUndo={handleUndo} undoCount={undoCount} />
        </div>
        <div
          className="board-frame"
          onTouchStart={handleTouchStart}
          onTouchEnd={handleTouchEnd}
        >
          <Board board={state.board} />
          <GameOverlay won={state.won} over={state.over} onKeepPlaying={handleKeepPlaying} />
        </div>
        <footer className="footnote">刷新页面后棋盘、分数、最高分、胜负状态与撤销历史都会保留。</footer>
      </div>
    </div>
  );
}

export default App;
