/**
 * Playwright globalSetup：确保 mock 模型、Spring Boot 后端、Next.js 前端可用（缺失时自动拉起并记录 PID），
 * 并验证 admin 脚本化模型与真实后端→AgentScope→mock 连通性（POST /model-configs/test）。
 *
 * 环境变量：
 *  - E2E_NO_AUTOSTART=1：不自动启动服务（CI 显式启动后使用；缺失即失败并给出日志线索）。
 *  - E2E_SKIP_CONNECTIVITY_TEST=1：跳过模型连通性测试（仅调试用；默认执行）。
 *  - E2E_FRONT_SCRIPT=start|dev：覆盖前端启动脚本（默认 .next/BUILD_ID 存在时 start，否则 dev）。
 *  - HH_WORKSPACE_BASE_DIR / HH_SKILL_BASE_DIR / E2E_*_URL：与 lib/env.ts 一致。
 *  - HH_APP_TEMPLATE_PREVIEW_IDLE_TTL / HH_APP_TEMPLATE_PREVIEW_MAX_COUNT：模板预览空闲回收/LRU 上限；
 *    仅透传给由本脚本启动的后端（缺省不注入，沿用后端默认 PT30M / 4；外部已运行后端时复用、env 不生效）。
 */
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import {
  ARTIFACTS_DIR,
  BACKEND_ORIGIN,
  E2E_DIR,
  FRONT_BASE_URL,
  LOGS_DIR,
  MOCK_BASE_URL,
  NO_AUTOSTART,
  REPO_ROOT,
  SKILL_BASE_DIR,
  WORKSPACE_DIR,
} from './lib/env';
import { ensureAdminModel } from './lib/api';

interface StartedProcess {
  name: 'mock' | 'backend' | 'frontend';
  pid: number;
  command: string;
  args: string[];
  cwd: string;
  logPath: string;
  startedAt: string;
}

const PIDS_PATH = path.join(ARTIFACTS_DIR, 'pids.json');
const ENV_PATH = path.join(ARTIFACTS_DIR, 'env.json');

/**
 * 模板预览生命周期参数（设计 §4.5）：仅透传给「由 globalSetup 启动的后端」；
 * 未设置时不注入（后端沿用 application.yaml 默认值 PT30M / 4，不改变既有默认行为）。
 * 若 9090 已有外部后端在运行（复用分支），这些 env 不生效——需要短 TTL/LRU 专项时先停掉外部后端，
 * 或由外部后端启动时自行设置对应环境变量。
 */
const TEMPLATE_PREVIEW_ENV_KEYS = ['HH_APP_TEMPLATE_PREVIEW_IDLE_TTL', 'HH_APP_TEMPLATE_PREVIEW_MAX_COUNT'] as const;

function templatePreviewEnvSummary(): Record<string, string | null> {
  const summary: Record<string, string | null> = {};
  for (const key of TEMPLATE_PREVIEW_ENV_KEYS) {
    const value = process.env[key];
    summary[key] = value !== undefined && value !== '' ? value : null;
  }
  return summary;
}

function ensureDirs(): void {
  for (const dir of [ARTIFACTS_DIR, LOGS_DIR, WORKSPACE_DIR]) {
    fs.mkdirSync(dir, { recursive: true });
  }
}

function log(message: string): void {
  console.log(`[e2e-setup] ${message}`);
}

async function httpReachable(url: string, timeoutMs = 3000): Promise<{ reachable: boolean; status?: number; text?: string }> {
  try {
    const response = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
    const text = await response.text().catch(() => '');
    return { reachable: true, status: response.status, text: text.slice(0, 500) };
  } catch {
    return { reachable: false };
  }
}

async function waitFor(
  label: string,
  probe: () => Promise<boolean>,
  timeoutMs: number,
  logPath?: string,
): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let lastLogAt = 0;
  while (Date.now() < deadline) {
    if (await probe()) return;
    if (Date.now() - lastLogAt > 10_000) {
      lastLogAt = Date.now();
      log(`等待 ${label} 就绪…（已等 ${Math.round((timeoutMs - (deadline - Date.now())) / 1000)}s）`);
    }
    await new Promise((resolve) => setTimeout(resolve, 800));
  }
  let tail = '';
  if (logPath && fs.existsSync(logPath)) {
    try {
      tail = fs.readFileSync(logPath, 'utf8').slice(-2500);
    } catch {
      tail = '';
    }
  }
  throw new Error(`等待 ${label} 就绪超时（${Math.round(timeoutMs / 1000)}s）。${tail ? `\n--- 日志尾部（${logPath}）---\n${tail}` : ''}`);
}

function openLogFile(name: string): string {
  const logPath = path.join(LOGS_DIR, `${name}.log`);
  try {
    fs.writeFileSync(logPath, '', 'utf8');
  } catch {
    // ignore
  }
  return logPath;
}

function spawnService(
  name: StartedProcess['name'],
  command: string,
  args: string[],
  options: { cwd: string; env?: Record<string, string | undefined>; logPath: string },
): StartedProcess {
  const out = fs.openSync(options.logPath, 'a');
  const child = spawn(command, args, {
    cwd: options.cwd,
    env: { ...process.env, ...options.env },
    stdio: ['ignore', out, out],
    detached: process.platform !== 'win32',
    windowsHide: true,
  });
  child.unref();
  if (!child.pid) {
    throw new Error(`启动 ${name} 失败（未获得 PID）：${command} ${args.join(' ')}`);
  }
  return {
    name,
    pid: child.pid,
    command,
    args,
    cwd: options.cwd,
    logPath: options.logPath,
    startedAt: new Date().toISOString(),
  };
}

function resolveJava(): string {
  const javaHome = process.env.JAVA_HOME;
  if (javaHome) {
    const candidate = path.join(javaHome, 'bin', process.platform === 'win32' ? 'java.exe' : 'java');
    if (fs.existsSync(candidate)) return candidate;
  }
  if (process.platform === 'win32' && fs.existsSync('D:\\java\\jdk\\bin\\java.exe')) {
    return 'D:\\java\\jdk\\bin\\java.exe';
  }
  return 'java';
}

function resolveBackendJar(): string {
  const targetDir = path.join(REPO_ROOT, 'bootstrap', 'target');
  const preferred = path.join(targetDir, 'bootstrap-1.0-SNAPSHOT.jar');
  if (fs.existsSync(preferred)) return preferred;
  if (fs.existsSync(targetDir)) {
    const jars = fs
      .readdirSync(targetDir)
      .filter((file) => file.endsWith('.jar') && !file.endsWith('.original') && !file.endsWith('-sources.jar'))
      .map((file) => path.join(targetDir, file))
      .sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs);
    if (jars[0]) return jars[0];
  }
  throw new Error(
    `未找到后端可执行 jar（期望 ${preferred}）。请先执行 \`mvn -DskipTests package\`，或先手动启动后端并设置 E2E_NO_AUTOSTART=1。`,
  );
}

function resolveFrontScript(): 'start' | 'dev' {
  const override = process.env.E2E_FRONT_SCRIPT;
  if (override === 'start' || override === 'dev') return override;
  const buildId = path.join(REPO_ROOT, 'front', '.next', 'BUILD_ID');
  return fs.existsSync(buildId) ? 'start' : 'dev';
}

function npmArgs(script: string, cwd: string): { command: string; args: string[] } {
  if (process.platform === 'win32') {
    return { command: process.env.ComSpec || 'cmd.exe', args: ['/d', '/s', '/c', `npm run ${script}`] };
  }
  return { command: 'npm', args: ['run', script, '--prefix', cwd] };
}

async function main(): Promise<void> {
  ensureDirs();
  // 清理上次可能残留的 pids 文件（上次 teardown 正常会删除；异常中断时忽略）
  try {
    fs.rmSync(PIDS_PATH, { force: true });
  } catch {
    // ignore
  }
  const started: StartedProcess[] = [];

  // ---- 1. mock 模型 ------------------------------------------------------
  const mockHealth = await httpReachable(`${MOCK_BASE_URL}/health`);
  if (!mockHealth.reachable || mockHealth.status !== 200) {
    if (NO_AUTOSTART) {
      throw new Error(
        `mock 模型服务不可达（${MOCK_BASE_URL}/health），且 E2E_NO_AUTOSTART=1。请先启动 \`node e2e/mock-model/server.mjs\`。`,
      );
    }
    const logPath = openLogFile('mock');
    started.push(
      spawnService('mock', process.execPath, [path.join(E2E_DIR, 'mock-model', 'server.mjs')], {
        cwd: E2E_DIR,
        env: {
          MOCK_MODEL_HOST: '127.0.0.1',
          MOCK_MODEL_PORT: new URL(MOCK_BASE_URL).port || '4099',
          MOCK_MODEL_LOG: logPath,
        },
        logPath,
      }),
    );
    log(`已启动 mock 模型（pid=${started[started.length - 1]?.pid}），等待 ${MOCK_BASE_URL}/health …`);
    await waitFor('mock 模型', async () => (await httpReachable(`${MOCK_BASE_URL}/health`)).status === 200, 20_000, logPath);
  } else {
    log(`mock 模型已在运行：${MOCK_BASE_URL}`);
  }

  // ---- 2. 后端 ------------------------------------------------------------
  const backendHealth = await httpReachable(`${BACKEND_ORIGIN}/api/hh/user/me`);
  if (!backendHealth.reachable) {
    if (NO_AUTOSTART) {
      throw new Error(
        `后端不可达（${BACKEND_ORIGIN}/api/hh），且 E2E_NO_AUTOSTART=1。请先启动后端 jar。`,
      );
    }
    const jar = resolveBackendJar();
    const java = resolveJava();
    const logPath = openLogFile('backend');
    started.push(
      spawnService('backend', java, ['-jar', jar], {
        cwd: REPO_ROOT,
        env: {
          HH_WORKSPACE_BASE_DIR: WORKSPACE_DIR,
          HH_SKILL_BASE_DIR: SKILL_BASE_DIR,
          DB_HOST: process.env.DB_HOST || '127.0.0.1',
          DB_PORT: process.env.DB_PORT || '5432',
          REDIS_HOST: process.env.REDIS_HOST || '127.0.0.1',
          REDIS_PORT: process.env.REDIS_PORT || '6379',
          // 模板体验预览生命周期参数（可选；有默认值，不改变既有默认行为；仅当由 globalSetup 启动后端时生效）
          ...TEMPLATE_PREVIEW_ENV_KEYS.reduce<Record<string, string>>((acc, key) => {
            const value = process.env[key];
            if (value !== undefined && value !== '') acc[key] = value;
            return acc;
          }, {}),
        },
        logPath,
      }),
    );
    log(`已启动后端（pid=${started[started.length - 1]?.pid}, jar=${jar}），等待 ${BACKEND_ORIGIN}/api/hh/user/me …`);
    await waitFor(
      '后端 Spring Boot',
      async () => (await httpReachable(`${BACKEND_ORIGIN}/api/hh/user/me`)).reachable,
      240_000,
      logPath,
    );
  } else {
    log(`后端已在运行：${BACKEND_ORIGIN}（status=${backendHealth.status}）`);
  }

  // ---- 3. 前端 ------------------------------------------------------------
  const frontHealth = await httpReachable(`${FRONT_BASE_URL}/`);
  if (!frontHealth.reachable || (frontHealth.status ?? 0) >= 500) {
    if (NO_AUTOSTART) {
      throw new Error(`前端不可达（${FRONT_BASE_URL}/），且 E2E_NO_AUTOSTART=1。请先启动 Next.js 前端。`);
    }
    const script = resolveFrontScript();
    const frontDir = path.join(REPO_ROOT, 'front');
    const logPath = openLogFile('frontend');
    const { command, args } = npmArgs(script, frontDir);
    started.push(
      spawnService('frontend', command, args, {
        cwd: frontDir,
        env: { NEXT_TELEMETRY_DISABLED: '1', NODE_ENV: script === 'start' ? 'production' : 'development' },
        logPath,
      }),
    );
    log(`已启动前端（pid=${started[started.length - 1]?.pid}, npm run ${script}），等待 ${FRONT_BASE_URL}/ …`);
    await waitFor(
      'Next.js 前端',
      async () => {
        const probe = await httpReachable(`${FRONT_BASE_URL}/`, 5000);
        return probe.reachable && (probe.status ?? 0) < 500;
      },
      240_000,
      logPath,
    );
  } else {
    log(`前端已在运行：${FRONT_BASE_URL}（status=${frontHealth.status}）`);
  }

  // 写入 pids（teardown 仅清理本次 setup 启动的进程）
  fs.writeFileSync(PIDS_PATH, JSON.stringify({ started, createdAt: new Date().toISOString() }, null, 2), 'utf8');

  // ---- 4. 验证前端 /api/hh 代理 -------------------------------------------
  const proxyProbe = await httpReachable(`${FRONT_BASE_URL}/api/hh/user/me`, 8000);
  const proxyText = proxyProbe.text ?? '';
  const proxyLooksLikeJson = proxyText.includes('"code"') || proxyText.includes('"message"');
  if (!proxyProbe.reachable || !proxyLooksLikeJson) {
    throw new Error(
      `前端代理未生效：GET ${FRONT_BASE_URL}/api/hh/user/me 返回 status=${proxyProbe.status}，body=${JSON.stringify(proxyText.slice(0, 180))}（期望后端 Result JSON；检查 next.config rewrites / 流式代理）。`,
    );
  }
  log(`前端 /api/hh 代理可用（status=${proxyProbe.status}）`);

  // ---- 5. admin 脚本化模型 + 真实后端→AgentScope→mock 连通性 ----------------
  const skipConnectivity = process.env.E2E_SKIP_CONNECTIVITY_TEST === '1';
  let connectivity: string[] | null = null;
  let adminModelId = '';
  try {
    const ensured = await ensureAdminModel({ runConnectivityTest: !skipConnectivity });
    adminModelId = ensured.modelConfigId;
    connectivity = ensured.connectivity;
    log(
      `admin 脚本化模型 ${ensured.created ? '已创建' : '已复用'}并启用（id=${ensured.modelConfigId}）` +
        (connectivity ? `；真实连通性测试返回：${JSON.stringify(connectivity)}` : '；已跳过连通性测试'),
    );
  } catch (error) {
    let backendTail = '';
    const backendLog = path.join(LOGS_DIR, 'backend.log');
    if (fs.existsSync(backendLog)) {
      try {
        backendTail = fs.readFileSync(backendLog, 'utf8').slice(-1500);
      } catch {
        backendTail = '';
      }
    }
    throw new Error(
      `admin 脚本化模型/连通性检查失败：${(error as Error).message}\n检查后端 9090、mock 4099 与日志。${backendTail ? `\n--- backend.log 尾部 ---\n${backendTail}` : ''}`,
    );
  }

  const info = {
    timestamp: new Date().toISOString(),
    frontUrl: FRONT_BASE_URL,
    backendUrl: BACKEND_ORIGIN,
    mockUrl: MOCK_BASE_URL,
    workspaceDir: WORKSPACE_DIR,
    frontScript: fs.existsSync(path.join(REPO_ROOT, 'front', '.next', 'BUILD_ID')) ? 'start' : 'dev',
    adminModelId,
    connectivity,
    templatePreviewEnv: templatePreviewEnvSummary(),
    templatePreviewEnvApplied: started.some((item) => item.name === 'backend'),
    startedBySetup: started.map((item) => ({ name: item.name, pid: item.pid, logPath: item.logPath })),
  };
  fs.writeFileSync(ENV_PATH, JSON.stringify(info, null, 2), 'utf8');
  log(
    `环境就绪：front=${FRONT_BASE_URL} backend=${BACKEND_ORIGIN} mock=${MOCK_BASE_URL} workspace=${WORKSPACE_DIR}` +
      (started.length ? `；本次启动=${started.map((item) => `${item.name}:${item.pid}`).join(', ')}` : '；全部服务已在运行'),
  );
}

export default async function globalSetup(): Promise<void> {
  await main();
}
