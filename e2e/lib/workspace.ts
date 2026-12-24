/**
 * 宿主 workspace 磁盘断言助手：应用根固定为 `{workspace.baseDir}/{userId}/{appId}/output`。
 * 兼容后端由 globalSetup 启动（默认 e2e/.artifacts/workspace）或外部已启动（仓库默认 workspace/）。
 */
import fs from 'node:fs';
import path from 'node:path';
import { ARTIFACTS_DIR, REPO_ROOT, WORKSPACE_DIR } from './env';

export function candidateWorkspaceRoots(): string[] {
  const roots = [
    WORKSPACE_DIR,
    process.env.HH_WORKSPACE_BASE_DIR,
    path.join(REPO_ROOT, 'workspace'),
    path.join(ARTIFACTS_DIR, 'workspace'),
  ].filter((value): value is string => Boolean(value));
  return [...new Set(roots.map((root) => path.resolve(root)))];
}

/** 定位应用根 output 目录；找不到时给出候选根信息。 */
export function resolveAppOutputDir(userId: string, appId: string): string {
  for (const root of candidateWorkspaceRoots()) {
    const dir = path.join(root, userId, appId, 'output');
    if (fs.existsSync(dir)) {
      return dir;
    }
  }
  throw new Error(
    `未找到应用根 output 目录（userId=${userId}, appId=${appId}）；候选 workspace 根：${candidateWorkspaceRoots().join(' | ')}`,
  );
}

export function appOutputDirExists(userId: string, appId: string): boolean {
  try {
    resolveAppOutputDir(userId, appId);
    return true;
  } catch {
    return false;
  }
}

function safeJoin(root: string, relativePath: string): string {
  const full = path.resolve(root, ...relativePath.split('/'));
  if (full !== root && !full.startsWith(root + path.sep)) {
    throw new Error(`非法相对路径（越界）：${relativePath}`);
  }
  return full;
}

export function outputPathExists(userId: string, appId: string, relativePath: string): boolean {
  const root = resolveAppOutputDir(userId, appId);
  return fs.existsSync(safeJoin(root, relativePath));
}

/** 读取宿主磁盘上的应用根文件（用于与 API/预览源码一致性断言）。 */
export function readOutputText(userId: string, appId: string, relativePath: string): string {
  const root = resolveAppOutputDir(userId, appId);
  return fs.readFileSync(safeJoin(root, relativePath), 'utf8');
}

/** 列出 output 下的文件（相对路径，使用 `/` 分隔；跳过 node_modules/dist/.vite 等内部目录）。 */
export function listOutputFiles(userId: string, appId: string, maxDepth = 4): string[] {
  const root = resolveAppOutputDir(userId, appId);
  const result: string[] = [];
  const ignored = new Set(['node_modules', 'dist', '.vite', '.git', 'coverage', '.notes.json']);
  const walk = (dir: string, prefix: string, depth: number) => {
    if (depth > maxDepth) return;
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (ignored.has(entry.name)) continue;
      const relative = prefix ? `${prefix}/${entry.name}` : entry.name;
      if (entry.isDirectory()) {
        walk(path.join(dir, entry.name), relative, depth + 1);
      } else {
        result.push(relative);
      }
    }
  };
  walk(root, '', 0);
  return result.sort();
}

/** output 顶层条目（用于断言无 node_modules / .skills-cache 等污染）。 */
export function listOutputTopLevel(userId: string, appId: string): string[] {
  const root = resolveAppOutputDir(userId, appId);
  return fs.readdirSync(root).sort();
}

export function outputDirPath(userId: string, appId: string): string {
  return resolveAppOutputDir(userId, appId);
}
