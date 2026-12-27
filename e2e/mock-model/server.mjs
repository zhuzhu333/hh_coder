#!/usr/bin/env node
/**
 * HH Coder M1 · 脚本化模型（OpenAI 兼容 mock server）
 * ============================================================================
 * 真实性说明（见 e2e/README.md）：
 *   本文件只替换“模型调用”这一边界。E2E 中真实运行的是：Spring Boot 后端、
 *   AgentScope ReAct 工具循环、AppTools（app_verify/app_console/app_preview）、
 *   `execute` 工具沙箱、Docker 应用运行时容器、PostgreSQL/Redis、Next.js 前端、
 *   真实 Chromium 浏览器与真实 iframe 预览。mock 不做任何平台内部捷径，
 *   只按 OpenAI Chat Completions 协议返回文本与 tool_calls。
 *
 * 协议：POST /v1/chat/completions（stream=true 时 SSE；stream=false 时 JSON），
 *       GET /v1/models、GET /health。默认监听 127.0.0.1:4099。
 *
 * 行为（由请求 messages/tools 推断，不依赖跨请求状态）：
 *   - 当前需求 prompt = 最近一条带场景关键字的 role=user 文本（否则最后一条 user 文本）；
 *   - step = 该 user 消息之后已执行的工具次数（role=tool/function 计数，或 assistant tool_calls 计数取大）；
 *   - 场景：含「构建失败」→ fail；含「慢速」→ slow；含「深色」或「撤销」→ modify(2048-dark-undo)；
 *           含「待办」→ todo；含「2048」或「游戏」→ 2048；否则 plain（如连通性测试 “What is 2 + 2?” → “4”）；
 *   - 正常场景按 step 依次：execute 写 fixture 文件 → app_verify → app_console → app_preview → 最终中文总结；
 *   - fail：写语法错误 App.tsx → app_verify → app_console → 最终回答（让平台门禁失败）；
 *   - slow：先写深色 App.tsx，再流式输出约 20s 文本（便于取消/测 SSE 首事件与不缓冲），
 *           若未被取消则继续写其余文件并走 verify/console/preview 成功。
 *
 * 环境变量：
 *   MOCK_MODEL_HOST（默认 127.0.0.1）、MOCK_MODEL_PORT（默认 4099）、
 *   MOCK_MODEL_NAME（默认 mock-echo）、MOCK_MODEL_LOG（可选日志文件路径）、
 *   MOCK_SLOW_CHUNKS（默认 10）、MOCK_SLOW_CHUNK_DELAY_MS（默认 2000）。
 */
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const E2E_DIR = path.resolve(__dirname, '..');
const FIXTURES_DIR = path.join(E2E_DIR, 'fixtures');

const HOST = process.env.MOCK_MODEL_HOST || '127.0.0.1';
const PORT = Number(process.env.MOCK_MODEL_PORT || 4099);
const MODEL_NAME = process.env.MOCK_MODEL_NAME || 'mock-echo';
const LOG_FILE = process.env.MOCK_MODEL_LOG || '';
const SLOW_CHUNKS = Math.max(1, Number(process.env.MOCK_SLOW_CHUNKS || 10));
const SLOW_CHUNK_DELAY_MS = Math.max(0, Number(process.env.MOCK_SLOW_CHUNK_DELAY_MS || 2000));
const MAX_BODY_BYTES = 64 * 1024 * 1024;

// ---------------------------------------------------------------------------
// 日志
// ---------------------------------------------------------------------------

function log(message) {
  const line = `[mock-model ${new Date().toISOString()}] ${message}`;
  console.log(line);
  if (LOG_FILE) {
    try {
      fs.appendFileSync(LOG_FILE, `${line}\n`, 'utf8');
    } catch {
      // 日志写失败不影响服务
    }
  }
}

// ---------------------------------------------------------------------------
// 场景与脚本
// ---------------------------------------------------------------------------

export const SCENES = ['2048', 'todo', 'modify', 'fail', 'slow', 'plain'];

/**
 * 检测场景。顺序很重要：
 *  - fail / slow 是显式测试场景，优先于业务关键词；
 *  - 「深色」「撤销」是 2048 的修改需求（v2），优先于 2048；
 *  - 「待办」→ todo；「2048」「游戏」→ 2048；其余 plain。
 */
export function detectScene(prompt) {
  const text = String(prompt || '');
  if (text.includes('构建失败')) return 'fail';
  if (text.includes('慢速')) return 'slow';
  if (text.includes('深色') || text.includes('撤销')) return 'modify';
  if (text.includes('待办')) return 'todo';
  if (text.includes('2048') || text.includes('游戏')) return '2048';
  return 'plain';
}

function readFixture(relativePath) {
  const full = path.join(FIXTURES_DIR, relativePath);
  try {
    return fs.readFileSync(full, 'utf8');
  } catch (error) {
    throw new Error(`mock-model: 无法读取 fixture 文件 ${relativePath}: ${error.message}`);
  }
}

const FINAL_TEXTS = {
  '2048':
    '已生成可玩的 2048 游戏：支持方向键 / WASD / 触屏滑动、分数、最高分、重新开始与刷新恢复。请直接在右侧预览中体验。',
  todo: '已生成待办清单应用：支持添加、完成 / 取消完成、删除与未完成计数，刷新后数据保留。请直接在右侧预览中体验。',
  modify:
    '已把界面改为深色主题，并增加撤销上一步功能；刷新后棋盘、分数、最高分与撤销历史都会保留，原有 2048 玩法保持不变。',
  fail: '我已写入应用文件并尝试自检，但构建校验没有通过；请查看错误信息后重试。',
  slow: '慢速生成已完成：深色主题与撤销功能已写入并通过验证，预览已就绪。',
};

/** 故意语法错误的 App.tsx：tsc 构建必然失败（用于平台门禁失败场景）。 */
const BROKEN_APP = `import { useState } from 'react';

// E2E 构建失败场景（fixture）：故意缺少 JSX 闭合标签与函数闭合括号，tsc/vite 构建必然失败。
export default function App() {
  const [count, setCount] = useState(0);
  return (
    <div className="broken-app">
      <h1>构建失败场景</h1>
      <button type="button" onClick={() => setCount(count + 1)}>
        点击次数：{count}
      </button>
    </div>
`;

/**
 * 把文件内容写成 `execute` 命令：进入 output 后写相对路径。
 * 注意：不删除 starter 旧 `src/components`（runtime 已让旧组件不依赖 App.tsx；保留旧组件不会导致 tsc 失败，
 * 且避免 dev server 运行中删除文件引发 HMR 404 噪声；真实模型若自行删除也完全兼容）。
 */
export function buildWriteCommand(target, content) {
  const base64 = Buffer.from(content, 'utf8').toString('base64');
  const dir = path.posix.dirname(target);
  const parts = [];
  if (dir && dir !== '.') {
    parts.push(`mkdir -p ${dir}`);
  }
  parts.push(`printf %s '${base64}' | base64 -d > ${target}`);
  return parts.join(' && ');
}

function fixtureFiles(scene) {
  switch (scene) {
    case '2048':
      return [
        { target: 'src/game.ts', content: readFixture('2048/src/game.ts') },
        { target: 'src/App.tsx', content: readFixture('2048/src/App.tsx') },
        { target: 'src/index.css', content: readFixture('2048/src/index.css') },
      ];
    case 'todo':
      return [
        { target: 'src/todo.ts', content: readFixture('todo/src/todo.ts') },
        { target: 'src/App.tsx', content: readFixture('todo/src/App.tsx') },
        { target: 'src/index.css', content: readFixture('todo/src/index.css') },
      ];
    case 'modify':
      return [
        { target: 'src/game.ts', content: readFixture('2048/src/game.ts') },
        { target: 'src/App.tsx', content: readFixture('2048-dark-undo/src/App.tsx') },
        { target: 'src/index.css', content: readFixture('2048-dark-undo/src/index.css') },
      ];
    default:
      return [];
  }
}

function writeStep(file) {
  return {
    tool: {
      kind: 'execute',
      command: buildWriteCommand(file.target, file.content),
      target: file.target,
    },
  };
}

function appStep(kind) {
  return { tool: { kind } };
}

/**
 * 为场景生成按 step 索引的脚本。每步：{ text?: string[], chunkDelayMs?: number, tool?: {kind, command?, target?} }。
 * 没有 tool 的步骤（或最后一步）流式输出文本作为最终回答。
 */
export function scriptForScene(scene) {
  if (scene === 'fail') {
    return [
      writeStep({ target: 'src/App.tsx', content: BROKEN_APP }),
      appStep('app_verify'),
      appStep('app_console'),
      { text: [FINAL_TEXTS.fail], chunkDelayMs: 70 },
    ];
  }
  if (scene === 'slow') {
    const darkFiles = fixtureFiles('modify');
    const appFile = darkFiles.find((file) => file.target === 'src/App.tsx');
    const gameFile = darkFiles.find((file) => file.target === 'src/game.ts');
    const cssFile = darkFiles.find((file) => file.target === 'src/index.css');
    const slowTexts = [];
    for (let index = 0; index < SLOW_CHUNKS; index += 1) {
      slowTexts.push(index === 0 ? '正在分析需求并实现界面与交互：' : '继续处理深色主题、撤销栈与持久化细节，请稍候……');
    }
    const steps = [];
    if (appFile) {
      steps.push({
        text: ['好的，', '我先更新应用入口文件。'],
        chunkDelayMs: 120,
        tool: {
          kind: 'execute',
          command: buildWriteCommand(appFile.target, appFile.content),
          target: appFile.target,
        },
      });
    }
    steps.push({
      text: slowTexts,
      chunkDelayMs: SLOW_CHUNK_DELAY_MS,
      tool: gameFile
        ? {
            kind: 'execute',
            command: buildWriteCommand(gameFile.target, gameFile.content),
            target: gameFile.target,
          }
        : undefined,
    });
    if (cssFile) {
      steps.push(writeStep(cssFile));
    }
    steps.push(appStep('app_verify'), appStep('app_console'), appStep('app_preview'));
    steps.push({ text: [FINAL_TEXTS.slow], chunkDelayMs: 70 });
    return steps;
  }
  if (scene === 'plain') {
    return [{ text: ['__PLAIN__'], chunkDelayMs: 40 }];
  }
  const files = fixtureFiles(scene);
  const steps = files.map((file) => writeStep(file));
  steps.push(appStep('app_verify'), appStep('app_console'), appStep('app_preview'));
  steps.push({ text: [FINAL_TEXTS[scene] ?? '已完成。'], chunkDelayMs: 70 });
  return steps;
}

// ---------------------------------------------------------------------------
// 请求解析
// ---------------------------------------------------------------------------

function extractText(content) {
  if (typeof content === 'string') {
    return content;
  }
  if (Array.isArray(content)) {
    return content
      .map((part) => {
        if (typeof part === 'string') return part;
        if (part && typeof part === 'object') {
          if (typeof part.text === 'string') return part.text;
          if (typeof part.content === 'string') return part.content;
        }
        return '';
      })
      .filter(Boolean)
      .join('\n');
  }
  if (content && typeof content === 'object' && typeof content.text === 'string') {
    return content.text;
  }
  return '';
}

/**
 * 从 messages 推断当前 prompt 与 step：
 *  - 优先取最近一条能识别场景的 user 文本；若最后一条 user 文本本身能识别场景则直接用它；
 *  - 否则回退到最后一条 user 文本（plain，如连通性测试）；
 *  - step = 该 user 消息之后的工具调用次数（role=tool/function 数 / assistant tool_calls 数取大）。
 */
export function analyzeMessages(messages) {
  const list = Array.isArray(messages) ? messages : [];
  const userEntries = [];
  for (let index = 0; index < list.length; index += 1) {
    const message = list[index];
    if (message && message.role === 'user') {
      userEntries.push({ index, text: extractText(message.content) });
    }
  }
  let chosen = userEntries.length > 0 ? userEntries[userEntries.length - 1] : null;
  let scene = chosen ? detectScene(chosen.text) : 'plain';
  if (scene === 'plain' && userEntries.length > 1) {
    // 兼容 AgentScope/框架在工具结果后追加 user 角色提醒的情况：向前寻找最近带场景关键字的 user 文本。
    for (let i = userEntries.length - 2; i >= 0; i -= 1) {
      const candidate = userEntries[i];
      if (!candidate) continue;
      const candidateScene = detectScene(candidate.text);
      if (candidateScene !== 'plain') {
        chosen = candidate;
        scene = candidateScene;
        break;
      }
    }
  }
  const trailing = chosen ? list.slice(chosen.index + 1) : list;
  let toolMessages = 0;
  let assistantToolCalls = 0;
  for (const message of trailing) {
    if (!message || typeof message !== 'object') continue;
    if (message.role === 'tool' || message.role === 'function') {
      toolMessages += 1;
    }
    if (message.role === 'assistant' && Array.isArray(message.tool_calls) && message.tool_calls.length > 0) {
      assistantToolCalls += message.tool_calls.length;
    }
  }
  const step = Math.max(toolMessages, assistantToolCalls);
  return {
    prompt: chosen ? chosen.text : '',
    promptIndex: chosen ? chosen.index : -1,
    scene,
    step,
    userMessageCount: userEntries.length,
    messageCount: list.length,
  };
}

function collectTools(body) {
  const raw = Array.isArray(body?.tools) ? body.tools : [];
  const list = [];
  for (const entry of raw) {
    if (!entry || typeof entry !== 'object') continue;
    const fn = entry.function && typeof entry.function === 'object' ? entry.function : entry;
    const name = typeof fn.name === 'string' ? fn.name : '';
    if (!name) continue;
    list.push({
      name,
      description: typeof fn.description === 'string' ? fn.description : '',
      parameters: fn.parameters && typeof fn.parameters === 'object' ? fn.parameters : {},
    });
  }
  return list;
}

const TOOL_CANDIDATES = {
  execute: ['execute', 'shell_execute', 'shellExecute', 'execute_command', 'run_command', 'run_shell', 'bash', 'shell'],
  app_verify: ['app_verify', 'appVerify', 'verify_app'],
  app_console: ['app_console', 'appConsole', 'console_app'],
  app_preview: ['app_preview', 'appPreview', 'preview_app'],
  app_screenshot: ['app_screenshot', 'appScreenshot', 'screenshot_app'],
};

function resolveTool(toolDefs, kind) {
  const candidates = TOOL_CANDIDATES[kind] || [kind];
  const names = toolDefs.map((tool) => tool.name);
  for (const candidate of candidates) {
    const exact = toolDefs.find((tool) => tool.name === candidate);
    if (exact) return exact;
  }
  for (const candidate of candidates) {
    const lower = candidate.toLowerCase();
    const fuzzy = toolDefs.find((tool) => {
      const name = tool.name.toLowerCase();
      return name === lower || name.endsWith(`_${lower}`) || name.endsWith(lower);
    });
    if (fuzzy) return fuzzy;
  }
  // 兜底：任何 app_ 前缀工具都能顶替缺失的 app_* 步骤，避免死循环
  if (kind.startsWith('app_')) {
    return toolDefs.find((tool) => tool.name.toLowerCase().startsWith('app_')) || null;
  }
  return null;
}

function defaultForSchema(schema) {
  if (!schema || typeof schema !== 'object') return null;
  if (schema.default !== undefined) return schema.default;
  if (Array.isArray(schema.enum) && schema.enum.length > 0) return schema.enum[0];
  if (Array.isArray(schema.anyOf) && schema.anyOf.length > 0) return defaultForSchema(schema.anyOf[0]);
  switch (schema.type) {
    case 'string':
      return '';
    case 'number':
    case 'integer':
      return 0;
    case 'boolean':
      return false;
    case 'array':
      return [];
    case 'object':
      return {};
    default:
      return null;
  }
}

function fillRequired(toolDef, args) {
  const parameters = toolDef?.parameters || {};
  const required = Array.isArray(parameters.required) ? parameters.required : [];
  const properties = parameters.properties && typeof parameters.properties === 'object' ? parameters.properties : {};
  const result = { ...args };
  for (const key of required) {
    if (result[key] !== undefined) continue;
    result[key] = defaultForSchema(properties[key]);
  }
  return result;
}

// ---------------------------------------------------------------------------
// 响应构造
// ---------------------------------------------------------------------------

let requestCounter = 0;

function baseFor(body) {
  requestCounter += 1;
  return {
    id: `chatcmpl-mock-${Date.now().toString(36)}-${requestCounter}`,
    created: Math.floor(Date.now() / 1000),
    model: typeof body?.model === 'string' && body.model ? body.model : MODEL_NAME,
  };
}

function estimateUsage(messages, text) {
  let promptChars = 0;
  try {
    promptChars = JSON.stringify(messages ?? []).length;
  } catch {
    promptChars = 0;
  }
  const promptTokens = Math.max(1, Math.ceil(promptChars / 4));
  const completionTokens = Math.max(1, Math.ceil(String(text ?? '').length / 2));
  return {
    prompt_tokens: promptTokens,
    completion_tokens: completionTokens,
    total_tokens: promptTokens + completionTokens,
  };
}

function sseChunk(base, delta, finishReason, usage) {
  const payload = {
    id: base.id,
    object: 'chat.completion.chunk',
    created: base.created,
    model: base.model,
    choices: [{ index: 0, delta, finish_reason: finishReason ?? null }],
  };
  if (usage) {
    payload.usage = usage;
  }
  return `data: ${JSON.stringify(payload)}\n\n`;
}

function sendJson(res, status, payload) {
  const text = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(text),
    'Cache-Control': 'no-store',
  });
  res.end(text);
}

function sendError(res, status, message, type = 'invalid_request_error', code = 'mock_error') {
  sendJson(res, status, { error: { message, type, code } });
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** 拆分 arguments 为 1~3 个分片（大 payload 分片以验证流式增量拼接；小 payload 一次发完）。 */
function splitArguments(argsJson) {
  if (argsJson.length <= 8192) return [argsJson];
  const parts = 3;
  const size = Math.ceil(argsJson.length / parts);
  const chunks = [];
  for (let index = 0; index < argsJson.length; index += size) {
    chunks.push(argsJson.slice(index, index + size));
  }
  return chunks;
}

function buildToolPayload(stepInfo, toolDefs, analysis, logPrefix) {
  const step = stepInfo;
  if (!step || !step.tool) {
    return { kind: 'text', text: null };
  }
  const kind = step.tool.kind;
  let toolDef = resolveTool(toolDefs, kind);
  if (!toolDef) {
    log(`${logPrefix} 警告：请求 tools 中缺少 ${kind}（现有：${toolDefs.map((t) => t.name).join(',') || '无'}）`);
    return { kind: 'missing-tool', missing: kind };
  }
  let args;
  if (kind === 'execute') {
    if (!step.tool.command) {
      log(`${logPrefix} 警告：execute 步骤缺少 command`);
      return { kind: 'missing-tool', missing: 'execute-command' };
    }
    args = { command: step.tool.command, working_directory: 'output', timeout: 60 };
  } else {
    args = {};
  }
  args = fillRequired(toolDef, args);
  return {
    kind: 'tool',
    toolName: toolDef.name,
    argsJson: JSON.stringify(args),
    target: step.tool.target,
    summary: kind === 'execute' ? `write ${step.tool.target ?? 'file'}` : kind,
  };
}

/** 流式：文本分片 →（可选）tool_call 分片 → finish_reason → [DONE]。返回是否完整写完。 */
async function streamResponse(res, base, { textChunks, chunkDelayMs, toolCall }) {
  let aborted = false;
  const onClose = () => {
    if (!res.writableEnded) aborted = true;
  };
  res.on('close', onClose);
  const alive = () => !aborted && !res.destroyed && !res.writableEnded;
  const write = (frame) => {
    if (!alive()) return false;
    try {
      res.write(frame);
      return true;
    } catch {
      aborted = true;
      return false;
    }
  };

  let sentRole = false;
  let textPreview = '';
  const chunks = Array.isArray(textChunks) ? textChunks : [];
  for (const part of chunks) {
    if (chunkDelayMs > 0) {
      await sleep(chunkDelayMs);
    }
    if (!alive()) return false;
    const delta = sentRole ? { content: part } : { role: 'assistant', content: part };
    sentRole = true;
    textPreview += part;
    if (!write(sseChunk(base, delta, null))) return false;
  }

  let finishReason = 'stop';
  if (toolCall) {
    finishReason = 'tool_calls';
    if (!alive()) return false;
    const firstDelta = {
      tool_calls: [
        {
          index: 0,
          id: toolCall.callId,
          type: 'function',
          function: { name: toolCall.toolName, arguments: '' },
        },
      ],
    };
    if (!sentRole) {
      firstDelta.role = 'assistant';
      firstDelta.content = '';
      sentRole = true;
    }
    if (!write(sseChunk(base, firstDelta, null))) return false;
    for (const fragment of splitArguments(toolCall.argsJson)) {
      if (!alive()) return false;
      const delta = { tool_calls: [{ index: 0, function: { arguments: fragment } }] };
      if (!write(sseChunk(base, delta, null))) return false;
    }
  }

  if (!alive()) return false;
  const usage = estimateUsage([], `${textPreview}${toolCall ? toolCall.argsJson : ''}`);
  if (!write(sseChunk(base, {}, finishReason, usage))) return false;
  if (!write('data: [DONE]\n\n')) return false;
  if (!res.writableEnded) res.end();
  return true;
}

/** 非流式：返回完整 JSON（chat.completion）。 */
function sendCompletion(res, base, { text, toolCall }) {
  const message = { role: 'assistant', content: text ?? '' };
  let finishReason = 'stop';
  if (toolCall) {
    finishReason = 'tool_calls';
    message.content = text ?? '';
    message.tool_calls = [
      {
        id: toolCall.callId,
        type: 'function',
        function: { name: toolCall.toolName, arguments: toolCall.argsJson },
      },
    ];
  }
  const usage = estimateUsage([], `${text ?? ''}${toolCall ? toolCall.argsJson : ''}`);
  sendJson(res, 200, {
    id: base.id,
    object: 'chat.completion',
    created: base.created,
    model: base.model,
    choices: [{ index: 0, message, finish_reason: finishReason, logprobs: null }],
    usage,
  });
}

// ---------------------------------------------------------------------------
// 路由处理
// ---------------------------------------------------------------------------

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (chunk) => {
      total += chunk.length;
      if (total > MAX_BODY_BYTES) {
        reject(new Error('request body too large'));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', (error) => reject(error));
  });
}

async function handleChatCompletions(req, res) {
  const startedAt = Date.now();
  let raw;
  try {
    raw = await readBody(req);
  } catch (error) {
    sendError(res, 413, `failed to read request body: ${error.message}`);
    return;
  }
  let body;
  try {
    body = raw ? JSON.parse(raw) : {};
  } catch {
    sendError(res, 400, 'request body is not valid JSON');
    return;
  }
  const messages = Array.isArray(body.messages) ? body.messages : [];
  const analysis = analyzeMessages(messages);
  const toolDefs = collectTools(body);
  const stream = body.stream === true;
  const scene = analysis.scene;
  const script = scriptForScene(scene);
  const stepInfo = script[analysis.step] ?? null;
  const prefix = `scene=${scene} step=${analysis.step} stepCount=${script.length} stream=${stream}`;
  log(
    `POST /v1/chat/completions ${prefix} msgs=${analysis.messageCount} tools=[${toolDefs.map((t) => t.name).join(',')}] prompt="${analysis.prompt.replace(/\s+/g, ' ').slice(0, 80)}"`,
  );

  const base = baseFor(body);
  const callId = `call_mock_${Date.now().toString(36)}_${requestCounter}`;
  let plan;
  if (stepInfo && stepInfo.tool) {
    const payload = buildToolPayload(stepInfo, toolDefs, analysis, `[${prefix}]`);
    if (payload.kind === 'tool') {
      plan = {
        kind: 'tool',
        toolName: payload.toolName,
        argsJson: payload.argsJson,
        callId,
        textChunks: stepInfo.text ?? [],
        chunkDelayMs: stepInfo.chunkDelayMs ?? 0,
        text: (stepInfo.text ?? []).join(''),
      };
      log(`  -> step ${analysis.step}: tool_call ${payload.toolName} (${payload.summary})`);
    } else {
      const fallback = `脚本化模型无法继续执行（缺少工具：${payload.missing}）。`;
      plan = {
        kind: 'text',
        text: fallback,
        textChunks: [fallback],
        chunkDelayMs: 40,
        toolName: null,
        argsJson: null,
        callId,
      };
      log(`  -> step ${analysis.step}: fallback text (missing tool ${payload.missing})`);
    }
  } else if (stepInfo && Array.isArray(stepInfo.text)) {
    let finalText;
    if (scene === 'plain') {
      const prompt = analysis.prompt;
      finalText = /2\s*\+\s*2|what is 2/i.test(prompt) ? '4' : '好的，已完成。';
    } else {
      finalText = stepInfo.text.join('');
    }
    plan = {
      kind: 'text',
      text: finalText,
      textChunks: [finalText],
      chunkDelayMs: stepInfo.chunkDelayMs ?? 60,
      toolName: null,
      argsJson: null,
      callId,
    };
    log(`  -> step ${analysis.step}: final text "${finalText.replace(/\s+/g, ' ').slice(0, 60)}"`);
  } else {
    // 超出脚本步数：安全收尾，返回最终文本
    const finalText = scene === 'plain' ? '好的，已完成。' : FINAL_TEXTS[scene] ?? '已完成。';
    plan = {
      kind: 'text',
      text: finalText,
      textChunks: [finalText],
      chunkDelayMs: 40,
      toolName: null,
      argsJson: null,
      callId,
    };
    log(`  -> step ${analysis.step}: beyond script, final text`);
  }

  const toolCall =
    plan.kind === 'tool' ? { callId: plan.callId, toolName: plan.toolName, argsJson: plan.argsJson } : null;

  try {
    if (stream) {
      res.writeHead(200, {
        'Content-Type': 'text/event-stream; charset=utf-8',
        'Cache-Control': 'no-cache, no-transform',
        Connection: 'keep-alive',
        'X-Accel-Buffering': 'no',
      });
      res.flushHeaders?.();
      const ok = await streamResponse(res, base, {
        textChunks: plan.textChunks ?? [],
        chunkDelayMs: plan.chunkDelayMs ?? 0,
        toolCall,
      });
      log(`  <- ${ok ? 'stream finished' : 'client aborted'} in ${Date.now() - startedAt}ms`);
    } else {
      sendCompletion(res, base, { text: plan.text ?? '', toolCall });
      log(`  <- json in ${Date.now() - startedAt}ms`);
    }
  } catch (error) {
    log(`  !! handler error: ${error?.message || error}`);
    if (!res.headersSent) {
      sendError(res, 500, `mock model internal error: ${error?.message || 'unknown'}`, 'server_error', 'mock_internal');
    } else if (!res.writableEnded) {
      try {
        res.end();
      } catch {
        // ignore
      }
    }
  }
}

function handleModels(res) {
  const ids = [...new Set([MODEL_NAME, 'mock-echo'])];
  sendJson(res, 200, {
    object: 'list',
    data: ids.map((id) => ({ id, object: 'model', created: 1700000000, owned_by: 'hh-coder-mock' })),
  });
}

function handleHealth(res) {
  sendJson(res, 200, {
    ok: true,
    service: 'hh-coder-mock-model',
    model: MODEL_NAME,
    scenes: SCENES,
    slow: { chunks: SLOW_CHUNKS, chunkDelayMs: SLOW_CHUNK_DELAY_MS, totalMs: SLOW_CHUNKS * SLOW_CHUNK_DELAY_MS },
    fixturesDir: FIXTURES_DIR,
    uptimeSec: Math.round(process.uptime()),
  });
}

const server = http.createServer((req, res) => {
  let pathname = '/';
  try {
    pathname = new URL(req.url || '/', `http://${req.headers.host || '127.0.0.1'}`).pathname;
  } catch {
    pathname = '/';
  }
  const method = (req.method || 'GET').toUpperCase();
  const normalized = pathname.replace(/\/+$/, '') || '/';

  if (method === 'OPTIONS') {
    res.writeHead(204, {
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
      'Access-Control-Allow-Headers': 'Content-Type, Authorization',
    });
    res.end();
    return;
  }

  if (method === 'GET' && (normalized === '/health' || normalized === '/healthz')) {
    handleHealth(res);
    return;
  }
  if (method === 'GET' && (normalized === '/v1/models' || normalized === '/models')) {
    handleModels(res);
    return;
  }
  if (method === 'POST' && (normalized === '/v1/chat/completions' || normalized === '/chat/completions')) {
    handleChatCompletions(req, res).catch((error) => {
      log(`unhandled error: ${error?.stack || error}`);
      if (!res.headersSent) sendError(res, 500, 'unhandled mock error', 'server_error', 'mock_internal');
    });
    return;
  }
  if (method === 'GET' && normalized === '/') {
    sendJson(res, 200, {
      service: 'hh-coder-mock-model',
      endpoints: ['GET /health', 'GET /v1/models', 'POST /v1/chat/completions'],
    });
    return;
  }
  if (!['GET', 'POST'].includes(method)) {
    sendError(res, 405, `method ${method} not allowed`);
    return;
  }
  sendError(res, 404, `no mock route for ${method} ${pathname}`, 'invalid_request_error', 'not_found');
});

server.on('clientError', (error, socket) => {
  try {
    socket.end('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
  } catch {
    // ignore
  }
});

server.listen(PORT, HOST, () => {
  log(`listening on http://${HOST}:${PORT} model=${MODEL_NAME} slow=${SLOW_CHUNKS}x${SLOW_CHUNK_DELAY_MS}ms fixtures=${FIXTURES_DIR}`);
});

function shutdown(signal) {
  log(`received ${signal}, shutting down`);
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 1500).unref();
}
process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
