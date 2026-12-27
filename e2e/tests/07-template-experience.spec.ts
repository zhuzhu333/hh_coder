/**
 * 07 · 体验模板（模板体验页 / 模板预览容器 / 使用此模板）：真实前端 + 真实后端 + 真实 Docker + 脚本化模型。
 *
 * 覆盖设计 §8 / §9.2 与需求 §9（体验模板功能点设计 §9）：
 *  - F1 首页模板卡片 → 体验页（`app-template-card-link` href/aria-label、点击进入、不创建应用）
 *  - F2/F3 体验页启动 → RUNNING → iframe 真实交互（2048 棋盘按键合并）+ 独立 origin / 无 satoken /
 *    sandbox / referrerPolicy / 就绪提示 / 顶部操作（返回、使用此模板、新窗口）
 *  - F6 体验不产生应用数据（`listApps`、用户应用工作区目录、来源应用版本/消息计数不变）；
 *    模板预览容器规格（`hh-tpl-{templateId}`、`hh.app.kind=template-preview`、labels、仅 output+卷挂载、
 *    资源限制、127.0.0.1 端口）、端口不与应用预览端口冲突、模板快照只读（哈希不变）
 *  - F4/F5 「使用此模板」→ 创建独立应用并跳转 `/console/apps/{appId}`；工作台显示
 *    「需要为你来做点什么！」；独立工作区/v0（summary=应用模板：<模板名>）/容器/端口
 *  - F7/C1/C2 10 个 BrowserContext 并发打开同一模板体验页 → 仅 1 个 `hh-tpl-*` 预览容器、同 port/src、
 *    10 个 iframe 均可交互且无应用数据产生
 *  - S1/S5/S2 用户 B 访问 A 的模板详情/预览/体验页 → `A020011` 错误卡「模板不存在或无权访问」+ 返回链接、
 *    无 iframe/无新容器；未登录模板接口 → 401；B 无法用 A 的模板创建应用；模板快照/缩略图仍存在且可用
 *  - 运行时错误恢复（设计 §8.3 E2E 边界）：`docker stop hh-tpl-*` → 续期瞬态 `ERROR/B020001` → 页面
 *    「模板预览暂不可用」+「重试」→ 恢复同一端口；`refresh=false` 瞬态错误不写库由后端 UT/IT 覆盖
 *  - 模板快照缺失 → `A020012` 不可用错误卡（无 iframe / 无重试；「使用此模板」禁用；不启动容器）；
 *    恢复快照后重新可体验且同端口
 *  - F10 删除来源应用后模板仍可体验/使用，模板快照/缩略图保留，来源应用容器/工作区被清理
 *  - F8/C3 并发使用模板：同一 owner 的两个独立浏览器会话同时点击「使用此模板」→ 不同 appId、独立
 *    工作区/版本/容器/端口，模板与预览不受影响
 *
 * 说明与边界：
 *  - 第一阶段模板为用户私有（`t_app_template.user_id`，`requireOwnedTemplate`），设计 P16/§8.3 明确并发验收用
 *    「同一 owner 的多个浏览器上下文/会话」验证；跨用户共享同一模板属第三阶段（用户 B 使用 A 的模板已被
 *    `A020011` 拒绝，见安全用例）。因此并发使用模板用同一 owner 的两个独立 BrowserContext（各自独立登录态
 *    localStorage 与页面）同时点击「使用此模板」，而不是两个不同账号共享同一模板。
 *  - 默认 30min 空闲 TTL / 默认 LRU=4 不在 E2E 等待（由后端 UT/IT 覆盖）；`HH_APP_TEMPLATE_PREVIEW_IDLE_TTL` /
 *    `HH_APP_TEMPLATE_PREVIEW_MAX_COUNT` 由 `e2e/global-setup.ts` 透传给其启动的后端（短 TTL/LRU 专项可选）。
 *  - 运行时错误恢复用「页面 60s 续期」路径：`docker stop` 后通过 `visibilitychange` 唤醒触发一次续期（设计 §7.4
 *    步骤 6 的行为）；若唤醒未触发，则回退等待自然 60s 续期（最多约 75s）。`paused`（状态行 STOPPED）路径
 *    由后端 IT 与前端 FT 覆盖，不在本 spec 等待 30min TTL。
 *  - 模板快照缺失用例会临时把快照文件重命名为 `.e2e-bak` 并在 finally/afterAll 恢复（可逆）；恢复后再验证同端口恢复。
 *  - 清理：本用例创建的应用在 afterAll 通过 `DELETE /apps/{appId}` 尽力清理；模板本身无删除接口（后续功能），
 *    模板快照/缩略图/`t_app_template` 行与 `hh-tpl-*` 预览容器保留（由空闲 TTL/重启对账回收，产品行为）。
 */
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { expect, test } from '@playwright/test';
import type { BrowserContext, Page } from '@playwright/test';
import {
  FRONT_BASE_URL,
  GAME_STORAGE_KEY,
  PREVIEW_PORT_MAX,
  PREVIEW_PORT_MIN,
  PROMPTS,
  TIMEOUTS,
} from '../lib/env';
import {
  attachErrorCollector,
  expectNoErrors,
  loginViaUi,
  openTemplateExperience,
  readPreviewIframeAttrs,
  saveScreenshot,
  templateCard,
  templateCardLink,
  templateExperienceFrame,
  waitForPreviewApp,
  waitForTemplateExperiencePhase,
  waitForTemplateExperienceRunning,
} from '../lib/ui';
import type { ErrorCollector } from '../lib/ui';
import {
  ApiError,
  captureApiError,
  createApp,
  createAppTemplate,
  deleteApp,
  fetchTemplateThumbnail,
  getApp,
  getAppTemplate,
  getTemplatePreview,
  listAppTemplates,
  listApps,
  listMessages,
  listVersions,
  provisionUser,
  rawRequest,
  waitForPreviewRunning,
  waitForRun,
  waitForTemplatePreviewRunning,
} from '../lib/api';
import type { AppTemplateVO, TestUser } from '../lib/api';
import {
  board,
  injectGameState,
  pressKey,
  readStoredGameState,
  readTileCount,
  tileCount,
  waitForBoard,
  waitForScore,
} from '../lib/game2048';
import { candidateWorkspaceRoots, resolveAppOutputDir } from '../lib/workspace';
import {
  appContainers,
  containerRunning,
  inspectContainer,
  stopContainer,
  templatePreviewContainers,
} from '../lib/docker';
import type { DockerInspect } from '../lib/docker';

const STAMP = `${Date.now().toString(36)}${Math.random().toString(36).slice(2, 5)}`;
const SOURCE_APP_NAME = `E2E 体验源应用 ${STAMP}`;
const TEMPLATE_NAME = `E2E 体验模板 ${STAMP}`;
const GREETING = '需要为你来做点什么！';
const BACK_HREF = '/console/apps#app-templates';
const READY_TEXT = '当前为模板体验环境';

interface TemplateArtifacts {
  workspaceRoot: string;
  snapshotFile: string;
  thumbnailFile: string;
  previewDir: string;
  previewOutput: string;
}

let userA: TestUser;
let userB: TestUser;
let sourceAppId = '';
let sourcePreviewPort: number | null = null;
let template: AppTemplateVO;
let templateId = '';
let artifacts: TemplateArtifacts;
let snapshotHash = '';
let thumbnailHash = '';
/** 本用例通过 UI/API 创建的应用（afterAll 尽力删除；来源应用在删除用例中单独删除）。 */
const createdAppIds: string[] = [];

function sha256File(file: string): string {
  return crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
}

function normalizeForCompare(value: string): string {
  const normalized = path.resolve(value).replace(/\\/g, '/').replace(/\/+$/, '');
  return process.platform === 'win32' ? normalized.toLowerCase() : normalized;
}

function listUserAppDirs(userDir: string): string[] {
  if (!fs.existsSync(userDir)) return [];
  return fs
    .readdirSync(userDir, { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name)
    .sort();
}

/** 定位本用例模板在宿主 workspace 下的快照/缩略图/预览工作区（后端可能由 globalSetup 或外部启动）。 */
function locateTemplateArtifacts(userId: string, id: string): TemplateArtifacts {
  for (const root of candidateWorkspaceRoots()) {
    const snapshotFile = path.join(root, '_app_versions', '_templates', userId, `${id}.tar.gz`);
    if (fs.existsSync(snapshotFile)) {
      const previewDir = path.join(root, '_template_previews', id);
      return {
        workspaceRoot: root,
        snapshotFile,
        thumbnailFile: path.join(root, '_app_templates', userId, id, 'thumbnail.png'),
        previewDir,
        previewOutput: path.join(previewDir, 'output'),
      };
    }
  }
  throw new Error(
    `未找到模板快照文件（userId=${userId}, templateId=${id}）；候选 workspace 根：${candidateWorkspaceRoots().join(' | ')}`,
  );
}

/** 供多 BrowserContext 复用的登录态（仅注入平台源 localStorage.satoken；预览源不受影响）。 */
function storageStateForToken(token: string): {
  cookies: [];
  origins: Array<{ origin: string; localStorage: Array<{ name: string; value: string }> }>;
} {
  return {
    cookies: [],
    origins: [
      {
        origin: new URL(FRONT_BASE_URL).origin,
        localStorage: [{ name: 'satoken', value: token }],
      },
    ],
  };
}

function inspectExpectedTemplateContainer(): DockerInspect {
  const name = `hh-tpl-${templateId}`;
  const info = inspectContainer(name);
  if (!info) throw new Error(`未找到模板预览容器 ${name}`);
  return info;
}

function previewPortOfUrl(url: string | null | undefined): number | null {
  if (!url) return null;
  try {
    const port = Number(new URL(url).port);
    return Number.isFinite(port) && port > 0 ? port : null;
  } catch {
    return null;
  }
}

/** 经验：页面忙/加载中时数据可能尚未渲染；等待 `message-agent` 中出现指定文本。 */
async function waitForAgentMessage(page: Page, text: string, timeoutMs = 60_000): Promise<void> {
  await page.getByTestId('messages-panel').waitFor({ state: 'visible', timeout: timeoutMs });
  await expect
    .poll(async () => (await page.getByTestId('message-agent').allInnerTexts()).join('\n'), {
      timeout: timeoutMs,
      message: `工作台消息应包含「${text}」`,
    })
    .toContain(text);
}

/**
 * 保存应用模板：run 刚进入终态时，run 收尾可能仍短暂持有应用锁，`POST /apps/{appId}/templates`
 * 会返回 `A020002`（应用正在切换版本，请稍后重试）——这是既有并发保护（`AppTemplateService.createFromApp`
 * 的 `tryLockNow`），不是缺陷。此处对 A020002/A020001 做有界重试（最多约 24s），避免与 run 收尾竞态。
 */
async function createTemplateWhenIdle(token: string, appId: string, name: string): Promise<AppTemplateVO> {
  const attempts = 30;
  let lastError: unknown;
  for (let attempt = 1; attempt <= attempts; attempt += 1) {
    try {
      return await createAppTemplate(token, appId, { name });
    } catch (error) {
      lastError = error;
      const code = error instanceof ApiError ? error.code : '';
      if (code !== 'A020002' && code !== 'A020001') {
        throw error;
      }
      console.log(`[07] 保存模板暂忙（code=${code}，第 ${attempt}/${attempts} 次），800ms 后重试…`);
      await new Promise((resolve) => setTimeout(resolve, 800));
    }
  }
  throw lastError;
}

test.describe('体验模板（模板体验页 / 预览容器 / 使用此模板）', () => {
  test.beforeAll(async () => {
    test.setTimeout(900_000);
    userA = await provisionUser('tplowner');
    userB = await provisionUser('tplother');

    // 来源应用：真实脚本化模型生成 2048（含真实 iframe 交互元素与 localStorage），再保存为应用模板。
    const created = await createApp(userA.token, { name: SOURCE_APP_NAME, prompt: PROMPTS.game2048 });
    sourceAppId = created.appId;
    const sourcePreview = await waitForPreviewRunning(userA.token, sourceAppId, { timeoutMs: 240_000 });
    sourcePreviewPort = sourcePreview.port ?? null;
    const runId = created.runId ?? '';
    const run = await waitForRun(userA.token, sourceAppId, runId, { timeoutMs: TIMEOUTS.runMs });
    expect(run.status, `来源应用 run 应成功；error=${run.errorCode}/${run.errorMessage}`).toBe('SUCCEEDED');

    // run 终态到锁释放之间可能有短暂窗口（A020002）；有界重试后再保存模板。
    // 若最终仍失败，把来源应用记录到清理列表，避免遗留 hh-app-* 容器（afterAll 尽力删除）。
    createdAppIds.push(sourceAppId);
    template = await createTemplateWhenIdle(userA.token, sourceAppId, TEMPLATE_NAME);
    templateId = template.id;
    expect(template.name).toBe(TEMPLATE_NAME);
    expect(template.sourceAppId).toBe(sourceAppId);
    expect(template.sourceAppName).toBe(SOURCE_APP_NAME);
    expect(template.sourceVersionNo).toBe(1);
    expect(template.fileCount ?? 0).toBeGreaterThan(0);
    expect(template.hasThumbnail, '保存模板时应成功截取首页缩略图（用于卡片背景与“缩略图未被删除”断言）').toBe(true);

    artifacts = locateTemplateArtifacts(userA.userId, templateId);
    expect(fs.existsSync(artifacts.snapshotFile), `模板快照应存在：${artifacts.snapshotFile}`).toBe(true);
    expect(fs.existsSync(artifacts.thumbnailFile), `模板缩略图应存在：${artifacts.thumbnailFile}`).toBe(true);
    snapshotHash = sha256File(artifacts.snapshotFile);
    thumbnailHash = sha256File(artifacts.thumbnailFile);

    // 列表接口包含新模板
    const listed = await listAppTemplates(userA.token);
    expect(listed.some((item) => item.id === templateId && item.name === TEMPLATE_NAME)).toBe(true);

    // 预热模板预览：首次启动需在 hh-tpl-{id} 容器内 npm ci（约 10–60s，受网络影响）。
    // 在 beforeAll 完成 ensure → RUNNING，避免各用例对「预览已 RUNNING」的假设在冷启动/worker 重启时失效；
    // 后续用例开始时的 waitForTemplatePreviewRunning 在已 RUNNING 时只做一次健康探测+续期，开销很小。
    const warm = await waitForTemplatePreviewRunning(userA.token, templateId, { timeoutMs: 420_000 });
    expect(warm.status, 'beforeAll 预热后模板预览应 RUNNING').toBe('RUNNING');
    expect(warm.port, '预热后应分配 20000–20999 范围内的稳定端口').toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
    expect(warm.port).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
    expect(templatePreviewContainers(templateId), '预热后模板预览容器应唯一').toEqual([`hh-tpl-${templateId}`]);

    console.log(
      `[07] 准备完成：userA=${userA.userId} userB=${userB.userId} sourceAppId=${sourceAppId}(port=${sourcePreviewPort}) ` +
        `templateId=${templateId} templatePreviewPort=${warm.port} workspace=${artifacts.workspaceRoot} ` +
        `snapshotSha256=${snapshotHash.slice(0, 12)} thumbnailBytes=${fs.statSync(artifacts.thumbnailFile).size}`,
    );
  });

  test.afterAll(async () => {
    // 可逆兜底：若「模板快照缺失」用例异常中断，把 .e2e-bak 恢复回快照位置
    if (artifacts) {
      const backup = `${artifacts.snapshotFile}.e2e-bak`;
      if (fs.existsSync(backup)) {
        try {
          if (!fs.existsSync(artifacts.snapshotFile)) {
            fs.renameSync(backup, artifacts.snapshotFile);
            console.warn('[07] afterAll：已从 .e2e-bak 恢复模板快照');
          } else {
            fs.rmSync(backup, { force: true });
          }
        } catch (error) {
          console.warn(`[07] afterAll：恢复模板快照失败（请手工检查 ${backup}）：${String(error)}`);
        }
      }
    }
    // 尽力清理本用例创建的应用（来源应用已在删除用例中删除；模板无删除接口，保留模板/快照/缩略图/预览容器）
    if (userA?.token) {
      for (const appId of createdAppIds) {
        try {
          await deleteApp(userA.token, appId);
          console.log(`[07] afterAll：已清理本用例创建的应用 ${appId}`);
        } catch (error) {
          console.warn(`[07] afterAll：清理应用 ${appId} 失败（保留现场）：${String(error).slice(0, 240)}`);
        }
      }
    }
    if (templateId) {
      console.log(
        `[07] afterAll：模板 ${templateId} 保留（模板删除为后续功能）；hh-tpl-${templateId} 预览容器/工作区由空闲 TTL 或重启对账回收`,
      );
    }
  });

  test('F1 首页模板卡片 → 体验页：卡片主链接 href/aria-label、「体验模板」入口可见，点击进入 /console/templates/{id} 且不创建应用', async ({
    page,
  }) => {
    test.setTimeout(240_000);
    const errors = attachErrorCollector(page);
    try {
      const appsBefore = await listApps(userA.token);
      await loginViaUi(page, userA.username, userA.password);

      const card = templateCard(page, templateId);
      await card.waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
      await expect(card).toContainText(TEMPLATE_NAME);
      await expect(card).toHaveAttribute('data-template-id', templateId);

      // 主区域为链接（整卡封面/名称/元信息可点），不是 button 嵌套
      const link = templateCardLink(page, templateId);
      await expect(link).toBeVisible();
      await expect(link).toHaveAttribute('href', `/console/templates/${templateId}`);
      await expect(link).toHaveAttribute('aria-label', `体验模板 ${TEMPLATE_NAME}`);
      // 可见的「体验模板」入口（不在 aria-hidden 内）
      const enter = card.getByTestId('app-template-card-enter');
      await expect(enter).toBeVisible();
      await expect(enter).toContainText('体验模板');
      await expect(card.locator('button button')).toHaveCount(0);
      // 次要操作保留：选用 toggle + 使用模板（直接创建）按钮
      await expect(card.getByTestId('app-template-select-toggle')).toBeVisible();
      await expect(card.getByTestId('app-template-use-button')).toBeVisible();

      await saveScreenshot(page, '07-template-card-entry');

      // 点击卡片主体 → 体验页（SPA 导航）
      await link.click();
      await expect(page).toHaveURL(new RegExp(`/console/templates/${templateId}(?:$|[?#])`), {
        timeout: TIMEOUTS.uiMs,
      });
      await page.getByTestId('template-experience-page').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
      // 深链/元数据：模板名从 GET /app-templates/{id} 加载（不依赖首页列表）
      await expect(page.getByTestId('template-experience-title')).toHaveText(TEMPLATE_NAME, {
        timeout: TIMEOUTS.uiMs,
      });
      await expect(page.getByTestId('template-experience-back')).toHaveAttribute('href', BACK_HREF);

      // 进入体验页不产生任何应用记录
      const appsAfter = await listApps(userA.token);
      expect(
        appsAfter.map((item) => item.id).sort(),
        '点击模板卡片进入体验页不得创建应用',
      ).toEqual(appsBefore.map((item) => item.id).sort());

      expectNoErrors(errors, { label: '首页模板卡片→体验页' });
    } finally {
      errors.dispose();
    }
  });

  test('F2/F3/S2 体验页启动 → RUNNING：iframe 真实交互（2048 合并）；独立 origin/无 satoken/sandbox/referrerPolicy/就绪提示；新窗口无 token', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const errors = attachErrorCollector(page);
    try {
      await loginViaUi(page, userA.username, userA.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperienceRunning(page, { timeoutMs: 420_000 });

      // ---- 体验页头部/操作/就绪提示 -------------------------------------
      const root = page.getByTestId('template-experience-page');
      await expect(root).toHaveAttribute('data-phase', 'running');
      await expect(page.getByTestId('template-experience-title')).toHaveText(TEMPLATE_NAME);
      await expect(page.getByTestId('template-experience-source')).toContainText(SOURCE_APP_NAME);
      await expect(page.getByTestId('template-experience-version')).toContainText('v1');
      await expect(page.getByTestId('template-experience-file-count')).toContainText(/\d+ 个文件/);
      await expect(page.getByTestId('template-experience-back')).toHaveAttribute('href', BACK_HREF);

      const ready = page.getByTestId('template-experience-ready');
      await expect(ready).toBeVisible();
      const readyText = (await ready.innerText()).replace(/\s+/g, ' ').trim();
      expect(readyText, '就绪提示条应包含「当前为模板体验环境」').toContain(READY_TEXT);
      expect(readyText, '就绪提示条应说明不会创建应用').toContain('不会创建应用');
      expect(readyText, '就绪提示条应说明同一浏览器多标签共享').toContain('同一浏览器多标签共享');
      await expect(page.getByTestId('template-experience-use')).toBeEnabled();

      // 浏览器框状态：模板变体、RUNNING、无遮罩
      const browserFrame = page.locator('.browser-frame[data-preview-kind="template"]');
      await expect(browserFrame).toBeVisible();
      await expect(browserFrame).toHaveAttribute('data-preview-status', 'RUNNING');
      await expect(browserFrame).toHaveAttribute('data-overlay', 'none');
      await expect(page.getByTestId('preview-overlay')).toHaveCount(0);

      // ---- iframe 安全/独立源/无 satoken ---------------------------------
      const attrs = await readPreviewIframeAttrs(page);
      expect(attrs.src, '体验页应渲染 iframe[data-testid=preview-frame]').toBeTruthy();
      const iframeSrc = attrs.src as string;
      const iframeUrl = new URL(iframeSrc);
      const frontOrigin = new URL(FRONT_BASE_URL).origin;
      expect(iframeUrl.origin, '模板预览源必须独立于平台前端 origin').not.toBe(frontOrigin);
      const iframePort = Number(iframeUrl.port);
      expect(iframePort, `预览端口应在 ${PREVIEW_PORT_MIN}-${PREVIEW_PORT_MAX}`).toBeGreaterThanOrEqual(
        PREVIEW_PORT_MIN,
      );
      expect(iframePort).toBeLessThanOrEqual(PREVIEW_PORT_MAX);

      const platformToken = (await page.evaluate(() => window.localStorage.getItem('satoken'))) ?? '';
      expect(platformToken.length, '平台源 localStorage 应存在 satoken（用于对比泄漏）').toBeGreaterThan(0);
      expect(iframeSrc, 'iframe src 不得携带 satoken').not.toContain('satoken');
      expect(iframeSrc, 'iframe src 不得携带平台 token').not.toContain(platformToken);
      expect(iframeSrc, 'iframe src 不得携带用户 API token').not.toContain(userA.token);

      const sandboxTokens = (attrs.sandbox ?? '').split(/\s+/).filter(Boolean);
      expect(sandboxTokens, 'iframe sandbox 应含 allow-scripts').toContain('allow-scripts');
      expect(sandboxTokens, 'iframe sandbox 应含 allow-same-origin（应用 localStorage）').toContain('allow-same-origin');
      expect(sandboxTokens, 'iframe sandbox 应含 allow-forms').toContain('allow-forms');
      expect(sandboxTokens.some((token) => token.startsWith('allow-top-navigation')), 'iframe 不得允许顶层导航').toBe(
        false,
      );
      expect(sandboxTokens.some((token) => token.startsWith('allow-popups')), 'iframe 不得允许弹窗').toBe(false);
      expect((attrs.referrerPolicy ?? '').toLowerCase(), 'iframe referrerPolicy 应为 no-referrer').toBe('no-referrer');
      expect(attrs.allow ?? '', 'iframe 不应额外授予浏览器权限（allow）').toBe('');
      await expect(page.locator('iframe[data-testid="preview-frame"]')).toHaveAttribute('title', '模板体验预览');

      // 与后端预览 VO 一致（RUNNING、同端口同源）
      const apiPreview = await getTemplatePreview(userA.token, templateId, false);
      expect(apiPreview.status).toBe('RUNNING');
      expect(apiPreview.port).toBe(iframePort);
      expect(new URL(apiPreview.url as string).origin).toBe(iframeUrl.origin);

      // 新窗口链接：仅 RUNNING 可用；target=_blank、rel=noopener noreferrer、href=预览 URL 且无 token
      const newWindow = page.getByTestId('template-experience-new-window');
      await expect(newWindow).toBeVisible();
      await expect(newWindow).toHaveAttribute('target', '_blank');
      await expect(newWindow).toHaveAttribute('href', iframeSrc);
      const rel = (await newWindow.getAttribute('rel')) ?? '';
      expect(rel, '新窗口链接 rel 应含 noopener').toContain('noopener');
      expect(rel, '新窗口链接 rel 应含 noreferrer').toContain('noreferrer');
      expect(await newWindow.getAttribute('aria-disabled')).toBeNull();
      expect(iframeSrc).not.toContain('satoken');

      // ---- 真实交互试玩：iframe 内 2048 棋盘（注入确定性棋盘后真实按键合并）----
      const frame = templateExperienceFrame(page);
      await waitForPreviewApp(page, 'board', 180_000);
      await injectGameState(frame, { board: board([2, 2, 0, 0]), score: 0, best: 0 });
      await pressKey(page, frame, 'ArrowLeft');
      // [2,2,0,0] 左移合并为 [4,0,0,0]，随后新块可能落在第一行任意空位（如 [4,2,0,0]）；
      // 只断言合并块 [0][0]===4，辅以方块数=2、score=4、localStorage 存档断言，避免对随机新块位置过严。
      const mergedBoard = await waitForBoard(
        frame,
        (value) => value[0]?.[0] === 4,
        '模板预览 iframe 内左移应合并 2+2→4（首行首格为 4）',
        20_000,
      );
      expect(tileCount(mergedBoard), '合并后应为 2 个方块（合并块 + 新生成块）').toBe(2);
      await waitForScore(frame, 4);
      expect((await readStoredGameState(frame))?.score, '试玩状态应写入预览源 localStorage').toBe(4);

      // ---- 预览源隔离：localStorage 无 satoken、cookie 无 satoken、无平台 token ----
      const previewEnv = await frame.locator('[data-testid="app-root"]').evaluate(() => ({
        origin: window.location.origin,
        keys: Object.keys(window.localStorage),
        values: Object.values(window.localStorage).join('\n'),
        cookie: document.cookie,
      }));
      expect(previewEnv.origin, 'iframe 实际 origin 应与 src 一致').toBe(iframeUrl.origin);
      expect(previewEnv.keys, '预览源 localStorage 应含应用键').toContain(GAME_STORAGE_KEY);
      expect(previewEnv.keys, '预览源 localStorage 不得含 satoken').not.toContain('satoken');
      expect(previewEnv.cookie, '预览源 document.cookie 不得含 satoken（Cookie 按 host 共享）').not.toMatch(/satoken/i);
      expect(previewEnv.values, '预览源 localStorage 不得出现平台 token 值').not.toContain(platformToken);

      await saveScreenshot(page, '07-template-experience-running');
      expectNoErrors(errors, { label: '模板体验页（RUNNING+交互）' });
    } finally {
      errors.dispose();
    }
  });

  test('F6/S4 体验不产生应用数据；模板预览容器规格/标签/挂载/资源/端口；预览端口不与应用预览端口冲突；快照只读', async ({
    page,
  }) => {
    test.setTimeout(600_000);
    const errors = attachErrorCollector(page);
    try {
      const appsBefore = await listApps(userA.token);
      const userDir = path.join(artifacts.workspaceRoot, userA.userId);
      const userDirsBefore = listUserAppDirs(userDir);
      const sourceVersionsBefore = await listVersions(userA.token, sourceAppId);
      const sourceMessagesBefore = await listMessages(userA.token, sourceAppId);

      await loginViaUi(page, userA.username, userA.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperienceRunning(page, { timeoutMs: 300_000 });
      const frame = templateExperienceFrame(page);
      await frame.getByTestId('board').waitFor({ state: 'visible', timeout: 120_000 });
      // 真实试玩一步（按键），再确认不产生任何应用数据
      await pressKey(page, frame, 'ArrowLeft');
      await page.waitForTimeout(1500);

      // ---- 体验不产生应用数据（F6）----------------------------------------
      const appsAfter = await listApps(userA.token);
      expect(appsAfter.map((item) => item.id).sort(), '体验前后最近应用列表应完全一致').toEqual(
        appsBefore.map((item) => item.id).sort(),
      );
      expect(listUserAppDirs(userDir), '体验不得在 {workspace}/{userId}/ 下创建应用工作区目录').toEqual(userDirsBefore);
      expect((await listVersions(userA.token, sourceAppId)).length, '体验不得产生版本记录').toBe(
        sourceVersionsBefore.length,
      );
      expect((await listMessages(userA.token, sourceAppId)).length, '体验不得产生消息记录').toBe(
        sourceMessagesBefore.length,
      );

      // ---- 只有一个模板预览容器（F7 前置/幂等）----------------------------
      expect(templatePreviewContainers(templateId), '同一模板只应有 1 个模板预览容器').toEqual([
        `hh-tpl-${templateId}`,
      ]);
      expect(appContainers(templateId), '模板预览不得使用 hh-app-* 应用容器命名/标签').toEqual([]);
      const info = inspectExpectedTemplateContainer();
      expect(info.State?.Running, '模板预览容器应为 running').toBe(true);

      // ---- 容器标签 --------------------------------------------------------
      const labels = info.Config?.Labels ?? {};
      expect(labels['hh.app.managed']).toBe('true');
      expect(labels['hh.app.kind'], '模板预览容器 kind 标签').toBe('template-preview');
      expect(labels['hh.app.id']).toBe(templateId);
      expect(labels['hh.app.user'], '模板预览容器 owner 标签').toBe(userA.userId);

      // ---- 挂载：仅模板预览工作区 output + 模板专属 node_modules 卷；无 docker.sock/宿主敏感目录 ----
      const mounts = info.Mounts ?? info.HostConfig?.Mounts ?? [];
      const mountSummaries = mounts.map(
        (mount) => `${mount.Type}:${mount.Source ?? mount.Name ?? ''}->${mount.Destination ?? ''}`,
      );
      const appMount = mounts.find((mount) => mount.Destination === '/app');
      expect(appMount?.Type, `/app 应为 bind 挂载（实际：${mountSummaries.join(' , ')}）`).toBe('bind');
      const appMountSource = normalizeForCompare(appMount?.Source ?? '');
      const expectedMountSuffix = `/_template_previews/${templateId}/output`;
      expect(
        appMountSource.endsWith(expectedMountSuffix),
        `/app 挂载源应为 _template_previews/${templateId}/output（实际 ${appMount?.Source}）`,
      ).toBe(true);
      expect(appMountSource, '模板预览不得挂载用户应用工作区').not.toContain(`/${userA.userId}/`);
      const volumeMount = mounts.find((mount) => mount.Destination === '/app/node_modules');
      expect(volumeMount?.Type, 'node_modules 应为命名卷').toBe('volume');
      expect(volumeMount?.Name, 'node_modules 卷名应为 hh-tpl-{templateId}-modules').toBe(
        `hh-tpl-${templateId}-modules`,
      );
      for (const mount of mounts) {
        expect(String(mount.Source ?? '') + String(mount.Name ?? ''), '不得挂载 docker.sock').not.toContain(
          'docker.sock',
        );
        expect(String(mount.Destination ?? ''), `意外挂载 ${mount.Destination}`).toMatch(/^\/app(\/node_modules)?$/);
      }

      // ---- 资源限制/非特权/网络模式 ---------------------------------------
      const hostConfig = info.HostConfig ?? {};
      const memoryMb = Math.round((hostConfig.Memory ?? 0) / (1024 * 1024));
      expect(memoryMb, '模板预览容器内存限制应与应用预览一致（2048MB）').toBe(2048);
      expect(hostConfig.NanoCpus ?? 0, 'CPU 限制应生效').toBeGreaterThan(0);
      expect(hostConfig.PidsLimit ?? 0, 'PID 限制应生效').toBeGreaterThan(0);
      expect(hostConfig.Privileged, '模板预览容器不得为 privileged').not.toBe(true);
      expect(String(hostConfig.NetworkMode ?? ''), '不得使用 host 网络').not.toBe('host');

      // ---- 端口：仅 127.0.0.1:{port}→5173/tcp，端口在 20000-20999，且不在应用预览端口集合内 ----
      const portBindings = hostConfig.PortBindings ?? info.NetworkSettings?.Ports ?? {};
      const flatBindings = Object.entries(portBindings).flatMap(([key, value]) =>
        (value ?? [])
          .filter(Boolean)
          .map((binding) => ({ key, hostIp: binding.HostIp ?? '', hostPort: binding.HostPort ?? '' })),
      );
      expect(flatBindings.length, '模板预览容器应仅暴露 1 个端口').toBe(1);
      const binding = flatBindings[0];
      expect(binding.key.startsWith('5173/tcp'), `容器端口应为 5173/tcp（实际 ${binding.key}）`).toBe(true);
      expect(binding.hostIp, '预览端口只能绑定 127.0.0.1').toBe('127.0.0.1');
      const templatePort = Number(binding.hostPort);
      expect(templatePort).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
      expect(templatePort).toBeLessThanOrEqual(PREVIEW_PORT_MAX);

      const apiPreview = await getTemplatePreview(userA.token, templateId, false);
      expect(apiPreview.status).toBe('RUNNING');
      expect(apiPreview.port, '运行中预览 VO 端口应与容器端口绑定一致').toBe(templatePort);

      // 端口不与应用预览端口冲突（S4）：对比当前用户所有应用的 previewUrl 端口 + 来源应用创建时端口
      const appPreviewPorts = appsAfter
        .map((app) => previewPortOfUrl(app.previewUrl))
        .filter((port): port is number => port !== null);
      expect(
        appPreviewPorts.length,
        `应至少能采集到来源应用的预览端口用于对比（apps=${JSON.stringify(appsAfter.map((app) => ({ id: app.id, previewUrl: app.previewUrl, previewStatus: app.previewStatus })))}）`,
      ).toBeGreaterThan(0);
      expect(appPreviewPorts, '模板预览端口不得出现在应用预览端口集合内').not.toContain(templatePort);
      expect(sourcePreviewPort, '来源应用预览端口应已采集').not.toBeNull();
      expect(templatePort, '模板预览端口不得等于来源应用预览端口').not.toBe(sourcePreviewPort);

      // ---- 模板快照只读：体验/续期后哈希不变；预览工作区独立存在 ----
      expect(sha256File(artifacts.snapshotFile), '体验不得修改模板快照（sha256 不变）').toBe(snapshotHash);
      expect(fs.existsSync(artifacts.previewOutput), '模板预览工作区 output 应存在').toBe(true);
      expect(fs.existsSync(artifacts.previewDir), '模板预览目录应独立于用户工作区').toBe(true);

      // ---- 预览接口不复用缓存（设计 §6.3）：Cache-Control: no-store；URL 无 token ----
      const rawPreview = await rawRequest('GET', `/app-templates/${templateId}/preview?refresh=false`, {
        token: userA.token,
      });
      expect(rawPreview.status, '模板预览接口应 HTTP 200').toBe(200);
      expect(
        (rawPreview.headers.get('cache-control') ?? '').toLowerCase(),
        '模板预览接口必须返回 Cache-Control: no-store',
      ).toContain('no-store');
      const rawEnvelope = rawPreview.json as { code?: string; data?: { status?: string; url?: string } } | null;
      expect(rawEnvelope?.code).toBe('0');
      expect(rawEnvelope?.data?.status).toBe('RUNNING');
      expect(String(rawEnvelope?.data?.url ?? ''), '预览接口返回的 URL 不得携带 satoken').not.toContain('satoken');

      expectNoErrors(errors, { label: '体验数据隔离/容器规格' });
    } finally {
      errors.dispose();
    }
  });

  test('F4/F5 「使用此模板」→ 创建独立应用并跳转 /console/apps/{appId}；工作台显示问候语「需要为你来做点什么！」；独立工作区/v0/容器/端口', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const errors = attachErrorCollector(page);
    try {
      const appsBefore = await listApps(userA.token);
      // 允许 worker 重启/冷启动：先 ensure 到 RUNNING（已 RUNNING 时仅健康探测+续期），再记录基线端口。
      const templatePreviewBefore = await waitForTemplatePreviewRunning(userA.token, templateId, {
        timeoutMs: 300_000,
      });
      expect(templatePreviewBefore.status).toBe('RUNNING');

      await loginViaUi(page, userA.username, userA.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperienceRunning(page, { timeoutMs: 240_000 });

      const useButton = page.getByTestId('template-experience-use');
      await expect(useButton).toBeVisible();
      await expect(useButton).toBeEnabled();
      await expect(useButton).toContainText('使用此模板');

      // 点击「使用此模板」：创建走既有 POST /apps { templateId }（不传 prompt/name），成功后跳工作台
      await useButton.click();
      await expect
        .poll(
          () => {
            try {
              const pathname = new URL(page.url()).pathname;
              const match = /^\/console\/apps\/([^/]+)\/?$/.exec(pathname);
              return match?.[1] ? decodeURIComponent(match[1]) : null;
            } catch {
              return null;
            }
          },
          {
            timeout: 520_000,
            intervals: [500, 1000, 2000],
            message: '点击「使用此模板」后应跳转 /console/apps/{newAppId}（最长等待 520s，覆盖后端同步创建）',
          },
        )
        .not.toBeNull();
      const newAppId = decodeURIComponent(new URL(page.url()).pathname.split('/').filter(Boolean).pop() as string);
      createdAppIds.push(newAppId);
      expect(newAppId, '新应用 appId 不得与来源应用相同').not.toBe(sourceAppId);

      // 工作台：标题=未命名应用（不传 name）、v0、问候语
      await page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: 120_000 });
      await expect(page.getByTestId('app-header-name')).toContainText('未命名应用');
      await expect(page.getByTestId('active-version-badge')).toContainText('0');
      await waitForAgentMessage(page, GREETING, 60_000);
      await saveScreenshot(page, '07-template-use-workbench');

      // API 复核：独立应用、模板来源、独立 v0（summary=应用模板：<模板名>）、问候消息、独立工作区/容器/端口
      const appsAfter = await listApps(userA.token);
      const idsAfter = appsAfter.map((item) => item.id);
      expect(idsAfter, '「使用此模板」后最近应用应新增 1 个独立应用').toContain(newAppId);
      expect(idsAfter.length, '应用数量应恰好 +1（仅「使用此模板」写入应用数据）').toBe(appsBefore.length + 1);

      const newApp = await getApp(userA.token, newAppId);
      expect(newApp.template, '新应用应记录模板来源 templateId').toBe(templateId);
      expect(newApp.templateName).toBe(TEMPLATE_NAME);
      const versions = await listVersions(userA.token, newAppId);
      expect(versions.length, '新应用应只有独立 v0（体验/使用不产生 run）').toBe(1);
      expect(versions[0]?.versionNo).toBe(0);
      expect(versions[0]?.summary ?? '', 'v0 summary 应为「应用模板：<模板名>」').toContain(
        `应用模板：${TEMPLATE_NAME}`,
      );
      const messages = await listMessages(userA.token, newAppId);
      expect(messages.length, '无文字使用模板应只写入一条问候消息').toBe(1);
      expect(String(messages[0]?.content ?? ''), '问候消息内容').toContain(GREETING);

      // 独立工作区：模板快照还原到 {workspace}/{userId}/{newAppId}/output（含 2048 工程文件）
      const outputDir = resolveAppOutputDir(userA.userId, newAppId);
      expect(fs.existsSync(path.join(outputDir, 'package.json')), '新应用工作区应含 package.json').toBe(true);
      expect(fs.existsSync(path.join(outputDir, 'src', 'App.tsx')), '新应用工作区应含 src/App.tsx').toBe(true);
      expect(outputDir, '新应用工作区应独立于来源应用').not.toBe(
        resolveAppOutputDir(userA.userId, sourceAppId),
      );

      // 独立容器/端口；模板预览不受影响
      const appContainerName = `hh-app-${newAppId}`;
      await expect
        .poll(() => containerRunning(appContainerName), { timeout: 60_000, message: `新应用容器 ${appContainerName} 应运行中` })
        .toBe(true);
      const appPreview = await waitForPreviewRunning(userA.token, newAppId, { timeoutMs: 120_000 });
      expect(appPreview.port, '新应用应获得独立预览端口').not.toBe(templatePreviewBefore.port);
      expect(appPreview.port as number).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
      expect(appPreview.port as number).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
      const templatePreviewAfter = await getTemplatePreview(userA.token, templateId, false);
      expect(templatePreviewAfter.status, '使用模板不停止/不影响模板预览').toBe('RUNNING');
      expect(templatePreviewAfter.port).toBe(templatePreviewBefore.port);
      expect(sha256File(artifacts.snapshotFile), '使用模板只读快照，不得修改').toBe(snapshotHash);
      expect(templatePreviewContainers(templateId)).toEqual([`hh-tpl-${templateId}`]);

      expectNoErrors(errors, { label: '使用此模板→工作台' });
    } finally {
      errors.dispose();
    }
  });

  test('F7/C1/C2 10 个 BrowserContext 并发打开同一模板体验页 → 仅 1 个预览容器、同 port/src、10 个 iframe 均可交互且不产生应用数据', async ({
    browser,
  }) => {
    test.setTimeout(900_000);
    // 先经 API 确保预览已预热（首次 npm ci 慢，避免 10 个页面同时冷启动放大抖动）
    const warm = await waitForTemplatePreviewRunning(userA.token, templateId, { timeoutMs: 420_000 });
    expect(warm.status).toBe('RUNNING');
    expect(warm.port).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
    expect(warm.port).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
    const appsBefore = await listApps(userA.token);
    const containersBefore = templatePreviewContainers(templateId);
    expect(containersBefore, '并发前模板预览容器应已存在且唯一').toEqual([`hh-tpl-${templateId}`]);

    const contexts: BrowserContext[] = [];
    const collectors: ErrorCollector[] = [];
    try {
      const storageState = storageStateForToken(userA.token);
      for (let index = 0; index < 10; index += 1) {
        contexts.push(
          await browser.newContext({
            storageState,
            locale: 'zh-CN',
            viewport: { width: 1280, height: 800 },
          }),
        );
      }
      const results = await Promise.all(
        contexts.map(async (context, index) => {
          const page = await context.newPage();
          const errors = attachErrorCollector(page);
          collectors.push(errors);
          await openTemplateExperience(page, templateId);
          await waitForTemplateExperienceRunning(page, { timeoutMs: 300_000, readyTimeoutMs: 120_000 });
          const attrs = await readPreviewIframeAttrs(page);
          const frame = templateExperienceFrame(page);
          await frame.getByTestId('board').waitFor({ state: 'visible', timeout: 120_000 });
          await expect
            .poll(() => readTileCount(frame), {
              timeout: 30_000,
              intervals: [150, 300, 500],
              message: `并发客户端#${index + 1} 的 iframe 内应渲染 2048 棋盘方块`,
            })
            .toBeGreaterThanOrEqual(2);
          const tiles = await readTileCount(frame);
          const src = attrs.src;
          console.log(`[07] 并发客户端#${index + 1}: src=${src} tiles=${tiles}`);
          return { index, src, tiles, errors };
        }),
      );

      // 1) 10 个客户端全部 RUNNING、iframe 可交互
      const srcs = results.map((item) => item.src ?? '');
      expect(srcs.every((src) => src.startsWith('http://')), '10 个客户端都应渲染 preview-frame iframe').toBe(true);
      expect(
        results.every((item) => item.tiles >= 2),
        `10 个客户端 iframe 内都应渲染 2048 棋盘（≥2 块）；实际 tiles=${results.map((item) => item.tiles).join(',')}`,
      ).toBe(true);

      // 2) 同一 port/src（共享同一预览实例）
      const ports = new Set(srcs.map((src) => new URL(src).port));
      const origins = new Set(srcs.map((src) => new URL(src).origin));
      expect(ports.size, `10 个客户端应访问同一预览端口；实际端口=${[...ports].join(',')}`).toBe(1);
      expect(origins.size, '10 个客户端应访问同一预览 origin').toBe(1);
      expect([...ports][0], '并发 iframe 端口应与预热预览端口一致').toBe(String(warm.port));
      expect([...origins][0], '并发 iframe 源应与后端预览 VO 一致').toBe(new URL(warm.url as string).origin);

      // 3) 容器数量 = 1，且与并发前为同一容器、运行中
      await expect
        .poll(() => templatePreviewContainers(templateId).length, {
          timeout: 30_000,
          message: '10 客户端并发后模板预览容器数量必须仍为 1',
        })
        .toBe(1);
      const containersAfter = templatePreviewContainers(templateId);
      expect(containersAfter).toEqual([`hh-tpl-${templateId}`]);
      expect(containersAfter).toEqual(containersBefore);
      const info = inspectExpectedTemplateContainer();
      expect(info.State?.Running, '并发后模板预览容器应仍运行中').toBe(true);
      const labels = info.Config?.Labels ?? {};
      expect(labels['hh.app.kind']).toBe('template-preview');
      expect(labels['hh.app.id']).toBe(templateId);
      // 共享 dev server 的端口绑定仍只有 1 个
      const portBindings = info.HostConfig?.PortBindings ?? info.NetworkSettings?.Ports ?? {};
      const bindings = Object.entries(portBindings).flatMap(([key, value]) =>
        (value ?? []).filter(Boolean).map((binding) => `${binding?.HostIp}:${binding?.HostPort}->${key}`),
      );
      expect(bindings, '并发后仍只应有 1 个预览端口绑定').toEqual([`127.0.0.1:${warm.port}->5173/tcp`]);

      // 4) 并发体验不产生应用数据；模板快照不被修改
      const appsAfter = await listApps(userA.token);
      expect(appsAfter.map((item) => item.id).sort(), '10 个客户端体验不得产生应用记录').toEqual(
        appsBefore.map((item) => item.id).sort(),
      );
      expect(sha256File(artifacts.snapshotFile), '并发体验不得修改模板快照').toBe(snapshotHash);

      // 5) 10 个客户端页面无平台 console 错误/致命预览 JS 错误
      for (const item of results) {
        expectNoErrors(item.errors, { label: `并发客户端#${item.index + 1}` });
      }
      await saveScreenshot(contexts[0].pages()[0], '07-template-concurrency-10');
    } finally {
      for (const context of contexts) {
        await context.close().catch(() => undefined);
      }
      for (const collector of collectors) {
        try {
          collector.dispose();
        } catch {
          // ignore
        }
      }
    }
  });

  test('S1/S5 权限与安全：用户 B 访问 A 的模板详情/预览/体验页 → A020011「模板不存在或无权访问」+ 返回链接、无 iframe/无新容器；未登录 401；模板快照/缩略图完整可用', async ({
    page,
  }) => {
    test.setTimeout(600_000);
    const errors = attachErrorCollector(page);
    try {
      // ---- 前置基线 --------------------------------------------------------
      // 先 ensure 到 RUNNING（允许 worker 重启/冷启动），再记录容器与端口基线
      const templatePreviewBefore = await waitForTemplatePreviewRunning(userA.token, templateId, {
        timeoutMs: 300_000,
      });
      expect(templatePreviewBefore.status).toBe('RUNNING');
      const containersBefore = templatePreviewContainers(templateId);
      expect(containersBefore).toEqual([`hh-tpl-${templateId}`]);
      const appsBBefore = await listApps(userB.token);
      expect(appsBBefore.length, '用户 B 初始应无应用').toBe(0);

      // ---- API：B 访问 A 的模板详情 / ensure / 只读视图 / 用模板创建 全部拒绝 ----
      const detailErr = await captureApiError(getAppTemplate(userB.token, templateId));
      expect(detailErr.code, 'B 访问 A 的模板详情应返回 A020011').toBe('A020011');
      const ensureErr = await captureApiError(getTemplatePreview(userB.token, templateId, true));
      expect(ensureErr.code, 'B ensure A 的模板预览应返回 A020011').toBe('A020011');
      const viewErr = await captureApiError(getTemplatePreview(userB.token, templateId, false));
      expect(viewErr.code, 'B 读取 A 的模板预览（refresh=false）应返回 A020011').toBe('A020011');
      const createErr = await captureApiError(createApp(userB.token, { templateId }));
      expect(createErr.code, 'B 使用 A 的模板创建应用应返回 A020011').toBe('A020011');

      // 拒绝后无副作用：B 仍无应用、A 的容器不变、B 未产生容器/端口
      expect((await listApps(userB.token)).length, 'B 越权创建失败后不应残留应用').toBe(0);
      expect(templatePreviewContainers(templateId), 'B 越权访问后 A 的模板预览容器应仍为 1 个且同名').toEqual([
        `hh-tpl-${templateId}`,
      ]);
      // 不存在的模板 ID：A 访问也统一 A020011（不区分不存在/非本人），且不产生容器
      const fakeTemplateId = `9${Date.now()}${Math.floor(Math.random() * 1000)}`;
      const fakeErr = await captureApiError(getTemplatePreview(userA.token, fakeTemplateId, true));
      expect(fakeErr.code, '不存在的模板应统一返回 A020011').toBe('A020011');
      expect(templatePreviewContainers(fakeTemplateId), '不存在的模板不得创建预览容器').toEqual([]);

      // ---- 未登录访问模板接口 → HTTP 401 ----
      for (const endpoint of [
        '/app-templates',
        `/app-templates/${templateId}`,
        `/app-templates/${templateId}/preview`,
        `/app-templates/${templateId}/preview?refresh=false`,
      ]) {
        const unauth = await rawRequest('GET', endpoint);
        expect(unauth.status, `未登录访问 ${endpoint} 应返回 HTTP 401`).toBe(401);
        const code = (unauth.json as { code?: string } | null)?.code;
        expect(code, `未登录访问 ${endpoint} 应返回 A000401`).toBe('A000401');
      }

      // ---- UI：B 登录后打开 A 的体验页 → notFound 错误卡，无 iframe/重试/使用/新窗口/就绪提示 ----
      await loginViaUi(page, userB.username, userB.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperiencePhase(page, 'notFound', 120_000);

      const errorCard = page.getByTestId('template-experience-error');
      await expect(errorCard).toBeVisible();
      await expect(errorCard).toHaveAttribute('data-error-kind', 'notFound');
      await expect(page.getByTestId('template-error-title')).toHaveText('模板不存在或无权访问');
      await expect(page.getByTestId('template-error-desc')).not.toBeEmpty();
      const cardText = (await errorCard.innerText()).replace(/\s+/g, ' ');
      expect(cardText, '错误卡应给出返回入口').toContain('返回应用模板');
      expect(cardText, 'B 的错误卡不得泄露 A 的模板名/来源应用名').not.toContain(TEMPLATE_NAME);
      expect(cardText, 'B 的错误卡不得泄露 A 的模板名/来源应用名').not.toContain(SOURCE_APP_NAME);
      expect(cardText, '错误卡不得泄露宿主路径/预览目录').not.toMatch(/[A-Za-z]:[\\/]|orca[\\/]|_template_previews|_templates/);
      expect((await page.getByTestId('template-experience-title').innerText()).trim()).not.toContain(TEMPLATE_NAME);

      // 无 iframe / 无遮罩 / 无重试 / 无使用/新窗口按钮
      await expect(page.locator('iframe[data-testid="preview-frame"]')).toHaveCount(0);
      await expect(page.getByTestId('preview-overlay')).toHaveCount(0);
      await expect(page.getByTestId('preview-retry-button')).toHaveCount(0);
      await expect(page.getByTestId('template-experience-use')).toHaveCount(0);
      await expect(page.getByTestId('template-experience-new-window')).toHaveCount(0);
      await expect(page.getByTestId('template-experience-ready')).toHaveCount(0);

      // 返回链接：头部返回（唯一）+ 错误卡内「返回应用模板」→ /console/apps#app-templates
      await expect(page.getByTestId('template-experience-back')).toHaveCount(1);
      await expect(page.getByTestId('template-experience-back')).toHaveAttribute('href', BACK_HREF);
      await expect(page.getByTestId('template-error-back')).toHaveAttribute('href', BACK_HREF);
      await saveScreenshot(page, '07-template-not-found');

      // 点击错误卡返回 → 首页模板栏目锚点可达
      await page.getByTestId('template-error-back').click();
      await expect(page).toHaveURL(/\/console\/apps(?:#app-templates)?/, { timeout: TIMEOUTS.uiMs });
      await page.getByTestId('app-home').waitFor({ state: 'visible', timeout: TIMEOUTS.uiMs });
      await expect(page.locator('#app-templates')).toHaveCount(1);

      // ---- 越权访问不影响 A：无新容器、预览仍 RUNNING、B 仍无应用 ----
      expect(templatePreviewContainers(templateId), 'B 越权 UI 访问后容器数量仍为 1').toEqual([
        `hh-tpl-${templateId}`,
      ]);
      const templatePreviewAfter = await getTemplatePreview(userA.token, templateId, false);
      expect(templatePreviewAfter.status).toBe('RUNNING');
      expect(templatePreviewAfter.port).toBe(templatePreviewBefore.port);
      expect((await listApps(userB.token)).length).toBe(0);

      // ---- 模板快照/缩略图在体验/B 越权访问后仍存在且可用 ----
      expect(fs.existsSync(artifacts.snapshotFile), '模板快照应仍存在').toBe(true);
      expect(fs.existsSync(artifacts.thumbnailFile), '模板缩略图应仍存在').toBe(true);
      expect(sha256File(artifacts.snapshotFile), '模板快照哈希不应变化').toBe(snapshotHash);
      expect(sha256File(artifacts.thumbnailFile), '模板缩略图哈希不应变化').toBe(thumbnailHash);
      const thumbA = await fetchTemplateThumbnail(userA.token, templateId);
      expect(thumbA.status, 'A 读取模板缩略图应 200').toBe(200);
      expect(thumbA.contentType, '缩略图 content-type 应为 image/png').toContain('image/png');
      expect(thumbA.isPng, '缩略图应为合法 PNG（magic 校验）').toBe(true);
      expect(thumbA.bytes, '缩略图应非空').toBeGreaterThan(0);
      // B 读取 A 的缩略图应被拒绝（不返回 PNG 内容）
      const thumbB = await rawRequest('GET', `/app-templates/${templateId}/thumbnail`, { token: userB.token });
      const thumbBJson = thumbB.json as { code?: string } | null;
      const thumbBRejected = thumbB.status >= 400 || Boolean(thumbBJson && typeof thumbBJson.code === 'string' && thumbBJson.code !== '0');
      expect(thumbBRejected, `B 读取 A 的缩略图应被拒绝（status=${thumbB.status} body=${thumbB.text.slice(0, 120)}）`).toBe(true);
      expect(thumbB.headers.get('content-type') ?? '', 'B 不应拿到 image/png').not.toContain('image/png');

      expectNoErrors(errors, { label: 'B 越权体验页（A020011 错误卡）' });
    } finally {
      errors.dispose();
    }
  });

  test('运行时错误恢复：docker stop hh-tpl-* → 续期瞬态 ERROR →「模板预览暂不可用」+「重试」→ 恢复同一端口/同容器', async ({
    page,
  }) => {
    test.setTimeout(600_000);
    const errors = attachErrorCollector(page);
    const containerName = `hh-tpl-${templateId}`;
    try {
      await loginViaUi(page, userA.username, userA.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperienceRunning(page, { timeoutMs: 240_000 });

      const attrsBefore = await readPreviewIframeAttrs(page);
      expect(attrsBefore.src, 'RUNNING 后应有预览 iframe').toBeTruthy();
      const srcBefore = attrsBefore.src as string;
      const portBefore = Number(new URL(srcBefore).port);
      expect(containerRunning(containerName), '预览容器应运行中').toBe(true);

      // 1) 外部停止模板预览容器（模拟容器异常退出/被外部停止；状态行仍为 RUNNING）
      const stopped = stopContainer(containerName);
      expect(stopped.ok, `docker stop ${containerName} 失败：${stopped.stderr.slice(0, 300)}`).toBe(true);
      await expect
        .poll(() => containerRunning(containerName), { timeout: 30_000, message: 'docker stop 后容器应停止' })
        .toBe(false);

      // 2) API：refresh=false 应返回瞬态 ERROR（B020001，健康检查失败），端口保持
      const transient = await getTemplatePreview(userA.token, templateId, false);
      expect(transient.status, '容器被外部停止后 refresh=false 应返回瞬态 ERROR').toBe('ERROR');
      expect(transient.errorCode, '瞬态错误码应为 B020001').toBe('B020001');
      expect(transient.port, '瞬态错误下端口保持').toBe(portBefore);
      expect(String(transient.lastError ?? ''), '瞬态错误应给出可读健康检查失败原因').toMatch(/健康检查失败|请点击重试|重试/);
      console.log(`[07] docker stop 后瞬态错误：status=${transient.status} code=${transient.errorCode} lastError=${transient.lastError}`);

      // 3) 体验页续期（每 60s）→ ERROR；先通过 visibilitychange 唤醒立即续期（设计 §7.4 步骤 6），
      //    若未触发则回退等待自然 60s 续期（最多约 75s）。
      await page.evaluate(() => {
        document.dispatchEvent(new Event('visibilitychange'));
      });
      try {
        await waitForTemplateExperiencePhase(page, 'error', 20_000);
      } catch {
        await waitForTemplateExperiencePhase(page, 'error', 75_000);
      }

      const overlay = page.getByTestId('preview-overlay');
      await expect(overlay).toBeVisible();
      await expect(overlay).toHaveAttribute('data-status', 'ERROR');
      await expect(overlay).toContainText('模板预览暂不可用');
      await expect(overlay).toContainText(/健康检查失败|请点击重试|重试/);
      await expect(page.locator('iframe[data-testid="preview-frame"]'), 'ERROR 态不应渲染 iframe').toHaveCount(0);
      await expect(page.getByTestId('template-experience-ready')).toHaveCount(0);
      const retryButton = page.getByTestId('preview-retry-button');
      await expect(retryButton).toBeVisible();
      await expect(retryButton).toContainText('重试');
      await expect(retryButton).toBeEnabled();
      await saveScreenshot(page, '07-template-runtime-error');

      // 4) 点击「重试」→ ensure 自愈（同端口重启容器）→ RUNNING / 就绪 / iframe 同 src
      await retryButton.click();
      await waitForTemplateExperienceRunning(page, { timeoutMs: 180_000, readyTimeoutMs: 120_000 });
      await expect(page.getByTestId('template-experience-page')).toHaveAttribute('data-phase', 'running');

      const attrsAfter = await readPreviewIframeAttrs(page);
      expect(attrsAfter.src, '恢复后 iframe src 应与停止前完全一致（同一端口/同一 origin）').toBe(srcBefore);
      expect(Number(new URL(attrsAfter.src as string).port), '恢复后端口应保持不变').toBe(portBefore);
      await expect
        .poll(() => containerRunning(containerName), { timeout: 60_000, message: '重试后同一预览容器应恢复运行' })
        .toBe(true);
      expect(templatePreviewContainers(templateId), '重试不应创建第二个容器').toEqual([containerName]);
      const recovered = await getTemplatePreview(userA.token, templateId, false);
      expect(recovered.status).toBe('RUNNING');
      expect(recovered.port).toBe(portBefore);
      // 恢复后 iframe 内应用可继续交互
      await waitForPreviewApp(page, 'board', 120_000);
      expectNoErrors(errors, {
        label: '运行时错误→重试恢复',
        // 容器被外部停止期间预览 iframe 可能产生连接类噪声（非致命）；平台页本身仍不允许 console 错误
        allowConsole: [/Failed to load resource.*(ERR_CONNECTION_REFUSED|net::ERR|WebSocket)/i, /WebSocket/i],
      });
    } finally {
      errors.dispose();
    }
  });

  test('模板快照缺失 → A020012 错误卡「模板暂不可用」（无 iframe/无重试/使用按钮禁用/不启动容器）；恢复快照后同端口重新可体验', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const errors = attachErrorCollector(page);
    const containerName = `hh-tpl-${templateId}`;
    const backupFile = `${artifacts.snapshotFile}.e2e-bak`;
    let moved = false;
    try {
      // 前置：体验页 RUNNING，记录当前端口，确保容器在运行
      await loginViaUi(page, userA.username, userA.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperienceRunning(page, { timeoutMs: 300_000 });
      const before = await getTemplatePreview(userA.token, templateId, false);
      expect(before.status).toBe('RUNNING');
      const portBefore = before.port as number;
      expect(portBefore).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
      expect(containerRunning(containerName)).toBe(true);

      // 1) 临时移走模板快照（可逆；finally/afterAll 恢复）
      fs.renameSync(artifacts.snapshotFile, backupFile);
      moved = true;
      expect(fs.existsSync(artifacts.snapshotFile), '快照应已被临时移走').toBe(false);

      // 2) 重新加载体验页 → 首屏 ensure 发现快照缺失 → ERROR/A020012 → unavailable 页面级错误卡
      await page.reload({ waitUntil: 'domcontentloaded' });
      await waitForTemplateExperiencePhase(page, 'unavailable', 180_000);

      const errorCard = page.getByTestId('template-experience-error');
      await expect(errorCard).toBeVisible();
      await expect(errorCard).toHaveAttribute('data-error-kind', 'unavailable');
      await expect(page.getByTestId('template-error-title')).toHaveText('模板暂不可用');
      await expect(page.getByTestId('template-error-desc')).toContainText('模板快照缺失或损坏');
      await expect(page.getByTestId('template-error-detail')).toContainText('模板暂不可用：模板快照缺失或已损坏');
      // 不可用态：不渲染 iframe/遮罩/重试/就绪提示；不显示「使用此模板」可点击（存在但禁用）；新窗口禁用
      await expect(page.locator('iframe[data-testid="preview-frame"]')).toHaveCount(0);
      await expect(page.getByTestId('preview-overlay')).toHaveCount(0);
      await expect(page.getByTestId('preview-retry-button')).toHaveCount(0);
      await expect(page.getByTestId('template-experience-ready')).toHaveCount(0);
      await expect(page.getByTestId('template-experience-use')).toBeVisible();
      await expect(page.getByTestId('template-experience-use')).toBeDisabled();
      const newWindow = page.getByTestId('template-experience-new-window');
      if ((await newWindow.count()) > 0) {
        await expect(newWindow).toHaveAttribute('aria-disabled', 'true');
      }
      await expect(page.getByTestId('template-error-back')).toHaveAttribute('href', BACK_HREF);
      await expect(page.getByTestId('template-experience-back')).toHaveAttribute('href', BACK_HREF);
      const cardText = (await errorCard.innerText()).replace(/\s+/g, ' ');
      expect(cardText, 'A020012 错误卡不得泄露宿主路径/内部目录').not.toMatch(
        /[A-Za-z]:[\\/]|orca[\\/]|_template_previews|_templates|node_modules/,
      );
      await saveScreenshot(page, '07-template-unavailable-a020012');

      // 3) API：refresh=false / refresh=true 都应返回 ERROR/A020012（端口保留），且不启动/保留运行中容器
      const view = await getTemplatePreview(userA.token, templateId, false);
      expect(view.status).toBe('ERROR');
      expect(view.errorCode).toBe('A020012');
      expect(view.lastError).toContain('模板暂不可用');
      expect(view.port, 'A020012 时行仍保留端口').toBe(portBefore);
      const ensured = await getTemplatePreview(userA.token, templateId, true);
      expect(ensured.status).toBe('ERROR');
      expect(ensured.errorCode).toBe('A020012');
      await expect
        .poll(() => containerRunning(containerName), {
          timeout: 30_000,
          message: '快照缺失时不得持有运行中的模板预览容器',
        })
        .toBe(false);
      await expect
        .poll(() => templatePreviewContainers(templateId).length, { timeout: 30_000, message: '快照缺失时不应存在模板预览容器' })
        .toBe(0);

      // 4) 恢复快照（可逆）→ 再次访问 → ensure 重建容器并恢复同一端口；工作区/卷保留复用依赖
      fs.renameSync(backupFile, artifacts.snapshotFile);
      moved = false;
      expect(sha256File(artifacts.snapshotFile), '恢复后的快照内容应与原始一致').toBe(snapshotHash);

      await page.reload({ waitUntil: 'domcontentloaded' });
      await waitForTemplateExperienceRunning(page, { timeoutMs: 420_000, readyTimeoutMs: 120_000 });
      const recoveredAttrs = await readPreviewIframeAttrs(page);
      expect(recoveredAttrs.src, '恢复后 iframe src 应存在').toBeTruthy();
      expect(Number(new URL(recoveredAttrs.src as string).port), '恢复后应复用同一端口').toBe(portBefore);
      await waitForPreviewApp(page, 'board', 120_000);
      await expect
        .poll(() => containerRunning(containerName), { timeout: 60_000, message: '恢复快照后预览容器应重新运行' })
        .toBe(true);
      expect(templatePreviewContainers(templateId)).toEqual([containerName]);
      const recovered = await getTemplatePreview(userA.token, templateId, false);
      expect(recovered.status).toBe('RUNNING');
      expect(recovered.port).toBe(portBefore);
      await expect(page.getByTestId('template-experience-ready')).toBeVisible();
      await expect(page.getByTestId('template-experience-use')).toBeEnabled();
      await saveScreenshot(page, '07-template-unavailable-recovered');

      expectNoErrors(errors, { label: '模板不可用（A020012）→恢复快照' });
    } finally {
      if (moved && fs.existsSync(backupFile)) {
        try {
          if (!fs.existsSync(artifacts.snapshotFile)) {
            fs.renameSync(backupFile, artifacts.snapshotFile);
          } else {
            fs.rmSync(backupFile, { force: true });
          }
        } catch (error) {
          console.warn(`[07] finally 恢复模板快照失败（afterAll 再兜底）：${String(error)}`);
        }
      }
      errors.dispose();
    }
  });

  test('F10 删除来源应用后：模板仍可体验/使用，模板快照/缩略图保留，来源应用容器/工作区被清理', async ({
    page,
  }) => {
    test.setTimeout(900_000);
    const errors = attachErrorCollector(page);
    try {
      // ---- 前置基线：来源应用运行中、模板预览运行中、快照/缩略图存在 ----
      // 先 ensure 到 RUNNING（允许 worker 重启/冷启动），再记录稳定端口基线
      const warm = await waitForTemplatePreviewRunning(userA.token, templateId, { timeoutMs: 300_000 });
      const portBefore = warm.port as number;
      expect(portBefore).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
      expect(containerRunning(`hh-app-${sourceAppId}`), '前置：来源应用容器应运行中').toBe(true);
      expect(containerRunning(`hh-tpl-${templateId}`), '前置：模板预览容器应运行中').toBe(true);
      expect(fs.existsSync(artifacts.snapshotFile)).toBe(true);
      expect(fs.existsSync(artifacts.thumbnailFile)).toBe(true);

      // ---- 1) 删除来源应用（DELETE /apps/{sourceAppId}）-------------------
      await deleteApp(userA.token, sourceAppId);
      // 已删除：从 afterAll 清理列表移除，避免重复删除产生无意义告警
      const sourceIdx = createdAppIds.indexOf(sourceAppId);
      if (sourceIdx >= 0) createdAppIds.splice(sourceIdx, 1);
      await expect
        .poll(async () => (await listApps(userA.token)).some((app) => app.id === sourceAppId), {
          timeout: 60_000,
          message: '删除来源应用后最近应用列表不应再包含它',
        })
        .toBe(false);
      await expect
        .poll(() => appContainers(sourceAppId).length, {
          timeout: 60_000,
          message: '删除来源应用后其 hh-app-* 容器应被清理',
        })
        .toBe(0);
      expect(
        fs.existsSync(path.join(artifacts.workspaceRoot, userA.userId, sourceAppId)),
        '删除来源应用后其应用工作区目录应被清理',
      ).toBe(false);

      // ---- 2) 模板及模板产物保留；模板预览容器不受影响 ---------------------
      const templates = await listAppTemplates(userA.token);
      expect(templates.some((item) => item.id === templateId), '删除来源应用后模板列表仍应包含模板').toBe(true);
      const detail = await getAppTemplate(userA.token, templateId);
      expect(detail.name).toBe(TEMPLATE_NAME);
      expect(detail.sourceAppId).toBe(sourceAppId);
      expect(fs.existsSync(artifacts.snapshotFile), '删除来源应用后模板快照应保留').toBe(true);
      expect(fs.existsSync(artifacts.thumbnailFile), '删除来源应用后模板缩略图应保留').toBe(true);
      expect(sha256File(artifacts.snapshotFile), '删除来源应用后模板快照内容不变').toBe(snapshotHash);
      expect(sha256File(artifacts.thumbnailFile), '删除来源应用后模板缩略图内容不变').toBe(thumbnailHash);
      const thumb = await fetchTemplateThumbnail(userA.token, templateId);
      expect(thumb.status).toBe(200);
      expect(thumb.isPng, '删除来源应用后缩略图仍应为合法 PNG').toBe(true);
      expect(thumb.bytes).toBeGreaterThan(0);
      expect(containerRunning(`hh-tpl-${templateId}`), '删除来源应用不得停止模板预览容器').toBe(true);
      expect(templatePreviewContainers(templateId)).toEqual([`hh-tpl-${templateId}`]);
      const previewAfterDelete = await getTemplatePreview(userA.token, templateId, false);
      expect(previewAfterDelete.status).toBe('RUNNING');
      expect(previewAfterDelete.port).toBe(portBefore);

      // ---- 3) 模板仍可体验：打开体验页 → RUNNING → iframe 可交互（同端口）----
      await loginViaUi(page, userA.username, userA.password);
      await openTemplateExperience(page, templateId);
      await waitForTemplateExperienceRunning(page, { timeoutMs: 240_000 });
      const attrs = await readPreviewIframeAttrs(page);
      expect(Number(new URL(attrs.src as string).port), '删除来源应用后体验仍应使用原端口').toBe(portBefore);
      await waitForPreviewApp(page, 'board', 120_000);

      // ---- 4) 模板仍可使用：API 创建独立应用（无 prompt → 问候语；独立工作区/v0/容器/端口）----
      const created = await createApp(userA.token, { templateId });
      const newAppId = created.appId;
      createdAppIds.push(newAppId);
      expect(newAppId).not.toBe(sourceAppId);
      const newApp = await getApp(userA.token, newAppId);
      expect(newApp.template).toBe(templateId);
      expect(newApp.templateName).toBe(TEMPLATE_NAME);
      const newOutput = resolveAppOutputDir(userA.userId, newAppId);
      expect(fs.existsSync(path.join(newOutput, 'package.json'))).toBe(true);
      expect(fs.existsSync(path.join(newOutput, 'src', 'App.tsx'))).toBe(true);
      const versions = await listVersions(userA.token, newAppId);
      expect(versions.some((version) => version.versionNo === 0 && (version.summary ?? '').includes(`应用模板：${TEMPLATE_NAME}`))).toBe(true);
      const messages = await listMessages(userA.token, newAppId);
      expect(messages.some((message) => String(message.content ?? '').includes(GREETING)), '使用模板创建后应写入问候语').toBe(true);
      await expect
        .poll(() => containerRunning(`hh-app-${newAppId}`), { timeout: 60_000, message: `新应用容器 hh-app-${newAppId} 应运行中` })
        .toBe(true);
      const newPreview = await waitForPreviewRunning(userA.token, newAppId, { timeoutMs: 120_000 });
      expect(newPreview.port, '新应用端口应独立于模板预览端口').not.toBe(portBefore);
      expect(newPreview.port as number).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
      expect(newPreview.port as number).toBeLessThanOrEqual(PREVIEW_PORT_MAX);

      // 完成后：模板快照仍未被修改；模板预览仍唯一且不因创建新应用而停止
      expect(sha256File(artifacts.snapshotFile)).toBe(snapshotHash);
      expect(templatePreviewContainers(templateId)).toEqual([`hh-tpl-${templateId}`]);
      const previewFinal = await getTemplatePreview(userA.token, templateId, false);
      expect(previewFinal.status).toBe('RUNNING');
      expect(previewFinal.port).toBe(portBefore);

      expectNoErrors(errors, { label: '删除来源应用后模板体验/使用' });
    } finally {
      errors.dispose();
    }
  });

  test('F8/C3 并发使用模板：同一 owner 两个独立浏览器会话同时点击「使用此模板」→ 不同 appId、独立工作区/版本/容器/端口；模板与预览不受影响', async ({
    browser,
  }) => {
    test.setTimeout(900_000);
    // 第一阶段模板为 owner 私有（设计 P16/§8.3）：用同一 owner 的两个独立 BrowserContext（各自独立
    // localStorage 登录态/页面）并发点击「使用此模板」，验证并发创建互不干扰；跨用户共享模板属第三阶段。
    const contexts: BrowserContext[] = [];
    const collectors: ErrorCollector[] = [];
    try {
      const appsBefore = await listApps(userA.token);
      // 先 ensure 到 RUNNING（允许 worker 重启/冷启动），再记录模板预览端口基线
      const templateBefore = await waitForTemplatePreviewRunning(userA.token, templateId, {
        timeoutMs: 300_000,
      });
      expect(templateBefore.status).toBe('RUNNING');
      const templatePort = templateBefore.port as number;
      expect(templatePort).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
      expect(templatePort).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
      const snapshotHashBefore = sha256File(artifacts.snapshotFile);
      const storageState = storageStateForToken(userA.token);

      for (let index = 0; index < 2; index += 1) {
        contexts.push(
          await browser.newContext({ storageState, locale: 'zh-CN', viewport: { width: 1440, height: 900 } }),
        );
      }
      const pages = await Promise.all(contexts.map((context) => context.newPage()));
      pages.forEach((page) => collectors.push(attachErrorCollector(page)));

      // 1) 两个会话同时打开体验页 → 均 RUNNING
      await Promise.all(pages.map((page) => openTemplateExperience(page, templateId)));
      await Promise.all(
        pages.map((page) => waitForTemplateExperienceRunning(page, { timeoutMs: 240_000, readyTimeoutMs: 120_000 })),
      );
      console.log(
        `[07] 并发使用模板：两个会话 RUNNING；templatePort=${templatePort} containers=${JSON.stringify(templatePreviewContainers(templateId))}`,
      );

      // 2) 同时点击「使用此模板」→ 各自跳转自己的工作台
      await Promise.all(pages.map((page) => page.getByTestId('template-experience-use').click()));
      await Promise.all(
        pages.map((page) =>
          expect
            .poll(
              () => {
                try {
                  const match = /^\/console\/apps\/([^/]+)\/?$/.exec(new URL(page.url()).pathname);
                  return match?.[1] ? decodeURIComponent(match[1]) : null;
                } catch {
                  return null;
                }
              },
              {
                timeout: 520_000,
                intervals: [500, 1000, 2000],
                message: `会话 ${page.url()} 点击「使用此模板」后应跳转 /console/apps/{appId}`,
              },
            )
            .not.toBeNull(),
        ),
      );
      const appIds = pages.map((page) => decodeURIComponent(new URL(page.url()).pathname.split('/').filter(Boolean).pop() as string));
      const [appIdA, appIdB] = appIds as [string, string];
      createdAppIds.push(appIdA, appIdB);
      expect(appIdA, '两个并发会话必须得到不同 appId').not.toBe(appIdB);
      expect(appIdA, '并发创建的应用不得复用来源应用').not.toBe(sourceAppId);
      expect(appIdB, '并发创建的应用不得复用来源应用').not.toBe(sourceAppId);
      console.log(`[07] 并发使用模板：appIdA=${appIdA} appIdB=${appIdB}`);

      // 3) 两边工作台都显示问候语（无文字创建）
      await Promise.all(
        pages.map((page) => page.getByTestId('app-workbench').waitFor({ state: 'visible', timeout: 120_000 })),
      );
      for (const [label, page] of [
        ['A', pages[0]],
        ['B', pages[1]],
      ] as const) {
        await expect(page.getByTestId('app-header-name'), `会话 ${label} 新应用标题应为未命名应用`).toContainText('未命名应用');
        await waitForAgentMessage(page, GREETING, 60_000);
      }
      await saveScreenshot(pages[0], '07-template-concurrent-use-a');
      await saveScreenshot(pages[1], '07-template-concurrent-use-b');

      // 4) API 复核：独立工作区/版本/容器/端口；模板来源正确；模板与预览不受影响
      const appsAfter = await listApps(userA.token);
      const idsAfter = appsAfter.map((item) => item.id);
      for (const appId of appIds) {
        expect(idsAfter, `最近应用应包含并发创建的应用 ${appId}`).toContain(appId);
      }
      expect(idsAfter.length, '两个会话并发使用模板应新增 2 个独立应用').toBe(appsBefore.length + 2);

      const ports: number[] = [];
      const outputDirs: string[] = [];
      for (const appId of appIds) {
        const app = await getApp(userA.token, appId);
        expect(app.template, `应用 ${appId} 应记录模板来源`).toBe(templateId);
        expect(app.templateName).toBe(TEMPLATE_NAME);
        const outputDir = resolveAppOutputDir(userA.userId, appId);
        outputDirs.push(outputDir);
        expect(fs.existsSync(path.join(outputDir, 'package.json')), `应用 ${appId} 工作区应含 package.json`).toBe(true);
        expect(fs.existsSync(path.join(outputDir, 'src', 'App.tsx')), `应用 ${appId} 工作区应含 src/App.tsx`).toBe(true);
        const versions = await listVersions(userA.token, appId);
        expect(versions.some((version) => version.versionNo === 0 && (version.summary ?? '').includes(`应用模板：${TEMPLATE_NAME}`))).toBe(true);
        const messages = await listMessages(userA.token, appId);
        expect(messages.some((message) => String(message.content ?? '').includes(GREETING)), `应用 ${appId} 应有问候消息`).toBe(true);
        const containerName = `hh-app-${appId}`;
        await expect
          .poll(() => containerRunning(containerName), { timeout: 60_000, message: `应用 ${appId} 的容器 ${containerName} 应运行中` })
          .toBe(true);
        const preview = await waitForPreviewRunning(userA.token, appId, { timeoutMs: 120_000 });
        const port = preview.port as number;
        expect(port).toBeGreaterThanOrEqual(PREVIEW_PORT_MIN);
        expect(port).toBeLessThanOrEqual(PREVIEW_PORT_MAX);
        ports.push(port);
      }
      expect(outputDirs[0], '两个应用的输出工作区应独立').not.toBe(outputDirs[1]);
      expect(new Set(outputDirs).size, '两个应用的输出工作区目录应互不相同').toBe(2);
      expect(new Set(ports).size, `两个应用应使用不同预览端口；实际=${ports.join(',')}`).toBe(2);
      expect(ports, '新应用端口不得与模板预览端口冲突').not.toContain(templatePort);

      // 模板快照不被修改；模板预览仍 RUNNING 且仍只有 1 个容器（并发创建不影响体验预览）
      expect(sha256File(artifacts.snapshotFile), '并发使用模板不得修改模板快照').toBe(snapshotHashBefore);
      expect(templatePreviewContainers(templateId), '并发使用模板期间模板预览容器应仍为 1 个').toEqual([
        `hh-tpl-${templateId}`,
      ]);
      const templateAfter = await getTemplatePreview(userA.token, templateId, false);
      expect(templateAfter.status, '并发使用模板不停止模板预览').toBe('RUNNING');
      expect(templateAfter.port).toBe(templatePort);

      expectNoErrors(collectors[0], { label: '并发使用模板-会话A' });
      expectNoErrors(collectors[1], { label: '并发使用模板-会话B' });
    } finally {
      for (const context of contexts) {
        await context.close().catch(() => undefined);
      }
      for (const collector of collectors) {
        try {
          collector.dispose();
        } catch {
          // ignore
        }
      }
    }
  });
});
