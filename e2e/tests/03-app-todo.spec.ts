/**
 * 03 · 待办清单生成闭环（脚本化模型 → 真实链路 → iframe 真实交互）。
 * 覆盖：添加非空、空白拒绝提示、完成/取消完成、删除、未完成计数、顺序、刷新保留、
 *       XSS 文本转义、损坏存档容错、React 组件/状态管理/localStorage 源码断言。
 * 对应需求 §8.3 / T-9 / E2E 清单 ②。
 */
import { expect, test } from '@playwright/test';
import { FRONT_BASE_URL, TODO_STORAGE_KEY, PROMPTS, TIMEOUTS } from '../lib/env';
import {
  attachErrorCollector,
  bodyText,
  createAppViaHero,
  expectNoErrors,
  loginViaUi,
  openFileInPanel,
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
  flattenFilePaths,
  getApp,
  getFileText,
  listFiles,
  listMessages,
  listVersions,
  provisionUser,
  runIdOf,
  waitForLatestRun,
  waitForPreviewRunning,
  waitForRun,
} from '../lib/api';
import {
  addTodo,
  addTodoViaEnter,
  clickAdd,
  clickTodoDelete,
  clickTodoToggle,
  fillTodoInput,
  readRemaining,
  readStoredTodoState,
  readTodoCountText,
  readTodoError,
  readTodos,
  todoItemByText,
  waitForTodoCount,
  waitForTodoDone,
  waitForTodoError,
  waitForTodoItems,
  waitForTodoTexts,
} from '../lib/todo';
import { listOutputFiles, listOutputTopLevel, outputPathExists, readOutputText, resolveAppOutputDir } from '../lib/workspace';

test.describe('待办清单生成闭环', () => {
  test('首页创建待办 → run 成功 → iframe 增删勾选/空白提示/计数/刷新保留/XSS 转义 → 源码与文件断言', async ({ page }) => {
    test.setTimeout(780_000);
    const user = await provisionUser('todo');
    const errors = attachErrorCollector(page);

    await loginViaUi(page, user.username, user.password);
    const { appId } = await createAppViaHero(page, PROMPTS.todo);
    console.log(`[03] 已通过 Hero 创建待办应用 appId=${appId}`);

    const latest = await waitForLatestRun(user.token, appId, { timeoutMs: 30_000 });
    const runId = runIdOf(latest);
    const finalRun = await waitForRun(user.token, appId, runId, {
      timeoutMs: TIMEOUTS.runMs,
      onTransition: (run) => console.log(`[03] run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    console.log(`[03] run ${runId} 终态=${finalRun.status}`);
    expect(finalRun.status, `run 应成功；error=${finalRun.errorCode}/${finalRun.errorMessage}`).toBe('SUCCEEDED');

    // ---- API 断言 -----------------------------------------------------------
    const app = await getApp(user.token, appId);
    expect(app.activeVersionNo, '成功后激活版本应为 v1').toBe(1);
    expect(app.currentRun ?? null).toBeNull();
    const versions = await listVersions(user.token, appId);
    expect(versions.map((v) => v.versionNo)).toEqual([0, 1]);
    const v1 = versions.find((v) => v.versionNo === 1);
    expect(v1?.active).toBe(true);
    expect(v1?.runId).toBe(runId);
    expect(app.activeVersionId).toBe(v1?.id);
    const verification = (finalRun.verification ?? {}) as Record<string, unknown>;
    expect(verification.buildOk, `verification=${JSON.stringify(verification)}`).toBe(true);
    expect(verification.previewOk).toBe(true);
    const preview = await waitForPreviewRunning(user.token, appId);
    const previewUrl = preview.url as string;
    const previewOrigin = new URL(previewUrl).origin;
    expect(previewOrigin, '预览源应独立于平台前端').not.toBe(new URL(FRONT_BASE_URL).origin);
    expect(previewUrl).not.toContain('satoken');
    const messages = await listMessages(user.token, appId);
    expect(messages.length).toBeGreaterThanOrEqual(2);
    expect(messages.some((message) => JSON.stringify(message).includes('待办'))).toBe(true);

    // ---- UI：工作台/消息/版本/文件面板 ---------------------------------------
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('active-version-badge')).toContainText('1');
    expect((await readHeaderName(page)).length).toBeGreaterThan(0);
    await expect(page.getByTestId('message-user').filter({ hasText: '待办' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect
      .poll(async () => (await page.getByTestId('message-agent').allInnerTexts()).join('\n'), {
        timeout: TIMEOUTS.uiMs,
        message: '助手最终消息应包含待办总结',
      })
      .toContain('待办');
    await expect.poll(async () => page.getByTestId('tool-call').count(), { timeout: TIMEOUTS.uiMs }).toBeGreaterThanOrEqual(2);
    await expect(page.getByTestId('error-banner')).toHaveCount(0);
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0);
    const workbenchText = await bodyText(page);
    expect(workbenchText).not.toContain('聊天室');
    expect(workbenchText).not.toContain('房间');
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();

    // 预览 iframe（等待 run 结束后前端刷新预览稳定，再开始交互，避免输入被 iframe 重载清空）
    await waitForPreviewApp(page, 'todo-input');
    await waitForPreviewStable(page, 'todo-input');
    const frame = previewFrame(page);
    const iframeAttrs = await page.locator('iframe[data-testid="preview-frame"]').evaluate((element) => ({
      sandbox: element.getAttribute('sandbox') ?? '',
      referrerPolicy: element.getAttribute('referrerpolicy') ?? '',
      src: element.getAttribute('src') ?? '',
    }));
    expect(iframeAttrs.sandbox).toContain('allow-scripts');
    expect(iframeAttrs.sandbox).toContain('allow-same-origin');
    expect(iframeAttrs.sandbox).not.toContain('allow-top-navigation');
    expect(iframeAttrs.referrerPolicy.toLowerCase()).toBe('no-referrer');
    expect(iframeAttrs.src).not.toContain('satoken');
    expect(new URL(iframeAttrs.src).origin).toBe(previewOrigin);
    expect(await readRemaining(frame), '初始未完成计数 0').toBe(0);

    // ---- 1. 空状态 + 空白拒绝提示 --------------------------------------------
    await expect(frame.getByTestId('todo-empty')).toBeVisible();
    await expect(frame.getByTestId('todo-input')).toBeVisible();
    expect(await readTodos(frame)).toEqual([]);

    await clickAdd(frame);
    await waitForTodoError(frame, true);
    const blankError = await readTodoError(frame);
    expect(blankError, '空白提交应展示页内提示（非 alert）').toBeTruthy();
    expect(blankError ?? '').toMatch(/任务|输入|内容/);
    expect(await readTodos(frame), '空白提交不应创建任务').toEqual([]);
    expect(await readRemaining(frame), '空白提交后计数仍为 0').toBe(0);
    await expect(frame.getByTestId('todo-empty')).toBeVisible();

    await fillTodoInput(frame, '    ');
    await clickAdd(frame);
    await waitForTodoError(frame, true);
    expect(await readTodos(frame), '纯空白提交不应创建任务').toEqual([]);

    // 输入有效内容后错误提示消失
    await fillTodoInput(frame, '买牛奶');
    await waitForTodoError(frame, false);
    console.log('[03] 空白拒绝 + 页内提示 ✓');

    // ---- 2. 添加（按钮 / 回车）-----------------------------------------------
    await clickAdd(frame);
    await waitForTodoItems(frame, 1);
    await waitForTodoCount(frame, 1);
    let todos = await readTodos(frame);
    expect(todos[0]?.text, '任务文本应去除首尾空白').toBe('买牛奶');
    expect(todos[0]?.done).toBe(false);
    expect(todos[0]?.id, 'todo-item 应带 data-id').toBeTruthy();
    expect(await frame.getByTestId('todo-input').inputValue(), '添加后输入框应清空').toBe('');
    await expect(frame.getByTestId('todo-empty')).toHaveCount(0);
    expect(await readTodoError(frame), '添加后错误提示应消失').toBeNull();
    expect(await readTodoCountText(frame)).toContain('1');

    await addTodoViaEnter(frame, '写周报');
    await waitForTodoTexts(frame, ['买牛奶', '写周报']);
    await addTodo(frame, '健身 30 分钟');
    await waitForTodoTexts(frame, ['买牛奶', '写周报', '健身 30 分钟']);
    await waitForTodoCount(frame, 3);
    console.log('[03] 添加 3 条（按钮 + 回车）与顺序 ✓');

    // ---- 3. 完成 / 取消完成 ---------------------------------------------------
    await clickTodoToggle(frame, '写周报');
    await waitForTodoDone(frame, '写周报', true);
    await waitForTodoCount(frame, 2);
    expect((await todoItemByText(frame, '写周报').first().getAttribute('data-done'))).toBe('true');
    expect((await todoItemByText(frame, '买牛奶').first().getAttribute('data-done'))).toBe('false');
    await clickTodoToggle(frame, '写周报');
    await waitForTodoDone(frame, '写周报', false);
    await waitForTodoCount(frame, 3);
    await clickTodoToggle(frame, '买牛奶');
    await waitForTodoDone(frame, '买牛奶', true);
    await waitForTodoCount(frame, 2);
    expect(await readRemaining(frame)).toBe(2);
    console.log('[03] 完成/取消完成与未完成计数 ✓');

    // ---- 4. 删除 -------------------------------------------------------------
    await clickTodoDelete(frame, '写周报');
    await waitForTodoTexts(frame, ['买牛奶', '健身 30 分钟']);
    await waitForTodoCount(frame, 1);
    expect(await todoItemByText(frame, '写周报').count(), '已删除任务不应再出现').toBe(0);
    expect(await readTodoCountText(frame)).toContain('1');
    console.log('[03] 删除与计数 ✓');

    // ---- 5. 回车新增 + XSS 文本按纯文本渲染 -----------------------------------
    await addTodoViaEnter(frame, '预约体检');
    await waitForTodoTexts(frame, ['买牛奶', '健身 30 分钟', '预约体检']);
    await waitForTodoCount(frame, 2);

    const xssText = '<img src=x onerror="window.__pwned=1"> <b>粗体</b>';
    await addTodo(frame, xssText);
    await waitForTodoItems(frame, 4);
    await waitForTodoCount(frame, 3);
    const xssProbe = await frame.locator('[data-testid="app-root"]').evaluate(() => ({
      pwned: (window as unknown as Record<string, unknown>)['__pwned'] === 1,
      imgCount: document.querySelectorAll('[data-testid="todo-item"] img').length,
      boldCount: document.querySelectorAll('[data-testid="todo-item"] b').length,
      itemTexts: Array.from(document.querySelectorAll('[data-testid="todo-item"]')).map((node) => node.textContent ?? ''),
    }));
    expect(xssProbe.pwned, '脚本不应被执行').toBe(false);
    expect(xssProbe.imgCount, 'HTML 标签不应被解析为真实元素').toBe(0);
    expect(xssProbe.boldCount, 'HTML 标签不应被解析为真实元素').toBe(0);
    expect(xssProbe.itemTexts.some((text) => text.includes(xssText)), '任务文本应原样作为纯文本展示').toBe(true);
    expect((await readTodos(frame)).some((todo) => todo.text === xssText), 'todo-text 应等于原始字符串').toBe(true);
    // 删除 XSS 任务
    await clickTodoDelete(frame, '<img src=x');
    await waitForTodoItems(frame, 3);
    await waitForTodoCount(frame, 2);
    console.log('[03] XSS 文本转义（不执行脚本/不生成元素）✓');

    // ---- 6. 持久化 + iframe 刷新 ---------------------------------------------
    const stored = await readStoredTodoState(frame);
    expect(Array.isArray(stored?.todos), 'localStorage 应保存待办列表').toBe(true);
    expect((stored?.todos as unknown[])?.length).toBe(3);
    const previewStorageKeys = await frame.locator('[data-testid="app-root"]').evaluate(() => Object.keys(window.localStorage));
    expect(previewStorageKeys, '预览源 localStorage 应有待办存档键').toContain(TODO_STORAGE_KEY);
    expect(previewStorageKeys, '预览源不得出现平台 satoken').not.toContain('satoken');

    await reloadPreviewFrame(frame, 'todo-input');
    await waitForTodoTexts(frame, ['买牛奶', '健身 30 分钟', '预约体检']);
    await waitForTodoCount(frame, 2);
    expect((await readTodos(frame))[0]?.done, '刷新后完成状态保留').toBe(true);
    expect((await readTodos(frame))[1]?.done).toBe(false);
    expect(await readTodoError(frame)).toBeNull();
    console.log('[03] iframe 刷新后任务与完成状态保留 ✓');

    // ---- 7. 整页刷新恢复（应用/消息/版本/激活版本/预览/待办数据）----------------
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForPreviewApp(page, 'todo-input');
    const frameAfterReload = previewFrame(page);
    await waitForTodoTexts(frameAfterReload, ['买牛奶', '健身 30 分钟', '预约体检']);
    await waitForTodoCount(frameAfterReload, 2);
    expect((await readTodos(frameAfterReload))[0]?.done).toBe(true);
    await expect(page.getByTestId('active-version-badge')).toContainText('1');
    await expect(page.getByTestId('message-user').filter({ hasText: '待办' }).first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 1)).toBeVisible();
    console.log('[03] 整页刷新后应用/消息/版本/待办数据恢复 ✓');

    // ---- 8. 全部完成 → 计数 0；删除全部 → 空状态；刷新保留 ----------------------
    await clickTodoToggle(frameAfterReload, '健身 30 分钟');
    await waitForTodoDone(frameAfterReload, '健身 30 分钟', true);
    await clickTodoToggle(frameAfterReload, '预约体检');
    await waitForTodoDone(frameAfterReload, '预约体检', true);
    await waitForTodoCount(frameAfterReload, 0);
    expect(await readTodos(frameAfterReload), '全部完成后任务仍保留在列表中').toHaveLength(3);
    expect(await frameAfterReload.getByTestId('todo-empty').count(), '全部完成 ≠ 空列表').toBe(0);
    expect(await readTodoCountText(frameAfterReload)).toContain('0');

    await reloadPreviewFrame(frameAfterReload, 'todo-input');
    await waitForTodoCount(frameAfterReload, 0);
    expect((await readTodos(frameAfterReload)).every((todo) => todo.done), '刷新后全部完成状态保留').toBe(true);

    for (const text of ['买牛奶', '健身 30 分钟', '预约体检']) {
      await clickTodoDelete(frameAfterReload, text);
    }
    await waitForTodoItems(frameAfterReload, 0);
    await waitForTodoCount(frameAfterReload, 0);
    await expect(frameAfterReload.getByTestId('todo-empty')).toBeVisible();
    await reloadPreviewFrame(frameAfterReload, 'todo-input');
    await expect(frameAfterReload.getByTestId('todo-empty')).toBeVisible();
    expect(await readTodos(frameAfterReload)).toEqual([]);
    console.log('[03] 全部完成计数 0 → 删除全部 → 空状态 → 刷新保留 ✓');

    // ---- 9. 损坏存档容错（不崩溃，回退空列表）----------------------------------
    await frameAfterReload.locator('[data-testid="app-root"]').evaluate((_element, key) => {
      window.localStorage.setItem(key, '{broken-json');
    }, TODO_STORAGE_KEY);
    await reloadPreviewFrame(frameAfterReload, 'todo-input');
    await expect(frameAfterReload.getByTestId('todo-empty')).toBeVisible();
    expect(await readTodos(frameAfterReload)).toEqual([]);
    expect(await readRemaining(frameAfterReload)).toBe(0);
    console.log('[03] 损坏 localStorage 容错（回退空列表，不崩溃）✓');

    // 文件面板：真实源码可见（App.tsx 含 useReducer）
    await openFileInPanel(page, 'App.tsx', 'useReducer');
    await saveScreenshot(page, '03-todo-workbench');

    // ---- 10. 源码/文件断言（API + 宿主磁盘）-----------------------------------
    const files = await listFiles(user.token, appId);
    const paths = flattenFilePaths(files).map((item) => item.replace(/^\/+/, ''));
    for (const expectedPath of ['package.json', 'index.html', 'src/main.tsx', 'src/App.tsx', 'src/todo.ts', 'src/index.css']) {
      expect(paths, `应用文件树应包含 ${expectedPath}；实际：${paths.join(', ')}`).toContain(expectedPath);
    }
    for (const forbidden of ['node_modules/', '.skills-cache', '.vite/', '/dist/', '.git/', '.notes.json']) {
      expect(paths.some((item) => item.includes(forbidden)), `应用文件树不应暴露内部路径 ${forbidden}`).toBe(false);
    }
    // 注：starter 旧 src/components/* 允许保留（runtime 已解除其对 App.tsx 的依赖）。

    const appSource = await getFileText(user.token, appId, 'src/App.tsx');
    const todoSource = await getFileText(user.token, appId, 'src/todo.ts');
    const cssSource = await getFileText(user.token, appId, 'src/index.css');
    const pkgSource = await getFileText(user.token, appId, 'package.json');

    expect(appSource).toMatch(/from ['"]react['"]/);
    expect(appSource, 'App.tsx 应使用 useReducer 管理待办状态').toContain('useReducer');
    expect(appSource, 'App.tsx 应使用 useState（输入/错误提示）').toContain('useState');
    expect(appSource, 'App.tsx 应使用 useEffect 持久化').toContain('useEffect');
    for (const component of ['function App(', 'function TodoItem(', 'function TodoList(']) {
      expect(appSource, `App.tsx 应拆分函数组件 ${component}`).toContain(component);
    }
    expect(appSource).toContain('export default App');
    expect(appSource).toContain('window.localStorage.setItem');
    expect(appSource).toContain('data-testid="todo-input"');
    expect(appSource).toContain('data-testid="todo-item"');
    expect(appSource).toContain('data-testid="todo-count"');
    expect(todoSource).toContain("'hh-todo-state-v1'");
    expect(todoSource, '待办 reducer/解析应为纯逻辑模块').toContain('export function todoReducer');
    expect(todoSource).toContain('parseStoredState');
    expect(cssSource).toContain('.todo-item');
    expect(pkgSource).toContain('"vite"');
    expect(pkgSource).toContain('"react"');

    const combined = `${appSource}\n${todoSource}\n${cssSource}`;
    expect(combined, '源码不应包含远程 URL（离线可用）').not.toMatch(/https?:\/\//);
    expect(combined, '源码不应使用 eval/new Function').not.toMatch(/\beval\s*\(|new Function\s*\(/);
    expect(combined, '源码不应发起网络请求').not.toMatch(/\bfetch\s*\(|XMLHttpRequest/);
    expect(combined, '源码不应使用 innerHTML/document.write').not.toMatch(/innerHTML|document\.write|\bdangerouslySetInnerHTML\b/);
    expect(combined).not.toMatch(/import\.meta\.env|process\.env/);

    // 宿主磁盘一致性 + 应用根干净
    const outputDir = resolveAppOutputDir(user.userId, appId);
    expect(outputDir.replace(/\\/g, '/')).toMatch(new RegExp(`/${user.userId}/${appId}/output$`));
    expect(readOutputText(user.userId, appId, 'src/App.tsx')).toBe(appSource);
    expect(readOutputText(user.userId, appId, 'src/todo.ts')).toBe(todoSource);
    expect(readOutputText(user.userId, appId, 'src/index.css')).toBe(cssSource);
    expect(outputPathExists(user.userId, appId, 'src/todo.ts')).toBe(true);
    const topLevel = listOutputTopLevel(user.userId, appId);
    expect(topLevel).not.toContain('node_modules');
    expect(topLevel).not.toContain('.skills-cache');
    const diskFiles = listOutputFiles(user.userId, appId);
    expect(diskFiles).toEqual(expect.arrayContaining(['src/App.tsx', 'src/todo.ts', 'src/index.css', 'package.json', 'index.html']));
    expect(diskFiles.some((item) => item.startsWith('node_modules/'))).toBe(false);
    console.log('[03] 源码/文件断言通过（React 组件 + useReducer/useState + localStorage + 无远程依赖 + 磁盘一致）');

    expectNoErrors(errors, { label: '待办全流程' });
    errors.dispose();
  });
});
