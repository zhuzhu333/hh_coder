/**
 * Docker CLI 助手（真实容器断言；供 07 模板体验等 spec 复用）。
 * 与 06-security 内的本地实现语义一致，但独立抽取以便模板预览容器断言复用。
 */
import { execFileSync } from 'node:child_process';

export interface DockerRunResult {
  ok: boolean;
  stdout: string;
  stderr: string;
}

export interface DockerPortBinding {
  HostIp?: string;
  HostPort?: string;
}

export interface DockerMount {
  Type?: string;
  Source?: string;
  Destination?: string;
  Name?: string;
  RW?: boolean;
}

export interface DockerInspect {
  Name?: string;
  State?: { Running?: boolean; Pid?: number };
  Config?: {
    User?: string;
    Image?: string;
    Env?: string[];
    Labels?: Record<string, string>;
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
    PortBindings?: Record<string, DockerPortBinding[]>;
    Binds?: string[] | null;
    Mounts?: DockerMount[] | null;
  };
  Mounts?: DockerMount[];
  NetworkSettings?: { Ports?: Record<string, DockerPortBinding[] | null> };
}

/**
 * 执行 docker 子命令；失败不抛异常，返回 ok=false 与 stderr（调用方决定是否致命）。
 * `stdio: ['ignore', 'pipe', 'pipe']`：显式捕获 stderr，避免 `docker inspect` 对已删除容器输出的
 * `Error: no such object` 泄漏到 Playwright 控制台干扰日志（如 A020012 用例断言容器已被移除时）。
 */
export function runDocker(args: string[], timeoutMs = 30_000): DockerRunResult {
  try {
    const stdout = execFileSync('docker', args, {
      encoding: 'utf8',
      timeout: timeoutMs,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    return { ok: true, stdout: String(stdout), stderr: '' };
  } catch (error) {
    const err = error as { stdout?: string; stderr?: string; message?: string };
    return { ok: false, stdout: String(err.stdout ?? ''), stderr: String(err.stderr ?? err.message ?? '') };
  }
}

export function dockerJson<T>(args: string[]): T {
  const result = runDocker(args);
  if (!result.ok) {
    throw new Error(`docker ${args.join(' ')} 失败：${result.stderr.slice(0, 500)}`);
  }
  try {
    return JSON.parse(result.stdout) as T;
  } catch (error) {
    throw new Error(`docker ${args.join(' ')} 输出不是合法 JSON：${result.stdout.slice(0, 300)}（${String(error)}）`);
  }
}

/** `docker inspect <name>`；容器不存在时返回 null（不抛异常）。 */
export function inspectContainer(name: string): DockerInspect | null {
  const result = runDocker(['inspect', name]);
  if (!result.ok) return null;
  try {
    const parsed = JSON.parse(result.stdout) as DockerInspect[];
    return Array.isArray(parsed) ? parsed[0] ?? null : null;
  } catch {
    return null;
  }
}

export function containerRunning(name: string): boolean {
  return inspectContainer(name)?.State?.Running === true;
}

export interface ListContainersOptions {
  /** 默认 true（包含已停止容器）；false 等价于 `docker ps`（仅运行中）。 */
  all?: boolean;
  /** 默认 `{{.Names}}`；可传 `{{.Names}}|{{.Status}}` 等。 */
  format?: string;
}

/** 按 label 过滤列出容器（每行一个 format 结果，空行忽略）。 */
export function listContainersByLabels(
  filters: Array<[key: string, value: string]>,
  options: ListContainersOptions = {},
): string[] {
  const args = ['ps'];
  if (options.all !== false) args.push('-a');
  for (const [key, value] of filters) {
    args.push('--filter', `label=${key}=${value}`);
  }
  args.push('--format', options.format ?? '{{.Names}}');
  const result = runDocker(args);
  if (!result.ok) {
    throw new Error(`docker ps 失败（容器断言不可跳过）：${result.stderr.slice(0, 400)}`);
  }
  return result.stdout
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean);
}

/** 模板预览容器（`hh.app.kind=template-preview` 且 `hh.app.id={templateId}`）。 */
export function templatePreviewContainers(templateId: string): string[] {
  return listContainersByLabels([
    ['hh.app.kind', 'template-preview'],
    ['hh.app.id', templateId],
  ]);
}

/**
 * 应用容器（`hh.app.managed=true` + `hh.app.id={appId}` + `hh.app.kind=app`），含已停止容器。
 *
 * 注意：模板预览容器同样带 `hh.app.id={templateId}`（设计 §4.4 以 `appId` 语义承载受管资源 ID），
 * 因此必须同时按 `hh.app.kind=app` 过滤（并保留 `hh-app-` 名称前缀兜底），否则模板预览容器会被误算成应用容器。
 */
export function appContainers(appId: string): string[] {
  return listContainersByLabels([
    ['hh.app.managed', 'true'],
    ['hh.app.id', appId],
    ['hh.app.kind', 'app'],
  ]).filter((name) => name.startsWith('hh-app-'));
}

/** 停止容器（真实 docker stop，用于模拟容器被外部停止）。 */
export function stopContainer(name: string): DockerRunResult {
  return runDocker(['stop', name], 60_000);
}
