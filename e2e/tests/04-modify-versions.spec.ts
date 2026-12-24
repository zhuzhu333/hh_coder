/**
 * 04 · 多轮修改（深色主题 + 撤销一步）与版本切换 / 并发互斥。
 * 覆盖：在 2048 应用（v1）上提交修改 → v2 成功；v1/v2 均保留；原 2048 规则仍正确；
 *       深色主题生效、撤销恢复棋盘/分数/合并后状态、撤销栈刷新后仍可撤销（最高分保留）；
 *       版本切换 v1↔v2：预览源/端口不变、localStorage 未清空、文件与预览源码同步、其他版本不丢；
 *       活动 run 时 POST activate 返回 A020001、取消后恢复基线且不产生新版本、之后仍可刷新恢复。
 * 对应需求 §8.4 / T-10 / E2E 清单 ③④⑤⑦。
 */
import { expect, test } from '@playwright/test';
import { FRONT_BASE_URL, PREVIEW_PORT_MAX, PREVIEW_PORT_MIN, PROMPTS, TIMEOUTS } from '../lib/env';
import {
  activateVersionViaUi,
  attachErrorCollector,
  createAppViaHero,
  expectActiveVersionBadge,
  expectNoErrors,
  loginViaUi,
  openPanelTab,
  previewFrame,
  readHeaderName,
  reloadPreviewFrame,
  saveScreenshot,
  versionItem,
  waitForPreviewApp,
  waitForPreviewStable,
} from '../lib/ui';
import {
  activateVersion,
  cancelRun,
  captureApiError,
  getApp,
  getFileText,
  getPreview,
  getRun,
  listMessages,
  listRuns,
  listVersions,
  pollUntil,
  provisionUser,
  runIdOf,
  submitRun,
  waitForApp,
  waitForLatestRun,
  waitForPreviewRunning,
  waitForRun,
} from '../lib/api';
import { collectSse, parsedEvents } from '../lib/sse';
import {
  board,
  injectGameState,
  pressKey,
  readAppBackground,
  readBest,
  readBoard,
  readScore,
  readStoredGameState,
  readTheme,
  readTileCount,
  rgbSum,
  tileCount,
  waitForBoard,
  waitForOverlay,
  waitForScore,
  waitForTheme,
} from '../lib/game2048';
import { outputPathExists, readOutputText, resolveAppOutputDir } from '../lib/workspace';

const PRE_OVER_BOARD = board(
  [8, 8, 8, 32],
  [8, 32, 16, 32],
  [32, 16, 8, 16],
  [16, 8, 32, 8],
);
const KNOWN_BOARD = board([2, 4, 0, 0]);

/** 读取预览源 Vite dev server 实际提供的模块内容（验证文件切换与预览源码同步）。 */
async function readPreviewModule(previewUrl: string, modulePath = '/src/App.tsx'): Promise<string> {
  const response = await fetch(new URL(modulePath, previewUrl));
  if (!response.ok) {
    throw new Error(`预览源模块 ${modulePath} 返回 HTTP ${response.status}`);
  }
  return response.text();
}

test.describe('修改 / 版本切换 / 并发互斥', () => {
  test('2048 → 深色+撤销 v2 → 撤销/规则/刷新 → v1↔v2 切换（源不变/数据保留/文件同步）→ 活动 run 时切换忙/取消恢复基线 → 刷新恢复', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const user = await provisionUser('mod');
    const errors = attachErrorCollector(page);

    // ---- 1. 创建 2048（v1）并等待成功 ----------------------------------------
    await loginViaUi(page, user.username, user.password);
    const { appId } = await createAppViaHero(page, PROMPTS.game2048);
    console.log(`[04] 已创建 2048 应用 appId=${appId}`);
    const run1Lite = await waitForLatestRun(user.token, appId, { timeoutMs: 30_000 });
    const run1Id = runIdOf(run1Lite);
    const run1 = await waitForRun(user.token, appId, run1Id, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[04] run1 ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(run1.status, `run1 应成功；error=${run1.errorCode}/${run1.errorMessage}`).toBe('SUCCEEDED');
    const appAfterV1 = await getApp(user.token, appId);
    expect(appAfterV1.activeVersionNo).toBe(1);
    const versionsV1 = await listVersions(user.token, appId);
    expect(versionsV1.map((v) => v.versionNo)).toEqual([0, 1]);
    const v0 = versionsV1.find((v) => v.versionNo === 0);
    const v1 = versionsV1.find((v) => v.versionNo === 1);
    expect(v1?.active).toBe(true);
    const v1AppSource = await getFileText(user.token, appId, 'src/App.tsx');
    const v1CssSource = await getFileText(user.token, appId, 'src/index.css');
    const v1GameSource = await getFileText(user.token, appId, 'src/game.ts');
    expect(v1AppSource, 'v1 应为浅色 2048 App').toContain('data-theme="light"');
    expect(v1AppSource, 'v1 不应包含撤销按钮').not.toContain('data-testid="undo"');
    expect(v1CssSource).not.toContain('#0b1020');

    const previewV1 = await waitForPreviewRunning(user.token, appId);
    const previewUrl = previewV1.url as string;
    const previewOrigin = new URL(previewUrl).origin;
    const previewPort = previewV1.port as number;
    expect(previewPort).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
    expect(previewPort).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
    expect(previewOrigin).not.toBe(new URL(FRONT_BASE_URL).origin);
    expect(previewUrl).not.toContain('satoken');

    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    let frame = previewFrame(page);
    await waitForTheme(frame, 'light');
    expect(await readTheme(frame)).toBe('light');
    expect(rgbSum(await readAppBackground(frame)), 'v1 默认浅色').toBeGreaterThan(500);
    await expect(frame.getByTestId('undo')).toHaveCount(0);

    // 设定已知中局状态（应用内数据；修改后应保留）
    await injectGameState(frame, { board: KNOWN_BOARD, score: 12, best: 12 });
    await waitForBoard(frame, (value) => JSON.stringify(value) === JSON.stringify(KNOWN_BOARD), 'v1 中局棋盘注入');
    expect(await readScore(frame)).toBe(12);
    console.log('[04] v1 已就绪（浅色、无撤销、中局状态 board=[2,4] score=12）');

    // ---- 2. UI 提交修改需求 → v2 ---------------------------------------------
    await page.getByTestId('build-prompt-input').fill(PROMPTS.modify);
    await page.getByTestId('build-submit-button').click();
    await expect(page.getByTestId('run-stop-button')).toBeVisible({ timeout: 20_000 });
    await expect(page.getByTestId('message-user').filter({ hasText: '深色' }).first()).toBeVisible({ timeout: 20_000 });
    const runsAfterModify = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 2,
      { label: '等待修改 run 创建', timeoutMs: 30_000, intervalMs: 500 },
    );
    const run2Raw = runsAfterModify[0];
    if (!run2Raw) throw new Error('未找到修改 run');
    const run2Id = runIdOf(run2Raw);
    expect(run2Id).not.toBe(run1Id);
    const run2 = await waitForRun(user.token, appId, run2Id, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[04] run2 ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    console.log(`[04] run2（修改）终态=${run2.status}`);
    expect(run2.status, `修改 run 应成功；error=${run2.errorCode}/${run2.errorMessage}`).toBe('SUCCEEDED');

    // 版本/激活/门禁断言
    const appV2 = await waitForApp(user.token, appId, (detail) => detail.activeVersionNo === 2 && !detail.currentRun, {
      timeoutMs: 60_000,
    });
    const versionsV2 = await listVersions(user.token, appId);
    expect(versionsV2.map((v) => v.versionNo), '版本列表应有 v0/v1/v2').toEqual([0, 1, 2]);
    const v2 = versionsV2.find((v) => v.versionNo === 2);
    const v1Still = versionsV2.find((v) => v.versionNo === 1);
    expect(v2, '应生成 v2').toBeTruthy();
    expect(v2?.active, 'v2 应为激活版本').toBe(true);
    expect(v2?.parentVersionId, 'v2 的父版本应为 v1').toBe(v1?.id);
    expect(v2?.runId).toBe(run2Id);
    expect(v2?.treeHash, 'v2 文件树哈希应与 v1 不同（App/css/game 已变）').not.toBe(v1?.treeHash);
    expect(v1Still?.id, 'v1 必须保留且不被重建').toBe(v1?.id);
    expect(v1Still?.treeHash, 'v1 快照不可变（treeHash 不变）').toBe(v1?.treeHash);
    expect(v1Still?.active).toBe(false);
    expect(v0?.id).toBe(versionsV1.find((v) => v.versionNo === 0)?.id);
    expect(appV2.activeVersionId).toBe(v2?.id);
    expect(run2.resultVersionId).toBe(v2?.id);
    expect(run2.resultVersionNo).toBe(2);
    const verification2 = (run2.verification ?? {}) as Record<string, unknown>;
    expect(verification2.buildOk, `verification=${JSON.stringify(verification2)}`).toBe(true);
    expect(verification2.previewOk).toBe(true);

    // 预览源/端口不变
    const previewV2 = await waitForPreviewRunning(user.token, appId);
    expect(previewV2.url, '修改后预览 URL/origin 不应变化').toBe(previewUrl);
    expect(previewV2.port).toBe(previewPort);
    expect(previewV2.activeVersionId).toBe(v2?.id);

    // 第二个 run 的 SSE 回放（版本创建/终态）
    const replay2 = await collectSse({
      appId,
      runId: run2Id,
      token: user.token,
      afterSeq: 0,
      stopWhen: (event) => event.parsed?.type === 'run_finished',
      timeoutMs: 30_000,
    });
    const events2 = parsedEvents(replay2);
    const seqs2 = events2.map((event) => event.seq);
    expect(seqs2[0]).toBe(1);
    for (let index = 1; index < seqs2.length; index += 1) {
      expect(seqs2[index]).toBeGreaterThan(seqs2[index - 1] as number);
    }
    const versionCreated2 = events2.find((event) => event.type === 'version_created');
    expect(versionCreated2?.payload?.versionNo, 'SSE version_created 应记录 v2').toBe(2);
    expect(versionCreated2?.payload?.versionId).toBe(v2?.id);
    expect(events2.find((event) => event.type === 'run_finished')?.payload?.status).toBe('SUCCEEDED');
    console.log(`[04] SSE(run2) ${events2.length} 条事件，包含 version_created v2 与 run_finished SUCCEEDED`);

    // ---- 3. v2 预览生效：深色 + 撤销 + 原规则 + 刷新保留 ------------------------
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    expect(rgbSum(await readAppBackground(frame)), 'v2 深色主题背景应偏暗').toBeLessThan(250);
    await waitForBoard(frame, (value) => JSON.stringify(value) === JSON.stringify(KNOWN_BOARD), '修改后应用内棋盘保留（同源 localStorage）');
    expect(await readScore(frame), '修改后分数保留').toBe(12);
    expect(await readBest(frame)).toBe(12);
    await expect(page.getByTestId('active-version-badge')).toContainText('2');
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0);
    await expect(page.getByTestId('build-submit-button')).toBeEnabled();
    const v2AppSource = await getFileText(user.token, appId, 'src/App.tsx');
    const v2CssSource = await getFileText(user.token, appId, 'src/index.css');
    expect(v2AppSource).toContain('data-theme="dark"');
    expect(v2AppSource).toContain('data-testid="undo"');
    expect(v2CssSource).toContain('#0b1020');
    expect(v2AppSource).not.toBe(v1AppSource);
    expect(readOutputText(user.userId, appId, 'src/App.tsx'), '磁盘应用根应已更新为 v2 文件').toBe(v2AppSource);
    console.log('[04] v2 生效：深色主题 + 撤销按钮 + 原棋盘/分数保留 ✓');

    // 3a. 去重/合并规则与 v1 一致（2 2 2 2 → 4 4），撤销恢复棋盘/分数
    await injectGameState(frame, { board: board([2, 2, 2, 2]), score: 0, best: 0 });
    await pressKey(page, frame, 'ArrowLeft');
    let value = await waitForBoard(frame, (b) => b[0]?.[0] === 4 && b[0]?.[1] === 4, 'v2：2 2 2 2 左移 → 4 4');
    expect(value[0]?.[0]).toBe(4);
    expect(value[0]?.[1]).toBe(4);
    expect(await readTileCount(frame), 'v2 合并后 2 块 + 生成 1 块 = 3 块').toBe(3);
    expect(await readScore(frame), 'v2 合并得分 8').toBe(8);
    expect(await frame.getByTestId('undo').isEnabled(), '有效移动后撤销可用').toBe(true);
    expect(await frame.getByTestId('undo').getAttribute('data-undo-count')).toBe('1');
    await frame.getByTestId('undo').click();
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(board([2, 2, 2, 2])), 'v2 撤销恢复棋盘');
    await waitForScore(frame, 0);
    expect(await readBest(frame), '撤销不回退最高分').toBe(8);
    expect(await frame.getByTestId('undo').isDisabled(), '撤销栈空后按钮禁用').toBe(true);
    console.log('[04] v2 规则/合并一次 + 撤销恢复棋盘/分数 ✓');

    // 3b. 撤销栈持久化：移动 → 刷新 → 仍可撤销（恢复棋盘/分数，最高分保留）
    await injectGameState(frame, { board: board([2, 2, 0, 0]), score: 12, best: 12 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForBoard(frame, (b) => b[0]?.[0] === 4, '2 2 左移合并');
    await waitForScore(frame, 16);
    const afterMoveBoard = await readBoard(frame);
    expect(tileCount(afterMoveBoard)).toBe(2);
    expect(await readBest(frame)).toBe(16);
    expect(await frame.getByTestId('undo').getAttribute('data-undo-count')).toBe('1');
    await reloadPreviewFrame(frame, 'board');
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(afterMoveBoard), '刷新后棋盘保留');
    expect(await readScore(frame), '刷新后分数保留').toBe(16);
    expect(await readBest(frame)).toBe(16);
    expect(await frame.getByTestId('undo').isEnabled(), '刷新后撤销仍可用（撤销栈持久化）').toBe(true);
    expect(await frame.getByTestId('undo').getAttribute('data-undo-count'), '刷新后撤销栈保留 1 步').toBe('1');
    await frame.getByTestId('undo').click();
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(board([2, 2, 0, 0])), '刷新后撤销恢复棋盘');
    await waitForScore(frame, 12);
    expect(await readBest(frame), '撤销后最高分保留 16').toBe(16);
    expect(await frame.getByTestId('undo').isDisabled()).toBe(true);
    console.log('[04] 撤销栈持久化：刷新后仍可撤销并恢复棋盘/分数（最高分保留）✓');

    // 3c. 撤销结束步（复活）与胜利继续仍可用
    await injectGameState(frame, { board: PRE_OVER_BOARD, score: 0, best: 0 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForOverlay(frame, 'game-over', true);
    expect(await readScore(frame)).toBe(16);
    expect(tileCount(await readBoard(frame)), '满盘 16 块').toBe(16);
    await frame.getByTestId('undo').click();
    await waitForOverlay(frame, 'game-over', false);
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(PRE_OVER_BOARD), '撤销结束步复活棋盘');
    expect(await readScore(frame), '撤销后分数回到移动前').toBe(0);
    expect(await readBest(frame), '复活后最高分保留 16').toBe(16);
    expect(await frame.getByTestId('undo').isDisabled()).toBe(true);

    await injectGameState(frame, { board: board([1024, 1024, 0, 0]), score: 0, best: 0 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForOverlay(frame, 'game-won', true);
    expect((await readBoard(frame))[0]?.[0]).toBe(2048);
    expect(await readScore(frame)).toBe(2048);
    await frame.getByTestId('keep-playing').click();
    await waitForOverlay(frame, 'game-won', false);
    await frame.getByTestId('new-game').click();
    await waitForScore(frame, 0);
    expect(await readBest(frame), 'v2 重开保留最高分 2048').toBe(2048);
    await waitForBoard(frame, (b) => tileCount(b) === 2, 'v2 重开后 2 块');
    expect(await frame.getByTestId('undo').isDisabled(), '重开后撤销栈清空').toBe(true);
    console.log('[04] v2 撤销复活 + 胜利继续 + 重开保留最高分 ✓');

    // ---- 4. 版本切换：v2 → v1 → v2（预览源/端口不变、localStorage 保留、文件/预览同步）----
    await injectGameState(frame, { board: KNOWN_BOARD, score: 12, best: 20, undoStack: [] });
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '切换前设定已知棋盘');
    const storedBeforeSwitch = await readStoredGameState(frame);
    expect(storedBeforeSwitch?.board).toEqual(KNOWN_BOARD);
    expect(storedBeforeSwitch?.score).toBe(12);
    const previewModuleV2 = await readPreviewModule(previewUrl);
    expect(previewModuleV2, 'v2 预览模块应包含 dark 与 undo').toContain('"dark"');
    expect(previewModuleV2).toContain('"undo"');

    // 切换到 v1
    await activateVersionViaUi(page, 1);
    const appAtV1 = await waitForApp(user.token, appId, (detail) => detail.activeVersionNo === 1, {
      timeoutMs: 180_000,
      intervalMs: 700,
    });
    expect(appAtV1.activeVersionId, 'v1 应重新成为激活版本').toBe(v1?.id);
    console.log('[04] 已切换到 v1（API activeVersionNo=1）');
    await expectActiveVersionBadge(page, 1);
    frame = previewFrame(page);
    await waitForTheme(frame, 'light', 90_000);
    await expect(frame.getByTestId('undo')).toHaveCount(0);
    expect(rgbSum(await readAppBackground(frame)), '切回 v1 后恢复浅色主题').toBeGreaterThan(500);
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '切换 v1 后应用内棋盘保留');
    expect(await readScore(frame), '切换 v1 后分数保留').toBe(12);
    expect(await readBest(frame)).toBe(20);
    // 文件同步：当前应用根 = v1 内容；磁盘一致
    expect(await getFileText(user.token, appId, 'src/App.tsx'), '切换 v1 后文件 API 返回 v1 源码').toBe(v1AppSource);
    expect(await getFileText(user.token, appId, 'src/index.css')).toBe(v1CssSource);
    expect(await getFileText(user.token, appId, 'src/game.ts')).toBe(v1GameSource);
    expect(readOutputText(user.userId, appId, 'src/App.tsx'), '切换 v1 后宿主磁盘文件同步为 v1').toBe(v1AppSource);
    // 预览源码同步：Vite 提供的 App 模块应为浅色/无撤销
    await expect
      .poll(async () => {
        try {
          const moduleText = await readPreviewModule(previewUrl);
          return moduleText.includes('"light"') && !moduleText.includes('"dark"') && !moduleText.includes('"undo"');
        } catch {
          return false;
        }
      }, { timeout: 60_000, intervals: [400, 700, 1000], message: '切换 v1 后预览源应提供浅色且无撤销的 App 模块' })
      .toBe(true);
    // 预览源/端口不变；localStorage 未被清空
    const previewAtV1 = await getPreview(user.token, appId);
    expect(previewAtV1.url, '切换 v1 后预览 URL 不变').toBe(previewUrl);
    expect(previewAtV1.port).toBe(previewPort);
    const storedAtV1 = await readStoredGameState(frame);
    expect(storedAtV1, '切换 v1 后 localStorage 未被平台清空').toBeTruthy();
    expect(storedAtV1?.board).toEqual(KNOWN_BOARD);
    expect(storedAtV1?.score).toBe(12);
    // 其他版本未删除
    const versionsAtV1 = await listVersions(user.token, appId);
    expect(versionsAtV1.map((v) => v.versionNo), '切换后 v0/v1/v2 仍全部保留').toEqual([0, 1, 2]);
    expect(versionsAtV1.find((v) => v.versionNo === 1)?.active).toBe(true);
    expect(versionsAtV1.find((v) => v.versionNo === 2)?.active).toBe(false);
    expect(versionsAtV1.find((v) => v.versionNo === 2)?.treeHash).toBe(v2?.treeHash);
    console.log('[04] v2→v1：浅色恢复、文件/预览源码同步、origin 不变、localStorage 保留、v2 仍保留 ✓');

    // 切回 v2
    await activateVersionViaUi(page, 2);
    const appAtV2 = await waitForApp(user.token, appId, (detail) => detail.activeVersionNo === 2, {
      timeoutMs: 180_000,
      intervalMs: 700,
    });
    expect(appAtV2.activeVersionId).toBe(v2?.id);
    await expectActiveVersionBadge(page, 2);
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    expect(rgbSum(await readAppBackground(frame)), '切回 v2 后深色恢复').toBeLessThan(250);
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '切换 v2 后棋盘保留');
    expect(await readScore(frame)).toBe(12);
    expect(await readBest(frame)).toBe(20);
    expect(await getFileText(user.token, appId, 'src/App.tsx'), '切回 v2 后文件 API 返回 v2 源码').toBe(v2AppSource);
    expect(await getFileText(user.token, appId, 'src/index.css')).toBe(v2CssSource);
    expect(readOutputText(user.userId, appId, 'src/App.tsx')).toBe(v2AppSource);
    await expect
      .poll(async () => {
        try {
          const moduleText = await readPreviewModule(previewUrl);
          return moduleText.includes('"dark"') && moduleText.includes('"undo"');
        } catch {
          return false;
        }
      }, { timeout: 60_000, intervals: [400, 700, 1000], message: '切回 v2 后预览源应提供深色且含撤销的 App 模块' })
      .toBe(true);
    const previewBackAtV2 = await getPreview(user.token, appId);
    expect(previewBackAtV2.url, 'v1→v2 后预览 URL 仍不变').toBe(previewUrl);
    expect(previewBackAtV2.port).toBe(previewPort);
    const storedBackAtV2 = await readStoredGameState(frame);
    expect(storedBackAtV2?.board).toEqual(KNOWN_BOARD);
    const versionsBackAtV2 = await listVersions(user.token, appId);
    expect(versionsBackAtV2.map((v) => v.versionNo)).toEqual([0, 1, 2]);
    expect(versionsBackAtV2.find((v) => v.versionNo === 2)?.active).toBe(true);
    console.log('[04] v1→v2：深色/撤销恢复、文件/预览源码同步、origin 不变、localStorage 保留、v1 仍保留 ✓');

    // ---- 5. 活动 run 时切换版本返回 A020001；取消后恢复基线、不产生新版本 ----------
    const baselineAppSource = v2AppSource;
    const baselineCssSource = v2CssSource;
    const slowSubmit = await submitRun(user.token, appId, { prompt: PROMPTS.slow });
    const run3Id = slowSubmit.runId;
    expect(run3Id, '慢速 run 应创建').toBeTruthy();
    await pollUntil(
      () => getRun(user.token, appId, run3Id),
      (run) => run.status === 'RUNNING',
      { label: '等待慢速 run 进入 RUNNING', timeoutMs: 45_000, intervalMs: 400 },
    );
    const activateErr = await captureApiError(activateVersion(user.token, appId, v1?.id as string));
    console.log(`[04] 活动 run 时 POST activate → code=${activateErr.code} message=${activateErr.message}`);
    expect(activateErr.code, '存在活动 run 时切换版本应返回 A020001（应用构建/切换忙）').toBe('A020001');
    const appDuringRun = await getApp(user.token, appId);
    expect(appDuringRun.activeVersionNo, '切换被拒后激活版本不变').toBe(2);
    expect(appDuringRun.activeVersionId).toBe(v2?.id);

    // 取消慢速 run
    const cancelResp = await cancelRun(user.token, appId, run3Id);
    console.log(`[04] 取消接口返回 status=${cancelResp.status}`);
    const cancelled = await waitForRun(user.token, appId, run3Id, {
      timeoutMs: 90_000,
      onTransition: (run) => console.log(`[04] run3 ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(cancelled.status, '取消后 run 终态应为 CANCELLED').toBe('CANCELLED');
    expect(cancelled.resultVersionId ?? null, '取消不产出版本').toBeNull();
    expect(cancelled.resultVersionNo ?? null).toBeNull();
    const appAfterCancel = await waitForApp(user.token, appId, (detail) => !detail.currentRun && detail.activeVersionNo === 2, {
      timeoutMs: 60_000,
    });
    expect(appAfterCancel.activeVersionId).toBe(v2?.id);
    const versionsAfterCancel = await listVersions(user.token, appId);
    expect(versionsAfterCancel.map((v) => v.versionNo), '取消后版本列表仍为 v0/v1/v2（无 v3）').toEqual([0, 1, 2]);
    // 基线恢复（v2 内容）与预览可用
    await pollUntil(
      () => getFileText(user.token, appId, 'src/App.tsx'),
      (text) => text === baselineAppSource,
      { label: '取消后 App.tsx 恢复基线 v2', timeoutMs: 60_000, intervalMs: 700 },
    );
    expect(await getFileText(user.token, appId, 'src/index.css'), '取消后 index.css 恢复基线').toBe(baselineCssSource);
    expect(readOutputText(user.userId, appId, 'src/App.tsx'), '取消后宿主磁盘恢复基线').toBe(baselineAppSource);
    const previewAfterCancel = await waitForPreviewRunning(user.token, appId);
    expect(previewAfterCancel.url, '取消后预览源不变').toBe(previewUrl);
    expect(previewAfterCancel.port).toBe(previewPort);
    expect(previewAfterCancel.activeVersionId).toBe(v2?.id);
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '取消后基线 v2 仍可预览（棋盘保留）');
    expect(await readScore(frame)).toBe(12);
    console.log('[04] 活动 run 切换忙 A020001 → 取消 → 回到 v2 基线、无新版本、旧版本保留、预览可用 ✓');

    // ---- 6. 刷新恢复：激活版本 v2、消息（含取消的慢速需求）、版本、运行历史、预览、棋盘 ----
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'board');
    frame = previewFrame(page);
    await waitForTheme(frame, 'dark', 90_000);
    await frame.getByTestId('undo').waitFor({ state: 'visible', timeout: 60_000 });
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '刷新后棋盘保留');
    expect(await readScore(frame)).toBe(12);
    expect(await readBest(frame)).toBe(20);
    await expect(page.getByTestId('active-version-badge')).toContainText('2');
    expect((await readHeaderName(page)).length).toBeGreaterThan(0);
    await expect(page.getByTestId('message-user').filter({ hasText: '2048' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('message-user').filter({ hasText: '深色' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('message-user').filter({ hasText: '慢速' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0);
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();
    await expect(versionItem(page, 2)).toBeVisible();
    await openPanelTab(page, 'runs');
    await expect
      .poll(async () => page.getByTestId('run-history-item').count(), { timeout: TIMEOUTS.uiMs, message: '运行历史应包含 3 次 run' })
      .toBeGreaterThanOrEqual(3);
    const previewAfterReload = await getPreview(user.token, appId);
    expect(previewAfterReload.url).toBe(previewUrl);
    expect(previewAfterReload.port).toBe(previewPort);
    expect(previewAfterReload.activeVersionId).toBe(v2?.id);
    const messagesAfterReload = await listMessages(user.token, appId);
    expect(messagesAfterReload.some((message) => JSON.stringify(message).includes('深色'))).toBe(true);
    expect(messagesAfterReload.some((message) => JSON.stringify(message).includes('慢速'))).toBe(true);
    console.log('[04] 整页刷新：v2 激活/深色/撤销/棋盘/消息/版本/运行历史/预览全部恢复 ✓');

    // 应用根当前文件 = v2 源码（含撤销/深色），磁盘与 preview 一致
    const finalAppSource = await getFileText(user.token, appId, 'src/App.tsx');
    expect(finalAppSource).toBe(v2AppSource);
    expect(finalAppSource).toContain('data-theme="dark"');
    expect(finalAppSource).toContain('data-testid="undo"');
    expect(readOutputText(user.userId, appId, 'src/App.tsx')).toBe(v2AppSource);
    expect(outputPathExists(user.userId, appId, 'src/game.ts')).toBe(true);
    expect(resolveAppOutputDir(user.userId, appId)).toBeTruthy();

    await saveScreenshot(page, '04-modify-dark-undo');
    expectNoErrors(errors, { label: '修改/版本切换全流程' });
    errors.dispose();
  });
});
