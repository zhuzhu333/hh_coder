/**
 * 前端 UI 交互/断言公共助手（Playwright Page/iframe）。选择器严格使用任务契约 §4 的 data-testid。
 */
import { expect } from '@playwright/test';
import type { FrameLocator, Locator, Page } from '@playwright/test';
import { FRONT_BASE_URL, TIMEOUTS } from './env';

export interface ErrorCollector {
  /** 所有 console.error（含预览 iframe 与平台页），仅作证据记录。 */
  consoleErrors: string[];
  /** 平台页（前端 :3000 / 后端 :9090 / mock :4099 或无法判定来源）的 console.error —— 严格断言为空。 */
  platformConsoleErrors: string[];
  /** 预览 iframe（独立预览源 :20000-20999）的 console.error —— 生成/HMR/版本切换期间允许启动或重载噪声，但禁止致命 JS 错误。 */
  previewConsoleErrors: string[];
  pageErrors: string[];
  dispose: () => void;
}

/** 判断错误来源是否属于预览 iframe（应用自身控制台），用于与平台页 console 严格断言区分。 */
function isPreviewConsole(message: { text: () => string; location: () => { url: string } }): boolean {
  const text = message.text();
  if (/\[hmr\]|Failed to reload|127\.0\.0\.1:20\d{3}/.test(text)) {
    return true;
  }
  try {
    const url = message.location()?.url ?? '';
    if (!url) return false;
    const parsed = new URL(url);
    const port = Number(parsed.port);
    return (parsed.protocol === 'http:' || parsed.protocol === 'https:') && port >= 20000 && port <= 20999;
  } catch {
    return false;
  }
}

/**
 * 收集页面 console.error 与 pageerror；favicon 404 等噪声忽略。
 * 平台页与预览 iframe 的 console 分开记录：平台页严格为 0；预览 iframe 只禁致命 JS 错误
 * （生成过程中文件被脚本化模型/真实模型重写时，Vite HMR 可能产生瞬时重载/404 日志，由平台门禁与浏览器交互断言兜底）。
 */
export function attachErrorCollector(page: Page): ErrorCollector {
  const consoleErrors: string[] = [];
  const platformConsoleErrors: string[] = [];
  const previewConsoleErrors: string[] = [];
  const pageErrors: string[] = [];
  const onConsole = (message: { type: () => string; text: () => string; location: () => { url: string } }) => {
    if (message.type() !== 'error') return;
    const text = message.text();
    if (/favicon/i.test(text)) return;
    const url = message.location()?.url ?? '';
    consoleErrors.push(text);
    if (isPreviewConsole(message)) {
      previewConsoleErrors.push(`${text}${url ? ` [${url}]` : ''}`);
    } else {
      platformConsoleErrors.push(`${text}${url ? ` [${url}]` : ''}`);
    }
  };
  const onPageError = (error: Error) => {
    pageErrors.push(String(error?.stack || error));
  };
  page.on('console', onConsole);
  page.on('pageerror', onPageError);
  return {
    consoleErrors,
    platformConsoleErrors,
    previewConsoleErrors,
    pageErrors,
    dispose: () => {
      page.off('console', onConsole);
      page.off('pageerror', onPageError);
    },
  };
}

/**
 * 断言无平台 console 错误 / 未捕获异常 / 预览 iframe 致命 JS 错误。
 * allowConsole 用于过滤平台页预期内的网络资源日志（如未登录守卫的 401）。
 */
export function expectNoErrors(
  collector: ErrorCollector,
  options: { allowConsole?: RegExp[]; label?: string } = {},
): void {
  const allow = options.allowConsole ?? [];
  const platformLeft = collector.platformConsoleErrors.filter((text) => !allow.some((pattern) => pattern.test(text)));
  const label = options.label ?? 'page';
  expect(platformLeft, `${label} 平台页存在 console.error：\n${platformLeft.join('\n')}`).toEqual([]);
  expect(collector.pageErrors, `${label} 存在未捕获 pageerror：\n${collector.pageErrors.join('\n')}`).toEqual([]);
  const fatalPreview = collector.previewConsoleErrors.filter(
    (text) =>
      /Uncaught|TypeError|ReferenceError|SyntaxError|is not defined|Cannot read propert|Maximum update depth|Hydration failed|The above error occurred|Failed to compile|Transform failed/i.test(
        text,
      ) && !allow.some((pattern) => pattern.test(text)),
  );
  expect(fatalPreview, `${label} 预览 iframe 出现致命 JS 错误：\n${fatalPreview.join('\n')}`).toEqual([]);
}

export function appIdFromUrl(url: string): string | null {
  try {
    const pathname = new URL(url).pathname;
    const match = /^\/console\/apps\/([^/]+)\/?$/.exec(pathname);
    return match?.[1] ? decodeURIComponent(match[1]) : null;
  } catch {
    return null;
  }
}

/**
 * 等待指定元素完成客户端 hydration：React 接管后会在真实 DOM 节点上留下
 * `__reactProps$…` / `__reactFiber$…` 内部键。next dev（按需编译、客户端 chunk 稍晚到达）下，
 * SSR 表单可能先于 hydration 可见；此时立即 fill 会被受控输入的 hydration 清空，
 * 点击提交后表现为「请输入用户名和密码」或提交无反应。生产构建/已预热页面通常瞬间完成。
 * 等待超时（如未来 React 内部键变化）不抛错，由调用方的有界重填/重试兜底。
 */
async function waitForReactHydration(page: Page, testId: string, timeoutMs = 12_000): Promise<boolean> {
  try {
    await page.waitForFunction(
      (id) => {
        const element = document.querySelector(`[data-testid="${id}"]`);
        if (!element) return false;
        return Object.keys(element).some(
          (key) => key.startsWith('__reactProps$') || key.startsWith('__reactFiber$'),
        );
      },
      testId,
      { timeout: timeoutMs, polling: 100 },
    );
    return true;
  } catch {
    return false;
  }
}

/** 填写受控输入并确认值在 hydration 后仍被保留；被清空时有界重填（next dev hydration 竞态兜底）。 */
async function fillControlledInput(page: Page, locator: Locator, value: string): Promise<void> {
  for (let round = 0; round < 10; round += 1) {
    await locator.fill(value);
    await page.waitForTimeout(80);
    if ((await locator.inputValue().catch(() => '')) !== value) continue;
    // 再等一个短窗口：避免 hydration 恰好在第一次校验之后才完成并把值清空
    await page.waitForTimeout(150);
    if ((await locator.inputValue().catch(() => '')) === value) return;
  }
  throw new Error(`输入框填写后未能保持值（疑似客户端 hydration 异常）：${value.slice(0, 24)}…`);
}

/**
 * 通过登录页 UI 登录并进入应用工坊首页。
 * 兼容 next dev 的 hydration 竞态：先等 React 接管再填写；若仍因「表单为空」未跳转则有界重试
 * （仅对 hydration 竞态重试；账号/密码错误等真实错误直接抛出并携带页面提示）。
 */
export async function loginViaUi(page: Page, username: string, password: string): Promise<void> {
  const usernameInput = page.getByTestId('login-username');
  const passwordInput = page.getByTestId('login-password');
  const submitButton = page.getByTestId('login-submit');
  let lastError: unknown;
  for (let attempt = 1; attempt <= 3; attempt += 1) {
    await page.goto('/login', { waitUntil: 'domcontentloaded' });
    await usernameInput.waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
    await waitForReactHydration(page, 'login-username');
    await fillControlledInput(page, usernameInput, username);
    await fillControlledInput(page, passwordInput, password);
    await submitButton.click().catch(() => undefined);
    try {
      await expect(page).toHaveURL(/\/console\/apps(?:\/|\?|#|$)/, { timeout: 30_000 });
      await page.getByTestId('app-home').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
      return;
    } catch (error) {
      lastError = error;
      const alertText = await page.getByTestId('login-error').innerText().catch(() => '');
      if (alertText && !/请输入用户名和密码/.test(alertText)) {
        throw new Error(`登录失败：${alertText}`);
      }
      console.warn(
        `[ui] 登录第 ${attempt}/3 次未进入 /console/apps（可能 next dev hydration 竞态，alert="${alertText}"），重试…`,
      );
      await page.waitForTimeout(1000);
    }
  }
  throw lastError instanceof Error ? lastError : new Error(`登录失败：${String(lastError)}`);
}

export async function gotoHome(page: Page): Promise<void> {
  await page.goto('/console/apps', { waitUntil: 'domcontentloaded' });
  await page.getByTestId('app-home').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
}

/**
 * 首页 Hero 输入需求 → 点击构建 → 进入工作台，返回 appId。
 * 应用创建需要启动运行时容器并 npm ci（依赖公网 registry），偶发瞬时网络错误时后端可能返回
 * 运行时不可用/超时；此时重试一次（重新打开首页再次提交；名称/需求相同，后端以唯一应用落库）。
 */
export async function createAppViaHero(
  page: Page,
  prompt: string,
  options: { timeoutMs?: number; attempts?: number } = {},
): Promise<{ appId: string }> {
  const timeout = options.timeoutMs ?? 110_000;
  const attempts = options.attempts ?? 2;
  let lastError: unknown;
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    try {
      await gotoHome(page);
      await page.getByTestId('hero-prompt-input').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
      // next dev 下 SSR 输入框先于 hydration 可见：等 React 接管并确认值未被清空后再提交。
      await waitForReactHydration(page, 'hero-prompt-input');
      await fillControlledInput(page, page.getByTestId('hero-prompt-input'), prompt);
      await page.getByTestId('hero-build-button').click();
      await expect
        .poll(() => appIdFromUrl(page.url()), { timeout, message: '点击构建后应跳转到 /console/apps/{appId}' })
        .not.toBeNull();
      const appId = appIdFromUrl(page.url());
      if (!appId) throw new Error(`未能从 URL 解析 appId：${page.url()}`);
      await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout });
      return { appId };
    } catch (error) {
      lastError = error;
      if (attempt >= attempts) break;
      console.warn(
        `[ui] Hero 创建应用第 ${attempt} 次失败（${String(error).slice(0, 140)}）；3s 后重试…`,
      );
      await page.waitForTimeout(3000);
    }
  }
  throw lastError;
}

/** 直接打开应用工作台深链（验证 /console/apps/{appId} 可恢复）。 */
export async function openWorkbench(page: Page, appId: string): Promise<void> {
  await page.goto(`/console/apps/${appId}`, { waitUntil: 'domcontentloaded' });
  await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
}

// ---------------------------------------------------------------------------
// 模板体验（07）：首页模板卡片 → /console/templates/{templateId} 体验页
// ---------------------------------------------------------------------------

/** 首页模板卡片（`data-testid=app-template-card` + `data-template-id`）。 */
export function templateCard(page: Page, templateId: string): Locator {
  return page.locator(`[data-testid="app-template-card"][data-template-id="${templateId}"]`);
}

/** 模板卡片主链接（`app-template-card-link`，整卡封面/名称/元信息可点 → 体验页）。 */
export function templateCardLink(page: Page, templateId: string): Locator {
  return templateCard(page, templateId).getByTestId('app-template-card-link');
}

/** 打开模板体验页 `/console/templates/{templateId}` 并等待页面根节点出现（不等待预览 RUNNING）。 */
export async function openTemplateExperience(page: Page, templateId: string): Promise<void> {
  await page.goto(`/console/templates/${encodeURIComponent(templateId)}`, { waitUntil: 'domcontentloaded' });
  await page.getByTestId('template-experience-page').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
}

/** 体验页当前 phase（根节点 `data-phase`：loading/starting/running/paused/error/unavailable/notFound）。 */
export async function templateExperiencePhase(page: Page): Promise<string> {
  const root = page.getByTestId('template-experience-page');
  if ((await root.count()) === 0) return '';
  return (await root.first().getAttribute('data-phase')) ?? '';
}

/** 体验页 iframe（复用 preview-frame 语义：独立源、sandbox、referrerPolicy、无 token）。 */
export function templateExperienceFrame(page: Page): FrameLocator {
  return previewFrame(page);
}

/** 等待体验页根节点 `data-phase` 变为指定值。 */
export async function waitForTemplateExperiencePhase(
  page: Page,
  phase: 'starting' | 'running' | 'paused' | 'error' | 'unavailable' | 'notFound',
  timeoutMs = 360_000,
): Promise<void> {
  await expect
    .poll(() => templateExperiencePhase(page), {
      timeout: timeoutMs,
      intervals: [200, 400, 600, 1000],
      message: `体验页 data-phase 应变为 ${phase}`,
    })
    .toBe(phase);
}

/**
 * 等待模板体验进入 RUNNING 且 iframe 就绪：
 * 根节点 `data-phase=running` → `preview-frame` iframe 可见 → 就绪提示条 `template-experience-ready`
 * 出现（由 iframe `onLoad` 触发）。等价于应用工作台的 waitForPreviewApp，但额外校验体验页状态机。
 */
export async function waitForTemplateExperienceRunning(
  page: Page,
  options: { timeoutMs?: number; readyTimeoutMs?: number } = {},
): Promise<void> {
  const timeoutMs = options.timeoutMs ?? 360_000;
  const deadline = Date.now() + timeoutMs;
  await waitForTemplateExperiencePhase(page, 'running', timeoutMs);
  await page
    .locator('iframe[data-testid="preview-frame"]')
    .waitFor({ state: 'visible', timeout: Math.max(5_000, deadline - Date.now()) });
  await page
    .getByTestId('template-experience-ready')
    .waitFor({ state: 'visible', timeout: options.readyTimeoutMs ?? 120_000 });
}

/** 预览 iframe（契约：preview-frame 必须是 iframe，独立源、无 satoken）。 */
export function previewFrame(page: Page): FrameLocator {
  return page.frameLocator('iframe[data-testid="preview-frame"]');
}

/** 等待预览 iframe 内出现指定元素（如 board / todo-input）。 */
export async function waitForPreviewApp(page: Page, testId: string, timeoutMs = TIMEOUTS.previewMs): Promise<void> {
  await previewFrame(page).getByTestId(testId).waitFor({ state: 'visible', timeout: timeoutMs });
}

/**
 * 等待预览 iframe “稳定”：run 结束/版本创建后，前端可能再刷新预览 iframe 1-2 次
 * （预览 URL 就绪、激活版本更新、SSE 终态等）。在 iframe 内写入 window 标记并等待其在
 * settleMs 内保持不变，连续 requiredRounds 次稳定后才返回；避免交互/输入被刷新清空。
 */
export async function waitForPreviewStable(
  page: Page,
  testId: string,
  options: { settleMs?: number; requiredRounds?: number; timeoutMs?: number } = {},
): Promise<void> {
  const settleMs = options.settleMs ?? 1500;
  const requiredRounds = options.requiredRounds ?? 2;
  const timeoutMs = options.timeoutMs ?? 60_000;
  const frame = previewFrame(page);
  const deadline = Date.now() + timeoutMs;
  let stableRounds = 0;
  while (Date.now() < deadline) {
    try {
      await frame.getByTestId(testId).waitFor({ state: 'visible', timeout: 12_000 });
      const token = `stable-${Date.now()}-${Math.random().toString(36).slice(2)}`;
      await frame.locator('[data-testid="app-root"]').evaluate(
        (_element, mark) => {
          (window as unknown as Record<string, unknown>)['__e2eStable'] = mark;
        },
        token,
      );
      await page.waitForTimeout(settleMs);
      const still = await frame
        .locator('[data-testid="app-root"]')
        .evaluate((_element, mark) => (window as unknown as Record<string, unknown>)['__e2eStable'] === mark, token)
        .catch(() => false);
      if (still) {
        stableRounds += 1;
        if (stableRounds >= requiredRounds) return;
      } else {
        stableRounds = 0;
      }
    } catch {
      stableRounds = 0;
      await page.waitForTimeout(300);
    }
  }
  throw new Error(`预览 iframe 在 ${Math.round(timeoutMs / 1000)}s 内未稳定（仍在刷新）；最后等待元素=${testId}`);
}

/**
 * 重载预览 iframe 并等待应用重新就绪（不重载宿主页面，用于验证应用自身 localStorage 刷新恢复）。
 * 用 window 标记确保 reload 真正发生，避免旧 DOM 误判。
 */
export async function reloadPreviewFrame(
  frame: FrameLocator,
  readyTestId: string,
  timeoutMs = 30_000,
): Promise<void> {
  const token = `reload-${Date.now()}-${Math.random().toString(36).slice(2)}`;
  try {
    await frame.locator('[data-testid="app-root"]').evaluate(
      (_element, mark) => {
        (window as unknown as Record<string, unknown>)['__e2eReloadMark'] = mark;
        window.setTimeout(() => window.location.reload(), 0);
      },
      token,
    );
  } catch {
    // 页面可能已开始导航
  }
  await expect
    .poll(
      async () => {
        try {
          return await frame.locator('[data-testid="app-root"]').evaluate(
            (_element, mark) => (window as unknown as Record<string, unknown>)['__e2eReloadMark'] === mark,
            token,
          );
        } catch {
          return false;
        }
      },
      { timeout: timeoutMs, intervals: [150, 250, 400], message: '预览 iframe 应完成 reload' },
    )
    .toBe(false);
  await frame.getByTestId(readyTestId).waitFor({ state: 'visible', timeout: timeoutMs });
}

/** 打开工作台右侧抽屉标签：versions / runs / files。 */
export async function openPanelTab(page: Page, tab: 'versions' | 'runs' | 'files'): Promise<void> {
  await page.getByTestId(`panel-tab-${tab}`).click();
}

/**
 * 在“应用文件”面板中打开某个源码文件并断言预览内容。
 * 兼容文件树默认折叠/展开或平铺两种实现：若目标文件不可见，先尝试点击 src 目录展开。
 */
export async function openFileInPanel(
  page: Page,
  fileName: string,
  expectedText: string | RegExp,
  timeoutMs = 20_000,
): Promise<void> {
  await openPanelTab(page, 'files');
  const items = page.getByTestId('file-tree-item');
  await items.first().waitFor({ state: 'visible', timeout: timeoutMs });
  const findFile = () => items.filter({ hasText: fileName }).first();
  let file = findFile();
  let visible = (await file.count()) > 0 && (await file.isVisible().catch(() => false));
  if (!visible) {
    // 尝试展开 src 目录（最多两次，兼容默认折叠/已展开两种状态）
    for (let attempt = 0; attempt < 2 && !visible; attempt += 1) {
      const srcItem = items.filter({ hasText: /^src\b/ }).first();
      if ((await srcItem.count()) === 0) break;
      await srcItem.click().catch(() => undefined);
      await page.waitForTimeout(600);
      file = findFile();
      visible = (await file.count()) > 0 && (await file.isVisible().catch(() => false));
    }
  }
  await expect(file, `应用文件面板应能定位 ${fileName}`).toBeVisible({ timeout: timeoutMs });
  await file.click();
  await expect(page.getByTestId('file-preview'), `${fileName} 预览内容应包含期望源码`).toContainText(expectedText, {
    timeout: timeoutMs,
  });
}

/** 版本面板中等待某版本条目出现。 */
export function versionItem(page: Page, versionNo: number): Locator {
  return page.locator(`[data-testid="version-item"][data-version-no="${versionNo}"]`);
}

/** 通过 UI 激活指定版本号（兼容按钮带 data-version-no 或在 version-item 内两种实现）。 */
export async function activateVersionViaUi(page: Page, versionNo: number): Promise<void> {
  await openPanelTab(page, 'versions');
  const item = versionItem(page, versionNo).first();
  await item.waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
  const direct = page.locator(`[data-testid="version-activate-button"][data-version-no="${versionNo}"]`);
  if ((await direct.count()) > 0) {
    await direct.first().click();
    return;
  }
  const inside = item.getByTestId('version-activate-button');
  if ((await inside.count()) > 0) {
    await inside.first().click();
    return;
  }
  const anyButton = item.getByRole('button').first();
  await anyButton.click();
}

/** 等待工作台头部激活版本徽标显示指定版本号（宽松匹配 v2 / 版本 2）。 */
export async function expectActiveVersionBadge(page: Page, versionNo: number, timeoutMs = TIMEOUTS.uiMs): Promise<void> {
  await expect
    .poll(
      async () => {
        try {
          return (await page.getByTestId('active-version-badge').innerText()).trim();
        } catch {
          return '';
        }
      },
      { timeout: timeoutMs, message: `active-version-badge 应显示 v${versionNo}` },
    )
    .toMatch(new RegExp(`v?${versionNo}(?!\\d)`));
}

/** 当前工作台头部显示的应用名。 */
export async function readHeaderName(page: Page): Promise<string> {
  return (await page.getByTestId('app-header-name').innerText()).trim();
}

/** 页面 body 文本（用于断言旧聊天室元素不存在）。 */
export async function bodyText(page: Page): Promise<string> {
  return page.locator('body').innerText();
}

/** 等待 iframe 的 src 属性（用于校验预览 URL 无 token、独立源）。 */
export async function readPreviewIframeSrc(page: Page): Promise<string> {
  const iframe = page.locator('iframe[data-testid="preview-frame"]');
  await iframe.waitFor({ state: 'attached', timeout: TIMEOUTS.uiMs });
  const src = await iframe.getAttribute('src');
  if (!src) throw new Error('preview-frame iframe 缺少 src');
  return src;
}

/** 读取 iframe 属性（sandbox/referrerpolicy）。 */
export async function readPreviewIframeAttrs(
  page: Page,
): Promise<{ src: string | null; sandbox: string | null; referrerPolicy: string | null; allow: string | null }> {
  const iframe = page.locator('iframe[data-testid="preview-frame"]');
  await iframe.waitFor({ state: 'attached', timeout: TIMEOUTS.uiMs });
  return {
    src: await iframe.getAttribute('src'),
    sandbox: await iframe.getAttribute('sandbox'),
    referrerPolicy: await iframe.getAttribute('referrerpolicy'),
    allow: await iframe.getAttribute('allow'),
  };
}

/** 保存证据截图到 e2e/.artifacts/screenshots/ 下（失败时也便于排查）。 */
export async function saveScreenshot(page: Page, name: string): Promise<void> {
  try {
    const { ARTIFACTS_DIR } = await import('./env');
    const fs = await import('node:fs');
    const path = await import('node:path');
    const dir = path.join(ARTIFACTS_DIR, 'screenshots');
    fs.mkdirSync(dir, { recursive: true });
    await page.screenshot({ path: path.join(dir, `${name}.png`), fullPage: false });
  } catch {
    // 截图失败不影响测试结论
  }
}

export { FRONT_BASE_URL };
