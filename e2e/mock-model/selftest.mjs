#!/usr/bin/env node
/**
 * mock-model 协议自测（不依赖后端/前端/Docker）。
 * 运行：`npm run mock:selftest`（e2e 目录）。会临时启动 mock server（随机高端口），
 * 用真实 HTTP + SSE 走完 2048 / 待办 / 修改 / 构建失败 / 慢速取消 / 纯文本 / 非流式 / 容错等脚本，
 * 校验 OpenAI 流式格式、工具调用参数、base64 写入命令可还原 fixture 原文、step 推断与多轮历史。
 */
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const E2E_DIR = path.resolve(__dirname, '..');
const FIXTURES = path.join(E2E_DIR, 'fixtures');
const PORT = Number(process.env.MOCK_SELFTEST_PORT || 4399);
const BASE = `http://127.0.0.1:${PORT}`;
const SLOW_CHUNKS = 4;
const SLOW_CHUNK_DELAY_MS = 160;

const failures = [];
let passed = 0;
function check(name, condition, detail = '') {
  if (condition) {
    passed += 1;
    console.log(`ok   ${name}`);
  } else {
    failures.push(`${name}${detail ? ` — ${detail}` : ''}`);
    console.log(`FAIL ${name}${detail ? ` — ${detail}` : ''}`);
  }
}

// ---------------------------------------------------------------------------
// SSE 解析（与 AgentScope 客户端等价：按 data: 行解析 JSON，忽略 [DONE]）
// ---------------------------------------------------------------------------
async function readSse(response, { onChunk } = {}) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  const events = [];
  let sawDone = false;
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    let boundary = buffer.indexOf('\n\n');
    while (boundary >= 0) {
      const rawEvent = buffer.slice(0, boundary);
      buffer = buffer.slice(boundary + 2);
      for (const line of rawEvent.split('\n')) {
        if (!line.startsWith('data:')) continue;
        const payload = line.slice(5).trim();
        if (payload === '[DONE]') {
          sawDone = true;
          continue;
        }
        if (!payload) continue;
        const parsed = JSON.parse(payload);
        events.push(parsed);
        if (onChunk) onChunk(parsed);
      }
      boundary = buffer.indexOf('\n\n');
    }
  }
  return { events, sawDone };
}

function newAccumulator() {
  return { content: '', finishReasons: [], toolCalls: new Map(), usage: null, rawChunks: [] };
}

function accumulate(acc, chunk) {
  acc.rawChunks.push(chunk);
  if (chunk.usage) acc.usage = chunk.usage;
  const choice = chunk.choices?.[0];
  if (!choice) return;
  if (choice.finish_reason) acc.finishReasons.push(choice.finish_reason);
  const delta = choice.delta || {};
  if (typeof delta.content === 'string') acc.content += delta.content;
  if (Array.isArray(delta.tool_calls)) {
    for (const tc of delta.tool_calls) {
      const index = tc.index ?? 0;
      const entry = acc.toolCalls.get(index) || { id: '', name: '', arguments: '', type: 'function' };
      if (tc.id) entry.id = tc.id;
      if (tc.type) entry.type = tc.type;
      if (tc.function?.name) entry.name = tc.function.name;
      if (typeof tc.function?.arguments === 'string') entry.arguments += tc.function.arguments;
      acc.toolCalls.set(index, entry);
    }
  }
}

function toolCallsOf(acc) {
  return [...acc.toolCalls.entries()].sort((a, b) => a[0] - b[0]).map(([, value]) => value);
}

// ---------------------------------------------------------------------------
// 工具 schema（与后端注册的 tool schema 形状一致：function.parameters）
// ---------------------------------------------------------------------------
function toolDefs(executeName = 'execute') {
  return [
    {
      type: 'function',
      function: {
        name: executeName,
        description: 'Execute a command using shell.',
        parameters: {
          type: 'object',
          properties: {
            command: { type: 'string', description: 'Command in shell syntax' },
            working_directory: { type: 'string', description: 'relative working dir' },
            timeout: { type: 'integer', description: 'timeout seconds' },
          },
          required: ['command'],
        },
      },
    },
    {
      type: 'function',
      function: {
        name: 'app_verify',
        description: 'verify build/typecheck',
        parameters: {
          type: 'object',
          properties: { type_check: { type: 'boolean' } },
        },
      },
    },
    {
      type: 'function',
      function: {
        name: 'app_console',
        description: 'collect console errors',
        parameters: { type: 'object', properties: { wait_ms: { type: 'integer' } } },
      },
    },
    {
      type: 'function',
      function: {
        name: 'app_screenshot',
        description: 'screenshot preview',
        parameters: { type: 'object', properties: { device: { type: 'string', enum: ['desktop', 'mobile'] } } },
      },
    },
    {
      type: 'function',
      function: {
        name: 'app_preview',
        description: 'ensure preview',
        parameters: { type: 'object', properties: { refresh: { type: 'boolean' } } },
      },
    },
  ];
}

// ---------------------------------------------------------------------------
// 与 AgentScope 等价的流式对话驱动：发送 messages + tools，累积 tool_calls，回填 assistant/tool 消息
// ---------------------------------------------------------------------------
async function streamOnce(messages, tools, { signal } = {}) {
  const response = await fetch(`${BASE}/v1/chat/completions`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer mock-key' },
    body: JSON.stringify({ model: 'mock-echo', messages, tools, stream: true }),
    signal,
  });
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}: ${await response.text()}`);
  }
  const acc = newAccumulator();
  const startedAt = Date.now();
  const { sawDone } = await readSse(response, { onChunk: (chunk) => accumulate(acc, chunk) });
  acc.durationMs = Date.now() - startedAt;
  acc.sawDone = sawDone;
  return acc;
}

/**
 * 模拟 AgentScope 的 ReAct 循环：每轮携带完整 messages（user + 之前 assistant tool_calls / tool 结果），
 * 直到模型返回纯文本。返回每一步的记录，便于断言 step 顺序与工具参数。
 */
async function runConversation(initialMessages, tools, { maxSteps = 12, onAssistantMessage } = {}) {
  const messages = [...initialMessages];
  const steps = [];
  for (let step = 0; step < maxSteps; step += 1) {
    const acc = await streamOnce(messages, tools);
    const calls = toolCallsOf(acc);
    const record = {
      step,
      content: acc.content,
      calls,
      finishReasons: acc.finishReasons,
      usage: acc.usage,
      sawDone: acc.sawDone,
      durationMs: acc.durationMs,
      rawChunks: acc.rawChunks,
    };
    steps.push(record);
    if (calls.length === 0) {
      break;
    }
    messages.push({
      role: 'assistant',
      content: acc.content || null,
      tool_calls: calls.map((call) => ({
        id: call.id,
        type: 'function',
        function: { name: call.name, arguments: call.arguments },
      })),
    });
    for (const call of calls) {
      let args = {};
      try {
        args = JSON.parse(call.arguments || '{}');
      } catch {
        args = {};
      }
      // 模拟工具结果：execute 返回 exit code，app_* 返回 JSON 字符串
      const result = call.name === 'execute' ? { exit_code: 0, stdout: 'ok', stderr: '' } : { ok: true };
      messages.push({ role: 'tool', tool_call_id: call.id, content: JSON.stringify(result) });
      if (onAssistantMessage) onAssistantMessage(call, args);
    }
  }
  return { steps, messages };
}

function decodeWriteCommand(command) {
  const match = /printf %s '([A-Za-z0-9+/=]+)' \| base64 -d > (\S+)\s*$/.exec(command);
  if (!match) return null;
  return { content: Buffer.from(match[1], 'base64').toString('utf8'), target: match[2] };
}

function readFixture(rel) {
  return fs.readFileSync(path.join(FIXTURES, rel), 'utf8');
}

function parseToolArgs(call) {
  try {
    return JSON.parse(call.arguments || '{}');
  } catch (error) {
    return { __parseError: String(error) };
  }
}

function describeCalls(steps) {
  return steps
    .map((s) => (s.calls.length ? s.calls.map((c) => c.name).join(',') : `text(${s.content.slice(0, 12)}…)`))
    .join(' -> ');
}

function assertToolStep(stepRecord, expectedName) {
  const calls = stepRecord.calls;
  const ok =
    calls.length === 1 &&
    calls[0].name === expectedName &&
    stepRecord.finishReasons.includes('tool_calls') &&
    stepRecord.rawChunks.every((chunk) => chunk.object === 'chat.completion.chunk') &&
    stepRecord.rawChunks.every((chunk) => typeof chunk.id === 'string' && chunk.id.length > 0) &&
    stepRecord.rawChunks.every((chunk) => typeof chunk.created === 'number') &&
    stepRecord.rawChunks.every((chunk) => chunk.choices?.[0]?.index === 0);
  return ok;
}

// ---------------------------------------------------------------------------
// 主流程
// ---------------------------------------------------------------------------
const server = spawn(process.execPath, [path.join(__dirname, 'server.mjs')], {
  env: {
    ...process.env,
    MOCK_MODEL_HOST: '127.0.0.1',
    MOCK_MODEL_PORT: String(PORT),
    MOCK_SLOW_CHUNKS: String(SLOW_CHUNKS),
    MOCK_SLOW_CHUNK_DELAY_MS: String(SLOW_CHUNK_DELAY_MS),
    MOCK_MODEL_LOG: '',
  },
  stdio: ['ignore', 'pipe', 'pipe'],
});
let serverLog = '';
server.stdout.on('data', (chunk) => {
  serverLog += chunk.toString();
});
server.stderr.on('data', (chunk) => {
  serverLog += chunk.toString();
});

async function waitForHealth(timeoutMs = 10000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const response = await fetch(`${BASE}/health`);
      if (response.ok) return true;
    } catch {
      // retry
    }
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  return false;
}

function spawnExitInfo() {
  return { pid: server.pid, exitCode: server.exitCode, logTail: serverLog.slice(-1500) };
}

async function main() {
  const healthy = await waitForHealth();
  check('server 启动并可访问 /health', healthy, JSON.stringify(spawnExitInfo()));
  if (!healthy) return;

  // ---- health / models / 404 / 405 / 400 ----------------------------------
  const health = await (await fetch(`${BASE}/health`)).json();
  check('health 描述场景与 slow 配置', health.ok === true && health.scenes.includes('2048') && health.scenes.includes('slow') && health.slow.chunks === SLOW_CHUNKS);
  const models = await (await fetch(`${BASE}/v1/models`)).json();
  check('GET /v1/models 返回 mock-echo', models.object === 'list' && models.data.some((m) => m.id === 'mock-echo'));
  const notFound = await fetch(`${BASE}/v1/unknown`);
  check('未知路由 404', notFound.status === 404);
  const badJson = await fetch(`${BASE}/v1/chat/completions`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{bad' });
  check('非法 JSON 返回 400 且带 error 结构', badJson.status === 400 && Boolean((await badJson.json()).error?.message));

  // ---- 纯文本（连通性测试）: 非流式 + 流式 --------------------------------
  {
    const plainMessages = [
      { role: 'system', content: 'You are a concise assistant. Reply in one sentence.' },
      { role: 'user', content: 'What is 2 + 2?' },
    ];
    const nonStreamRes = await fetch(`${BASE}/v1/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ model: 'mock-echo', messages: plainMessages, stream: false }),
    });
    const nonStream = await nonStreamRes.json();
    check(
      '非流式纯文本：chat.completion + content=4',
      nonStreamRes.status === 200 &&
        nonStream.object === 'chat.completion' &&
        nonStream.choices?.[0]?.message?.role === 'assistant' &&
        nonStream.choices?.[0]?.message?.content === '4' &&
        nonStream.choices?.[0]?.finish_reason === 'stop' &&
        nonStream.usage?.total_tokens > 0,
      JSON.stringify(nonStream).slice(0, 300),
    );

    const acc = await streamOnce(plainMessages, []);
    check(
      '流式纯文本：content 分片累积为 "4"、finish_reason=stop、[DONE]',
      acc.content === '4' && acc.finishReasons.includes('stop') && acc.sawDone === true && toolCallsOf(acc).length === 0,
      JSON.stringify({ content: acc.content, finish: acc.finishReasons, done: acc.sawDone }),
    );
    check(
      '流式 chunk 结构标准（id/object=chat.completion.chunk/created/model/choices[0].delta）',
      acc.rawChunks.length >= 2 &&
        acc.rawChunks.every(
          (chunk) =>
            typeof chunk.id === 'string' &&
            chunk.id.length > 0 &&
            chunk.object === 'chat.completion.chunk' &&
            typeof chunk.created === 'number' &&
            chunk.model === 'mock-echo' &&
            chunk.choices?.[0]?.index === 0 &&
            typeof chunk.choices[0].delta === 'object',
        ),
      JSON.stringify(acc.rawChunks[0]),
    );
  }

  // ---- 2048：完整脚本 ------------------------------------------------------
  {
    const tools = toolDefs();
    const prompt = '做一个可玩的 2048 网页游戏，支持方向键、WASD 和触屏滑动，带分数、最高分、重新开始，刷新后保留当前游戏和最高分。';
    const { steps } = await runConversation([{ role: 'system', content: '你是应用构建师。' }, { role: 'user', content: prompt }], tools);
    check(
      '2048 脚本顺序：3×execute → app_verify → app_console → app_preview → 最终文本',
      steps.length === 7 &&
        steps[0].calls[0]?.name === 'execute' &&
        steps[1].calls[0]?.name === 'execute' &&
        steps[2].calls[0]?.name === 'execute' &&
        steps[3].calls[0]?.name === 'app_verify' &&
        steps[4].calls[0]?.name === 'app_console' &&
        steps[5].calls[0]?.name === 'app_preview' &&
        steps[6].calls.length === 0,
      describeCalls(steps),
    );
    check(
      '2048 每个工具步 finish_reason=tool_calls 且 chunk 结构标准',
      [0, 1, 2, 3, 4, 5].every((i) => assertToolStep(steps[i], steps[i].calls[0].name)),
    );
    const execs = [0, 1, 2].map((i) => parseToolArgs(steps[i].calls[0]));
    check('execute 参数：command / working_directory=output / timeout=60', execs.every((a) => typeof a.command === 'string' && a.working_directory === 'output' && a.timeout === 60));
    const decoded = execs.map((a) => decodeWriteCommand(a.command));
    check(
      'execute 命令 base64 可还原 fixture 原文（game.ts/App.tsx/index.css）',
      Boolean(decoded[0] && decoded[1] && decoded[2]) &&
        decoded[0].target === 'src/game.ts' &&
        decoded[0].content === readFixture('2048/src/game.ts') &&
        decoded[1].target === 'src/App.tsx' &&
        decoded[1].content === readFixture('2048/src/App.tsx') &&
        decoded[2].target === 'src/index.css' &&
        decoded[2].content === readFixture('2048/src/index.css'),
      JSON.stringify(decoded?.map((d) => (d ? { target: d.target, len: d.content.length } : null))),
    );
    check(
      'execute 命令格式：mkdir -p src && printf %s <b64> | base64 -d > src/...',
      execs.every((a) => /^mkdir -p src && printf %s '[A-Za-z0-9+/=]+' \| base64 -d > src\/[A-Za-z0-9.]+$/.test(a.command)),
      execs.map((a) => a.command.slice(0, 40)).join(' | '),
    );
    check(
      '不删除 starter 旧 src/components（避免 dev server 运行中删除文件引发 HMR 404；runtime 已解除旧组件对 App 的依赖）',
      execs.every((a) => !a.command.includes('rm -rf')),
    );
    check('app_verify/app_console/app_preview 参数为 {}', [3, 4, 5].every((i) => steps[i].calls[0].arguments === '{}'));
    check(
      '最终回答包含 2048 与刷新恢复说明',
      steps[6].finishReasons.includes('stop') && steps[6].content.includes('2048') && steps[6].content.includes('刷新') && steps[6].sawDone === true,
      steps[6].content,
    );
    check(
      '工具调用 id 唯一且流式 arguments 分片可完整拼接',
      new Set(steps.slice(0, 6).map((s) => s.calls[0].id)).size === 6 &&
        steps.slice(0, 3).every((s) => {
          const first = s.rawChunks.find((c) => c.choices?.[0]?.delta?.tool_calls?.[0]?.function?.name);
          return first && first.choices[0].delta.tool_calls[0].id === s.calls[0].id && first.choices[0].delta.tool_calls[0].type === 'function';
        }),
    );
    // step 推断：已有 2 个 tool 结果时 → step=2 → 写第 3 个文件（index.css）
    {
      const history = [
        { role: 'user', content: prompt },
        { role: 'assistant', content: null, tool_calls: [{ id: 'c1', type: 'function', function: { name: 'execute', arguments: '{}' } }] },
        { role: 'tool', tool_call_id: 'c1', content: '{}' },
        { role: 'assistant', content: null, tool_calls: [{ id: 'c2', type: 'function', function: { name: 'execute', arguments: '{}' } }] },
        { role: 'tool', tool_call_id: 'c2', content: '{}' },
      ];
      const acc2 = await streamOnce(history, tools);
      const call2 = toolCallsOf(acc2)[0];
      const args2 = call2 ? parseToolArgs(call2) : {};
      const decoded2 = args2.command ? decodeWriteCommand(args2.command) : null;
      check(
        'step 推断：已有 2 个工具结果时继续写第 3 个文件 src/index.css',
        call2?.name === 'execute' && decoded2?.target === 'src/index.css' && decoded2.content === readFixture('2048/src/index.css'),
        JSON.stringify({ call: call2?.name, target: decoded2?.target }),
      );
    }
  }

  // ---- 待办 ---------------------------------------------------------------
  {
    const tools = toolDefs();
    const prompt = '做一个待办清单应用，支持添加任务、删除任务、完成勾选，并显示未完成数量；刷新后保留数据。';
    const { steps } = await runConversation([{ role: 'user', content: prompt }], tools);
    const execs = steps.slice(0, 3).map((s) => parseToolArgs(s.calls[0]));
    const decoded = execs.map((a) => decodeWriteCommand(a.command));
    check(
      '待办脚本：写 todo.ts/App.tsx/index.css → verify → console → preview → 最终文本',
      steps.length === 7 &&
        steps[3].calls[0]?.name === 'app_verify' &&
        steps[4].calls[0]?.name === 'app_console' &&
        steps[5].calls[0]?.name === 'app_preview' &&
        steps[6].calls.length === 0,
      describeCalls(steps),
    );
    check(
      '待办写入内容与 fixture 一致（含 src/todo.ts）',
      decoded[0]?.target === 'src/todo.ts' &&
        decoded[0].content === readFixture('todo/src/todo.ts') &&
        decoded[1]?.target === 'src/App.tsx' &&
        decoded[1].content === readFixture('todo/src/App.tsx') &&
        decoded[2]?.target === 'src/index.css' &&
        decoded[2].content === readFixture('todo/src/index.css'),
      JSON.stringify(decoded?.map((d) => (d ? { target: d.target, len: d.content.length } : null))),
    );
    check('待办最终回答包含待办与刷新保留', steps[6].content.includes('待办') && steps[6].content.includes('刷新'), steps[6].content);
  }

  // ---- 修改（深色 + 撤销）--------------------------------------------------
  {
    const tools = toolDefs();
    const prompt = '把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态。';
    const { steps } = await runConversation([{ role: 'user', content: prompt }], tools);
    const execs = steps.slice(0, 3).map((s) => parseToolArgs(s.calls[0]));
    const decoded = execs.map((a) => decodeWriteCommand(a.command));
    check(
      '深色+撤销场景：写 game.ts + 深色 App.tsx + 深色 index.css → app_* 自检 → 最终文本',
      steps.length === 7 &&
        steps[3].calls[0]?.name === 'app_verify' &&
        steps[4].calls[0]?.name === 'app_console' &&
        steps[5].calls[0]?.name === 'app_preview' &&
        steps[6].calls.length === 0,
      describeCalls(steps),
    );
    check(
      '深色 App.tsx 含 data-theme="dark"、undo、keep-playing，且与 dark fixture 一致',
      decoded[1]?.content === readFixture('2048-dark-undo/src/App.tsx') &&
        decoded[1].content.includes('data-theme="dark"') &&
        decoded[1].content.includes('data-testid="undo"') &&
        decoded[1].content.includes('data-testid="keep-playing"'),
    );
    check('深色 index.css 为深色主题', decoded[2]?.content === readFixture('2048-dark-undo/src/index.css') && decoded[2].content.includes('#0b1020'));
    check('game.ts 与 2048 v1 共用同一逻辑（合并规则一致）', decoded[0]?.content === readFixture('2048/src/game.ts'));
    check('修改最终回答包含深色与撤销', steps[6].content.includes('深色') && steps[6].content.includes('撤销'), steps[6].content);
  }

  // ---- 多轮：历史中含旧 2048 需求 + 新修改需求 → modify、step 从 0 开始 --------
  {
    const tools = toolDefs();
    const history = [
      { role: 'system', content: '你是应用构建师。' },
      { role: 'user', content: '做一个可玩的 2048 网页游戏，支持方向键、WASD 和触屏滑动，带分数、最高分、重新开始，刷新后保留当前游戏和最高分。' },
      { role: 'assistant', content: '已生成可玩的 2048 游戏：支持方向键、WASD、触屏滑动、分数、最高分、重新开始与刷新恢复。' },
      { role: 'user', content: '把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态。' },
    ];
    const acc = await streamOnce(history, tools);
    const call = toolCallsOf(acc)[0];
    const args = call ? parseToolArgs(call) : {};
    const decoded = args.command ? decodeWriteCommand(args.command) : null;
    check(
      '多轮修改：按最后一条 user 判定 modify，step=0 写 src/game.ts（不重放 2048 初始文件）',
      call?.name === 'execute' && decoded?.target === 'src/game.ts' && decoded.content === readFixture('2048/src/game.ts'),
      JSON.stringify({ call: call?.name, target: decoded?.target }),
    );
  }

  // ---- 构建失败场景 --------------------------------------------------------
  {
    const tools = toolDefs();
    const prompt = '做一个会触发构建失败的应用（构建失败场景）。';
    const { steps } = await runConversation([{ role: 'user', content: prompt }], tools);
    const exec = steps[0] ? parseToolArgs(steps[0].calls[0]) : {};
    const decoded = exec.command ? decodeWriteCommand(exec.command) : null;
    check(
      '构建失败脚本：execute 写坏 App.tsx → app_verify → app_console → 最终文本（共 4 步）',
      steps.length === 4 &&
        steps[0].calls[0]?.name === 'execute' &&
        steps[1].calls[0]?.name === 'app_verify' &&
        steps[2].calls[0]?.name === 'app_console' &&
        steps[3].calls.length === 0,
      describeCalls(steps),
    );
    check(
      '坏 App.tsx 为故意语法错误（未闭合函数/JSX，含“构建失败场景”），命令不误删 starter 组件',
      decoded?.target === 'src/App.tsx' &&
        decoded.content.includes('构建失败场景') &&
        !decoded.content.trimEnd().endsWith('}') &&
        !exec.command.includes('rm -rf'),
      JSON.stringify({ target: decoded?.target, tail: decoded?.content.slice(-80) }),
    );
    check('失败场景最终回答为可读说明，无 tool call', steps[3].content.includes('构建校验') && steps[3].calls.length === 0, steps[3].content);
  }

  // ---- 慢速场景（取消）-----------------------------------------------------
  {
    const tools = toolDefs();
    const prompt = '慢速生成一个 2048 游戏用于测试取消与 SSE 流。';
    const { steps } = await runConversation([{ role: 'user', content: prompt }], tools);
    const step0 = parseToolArgs(steps[0]?.calls[0] ?? {});
    const dec0 = step0.command ? decodeWriteCommand(step0.command) : null;
    const step1 = parseToolArgs(steps[1]?.calls[0] ?? {});
    const dec1 = step1.command ? decodeWriteCommand(step1.command) : null;
    const step2 = parseToolArgs(steps[2]?.calls[0] ?? {});
    const dec2 = step2.command ? decodeWriteCommand(step2.command) : null;
    check(
      'slow 脚本：先写深色 App.tsx → 长文本+game.ts → index.css → verify/console/preview → 最终文本',
      steps.length === 7 &&
        dec0?.target === 'src/App.tsx' &&
        dec0.content === readFixture('2048-dark-undo/src/App.tsx') &&
        dec1?.target === 'src/game.ts' &&
        dec2?.target === 'src/index.css' &&
        dec2.content === readFixture('2048-dark-undo/src/index.css') &&
        steps[3].calls[0]?.name === 'app_verify' &&
        steps[4].calls[0]?.name === 'app_console' &&
        steps[5].calls[0]?.name === 'app_preview' &&
        steps[6].calls.length === 0,
      describeCalls(steps),
    );
    check(
      'slow step1 流式文本分片含延迟（≥ SLOW_CHUNKS*延迟）且文本连贯',
      steps[1].content.includes('正在分析需求') &&
        steps[1].content.includes('继续处理') &&
        steps[1].durationMs >= SLOW_CHUNKS * SLOW_CHUNK_DELAY_MS - 30,
      JSON.stringify({ durationMs: steps[1].durationMs, minMs: SLOW_CHUNKS * SLOW_CHUNK_DELAY_MS, contentLen: steps[1].content.length }),
    );
    check('slow 最终回答包含慢速生成完成', steps[6].content.includes('慢速生成已完成'), steps[6].content);
  }

  // ---- step 推断：工具结果后追加 user 角色提醒（向前回退找场景）--------------
  {
    const tools = toolDefs();
    const messages = [
      { role: 'user', content: '做一个可玩的 2048 网页游戏，带分数和最高分，刷新后保留。' },
      {
        role: 'assistant',
        content: null,
        tool_calls: [{ id: 'call_x', type: 'function', function: { name: 'execute', arguments: '{"command":"echo hi","working_directory":"output"}' } }],
      },
      { role: 'tool', tool_call_id: 'call_x', content: '{"exit_code":0}' },
      { role: 'user', content: '请继续完成实现并验证。' },
    ];
    const acc = await streamOnce(messages, tools);
    const call = toolCallsOf(acc)[0];
    const args = call ? parseToolArgs(call) : {};
    const decoded = args.command ? decodeWriteCommand(args.command) : null;
    check(
      '工具结果后追加 user 提醒：仍按 2048 场景、step=1 继续写 App.tsx',
      call?.name === 'execute' && decoded?.target === 'src/App.tsx' && decoded.content === readFixture('2048/src/App.tsx'),
      JSON.stringify({ call: call?.name, target: decoded?.target }),
    );
  }

  // ---- 工具名模糊匹配（带前缀/别名）----------------------------------------
  {
    const tools = [
      { type: 'function', function: { name: 'shell_execute', parameters: { type: 'object', properties: { command: { type: 'string' } }, required: ['command'] } } },
      { type: 'function', function: { name: 'hh_app_verify', parameters: { type: 'object', properties: {} } } },
      { type: 'function', function: { name: 'hh_app_console', parameters: { type: 'object', properties: {} } } },
      { type: 'function', function: { name: 'hh_app_preview', parameters: { type: 'object', properties: {} } } },
    ];
    const prompt = '做一个待办清单应用，支持添加任务、删除任务、完成勾选，并显示未完成数量；刷新后保留数据。';
    const { steps } = await runConversation([{ role: 'user', content: prompt }], tools);
    check(
      '工具名别名/前缀：shell_execute + hh_app_verify/hh_app_console/hh_app_preview 均能解析',
      steps.length === 7 &&
        steps[0].calls[0]?.name === 'shell_execute' &&
        steps[3].calls[0]?.name === 'hh_app_verify' &&
        steps[4].calls[0]?.name === 'hh_app_console' &&
        steps[5].calls[0]?.name === 'hh_app_preview' &&
        steps[6].content.includes('待办'),
      describeCalls(steps),
    );
  }

  // ---- 缺少工具时优雅收尾（不无限循环）------------------------------------
  {
    const tools = toolDefs().filter((t) => t.function.name !== 'execute');
    const prompt = '做一个可玩的 2048 网页游戏，带分数和最高分。';
    const { steps } = await runConversation([{ role: 'user', content: prompt }], tools);
    check(
      '缺少 execute 工具：不产生 tool call，返回可读兜底文本并结束',
      steps.length === 1 && steps[0].calls.length === 0 && steps[0].content.includes('缺少工具') && steps[0].content.includes('execute'),
      JSON.stringify({ n: steps.length, calls: steps[0]?.calls, content: steps[0]?.content }),
    );
  }

  // ---- 非流式 tool_calls ---------------------------------------------------
  {
    const tools = toolDefs();
    const prompt = '做一个可玩的 2048 网页游戏，支持方向键、WASD 和触屏滑动，带分数、最高分、重新开始。';
    const response = await fetch(`${BASE}/v1/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ model: 'mock-echo', messages: [{ role: 'user', content: prompt }], tools, stream: false }),
    });
    const json = await response.json();
    const message = json.choices?.[0]?.message;
    const call = message?.tool_calls?.[0];
    const args = call ? JSON.parse(call.function.arguments) : {};
    const decoded = args.command ? decodeWriteCommand(args.command) : null;
    check(
      '非流式 tool_calls：chat.completion + message.tool_calls[0] execute，参数与内容正确',
      response.status === 200 &&
        json.object === 'chat.completion' &&
        call?.function?.name === 'execute' &&
        call?.type === 'function' &&
        typeof call?.id === 'string' &&
        json.choices?.[0]?.finish_reason === 'tool_calls' &&
        decoded?.target === 'src/game.ts' &&
        decoded.content === readFixture('2048/src/game.ts'),
      JSON.stringify({ object: json.object, call: call?.function?.name, decoded: decoded?.target }),
    );
  }

  // ---- 客户端中断：慢流被取消后服务仍健康 -----------------------------------
  {
    const tools = toolDefs();
    const controller = new AbortController();
    const prompt = '慢速生成一个 2048 游戏用于测试取消与 SSE 流。';
    const response = await fetch(`${BASE}/v1/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ model: 'mock-echo', messages: [{ role: 'user', content: prompt }], tools, stream: true }),
      signal: controller.signal,
    });
    const reader = response.body.getReader();
    // 读取部分 chunk 后中止
    const first = await reader.read();
    controller.abort();
    try {
      await reader.cancel();
    } catch {
      // ignore
    }
    await new Promise((resolve) => setTimeout(resolve, 350));
    const healthAfter = await fetch(`${BASE}/health`);
    const plainAfter = await fetch(`${BASE}/v1/chat/completions`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ model: 'mock-echo', messages: [{ role: 'user', content: 'What is 2 + 2?' }], stream: false }),
    });
    const plainJson = await plainAfter.json();
    check(
      '客户端 abort 慢流后 server 仍健康、后续请求正常',
      first.done === false && healthAfter.ok && plainAfter.ok && plainJson.choices?.[0]?.message?.content === '4',
      JSON.stringify({ firstDone: first.done, health: healthAfter.status, plain: plainAfter.status }),
    );
  }
}

let exitCode = 0;
try {
  await main();
  if (failures.length > 0) {
    exitCode = 1;
    console.log(`\nMOCK SELFTEST FAILED (${failures.length}):\n- ${failures.join('\n- ')}`);
  } else {
    console.log(`\nMOCK SELFTEST PASSED: ${passed} checks`);
  }
} catch (error) {
  exitCode = 1;
  console.error('\nMOCK SELFTEST ERROR:', error?.stack || error);
  console.error('--- server log tail ---\n', serverLog.slice(-2000));
} finally {
  try {
    server.kill('SIGTERM');
  } catch {
    // ignore
  }
}
process.exit(exitCode);
