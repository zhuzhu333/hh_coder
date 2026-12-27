/**
 * 08 · 版本历史删除重排 + 构建新会话（重置模型上下文）E2E 验收。
 *
 * 契约：docs/2026-12-26-版本删除与新会话设计.md（§3 API、§4.4 选择器、§6 验收清单）。
 * 真实性：脚本化 mock 模型 + 真实后端 / AgentScope / Docker 运行时 / PostgreSQL / Next.js 前端 / Chromium / iframe 预览。
 *
 * 用例 A（版本删除与自动重排）：
 *  - 2048 应用产生 v0/v1（创建 run）与 v2（UI 提交 modify run）；记录 v0/v1/v2 id；
 *  - 跨用户 DELETE → A020004 且版本不变；
 *  - API DELETE 非激活中间版本 v1 → deletedVersionId/deletedVersionNo=1、versions 重排 [0,1]、
 *    activeVersionId 仍为原 v2、activeVersionNo=1、父版本上移、快照文件重排、预览/文件不变；
 *  - 被删版本再删 → A020005；删除当前激活版本 → A020014；GET /apps 详情 + 列表 + GET versions 与响应一致；
 *  - 快照目录（`{workspace}/_app_versions/{userId}/{appId}/vN.tar.gz`）存在时断言 v0/v1 与 v2 不残留；
 *    外部后端 workspace 根不同/目录不可见时降级为日志提示（不脆失败）；
 *  - UI：版本面板 data-version-no 连续 [0,1]、激活徽标 data-version-no=1、激活版本删除按钮禁用且 title 说明原因；
 *  - 活动 run（慢速）：DELETE → A020001、UI 删除按钮禁用 + version-lock-hint（含「版本切换暂时锁定」）；
 *    停止后 CANCELLED、无新版本、恢复基线、删除按钮恢复可用；
 *  - UI 删除非激活 v0：确认弹窗 → 取消不删 → 确认 → 列表 [0]、激活徽标 data-version-no=0、
 *    info banner「已删除版本 v0…重新编号」、v0 删除按钮禁用、预览 iframe 未重载且内容/端口不变；
 *  - UI 删除后 API/文件/快照与之一致；原 v0 再删 → A020005、激活版本再删 → A020014。
 *
 * 用例 B（新会话与模型上下文重置）：
 *  - 2048 应用：默认会话（id=appId）2 条消息（USER+AGENT）+ 1 个版本（v1）；
 *  - 记录 mock 日志偏移，创建 run 首请求 msgs=N0 作为「全新上下文」基线；
 *  - UI 点击「新会话」→ 新会话 id=`{appId}-c1`、seqNo=1、current=true、title=「新会话 1」、messageCount=0；
 *    GET messages 为空；app.currentConversationId=新会话；旧会话/版本/文件/预览/运行历史保留；
 *    空会话下再次点击「新会话」不重复创建 c2；
 *  - 新会话第 1 次 modify（UI 提交）→ 成功 v2；mock 日志首请求 msgs=N1 ≈ 全新基线（≤ 基线+1，且 ≤4），
 *    证明未携带旧会话上下文（旧会话若未重置会携带前序历史，msgs 远大于此）；
 *  - 同一新会话第 2 次 modify（UI 提交，另一条 modify 需求）→ 成功 v3；首请求 msgs=N2 > N1（且明显更大），
 *    证明会话内上下文累积；
 *    注：mock 场景无跨请求状态（按最后一条带场景关键字的 user 消息 + 其后工具数推断 step），
 *    因此同一新会话连续两次 modify 均可从 step=0 成功执行；
 *  - 新会话消息 4 条（两次 run 的 USER/AGENT），conversationId 均为新会话；不含旧会话 2048/modify 需求；
 *    默认会话 messageCount 仍为 2（消息按会话隔离）；新会话标题更新为首条 USER 需求截断；
 *  - UI 切回旧会话 → 旧会话 2 条消息恢复；再切回新会话 → 4 条恢复；
 *  - 整页刷新 → 当前会话（新会话）、4 条消息、2 项会话下拉（标题正确）恢复；
 *  - 错误/守卫：activate 不存在会话 → A020015；跨用户会话/消息接口 → A020004 且无副作用；
 *    活动 run（慢速）时 POST conversations/activate → A020001、UI 新会话按钮/会话下拉禁用；
 *    取消后恢复；慢速 run 用户消息只进新会话（旧会话仍 2 条）。
 *
 * 环境依赖与降级：
 *  - mock 日志：默认 `e2e/.artifacts/logs/mock.log`（global-setup 启动 mock 时写入；外部 mock 需设置 MOCK_MODEL_LOG）。
 *    上下文重置断言必须读取 mock 日志；若日志缺失/未增长，会给出候选路径与排查指引后失败（不做静默跳过）。
 *  - 快照目录：同时探测 `WORKSPACE_DIR`、`HH_WORKSPACE_BASE_DIR`、`REPO_ROOT/workspace`、`ARTIFACTS_DIR/workspace`；
 *    找不到时打印候选并跳过快照文件断言（API/UI 断言仍严格）。
 *  - 清理：本 spec 仅创建 `e2e_*` 独立用户与 2 个应用；afterAll 先取消残留活动 run 再 `DELETE /apps/{appId}`，
 *    只清理自己创建的应用，不触碰 admin 与既有应用数据。
 */
import fs from 'node:fs';
import path from 'node:path';
import { expect, test } from '@playwright/test';
import type { Locator, Page } from '@playwright/test';
import { ARTIFACTS_DIR, LOGS_DIR, PROMPTS, TIMEOUTS } from '../lib/env';
import {
  attachErrorCollector,
  expectNoErrors,
  loginViaUi,
  openPanelTab,
  openWorkbench,
  previewFrame,
  readPreviewIframeSrc,
  saveScreenshot,
  versionItem,
  waitForPreviewApp,
  waitForPreviewStable,
} from '../lib/ui';
import {
  activateConversation,
  cancelRun,
  captureApiError,
  createApp,
  createConversation,
  deleteApp,
  deleteVersion,
  getApp,
  getFileText,
  getPreview,
  getRun,
  listApps,
  listConversations,
  listMessages,
  listRuns,
  listVersions,
  pollUntil,
  provisionUser,
  runIdOf,
  waitForApp,
  waitForLatestRun,
  waitForPreviewRunning,
  waitForRun,
} from '../lib/api';
import type { AppConversationVO, AppMessageVO, AppVersionVO } from '../lib/api';
import { candidateWorkspaceRoots } from '../lib/workspace';
import { waitForTheme } from '../lib/game2048';

/* ------------------------------------------------------------------------- */
/* 常量与数据助手                                                             */
/* ------------------------------------------------------------------------- */

/**
 * 新会话使用的两条 modify 需求（均含「深色」「撤销」→ mock modify 场景）。
 * 与默认会话的 2048 需求 / PROMPTS.modify 文案刻意不同，便于断言旧会话消息不混入新会话。
 */
const NEW_PROMPT_1 = '在新会话里把界面改成深色主题并增加撤销功能，刷新后保留当前游戏状态。';
const NEW_PROMPT_2 = '继续在新会话里调整深色主题与撤销按钮样式，保持刷新后状态保留。';

/** 本 spec 创建的应用（afterAll 尽力清理；只清理自己的前缀数据）。 */
const createdApps: Array<{ token: string; appId: string; label: string }> = [];

async function cleanupCreatedApps(): Promise<void> {
  while (createdApps.length > 0) {
    const entry = createdApps.shift();
    if (!entry) break;
    try {
      // 有活动 run 时 DELETE /apps 会被拒（A020001）：先取消并等待终态
      const app = await getApp(entry.token, entry.appId).catch(() => null);
      const activeRunId = app?.currentRun ? runIdOf(app.currentRun) : '';
      if (activeRunId) {
        await cancelRun(entry.token, entry.appId, activeRunId).catch(() => undefined);
        await waitForRun(entry.token, entry.appId, activeRunId, { timeoutMs: 90_000 }).catch(() => undefined);
      }
      await deleteApp(entry.token, entry.appId);
      console.log(`[08] afterAll 清理应用（${entry.label}）完成：appId=${entry.appId}`);
    } catch (error) {
      console.warn(
        `[08] afterAll 清理应用（${entry.label}）失败（保留现场供排查）：appId=${entry.appId} ${String(error).slice(0, 240)}`,
      );
    }
  }
}

function versionByNo(versions: AppVersionVO[], versionNo: number): AppVersionVO {
  const found = versions.find((version) => version.versionNo === versionNo);
  if (!found) {
    throw new Error(
      `版本列表中不存在 v${versionNo}：${JSON.stringify(versions.map((v) => ({ no: v.versionNo, id: v.id })))}`,
    );
  }
  return found;
}

function conversationById(conversations: AppConversationVO[], id: string): AppConversationVO {
  const found = conversations.find((item) => item.id === id);
  if (!found) {
    throw new Error(
      `会话列表中不存在 ${id}：${JSON.stringify(conversations.map((c) => ({ id: c.id, seqNo: c.seqNo })))}`,
    );
  }
  return found;
}

/** 契约 §3.2：标题 = 第一条 USER 消息去首尾空白/折叠空白后截断 20 字符，超出加 `…`。 */
function expectedConversationTitle(prompt: string): string {
  const normalized = prompt.replace(/\s+/g, ' ').trim();
  const chars = Array.from(normalized);
  return chars.length > 20 ? `${chars.slice(0, 20).join('')}…` : normalized;
}

function messageDigest(messages: AppMessageVO[]): string {
  return messages
    .map((message) => `${message.senderType ?? '?'}:${(message.content ?? '').replace(/\s+/g, ' ').slice(0, 28)}`)
    .join(' | ');
}

/* ------------------------------------------------------------------------- */
/* mock 日志：按「偏移 + prompt」筛出特定 run 的首请求（场景/step/msgs）        */
/* ------------------------------------------------------------------------- */

interface MockChatRequest {
  line: string;
  scene: string;
  step: number;
  msgs: number;
  prompt: string;
}

/**
 * mock 日志候选路径：
 *  1) MOCK_MODEL_LOG（外部启动 mock 时显式指定）；
 *  2) `e2e/.artifacts/pids.json` 中本次 global-setup 启动的 mock 的 logPath；
 *  3) 默认 `e2e/.artifacts/logs/mock.log`。
 * 注意：mock 由 global-setup 启动时 stdout 与 MOCK_MODEL_LOG 指向同一文件，每行可能出现两次；
 * 解析/筛选按内容与偏移匹配即可，不依赖行唯一性。
 */
function candidateMockLogPaths(): string[] {
  const candidates: string[] = [];
  if (process.env.MOCK_MODEL_LOG) {
    candidates.push(path.resolve(process.env.MOCK_MODEL_LOG));
  }
  try {
    const pidsFile = path.join(ARTIFACTS_DIR, 'pids.json');
    if (fs.existsSync(pidsFile)) {
      const parsed = JSON.parse(fs.readFileSync(pidsFile, 'utf8')) as {
        started?: Array<{ name?: string; logPath?: string }>;
      };
      const mock = parsed.started?.find((item) => item.name === 'mock' && item.logPath);
      if (mock?.logPath) candidates.push(path.resolve(mock.logPath));
    }
  } catch {
    // ignore
  }
  candidates.push(path.join(LOGS_DIR, 'mock.log'));
  return [...new Set(candidates)];
}

/** 当前可读取的 mock 日志路径；文件尚未创建时回退到默认路径（首次写入后即可读取）。 */
function resolveMockLogPath(): string {
  const candidates = candidateMockLogPaths();
  const existing = candidates.find((candidate) => fs.existsSync(candidate));
  return existing ?? (candidates[candidates.length - 1] as string);
}

/** 记录当前日志字节偏移（截断/重启后 offset > size 时读取会从文件起点重新对齐）。 */
function mockLogOffset(): number {
  const file = resolveMockLogPath();
  return fs.existsSync(file) ? fs.statSync(file).size : 0;
}

function readMockLogSince(offset: number): { text: string; grew: boolean; path: string; exists: boolean } {
  const file = resolveMockLogPath();
  if (!fs.existsSync(file)) {
    return { text: '', grew: false, path: file, exists: false };
  }
  const buffer = fs.readFileSync(file);
  return {
    text: buffer.subarray(Math.min(offset, buffer.length)).toString('utf8'),
    grew: buffer.length > offset,
    path: file,
    exists: true,
  };
}

function parseMockChatRequests(text: string): MockChatRequest[] {
  const result: MockChatRequest[] = [];
  for (const rawLine of text.split(/\r?\n/)) {
    if (!rawLine.includes('POST /v1/chat/completions')) continue;
    const scene = / scene=([a-z0-9_-]+)/i.exec(rawLine)?.[1] ?? '';
    const stepRaw = / step=(\d+)/.exec(rawLine)?.[1];
    const msgsRaw = / msgs=(\d+)/.exec(rawLine)?.[1];
    const prompt = / prompt="(.*)"\s*$/.exec(rawLine)?.[1] ?? '';
    const step = stepRaw === undefined ? NaN : Number(stepRaw);
    const msgs = msgsRaw === undefined ? NaN : Number(msgsRaw);
    if (!scene || !Number.isFinite(step) || !Number.isFinite(msgs)) continue;
    result.push({ line: rawLine, scene, step, msgs, prompt });
  }
  return result;
}

/** 与 mock 日志中的 prompt 写法一致：空白折叠后截取前 80 字符。 */
function normalizePromptForLog(prompt: string): string {
  return prompt.replace(/\s+/g, ' ').slice(0, 80);
}

/**
 * 从 `offset` 之后的新增日志中筛出指定 prompt 的 run 首请求（step=0）。
 * 未找到时抛出带诊断信息的错误（日志路径/偏移/是否增长/新增 POST 行样例），不静默跳过。
 */
function firstRequestSince(offset: number, prompt: string, label: string): MockChatRequest {
  const snapshot = readMockLogSince(offset);
  const expected = normalizePromptForLog(prompt);
  const requests = parseMockChatRequests(snapshot.text);
  const first = requests.find(
    (item) =>
      item.step === 0 &&
      (item.prompt === expected || expected.startsWith(item.prompt) || item.prompt.startsWith(expected)),
  );
  if (!first) {
    const sample = snapshot.text
      .split(/\r?\n/)
      .filter((line) => line.includes('POST /v1/chat/completions'))
      .slice(0, 6)
      .join('\n');
    throw new Error(
      `[08B] mock 日志中未找到「${label}」的首请求（期望 prompt≈${JSON.stringify(expected)}，读取偏移=${offset}）。` +
        `\n日志文件=${snapshot.path}（存在=${snapshot.exists}，偏移后有新增=${snapshot.grew}）；候选=${candidateMockLogPaths().join(' | ')}` +
        `\n请确认：mock 由 e2e global-setup 启动（MOCK_MODEL_LOG=e2e/.artifacts/logs/mock.log），或外部启动 mock 时设置 MOCK_MODEL_LOG 指向上述路径；` +
        `若 mock 已在运行但未写该日志，请重启 mock 并设置 MOCK_MODEL_LOG。` +
        `\n偏移后新增的 POST 行样例：\n${sample || '（无）'}`,
    );
  }
  return first;
}

/* ------------------------------------------------------------------------- */
/* 快照目录（可选文件断言；找不到时降级跳过）                                   */
/* ------------------------------------------------------------------------- */

/** 定位应用版本快照目录：`{workspace}/_app_versions/{userId}/{appId}/`（兼容 global-setup 与外部后端）。 */
function locateAppSnapshotDir(userId: string, appId: string): string | null {
  for (const root of candidateWorkspaceRoots()) {
    const dir = path.join(root, '_app_versions', userId, appId);
    if (fs.existsSync(dir)) return dir;
  }
  return null;
}

function snapshotTarFiles(dir: string): string[] {
  return fs
    .readdirSync(dir)
    .filter((name) => name.endsWith('.tar.gz'))
    .sort();
}

/* ------------------------------------------------------------------------- */
/* UI 助手（选择器以契约 §4.4 为准）                                           */
/* ------------------------------------------------------------------------- */

/** 当前版本面板所有 version-item 的 data-version-no（按 DOM 顺序）。 */
async function versionNos(page: Page): Promise<number[]> {
  return page
    .getByTestId('version-item')
    .evaluateAll((nodes) => nodes.map((node) => Number(node.getAttribute('data-version-no'))));
}

/**
 * 版本删除按钮：契约 `version-delete-button[data-version-no][data-version-id]`；
 * 若按钮未带 data-version-no，则回退到对应 version-item 内查找。
 */
async function deleteButtonFor(page: Page, versionNo: number): Promise<Locator> {
  const scoped = page.locator(`[data-testid="version-delete-button"][data-version-no="${versionNo}"]`);
  if ((await scoped.count()) > 0) return scoped.first();
  return versionItem(page, versionNo).getByTestId('version-delete-button').first();
}

/** 在预览 iframe 的 window 上打标记：删除版本后标记仍在 → 预览 iframe 未被重载（契约 §4.2）。 */
async function markPreviewFrame(page: Page, key: string, value: string): Promise<void> {
  await previewFrame(page)
    .locator('[data-testid="app-root"]')
    .evaluate((_element, payload) => {
      (window as unknown as Record<string, unknown>)[payload.key] = payload.value;
    }, { key, value });
}

async function readPreviewFrameMark(page: Page, key: string): Promise<unknown> {
  return previewFrame(page)
    .locator('[data-testid="app-root"]')
    .evaluate((_element, markKey) => (window as unknown as Record<string, unknown>)[markKey] ?? null, key)
    .catch(() => null);
}

/* ------------------------------------------------------------------------- */
/* 测试                                                                       */
/* ------------------------------------------------------------------------- */

test.describe('版本删除与自动重排 / 新会话重置模型上下文', () => {
  test.afterAll(async () => {
    await cleanupCreatedApps();
  });

  test('A · 版本删除与自动重排：v0/v1/v2 → 删除中间版本 v1 → API/快照/UI 一致 → 激活/运行中/越权守卫 → UI 确认删除与预览不变', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const user = await provisionUser('vdel');
    const other = await provisionUser('vdelb');
    const errors = attachErrorCollector(page);
    const appName = `E2E 版本删除 ${Date.now().toString(36)}`;

    // ---- 1. 创建 2048 应用（v0+v1），再经 UI 提交修改需求（v2）---------------
    const created = await createApp(user.token, { name: appName, prompt: PROMPTS.game2048 });
    const appId = created.appId;
    createdApps.push({ token: user.token, appId, label: '08A' });
    const run1Id = created.runId ?? runIdOf(await waitForLatestRun(user.token, appId, { timeoutMs: 30_000 }));
    const run1 = await waitForRun(user.token, appId, run1Id, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[08A] run1 ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(run1.status, `创建 run 应成功；error=${run1.errorCode}/${run1.errorMessage}`).toBe('SUCCEEDED');
    expect(run1.conversationId, '默认会话（id=appId）中的 run 应归属默认会话').toBe(appId);
    const versionsV1 = await listVersions(user.token, appId);
    expect(versionsV1.map((v) => v.versionNo), '创建成功应有 v0/v1').toEqual([0, 1]);
    const v0 = versionByNo(versionsV1, 0);
    const v1 = versionByNo(versionsV1, 1);
    expect(v0.active, 'v0 不应为激活版本').toBe(false);
    expect(v1.active, 'v1 应为激活版本').toBe(true);
    expect(v1.parentVersionId, 'v1 的父版本应为 v0').toBe(v0.id);
    const previewV1 = await waitForPreviewRunning(user.token, appId);
    const previewUrl = previewV1.url as string;
    const previewPort = previewV1.port as number;
    expect(previewUrl, '预览应有 URL').toBeTruthy();
    expect(previewUrl, '预览 URL 不得携带 satoken').not.toContain('satoken');

    // 打开工作台；UI 提交 modify → v2（页面经真实 SSE 更新，后续 UI 断言前无需额外刷新）
    await loginViaUi(page, user.username, user.password);
    await openWorkbench(page, appId);
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    let frame = previewFrame(page);
    await waitForTheme(frame, 'light');
    await page.getByTestId('build-prompt-input').fill(PROMPTS.modify);
    await page.getByTestId('build-submit-button').click();
    await expect(page.getByTestId('message-user').filter({ hasText: '深色' }).first()).toBeVisible({ timeout: 20_000 });
    const runsAfterModify = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 2,
      { label: '等待修改 run 创建', timeoutMs: 30_000, intervalMs: 500 },
    );
    const run2Id = runIdOf(runsAfterModify[0]);
    expect(run2Id).not.toBe(run1Id);
    const run2 = await waitForRun(user.token, appId, run2Id, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[08A] run2 ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(run2.status, `修改 run 应成功；error=${run2.errorCode}/${run2.errorMessage}`).toBe('SUCCEEDED');
    expect(run2.conversationId, '默认会话中的修改 run 应归属默认会话').toBe(appId);
    await waitForApp(user.token, appId, (detail) => detail.activeVersionNo === 2 && !detail.currentRun, {
      timeoutMs: 60_000,
    });
    const versionsV2 = await listVersions(user.token, appId);
    expect(versionsV2.map((v) => v.versionNo), '修改成功后应有 v0/v1/v2').toEqual([0, 1, 2]);
    const v1Still = versionByNo(versionsV2, 1);
    const v2 = versionByNo(versionsV2, 2);
    expect(v1Still.id, 'v1 应保留且 id 不变').toBe(v1.id);
    expect(v1Still.treeHash, 'v1 快照不可变（treeHash 不变）').toBe(v1.treeHash);
    expect(v2.active, 'v2 应为激活版本').toBe(true);
    expect(v2.parentVersionId, 'v2 的父版本应为 v1').toBe(v1.id);
    expect(v2.runId, 'v2 应关联修改 run').toBe(run2Id);
    expect(v2.treeHash, 'v2 文件树哈希应与 v1 不同').not.toBe(v1.treeHash);
    const v2AppSource = await getFileText(user.token, appId, 'src/App.tsx');
    expect(v2AppSource, 'v2 应为深色 + 撤销 App').toContain('data-theme="dark"');
    expect(v2AppSource).toContain('data-testid="undo"');
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    await expect(page.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '2', {
      timeout: 30_000,
    });
    console.log(
      `[08A] v0/v1/v2 就绪：v0=${v0.id} v1=${v1.id} v2=${v2.id} preview=${previewUrl} (port=${previewPort})`,
    );

    // 快照目录（可选文件断言；后端可能由 global-setup 或外部启动，workspace 根不同）
    const snapshotDir = locateAppSnapshotDir(user.userId, appId);
    if (snapshotDir) {
      expect(snapshotTarFiles(snapshotDir), `删除前快照文件应齐全（${snapshotDir}）`).toEqual([
        'v0.tar.gz',
        'v1.tar.gz',
        'v2.tar.gz',
      ]);
    } else {
      console.warn(
        `[08A] 未定位到应用快照目录（候选 workspace 根：${candidateWorkspaceRoots().join(' | ')}）；跳过快照文件断言，以 API/UI 断言为准`,
      );
    }

    // ---- 2. 跨用户 DELETE 被拒（A020004）且版本不变 ---------------------------
    const crossErr = await captureApiError(deleteVersion(other.token, appId, v0.id));
    console.log(`[08A] 跨用户 DELETE v0 → code=${crossErr.code} message=${crossErr.message}`);
    expect(crossErr.code, '用户 B 删除用户 A 应用的版本应被拒（A020004）').toBe('A020004');
    expect(
      (await listVersions(user.token, appId)).map((v) => v.versionNo),
      '越权删除后版本列表不变',
    ).toEqual([0, 1, 2]);

    // ---- 3. API：删除非激活中间版本 v1 → 重排 + 激活编号更新 --------------------
    const deleted = await deleteVersion(user.token, appId, v1.id);
    console.log(
      `[08A] DELETE v1 → deletedVersionNo=${deleted.deletedVersionNo} activeVersionNo=${deleted.activeVersionNo} versions=${JSON.stringify(
        deleted.versions.map((v) => ({ no: v.versionNo, id: v.id })),
      )}`,
    );
    expect(deleted.deletedVersionId, '响应 deletedVersionId 应为被删的 v1').toBe(v1.id);
    expect(deleted.deletedVersionNo, '响应 deletedVersionNo 应为 1').toBe(1);
    expect(deleted.activeVersionId, '响应 activeVersionId 应保持为原 v2 的 id（不变）').toBe(v2.id);
    expect(deleted.activeVersionNo, '原 v2 重排后 activeVersionNo 应为 1').toBe(1);
    expect(deleted.versions.map((v) => v.versionNo), '响应 versions 应重排为 [0,1]').toEqual([0, 1]);
    expect(
      deleted.versions.map((v) => v.id),
      '响应 versions 应保留原 v0 与原 v2（按新序号升序）',
    ).toEqual([v0.id, v2.id]);
    const reV0 = versionByNo(deleted.versions, 0);
    const reV2 = versionByNo(deleted.versions, 1);
    expect(reV0.active, '重排后 v0（原 v0）仍非激活').toBe(false);
    expect(reV0.treeHash, 'v0 快照不可变（treeHash 不变）').toBe(v0.treeHash);
    expect(reV2.active, '重排后 v1（原 v2）仍为激活版本').toBe(true);
    expect(reV2.treeHash, '原 v2 的 treeHash 不变').toBe(v2.treeHash);
    expect(reV2.parentVersionId, '父版本指向被删 v1 → 应上移到被删版本的父版本 v0（设计 §1.1）').toBe(v0.id);

    // GET /apps 详情、GET /apps 列表、GET versions 均与响应一致
    const appAfterApiDelete = await getApp(user.token, appId);
    expect(appAfterApiDelete.activeVersionId, 'GET /apps/{id} activeVersionId 应为原 v2').toBe(v2.id);
    expect(appAfterApiDelete.activeVersionNo, 'GET /apps/{id} activeVersionNo 应为 1').toBe(1);
    expect(appAfterApiDelete.currentConversationId, '默认会话下 currentConversationId 应为 appId').toBe(appId);
    const summaryAfter = (await listApps(user.token)).find((item) => item.id === appId);
    expect(summaryAfter, 'GET /apps 列表应包含该应用').toBeTruthy();
    expect(summaryAfter?.activeVersionId, 'GET /apps 列表 activeVersionId 应与详情一致').toBe(v2.id);
    expect(summaryAfter?.activeVersionNo, 'GET /apps 列表 activeVersionNo 应与详情一致').toBe(1);
    const versionsAfterApiDelete = await listVersions(user.token, appId);
    expect(versionsAfterApiDelete.map((v) => v.versionNo), 'GET versions 应为连续 [0,1]').toEqual([0, 1]);
    expect(
      versionsAfterApiDelete.map((v) => v.id),
      'GET versions 的 id 顺序应为 [原 v0, 原 v2]',
    ).toEqual([v0.id, v2.id]);
    expect(
      versionsAfterApiDelete.find((v) => v.versionNo === 1)?.active,
      'GET versions 中激活版本应为新 v1（原 v2）',
    ).toBe(true);

    // 被删版本再删 → A020005；删除当前激活版本 → A020014
    const redeletedErr = await captureApiError(deleteVersion(user.token, appId, v1.id));
    console.log(`[08A] 再删已删版本 v1 → code=${redeletedErr.code} message=${redeletedErr.message}`);
    expect(redeletedErr.code, '被删版本再次 DELETE 应返回 A020005').toBe('A020005');
    const deleteActiveErr = await captureApiError(deleteVersion(user.token, appId, v2.id));
    console.log(`[08A] DELETE 当前激活版本 → code=${deleteActiveErr.code} message=${deleteActiveErr.message}`);
    expect(deleteActiveErr.code, '删除当前激活版本应返回 A020014').toBe('A020014');
    const versionsAfterRejects = await listVersions(user.token, appId);
    expect(versionsAfterRejects.map((v) => v.versionNo), '被拒删除后版本仍为 [0,1]').toEqual([0, 1]);
    expect((await getApp(user.token, appId)).activeVersionId, '被拒删除后激活版本 id 不变').toBe(v2.id);

    // 快照文件与 DB/API 一致：v0/v1（原 v2 重命名为 v1），无 v2.tar.gz
    if (snapshotDir) {
      expect(
        snapshotTarFiles(snapshotDir),
        '删除 v1 后快照应重排为 v0.tar.gz + v1.tar.gz（原 v2 重命名为 v1）',
      ).toEqual(['v0.tar.gz', 'v1.tar.gz']);
      expect(fs.existsSync(path.join(snapshotDir, 'v2.tar.gz')), '重排后不应残留 v2.tar.gz').toBe(false);
    }

    // 激活版本内容/预览不变：v2 文件与预览源/端口均不变
    expect(
      await getFileText(user.token, appId, 'src/App.tsx'),
      '删除非激活版本不应改变激活版本文件（仍为原 v2 源码）',
    ).toBe(v2AppSource);
    const previewAfterApiDelete = await waitForPreviewRunning(user.token, appId);
    expect(previewAfterApiDelete.url, '删除非激活版本后预览 URL 不变').toBe(previewUrl);
    expect(previewAfterApiDelete.port, '删除非激活版本后预览端口不变').toBe(previewPort);
    expect(previewAfterApiDelete.activeVersionId, '预览激活版本仍为原 v2').toBe(v2.id);
    console.log(
      '[08A] API 删除中间版本：重排 [0,1]、activeVersionNo=1、激活 id 不变、父版本上移、快照重排、预览不变 ✓',
    );

    // ---- 4. 重新加载工作台，验证 UI 版本面板与新编号一致 ----------------------
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();
    await expect(versionItem(page, 2)).toHaveCount(0);
    expect(await versionNos(page), 'UI 版本面板 data-version-no 应连续为 [0,1]').toEqual([0, 1]);
    expect(await versionItem(page, 0).getAttribute('data-active'), 'v0 data-active=false').toBe('false');
    expect(await versionItem(page, 1).getAttribute('data-active'), 'v1 data-active=true').toBe('true');
    await expect(page.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '1', {
      timeout: 30_000,
    });
    const activeDeleteBtn = await deleteButtonFor(page, 1);
    await expect(activeDeleteBtn, '当前激活版本（新 v1）删除按钮应禁用').toBeDisabled();
    expect(
      (await activeDeleteBtn.getAttribute('title')) ?? '',
      '激活版本删除按钮 title 应说明不可删除',
    ).toContain('当前激活版本不可删除');
    await expect(await deleteButtonFor(page, 0), '非激活版本（v0）删除按钮应可用').toBeEnabled();
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark');
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    console.log('[08A] 刷新后 UI：版本 [0,1]、激活徽标 v1、激活版本删除按钮禁用、v0 可删除 ✓');

    // ---- 5. 活动 run 中：DELETE 返回 A020001；UI 删除按钮禁用 + 锁定提示 --------
    await page.getByTestId('build-prompt-input').fill(PROMPTS.slow);
    await page.getByTestId('build-submit-button').click();
    await expect(page.getByTestId('run-stop-button')).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId('message-user').filter({ hasText: '慢速' }).first()).toBeVisible({
      timeout: 20_000,
    });
    const runsDuringSlow = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 3,
      { label: '等待慢速 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const slowRunId = runIdOf(runsDuringSlow[0]);
    await pollUntil(() => getRun(user.token, appId, slowRunId), (run) => run.status === 'RUNNING', {
      label: '等待慢速 run 进入 RUNNING',
      timeoutMs: 45_000,
      intervalMs: 300,
    });
    // 提交 run 后前端会切到「运行」标签；切回「版本」面板验证锁定提示与删除按钮禁用
    await openPanelTab(page, 'versions');
    const lockHint = page.getByTestId('version-lock-hint');
    await expect(lockHint, '运行中应显示版本锁定提示').toBeVisible({ timeout: 20_000 });
    await expect(lockHint).toContainText('版本切换暂时锁定');
    await expect(lockHint).toContainText('删除');
    const runningDeleteBtn = await deleteButtonFor(page, 0);
    await expect(runningDeleteBtn, '运行中非激活版本删除按钮应禁用').toBeDisabled({ timeout: 20_000 });
    expect(
      (await runningDeleteBtn.getAttribute('title')) ?? '',
      '运行中删除按钮 title 应说明运行中不可删除',
    ).toContain('正在运行');
    const busyDeleteErr = await captureApiError(deleteVersion(user.token, appId, v0.id));
    console.log(`[08A] 活动 run 中 DELETE v0 → code=${busyDeleteErr.code} message=${busyDeleteErr.message}`);
    expect(busyDeleteErr.code, '活动 run 时删除版本应返回 A020001').toBe('A020001');
    expect(
      (await listVersions(user.token, appId)).map((v) => v.versionNo),
      '被拒删除后版本仍为 [0,1]',
    ).toEqual([0, 1]);

    // 停止慢速 run → CANCELLED、无新版本、恢复基线
    await page.getByTestId('run-stop-button').click();
    const cancelled = await waitForRun(user.token, appId, slowRunId, {
      timeoutMs: 90_000,
      onTransition: (run) => console.log(`[08A] 取消流程 run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(cancelled.status, '点击停止后慢速 run 应为 CANCELLED').toBe('CANCELLED');
    expect(cancelled.resultVersionId ?? null, '取消不应产出版本').toBeNull();
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect(page.getByTestId('build-submit-button')).toBeEnabled({ timeout: 60_000 });
    await expect(lockHint).toHaveCount(0, { timeout: 60_000 });
    await waitForApp(user.token, appId, (detail) => !detail.currentRun && detail.activeVersionNo === 1, {
      timeoutMs: 60_000,
    });
    expect(
      (await listVersions(user.token, appId)).map((v) => v.versionNo),
      '取消后版本仍为 [0,1]（无 v2）',
    ).toEqual([0, 1]);
    const previewAfterCancel = await waitForPreviewRunning(user.token, appId);
    expect(previewAfterCancel.url, '取消后预览 URL 不变').toBe(previewUrl);
    expect(previewAfterCancel.port).toBe(previewPort);
    expect(previewAfterCancel.activeVersionId, '取消后激活版本仍为原 v2').toBe(v2.id);
    expect(
      await getFileText(user.token, appId, 'src/App.tsx'),
      '取消后激活版本文件仍为原 v2 源码',
    ).toBe(v2AppSource);
    frame = previewFrame(page);
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    await expect(lockHint).toHaveCount(0);
    await expect(await deleteButtonFor(page, 0), '取消后 v0 删除按钮恢复可用').toBeEnabled({ timeout: 30_000 });
    console.log(
      '[08A] 活动 run：DELETE→A020001、UI 删除按钮禁用/锁定提示；取消后恢复 v1 基线、无新版本、v0 可删除 ✓',
    );

    // ---- 6. UI 删除：确认弹窗 → 取消（不删）→ 确认 → [0]、激活 v0、info banner ----
    // 先给预览 iframe 打标记：删除非激活版本不应重载预览 iframe（契约 §4.2）
    const previewMarkKey = '__e2e08DeleteMark';
    const previewMarkValue = `mark-${Date.now()}`;
    await markPreviewFrame(page, previewMarkKey, previewMarkValue);
    const previewBeforeUiDelete = await getPreview(user.token, appId);

    const modal = page.getByTestId('version-delete-modal');
    await (await deleteButtonFor(page, 0)).click();
    await expect(modal, '点击删除按钮应打开确认弹窗').toBeVisible({ timeout: 15_000 });
    await expect(modal).toContainText('v0');
    await expect(modal).toContainText('删除后不可恢复');
    await page.getByTestId('version-delete-cancel-button').click();
    await expect(modal, '取消应关闭确认弹窗').toBeHidden({ timeout: 10_000 });
    expect(await versionNos(page), '取消后版本仍为 [0,1]').toEqual([0, 1]);

    await (await deleteButtonFor(page, 0)).click();
    await expect(modal).toBeVisible({ timeout: 15_000 });
    await page.getByTestId('version-delete-confirm-button').click();
    await expect
      .poll(() => versionNos(page), { timeout: 30_000, message: '确认删除后版本列表应仅剩连续编号 [0]' })
      .toEqual([0]);
    await expect(versionItem(page, 1)).toHaveCount(0, { timeout: 30_000 });
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(modal).toBeHidden({ timeout: 15_000 });
    await expect(page.getByTestId('active-version-badge')).toHaveAttribute('data-version-no', '0', {
      timeout: 30_000,
    });
    expect(
      await versionItem(page, 0).getAttribute('data-active'),
      '删除后 v0（原 v2）应为激活版本（data-active=true）',
    ).toBe('true');
    // info banner 文案：已删除版本 v0，剩余版本已自动重新编号。
    const infoBanner = page.locator('[data-testid="error-banner"][data-kind="info"]');
    await expect(infoBanner, '删除成功应显示 info banner').toBeVisible({ timeout: 15_000 });
    await expect(infoBanner).toContainText('已删除版本');
    await expect(infoBanner).toContainText('v0');
    await expect(infoBanner).toContainText('重新编号');
    // 删除后 v0 是激活版本 → 删除按钮禁用
    const finalDeleteBtn = await deleteButtonFor(page, 0);
    await expect(finalDeleteBtn, '删除后 v0 成为激活版本，删除按钮应禁用').toBeDisabled({ timeout: 15_000 });
    expect((await finalDeleteBtn.getAttribute('title')) ?? '').toContain('当前激活版本不可删除');

    // 预览内容仍可用且 iframe 未重载；预览 URL/端口未变
    await expect
      .poll(async () => readPreviewFrameMark(page, previewMarkKey), {
        timeout: 15_000,
        intervals: [200, 400, 800],
        message: '删除非激活版本后预览 iframe 不应被重载（window 标记应保留）',
      })
      .toBe(previewMarkValue);
    const iframeSrc = await readPreviewIframeSrc(page);
    expect(new URL(iframeSrc).origin, 'iframe src 仍为同一预览源').toBe(new URL(previewUrl).origin);
    expect(new URL(iframeSrc).port, 'iframe src 端口不变').toBe(String(previewPort));
    frame = previewFrame(page);
    await expect(frame.getByTestId('board'), '删除后预览仍包含 2048 棋盘').toBeVisible({ timeout: 30_000 });
    await waitForTheme(frame, 'dark', 30_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 30_000 });
    const previewAfterUiDelete = await getPreview(user.token, appId);
    expect(previewAfterUiDelete.url, 'UI 删除后预览 URL 不变').toBe(previewUrl);
    expect(previewAfterUiDelete.port, 'UI 删除后预览端口不变').toBe(previewPort);
    expect(previewAfterUiDelete.activeVersionId, 'UI 删除后预览激活版本仍为原 v2').toBe(v2.id);
    expect(previewAfterUiDelete.port, '预览端口与删除前一致').toBe(previewBeforeUiDelete.port);

    // API/文件/快照与 UI 一致：仅剩新 v0（原 v2），激活 id 不变
    const appAfterUiDelete = await getApp(user.token, appId);
    expect(appAfterUiDelete.activeVersionId, 'UI 删除后 activeVersionId 仍为原 v2').toBe(v2.id);
    expect(appAfterUiDelete.activeVersionNo, 'UI 删除后 activeVersionNo 应为 0').toBe(0);
    const versionsAfterUiDelete = await listVersions(user.token, appId);
    expect(versionsAfterUiDelete.map((v) => v.versionNo), 'UI 删除后 GET versions 应为 [0]').toEqual([0]);
    expect(versionsAfterUiDelete[0]?.id, '剩余 v0 应为原 v2').toBe(v2.id);
    expect(versionsAfterUiDelete[0]?.active, '剩余 v0 应为激活版本').toBe(true);
    expect(versionsAfterUiDelete[0]?.treeHash, '剩余 v0 的 treeHash 仍为原 v2 的 treeHash').toBe(v2.treeHash);
    expect(
      await getFileText(user.token, appId, 'src/App.tsx'),
      'UI 删除后激活版本文件仍为原 v2 源码',
    ).toBe(v2AppSource);
    if (snapshotDir) {
      expect(
        snapshotTarFiles(snapshotDir),
        'UI 删除旧 v0 后快照应重排为仅 v0.tar.gz（原 v2）',
      ).toEqual(['v0.tar.gz']);
    }
    // 已被 UI 删除的原 v0 再删 → A020005；激活版本（原 v2）删除 → A020014（API 层兜底）
    expect(
      (await captureApiError(deleteVersion(user.token, appId, v0.id))).code,
      '已删除版本（原 v0）再删应返回 A020005',
    ).toBe('A020005');
    expect(
      (await captureApiError(deleteVersion(user.token, appId, v2.id))).code,
      '删除当前激活版本（原 v2）应返回 A020014',
    ).toBe('A020014');
    expect(
      (await listVersions(user.token, appId)).map((v) => v.versionNo),
      '被拒删除后版本仍为 [0]',
    ).toEqual([0]);
    console.log(
      '[08A] UI 删除：确认弹窗/取消/确认、列表 [0]、激活徽标 v0、info banner、按钮禁用、预览不重载且内容可用、快照仅 v0 ✓',
    );

    await saveScreenshot(page, '08-version-delete');
    expectNoErrors(errors, { label: '版本删除与自动重排全流程' });
    errors.dispose();
  });

  test('B · 新会话与模型上下文重置：默认会话历史 → 新建会话 → 首请求 msgs≈全新基线 → 续聊 msgs 增大 → 消息隔离/切回/刷新恢复 → 守卫与越权', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const user = await provisionUser('conv');
    const other = await provisionUser('convb');
    const errors = attachErrorCollector(page);
    const appName = `E2E 新会话 ${Date.now().toString(36)}`;

    // ---- 0. 记录 mock 日志起点（用于解析创建 run 首请求 msgs 作为 freshBaseline）----
    const createOffset = mockLogOffset();
    console.log(
      `[08B] mock 日志候选=${candidateMockLogPaths().join(' | ')}；当前读取=${resolveMockLogPath()}；创建 run 前偏移=${createOffset}`,
    );

    // ---- 1. 创建 2048 应用：默认会话 2 条消息（USER+AGENT）+ 1 个版本（v1）----
    const created = await createApp(user.token, { name: appName, prompt: PROMPTS.game2048 });
    const appId = created.appId;
    createdApps.push({ token: user.token, appId, label: '08B' });
    const run1Id = created.runId ?? runIdOf(await waitForLatestRun(user.token, appId, { timeoutMs: 30_000 }));
    const run1 = await waitForRun(user.token, appId, run1Id, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[08B] run1 ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(run1.status, `创建 run 应成功；error=${run1.errorCode}/${run1.errorMessage}`).toBe('SUCCEEDED');
    expect(run1.conversationId, '默认会话中创建的 run 应归属 appId 会话').toBe(appId);

    // 解析创建 run 的首请求（scene=2048 step=0）：作为「全新上下文」基线
    const createFirst = firstRequestSince(createOffset, PROMPTS.game2048, '创建应用 run（2048）');
    const freshBaseline = createFirst.msgs;
    expect(createFirst.scene, '创建 run 首请求应为 2048 场景').toBe('2048');
    expect(createFirst.step, '创建 run 首请求应为 step=0').toBe(0);
    console.log(
      `[08B] 全新上下文基线：创建 run 首请求 scene=${createFirst.scene} step=${createFirst.step} msgs=${freshBaseline}（prompt="${createFirst.prompt.slice(0, 24)}…"）`,
    );

    const preview1 = await waitForPreviewRunning(user.token, appId);
    const previewUrl = preview1.url as string;
    const previewPort = preview1.port as number;
    const defaultTitle = expectedConversationTitle(PROMPTS.game2048);

    // 默认会话：1 个会话、2 条消息（USER+AGENT）、1 个版本（等待 AGENT 消息持久化，避免 run 终态与消息落库的瞬时竞态）
    const versions0 = await listVersions(user.token, appId);
    expect(versions0.map((v) => v.versionNo), '创建成功应有 v0/v1').toEqual([0, 1]);
    const v1 = versionByNo(versions0, 1);
    expect(v1.active, 'v1 应为激活版本').toBe(true);
    const conversations0 = await pollUntil(
      () => listConversations(user.token, appId),
      (list) => list.length === 1 && list[0]?.messageCount === 2,
      { label: '等待默认会话 messageCount=2', timeoutMs: 30_000, intervalMs: 300 },
    );
    expect(conversations0.map((c) => c.id), '初始应只有默认会话（id=appId）').toEqual([appId]);
    const defaultConv0 = conversationById(conversations0, appId);
    expect(defaultConv0.seqNo, '默认会话 seqNo=0').toBe(0);
    expect(defaultConv0.current, '默认会话应为当前会话').toBe(true);
    expect(defaultConv0.messageCount, '默认会话应有 2 条消息').toBe(2);
    expect(defaultConv0.title, '默认会话标题应为第一条 USER 需求截断').toBe(defaultTitle);
    const defaultMessages0 = await pollUntil(
      () => listMessages(user.token, appId),
      (list) => list.length >= 2 && list.some((m) => m.senderType === 'AGENT'),
      { label: '等待默认会话 AGENT 消息持久化', timeoutMs: 30_000, intervalMs: 300 },
    );
    expect(defaultMessages0.map((m) => m.senderType), '默认会话消息应为 USER+AGENT').toEqual(['USER', 'AGENT']);
    expect(defaultMessages0[0]?.content, '默认会话首条应为 2048 需求').toBe(PROMPTS.game2048);
    expect(defaultMessages0[1]?.content, '默认会话助手消息应为 2048 完成文案').toContain('已生成可玩的 2048 游戏');
    expect(
      defaultMessages0.every((m) => m.conversationId === appId),
      '默认会话消息 conversationId 应为 appId',
    ).toBe(true);
    const app0 = await getApp(user.token, appId);
    expect(app0.currentConversationId, '默认会话下 app.currentConversationId=appId').toBe(appId);
    expect(app0.activeVersionNo, '创建后激活版本应为 v1').toBe(1);
    console.log(`[08B] 默认会话就绪：id=${appId} title="${defaultTitle}" messages=2 versions=[0,1]`);

    // ---- 2. 打开工作台 → 会话下拉初始为默认会话 → 点击「新会话」----
    await loginViaUi(page, user.username, user.password);
    await openWorkbench(page, appId);
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    let frame = previewFrame(page);
    await waitForTheme(frame, 'light');
    const convSelect = page.getByTestId('conversation-select');
    const newConvBtn = page.getByTestId('new-conversation-button');
    await expect(convSelect, '会话下拉应可见').toBeVisible({ timeout: 15_000 });
    await expect(convSelect, '初始选中默认会话').toHaveValue(appId, { timeout: 15_000 });
    await expect(convSelect.locator('option'), '初始会话下拉应只有 1 项').toHaveCount(1);
    await expect(newConvBtn, '新会话按钮初始可用').toBeEnabled({ timeout: 15_000 });
    await expect(
      page.getByTestId('message-user').filter({ hasText: '2048' }).first(),
      '初始消息面板显示默认会话消息',
    ).toBeVisible({ timeout: 15_000 });

    await newConvBtn.click();
    const newConvId = `${appId}-c1`;
    await expect(convSelect, '新建会话后下拉应选中新会话 {appId}-c1').toHaveValue(newConvId, { timeout: 20_000 });
    await expect(convSelect.locator('option'), '新建后会话下拉应有 2 项').toHaveCount(2);
    const emptyState = page.getByTestId('messages-empty');
    await expect(emptyState, '新会话消息面板应为空态').toBeVisible({ timeout: 15_000 });
    await expect(emptyState, '新会话空态应提示不携带历史上下文（契约 §4.3）').toContainText(
      '不会携带之前会话的上下文',
    );
    await expect(emptyState).toContainText('新会话');
    await expect(page.getByTestId('message-user'), '新会话不应显示旧 USER 消息').toHaveCount(0);
    await expect(page.getByTestId('message-agent'), '新会话不应显示旧 AGENT 消息').toHaveCount(0);
    await expect(newConvBtn, '创建完成后新会话按钮恢复可用').toBeEnabled({ timeout: 15_000 });

    // API 契约：2 个会话、新会话 c1/seqNo=1/current/title=新会话 1/messageCount=0
    const conversations1 = await listConversations(user.token, appId);
    expect(conversations1.map((c) => c.id), '会话列表应为 [appId, appId-c1]').toEqual([appId, newConvId]);
    expect(conversations1.map((c) => c.seqNo), 'seqNo 应为 [0,1]').toEqual([0, 1]);
    expect(conversations1.map((c) => c.current), 'current 应为 [false,true]').toEqual([false, true]);
    const defaultConv1 = conversationById(conversations1, appId);
    const newConv1 = conversationById(conversations1, newConvId);
    expect(defaultConv1.messageCount, '切到新会话后默认会话仍保留 2 条消息').toBe(2);
    expect(defaultConv1.title).toBe(defaultTitle);
    expect(newConv1.seqNo, '新会话 seqNo=1').toBe(1);
    expect(newConv1.current, '新会话应为当前会话').toBe(true);
    expect(newConv1.messageCount, '新会话 messageCount=0').toBe(0);
    expect(newConv1.title, '新会话无 USER 消息时标题兜底为「新会话 1」').toBe('新会话 1');
    expect(await listMessages(user.token, appId), 'GET messages（新会话）应为空').toEqual([]);
    const appAfterNewConv = await getApp(user.token, appId);
    expect(appAfterNewConv.currentConversationId, 'app.currentConversationId 应为新会话 id').toBe(newConvId);
    expect(appAfterNewConv.activeVersionNo, '新建会话不应改变激活版本').toBe(1);
    expect((await listVersions(user.token, appId)).map((v) => v.versionNo), '新建会话不应改变版本').toEqual([0, 1]);
    expect(
      await getFileText(user.token, appId, 'src/App.tsx'),
      '新建会话不应改变应用文件',
    ).toContain('data-theme="light"');
    const previewAfterNewConv = await getPreview(user.token, appId);
    expect(previewAfterNewConv.url, '新建会话不应改变预览 URL').toBe(previewUrl);
    expect(previewAfterNewConv.port, '新建会话不应改变预览端口').toBe(previewPort);
    expect((await listRuns(user.token, appId)).length, '新建会话不应改变运行历史').toBe(1);
    console.log(
      `[08B] 新建会话：id=${newConvId} seqNo=1 title="新会话 1" messageCount=0，消息为空；旧会话/版本/文件/预览/运行历史保留 ✓`,
    );

    // 已是空会话时再次点击「新会话」不应重复创建（契约 §4.3）
    await newConvBtn.click();
    await page.waitForTimeout(800);
    expect(
      (await listConversations(user.token, appId)).map((c) => c.id),
      '空会话下再次点击新会话不应创建 c2',
    ).toEqual([appId, newConvId]);
    await expect(convSelect).toHaveValue(newConvId);

    // ---- 3. 新会话第一次 modify run（UI 提交）→ v2；首请求 msgs 应回到全新基线 ----
    const runAOffset = mockLogOffset();
    await page.getByTestId('build-prompt-input').fill(NEW_PROMPT_1);
    await page.getByTestId('build-submit-button').click();
    await expect(
      page.getByTestId('message-user').filter({ hasText: '把界面改成深色主题并增加撤销功能' }).first(),
      '新会话应显示本次 USER 消息',
    ).toBeVisible({ timeout: 20_000 });
    const runsAfterA = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 2,
      { label: '等待新会话第一次 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const runAId = runIdOf(runsAfterA[0]);
    expect(runAId).not.toBe(run1Id);
    const runA = await waitForRun(user.token, appId, runAId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[08B] runA（新会话 #1）${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(runA.status, `新会话第一次 modify run 应成功；error=${runA.errorCode}/${runA.errorMessage}`).toBe(
      'SUCCEEDED',
    );
    expect(runA.conversationId, 'runA 应归属新会话').toBe(newConvId);
    expect(runA.resultVersionNo, 'runA 应生成 v2').toBe(2);
    await waitForApp(user.token, appId, (detail) => detail.activeVersionNo === 2 && !detail.currentRun, {
      timeoutMs: 60_000,
    });
    const versionsAfterA = await listVersions(user.token, appId);
    expect(versionsAfterA.map((v) => v.versionNo), '新会话第一次成功后应有 v0/v1/v2').toEqual([0, 1, 2]);
    const v2 = versionByNo(versionsAfterA, 2);
    expect(v2.active, 'v2 应为激活版本').toBe(true);
    expect(v2.runId, 'v2 应关联 runA').toBe(runAId);
    expect(v2.parentVersionId, 'v2 的父版本应为 v1').toBe(v1.id);

    const firstA = firstRequestSince(runAOffset, NEW_PROMPT_1, '新会话第一次 modify run');
    expect(firstA.scene, '新会话第一次 run 首请求应为 modify 场景').toBe('modify');
    expect(firstA.step, '新会话第一次 run 首请求应为 step=0').toBe(0);
    const n1 = firstA.msgs;
    console.log(
      `[08B] 新会话首次 run 首请求：msgs=${n1}（全新上下文基线=${freshBaseline}；若未重置而携带旧会话历史，msgs 会远大于此）`,
    );
    expect(
      n1,
      `新会话首个请求应使用全新上下文：msgs=${n1} 应≈创建应用首请求基线 ${freshBaseline}（差值≤1）`,
    ).toBeLessThanOrEqual(freshBaseline + 1);
    expect(n1, `新会话首个请求 msgs=${n1} 应为很小值（≤4），不应接近携带旧会话历史时的量级`).toBeLessThanOrEqual(4);

    // UI：新会话第一次 run 的消息/助手回复
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect
      .poll(async () => (await page.getByTestId('message-agent').allInnerTexts()).join('\n'), {
        timeout: 90_000,
        message: '新会话 UI 应显示助手完成文案',
      })
      .toContain('已把界面改为深色主题');
    await expect(
      page.getByTestId('message-user').filter({ hasText: '把界面改成深色主题并增加撤销功能' }).first(),
    ).toBeVisible();
    const messagesAfterA = await pollUntil(
      () => listMessages(user.token, appId),
      (list) => list.length >= 2 && list.filter((m) => m.senderType === 'AGENT').length >= 1,
      { label: '等待新会话第一次 run 的 AGENT 消息持久化', timeoutMs: 30_000, intervalMs: 300 },
    );
    expect(messagesAfterA.map((m) => m.senderType), '新会话第一次 run 后应有 USER+AGENT 2 条消息').toEqual([
      'USER',
      'AGENT',
    ]);
    expect(messagesAfterA[0]?.content, '新会话第 1 条 USER 消息应为新需求').toBe(NEW_PROMPT_1);
    expect(messagesAfterA[1]?.content, '新会话第 1 条 AGENT 消息应为 modify 完成文案').toContain(
      '已把界面改为深色主题',
    );
    expect(
      messagesAfterA.every((m) => m.conversationId === newConvId),
      '新会话消息 conversationId 应为新会话 id',
    ).toBe(true);
    // 等 UI 刷新到持久化结果（避免后续步骤在 live bubble / 刷新中间态上继续）
    await expect(page.getByTestId('message-user'), '新会话 UI 应有 1 条 USER 消息').toHaveCount(1, {
      timeout: 60_000,
    });
    await expect(page.getByTestId('message-agent'), '新会话 UI 应有 1 条 AGENT 消息').toHaveCount(1, {
      timeout: 60_000,
    });
    console.log(`[08B] 新会话第一次 run 成功 → v2，消息仅 2 条且 conversationId=${newConvId} ✓`);

    // ---- 4. 同一新会话第二次 modify run（UI 提交）→ v3；首请求 msgs 应显著增大 ----
    await expect(page.getByTestId('build-submit-button')).toBeEnabled({ timeout: 60_000 });
    const runBOffset = mockLogOffset();
    await page.getByTestId('build-prompt-input').fill(NEW_PROMPT_2);
    await page.getByTestId('build-submit-button').click();
    await expect(
      page.getByTestId('message-user').filter({ hasText: '继续在新会话里调整深色主题与撤销按钮样式' }).first(),
      '同一新会话应追加第二条 USER 消息',
    ).toBeVisible({ timeout: 20_000 });
    const runsAfterB = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 3,
      { label: '等待新会话第二次 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const runBId = runIdOf(runsAfterB[0]);
    expect(runBId).not.toBe(runAId);
    const runB = await waitForRun(user.token, appId, runBId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[08B] runB（新会话 #2）${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(runB.status, `新会话第二次 modify run 应成功；error=${runB.errorCode}/${runB.errorMessage}`).toBe(
      'SUCCEEDED',
    );
    expect(runB.conversationId, 'runB 应归属新会话').toBe(newConvId);
    expect(runB.resultVersionNo, 'runB 应生成 v3').toBe(3);
    await waitForApp(user.token, appId, (detail) => detail.activeVersionNo === 3 && !detail.currentRun, {
      timeoutMs: 60_000,
    });
    const versionsAfterB = await listVersions(user.token, appId);
    expect(versionsAfterB.map((v) => v.versionNo), '新会话第二次成功后应有 v0..v3').toEqual([0, 1, 2, 3]);
    const v3 = versionByNo(versionsAfterB, 3);
    expect(v3.active, 'v3 应为激活版本').toBe(true);
    expect(v3.runId, 'v3 应关联 runB').toBe(runBId);
    expect(v3.parentVersionId, 'v3 的父版本应为 v2').toBe(v2.id);

    const firstB = firstRequestSince(runBOffset, NEW_PROMPT_2, '新会话第二次 modify run');
    expect(firstB.scene, '新会话续聊首请求应为 modify 场景').toBe('modify');
    expect(firstB.step, '新会话续聊首请求应为 step=0').toBe(0);
    const n2 = firstB.msgs;
    console.log(`[08B] 新会话续聊首请求：msgs=${n2}；对比 首次=${n1}（全新基线=${freshBaseline}）`);
    expect(
      n2,
      `同一新会话续聊应携带该会话历史上下文：续聊首请求 msgs=${n2} 应大于首次 msgs=${n1}`,
    ).toBeGreaterThan(n1);
    expect(n2 - n1, `续聊首请求 msgs 应明显大于首次（首次=${n1}，续聊=${n2}）`).toBeGreaterThanOrEqual(2);
    expect(n2, `续聊首请求 msgs=${n2} 应明显大于全新上下文基线 ${freshBaseline}`).toBeGreaterThan(
      freshBaseline + 2,
    );

    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect
      .poll(async () => page.getByTestId('message-agent').count(), {
        timeout: 90_000,
        message: '新会话 UI 应显示 2 条助手消息',
      })
      .toBe(2);
    await expect(
      page.getByTestId('message-user').filter({ hasText: '继续在新会话里调整深色主题与撤销按钮样式' }).first(),
    ).toBeVisible();

    // 新会话 4 条消息：两次 run 的 USER/AGENT；不含旧会话消息；conversationId 均为新会话
    const messagesAfterB = await pollUntil(
      () => listMessages(user.token, appId),
      (list) => list.length >= 4 && list.filter((m) => m.senderType === 'AGENT').length >= 2,
      { label: '等待新会话第二次 run 的 AGENT 消息持久化', timeoutMs: 30_000, intervalMs: 300 },
    );
    expect(
      messagesAfterB.map((m) => m.senderType),
      `新会话消息应为 [USER, AGENT, USER, AGENT]；实际摘要=${messageDigest(messagesAfterB)}`,
    ).toEqual(['USER', 'AGENT', 'USER', 'AGENT']);
    expect(messagesAfterB[0]?.content, '第 1 条 USER 消息').toBe(NEW_PROMPT_1);
    expect(messagesAfterB[2]?.content, '第 2 条 USER 消息').toBe(NEW_PROMPT_2);
    expect(messagesAfterB[1]?.content, '第 1 条 AGENT 消息').toContain('已把界面改为深色主题');
    expect(messagesAfterB[3]?.content, '第 2 条 AGENT 消息').toContain('已把界面改为深色主题');
    expect(
      messagesAfterB.every((m) => m.conversationId === newConvId),
      '新会话全部消息 conversationId 应为新会话 id',
    ).toBe(true);
    expect(
      messagesAfterB.some((m) => (m.content ?? '').includes('做一个可玩的 2048 网页游戏')),
      '新会话消息不应包含旧会话的 2048 需求',
    ).toBe(false);
    // 注意：modify 场景助手完成文案本身含「增加撤销上一步功能」字样，不能用该短语判断旧会话泄漏；
    // 以「新会话 USER 消息恰为两条新需求」+「无旧会话需求原文/其它会话需求原文」为准。
    expect(
      messagesAfterB.filter((m) => m.senderType === 'USER').map((m) => m.content),
      '新会话 USER 消息应仅为两次新需求（不含旧会话需求）',
    ).toEqual([NEW_PROMPT_1, NEW_PROMPT_2]);
    expect(
      messagesAfterB.some((m) => m.content === PROMPTS.modify || m.content === PROMPTS.game2048 || m.content === PROMPTS.slow),
      '新会话消息不应出现旧会话/其它会话的需求原文',
    ).toBe(false);
    // UI 需已刷新为两条 run 的持久化消息（2 USER + 2 AGENT），再进入会话切换/刷新断言
    await expect(page.getByTestId('message-user'), '新会话 UI 应有 2 条 USER 消息').toHaveCount(2, {
      timeout: 60_000,
    });
    await expect(page.getByTestId('message-agent'), '新会话 UI 应有 2 条 AGENT 消息').toHaveCount(2, {
      timeout: 60_000,
    });

    // 会话列表：新会话 messageCount=4、标题更新为首条 USER 需求截断；默认会话 messageCount 仍为 2 且非当前
    const conversations2 = await pollUntil(
      () => listConversations(user.token, appId),
      (list) => list.some((c) => c.id === newConvId && c.messageCount === 4),
      { label: '等待新会话 messageCount=4', timeoutMs: 30_000, intervalMs: 300 },
    );
    const newConv2 = conversationById(conversations2, newConvId);
    const defaultConv2 = conversationById(conversations2, appId);
    expect(newConv2.messageCount, '新会话 messageCount 应为 4').toBe(4);
    expect(newConv2.current, '新会话仍为当前会话').toBe(true);
    expect(newConv2.title, '新会话标题应更新为第一条 USER 需求截断').toBe(
      expectedConversationTitle(NEW_PROMPT_1),
    );
    expect(defaultConv2.messageCount, '默认会话 messageCount 应保持 2（消息按会话隔离）').toBe(2);
    expect(defaultConv2.current, '默认会话应为非当前').toBe(false);

    // 预览 URL/端口不变；应用文件/版本保留（v3 深色 + 撤销）
    const previewAfterRuns = await getPreview(user.token, appId);
    expect(previewAfterRuns.url, '新会话 run 后预览 URL 仍不变').toBe(previewUrl);
    expect(previewAfterRuns.port, '新会话 run 后预览端口仍不变').toBe(previewPort);
    expect(previewAfterRuns.activeVersionId, '预览激活版本应为 v3').toBe(v3.id);
    await waitForPreviewApp(page, 'board');
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    console.log(
      `[08B] 同一新会话连续两次 modify 均成功（v2→v3）：首请求 msgs ${n1} → ${n2}（全新基线 ${freshBaseline}）；消息 4 条且不含旧会话内容 ✓`,
    );

    // ---- 5. 切回旧会话：消息恢复为旧会话 2 条；UI/API 一致 ----
    await convSelect.selectOption(appId);
    await expect(convSelect, '切回旧会话后下拉应选中 appId').toHaveValue(appId, { timeout: 20_000 });
    await expect(page.getByTestId('message-user'), '旧会话 UI 应只有 1 条 USER 消息').toHaveCount(1, {
      timeout: 20_000,
    });
    await expect(page.getByTestId('message-agent'), '旧会话 UI 应只有 1 条 AGENT 消息').toHaveCount(1, {
      timeout: 20_000,
    });
    await expect(page.getByTestId('message-user').first(), '旧会话应显示原 2048 需求').toContainText(
      '做一个可玩的 2048 网页游戏',
    );
    await expect(page.getByTestId('messages-empty')).toHaveCount(0);
    const conversationsOld = await listConversations(user.token, appId);
    expect(conversationsOld.map((c) => c.current), '切回默认会话后 current 应为 [true,false]').toEqual([true, false]);
    const oldMessages = await listMessages(user.token, appId);
    expect(oldMessages.map((m) => m.senderType), '旧会话消息应恢复为 2 条（USER+AGENT）').toEqual(['USER', 'AGENT']);
    expect(oldMessages[0]?.content, '旧会话首条应为原 2048 需求').toBe(PROMPTS.game2048);
    expect(oldMessages[1]?.content, '旧会话助手消息应为 2048 完成文案').toContain('已生成可玩的 2048 游戏');
    expect(oldMessages.every((m) => m.conversationId === appId), '旧会话消息 conversationId 应为 appId').toBe(true);
    expect(
      oldMessages.some((m) => (m.content ?? '').includes('新会话')),
      '旧会话消息不应混入新会话消息',
    ).toBe(false);
    expect((await getApp(user.token, appId)).currentConversationId, '切回默认会话后 app.currentConversationId=appId').toBe(
      appId,
    );
    console.log('[08B] UI 切回旧会话：旧消息 2 条恢复、新会话消息不混入 ✓');

    // ---- 6. 再切回新会话：消息恢复 4 条 ----
    await convSelect.selectOption(newConvId);
    await expect(convSelect, '切回新会话后下拉应选中 c1').toHaveValue(newConvId, { timeout: 20_000 });
    await expect(page.getByTestId('message-user'), '新会话 UI 应恢复 2 条 USER 消息').toHaveCount(2, {
      timeout: 20_000,
    });
    await expect(page.getByTestId('message-agent'), '新会话 UI 应恢复 2 条 AGENT 消息').toHaveCount(2, {
      timeout: 20_000,
    });
    await expect(page.getByTestId('messages-panel')).toContainText('在新会话里把界面改成深色主题');
    await expect(page.getByTestId('messages-panel')).toContainText('继续在新会话里调整深色主题');
    const newMessagesAgain = await listMessages(user.token, appId);
    expect(newMessagesAgain.map((m) => m.content), '切回新会话后消息内容应与之前一致').toEqual(
      messagesAfterB.map((m) => m.content),
    );
    console.log('[08B] UI 再切回新会话：4 条消息恢复 ✓');

    // ---- 7. 页面刷新：当前会话（新会话）、消息、会话下拉列表恢复 ----
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    await expect(convSelect, '刷新后当前会话应恢复为新会话 c1').toHaveValue(newConvId, { timeout: 30_000 });
    await expect(convSelect.locator('option'), '刷新后会话下拉应恢复 2 项').toHaveCount(2);
    await expect(page.getByTestId('message-user'), '刷新后新会话 2 条 USER 消息恢复').toHaveCount(2, {
      timeout: 30_000,
    });
    await expect(page.getByTestId('message-agent'), '刷新后新会话 2 条 AGENT 消息恢复').toHaveCount(2, {
      timeout: 30_000,
    });
    await expect(page.getByTestId('messages-panel')).toContainText('在新会话里把界面改成深色主题');
    await expect(page.getByTestId('messages-panel')).toContainText('继续在新会话里调整深色主题');
    await expect(page.getByTestId('messages-empty')).toHaveCount(0);
    const optionTexts = (await convSelect.locator('option').allTextContents()).map((text) => text.trim());
    expect(optionTexts, '刷新后会话下拉选项文案应为 [旧会话标题, 新会话标题]').toEqual([
      defaultTitle,
      expectedConversationTitle(NEW_PROMPT_1),
    ]);
    const appAfterReload = await getApp(user.token, appId);
    expect(appAfterReload.currentConversationId, '刷新后 app.currentConversationId 仍为新会话').toBe(newConvId);
    expect(appAfterReload.activeVersionNo, '刷新后激活版本仍为 v3').toBe(3);
    expect((await listVersions(user.token, appId)).map((v) => v.versionNo), '刷新后版本仍为 v0..v3').toEqual([
      0, 1, 2, 3,
    ]);
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark');
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    console.log('[08B] 整页刷新：当前会话 c1、4 条消息、2 项会话下拉、v3/深色预览全部恢复 ✓');

    // ---- 8. 错误/守卫：不存在会话 A020015；跨用户拒绝；活动 run 时 A020001 且 UI 禁用 ----
    const notFoundErr = await captureApiError(activateConversation(user.token, appId, `${appId}-c999`));
    console.log(`[08B] 切换到不存在会话 → code=${notFoundErr.code} message=${notFoundErr.message}`);
    expect(notFoundErr.code, '切换到不存在/不属于该应用的会话应返回 A020015').toBe('A020015');
    expect((await getApp(user.token, appId)).currentConversationId, 'A020015 后当前会话不变').toBe(newConvId);
    expect(
      (await listConversations(user.token, appId)).map((c) => c.id),
      'A020015 后会话列表不变',
    ).toEqual([appId, newConvId]);

    // 跨用户：B 对 A 的会话/消息接口全部被拒（A020004），且无副作用
    const crossCases: Array<{ label: string; run: () => Promise<unknown> }> = [
      { label: 'GET conversations', run: () => listConversations(other.token, appId) },
      { label: 'POST conversations', run: () => createConversation(other.token, appId) },
      { label: 'POST activate', run: () => activateConversation(other.token, appId, newConvId) },
      { label: 'GET messages', run: () => listMessages(other.token, appId) },
    ];
    for (const item of crossCases) {
      const error = await captureApiError(item.run());
      console.log(`[08B] 跨用户 ${item.label} → code=${error.code}`);
      expect(error.code, `用户 B 调用 ${item.label} 应被拒（A020004）`).toBe('A020004');
    }
    expect(
      (await listConversations(user.token, appId)).map((c) => c.id),
      '跨用户尝试后会话列表不变',
    ).toEqual([appId, newConvId]);
    expect((await getApp(user.token, appId)).currentConversationId, '跨用户尝试后当前会话不变').toBe(newConvId);
    expect((await listMessages(user.token, appId)).length, '跨用户尝试后新会话消息仍为 4 条').toBe(4);

    // 活动 run（慢速）中：新建/切换会话 A020001，UI 按钮禁用；不产生新会话/切换
    await page.getByTestId('build-prompt-input').fill(PROMPTS.slow);
    await page.getByTestId('build-submit-button').click();
    await expect(page.getByTestId('run-stop-button')).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId('message-user').filter({ hasText: '慢速' }).first()).toBeVisible({
      timeout: 20_000,
    });
    const runsDuringSlow = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 4,
      { label: '等待慢速 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const slowRunId = runIdOf(runsDuringSlow[0]);
    await pollUntil(() => getRun(user.token, appId, slowRunId), (run) => run.status === 'RUNNING', {
      label: '等待慢速 run 进入 RUNNING',
      timeoutMs: 45_000,
      intervalMs: 300,
    });
    // UI：运行中「新会话」与「会话下拉」禁用（契约 §4.3）
    await expect(newConvBtn, '运行中新会话按钮应禁用').toBeDisabled({ timeout: 20_000 });
    await expect(convSelect, '运行中会话下拉应禁用').toBeDisabled({ timeout: 20_000 });
    const busyCreateErr = await captureApiError(createConversation(user.token, appId));
    console.log(`[08B] 活动 run 中 POST conversations → code=${busyCreateErr.code} message=${busyCreateErr.message}`);
    expect(busyCreateErr.code, '活动 run 时新建会话应返回 A020001').toBe('A020001');
    const busyActivateErr = await captureApiError(activateConversation(user.token, appId, appId));
    console.log(`[08B] 活动 run 中 POST activate → code=${busyActivateErr.code} message=${busyActivateErr.message}`);
    expect(busyActivateErr.code, '活动 run 时切换会话应返回 A020001').toBe('A020001');
    const conversationsDuring = await listConversations(user.token, appId);
    expect(conversationsDuring.map((c) => c.id), '活动 run 中被拒后不应创建 c2').toEqual([appId, newConvId]);
    expect(conversationsDuring.map((c) => c.current), '活动 run 中被拒后当前会话仍为新会话').toEqual([false, true]);
    expect((await getApp(user.token, appId)).currentConversationId, '活动 run 被拒后 currentConversationId 仍为新会话').toBe(
      newConvId,
    );

    // 停止慢速 run → CANCELLED；无新版本；会话按钮恢复可用
    await page.getByTestId('run-stop-button').click();
    const cancelled = await waitForRun(user.token, appId, slowRunId, {
      timeoutMs: 90_000,
      onTransition: (run) => console.log(`[08B] 取消流程 run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(cancelled.status, '点击停止后慢速 run 应为 CANCELLED').toBe('CANCELLED');
    expect(cancelled.resultVersionId ?? null, '取消不应产出版本').toBeNull();
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect(newConvBtn, '取消后新会话按钮恢复可用').toBeEnabled({ timeout: 60_000 });
    await expect(convSelect, '取消后会话下拉恢复可用').toBeEnabled({ timeout: 60_000 });
    await waitForApp(user.token, appId, (detail) => !detail.currentRun && detail.activeVersionNo === 3, {
      timeoutMs: 60_000,
    });
    expect(
      (await listVersions(user.token, appId)).map((v) => v.versionNo),
      '取消后版本仍为 v0..v3（无 v4）',
    ).toEqual([0, 1, 2, 3]);

    // 取消的慢速 run 的用户消息只进新会话；旧会话消息不受影响（切回旧会话仍 2 条）
    await convSelect.selectOption(appId);
    await expect(convSelect).toHaveValue(appId, { timeout: 20_000 });
    await expect(page.getByTestId('message-user'), '取消 slow run 后旧会话仍只有 1 条 USER 消息').toHaveCount(1, {
      timeout: 20_000,
    });
    await expect(page.getByTestId('message-agent'), '取消 slow run 后旧会话仍只有 1 条 AGENT 消息').toHaveCount(1, {
      timeout: 20_000,
    });
    const oldMessagesAfterSlow = await listMessages(user.token, appId);
    expect(oldMessagesAfterSlow.length, '旧会话消息仍为 2 条（慢速 run 归属新会话）').toBe(2);
    expect(
      oldMessagesAfterSlow.some((m) => (m.content ?? '').includes('慢速')),
      '旧会话不应出现新会话的慢速需求',
    ).toBe(false);
    await convSelect.selectOption(newConvId);
    await expect(convSelect).toHaveValue(newConvId, { timeout: 20_000 });
    await expect(page.getByTestId('message-user'), '新会话应包含两次成功需求 + 慢速需求共 3 条 USER 消息').toHaveCount(
      3,
      { timeout: 20_000 },
    );
    await expect(page.getByTestId('message-user').filter({ hasText: '慢速' }).first(), '慢速需求应属于新会话').toBeVisible();
    const newMessagesAfterSlow = await listMessages(user.token, appId);
    expect(
      newMessagesAfterSlow.filter((m) => m.senderType === 'USER').length,
      '新会话 USER 消息应有 3 条',
    ).toBe(3);
    expect(
      newMessagesAfterSlow.some((m) => (m.content ?? '').includes('慢速')),
      '新会话应包含慢速需求用户消息',
    ).toBe(true);
    expect(
      newMessagesAfterSlow.every((m) => m.conversationId === newConvId),
      '慢速 run 消息 conversationId 仍为新会话',
    ).toBe(true);
    console.log(
      '[08B] 活动 run 守卫：新建/切换→A020001、UI 按钮禁用；取消后无新版本；慢速消息只进新会话、旧会话仍 2 条 ✓',
    );

    await saveScreenshot(page, '08-conversation-context-reset');
    expectNoErrors(errors, { label: '新会话与模型上下文重置全流程' });
    errors.dispose();
  });
});
