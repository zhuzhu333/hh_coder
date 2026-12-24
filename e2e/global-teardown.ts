/**
 * Playwright globalTeardown：仅清理 globalSetup 本次启动的 mock/backend/frontend 进程；
 * 外部已运行的服务保持不动。日志写入 e2e/.artifacts/logs/teardown.log。
 */
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { ARTIFACTS_DIR, LOGS_DIR } from './lib/env';

interface StartedProcess {
  name: string;
  pid: number;
  logPath?: string;
}

const PIDS_PATH = path.join(ARTIFACTS_DIR, 'pids.json');
const TEARDOWN_LOG = path.join(LOGS_DIR, 'teardown.log');

function log(line: string): void {
  const text = `[e2e-teardown ${new Date().toISOString()}] ${line}`;
  console.log(text);
  try {
    fs.appendFileSync(TEARDOWN_LOG, `${text}\n`, 'utf8');
  } catch {
    // ignore
  }
}

function isAlive(pid: number): boolean {
  try {
    process.kill(pid, 0);
    return true;
  } catch {
    return false;
  }
}

function killTree(pid: number): void {
  if (!Number.isFinite(pid) || pid <= 0) return;
  if (process.platform === 'win32') {
    spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { stdio: 'ignore', windowsHide: true });
    return;
  }
  // POSIX：以进程组方式终止（spawn 时 detached=true）
  try {
    process.kill(-pid, 'SIGTERM');
  } catch {
    try {
      process.kill(pid, 'SIGTERM');
    } catch {
      // 已退出
    }
  }
  setTimeout(() => {
    try {
      process.kill(-pid, 'SIGKILL');
    } catch {
      // 已退出
    }
  }, 1500).unref();
}

export default async function globalTeardown(): Promise<void> {
  if (process.env.E2E_KEEP_SERVICES === '1') {
    log('E2E_KEEP_SERVICES=1，保留本次启动的服务进程');
    return;
  }
  if (!fs.existsSync(PIDS_PATH)) {
    log('无 pids.json，无需清理');
    return;
  }
  let started: StartedProcess[] = [];
  try {
    const raw = JSON.parse(fs.readFileSync(PIDS_PATH, 'utf8')) as { started?: StartedProcess[] };
    started = raw.started ?? [];
  } catch (error) {
    log(`读取 pids.json 失败：${String(error)}`);
  }
  for (const item of started) {
    try {
      if (isAlive(item.pid)) {
        killTree(item.pid);
        log(`已停止本次启动的 ${item.name}（pid=${item.pid}）`);
      } else {
        log(`${item.name}（pid=${item.pid}）已退出`);
      }
    } catch (error) {
      log(`停止 ${item.name}（pid=${item.pid}）失败：${String(error)}`);
    }
  }
  try {
    fs.rmSync(PIDS_PATH, { force: true });
  } catch {
    // ignore
  }
  // 给进程树一点退出时间（Windows taskkill 为同步；POSIX 等一个短 tick）
  await new Promise((resolve) => setTimeout(resolve, process.platform === 'win32' ? 300 : 400));
}
