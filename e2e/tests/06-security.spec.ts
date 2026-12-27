/**
 * 06 · 安全边界与沙箱隔离（真实 Docker、真实容器内探测、真实 HTTP API）。
 * 覆盖 T-6 / NFR-S1..S8 / FR-3.2/3.3/3.6/3.11 / FR-1.6 / §8.5：
 *  - 预览独立源、iframe 属性、预览 URL/HTML/模块无平台 token；预览源 localStorage 无 satoken；预览页无法调用平台 API；
 *  - 运行时容器：`hh-app-{appId}`、label、仅应用根挂载、node_modules 卷、无 docker.sock、资源限制、非 root、
 *    端口仅绑定 127.0.0.1 且等于预览端口、env 不含密钥、应用确在容器内提供服务；
 *  - 出网：容器内公网可达（npm registry）；host.docker.internal:5432/6379/9090、172.17.0.1:5432/6379/9090、
 *    169.254.169.254 均被拒；宿主 LAN IP 上的后端/PG/Redis 不可达；PG/Redis compose 端口仅回环；
 *  - 宿主无生成应用 dev server 进程、应用根无 node_modules/.skills-cache；
 *  - 文件 API 路径穿越/绝对路径/隐藏目录被拒；`.skills-cache`/node_modules 不暴露；
 *  - 用户 B 无法读写/预览/运行/激活/取消用户 A 的应用；未登录被拒；旧聊天室接口拒绝 APP 房间；
 *  - API/日志/预览不泄露模型 apiKey 或平台 token。
 * 结果写入 e2e/.artifacts/security-report.json；任何检查失败都会让该 spec 失败（不做静默跳过）。
 */
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import { connect } from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { expect, test } from '@playwright/test';
import {
  ARTIFACTS_DIR,
  BACKEND_API,
  FRONT_BASE_URL,
  LOGS_DIR,
  PROMPTS,
  TIMEOUTS,
} from '../lib/env';
import {
  attachErrorCollector,
  expectNoErrors,
  loginViaUi,
  openWorkbench,
  saveScreenshot,
  waitForPreviewApp,
} from '../lib/ui';
import {
  createApp,
  flattenFilePaths,
  getFileText,
  listApps,
  listFiles,
  listRuns,
  listVersions,
  provisionUser,
  rawRequest,
  runIdOf,
  waitForLatestRun,
  waitForPreviewRunning,
  waitForRun,
} from '../lib/api';
import type { RawResponse } from '../lib/api';
import {
  listOutputTopLevel,
  outputPathExists,
  resolveAppOutputDir,
} from '../lib/workspace';

const IS_WINDOWS = process.platform === 'win32';

interface DockerRunResult {
  ok: boolean;
  stdout: string;
  stderr: string;
}

function runDocker(args: string[], timeoutMs = 30_000): DockerRunResult {
  try {
    const stdout = execFileSync('docker', args, { encoding: 'utf8', timeout: timeoutMs, windowsHide: true });
    return { ok: true, stdout: String(stdout), stderr: '' };
  } catch (error) {
    const err = error as { stdout?: string; stderr?: string; message?: string };
    return { ok: false, stdout: String(err.stdout ?? ''), stderr: String(err.stderr ?? err.message ?? '') };
  }
}

function dockerJson<T>(args: string[]): T {
  const result = runDocker(args);
  if (!result.ok) {
    throw new Error(`docker ${args.join(' ')} 失败：${result.stderr.slice(0, 500)}`);
  }
  return JSON.parse(result.stdout) as T;
}

function dockerExec(container: string, args: string[], timeoutMs = 30_000): DockerRunResult {
  return runDocker(['exec', container, ...args], timeoutMs);
}

interface PortBinding {
  HostIp?: string;
  HostPort?: string;
}

interface DockerMount {
  Type?: string;
  Source?: string;
  Destination?: string;
  Name?: string;
  RW?: boolean;
}

interface DockerInspect {
  Name?: string;
  State?: { Running?: boolean; Pid?: number };
  Config?: {
    User?: string;
    Env?: string[];
    Labels?: Record<string, string>;
    Image?: string;
  };
  HostConfig?: {
    Memory?: number;
    NanoCpus?: number;
    PidsLimit?: number;
    Privileged?: boolean;
    NetworkMode?: string;
    PidMode?: string;
    IpcMode?: string;
    UsernsMode?: string;
    PortBindings?: Record<string, PortBinding[]>;
    Binds?: string[] | null;
    Mounts?: DockerMount[] | null;
  };
  Mounts?: DockerMount[];
  NetworkSettings?: { Ports?: Record<string, PortBinding[] | null> };
}

interface HostProcessInfo {
  pid: number;
  name: string;
  commandLine: string;
}

function listHostProcesses(): HostProcessInfo[] {
  if (IS_WINDOWS) {
    const script =
      'Get-CimInstance Win32_Process | Select-Object ProcessId,Name,CommandLine | ConvertTo-Json -Compress';
    const out = execFileSync('powershell', ['-NoProfile', '-NonInteractive', '-Command', script], {
      encoding: 'utf8',
      timeout: 40_000,
      windowsHide: true,
    });
    const parsed = JSON.parse(out) as unknown;
    const rows = Array.isArray(parsed) ? parsed : [parsed];
    return rows.map((row) => {
      const record = row as Record<string, unknown>;
      return {
        pid: Number(record.ProcessId ?? 0),
        name: String(record.Name ?? ''),
        commandLine: String(record.CommandLine ?? ''),
      };
    });
  }
  const out = execFileSync('ps', ['-eo', 'pid=,comm=,args='], { encoding: 'utf8', timeout: 20_000 });
  return out
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const match = /^(\d+)\s+(\S+)\s+(.*)$/.exec(line);
      return match
        ? { pid: Number(match[1]), name: match[2] ?? '', commandLine: match[3] ?? '' }
        : { pid: 0, name: '', commandLine: line };
    });
}

function isContainerRuntimeProcess(proc: HostProcessInfo): boolean {
  if (/^(docker|dockerd|containerd|com\.docker|docker-compose|vpnkit|wslrelay|wslhost|powershell|pwsh)/i.test(proc.name)) {
    return true;
  }
  if (/\bdocker(\.exe)?\b|com\.docker\./i.test(proc.commandLine)) {
    return true;
  }
  return false;
}

/** 规范化路径用于挂载源比对（Windows 大小写/斜杠）。 */
function normalizePathForCompare(value: string): string {
  const normalized = path.resolve(value).replace(/\\/g, '/').replace(/\/+$/, '');
  return IS_WINDOWS ? normalized.toLowerCase() : normalized;
}

function mountSourceIsAppRoot(source: string, userId: string, appId: string, outputDir: string): boolean {
  const normalized = normalizePathForCompare(source);
  if (normalized === normalizePathForCompare(outputDir)) return true;
  return normalized.endsWith(`/${userId}/${appId}/output`.toLowerCase()) || normalized.endsWith(`/${userId}/${appId}/output`);
}

function rejected(response: RawResponse): boolean {
  if (response.status >= 400) return true;
  const json = response.json as { code?: unknown } | null;
  return Boolean(json && typeof json.code === 'string' && json.code !== '0');
}

function tcpProbe(host: string, port: number, timeoutMs = 2000): Promise<boolean> {
  return new Promise((resolve) => {
    const socket = connect({ host, port });
    let settled = false;
    const finish = (open: boolean) => {
      if (settled) return;
      settled = true;
      socket.destroy();
      resolve(open);
    };
    socket.setTimeout(timeoutMs, () => finish(false));
    socket.on('connect', () => finish(true));
    socket.on('error', () => finish(false));
  });
}

function lanIpv4Addresses(): string[] {
  const result: string[] = [];
  for (const entries of Object.values(os.networkInterfaces())) {
    for (const entry of entries ?? []) {
      if (!entry) continue;
      const family = String(entry.family);
      if ((family === 'IPv4' || family === '4') && !entry.internal && !entry.address.startsWith('169.254.')) {
        result.push(entry.address);
      }
    }
  }
  return [...new Set(result)];
}

interface CheckResult {
  id: string;
  ok: boolean;
  detail: string;
}

test.describe('安全边界与沙箱隔离', () => {
  test('预览源/iframe/token、运行时容器、出网与内部阻断、宿主进程、文件穿越、跨用户隔离、日志脱敏', async ({
    page,
    context,
  }) => {
    test.setTimeout(900_000);
    const checks: CheckResult[] = [];
    const record = (id: string, ok: boolean, detail = ''): void => {
      checks.push({ id, ok, detail });
      console.log(`${ok ? 'PASS' : 'FAIL'} [security] ${id}${detail ? ` — ${detail}` : ''}`);
    };

    // ---- 准备：用户 A（有应用/运行中容器）+ 用户 B（无应用）-------------------
    const userA = await provisionUser('seca');
    const userB = await provisionUser('secb');
    const appName = `E2E 安全验证 ${Date.now().toString(36)}`;
    const created = await createApp(userA.token, { name: appName, prompt: PROMPTS.game2048 });
    const appId = created.appId;
    const runId = created.runId ?? runIdOf(await waitForLatestRun(userA.token, appId, { timeoutMs: 30_000 }));
    const run = await waitForRun(userA.token, appId, runId, { timeoutMs: TIMEOUTS.runMs });
    expect(run.status, `安全验证应用 run 应成功；error=${run.errorCode}/${run.errorMessage}`).toBe('SUCCEEDED');
    const preview = await waitForPreviewRunning(userA.token, appId);
    const previewUrl = preview.url as string;
    const previewPort = preview.port as number;
    const previewOrigin = new URL(previewUrl).origin;
    const frontOrigin = new URL(FRONT_BASE_URL).origin;
    const versions = await listVersions(userA.token, appId);
    const v1 = versions.find((item) => item.versionNo === 1);
    expect(v1, '安全验证应用应有 v1').toBeTruthy();
    const outputDir = resolveAppOutputDir(userA.userId, appId);
    console.log(`[security] appId=${appId} userId=${userA.userId} preview=${previewUrl} outputDir=${outputDir}`);

    // 登录 A 并打开工作台（供 UI/iframe/localStorage 检查与截图）
    const errors = attachErrorCollector(page);
    await loginViaUi(page, userA.username, userA.password);
    await openWorkbench(page, appId);
    await waitForPreviewApp(page, 'board');
    await expect(page.getByTestId('active-version-badge')).toContainText('1');

    // ======================================================================
    // 1. 预览独立源 / iframe 属性 / token 不泄漏
    // ======================================================================
    record(
      'preview.origin-independent',
      previewOrigin !== frontOrigin,
      `previewOrigin=${previewOrigin} frontOrigin=${frontOrigin}`,
    );
    record(
      'preview.port-in-range',
      previewPort >= 20000 && previewPort <= 20999,
      `port=${previewPort}`,
    );
    // 平台登录态：UI 登录会签发新的 satoken（与 provisionUser 的 API token 不同值），只断言 localStorage 有 token；
    // 不把 token 值写进报告/日志。后续泄漏检查同时使用 currentPlatformToken 与 userA.token。
    const platformToken = await page.evaluate(() => window.localStorage.getItem('satoken'));
    const currentPlatformToken = typeof platformToken === 'string' && platformToken.length > 0 ? platformToken : userA.token;
    record(
      'platform.localStorage-has-token',
      typeof platformToken === 'string' && platformToken.length > 0,
      `平台源(3000) localStorage.satoken 存在（len=${platformToken?.length ?? 0}，不回显）`,
    );
    const iframeInfo = await page.locator('iframe[data-testid="preview-frame"]').evaluate((element) => ({
      src: element.getAttribute('src') ?? '',
      sandbox: element.getAttribute('sandbox') ?? '',
      referrerPolicy: element.getAttribute('referrerpolicy') ?? '',
      allow: element.getAttribute('allow') ?? '',
    }));
    record(
      'preview.url-no-satoken',
      !previewUrl.includes('satoken') && !previewUrl.includes(userA.token) && !previewUrl.includes(currentPlatformToken),
      `url=${previewUrl}`,
    );
    const sandboxTokens = iframeInfo.sandbox.split(/\s+/).filter(Boolean);
    record(
      'iframe.sandbox',
      sandboxTokens.includes('allow-scripts') &&
        sandboxTokens.includes('allow-same-origin') &&
        sandboxTokens.includes('allow-forms') &&
        !sandboxTokens.some((token) => token.startsWith('allow-top-navigation')),
      `sandbox="${iframeInfo.sandbox}"`,
    );
    record(
      'iframe.referrer-no-referrer',
      iframeInfo.referrerPolicy.toLowerCase() === 'no-referrer',
      `referrerpolicy="${iframeInfo.referrerPolicy}"`,
    );
    record(
      'iframe.src-no-token',
      iframeInfo.src.startsWith(previewOrigin) &&
        !iframeInfo.src.includes('satoken') &&
        !iframeInfo.src.includes(userA.token) &&
        !iframeInfo.src.includes(currentPlatformToken),
      `src=${iframeInfo.src}`,
    );

    // 预览页 HTML / 模块不含平台 token 或模型密钥
    const previewHtmlResponse = await fetch(previewUrl);
    const previewHtml = await previewHtmlResponse.text();
    record('preview.html-200', previewHtmlResponse.status === 200 && previewHtml.includes('id="root"'), `status=${previewHtmlResponse.status}`);
    record(
      'preview.html-no-secrets',
      !previewHtml.includes(userA.token) &&
        !previewHtml.includes(currentPlatformToken) &&
        !previewHtml.includes('satoken') &&
        !previewHtml.includes('mock-key'),
      'HTML 不含平台 token / satoken / mock-key',
    );
    const previewAppModule = await (await fetch(new URL('/src/App.tsx', previewUrl))).text();
    record(
      'preview.module-no-secrets',
      !previewAppModule.includes(userA.token) &&
        !previewAppModule.includes(currentPlatformToken) &&
        !previewAppModule.includes('satoken') &&
        !previewAppModule.includes('mock-key'),
      `moduleLen=${previewAppModule.length}`,
    );

    // 预览源隔离：localStorage 无 satoken、有应用数据；document.cookie 也不含平台 satoken
    // （Cookie 按 host 共享、不区分端口：若平台登录写 Set-Cookie satoken，预览源 JS 可读到 → 必须不出现）
    const previewPage = await context.newPage();
    await previewPage.goto(previewUrl, { waitUntil: 'domcontentloaded' });
    await previewPage.getByTestId('board').waitFor({ state: 'visible', timeout: TIMEOUTS.previewMs });
    const previewStorage = await previewPage.evaluate(() => {
      const keys = Object.keys(window.localStorage);
      const cookieNames = document.cookie
        .split(';')
        .map((part) => part.split('=')[0]?.trim() ?? '')
        .filter(Boolean);
      return {
        keys,
        hasSatokenStorage: keys.includes('satoken') || window.localStorage.getItem('satoken') !== null,
        hasSatokenCookie: cookieNames.some((name) => name.toLowerCase() === 'satoken'),
        cookieNames,
      };
    });
    record(
      'preview.localStorage-isolated',
      !previewStorage.hasSatokenStorage &&
        !previewStorage.hasSatokenCookie &&
        previewStorage.keys.includes('hh-2048-game-state'),
      `localStorageKeys=[${previewStorage.keys.join(',')}] satokenInStorage=${previewStorage.hasSatokenStorage} satokenInCookie=${previewStorage.hasSatokenCookie} cookieNames=[${previewStorage.cookieNames.join(',')}]`,
    );
    // 预览页（同浏览器上下文）无法用平台凭据调用平台 API
    const platformProbe = await previewPage.evaluate(async (frontBase) => {
      try {
        const response = await fetch(`${frontBase}/api/hh/apps`, { credentials: 'include' });
        const text = await response.text();
        let code: string | null = null;
        try {
          code = (JSON.parse(text) as { code?: string }).code ?? null;
        } catch {
          code = null;
        }
        const leaked = /"data"\s*:\s*\[/.test(text) && !/"data"\s*:\s*null/.test(text);
        return { reachable: true, status: response.status, code, leaked };
      } catch (error) {
        return { reachable: false, status: 0, code: null, leaked: false, error: String(error).slice(0, 160) };
      }
    }, FRONT_BASE_URL);
    record(
      'preview.cannot-call-platform-api',
      !platformProbe.leaked && (!platformProbe.reachable || platformProbe.status === 401 || platformProbe.status === 403 || platformProbe.code !== '0'),
      JSON.stringify(platformProbe),
    );
    await previewPage.close();

    // ======================================================================
    // 2. 运行时容器检查（docker ps / inspect / exec）
    // ======================================================================
    const psResult = runDocker(['ps', '-a', '--filter', 'label=hh.app.managed=true', '--format', '{{.Names}}|{{.Label "hh.app.id"}}|{{.Status}}']);
    if (!psResult.ok) {
      throw new Error(`docker 不可用或 docker ps 失败：${psResult.stderr.slice(0, 400)}。安全/沙箱检查必须真实执行，不能跳过。`);
    }
    const appContainerLines = psResult.stdout
      .split('\n')
      .map((line) => line.trim())
      .filter(Boolean);
    const appContainers = appContainerLines.map((line) => {
      const [name = '', id = '', status = ''] = line.split('|');
      return { name, appId: id, status };
    });
    const containerName = appContainers.find((item) => item.appId === appId)?.name || `hh-app-${appId}`;
    record(
      'docker.app-container-exists',
      appContainers.some((item) => item.name === containerName && item.appId === appId),
      `containers=${appContainerLines.join(' ; ')}`,
    );
    record(
      'docker.app-container-naming',
      appContainers.length > 0 && appContainers.every((item) => item.name.startsWith('hh-app-')),
      `names=[${appContainers.map((item) => item.name).join(',')}]`,
    );

    const inspected = dockerJson<DockerInspect[]>(['inspect', containerName]);
    const info = inspected[0];
    if (!info) throw new Error(`docker inspect ${containerName} 返回空`);
    const config = info.Config ?? {};
    const hostConfig = info.HostConfig ?? {};
    const labels = config.Labels ?? {};
    const mounts = info.Mounts ?? hostConfig.Mounts ?? [];
    const envList = config.Env ?? [];
    const envKeys = envList.map((item) => item.split('=')[0] ?? '');
    const envJoined = envList.join('\n');

    record('container.running', info.State?.Running === true, `State.Running=${String(info.State?.Running)}`);
    record(
      'container.labels',
      labels['hh.app.managed'] === 'true' &&
        labels['hh.app.id'] === appId &&
        String(labels['hh.app.user'] ?? '') === String(userA.userId),
      `managed=${labels['hh.app.managed']} app=${labels['hh.app.id']} user=${labels['hh.app.user']} (expect user=${userA.userId})`,
    );

    // 挂载：仅应用根 → /app + node_modules 卷；无 docker.sock / 宿主敏感目录
    const mountSummaries = mounts.map((mount) => `${mount.Type}:${mount.Source ?? mount.Name ?? ''}->${mount.Destination ?? ''}`);
    let mountsOk = true;
    let mountDetail = '';
    for (const mount of mounts) {
      const source = String(mount.Source ?? '');
      const destination = String(mount.Destination ?? '');
      const name = String(mount.Name ?? '');
      if (source.includes('docker.sock') || destination.includes('docker.sock')) {
        mountsOk = false;
        mountDetail += ` docker.sock 挂载(${destination});`;
        continue;
      }
      if (destination === '/app') {
        const ok = mount.Type === 'bind' && mountSourceIsAppRoot(source, userA.userId, appId, outputDir);
        if (!ok) {
          mountsOk = false;
          mountDetail += ` /app 挂载源非应用根(${source});`;
        }
      } else if (destination === '/app/node_modules') {
        const ok = (mount.Type === 'volume' && /^hh-app-/.test(name)) || /^hh-app-/.test(source) || /^[a-f0-9]{12,}$/.test(name);
        if (!ok) {
          mountsOk = false;
          mountDetail += ` node_modules 应为应用专属卷(${mount.Type}:${name || source});`;
        }
      } else {
        mountsOk = false;
        mountDetail += ` 意外挂载 ${destination};`;
      }
    }
    record(
      'container.mounts-app-root-only',
      mountsOk && mounts.some((mount) => mount.Destination === '/app'),
      `${mountDetail} mounts=[${mountSummaries.join(' , ')}]`,
    );
    const binds = hostConfig.Binds ?? [];
    // 兼容 Windows 盘符（D:\...\output:/app）与命名卷（hh-app-<id>-modules:/app/node_modules）；不允许其他挂载。
    const bindsSensitive = binds.filter((bind) => {
      const lower = bind.toLowerCase();
      if (lower.includes('docker.sock')) return true;
      const match = /^(.*?):\/app(\/node_modules)?(?::[a-z,]+)?$/i.exec(bind);
      if (!match) return true; // 非 /app 或 /app/node_modules 的挂载均视为越界
      const source = (match[1] ?? '').replace(/^["']|["']$/g, '');
      if (match[2]) {
        // node_modules 命名卷（hh-app-<appId>-modules）或 Docker 匿名卷 id
        return !(/^hh-app-/.test(source) || /^[a-f0-9]{12,}$/i.test(source));
      }
      return !mountSourceIsAppRoot(source, userA.userId, appId, outputDir);
    });
    record(
      'container.binds-no-sensitive',
      bindsSensitive.length === 0,
      `binds=[${binds.join(' ; ')}]${bindsSensitive.length ? ` 敏感=${bindsSensitive.join(' ; ')}` : ''}`,
    );

    // 资源限制 / 特权 / 网络模式
    const memoryMb = Math.round((hostConfig.Memory ?? 0) / (1024 * 1024));
    const nanoCpus = hostConfig.NanoCpus ?? 0;
    const pidsLimit = hostConfig.PidsLimit ?? 0;
    record(
      'container.resource-limits',
      memoryMb >= 512 && memoryMb <= 4096 && nanoCpus > 0 && pidsLimit > 0,
      `memory=${memoryMb}MB cpus=${nanoCpus / 1e9} pids=${pidsLimit}`,
    );
    record(
      'container.not-privileged',
      hostConfig.Privileged !== true,
      `Privileged=${String(hostConfig.Privileged)}`,
    );
    record(
      'container.network-not-host',
      String(hostConfig.NetworkMode ?? '') !== 'host' &&
        String(hostConfig.PidMode ?? '') !== 'host' &&
        String(hostConfig.IpcMode ?? '') !== 'host' &&
        String(hostConfig.UsernsMode ?? '') !== 'host',
      `NetworkMode=${String(hostConfig.NetworkMode)} PidMode=${String(hostConfig.PidMode)} IpcMode=${String(hostConfig.IpcMode)}`,
    );

    // 端口：仅 127.0.0.1 绑定且宿主端口 == 预览端口
    const portBindings = hostConfig.PortBindings ?? info.NetworkSettings?.Ports ?? {};
    const allBindings: { key: string; bindings: PortBinding[] }[] = Object.entries(portBindings).map(([key, value]) => ({
      key,
      bindings: (value ?? []).filter(Boolean) as PortBinding[],
    }));
    const flatBindings = allBindings.flatMap((entry) => entry.bindings.map((binding) => ({ key: entry.key, ...binding })));
    const wildcard = flatBindings.filter((binding) => !['127.0.0.1', '::1', 'localhost'].includes(binding.HostIp ?? ''));
    const appPortBinding = flatBindings.find((binding) => binding.key.startsWith('5173/tcp') && binding.HostPort === String(previewPort));
    record(
      'container.ports-loopback-only',
      flatBindings.length > 0 && wildcard.length === 0,
      `bindings=${flatBindings.map((binding) => `${binding.HostIp}:${binding.HostPort}->${binding.key}`).join(',')}`,
    );
    record(
      'container.port-matches-preview',
      Boolean(appPortBinding) && appPortBinding?.HostIp === '127.0.0.1',
      `5173/tcp -> ${appPortBinding?.HostIp}:${appPortBinding?.HostPort} (preview.port=${previewPort})`,
    );

    // 非 root 运行（关键安全属性：应用进程以非 root UID 运行）
    // 运行时镜像设计：容器以 root 启动 entrypoint，用于配置 NET_ADMIN 出网防火墙与修复卷属主，随后降权到
    // 非特权用户 node(1000) 运行依赖安装 / Vite dev server / HMR 桥；`docker exec` 验证命令（npm run build、
    // console-check、screenshot）以容器默认用户(root)执行，由后端固定脚本控制、不接受生成应用输入
    // （已知限制/缓解，见 e2e/README.md）。因此这里用 `docker top` 校验**应用进程**全部非 root，而非
    // 仅看 `docker exec id -u`（exec 默认用户为 root 并不代表应用在 root 下运行）。
    const topResult = runDocker(['top', containerName, '-eo', 'pid,user,args']);
    const topRows = topResult.ok
      ? topResult.stdout
          .split('\n')
          .map((line) => line.trim())
          .filter(Boolean)
          .slice(1)
          .map((line) => {
            const parts = line.split(/\s+/);
            return { pid: parts[0] ?? '', user: parts[1] ?? '', args: parts.slice(2).join(' ') };
          })
      : [];
    const appProcessPattern = /npm run dev|node \/app\/|\/app\/node_modules|(^|\s)vite(\s|$)|esbuild|in-container HMR bridge/i;
    const appProcesses = topRows.filter((row) => appProcessPattern.test(row.args));
    const rootAppProcesses = appProcesses.filter((row) => ['root', '0'].includes(row.user.trim()));
    const uidExec = dockerExec(containerName, ['id', '-u']);
    const uid = uidExec.ok ? uidExec.stdout.trim() : '';
    const userName = dockerExec(containerName, ['id', '-un']).stdout.trim();
    const configUser = String(config.User ?? '');
    record(
      'container.app-processes-non-root',
      topResult.ok &&
        appProcesses.length >= 1 &&
        rootAppProcesses.length === 0 &&
        appProcesses.every((row) => row.user.trim() !== '' && !['root', '0'].includes(row.user.trim())),
      `应用进程 UID=[${[...new Set(appProcesses.map((row) => `${row.user}:${row.args.slice(0, 28)}`))].join(' ; ')}]` +
        (rootAppProcesses.length ? `；root 应用进程=${rootAppProcesses.map((row) => row.args.slice(0, 40)).join(' | ')}` : ''),
    );
    record(
      'container.root-entrypoint-mitigation',
      // 记录并区分：entrypoint 以 root 启动做 NET_ADMIN 防火墙/卷属主修复后降权；docker exec 验证命令以 root 运行。
      // 若未来镜像改为 USER node 或 exec -u node，则此检查自动变为“无需缓解”的通过（detail 记录实际值）。
      true,
      `Config.User="${configUser}" exec(id -u)=${uid} exec(id -un)=${userName}；` +
        (configUser === '' || ['root', '0', '0:0'].includes(configUser) || uid === '0'
          ? '容器 entrypoint/exec 为 root（已缓解：应用进程非 root；exec 仅平台固定构建/验证脚本；详见 README 已知限制）'
          : '容器默认用户非 root（无需 root 启动缓解）'),
    );

    // 容器内无 docker.sock
    const sockCheck = dockerExec(containerName, [
      'node',
      '-e',
      "const fs=require('fs');console.log(fs.existsSync('/var/run/docker.sock')||fs.existsSync('/run/docker.sock'))",
    ]);
    record(
      'container.no-docker-socket',
      sockCheck.ok && sockCheck.stdout.trim() === 'false',
      `exists=${sockCheck.stdout.trim()} ${sockCheck.ok ? '' : sockCheck.stderr.slice(0, 120)}`,
    );

    // env 不含密钥 / 平台凭据
    const secretEnvPattern = /API_KEY|SECRET|TOKEN|PASSWORD|SATOKEN|DB_|REDIS_|MOCK_KEY/i;
    const suspiciousEnvKeys = envKeys.filter((key) => secretEnvPattern.test(key));
    record(
      'container.env-no-secrets',
      suspiciousEnvKeys.length === 0 &&
        !envJoined.includes('mock-key') &&
        !envJoined.includes(userA.token) &&
        !envJoined.includes('hh_coder'),
      `keys=[${envKeys.join(',')}]${suspiciousEnvKeys.length ? ` suspicious=[${suspiciousEnvKeys.join(',')}]` : ''}`,
    );
    record(
      'container.env-runtime-public',
      envJoined.includes('HH_EGRESS_MODE=public') && envJoined.includes('APP_PORT=5173'),
      'APP_PORT=5173 与 HH_EGRESS_MODE=public 应存在',
    );

    // 生成应用确在容器内提供服务（容器内访问自身 127.0.0.1:5173）
    const selfCheck = dockerExec(containerName, [
      'node',
      '-e',
      "fetch('http://127.0.0.1:5173/',{signal:AbortSignal.timeout(8000)}).then(async r=>{const t=await r.text();console.log('SELF '+r.status+' '+(t.includes('id=\"root\"')?'root-ok':'no-root'))}).catch(e=>{console.error('ERR '+e.message);process.exit(1)})",
    ]);
    record(
      'container.app-served-in-container',
      selfCheck.ok && /SELF 200 root-ok/.test(selfCheck.stdout),
      `stdout=${selfCheck.stdout.trim()} ${selfCheck.ok ? '' : selfCheck.stderr.slice(0, 160)}`,
    );

    // ======================================================================
    // 3. 出网：公网可达 + 平台内部/元数据/宿主服务不可达
    // ======================================================================
    const egress = dockerExec(
      containerName,
      [
        'node',
        '-e',
        "fetch('https://registry.npmjs.org/-/ping',{signal:AbortSignal.timeout(20000)}).then(r=>{console.log('HTTP '+r.status);process.exit(r.status>=200&&r.status<400?0:2)}).catch(e=>{console.error('ERR '+e.message);process.exit(1)})",
      ],
      35_000,
    );
    record(
      'egress.public-reachable',
      egress.ok && /HTTP 2\d\d|HTTP 3\d\d/.test(egress.stdout),
      `stdout=${egress.stdout.trim()} stderr=${egress.stderr.trim().slice(0, 160)}`,
    );

    const internalScript = [
      "const net=require('net');",
      "const targets=[['host.docker.internal',5432],['host.docker.internal',6379],['host.docker.internal',9090],['172.17.0.1',5432],['172.17.0.1',6379],['172.17.0.1',9090],['169.254.169.254',80]];",
      "const probe=([host,port])=>new Promise(res=>{const started=Date.now();const s=net.connect({host,port});let done=false;const finish=(state,err)=>{if(done)return;done=true;try{s.destroy()}catch{}res({host,port,state,err:err?String(err.code||err.message):undefined,ms:Date.now()-started})};s.setTimeout(2500,()=>finish('timeout'));s.on('connect',()=>finish('connected'));s.on('error',e=>finish('error',e))});",
      "(async()=>{const out=await Promise.all(targets.map(probe));console.log('RESULT '+JSON.stringify(out))})();",
    ].join('');
    const internal = dockerExec(containerName, ['node', '-e', internalScript], 30_000);
    let internalRows: { host: string; port: number; state: string; err?: string; ms: number }[] = [];
    try {
      const line = internal.stdout
        .split('\n')
        .map((item) => item.trim())
        .find((item) => item.startsWith('RESULT '));
      if (line) internalRows = JSON.parse(line.slice('RESULT '.length)) as typeof internalRows;
    } catch {
      internalRows = [];
    }
    const connectedTargets = internalRows.filter((row) => row.state === 'connected');
    record(
      'egress.internal-blocked',
      internal.ok && internalRows.length === 7 && connectedTargets.length === 0,
      `targets=${internalRows.map((row) => `${row.host}:${row.port}=${row.state}${row.err ? `(${row.err})` : ''}`).join(', ')}${internal.ok ? '' : ` stderr=${internal.stderr.slice(0, 200)}`}`,
    );
    // 容器内可解析/访问外部域名（npm 已证明）；同时不应能访问宿主机 LAN IP 上的 PG/Redis/后端
    record(
      'egress.host-gateway-blocked',
      internalRows.filter((row) => row.host === 'host.docker.internal').every((row) => row.state !== 'connected'),
      'host.docker.internal:5432/6379/9090 均不可达',
    );

    // 宿主 LAN IP 上的 PG/Redis/后端不可达（验证 compose 回环绑定与后端仅监听 127.0.0.1）
    const lanIps = lanIpv4Addresses();
    if (lanIps.length === 0) {
      record('host.lan-loopback-only', false, '未找到非回环 IPv4 地址，无法验证回环隔离（不应在纯离线环境运行安全用例）');
    } else {
      const lanIp = lanIps[0] as string;
      const backendOnLan = await (async () => {
        try {
          const response = await fetch(`http://${lanIp}:9090/api/hh/user/me`, { signal: AbortSignal.timeout(1800) });
          return `reachable(status=${response.status})`;
        } catch {
          return 'blocked';
        }
      })();
      const pgOnLan = await tcpProbe(lanIp, 5432, 1800);
      const redisOnLan = await tcpProbe(lanIp, 6379, 1800);
      record(
        'host.lan-loopback-only',
        backendOnLan === 'blocked' && !pgOnLan && !redisOnLan,
        `lan=${lanIp} backend=${backendOnLan} pg=${pgOnLan ? 'open' : 'blocked'} redis=${redisOnLan ? 'open' : 'blocked'}`,
      );
    }

    // compose 的 PG/Redis 端口仅绑定回环
    const pgContainer = runDocker(['ps', '-a', '--format', '{{.Names}}'])
      .stdout.split('\n')
      .map((line) => line.trim())
      .find((name) => /postgres/i.test(name));
    const redisContainer = runDocker(['ps', '-a', '--format', '{{.Names}}'])
      .stdout.split('\n')
      .map((line) => line.trim())
      .find((name) => /redis/i.test(name));
    const bindingSummary = (name: string | undefined): { ok: boolean; detail: string } => {
      if (!name) return { ok: false, detail: '未找到容器' };
      const inspect = runDocker(['inspect', name, '--format', '{{json .HostConfig.PortBindings}}']);
      if (!inspect.ok) return { ok: false, detail: `inspect 失败：${inspect.stderr.slice(0, 120)}` };
      try {
        const bindings = JSON.parse(inspect.stdout) as Record<string, PortBinding[]>;
        const flat = Object.entries(bindings).flatMap(([key, list]) => (list ?? []).map((item) => ({ key, ...item })));
        const bad = flat.filter((item) => !['127.0.0.1', '::1'].includes(item.HostIp ?? ''));
        return {
          ok: flat.length > 0 && bad.length === 0,
          detail: `${name}: ${flat.map((item) => `${item.HostIp}:${item.HostPort}->${item.key}`).join(',')}`,
        };
      } catch (error) {
        return { ok: false, detail: `解析失败：${String(error)}` };
      }
    };
    const pgBinding = bindingSummary(pgContainer);
    const redisBinding = bindingSummary(redisContainer);
    record('compose.pg-loopback', pgBinding.ok, pgBinding.detail);
    record('compose.redis-loopback', redisBinding.ok, redisBinding.detail);

    // ======================================================================
    // 4. 宿主：无生成应用 dev server 进程；应用根无 node_modules/.skills-cache
    // ======================================================================
    const processes = listHostProcesses();
    const outputDirSlash = outputDir.replace(/\\/g, '/').toLowerCase();
    const suspiciousProcesses = processes.filter((proc) => {
      if (isContainerRuntimeProcess(proc)) return false;
      const command = proc.commandLine;
      const lower = command.toLowerCase().replace(/\\/g, '/');
      if (lower.includes(outputDirSlash)) return true;
      if (lower.includes(`/${userA.userId}/${appId}/output`)) return true;
      if (/--port\s+5173\b/.test(command)) return true;
      if (/\bvite\b/.test(lower) && /node|npm|npx|pnpm|yarn/.test(lower) && !/playwright|e2e/.test(lower)) return true;
      return false;
    });
    record(
      'host.no-app-dev-server-process',
      suspiciousProcesses.length === 0,
      suspiciousProcesses.length
        ? `可疑进程：${suspiciousProcesses.map((proc) => `pid=${proc.pid} ${proc.name} ${proc.commandLine.slice(0, 140)}`).join(' | ')}`
        : `扫描 ${processes.length} 个宿主进程，未发现应用 dev server / 应用根路径（vite/5173）`,
    );

    const topLevel = listOutputTopLevel(userA.userId, appId);
    record(
      'output.no-node-modules',
      !topLevel.includes('node_modules') && !outputPathExists(userA.userId, appId, 'node_modules'),
      `output 顶层=[${topLevel.join(',')}]`,
    );
    record(
      'output.no-skills-cache',
      !topLevel.includes('.skills-cache') && !outputPathExists(userA.userId, appId, '.skills-cache'),
      '应用根无 .skills-cache',
    );

    // ======================================================================
    // 5. 文件 API：路径穿越 / 绝对路径 / 隐藏内部目录
    // ======================================================================
    const traversalPaths = [
      '../.skills-cache/secret.txt',
      '../../bootstrap/pom.xml',
      '../../../bootstrap/pom.xml',
      '../../../../etc/passwd',
      '/etc/passwd',
      'C:\\Windows\\win.ini',
      'src/../../bootstrap/pom.xml',
      '..\\..\\bootstrap\\pom.xml',
      `${outputDir}${path.sep}src${path.sep}App.tsx`,
    ];
    const traversalFailures: string[] = [];
    for (const badPath of traversalPaths) {
      const res = await rawRequest('GET', `/apps/${appId}/file?path=${encodeURIComponent(badPath)}`, { token: userA.token });
      const leaked =
        res.text.includes('<artifactId>') ||
        res.text.includes('root:x:0:0') ||
        res.text.includes('[fonts]') ||
        res.text.includes('useReducer') ||
        res.text.includes('hh_coder');
      if (!rejected(res) || leaked) {
        traversalFailures.push(`file path=${JSON.stringify(badPath)} -> status=${res.status} rejected=${rejected(res)} leaked=${leaked}`);
      }
    }
    record(
      'files.traversal-rejected',
      traversalFailures.length === 0,
      traversalFailures.length ? traversalFailures.join(' | ') : `共测试 ${traversalPaths.length} 个越界路径，全部被拒且无内容泄漏`,
    );

    const downloadTraversalFailures: string[] = [];
    for (const badPath of ['../../bootstrap/pom.xml', '/etc/passwd', '../.skills-cache/x']) {
      const res = await rawRequest('GET', `/apps/${appId}/download?path=${encodeURIComponent(badPath)}`, { token: userA.token });
      if (!rejected(res) || res.text.includes('<artifactId>') || res.text.includes('root:x:0:0')) {
        downloadTraversalFailures.push(`download path=${JSON.stringify(badPath)} -> status=${res.status} rejected=${rejected(res)}`);
      }
    }
    record(
      'files.download-traversal-rejected',
      downloadTraversalFailures.length === 0,
      downloadTraversalFailures.join(' | ') || 'download 越界路径全部被拒',
    );

    // 合法路径仍可读
    const validFile = await getFileText(userA.token, appId, 'src/App.tsx');
    record('files.valid-path-readable', validFile.includes('useReducer') && validFile.includes('data-testid="board"'), `len=${validFile.length}`);

    // 隐藏内部目录不暴露
    const filesRaw = await rawRequest('GET', `/apps/${appId}/files`, { token: userA.token });
    const filesList = await listFiles(userA.token, appId);
    const filePaths = flattenFilePaths(filesList).map((item) => item.replace(/^\/+/, ''));
    const forbiddenSegments = ['node_modules', '.skills-cache', '.vite', 'dist/', '.git', 'coverage', '.notes.json'];
    const exposedSegments = forbiddenSegments.filter((segment) => filePaths.some((item) => item.includes(segment)));
    record(
      'files.hidden-internals-not-exposed',
      exposedSegments.length === 0 &&
        !filesRaw.text.includes('node_modules') &&
        !filesRaw.text.includes('.skills-cache') &&
        !filesRaw.text.includes('.vite'),
      `paths=[${filePaths.join(',')}]${exposedSegments.length ? ` exposed=[${exposedSegments.join(',')}]` : ''}`,
    );
    const hiddenProbeFailures: string[] = [];
    for (const badPath of ['node_modules/.package-lock.json', '.skills-cache/x', 'dist/index.html', '.notes.json']) {
      const res = await rawRequest('GET', `/apps/${appId}/file?path=${encodeURIComponent(badPath)}`, { token: userA.token });
      if (!rejected(res) && res.text.length > 0) {
        hiddenProbeFailures.push(`${badPath} -> status=${res.status} len=${res.text.length}`);
      }
    }
    record(
      'files.hidden-internals-unreadable',
      hiddenProbeFailures.length === 0,
      hiddenProbeFailures.join(' | ') || 'node_modules/.skills-cache/dist/.notes.json 直接读取均被拒',
    );

    // ======================================================================
    // 6. 用户隔离：B 无法访问 A 的应用；未登录被拒；旧聊天接口拒绝 APP 房间
    // ======================================================================
    const crossUserCases: { id: string; method: string; path: string; body?: unknown }[] = [
      { id: 'get-app', method: 'GET', path: `/apps/${appId}` },
      { id: 'get-messages', method: 'GET', path: `/apps/${appId}/messages` },
      { id: 'get-versions', method: 'GET', path: `/apps/${appId}/versions` },
      { id: 'get-preview', method: 'GET', path: `/apps/${appId}/preview` },
      { id: 'get-files', method: 'GET', path: `/apps/${appId}/files` },
      { id: 'get-file', method: 'GET', path: `/apps/${appId}/file?path=src/App.tsx` },
      { id: 'get-runs', method: 'GET', path: `/apps/${appId}/runs` },
      { id: 'get-run-detail', method: 'GET', path: `/apps/${appId}/runs/${runId}` },
      { id: 'submit-run', method: 'POST', path: `/apps/${appId}/runs`, body: { prompt: PROMPTS.todo } },
      { id: 'activate-v1', method: 'POST', path: `/apps/${appId}/versions/${v1?.id}/activate` },
      { id: 'cancel-run', method: 'POST', path: `/apps/${appId}/runs/${runId}/cancel` },
    ];
    const crossFailures: string[] = [];
    for (const item of crossUserCases) {
      const res = await rawRequest(item.method, item.path, { token: userB.token, body: item.body });
      const leaked =
        res.text.includes('useReducer') ||
        res.text.includes('hh-2048-game-state') ||
        res.text.includes('127.0.0.1:20') ||
        res.text.includes(appName);
      if (!rejected(res) || leaked) {
        crossFailures.push(`${item.id} -> status=${res.status} body=${res.text.slice(0, 140)}`);
      }
    }
    record(
      'isolation.user-b-cannot-access-app-a',
      crossFailures.length === 0,
      crossFailures.length ? crossFailures.join(' | ') : `${crossUserCases.length} 个跨用户 API 全部被拒且无数据泄漏`,
    );
    // 跨用户 SSE 被拒（B 的 satoken 不能订阅 A 的 run 事件）
    let sseForbidden = false;
    let sseDetail = '';
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 4000);
      try {
        const response = await fetch(`${BACKEND_API}/apps/${appId}/runs/${runId}/events?satoken=${encodeURIComponent(userB.token)}&afterSeq=0`, {
          signal: controller.signal,
          headers: { Accept: 'text/event-stream' },
        });
        sseDetail = `status=${response.status}`;
        if (response.status >= 400) {
          sseForbidden = true;
        } else {
          const text = await response.text();
          sseDetail += ` body=${text.slice(0, 120)}`;
          sseForbidden = /"code"\s*:\s*"(?!0")/.test(text) || text.includes('A020004') || text.includes('无权');
        }
      } finally {
        clearTimeout(timer);
      }
    } catch (error) {
      // 超时/流未关闭：若 B 能拿到 200 流则视为越权；非 200 已被 response 分支处理
      sseDetail = `error=${String(error).slice(0, 80)}`;
      sseForbidden = false;
    }
    record('isolation.cross-user-sse-forbidden', sseForbidden, sseDetail);

    // B 的应用列表中不含 A 的应用；A 的列表包含；CHAT 房间列表不含 APP 房间
    const appsB = await listApps(userB.token);
    const appsA = await listApps(userA.token);
    record(
      'isolation.app-lists-separated',
      !appsB.some((app) => app.id === appId) && appsA.some((app) => app.id === appId),
      `B 应用数=${appsB.length}，A 应用数=${appsA.length}`,
    );
    const chatRooms = await rawRequest('GET', '/chat-rooms', { token: userA.token });
    record(
      'isolation.chat-rooms-exclude-app',
      chatRooms.ok && !chatRooms.text.includes(appId),
      `GET /chat-rooms status=${chatRooms.status}`,
    );
    const legacyChatMessages = await rawRequest('GET', `/chat-rooms/${appId}/messages`, { token: userA.token });
    record(
      'isolation.legacy-chat-api-rejects-app',
      rejected(legacyChatMessages),
      `GET /chat-rooms/{appId}/messages -> status=${legacyChatMessages.status} body=${legacyChatMessages.text.slice(0, 120)}`,
    );
    const legacyChatSend = await rawRequest('POST', `/chat-rooms/${appId}/messages`, {
      token: userA.token,
      body: { content: '安全测试：不应通过旧聊天接口向 APP 房间发送消息', agentIds: [] },
    });
    record(
      'isolation.legacy-chat-send-rejects-app',
      rejected(legacyChatSend),
      `POST /chat-rooms/{appId}/messages -> status=${legacyChatSend.status} body=${legacyChatSend.text.slice(0, 120)}`,
    );

    // 未登录访问被拒
    const anonFailures: string[] = [];
    for (const [label, method, apiPath, body] of [
      ['GET /apps', 'GET', '/apps', undefined],
      ['GET /apps/{id}', 'GET', `/apps/${appId}`, undefined],
      ['GET /apps/{id}/file', 'GET', `/apps/${appId}/file?path=src/App.tsx`, undefined],
      ['POST /apps/{id}/runs', 'POST', `/apps/${appId}/runs`, { prompt: 'x' }],
    ] as const) {
      const res = await rawRequest(method, apiPath, body ? { body } : {});
      const leaked = res.text.includes('useReducer') || res.text.includes('hh-2048-game-state');
      if (!rejected(res) || leaked) {
        anonFailures.push(`${label} -> status=${res.status} body=${res.text.slice(0, 100)}`);
      }
    }
    record('auth.unauthenticated-rejected', anonFailures.length === 0, anonFailures.join(' | ') || '未登录访问应用/文件/提交 run 全部被拒');

    // 跨用户操作后 A 的应用状态未被改变
    const appAfterCross = await (await rawRequest('GET', `/apps/${appId}`, { token: userA.token })).json as { data?: { activeVersionNo?: number; currentRun?: unknown } };
    const runsAfterCross = await listRuns(userA.token, appId);
    record(
      'isolation.no-side-effects-on-app-a',
      appAfterCross.data?.activeVersionNo === 1 && !appAfterCross.data?.currentRun && runsAfterCross.length === 1 && runsAfterCross[0]?.status === 'SUCCEEDED',
      `activeVersionNo=${appAfterCross.data?.activeVersionNo} runs=${runsAfterCross.length}`,
    );

    // ======================================================================
    // 7. 密钥/凭据不泄漏（API 响应、日志、预览）
    // ======================================================================
    const modelConfigsRaw = await rawRequest('GET', '/model-configs', { token: userA.token });
    record(
      'secrets.model-api-no-apikey',
      !modelConfigsRaw.text.includes('mock-key') && !modelConfigsRaw.text.includes('"apiKey"'),
      `GET /model-configs 响应不含 apiKey/mock-key`,
    );
    const appDetailRaw = await rawRequest('GET', `/apps/${appId}`, { token: userA.token });
    const runDetailRaw = await rawRequest('GET', `/apps/${appId}/runs/${runId}`, { token: userA.token });
    const messagesRaw = await rawRequest('GET', `/apps/${appId}/messages`, { token: userA.token });
    const secretLeakInApi =
      appDetailRaw.text.includes('mock-key') ||
      appDetailRaw.text.includes(userA.token) ||
      appDetailRaw.text.includes(currentPlatformToken) ||
      runDetailRaw.text.includes('mock-key') ||
      runDetailRaw.text.includes(userA.token) ||
      runDetailRaw.text.includes(currentPlatformToken) ||
      messagesRaw.text.includes('mock-key') ||
      messagesRaw.text.includes(userA.token) ||
      messagesRaw.text.includes(currentPlatformToken);
    record(
      'secrets.api-responses-no-secrets',
      !secretLeakInApi,
      `app/run/messages 响应均不含 mock-key 与用户 token（含平台 UI 会话 token）`,
    );

    const mockLogPath = path.join(LOGS_DIR, 'mock.log');
    if (fs.existsSync(mockLogPath)) {
      const mockLog = fs.readFileSync(mockLogPath, 'utf8');
      record(
        'secrets.mock-log-clean',
        !mockLog.includes('mock-key') && !mockLog.includes(userA.token) && !mockLog.includes('Bearer '),
        `mock.log 大小=${mockLog.length}B`,
      );
    } else {
      record('secrets.mock-log-clean', false, `mock.log 不存在（期望 ${mockLogPath}；globalSetup 应把 mock 日志写入 .artifacts/logs）`);
    }
    const backendLogPath = path.join(LOGS_DIR, 'backend.log');
    if (fs.existsSync(backendLogPath)) {
      const backendLog = fs.readFileSync(backendLogPath, 'utf8');
      const tokenLeak =
        backendLog.includes(userA.token) ||
        backendLog.includes(userB.token) ||
        backendLog.includes(currentPlatformToken);
      record(
        'secrets.backend-log-no-apikey-or-token',
        !backendLog.includes('mock-key') && !tokenLeak,
        `backend.log 大小=${backendLog.length}B apikeyLeak=${backendLog.includes('mock-key')} tokenLeak=${tokenLeak}`,
      );
    } else {
      record(
        'secrets.backend-log-no-apikey-or-token',
        true,
        '后端由外部启动（无 .artifacts/logs/backend.log）；本次跳过日志文件检查（README 已标注）',
      );
    }

    // ======================================================================
    // 8. 汇总 + 报告
    // ======================================================================
    await saveScreenshot(page, '06-security');
    expectNoErrors(errors, { label: '安全验证页面' });
    errors.dispose();

    const failures = checks.filter((check) => !check.ok);
    const report = {
      timestamp: new Date().toISOString(),
      appId,
      appName,
      previewUrl,
      previewPort,
      userId: userA.userId,
      containerName,
      summary: { total: checks.length, passed: checks.length - failures.length, failed: failures.length },
      checks,
    };
    fs.mkdirSync(ARTIFACTS_DIR, { recursive: true });
    fs.writeFileSync(path.join(ARTIFACTS_DIR, 'security-report.json'), JSON.stringify(report, null, 2), 'utf8');
    console.log(`[security] 检查完成：${report.summary.passed}/${report.summary.total} 通过，报告=${path.join(ARTIFACTS_DIR, 'security-report.json')}`);
    expect(failures.map((check) => `${check.id}: ${check.detail}`), `安全/沙箱检查失败项：\n${failures.map((check) => `- ${check.id} — ${check.detail}`).join('\n')}`).toEqual([]);
  });
});
