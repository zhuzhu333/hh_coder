/**
 * 02 · 2048 生成闭环（脚本化模型 → 真实后端/AgentScope/工具沙箱/Docker 运行时/浏览器/iframe）。
 *  A. 首页 Hero 创建 → run SUCCEEDED → 版本 v1/预览/SSE 回放/消息/文件/源码/刷新恢复/最近应用
 *  B. 2048 规则（iframe 真实交互）：合并一次、有效移动才生成、计分/最高分、WASD/方向键/触屏、
 *     结束/胜利/继续/重开、方向键 preventDefault、刷新保留
 * 对应需求 §8.2 / T-8 / E2E 清单 ①。
 */
import { expect, test } from '@playwright/test';
import { FRONT_BASE_URL, GAME_STORAGE_KEY, PREVIEW_PORT_MAX, PREVIEW_PORT_MIN, PROMPTS, TIMEOUTS } from '../lib/env';
import {
  attachErrorCollector,
  createAppViaHero,
  expectNoErrors,
  loginViaUi,
  openFileInPanel,
  openPanelTab,
  openWorkbench,
  previewFrame,
  readHeaderName,
  readPreviewIframeAttrs,
  reloadPreviewFrame,
  saveScreenshot,
  versionItem,
  waitForPreviewApp,
  waitForPreviewStable,
} from '../lib/ui';
import {
  createApp,
  flattenFilePaths,
  getApp,
  getFileText,
  getPreview,
  listFiles,
  listMessages,
  listRuns,
  listVersions,
  provisionUser,
  runIdOf,
  waitForLatestRun,
  waitForPreviewRunning,
  waitForRun,
} from '../lib/api';
import { collectSse, parsedEvents } from '../lib/sse';
import {
  board,
  defaultPreventedKeys,
  formatBoard,
  injectGameState,
  isTestIdVisible,
  pressKey,
  readAppBackground,
  readBest,
  readBoard,
  readPreviewStorageKeys,
  readScore,
  readStoredGameState,
  readTheme,
  readTileCount,
  readTiles,
  rgbSum,
  swipePreview,
  tileCount,
  waitForBoard,
  waitForOverlay,
  waitForScore,
} from '../lib/game2048';
import {
  listOutputFiles,
  listOutputTopLevel,
  outputPathExists,
  readOutputText,
  resolveAppOutputDir,
} from '../lib/workspace';

const DEAD_BOARD = board(
  [2, 4, 8, 16],
  [4, 8, 16, 32],
  [8, 16, 32, 64],
  [16, 32, 64, 128],
);
/** 左/上均无效但仍有空位（未结束）的棋盘：row0-2 满且无相邻同值，row3 左压缩仅一格空位。 */
const STUCK_LEFT_UP_BOARD = board(
  [2, 4, 8, 16],
  [4, 8, 16, 32],
  [8, 16, 32, 64],
  [16, 32, 64, 0],
);
/** 唯一一步（左移 8+8→16）后必满盘且无相邻同值 → 触发 game-over。 */
const PRE_OVER_BOARD = board(
  [8, 8, 8, 32],
  [8, 32, 16, 32],
  [32, 16, 8, 16],
  [16, 8, 32, 8],
);

function eventSummary(type: string, payload?: Record<string, unknown>): string {
  switch (type) {
    case 'run_status':
      return `${String(payload?.status ?? '')}${payload?.phase ? `:${String(payload.phase)}` : ''}`;
    case 'tool_use':
      return `tool=${String(payload?.tool ?? '')}`;
    case 'tool_result':
      return `tool=${String(payload?.tool ?? '')} ok=${String(payload?.ok ?? '')}`;
    case 'verify_result':
      return `buildOk=${String(payload?.buildOk)} previewOk=${String(payload?.previewOk)} origin=${String(payload?.origin ?? '')}`;
    case 'version_created':
      return `v${String(payload?.versionNo ?? '')}`;
    case 'run_finished':
      return `status=${String(payload?.status ?? '')}`;
    case 'error':
      return `code=${String(payload?.code ?? '')} message=${String(payload?.message ?? '')}`;
    default:
      return '';
  }
}

/** 断言应用源码（API 文件内容 + 宿主磁盘文件一致）满足 React 组件/状态管理/localStorage/无远程依赖要求。 */
async function assert2048Source(token: string, userId: string, appId: string): Promise<void> {
  // 1) 文件树（应用根，隐藏内部目录）
  const files = await listFiles(token, appId);
  const paths = flattenFilePaths(files).map((item) => item.replace(/^\/+/, ''));
  for (const expectedPath of ['package.json', 'index.html', 'src/main.tsx', 'src/App.tsx', 'src/game.ts', 'src/index.css']) {
    expect(paths, `应用文件树应包含 ${expectedPath}；实际：${paths.join(', ')}`).toContain(expectedPath);
  }
  for (const forbidden of ['node_modules/', '.skills-cache', '.vite/', '/dist/', '.git/', '.notes.json']) {
    expect(paths.some((item) => item.includes(forbidden)), `应用文件树不应暴露内部路径 ${forbidden}：${paths.join(', ')}`).toBe(false);
  }
  // 注：starter 旧 src/components/* 允许保留（mock/真实模型可自行删除或保留；runtime 已解除其对 App.tsx 的依赖）。

  // 2) API 读取源码
  const appSource = await getFileText(token, appId, 'src/App.tsx');
  const gameSource = await getFileText(token, appId, 'src/game.ts');
  const cssSource = await getFileText(token, appId, 'src/index.css');
  const pkgSource = await getFileText(token, appId, 'package.json');

  // React 函数组件拆分 + useState/useReducer 状态管理（硬门槛）
  expect(appSource).toMatch(/from ['"]react['"]/);
  expect(appSource, 'App.tsx 应使用 useReducer 管理游戏状态').toContain('useReducer');
  expect(appSource, 'App.tsx 应使用 useState（触屏起点等局部状态）').toContain('useState');
  expect(appSource, 'App.tsx 应使用 useEffect（键盘监听/持久化）').toContain('useEffect');
  for (const component of ['function App(', 'function Board(', 'function Tile(', 'function ScorePanel(', 'function Controls(', 'function GameOverlay(']) {
    expect(appSource, `App.tsx 应拆分函数组件 ${component}`).toContain(component);
  }
  expect(appSource).toContain('export default App');
  expect(appSource, 'App.tsx 应接入持久化（loadState/saveState）').toContain('loadState');
  expect(appSource).toContain('saveState');
  expect(appSource).toContain('data-testid="board"');
  expect(appSource).toContain('data-testid="tile"');

  // localStorage 持久化 + 稳定应用专属键（数据逻辑在 game.ts，App 调用）
  expect(gameSource).toContain('window.localStorage.getItem');
  expect(gameSource).toContain('window.localStorage.setItem');
  expect(gameSource).toContain("'hh-2048-game-state'");
  expect(cssSource).toContain('.board');

  // 不依赖外部 CDN / 远程脚本，不使用 eval / 原生 DOM 拼接 / 网络请求
  const combined = `${appSource}\n${gameSource}\n${cssSource}`;
  expect(combined, '源码不应包含远程 URL（离线可用/无 CDN）').not.toMatch(/https?:\/\//);
  expect(combined, '源码不应使用 eval/new Function').not.toMatch(/\beval\s*\(|new Function\s*\(/);
  expect(combined, '源码不应发起网络请求（fetch/XHR）').not.toMatch(/\bfetch\s*\(|XMLHttpRequest/);
  expect(combined, '源码不应使用 innerHTML/document.write 拼接原生 DOM').not.toMatch(/innerHTML|document\.write/);
  expect(combined, '源码不应读取环境变量/密钥').not.toMatch(/import\.meta\.env|process\.env/);

  // 3) 构建产物为 Vite + React + TS 项目
  expect(pkgSource).toContain('"vite"');
  expect(pkgSource).toContain('"react"');
  expect(pkgSource).toContain('"@vitejs/plugin-react"');
  expect(pkgSource).toContain('"build"');

  // 4) 宿主 workspace 磁盘一致性 + 应用根干净（无 node_modules 污染）
  const outputDir = resolveAppOutputDir(userId, appId);
  expect(outputDir.replace(/\\/g, '/')).toMatch(new RegExp(`/${userId}/${appId}/output$`));
  const diskApp = readOutputText(userId, appId, 'src/App.tsx');
  const diskGame = readOutputText(userId, appId, 'src/game.ts');
  const diskCss = readOutputText(userId, appId, 'src/index.css');
  expect(diskApp, '磁盘 src/App.tsx 应与 API 读取内容一致').toBe(appSource);
  expect(diskGame, '磁盘 src/game.ts 应与 API 读取内容一致').toBe(gameSource);
  expect(diskCss, '磁盘 src/index.css 应与 API 读取内容一致').toBe(cssSource);
  for (const diskPath of ['package.json', 'index.html', 'src/main.tsx', 'src/App.tsx', 'src/game.ts', 'src/index.css']) {
    expect(outputPathExists(userId, appId, diskPath), `output 应包含 ${diskPath}`).toBe(true);
  }
  const topLevel = listOutputTopLevel(userId, appId);
  expect(topLevel, '应用根 output 不应有宿主 node_modules（依赖装在容器命名卷）').not.toContain('node_modules');
  expect(topLevel, '应用根 output 不应有 .skills-cache').not.toContain('.skills-cache');
  const diskFiles = listOutputFiles(userId, appId);
  expect(diskFiles).toEqual(expect.arrayContaining(['src/App.tsx', 'src/game.ts', 'src/index.css', 'package.json', 'index.html']));
  expect(diskFiles.some((item) => item.startsWith('node_modules/')), 'output 下不应有 node_modules 文件').toBe(false);
}

test.describe('2048 生成闭环', () => {
  test('A. 首页创建 → run 成功 → v1/SSE 回放/消息/版本/文件/源码/刷新恢复/最近应用', async ({ page }) => {
    test.setTimeout(780_000);
    const user = await provisionUser('g2048');
    const errors = attachErrorCollector(page);

    // 登录并记录登录后的用户信息
    await loginViaUi(page, user.username, user.password);
    const { appId } = await createAppViaHero(page, PROMPTS.game2048);
    console.log(`[02A] 已通过 Hero 创建应用 appId=${appId}`);

    // run 创建与状态推进
    const latest = await waitForLatestRun(user.token, appId, { timeoutMs: 30_000 });
    const runId = runIdOf(latest);
    expect(runId, 'createApp 后应能查到首个 run').toBeTruthy();
    const finalRun = await waitForRun(user.token, appId, runId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[02A] run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    console.log(`[02A] run ${runId} 终态=${finalRun.status} 耗时由 createTime/endTime 记录`);
    expect(finalRun.status, `run 应成功；errorCode=${finalRun.errorCode} errorMessage=${finalRun.errorMessage}`).toBe('SUCCEEDED');
    expect(finalRun.errorCode ?? null).toBeNull();

    // ---- 应用/版本/预览 API 断言 ------------------------------------------
    const app = await getApp(user.token, appId);
    expect(app.activeVersionNo, '成功后激活版本应为 v1').toBe(1);
    expect(app.currentRun ?? null).toBeNull();
    expect(app.latestRun?.status).toBe('SUCCEEDED');
    expect(app.defaultModelReady, '默认模型应就绪').toBe(true);

    const versions = await listVersions(user.token, appId);
    expect(versions.map((v) => v.versionNo)).toEqual([0, 1]);
    const v0 = versions.find((v) => v.versionNo === 0);
    const v1 = versions.find((v) => v.versionNo === 1);
    expect(v0, '应存在 v0 初始版本').toBeTruthy();
    expect(v1, '成功后应生成 v1').toBeTruthy();
    expect(v0?.active).toBe(false);
    expect(v1?.active, 'v1 应为激活版本').toBe(true);
    expect(v1?.id).toBeTruthy();
    expect(app.activeVersionId).toBe(v1?.id);
    expect(v1?.runId).toBe(runId);
    expect(v1?.parentVersionId).toBe(v0?.id);
    expect(v1?.treeHash, 'v1 应有文件树哈希').toBeTruthy();
    expect(v1?.treeHash).not.toBe(v0?.treeHash);
    expect(v1?.fileCount ?? 0).toBeGreaterThanOrEqual(5);
    expect(finalRun.resultVersionId).toBe(v1?.id);
    expect(finalRun.resultVersionNo).toBe(1);

    // 最终门禁结果（平台独立验证，不依赖模型自述）
    // 契约：门禁 = buildOk && previewOk && pageErrors==0；consoleErrors 中可能包含预览启动瞬间的连接噪声（非致命），
    // 因此对 consoleErrors 只要求不含致命 JS 错误（Uncaught/TypeError/... ），并记录实际内容。
    const verification = (finalRun.verification ?? {}) as Record<string, unknown>;
    expect(verification.buildOk, `verification=${JSON.stringify(verification)}`).toBe(true);
    expect(verification.previewOk).toBe(true);
    const countOf = (value: unknown): number => (Array.isArray(value) ? value.length : typeof value === 'number' ? value : 0);
    if ('pageErrors' in verification) expect(countOf(verification.pageErrors), '最终门禁 pageErrors 应为 0（无致命页面错误）').toBe(0);
    const consoleErrorMessages = Array.isArray(verification.consoleErrorMessages)
      ? (verification.consoleErrorMessages as unknown[]).map((item) => String(item))
      : [];
    const fatalConsoleErrors = consoleErrorMessages.filter((message) =>
      /Uncaught|TypeError|ReferenceError|SyntaxError|is not defined|Cannot read propert|Maximum update depth|Hydration failed/i.test(message),
    );
    console.log(
      `[02A] 最终门禁：buildOk=${String(verification.buildOk)} previewOk=${String(verification.previewOk)} pageErrors=${String(verification.pageErrors ?? 0)} consoleErrors=${String(verification.consoleErrors ?? 0)} fatalConsoleErrors=${fatalConsoleErrors.length}` +
        (consoleErrorMessages.length ? `；consoleErrorMessages=${JSON.stringify(consoleErrorMessages).slice(0, 300)}` : ''),
    );
    expect(fatalConsoleErrors, `consoleErrors 中不应包含致命 JS 错误：${fatalConsoleErrors.join(' | ')}`).toEqual([]);
    if ('consoleErrors' in verification) {
      expect(countOf(verification.consoleErrors), 'consoleErrors 应为数值计数').toBeLessThanOrEqual(10);
    }

    const preview = await waitForPreviewRunning(user.token, appId);
    expect(preview.url, '预览应就绪并有 URL').toBeTruthy();
    const previewUrl = preview.url as string;
    const previewOrigin = new URL(previewUrl).origin;
    expect(preview.port, '预览端口应在 20000-20999').toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
    expect(preview.port as number).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
    expect(previewOrigin, '预览源不得与平台前端同源').not.toBe(new URL(FRONT_BASE_URL).origin);
    expect(previewUrl, '预览 URL 不得携带 satoken').not.toContain('satoken');
    expect(preview.activeVersionId).toBe(v1?.id);

    // 消息持久化
    const messages = await listMessages(user.token, appId);
    expect(messages.length, '应持久化用户消息与助手消息').toBeGreaterThanOrEqual(2);
    expect(messages.some((m) => JSON.stringify(m).includes('2048'))).toBe(true);

    // ---- SSE 回放（经 Next.js 流式代理；afterSeq / Last-Event-ID）-----------
    const replay = await collectSse({
      appId,
      runId,
      token: user.token,
      afterSeq: 0,
      stopWhen: (event) => event.parsed?.type === 'run_finished',
      timeoutMs: 30_000,
    });
    const events = parsedEvents(replay);
    expect(['stop', 'close']).toContain(replay.endedBy);
    expect(events.length, 'SSE 回放应包含完整事件序列').toBeGreaterThanOrEqual(6);
    console.log(`[02A] SSE 回放事件 ${events.length} 条：${events.map((e) => `${e.seq}:${e.type}(${eventSummary(e.type, e.payload)})`).join(' ')}`);
    const seqs = events.map((event) => event.seq);
    expect(seqs[0], 'seq 应从 1 开始').toBe(1);
    for (let index = 1; index < seqs.length; index += 1) {
      expect(seqs[index], `seq 应严格递增：${seqs.join(',')}`).toBeGreaterThan(seqs[index - 1] as number);
    }
    for (const event of replay.events) {
      if (!event.parsed) continue;
      expect(event.id, `SSE id 应等于 seq（seq=${event.parsed.seq}）`).toBe(String(event.parsed.seq));
      expect(event.event, `SSE event 应等于事件 type`).toBe(event.parsed.type);
      expect(event.parsed.appId ?? appId).toBe(appId);
      expect(event.parsed.runId ?? runId).toBe(runId);
      expect(typeof event.parsed.timestamp).toBe('string');
      expect(Number.isNaN(Date.parse(String(event.parsed.timestamp)))).toBe(false);
    }
    const eventTypes = new Set(events.map((event) => event.type));
    for (const requiredType of ['run_status', 'tool_use', 'tool_result', 'verify_result', 'version_created', 'run_finished']) {
      expect(eventTypes.has(requiredType), `SSE 应包含事件类型 ${requiredType}；实际 ${[...eventTypes].join(',')}`).toBe(true);
    }
    const toolUseEvents = events.filter((event) => event.type === 'tool_use');
    expect(toolUseEvents.map((event) => String(event.payload?.tool ?? ''))).toEqual(
      expect.arrayContaining(['execute', 'app_verify', 'app_console', 'app_preview']),
    );
    const versionEvent = events.find((event) => event.type === 'version_created');
    expect(versionEvent?.payload?.versionNo).toBe(1);
    expect(versionEvent?.payload?.versionId).toBe(v1?.id);
    const finishedEvent = events.find((event) => event.type === 'run_finished');
    expect(finishedEvent?.payload?.status).toBe('SUCCEEDED');
    expect(finishedEvent?.payload?.resultVersionId ?? finishedEvent?.payload?.versionId).toBe(v1?.id);
    const verifyEvents = events.filter((event) => event.type === 'verify_result');
    expect(verifyEvents.some((event) => event.payload?.buildOk === true && event.payload?.previewOk === true), 'verify_result 应记录 buildOk/previewOk=true').toBe(true);

    // 断线续传：Last-Event-ID 与 afterSeq 均只回放之后的事件、不丢不重
    const midSeq = seqs[Math.min(seqs.length - 2, Math.floor(seqs.length / 2))] as number;
    const replayById = await collectSse({
      appId,
      runId,
      token: user.token,
      lastEventId: String(midSeq),
      stopWhen: (event) => event.parsed?.type === 'run_finished',
      timeoutMs: 30_000,
    });
    const byIdEvents = parsedEvents(replayById);
    const expectedAfter = seqs.filter((seq) => seq > midSeq);
    expect(byIdEvents.map((event) => event.seq), `Last-Event-ID=${midSeq} 回放应恰好返回后续事件`).toEqual(expectedAfter);
    expect(byIdEvents[0]?.seq).toBe(midSeq + 1);
    const replayAfter = await collectSse({
      appId,
      runId,
      token: user.token,
      afterSeq: midSeq,
      stopWhen: (event) => event.parsed?.type === 'run_finished',
      timeoutMs: 30_000,
    });
    expect(parsedEvents(replayAfter).map((event) => event.seq), `afterSeq=${midSeq} 回放应与 Last-Event-ID 一致`).toEqual(expectedAfter);

    // ---- UI：工作台、预览 iframe、消息、版本、文件面板 ----------------------
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    const headerName = await readHeaderName(page);
    expect(headerName.length).toBeGreaterThan(0);
    expect(
      app.name.includes(headerName) || headerName.includes(app.name),
      `app-header-name(${headerName}) 应反映应用名(${app.name})`,
    ).toBe(true);
    await expect(page.getByTestId('active-version-badge')).toContainText('1');
    await expect(page.getByTestId('run-status-badge')).toBeVisible();
    await expect(page.getByTestId('error-banner')).toHaveCount(0);
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0);
    await expect(page.getByTestId('build-submit-button')).toBeEnabled();
    await expect(page.getByTestId('build-prompt-input')).toBeEnabled();
    await expect(page.getByTestId('preview-new-window')).toBeVisible();

    // 消息面板：用户消息 + 助手最终文本 + 工具调用摘要
    await expect(page.getByTestId('messages-panel')).toBeVisible();
    await expect(page.getByTestId('message-user').filter({ hasText: '2048' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect
      .poll(async () => (await page.getByTestId('message-agent').allInnerTexts()).join('\n'), {
        timeout: TIMEOUTS.uiMs,
        message: '助手消息应包含最终总结（含 2048）',
      })
      .toContain('2048');
    await expect
      .poll(async () => page.getByTestId('tool-call').count(), {
        timeout: TIMEOUTS.uiMs,
        message: '运行过程应展示工具调用（tool-call）',
      })
      .toBeGreaterThanOrEqual(2);

    // 预览 iframe：独立源、无 token、sandbox 限制、内容可交互
    const attrs = await readPreviewIframeAttrs(page);
    expect(attrs.src, 'iframe src 应为预览 URL').toBeTruthy();
    expect(new URL(attrs.src as string).origin).toBe(previewOrigin);
    expect(new URL(attrs.src as string).port).toBe(String(preview.port));
    expect(attrs.src as string).not.toContain('satoken');
    const sandbox = attrs.sandbox ?? '';
    expect(sandbox).toContain('allow-scripts');
    expect(sandbox).toContain('allow-same-origin');
    expect(sandbox).toContain('allow-forms');
    expect(sandbox).not.toContain('allow-top-navigation');
    expect((attrs.referrerPolicy ?? '').toLowerCase()).toBe('no-referrer');
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    const frame = previewFrame(page);
    const freshTiles = await readTiles(frame);
    expect(freshTiles.length, '开局应有 2 个方块').toBe(2);
    for (const tile of freshTiles) {
      expect(tile.row, 'tile data-row 应在 0-3').toBeGreaterThanOrEqual(0);
      expect(tile.row).toBeLessThanOrEqual(3);
      expect(tile.col).toBeGreaterThanOrEqual(0);
      expect(tile.col).toBeLessThanOrEqual(3);
      expect([2, 4], `开局方块值应为 2 或 4，实际 ${tile.value}`).toContain(tile.value);
    }
    expect(await readScore(frame), '开局分数 0').toBe(0);
    expect(await readBest(frame), '开局最高分 0').toBe(0);
    expect(await readTheme(frame)).toBe('light');
    expect(rgbSum(await readAppBackground(frame)), 'v1 默认浅色主题背景应偏亮').toBeGreaterThan(500);
    // 预览源 localStorage：仅有应用状态，不含平台 satoken
    const previewKeys = await readPreviewStorageKeys(frame);
    expect(previewKeys, '预览源 localStorage 应包含应用存档键').toContain(GAME_STORAGE_KEY);
    expect(previewKeys, '预览源不得出现平台 satoken').not.toContain('satoken');

    // 版本面板：v0/v1
    await openPanelTab(page, 'versions');
    await expect(page.getByTestId('version-list')).toBeVisible();
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();

    // 文件面板：真实源码可见（App.tsx 含 useReducer；game.ts 含 localStorage）
    await openFileInPanel(page, 'App.tsx', 'useReducer');
    await openFileInPanel(page, 'game.ts', 'window.localStorage');

    await saveScreenshot(page, '02-2048-workbench');
    expectNoErrors(errors, { label: '2048 工作台' });

    // ---- 真实移动 + 刷新恢复（iframe 刷新 + 整页刷新 + 重新打开）------------
    await injectGameState(frame, { board: board([2, 2, 0, 0]), score: 12, best: 12 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForBoard(frame, (value) => value[0]?.[0] === 4, '2 2 左移合并为 4');
    await waitForScore(frame, 16);
    const afterMove = {
      board: await readBoard(frame),
      score: await readScore(frame),
      best: await readBest(frame),
      tiles: (await readTiles(frame)).length,
    };
    console.log(`[02A] 落子后：board=${formatBoard(afterMove.board)} score=${afterMove.score} best=${afterMove.best} tiles=${afterMove.tiles}`);
    expect(afterMove.score).toBe(16);
    expect(afterMove.best).toBe(16);
    expect(afterMove.tiles, '合并后 1 块 + 生成 1 块 = 2 块').toBe(2);
    expect(tileCount(afterMove.board)).toBe(2);
    const stored = await readStoredGameState(frame);
    expect(stored?.score, 'localStorage 应及时写入分数').toBe(16);
    expect(stored?.board).toEqual(afterMove.board);

    // iframe 刷新（浏览器刷新应用页面）→ 棋盘/分数/最高分保留
    await reloadPreviewFrame(frame, 'board');
    await waitForBoard(frame, (value) => JSON.stringify(value) === JSON.stringify(afterMove.board), 'iframe 刷新后棋盘保留');
    expect(await readScore(frame)).toBe(afterMove.score);
    expect(await readBest(frame)).toBe(afterMove.best);
    console.log('[02A] iframe 刷新后棋盘/分数/最高分保留 ✓');

    // 整页刷新 → 应用详情/消息/版本/激活版本/预览/棋盘恢复
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'board');
    const frameAfterReload = previewFrame(page);
    await waitForBoard(frameAfterReload, (value) => JSON.stringify(value) === JSON.stringify(afterMove.board), '整页刷新后棋盘保留');
    expect(await readScore(frameAfterReload)).toBe(afterMove.score);
    expect(await readBest(frameAfterReload)).toBe(afterMove.best);
    await expect(page.getByTestId('active-version-badge')).toContainText('1');
    await expect(page.getByTestId('message-user').filter({ hasText: '2048' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();
    const previewAfterReload = await getPreview(user.token, appId);
    expect(previewAfterReload.url, '刷新后预览端口/origin 不变').toBe(previewUrl);
    console.log('[02A] 整页刷新后应用/消息/版本/预览/棋盘恢复 ✓');

    // 重新打开：首页最近应用 → 工作台，应用内数据仍在
    await page.getByTestId('nav-apps').click();
    await expect(page).toHaveURL(/\/console\/apps(?:\?|#|$)/, { timeout: TIMEOUTS.uiMs });
    await page.getByTestId('apps-grid').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    const card = page.locator(`[data-testid="app-card"][data-app-id="${appId}"]`);
    await expect(card).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await card.click();
    await expect(page).toHaveURL(new RegExp(`/console/apps/${appId}`), { timeout: TIMEOUTS.uiMs });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'board');
    await waitForBoard(previewFrame(page), (value) => JSON.stringify(value) === JSON.stringify(afterMove.board), '重新打开应用后棋盘保留');
    expect(await readScore(previewFrame(page))).toBe(afterMove.score);
    console.log('[02A] 首页最近应用 → 重新打开 → 数据保留 ✓');

    // ---- 源码/文件断言（API + 宿主磁盘）------------------------------------
    await assert2048Source(user.token, user.userId, appId);
    console.log('[02A] 源码/文件断言通过（React 组件 + useReducer/useState + localStorage + 无远程依赖 + 磁盘一致）');

    // 运行历史列表包含成功 run
    const runs = await listRuns(user.token, appId);
    expect(runs[0]?.runId ?? runs[0]?.id).toBe(runId);
    expect(runs[0]?.status).toBe('SUCCEEDED');

    expectNoErrors(errors, { label: '2048 全流程' });
    errors.dispose();
  });

  test('B. 2048 规则（iframe 真实交互）：合并/无效移动/WASD/方向键/触屏/计分/最高分/结束/胜利/重开/刷新', async ({ page }) => {
    test.setTimeout(720_000);
    const user = await provisionUser('g2048r');
    const errors = attachErrorCollector(page);

    // 通过 API 创建并等待首个 run 成功（本用例聚焦 iframe 规则交互）
    const created = await createApp(user.token, { name: `E2E 2048 规则 ${Date.now().toString(36)}`, prompt: PROMPTS.game2048 });
    const appId = created.appId;
    const runId = created.runId ?? runIdOf(await waitForLatestRun(user.token, appId));
    const finalRun = await waitForRun(user.token, appId, runId, { timeoutMs: TIMEOUTS.runMs });
    expect(finalRun.status, `run 应成功；error=${finalRun.errorCode}/${finalRun.errorMessage}`).toBe('SUCCEEDED');
    await waitForPreviewRunning(user.token, appId);

    // 登录 UI 并打开工作台深链
    await loginViaUi(page, user.username, user.password);
    await openWorkbench(page, appId);
    await waitForPreviewApp(page, 'board');
    await waitForPreviewStable(page, 'board');
    const frame = previewFrame(page);

    // ---- 1. 开局：2 块，值为 2/4 -------------------------------------------
    let tiles = await readTiles(frame);
    expect(tiles.length, '开局 2 块').toBe(2);
    expect(tiles.every((tile) => tile.value === 2 || tile.value === 4), '开局方块值 2 或 4').toBe(true);
    expect(await readScore(frame)).toBe(0);
    expect(await readBest(frame)).toBe(0);
    expect(await readTheme(frame)).toBe('light');
    console.log('[02B] 开局 2 块 ✓');

    // ---- 2. 2 2 2 2 左移 → 4 4（同一块每步只合并一次），分数 +8，生成 1 块 ------
    await injectGameState(frame, { board: board([2, 2, 2, 2]), score: 0, best: 10 });
    await pressKey(page, frame, 'ArrowLeft');
    let value = await waitForBoard(frame, (b) => b[0]?.[0] === 4 && b[0]?.[1] === 4, '2 2 2 2 左移 → 4 4');
    expect(value[0], `2 2 2 2 左移应为 4 4 0 0（实际 row0=${JSON.stringify(value[0])}）`).toEqual([4, 4, value[0]?.[2] ?? 0, value[0]?.[3] ?? 0]);
    const tilesAfterMerge = await readTiles(frame);
    expect(tilesAfterMerge.length, '合并后 2 块 + 生成 1 块 = 3 块').toBe(3);
    const spawned = tilesAfterMerge.filter((tile) => !(tile.row === 0 && (tile.col === 0 || tile.col === 1)));
    expect(spawned.length, '有效移动应只在空位生成 1 个新块').toBe(1);
    expect([2, 4], '新块应为 2 或 4').toContain(spawned[0]?.value);
    expect(await readScore(frame), '2 2 2 2 左移得分 8').toBe(8);
    expect(await readBest(frame), '最高分保留历史最大值 10').toBe(10);
    expect((await readStoredGameState(frame))?.score, 'localStorage 同步分数').toBe(8);
    console.log(`[02B] 2 2 2 2 左移 → ${formatBoard(value)}，score=8，生成 ${spawned[0]?.value} ✓`);

    // ---- 2b. 4 4 4 0 左移 → 8 4（4 不二次合并）------------------------------
    await injectGameState(frame, { board: board([4, 4, 4, 0]), score: 0, best: 0 });
    await pressKey(page, frame, 'ArrowLeft');
    value = await waitForBoard(frame, (b) => b[0]?.[0] === 8 && b[0]?.[1] === 4, '4 4 4 0 左移 → 8 4');
    expect(value[0]?.[2] === 2 || value[0]?.[2] === 4 || value[0]?.[2] === 0, 'row0 第三格应为空或新生成的 2/4').toBe(true);
    expect(await readScore(frame), '4 4 4 0 左移得分 8').toBe(8);
    expect((await readTiles(frame)).length, '合并后 2 块 + 生成 1 块 = 3 块').toBe(3);
    console.log(`[02B] 4 4 4 0 左移 → ${formatBoard(value)} ✓`);

    // ---- 3. 无效移动不生成新块/不改分数/不压栈 --------------------------------
    await injectGameState(frame, { board: STUCK_LEFT_UP_BOARD, score: 20, best: 20 });
    const beforeInvalid = await readBoard(frame);
    expect(tileCount(beforeInvalid), '构造棋盘应有 15 块').toBe(15);
    await pressKey(page, frame, 'ArrowLeft');
    await page.waitForTimeout(700);
    expect(JSON.stringify(await readBoard(frame)), '无效左移后棋盘不变').toBe(JSON.stringify(beforeInvalid));
    expect(await readTileCount(frame), '无效移动不生成新块（仍 15 块）').toBe(15);
    expect(await readScore(frame), '无效移动不加分').toBe(20);
    await pressKey(page, frame, 'ArrowUp');
    await page.waitForTimeout(700);
    expect(JSON.stringify(await readBoard(frame)), '无效上移后棋盘不变').toBe(JSON.stringify(beforeInvalid));
    expect(await readTileCount(frame)).toBe(15);
    expect(await readScore(frame)).toBe(20);
    console.log('[02B] 无效移动：不生成新块、不加分 ✓');

    // ---- 4. 方向键 + WASD 各方向（真实键盘输入）------------------------------
    const wasdCases: { key: string; state: number[][]; check: (b: number[][]) => boolean; label: string; tiles: number; score?: number }[] = [
      { key: 'a', state: board([0, 0, 2, 0]), check: (b) => b[0]?.[0] === 2, label: 'a 左移', tiles: 2 },
      { key: 'd', state: board([2, 0, 0, 0]), check: (b) => b[0]?.[3] === 2, label: 'd 右移', tiles: 2 },
      { key: 'w', state: board([0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0], [2, 0, 0, 0]), check: (b) => b[0]?.[0] === 2, label: 'w 上移', tiles: 2 },
      { key: 's', state: board([2, 0, 0, 0], [2, 0, 0, 0]), check: (b) => b[3]?.[0] === 4, label: 's 下移合并', tiles: 2, score: 4 },
      { key: 'ArrowLeft', state: board([0, 0, 2, 0]), check: (b) => b[0]?.[0] === 2, label: 'ArrowLeft 左移', tiles: 2 },
      { key: 'ArrowRight', state: board([2, 0, 0, 0]), check: (b) => b[0]?.[3] === 2, label: 'ArrowRight 右移', tiles: 2 },
      { key: 'ArrowUp', state: board([0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0], [2, 0, 0, 0]), check: (b) => b[0]?.[0] === 2, label: 'ArrowUp 上移', tiles: 2 },
      { key: 'ArrowDown', state: board([2, 0, 0, 0]), check: (b) => b[3]?.[0] === 2, label: 'ArrowDown 下移', tiles: 2 },
    ];
    for (const item of wasdCases) {
      await injectGameState(frame, { board: item.state, score: 0, best: 0 });
      await pressKey(page, frame, item.key);
      const moved = await waitForBoard(frame, item.check, item.label, 12_000);
      const count = await readTileCount(frame);
      expect(count, `${item.label}：移动后应有 ${item.tiles} 块（原块 + 生成 1 块），棋盘=${formatBoard(moved)}`).toBe(item.tiles);
      if (item.score !== undefined) expect(await readScore(frame), `${item.label} 得分`).toBe(item.score);
    }
    console.log('[02B] WASD 与方向键四方向移动/合并 ✓');

    // ---- 5. 计分累加 + 最高分（初始分 + 本次合并）-----------------------------
    await injectGameState(frame, { board: board([2, 2, 0, 0]), score: 100, best: 100 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForBoard(frame, (b) => b[0]?.[0] === 4, '2 2 左移合并');
    await waitForScore(frame, 104);
    expect(await readBest(frame), '超过原最高分后应更新为 104').toBe(104);
    expect(await readTileCount(frame), '合并后 1 块 + 生成 1 块 = 2 块').toBe(2);
    // 重新开始：重置棋盘/分数、保留最高分
    await frame.getByTestId('new-game').click();
    await waitForScore(frame, 0);
    expect(await readBest(frame), '重新开始保留最高分 104').toBe(104);
    await waitForBoard(frame, (b) => tileCount(b) === 2, '重新开始后回到 2 块');
    expect(await isTestIdVisible(frame, 'game-over')).toBe(false);
    expect(await isTestIdVisible(frame, 'game-won')).toBe(false);
    console.log('[02B] 计分累加（100+4=104）+ 最高分 + 重新开始保留最高分 ✓');

    // ---- 6. 触屏滑动（合成 TouchEvent，真实 React 触摸处理）------------------
    const swipeCases: { dir: 'left' | 'right' | 'up' | 'down'; state: number[][]; check: (b: number[][]) => boolean; label: string; score?: number; tiles: number }[] = [
      { dir: 'left', state: board([2, 2, 0, 0]), check: (b) => b[0]?.[0] === 4, label: '左滑合并', score: 4, tiles: 2 },
      { dir: 'right', state: board([2, 0, 0, 0]), check: (b) => b[0]?.[3] === 2, label: '右滑', tiles: 2 },
      { dir: 'up', state: board([0, 0, 0, 0], [0, 0, 0, 0], [0, 0, 0, 0], [2, 0, 0, 0]), check: (b) => b[0]?.[0] === 2, label: '上滑', tiles: 2 },
      { dir: 'down', state: board([2, 0, 0, 0]), check: (b) => b[3]?.[0] === 2, label: '下滑', tiles: 2 },
    ];
    for (const item of swipeCases) {
      await injectGameState(frame, { board: item.state, score: 0, best: 0 });
      await swipePreview(page, frame, item.dir);
      const moved = await waitForBoard(frame, item.check, `触屏${item.label}`, 12_000);
      expect(await readTileCount(frame), `触屏${item.label} 后应有 ${item.tiles} 块（棋盘=${formatBoard(moved)}）`).toBe(item.tiles);
      if (item.score !== undefined) expect(await readScore(frame), `触屏${item.label} 得分`).toBe(item.score);
    }
    console.log('[02B] 触屏滑动四方向 ✓');

    // ---- 7. 方向键/WASD preventDefault（不滚动页面）--------------------------
    await injectGameState(frame, { board: DEAD_BOARD, score: 0, best: 0 });
    expect(await isTestIdVisible(frame, 'game-over'), '满盘无相邻同值应显示 game-over').toBe(true);
    const deadBoardKey = JSON.stringify(await readBoard(frame));
    const prevented = await defaultPreventedKeys(frame, ['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'a', 'd', 'w', 's', 'x']);
    for (const key of ['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'a', 'd', 'w', 's']) {
      expect(prevented[key], `按键 ${key} 应 preventDefault（阻止页面滚动）`).toBe(true);
    }
    expect(prevented.x, '非游戏按键不应被 preventDefault').toBe(false);
    await pressKey(page, frame, 'ArrowDown');
    await page.waitForTimeout(450);
    expect(JSON.stringify(await readBoard(frame)), '结束态下键盘操作应被忽略').toBe(deadBoardKey);
    expect(await page.evaluate(() => window.scrollY), '宿主页面不应因方向键滚动').toBe(0);
    await frame.getByTestId('new-game').click();
    await waitForBoard(frame, (b) => tileCount(b) === 2, '结束后重新开始');
    expect(await isTestIdVisible(frame, 'game-over')).toBe(false);
    console.log('[02B] 方向键/WASD preventDefault + 结束态忽略输入 + 重新开始 ✓');

    // ---- 8. 满盘无相邻同值 → 结束；结束状态刷新保留 ----------------------------
    await injectGameState(frame, { board: PRE_OVER_BOARD, score: 0, best: 0 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForOverlay(frame, 'game-over', true);
    const overBoard = await readBoard(frame);
    expect(overBoard[0]?.slice(0, 3), '左移后 row0 应为 16,8,32').toEqual([16, 8, 32]);
    expect([2, 4], '唯一空位生成 2 或 4').toContain(overBoard[0]?.[3]);
    expect(tileCount(overBoard), '满盘 16 块').toBe(16);
    expect(await readScore(frame), '合并得分 16').toBe(16);
    expect(await readBest(frame)).toBe(16);
    expect(await isTestIdVisible(frame, 'game-won'), '结束不应显示 game-won').toBe(false);
    const overStored = await readStoredGameState(frame);
    expect(overStored?.over, 'localStorage 应记录 over=true').toBe(true);
    await pressKey(page, frame, 'ArrowLeft');
    await page.waitForTimeout(600);
    expect(JSON.stringify(await readBoard(frame)), '结束后再按键棋盘不变').toBe(JSON.stringify(overBoard));
    expect(await readScore(frame)).toBe(16);
    // 刷新保留结束状态
    await reloadPreviewFrame(frame, 'board');
    await waitForOverlay(frame, 'game-over', true);
    expect(JSON.stringify(await readBoard(frame)), '刷新后结束棋盘保留').toBe(JSON.stringify(overBoard));
    expect(await readScore(frame)).toBe(16);
    expect(await readBest(frame)).toBe(16);
    await frame.getByTestId('new-game').click();
    await waitForScore(frame, 0);
    expect(await readBest(frame), '结束后重开保留最高分 16').toBe(16);
    await waitForBoard(frame, (b) => tileCount(b) === 2, '结束后重开 2 块');
    expect(await isTestIdVisible(frame, 'game-over')).toBe(false);
    console.log('[02B] 满盘无相邻同值触发结束 + 刷新保留 + 重开保留最高分 ✓');

    // ---- 9. 2048 胜利：可继续 / 可重开 / 刷新保留胜利态 ------------------------
    await injectGameState(frame, { board: board([1024, 1024, 0, 0]), score: 0, best: 0 });
    await pressKey(page, frame, 'ArrowLeft');
    await waitForOverlay(frame, 'game-won', true);
    let winBoard = await readBoard(frame);
    expect(winBoard[0]?.[0], '合并出 2048').toBe(2048);
    expect(tileCount(winBoard), '2048 + 生成 1 块 = 2 块').toBe(2);
    expect(await readScore(frame), '合并 1024+1024 得分 2048').toBe(2048);
    expect(await readBest(frame), '最高分 2048').toBe(2048);
    expect(await isTestIdVisible(frame, 'game-over'), '胜利不应同时显示结束').toBe(false);
    const winStored = await readStoredGameState(frame);
    expect(winStored?.won, 'localStorage 记录 won=true').toBe(true);
    expect(winStored?.hasWon, 'localStorage 记录 hasWon=true').toBe(true);
    // 胜利态刷新保留
    await reloadPreviewFrame(frame, 'board');
    await waitForOverlay(frame, 'game-won', true);
    expect((await readBoard(frame)).flat(), '刷新后 2048 方块保留').toContain(2048);
    expect(await readScore(frame)).toBe(2048);
    // 继续游戏：关闭胜利层，可继续移动，不重复弹胜利
    await frame.getByTestId('keep-playing').click();
    await waitForOverlay(frame, 'game-won', false);
    await pressKey(page, frame, 'ArrowRight');
    // 右移后 2048 必在最右列（新生成的 2/4 可能落在 (0,0) 等空位，不能用 board[0][0]===0 判断）
    winBoard = await waitForBoard(
      frame,
      (b) => b.flat().includes(2048) && b[0]?.[3] === 2048,
      '继续游戏后 2048 向右移动',
    );
    await page.waitForTimeout(350);
    expect(await isTestIdVisible(frame, 'game-won'), '继续游戏后再次移动不应重复弹出胜利').toBe(false);
    expect((await readStoredGameState(frame))?.hasWon, 'hasWon 保持 true').toBe(true);
    // 重开保留最高分 2048
    await frame.getByTestId('new-game').click();
    await waitForScore(frame, 0);
    expect(await readBest(frame), '胜利后重开保留最高分 2048').toBe(2048);
    await waitForBoard(frame, (b) => tileCount(b) === 2, '胜利后重开 2 块');
    expect(await isTestIdVisible(frame, 'game-won')).toBe(false);
    console.log('[02B] 2048 胜利 → 刷新保留 → 继续游戏 → 重开保留最高分 ✓');

    await saveScreenshot(page, '02-2048-rules-final');
    expectNoErrors(errors, { label: '2048 规则交互' });
    errors.dispose();
  });
});
