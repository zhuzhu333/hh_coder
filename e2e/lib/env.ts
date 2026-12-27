/**
 * E2E 环境/常量（跨平台：Windows 本地 + Ubuntu CI）。
 * 所有路径由本文件相对 e2e 目录推导；不依赖 globalSetup 设置的进程环境（Playwright worker 独立进程）。
 */
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const E2E_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
export const REPO_ROOT = path.resolve(E2E_DIR, '..');
export const ARTIFACTS_DIR = path.join(E2E_DIR, '.artifacts');
export const LOGS_DIR = path.join(ARTIFACTS_DIR, 'logs');

/** 后端 `hh.workspace.base-dir`：默认放在 e2e/.artifacts/workspace（被 .gitignore 忽略）。 */
export const WORKSPACE_DIR = process.env.HH_WORKSPACE_BASE_DIR || path.join(ARTIFACTS_DIR, 'workspace');
export const SKILL_BASE_DIR = process.env.HH_SKILL_BASE_DIR || path.join(REPO_ROOT, 'testskill');

export const MOCK_BASE_URL = process.env.E2E_MOCK_URL || 'http://127.0.0.1:4099';
export const BACKEND_ORIGIN = process.env.E2E_BACKEND_ORIGIN || 'http://127.0.0.1:9090';
export const BACKEND_API = `${BACKEND_ORIGIN}/api/hh`;
export const FRONT_BASE_URL = process.env.E2E_FRONT_URL || 'http://127.0.0.1:3000';
export const FRONT_API = `${FRONT_BASE_URL}/api/hh`;

export const ADMIN_USERNAME = process.env.E2E_ADMIN_USERNAME || 'admin';
export const ADMIN_PASSWORD = process.env.E2E_ADMIN_PASSWORD || 'admin';

export const MOCK_MODEL_NAME = process.env.E2E_MOCK_MODEL_NAME || 'mock-echo';
export const MOCK_MODEL = {
  name: 'E2E 脚本化模型',
  provider: 'custom',
  apiKey: process.env.E2E_MOCK_API_KEY || 'mock-key',
  endpointUrl: `${MOCK_BASE_URL}/v1`,
  modelName: MOCK_MODEL_NAME,
};

/** 应用内 localStorage 键（与 fixtures 的 src 常量保持一致；fixtures 单测同时锁定字面量）。 */
export const GAME_STORAGE_KEY = 'hh-2048-game-state';
export const TODO_STORAGE_KEY = 'hh-todo-state-v1';

export const PROMPTS = {
  game2048:
    '做一个可玩的 2048 网页游戏，支持方向键、WASD 和触屏滑动，带分数、最高分、重新开始，刷新后保留当前游戏和最高分。',
  todo: '做一个待办清单应用，支持添加任务、删除任务、完成勾选，并显示未完成数量；刷新后保留数据。',
  modify: '把界面改成深色主题，并增加撤销上一步功能，刷新后保留当前游戏状态。',
  fail: '做一个会触发构建失败的应用（构建失败场景）。',
  slow: '慢速生成一个 2048 游戏用于测试取消与 SSE 流。',
};

export const TIMEOUTS = {
  /** 单次 run 等待（含首次 npm ci + build + verify + browser console 检查；默认 8 分钟，可用 env 覆盖）。 */
  runMs: Number(process.env.E2E_RUN_TIMEOUT_MS || 480_000),
  /** UI 元素出现/状态变更的默认等待。 */
  uiMs: Number(process.env.E2E_UI_TIMEOUT_MS || 60_000),
  /** 预览 iframe 就绪等待。 */
  previewMs: Number(process.env.E2E_PREVIEW_TIMEOUT_MS || 150_000),
  /** 轮询间隔。 */
  pollMs: Number(process.env.E2E_POLL_INTERVAL_MS || 1000),
  /** 慢速取消场景中，等待“文件已部分变更 + SSE 首事件”的最大时间。 */
  slowCancelSetupMs: Number(process.env.E2E_SLOW_SETUP_TIMEOUT_MS || 40_000),
};

export const PREVIEW_PORT_MIN = 20_000;
export const PREVIEW_PORT_MAX = 20_999;

export const TERMINAL_RUN_STATUSES = ['SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED'] as const;

/** true 时 globalSetup 不自动拉起缺失的服务（CI 显式启动 mock/backend/front 后使用）。 */
export const NO_AUTOSTART = process.env.E2E_NO_AUTOSTART === '1';
