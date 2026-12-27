/**
 * 01 · 认证/路由守卫、Atoms 主界面 sanity、工作台预览为主布局、管理页回归、旧聊天室路由不可达。
 * 对应需求 FR-8 / FR-10 / T-12 / T-14 与 E2E 清单 ⑨⑩。
 */
import { expect, test } from '@playwright/test';
import {
  ADMIN_PASSWORD,
  ADMIN_USERNAME,
  FRONT_BASE_URL,
  TIMEOUTS,
  PREVIEW_PORT_MAX,
  PREVIEW_PORT_MIN,
} from '../lib/env';
import {
  attachErrorCollector,
  bodyText,
  expectNoErrors,
  loginViaUi,
  openPanelTab,
  previewFrame,
  readPreviewIframeAttrs,
  versionItem,
} from '../lib/ui';
import {
  createApp,
  ensureAdminModel,
  listModelConfigs,
  loginAdmin,
  waitForPreviewRunning,
} from '../lib/api';
import { collectSse, parsedEvents } from '../lib/sse';

test.describe('认证守卫 / Atoms 主界面 / 管理页回归', () => {
  test('未登录访问受保护页面跳转登录；注册页可达；登录页关键元素齐全', async ({ page }) => {
    const errors = attachErrorCollector(page);
    try {
      // 未登录访问 /console/apps → /login
      await page.goto('/console/apps', { waitUntil: 'domcontentloaded' });
      await expect(page).toHaveURL(/\/login(?:\?|#|$)/, { timeout: TIMEOUTS.uiMs });
      await page.getByTestId('login-username').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
      for (const id of ['login-password', 'login-submit', 'register-link']) {
        await expect(page.getByTestId(id).first(), `登录页缺少 data-testid=${id}`).toBeVisible();
      }
      // 未登录访问受保护的管理页 → /login
      await page.goto('/console/models', { waitUntil: 'domcontentloaded' });
      await expect(page).toHaveURL(/\/login(?:\?|#|$)/, { timeout: TIMEOUTS.uiMs });
      await expect(page.getByTestId('login-username')).toBeVisible();

      // 注册页可访问（具体表单控件不在 data-testid 契约内，做结构 smoke）
      await page.goto('/register', { waitUntil: 'domcontentloaded' });
      await expect(page.locator('input').first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
      expect(await page.locator('input').count(), '注册页应至少有用户名/密码输入框').toBeGreaterThanOrEqual(2);
      expect(new URL(page.url()).pathname).toBe('/register');

      // 未登录守卫页允许出现 401 资源请求日志（预期行为），其余 console/page 错误不允许
      expectNoErrors(errors, {
        label: '未登录守卫页',
        allowConsole: [/Failed to load resource.*(401|403)/i, /\b401\b/],
      });
    } finally {
      errors.dispose();
    }
  });

  test('admin 登录 → Atoms 首页（hero/模板/最近应用）→ 工作台预览为主 → 管理页 smoke → 旧聊天路由不可达 → 退出', async ({
    page,
  }) => {
    test.setTimeout(420_000);
    const errors = attachErrorCollector(page);
    const stamp = Date.now().toString(36);
    const appName = `E2E 冒烟应用 ${stamp}`;

    // 通过 API 准备一个 admin 的空白应用（无 prompt → 仅 v0 starter，不创建 run）与预览
    const admin = await loginAdmin();
    const created = await createApp(admin.token, { name: appName });
    const appId = created.appId;
    expect(created.versionNo ?? 0).toBe(0);
    expect(created.runId ?? null).toBeNull();
    const preview = await waitForPreviewRunning(admin.token, appId, { timeoutMs: TIMEOUTS.previewMs });
    expect(preview.url, '空白应用应获得预览 URL').toBeTruthy();
    const previewUrl = preview.url as string;
    const previewOrigin = new URL(previewUrl).origin;
    expect(preview.port, '预览端口应在 20000-20999 区间').toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
    expect(preview.port as number).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
    expect(previewUrl).not.toContain('satoken');

    // 通过登录页 UI 登录 admin
    await loginViaUi(page, ADMIN_USERNAME, ADMIN_PASSWORD);

    // ---- 首页 Atoms sanity ------------------------------------------------
    for (const id of ['nav-apps', 'nav-models', 'nav-mcp-configs', 'nav-skills', 'nav-employees', 'nav-logout']) {
      await expect(page.getByTestId(id).first(), `全局导航缺少 data-testid=${id}`).toBeVisible();
    }
    await expect(page.getByTestId('hero-prompt-input')).toBeVisible();
    await expect(page.getByTestId('hero-build-button')).toBeVisible();
    await expect(page.getByTestId('template-card-vite-react-ts')).toBeVisible();
    await expect(page.getByTestId('template-use-button').first()).toBeVisible();
    // 无默认模型提示不应出现（admin 已由 globalSetup 启用脚本化模型）
    await expect(page.getByTestId('default-model-warning')).toHaveCount(0);

    // 最近应用卡片：刚创建的空白应用应出现
    await page.getByTestId('apps-grid').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    const card = page.locator(`[data-testid="app-card"][data-app-id="${appId}"]`);
    await expect(card).toBeVisible({ timeout: TIMEOUTS.uiMs });
    await expect(card).toContainText(appName);

    // 1440×900 首屏：hero 输入、模板卡片、最近应用卡片均在首屏内
    const viewport = page.viewportSize() ?? { width: 1440, height: 900 };
    for (const [label, locator] of [
      ['hero 输入框', page.getByTestId('hero-prompt-input')],
      ['模板卡片', page.getByTestId('template-card-vite-react-ts')],
      ['最近应用卡片', card],
    ] as const) {
      const box = await locator.boundingBox();
      expect(box, `${label} 应可见`).not.toBeNull();
      if (box) {
        expect(box.y, `${label} 应在 1440×900 首屏内（y=${Math.round(box.y)}）`).toBeLessThan(viewport.height);
        expect(box.y + Math.min(box.height, 40), `${label} 顶部应在首屏内`).toBeLessThanOrEqual(viewport.height);
      }
    }

    // 旧聊天室元素不应出现在导航/页面
    const homeText = await bodyText(page);
    expect(homeText, '首页不应出现“聊天室”').not.toContain('聊天室');
    expect(homeText, '首页不应出现“房间”').not.toContain('房间');
    expect(await page.locator('a[href^="/console/chat"]').count(), '不应存在旧聊天室导航链接').toBe(0);
    expectNoErrors(errors, { label: 'Atoms 首页' });

    // ---- 打开最近应用 → 工作台（预览为中心）--------------------------------
    await card.click();
    await expect(page).toHaveURL(new RegExp(`/console/apps/${appId}`), { timeout: TIMEOUTS.uiMs });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('app-header-name')).toContainText(appName);
    await expect(page.getByTestId('active-version-badge')).toContainText('0');

    // 预览 iframe：独立源、无 token、sandbox 限制、占比大
    const iframe = page.locator('iframe[data-testid="preview-frame"]');
    await iframe.waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    const attrs = await readPreviewIframeAttrs(page);
    expect(attrs.src, 'iframe src 应为预览源').toBeTruthy();
    expect(attrs.src as string).not.toContain('satoken');
    expect(attrs.src as string).not.toContain(ADMIN_USERNAME);
    const iframeOrigin = new URL(attrs.src as string).origin;
    expect(iframeOrigin).not.toBe(new URL(FRONT_BASE_URL).origin);
    expect(iframeOrigin).toBe(previewOrigin);
    const sandbox = attrs.sandbox ?? '';
    expect(sandbox, 'iframe 需要 allow-scripts').toContain('allow-scripts');
    expect(sandbox, 'iframe 需要 allow-same-origin（应用 localStorage）').toContain('allow-same-origin');
    expect(sandbox, 'iframe 需要 allow-forms').toContain('allow-forms');
    expect(sandbox, 'iframe 不得允许顶层导航').not.toContain('allow-top-navigation');
    expect((attrs.referrerPolicy ?? '').toLowerCase(), 'iframe referrerPolicy 应为 no-referrer').toBe('no-referrer');

    // iframe 尺寸：1440×900 下预览为主视觉（宽 ≥ 680 且面积 ≥ 视口 30%）
    const box = await iframe.boundingBox();
    expect(box).not.toBeNull();
    if (box) {
      expect(box.width, `预览 iframe 宽度应为主视觉（实际 ${Math.round(box.width)}px）`).toBeGreaterThanOrEqual(680);
      expect(box.height, `预览 iframe 高度应足够（实际 ${Math.round(box.height)}px）`).toBeGreaterThanOrEqual(360);
      const ratio = (box.width * box.height) / (viewport.width * viewport.height);
      expect(ratio, `预览 iframe 面积占比应 ≥ 30%（实际 ${(ratio * 100).toFixed(1)}%）`).toBeGreaterThanOrEqual(0.3);
    }

    // starter 在 iframe 内渲染（独立预览源）
    const frame = previewFrame(page);
    await frame.locator('body').waitFor({ state: 'attached', timeout: TIMEOUTS.previewMs });
    await expect
      .poll(async () => (await frame.locator('body').innerText().catch(() => '')).trim().length, {
        timeout: TIMEOUTS.previewMs,
        message: 'starter 预览应在 iframe 内渲染出内容',
      })
      .toBeGreaterThan(10);

    // 工作台结构：构建输入 + 停止按钮只在运行中渲染（当前无 run → 不应出现）+ 右侧面板标签
    await expect(page.getByTestId('build-prompt-input')).toBeVisible();
    await expect(page.getByTestId('build-submit-button')).toBeVisible();
    await expect(page.getByTestId('run-stop-button')).toHaveCount(0);
    await expect(page.getByTestId('panel-tab-versions')).toBeVisible();
    await expect(page.getByTestId('panel-tab-runs')).toBeVisible();
    await expect(page.getByTestId('panel-tab-files')).toBeVisible();
    // 版本面板：v0 存在且激活
    await openPanelTab(page, 'versions');
    await expect(page.getByTestId('version-list')).toBeVisible();
    await expect(versionItem(page, 0)).toContainText(/v0|版本\s*0/);
    // 文件面板：应用根文件树（starter 文件）
    await openPanelTab(page, 'files');
    await expect(page.getByTestId('file-tree-item').first()).toBeVisible({ timeout: TIMEOUTS.uiMs });
    const workbenchText = await bodyText(page);
    expect(workbenchText, '工作台不应出现旧聊天室字样').not.toContain('聊天室');
    expect(workbenchText, '工作台不应出现旧“房间”字样').not.toContain('房间');
    expectNoErrors(errors, { label: '应用工作台' });

    // 刷新后仍保持登录、深链/应用/预览恢复
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('app-header-name')).toContainText(appName);
    await expect(page.locator('iframe[data-testid="preview-frame"]')).toBeVisible({ timeout: TIMEOUTS.previewMs });
    const afterReloadSrc = await page.locator('iframe[data-testid="preview-frame"]').getAttribute('src');
    expect(afterReloadSrc, '刷新后预览源保持不变').toBe(attrs.src);

    // ---- 管理页 smoke：模型 / MCP / Skill / AI 员工 --------------------------
    const models = await listModelConfigs(admin.token);
    const mockModel = models.find((item) => item.endpointUrl?.includes('4099') && item.modelName === 'mock-echo');
    expect(mockModel, 'admin 应存在脚本化模型配置').toBeTruthy();

    await page.getByTestId('nav-models').click();
    await expect(page).toHaveURL(/\/console\/models(?:\?|#|$)/, { timeout: TIMEOUTS.uiMs });
    await expect(page.getByTestId('nav-models')).toBeVisible();
    await expect
      .poll(async () => (await bodyText(page)).includes(mockModel?.name ?? ''), {
        timeout: TIMEOUTS.uiMs,
        message: `模型管理页应展示模型「${mockModel?.name}」`,
      })
      .toBe(true);
    expectNoErrors(errors, { label: '模型管理页' });

    for (const [navId, pathPattern, keyword] of [
      ['nav-mcp-configs', /\/console\/mcp-configs(?:\?|#|$)/, /MCP|能力|配置/],
      ['nav-skills', /\/console\/skills(?:\?|#|$)/, /Skill|技能/i],
      ['nav-employees', /\/console\/employees(?:\?|#|$)/, /员工|AI/],
    ] as const) {
      await page.getByTestId(navId).click();
      await expect(page).toHaveURL(pathPattern, { timeout: TIMEOUTS.uiMs });
      await expect
        .poll(async () => keyword.test(await bodyText(page)), {
          timeout: TIMEOUTS.uiMs,
          message: `${navId} 对应管理页应渲染出内容（${keyword}）`,
        })
        .toBe(true);
      await page.waitForLoadState('networkidle').catch(() => undefined);
      expectNoErrors(errors, { label: `${navId} 管理页` });
    }

    // ---- 旧聊天室路由不可达：404 或重定向 /console/apps -----------------------
    for (const legacyPath of ['/console/chat', '/console/chat/room-123']) {
      const response = await page.goto(legacyPath, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(1200);
      const pathname = new URL(page.url()).pathname;
      const status = response?.status() ?? 0;
      const text = (await bodyText(page)).slice(0, 600);
      const redirected = pathname === '/console/apps' || pathname.startsWith('/console/apps/');
      const notFound = status === 404 || /404|页面不存在|page not found|not found/i.test(text);
      expect(redirected || notFound, `旧路由 ${legacyPath} 应 404 或重定向 /console/apps；实际 url=${page.url()} status=${status} body=${text.slice(0, 160)}`).toBe(true);
      if (redirected) {
        await page.getByTestId('app-home').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
        // 不应渲染旧聊天室三栏/消息面板
        await expect(page.getByTestId('messages-panel')).toHaveCount(0);
        await expect(page.getByTestId('build-prompt-input')).toHaveCount(0);
      }
    }

    // ---- 退出登录 → 回到登录页；localStorage.satoken 清除；再访问受保护页跳登录 ----
    await page.getByTestId('nav-logout').click();
    await expect(page).toHaveURL(/\/login(?:\?|#|$)/, { timeout: TIMEOUTS.uiMs });
    await page.getByTestId('login-username').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    const tokenAfterLogout = await page.evaluate(() => window.localStorage.getItem('satoken'));
    expect(tokenAfterLogout, '退出后 localStorage.satoken 应清除').toBeNull();

    await page.goto('/console/apps', { waitUntil: 'domcontentloaded' });
    await expect(page).toHaveURL(/\/login(?:\?|#|$)/, { timeout: TIMEOUTS.uiMs });

    expectNoErrors(errors, {
      label: '管理页/退出流程',
      allowConsole: [/Failed to load resource.*(401|403)/i],
    });
    errors.dispose();
  });

  test('E2E 环境自检：admin 脚本化模型已启用且连通性可用；SSE 终态回放接口可达（空 run 不适用时仅验证 404 语义）', async () => {
    // 该用例只做快速环境/契约 sanity，避免与业务 spec 重复：
    // 1) admin 脚本化模型存在并启用（globalSetup 已做连通性测试，这里复核 enabled 与 endpoint）
    const ensured = await ensureAdminModel({ runConnectivityTest: false });
    const models = await listModelConfigs(ensured.token);
    const model = models.find((item) => item.id === ensured.modelConfigId);
    expect(model, 'admin 脚本化模型应存在').toBeTruthy();
    expect(model?.enabled, 'admin 脚本化模型应为启用默认模型').toBe(true);
    expect(model?.endpointUrl).toBe('http://127.0.0.1:4099/v1');
    expect(model?.modelName).toBe('mock-echo');

    // 2) 不存在/无权访问的 run 的 SSE 端点应明确失败而非挂起：
    //    兼容两种实现：HTTP 401/403/404 直接拒绝；或 200 + `event:error`（payload.code 非 0）后关闭。
    const started = Date.now();
    let outcome = '';
    let explicitFailure = false;
    try {
      const result = await collectSse({
        appId: 'nonexistent-app-id',
        runId: 'nonexistent-run-id',
        token: ensured.token,
        timeoutMs: 8000,
      });
      const parsed = parsedEvents(result);
      const errorEvent = parsed.find((event) => event.type === 'error');
      const errorCode = String(errorEvent?.payload?.code ?? '');
      explicitFailure =
        result.httpStatus >= 400 ||
        (parsed.length === 0 && result.endedBy !== 'timeout') ||
        (Boolean(errorEvent) && errorCode !== '' && errorCode !== '0');
      outcome = `status=${result.httpStatus} events=${parsed.length} endedBy=${result.endedBy} errorCode=${errorCode}`;
      expect(result.endedBy, '不存在的 run 的 SSE 应在超时前结束（不挂起）').not.toBe('timeout');
    } catch (error) {
      // HTTP 4xx/5xx 等明确拒绝
      explicitFailure = true;
      outcome = `error=${(error as Error).message.slice(0, 140)}`;
    }
    expect(Date.now() - started, '不存在的 run SSE 请求不应长时间挂起').toBeLessThan(9000);
    expect(outcome.length).toBeGreaterThan(0);
    expect(explicitFailure, `不存在的 run SSE 应有明确失败语义（HTTP 4xx 或 event:error 帧）：${outcome}`).toBe(true);
  });
});
