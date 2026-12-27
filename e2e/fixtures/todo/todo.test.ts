/**
 * 待办 fixture 纯逻辑单元测试。
 * 运行：`node --test fixtures/todo/todo.test.ts`（Node 24 原生 TypeScript；e2e `npm run test:fixtures`）。
 *
 * 覆盖：非空添加/空白拒绝/完成切换/删除/未完成计数/顺序/持久化与容错/XSS 文本按普通字符串处理。
 */
import assert from 'node:assert/strict';
import { test } from 'node:test';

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
} from './src/todo.ts';
import type { TodoState } from './src/todo.ts';

function add(state: TodoState, text: string, id: string, now = 1000): TodoState {
  return todoReducer(state, { type: 'add', text, id, now });
}

test('常量：稳定存储键与最大长度', () => {
  assert.equal(STORAGE_KEY, 'hh-todo-state-v1');
  assert.equal(MAX_TEXT_LENGTH, 120);
  assert.deepEqual(createInitialState(), { todos: [] });
});

test('添加：非空任务追加到末尾并去除首尾空白', () => {
  let state = createInitialState();
  state = add(state, '  买牛奶  ', 'a', 1000);
  state = add(state, '写周报', 'b', 1001);
  assert.equal(state.todos.length, 2);
  assert.deepEqual(state.todos[0], { id: 'a', text: '买牛奶', done: false, createdAt: 1000 });
  assert.deepEqual(state.todos[1], { id: 'b', text: '写周报', done: false, createdAt: 1001 });
  assert.equal(remainingCount(state.todos), 2);
});

test('添加：空白/仅空白/超长（截断）/重复 ID 被正确处理', () => {
  const empty = createInitialState();
  assert.equal(add(empty, '', 'a'), empty, '空字符串应被拒绝');
  assert.equal(add(empty, '   ', 'b'), empty, '纯空白应被拒绝');
  assert.equal(add(empty, '\t\n  \n', 'c'), empty, '制表符/换行应被拒绝');
  assert.equal(empty.todos.length, 0);

  const long = 'x'.repeat(MAX_TEXT_LENGTH + 30);
  const added = add(empty, long, 'long');
  assert.equal(added.todos.length, 1);
  assert.equal(added.todos[0]?.text.length, MAX_TEXT_LENGTH);

  // 重复 id 不覆盖已有任务
  const dup = add(added, '另一个任务', 'long');
  assert.equal(dup, added);
  assert.equal(dup.todos.length, 1);
  // 空 id 拒绝
  assert.equal(add(added, '任务', '   '), added);
});

test('完成/取消完成：只切换目标任务，其他任务不变', () => {
  let state = add(createInitialState(), '买牛奶', 'a', 1);
  state = add(state, '写周报', 'b', 2);
  state = add(state, '健身', 'c', 3);

  const afterToggle = todoReducer(state, { type: 'toggle', id: 'b' });
  assert.deepEqual(
    afterToggle.todos.map((todo) => [todo.id, todo.done]),
    [
      ['a', false],
      ['b', true],
      ['c', false],
    ],
  );
  assert.equal(remainingCount(afterToggle.todos), 2);

  // 取消完成
  const undone = todoReducer(afterToggle, { type: 'toggle', id: 'b' });
  assert.deepEqual(
    undone.todos.map((todo) => todo.done),
    [false, false, false],
  );
  assert.equal(remainingCount(undone.todos), 3);

  // 不存在的 id 不改变状态
  assert.equal(todoReducer(undone, { type: 'toggle', id: 'nope' }), undone);
  assert.equal(todoReducer(afterToggle, { type: 'toggle', id: 'nope' }), afterToggle);
});

test('删除：移除目标任务；不存在的 id 幂等', () => {
  let state = add(createInitialState(), '买牛奶', 'a', 1);
  state = add(state, '写周报', 'b', 2);
  state = add(state, '健身', 'c', 3);

  const removed = todoReducer(state, { type: 'remove', id: 'b' });
  assert.deepEqual(
    removed.todos.map((todo) => todo.id),
    ['a', 'c'],
  );
  assert.equal(remainingCount(removed.todos), 2);

  const removeFirst = todoReducer(state, { type: 'remove', id: 'a' });
  assert.deepEqual(
    removeFirst.todos.map((todo) => todo.id),
    ['b', 'c'],
  );

  assert.equal(todoReducer(state, { type: 'remove', id: 'missing' }), state);
});

test('未完成计数：添加/完成/取消完成/删除/清除已完成', () => {
  let state = createInitialState();
  assert.equal(remainingCount(state.todos), 0);

  state = add(state, '任务1', 'a', 1);
  state = add(state, '任务2', 'b', 2);
  state = add(state, '任务3', 'c', 3);
  assert.equal(remainingCount(state.todos), 3);

  state = todoReducer(state, { type: 'toggle', id: 'a' });
  state = todoReducer(state, { type: 'toggle', id: 'c' });
  assert.equal(remainingCount(state.todos), 1);

  state = todoReducer(state, { type: 'remove', id: 'b' });
  assert.equal(remainingCount(state.todos), 0);
  assert.equal(state.todos.length, 2);

  state = todoReducer(state, { type: 'toggle', id: 'a' });
  assert.equal(remainingCount(state.todos), 1);

  const cleared = todoReducer(state, { type: 'clear-completed' });
  assert.deepEqual(
    cleared.todos.map((todo) => todo.id),
    ['a'],
  );
  assert.equal(remainingCount(cleared.todos), 1);
  assert.equal(todoReducer(cleared, { type: 'clear-completed' }), cleared);
});

test('持久化：serialize/parse 往返一致（任务与完成状态保留）', () => {
  let state = createInitialState();
  state = add(state, '买牛奶', 'a', 111);
  state = add(state, '写周报', 'b', 222);
  state = todoReducer(state, { type: 'toggle', id: 'a' });
  const raw = serializeState(state);
  assert.equal(typeof raw, 'string');
  assert.deepEqual(parseStoredState(raw), state);
  assert.deepEqual(parseStoredState(raw)?.todos.map((todo) => todo.done), [true, false]);
});

test('持久化容错：损坏/非法结构返回 null；损坏单条被丢弃；文本按普通字符串处理', () => {
  assert.equal(parseStoredState(null), null);
  assert.equal(parseStoredState(''), null);
  assert.equal(parseStoredState('not-json'), null);
  assert.equal(parseStoredState('[]'), null);
  assert.equal(parseStoredState(JSON.stringify({})), null);
  assert.equal(parseStoredState(JSON.stringify({ todos: 'nope' })), null);

  const mixed = parseStoredState(
    JSON.stringify({
      todos: [
        { id: 'a', text: '合法任务', done: true, createdAt: 5 },
        null,
        { id: '', text: '空 id', done: false },
        { id: 'b', text: '   ', done: false },
        { id: 'c', text: '缺字段任务' },
        { id: 'a', text: '重复 id', done: false },
      ],
    }),
  );
  assert.deepEqual(mixed, {
    todos: [
      { id: 'a', text: '合法任务', done: true, createdAt: 5 },
      { id: 'c', text: '缺字段任务', done: false, createdAt: 0 },
    ],
  });

  // 类似 HTML/脚本的文本按普通字符串保存，不做任何解析或执行
  const xss = add(createInitialState(), '<img src=x onerror="window.__pwned=1"> <b>粗体</b>', 'x', 9);
  const roundTrip = parseStoredState(serializeState(xss));
  assert.equal(roundTrip?.todos[0]?.text, '<img src=x onerror="window.__pwned=1"> <b>粗体</b>');
  assert.equal(normalizeText('  a  b  '), 'a  b');
});

test('createTodoId：生成非空且互不相同的 ID', () => {
  const ids = new Set<string>();
  for (let i = 0; i < 50; i += 1) {
    const id = createTodoId();
    assert.equal(typeof id, 'string');
    assert.ok(id.length > 0);
    ids.add(id);
  }
  assert.equal(ids.size, 50);
});
