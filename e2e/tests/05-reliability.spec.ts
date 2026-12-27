/**
 * 05 · 可靠性：运行中取消（真实 UI 停止按钮 + SSE 实时流经 Next 代理不缓冲 + 基线恢复/可再提交）、
 *       构建失败（真实平台门禁失败、错误可读、不产版本、旧版本可预览、可再提交）与刷新恢复。
 * 对应需求 §8.2.7 / FR-2.9 / FR-4.4 / FR-6.5 / FR-6.6 / T-7 / E2E 清单 ⑦⑧。
 */
import { expect, test } from '@playwright/test';
import { FRONT_BASE_URL, PROMPTS, TIMEOUTS } from '../lib/env';
import {
  attachErrorCollector,
  expectNoErrors,
  loginViaUi,
  openPanelTab,
  openWorkbench,
  previewFrame,
  saveScreenshot,
  versionItem,
  waitForPreviewApp,
  waitForPreviewStable,
} from '../lib/ui';
import {
  createApp,
  getApp,
  getFileText,
  getRun,
  listRuns,
  listVersions,
  pollUntil,
  provisionUser,
  runIdOf,
  waitForFileContains,
  waitForLatestRun,
  waitForPreviewRunning,
  waitForRun,
} from '../lib/api';
import { collectSse, parsedEvents } from '../lib/sse';
import type { CollectSseResult } from '../lib/sse';
import {
  board,
  injectGameState,
  readBest,
  readScore,
  readTileCount,
  tileCount,
  waitForBoard,
  waitForTheme,
} from '../lib/game2048';
import { outputPathExists, readOutputText } from '../lib/workspace';

const KNOWN_BOARD = board([2, 4, 0, 0]);

test.describe('取消 / 构建失败 / 恢复', () => {
  test('运行中点击停止 → CANCELLED + 基线恢复 + SSE 实时不缓冲/终态回放 → 可再提交；构建失败 → FAILED/可读错误/不产版本/旧版本预览 → 再提交成功', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const user = await provisionUser('rel');
    const errors = attachErrorCollector(page);

    // ---- 0. 基线 2048 应用（v1）---------------------------------------------
    const created = await createApp(user.token, { name: `E2E 可靠性 ${Date.now().toString(36)}`, prompt: PROMPTS.game2048 });
    const appId = created.appId;
    const run1Id = created.runId ?? runIdOf(await waitForLatestRun(user.token, appId, { timeoutMs: 30_000 }));
    const run1 = await waitForRun(user.token, appId, run1Id, { timeoutMs: TIMEOUTS.runMs });
    expect(run1.status, `基线 run 应成功；error=${run1.errorCode}/${run1.errorMessage}`).toBe('SUCCEEDED');
    const baselineVersions = await listVersions(user.token, appId);
    expect(baselineVersions.map((v) => v.versionNo)).toEqual([0, 1]);
    const v1 = baselineVersions.find((v) => v.versionNo === 1);
    expect(v1?.active).toBe(true);
    const baselineAppSource = await getFileText(user.token, appId, 'src/App.tsx');
    const baselineCssSource = await getFileText(user.token, appId, 'src/index.css');
    const baselineGameSource = await getFileText(user.token, appId, 'src/game.ts');
    expect(baselineAppSource, '基线 v1 应为浅色 2048 App').toContain('data-theme="light"');
    expect(baselineAppSource).not.toContain('data-theme="dark"');
    expect(readOutputText(user.userId, appId, 'src/App.tsx')).toBe(baselineAppSource);
    const preview = await waitForPreviewRunning(user.token, appId);
    const previewUrl = preview.url as string;
    const previewPort = preview.port as number;
    expect(previewUrl).not.toContain('satoken');
    expect(new URL(previewUrl).origin).not.toBe(new URL(FRONT_BASE_URL).origin);
    console.log(`[05] 基线应用就绪 appId=${appId} v1=${v1?.id} preview=${previewUrl}`);

    // 打开工作台，设定已知棋盘（取消后应保留且回到浅色基线）
    await loginViaUi(page, user.username, user.password);
    await openWorkbench(page, appId);
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    let frame = previewFrame(page);
    await waitForTheme(frame, 'light');
    await injectGameState(frame, { board: KNOWN_BOARD, score: 12, best: 12 });
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '基线已知棋盘');
    expect(await frame.getByTestId('undo').count()).toBe(0);
    expectNoErrors(errors, { label: '基线工作台' });

    // ---- 1. UI 提交慢速需求 → 停止按钮 → 实时 SSE → 部分改写 → 点击停止 --------
    await page.getByTestId('build-prompt-input').fill(PROMPTS.slow);
    await page.getByTestId('build-submit-button').click();
    const stopButton = page.getByTestId('run-stop-button');
    await expect(stopButton).toBeVisible({ timeout: 20_000 });
    await expect(stopButton).toBeEnabled({ timeout: 20_000 });
    await expect(page.getByTestId('message-user').filter({ hasText: '慢速' }).first()).toBeVisible({ timeout: 20_000 });

    const runsAfterSlow = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 2,
      { label: '等待慢速 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const slowRunId = runIdOf(runsAfterSlow[0] as (typeof runsAfterSlow)[number]);
    expect(slowRunId).not.toBe(run1Id);
    await pollUntil(() => getRun(user.token, appId, slowRunId), (run) => run.status === 'RUNNING', {
      label: '等待慢速 run 进入 RUNNING',
      timeoutMs: 45_000,
      intervalMs: 300,
    });
    console.log(`[05] 慢速 run ${slowRunId} 已进入 RUNNING，开始实时 SSE 订阅（经前端 :3000 同源代理）`);

    // 实时 SSE：经 Next.js 流式代理连接，测量首事件延迟（验证不缓冲）并收集事件
    const liveStartedAt = Date.now();
    let firstLiveEventMs: number | null = null;
    let resolveFirstEvent: (() => void) | null = null;
    const firstEventPromise = new Promise<void>((resolve) => {
      resolveFirstEvent = resolve;
    });
    const liveTypes: string[] = [];
    let liveResult: CollectSseResult | null = null;
    let liveError: unknown = null;
    const livePromise = collectSse({
      appId,
      runId: slowRunId,
      token: user.token,
      afterSeq: 0,
      timeoutMs: 90_000,
      onEvent: (event) => {
        if (firstLiveEventMs === null) {
          firstLiveEventMs = Date.now() - liveStartedAt;
          resolveFirstEvent?.();
        }
        const type = event.parsed?.type;
        if (type && !liveTypes.includes(type)) {
          liveTypes.push(type);
        }
      },
      stopWhen: (event) => event.parsed?.type === 'run_finished',
    })
      .then((result) => {
        liveResult = result;
      })
      .catch((error) => {
        liveError = error;
      });
    await Promise.race([
      firstEventPromise,
      new Promise((_, reject) =>
        setTimeout(() => reject(new Error('SSE 首事件 8000ms 内未到达（疑似代理/网关缓冲，违反 FR-10.4）')), 8000),
      ),
    ]);
    expect(firstLiveEventMs, `SSE 首事件应实时到达（实际 ${String(firstLiveEventMs)}ms，阈值 5000ms）`).not.toBeNull();
    expect(firstLiveEventMs ?? -1, 'SSE 首事件延迟应 < 5000ms（未缓冲）').toBeLessThan(5000);
    console.log(`[05] SSE(代理) 首事件延迟 ${firstLiveEventMs}ms，已收到类型：${liveTypes.join(',')}`);

    // 等待慢速脚本写入深色 App.tsx（部分改写已落盘）——随后立即取消，验证回滚基线
    const partialApp = await waitForFileContains(user.token, appId, 'src/App.tsx', 'data-theme="dark"', {
      timeoutMs: TIMEOUTS.slowCancelSetupMs,
      intervalMs: 400,
    });
    expect(partialApp, '慢速场景应已把 App.tsx 改写为深色（取消前部分修改存在）').toContain('data-testid="undo"');
    // 等待实时流中出现 text_delta（证明流式文本经代理实时到达）
    await expect
      .poll(() => liveTypes.includes('text_delta'), { timeout: 20_000, intervals: [200, 400, 600], message: '实时 SSE 应收到 text_delta' })
      .toBe(true);
    console.log(`[05] 取消前：App.tsx 已被部分改写为深色；SSE 实时类型=${liveTypes.join(',')}`);

    // 点击停止
    const clickedStopAt = Date.now();
    await stopButton.click();
    const cancelledRun = await waitForRun(user.token, appId, slowRunId, {
      timeoutMs: 90_000,
      onTransition: (run) => console.log(`[05] 取消流程 run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(cancelledRun.status, '点击停止后 run 终态应为 CANCELLED').toBe('CANCELLED');
    expect(cancelledRun.resultVersionId ?? null, '取消不应产出版本').toBeNull();
    expect(cancelledRun.resultVersionNo ?? null).toBeNull();
    console.log(`[05] 点击停止后 ${Date.now() - clickedStopAt}ms 收敛为 CANCELLED（run=${slowRunId}）`);

    // 实时 SSE 结束：包含终态 run_finished(CANCELLED)
    await Promise.race([
      livePromise,
      new Promise((_, reject) => setTimeout(() => reject(new Error('取消后 SSE 流 30s 未结束')), 30_000)),
    ]).catch((error) => {
      throw new Error(`SSE 实时流等待失败：${String(error)}；liveError=${String(liveError)}`);
    });
    if (liveError) throw new Error(`SSE 实时流错误：${String(liveError)}`);
    const liveResultFinal = liveResult as CollectSseResult | null;
    expect(liveResultFinal, '实时 SSE 应有结果').not.toBeNull();
    if (!liveResultFinal) throw new Error('实时 SSE 无结果');
    const liveEvents = parsedEvents(liveResultFinal);
    const liveSeqs = liveEvents.map((event) => event.seq);
    console.log(`[05] 实时 SSE 共 ${liveEvents.length} 条事件（首事件 ${liveResultFinal.firstEventMs}ms，endedBy=${liveResultFinal.endedBy}）：${liveTypes.join(',')}`);
    expect(liveEvents.length, '实时 SSE 应包含事件序列').toBeGreaterThanOrEqual(4);
    expect(liveSeqSorted(liveSeqs), `实时 SSE seq 应严格递增：${liveSeqs.join(',')}`).toBe(true);
    for (const requiredType of ['run_status', 'tool_use', 'text_delta', 'run_finished']) {
      expect(liveTypes, `实时 SSE 应收到事件类型 ${requiredType}；实际 ${liveTypes.join(',')}`).toContain(requiredType);
    }
    const liveFinished = liveEvents.find((event) => event.type === 'run_finished');
    expect(liveFinished?.payload?.status, '实时 SSE 终态事件应为 CANCELLED').toBe('CANCELLED');

    // ---- 2. 取消后：应用回到基线 v1、无新版本、文件/预览恢复、可再提交 ----------
    const appAfterCancel = await getApp(user.token, appId);
    expect(appAfterCancel.currentRun ?? null, '取消后应无活动 run').toBeNull();
    expect(appAfterCancel.activeVersionNo, '取消后激活版本应仍为 v1').toBe(1);
    expect(appAfterCancel.activeVersionId).toBe(v1?.id);
    const versionsAfterCancel = await listVersions(user.token, appId);
    expect(versionsAfterCancel.map((v) => v.versionNo), '取消不应产生新版本').toEqual([0, 1]);
    // 文件回滚到基线（API + 磁盘）
    await pollUntil(
      async () => {
        try {
          return await getFileText(user.token, appId, 'src/App.tsx');
        } catch {
          return '';
        }
      },
      (text) => text === baselineAppSource,
      { label: '取消后 App.tsx 恢复基线 v1', timeoutMs: 60_000, intervalMs: 500 },
    );
    expect(await getFileText(user.token, appId, 'src/index.css'), '取消后 index.css 恢复基线').toBe(baselineCssSource);
    expect(await getFileText(user.token, appId, 'src/game.ts'), '取消后 game.ts 恢复基线').toBe(baselineGameSource);
    expect(readOutputText(user.userId, appId, 'src/App.tsx'), '取消后宿主磁盘 App.tsx 恢复基线').toBe(baselineAppSource);
    expect(readOutputText(user.userId, appId, 'src/index.css')).toBe(baselineCssSource);
    const previewAfterCancel = await waitForPreviewRunning(user.token, appId);
    expect(previewAfterCancel.url, '取消后预览 URL 不变').toBe(previewUrl);
    expect(previewAfterCancel.port).toBe(previewPort);
    expect(previewAfterCancel.activeVersionId).toBe(v1?.id);

    // UI：停止按钮消失、可重新输入；预览 iframe 恢复浅色基线且保留应用内棋盘
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect(page.getByTestId('build-submit-button')).toBeEnabled();
    await expect(page.getByTestId('build-prompt-input')).toBeEnabled();
    frame = previewFrame(page);
    await waitForTheme(frame, 'light', 90_000);
    await expect(frame.getByTestId('undo')).toHaveCount(0, { timeout: 90_000 });
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '取消回滚后棋盘保留');
    expect(await readScore(frame)).toBe(12);
    expect(await readBest(frame)).toBe(12);
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();
    await expect(versionItem(page, 2)).toHaveCount(0);
    await openPanelTab(page, 'runs');
    await expect.poll(async () => page.getByTestId('run-history-item').count(), { timeout: TIMEOUTS.uiMs }).toBeGreaterThanOrEqual(2);
    console.log('[05] 取消后：v1 基线恢复（浅色/无撤销/无新版本/文件+磁盘回滚/预览可用/棋盘保留/可再输入）✓');

    // ---- 3. 取消后可再次提交：正常 2048 需求 → 成功 v2 ------------------------
    await page.getByTestId('build-prompt-input').fill(PROMPTS.game2048);
    await page.getByTestId('build-submit-button').click();
    const runsAfterRetry = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 3,
      { label: '等待取消后的新 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const retryRunId = runIdOf(runsAfterRetry[0] as (typeof runsAfterRetry)[number]);
    const retryRun = await waitForRun(user.token, appId, retryRunId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[05] 再提交 run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(retryRun.status, `取消后再提交应成功；error=${retryRun.errorCode}/${retryRun.errorMessage}`).toBe('SUCCEEDED');
    expect(retryRun.resultVersionNo).toBe(2);
    const appAfterRetry = await getApp(user.token, appId);
    expect(appAfterRetry.activeVersionNo).toBe(2);
    const versionsAfterRetry = await listVersions(user.token, appId);
    expect(versionsAfterRetry.map((v) => v.versionNo), '取消后再提交成功应生成 v2').toEqual([0, 1, 2]);
    const v2 = versionsAfterRetry.find((v) => v.versionNo === 2);
    expect(v2?.parentVersionId, '取消后新版本的父版本仍为 v1').toBe(v1?.id);
    expect(appAfterRetry.activeVersionId).toBe(v2?.id);
    expect(v2?.active).toBe(true);
    const previewAfterRetry = await waitForPreviewRunning(user.token, appId);
    expect(previewAfterRetry.url).toBe(previewUrl);
    frame = previewFrame(page);
    await waitForTheme(frame, 'light', 90_000);
    await waitForPreviewApp(page, 'board');
    await waitForBoard(frame, (b) => JSON.stringify(b) === JSON.stringify(KNOWN_BOARD), '取消再提交成功后棋盘保留');
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect(page.getByTestId('active-version-badge')).toContainText('2');
    console.log('[05] 取消后再提交 2048 → 成功 v2（父 v1、预览同源、棋盘保留）✓');

    expectNoErrors(errors, { label: '取消/再提交流程' });
    // 清理取消前的错误收集，避免构建失败注入阶段的 iframe 构建错误日志干扰（下面仅断言无未捕获异常）
    errors.consoleErrors.length = 0;
    errors.platformConsoleErrors.length = 0;
    errors.previewConsoleErrors.length = 0;
    errors.pageErrors.length = 0;

    // ---- 4. 构建失败场景：真实平台门禁失败、错误可读、不产版本、旧版本可预览 ------
    const failAppName = `E2E 构建失败 ${Date.now().toString(36)}`;
    const failApp = await createApp(user.token, { name: failAppName, prompt: PROMPTS.fail });
    const failAppId = failApp.appId;
    const failRunId = failApp.runId ?? runIdOf(await waitForLatestRun(user.token, failAppId, { timeoutMs: 30_000 }));
    const failRun = await waitForRun(user.token, failAppId, failRunId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[05] 构建失败 run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    console.log(`[05] 构建失败 run 终态=${failRun.status} errorCode=${failRun.errorCode} errorMessage=${String(failRun.errorMessage ?? '').slice(0, 200)}`);
    expect(failRun.status, '构建失败场景 run 应为 FAILED').toBe('FAILED');
    expect(failRun.resultVersionId ?? null, '失败不应产出版本').toBeNull();
    expect(failRun.resultVersionNo ?? null).toBeNull();
    const failErrorCode = String(failRun.errorCode ?? '');
    const failErrorMessage = String(failRun.errorMessage ?? '');
    expect(failErrorCode, '失败应有结构化错误码').toBeTruthy();
    expect(failErrorMessage.length, '失败应有可读错误信息').toBeGreaterThan(5);
    expect(failErrorMessage, '错误信息不得包含模型 API Key').not.toContain('mock-key');
    expect(failErrorMessage, '错误信息不得包含堆栈帧').not.toMatch(/\bat\s+[\w.$]+\(/);
    expect(failErrorMessage.length, '错误信息应精简可读').toBeLessThanOrEqual(2000);
    const failVerification = (failRun.verification ?? {}) as Record<string, unknown>;
    if ('buildOk' in failVerification) {
      expect(failVerification.buildOk, '失败 run 的门禁 verification.buildOk 应为 false').toBe(false);
    }

    const failAppDetail = await getApp(user.token, failAppId);
    expect(failAppDetail.activeVersionNo, '失败后激活版本仍为 v0').toBe(0);
    expect(failAppDetail.currentRun ?? null).toBeNull();
    expect(failAppDetail.latestRun?.status).toBe('FAILED');
    const failVersions = await listVersions(user.token, failAppId);
    expect(failVersions.map((v) => v.versionNo), '失败不应生成新版本（仅 v0）').toEqual([0]);
    const v0 = failVersions[0];
    expect(v0?.active).toBe(true);
    expect(failAppDetail.activeVersionId).toBe(v0?.id);

    // SSE 回放：错误事件 + 失败终态 + 构建校验结果
    const failReplay = await collectSse({
      appId: failAppId,
      runId: failRunId,
      token: user.token,
      afterSeq: 0,
      stopWhen: (event) => event.parsed?.type === 'run_finished',
      timeoutMs: 30_000,
    });
    const failEvents = parsedEvents(failReplay);
    const failEventTypes = failEvents.map((event) => event.type);
    console.log(`[05] 构建失败 SSE 事件：${failEvents.map((event) => `${event.seq}:${event.type}`).join(' ')}`);
    expect(failEventTypes, '失败 run 应有 run_finished 与 error 事件').toEqual(expect.arrayContaining(['run_finished', 'error']));
    expect(failEvents.find((event) => event.type === 'run_finished')?.payload?.status).toBe('FAILED');
    const errorEvent = failEvents.find((event) => event.type === 'error');
    expect(String(errorEvent?.payload?.message ?? '').length, 'error 事件应含可读信息').toBeGreaterThan(0);
    expect(String(errorEvent?.payload?.message ?? '')).not.toContain('mock-key');
    expect(
      failEvents.some((event) => event.type === 'verify_result' && event.payload?.buildOk === false),
      '失败 run 应有 buildOk=false 的 verify_result',
    ).toBe(true);

    // 旧版本 v0 可预览、文件恢复 starter（坏 App.tsx 不残留）
    const failPreview = await waitForPreviewRunning(user.token, failAppId);
    const failPreviewUrl = failPreview.url as string;
    expect(new URL(failPreviewUrl).origin).not.toBe(new URL(FRONT_BASE_URL).origin);
    expect(failPreviewUrl).not.toContain('satoken');
    const v0HtmlResponse = await fetch(failPreviewUrl);
    expect(v0HtmlResponse.status, '旧版本 v0 预览页应 HTTP 200').toBe(200);
    const v0Html = await v0HtmlResponse.text();
    expect(v0Html, 'v0 应为 Vite starter 页面').toContain('id="root"');
    const restoredAppSource = await getFileText(user.token, failAppId, 'src/App.tsx');
    expect(restoredAppSource, '失败后 App.tsx 应恢复为 starter（非坏代码）').not.toContain('构建失败场景');
    expect(restoredAppSource).toContain('export default App');
    expect(restoredAppSource, 'starter App 应重新引入 AppHeader 组件（快照完整恢复）').toContain('AppHeader');
    expect(readOutputText(user.userId, failAppId, 'src/App.tsx'), '失败后宿主磁盘 App.tsx 恢复 starter').toBe(restoredAppSource);
    expect(outputPathExists(user.userId, failAppId, 'src/components/AppHeader.tsx'), '失败回滚后 starter 组件文件应完整保留/恢复').toBe(true);
    console.log('[05] 构建失败：FAILED + 可读错误码/信息 + 无新版本 + v0 预览 200 + 文件完整回滚 ✓');

    // ---- 5. 失败应用 UI：error-banner 可读、旧版本预览可见、无新版本 ------------
    await openWorkbench(page, failAppId);
    await expect(page.getByTestId('app-workbench')).toBeVisible({ timeout: TIMEOUTS.uiMs });
    const banner = page.getByTestId('error-banner');
    await expect(banner).toBeVisible({ timeout: TIMEOUTS.uiMs });
    const bannerText = (await banner.innerText()).trim();
    expect(bannerText.length, '界面应展示可读错误提示').toBeGreaterThan(5);
    expect(bannerText).not.toContain('mock-key');
    expect(bannerText).not.toMatch(/\bat\s+[\w.$]+\(/);
    console.log(`[05] 失败 UI error-banner：${bannerText.replace(/\s+/g, ' ').slice(0, 160)}`);
    // 旧版本为 starter（没有 2048 board）；直接等待 iframe 渲染出 starter 内容
    const failFrame = previewFrame(page);
    await expect
      .poll(
        async () => {
          try {
            return (await failFrame.locator('body').innerText()).trim().length;
          } catch {
            return 0;
          }
        },
        { timeout: TIMEOUTS.previewMs, message: '旧版本 starter 预览应在 iframe 中渲染' },
      )
      .toBeGreaterThan(10);
    expect(await failFrame.getByTestId('board').count(), '旧版本 preview 不应出现坏应用的 2048 棋盘').toBe(0);
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0);
    await expect(page.getByTestId('build-submit-button')).toBeEnabled();
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toHaveCount(0);
    await expect(page.getByTestId('active-version-badge')).toContainText('0');
    await saveScreenshot(page, '05-build-failed');
    expect(errors.pageErrors, '失败注入期间不应有未捕获页面异常').toEqual([]);

    // ---- 6. 失败后可再提交：同一应用提交 2048 需求 → 成功 v1 --------------------
    errors.consoleErrors.length = 0;
    errors.platformConsoleErrors.length = 0;
    errors.previewConsoleErrors.length = 0;
    await page.getByTestId('build-prompt-input').fill(PROMPTS.game2048);
    await page.getByTestId('build-submit-button').click();
    const failRetryRuns = await pollUntil(
      async () => listRuns(user.token, failAppId),
      (runs) => runs.length >= 2,
      { label: '等待失败应用新 run 创建', timeoutMs: 30_000, intervalMs: 400 },
    );
    const failRetryRunId = runIdOf(failRetryRuns[0] as (typeof failRetryRuns)[number]);
    const failRetryRun = await waitForRun(user.token, failAppId, failRetryRunId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[05] 失败后再提交 run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    expect(failRetryRun.status, `失败后再提交应成功；error=${failRetryRun.errorCode}/${failRetryRun.errorMessage}`).toBe('SUCCEEDED');
    expect(failRetryRun.resultVersionNo).toBe(1);
    const failAppAfterRetry = await getApp(user.token, failAppId);
    expect(failAppAfterRetry.activeVersionNo).toBe(1);
    expect(failAppAfterRetry.latestRun?.status).toBe('SUCCEEDED');
    const failVersionsAfter = await listVersions(user.token, failAppId);
    expect(failVersionsAfter.map((v) => v.versionNo), '失败后再提交成功 → v0/v1').toEqual([0, 1]);
    const failV1 = failVersionsAfter.find((v) => v.versionNo === 1);
    expect(failV1?.active).toBe(true);
    expect(failV1?.parentVersionId).toBe(v0?.id);
    expect(failV1?.runId).toBe(failRetryRunId);
    const failPreviewAfter = await waitForPreviewRunning(user.token, failAppId);
    expect(failPreviewAfter.url, '失败后再提交预览端口不变').toBe(failPreviewUrl);
    frame = previewFrame(page);
    await waitForPreviewApp(page, 'board');
    await waitForTheme(frame, 'light', 90_000);
    await waitForBoard(frame, (b) => tileCount(b) === 2, '失败后再提交 2048 开局 2 块');
    expect(await readTileCount(frame)).toBe(2);
    await expect(page.getByTestId('error-banner')).toHaveCount(0, { timeout: 60_000 });
    await expect(page.getByTestId('active-version-badge')).toContainText('1');
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0, { timeout: 60_000 });
    await expect(page.getByTestId('message-user').filter({ hasText: '构建失败' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('message-user').filter({ hasText: '2048' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await openPanelTab(page, 'runs');
    await expect.poll(async () => page.getByTestId('run-history-item').count(), { timeout: TIMEOUTS.uiMs }).toBeGreaterThanOrEqual(2);
    console.log('[05] 失败后再提交 2048 → 成功 v1（父 v0、错误横幅消失、旧失败记录保留、预览可用）✓');

    // 刷新后失败应用的恢复态：成功 v1、无 error-banner、棋盘与消息保留
    errors.consoleErrors.length = 0;
    errors.platformConsoleErrors.length = 0;
    errors.previewConsoleErrors.length = 0;
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'board');
    frame = previewFrame(page);
    await waitForTheme(frame, 'light', 90_000);
    await expect(page.getByTestId('error-banner')).toHaveCount(0);
    await expect(page.getByTestId('active-version-badge')).toContainText('1');
    await expect(page.getByTestId('message-user').filter({ hasText: '构建失败' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('message-user').filter({ hasText: '2048' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    expect(await readTileCount(frame)).toBe(2);
    const failRunsHistory = await listRuns(user.token, failAppId);
    expect(failRunsHistory.map((run) => run.status), '运行历史应保留 FAILED 与 SUCCEEDED').toEqual(['SUCCEEDED', 'FAILED']);
    console.log('[05] 失败应用刷新后恢复成功态、错误横幅消失、失败历史保留 ✓');

    await saveScreenshot(page, '05-recovered');
    expectNoErrors(errors, { label: '失败后恢复流程' });
    errors.dispose();
  });
});

function liveSeqSorted(seqs: number[]): boolean {
  for (let index = 1; index < seqs.length; index += 1) {
    if (!((seqs[index] as number) > (seqs[index - 1] as number))) return false;
  }
  return seqs.length > 0;
}
