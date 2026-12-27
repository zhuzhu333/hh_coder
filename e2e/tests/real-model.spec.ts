/**
 * 真实模型验收（§8.2 / §8.4 / §9.1「真实模型验收」）。
 *
 * 默认不执行（普通 CI 与本地 `npx playwright test` 均 skip，不计为通过）；仅由
 * `.github/workflows/real-model.yml`（workflow_dispatch / schedule）或本地显式：
 *   E2E_REAL_MODEL=1 REAL_MODEL_BASE_URL=... REAL_MODEL_NAME=... REAL_MODEL_API_KEY=... npx playwright test tests/real-model.spec.ts
 * 触发。真实 API Key 只经环境变量→后端模型配置（不打印、不写文件/报告）。
 *
 * 与脚本化 E2E 的区别：本用例不写 fixture，由真实模型经 AgentScope + app_* 工具 + Docker 运行时
 * 生成 2048 应用并追加修改；断言真实模型产物可运行/可交互/使用 React 组件与状态管理/localStorage，
 * 并保存截图与源码摘要作为人工复核证据（结果写 e2e/.artifacts/real-model-report.json）。
 * 真实模型输出具有不确定性：自动化断言聚焦结构性与关键行为；视觉/玩法细节需人工复核证据。
 */
import fs from 'node:fs';
import path from 'node:path';
import { expect, test } from '@playwright/test';
import { ARTIFACTS_DIR, FRONT_BASE_URL, PROMPTS, TIMEOUTS } from '../lib/env';
import {
  attachErrorCollector,
  createAppViaHero,
  loginViaUi,
  openPanelTab,
  previewFrame,
  saveScreenshot,
  versionItem,
} from '../lib/ui';
import {
  flattenFilePaths,
  getApp,
  getFileText,
  getPreview,
  listFiles,
  listMessages,
  listRuns,
  listVersions,
  pollUntil,
  provisionUser,
  runIdOf,
  waitForPreviewRunning,
  waitForRun,
  type ModelConfigInput,
} from '../lib/api';

function realModelConfig(): ModelConfigInput {
  const endpointUrl = (process.env.REAL_MODEL_BASE_URL ?? '').trim();
  const modelName = (process.env.REAL_MODEL_NAME ?? '').trim();
  const apiKey = (process.env.REAL_MODEL_API_KEY ?? '').trim();
  if (!endpointUrl || !modelName || !apiKey) {
    throw new Error(
      'E2E_REAL_MODEL=1 但缺少真实模型配置：需要 REAL_MODEL_BASE_URL / REAL_MODEL_NAME / REAL_MODEL_API_KEY（GitHub secrets 注入）。',
    );
  }
  return {
    name: `真实模型 ${modelName}`,
    provider: (process.env.REAL_MODEL_PROVIDER ?? 'custom').trim() || 'custom',
    apiKey,
    endpointUrl,
    modelName,
  };
}

async function readAllSources(token: string, appId: string): Promise<{ paths: string[]; files: Record<string, string>; combined: string }> {
  const tree = await listFiles(token, appId);
  const paths = flattenFilePaths(tree)
    .map((item) => item.replace(/^\/+/, ''))
    .filter((item) => /^src\/.*\.(tsx?|css)$/.test(item));
  const files: Record<string, string> = {};
  for (const filePath of paths) {
    files[filePath] = await getFileText(token, appId, filePath);
  }
  return { paths, files, combined: paths.map((filePath) => files[filePath] ?? '').join('\n') };
}

interface SourceAudit {
  reactImport: boolean;
  stateManagement: boolean;
  multipleComponents: boolean;
  localStorage: boolean;
  noEval: boolean;
  noRemoteUrls: boolean;
  noNetworkApi: boolean;
  undoMention: boolean;
  darkMention: boolean;
}

function auditSource(combined: string): SourceAudit {
  const withoutXmlns = combined.replace(/https?:\/\/www\.w3\.org\/[^\s"')]*/g, '');
  return {
    reactImport: /from ['"]react['"]/.test(combined) || /from ['"]zustand['"]/.test(combined),
    stateManagement: /useReducer|useState|useStore|use[A-Z]\w*Store/.test(combined),
    multipleComponents: (combined.match(/(?:function|const)\s+[A-Z][A-Za-z0-9]*\s*(?:\(|=)/g) ?? []).length >= 2,
    localStorage: /localStorage/.test(combined),
    noEval: !/\beval\s*\(|new Function\s*\(/.test(combined),
    noRemoteUrls: !/https?:\/\//.test(withoutXmlns),
    noNetworkApi: !/\bfetch\s*\(|XMLHttpRequest|axios\./.test(combined),
    undoMention: /undo|撤销/i.test(combined),
    darkMention: /dark|深色/i.test(combined) || /#(?:0[0-9a-f]|1[0-9a-f]|2[0-3])[0-9a-f]{4}\b/i.test(combined),
  };
}

test.describe('真实模型验收（手动/定时 workflow）', () => {
  test('真实模型生成 2048 → 修改（深色+撤销）→ v2；结构/交互/刷新证据记录', async ({ page }) => {
    test.skip(
      process.env.E2E_REAL_MODEL !== '1',
      '真实模型验收未启用（需 REAL_MODEL_* secrets，由 .github/workflows/real-model.yml 手动/定时触发）；本次未执行，不计为通过',
    );
    test.setTimeout(1_500_000); // 真实模型生成 + 修复 + 修改可能较慢（25 分钟）

    const model = realModelConfig();
    const user = await provisionUser('real', { model });
    const errors = attachErrorCollector(page);
    const evidence: Record<string, unknown> = {
      startedAt: new Date().toISOString(),
      model: { modelName: model.modelName, endpointUrl: model.endpointUrl, provider: model.provider },
      prompts: { create: PROMPTS.game2048, modify: PROMPTS.modify },
      runs: [],
      screenshots: [],
      notes: [],
    };
    console.log(`[real-model] 使用真实模型 ${model.modelName}（${model.endpointUrl}）`);

    // ---- 1. 创建 2048：真实模型生成 -----------------------------------------
    await loginViaUi(page, user.username, user.password);
    const { appId } = await createAppViaHero(page, PROMPTS.game2048, { timeoutMs: 180_000 });
    const run1Lite = await pollUntil(
      async () => {
        const runs = await listRuns(user.token, appId);
        return runs[0] ?? null;
      },
      (run) => Boolean(run && runIdOf(run)),
      { label: '等待真实模型首个 run', timeoutMs: 60_000, intervalMs: 1000 },
    );
    const run1Id = runIdOf(run1Lite as NonNullable<typeof run1Lite>);
    const run1 = await waitForRun(user.token, appId, run1Id, {
      timeoutMs: 900_000,
      intervalMs: 2000,
      onTransition: (run) => console.log(`[real-model] create run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    (evidence.runs as unknown[]).push({ runId: run1Id, prompt: PROMPTS.game2048, status: run1.status, errorCode: run1.errorCode ?? null, errorMessage: run1.errorMessage ?? null, resultVersionNo: run1.resultVersionNo ?? null, verification: run1.verification ?? null });
    if (run1.status !== 'SUCCEEDED') {
      await saveScreenshot(page, 'real-model-create-failed');
      throw new Error(`真实模型生成 2048 失败：status=${run1.status} errorCode=${run1.errorCode} errorMessage=${run1.errorMessage}`);
    }
    const appV1 = await getApp(user.token, appId);
    expect(appV1.activeVersionNo, '真实模型成功后应生成 v1').toBe(1);
    const versions1 = await listVersions(user.token, appId);
    expect(versions1.map((v) => v.versionNo)).toEqual([0, 1]);
    const v1 = versions1.find((v) => v.versionNo === 1);
    const preview1 = await waitForPreviewRunning(user.token, appId);
    const previewUrl = preview1.url as string;
    expect(new URL(previewUrl).origin).not.toBe(new URL(FRONT_BASE_URL).origin);
    console.log(`[real-model] v1 生成成功：appId=${appId} preview=${previewUrl} verification=${JSON.stringify(run1.verification ?? null)}`);

    // 源码结构性断言（React 组件 + 明确状态管理 + localStorage + 无 remote/eval）
    const srcV1 = await readAllSources(user.token, appId);
    evidence.sourceV1Files = srcV1.paths;
    const audit1 = auditSource(srcV1.combined);
    evidence.auditV1 = audit1;
    console.log(`[real-model] v1 源码审计：${JSON.stringify(audit1)}`);
    expect(srcV1.paths.length, `真实模型应生成 src 源码文件；实际=${srcV1.paths.join(',')}`).toBeGreaterThanOrEqual(2);
    expect(audit1.reactImport, '生成源码应使用 React（真实组件）').toBe(true);
    expect(audit1.stateManagement, '生成源码应使用明确状态管理（useState/useReducer 等）').toBe(true);
    expect(audit1.multipleComponents, '生成源码应拆分多个 React 组件（非单文件整页）').toBe(true);
    expect(audit1.localStorage, '生成源码应使用 localStorage 持久化').toBe(true);
    expect(audit1.noEval, '生成源码不得使用 eval/new Function').toBe(true);
    expect(audit1.noRemoteUrls, '生成源码不得依赖外部 CDN/远程脚本（允许 w3.org 命名空间）').toBe(true);
    expect(audit1.noNetworkApi, '生成源码核心功能不应依赖远程 API（fetch/XHR/axios）').toBe(true);

    // 预览 iframe：真实可渲染 + 键盘可交互（至少一个方向键/WASD 改变界面）
    const frame = previewFrame(page);
    await expect
      .poll(async () => (await frame.locator('body').innerText().catch(() => '')).trim().length, {
        timeout: TIMEOUTS.previewMs,
        message: '真实模型生成的 2048 应在 iframe 中渲染出内容',
      })
      .toBeGreaterThan(10);
    await saveScreenshot(page, 'real-model-2048-v1');
    (evidence.screenshots as string[]).push('real-model-2048-v1.png');

    const iframeBox = await page.locator('iframe[data-testid="preview-frame"]').boundingBox();
    expect(iframeBox).not.toBeNull();
    if (iframeBox) {
      await page.mouse.click(iframeBox.x + iframeBox.width / 2, iframeBox.y + iframeBox.height / 2);
    }
    const snapshotHtml = async (): Promise<string> => frame.locator('body').innerHTML().catch(() => '');
    const beforeKeys = await snapshotHtml();
    const changedKeys: string[] = [];
    for (const key of ['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown', 'a', 'd', 'w', 's']) {
      await page.keyboard.press(key);
      await page.waitForTimeout(450);
      const now = await snapshotHtml();
      if (now !== beforeKeys && !changedKeys.includes(key)) {
        changedKeys.push(key);
      }
    }
    evidence.keyboardChangedKeys = changedKeys;
    expect(changedKeys.length, '真实生成的 2048 应响应至少一个方向键/WASD 并改变界面（证据见截图）').toBeGreaterThan(0);
    // 刷新可恢复：localStorage 有状态，iframe reload 后仍渲染
    await page.waitForTimeout(400);
    const storedKeys = await frame.locator('body').evaluate(() => {
      const keys: string[] = [];
      for (let index = 0; index < window.localStorage.length; index += 1) {
        const key = window.localStorage.key(index);
        if (key) keys.push(key);
      }
      return keys;
    });
    evidence.previewLocalStorageKeys = storedKeys;
    expect(storedKeys.length, '真实生成应用应在预览源 localStorage 写入状态（刷新恢复）').toBeGreaterThan(0);
    const reloadMark = `real-${Date.now()}`;
    await frame.locator('body').evaluate((_element, mark) => {
      (window as unknown as Record<string, unknown>)['__realReload'] = mark;
      window.setTimeout(() => window.location.reload(), 0);
    }, reloadMark);
    await expect
      .poll(
        async () => {
          try {
            return await frame.locator('body').evaluate((_element, mark) => (window as unknown as Record<string, unknown>)['__realReload'] === mark, reloadMark);
          } catch {
            return false;
          }
        },
        { timeout: 30_000, intervals: [200, 400, 600], message: '预览 iframe 应完成刷新' },
      )
      .toBe(false);
    await expect
      .poll(async () => (await frame.locator('body').innerText().catch(() => '')).trim().length, {
        timeout: 60_000,
        message: '刷新后真实应用应恢复渲染',
      })
      .toBeGreaterThan(10);
    const storedKeysAfterReload = await frame.locator('body').evaluate(() => Array.from({ length: window.localStorage.length }, (_value, index) => window.localStorage.key(index) ?? ''));
    evidence.previewLocalStorageKeysAfterReload = storedKeysAfterReload;
    expect(storedKeysAfterReload.length, '刷新后 localStorage 状态仍在（未被平台清空）').toBeGreaterThan(0);
    await saveScreenshot(page, 'real-model-2048-v1-after-reload');
    (evidence.screenshots as string[]).push('real-model-2048-v1-after-reload.png');
    console.log(`[real-model] v1 可交互（键盘生效：${changedKeys.join(',')}）并刷新恢复 ✓`);

    // ---- 2. 追加修改：深色主题 + 撤销一步 → v2 --------------------------------
    await page.getByTestId('build-prompt-input').fill(PROMPTS.modify);
    await page.getByTestId('build-submit-button').click();
    const runsAfterModify = await pollUntil(
      async () => listRuns(user.token, appId),
      (runs) => runs.length >= 2,
      { label: '等待真实模型修改 run', timeoutMs: 90_000, intervalMs: 1000 },
    );
    const run2Id = runIdOf(runsAfterModify[0] as NonNullable<(typeof runsAfterModify)[number]>);
    const run2 = await waitForRun(user.token, appId, run2Id, {
      timeoutMs: 900_000,
      intervalMs: 2000,
      onTransition: (run) => console.log(`[real-model] modify run ${run.status}${run.phase ? ` (${run.phase})` : ''}`),
    });
    (evidence.runs as unknown[]).push({ runId: run2Id, prompt: PROMPTS.modify, status: run2.status, errorCode: run2.errorCode ?? null, errorMessage: run2.errorMessage ?? null, resultVersionNo: run2.resultVersionNo ?? null, verification: run2.verification ?? null });
    if (run2.status !== 'SUCCEEDED') {
      await saveScreenshot(page, 'real-model-modify-failed');
      throw new Error(`真实模型修改失败：status=${run2.status} errorCode=${run2.errorCode} errorMessage=${run2.errorMessage}`);
    }
    const appV2 = await getApp(user.token, appId);
    expect(appV2.activeVersionNo, '修改成功后应生成并激活 v2').toBe(2);
    const versions2 = await listVersions(user.token, appId);
    expect(versions2.map((v) => v.versionNo), '修改后 v0/v1/v2 均应保留').toEqual([0, 1, 2]);
    const v2 = versions2.find((v) => v.versionNo === 2);
    expect(v2?.parentVersionId, 'v2 的父版本应为 v1').toBe(v1?.id);
    expect(v2?.treeHash, 'v2 文件树哈希应与 v1 不同').not.toBe(v1?.treeHash);
    await expect(page.getByTestId('active-version-badge')).toContainText('2', { timeout: TIMEOUTS.uiMs });

    const srcV2 = await readAllSources(user.token, appId);
    evidence.sourceV2Files = srcV2.paths;
    const audit2 = auditSource(srcV2.combined);
    evidence.auditV2 = audit2;
    console.log(`[real-model] v2 源码审计：${JSON.stringify(audit2)}`);
    expect(srcV2.combined, '修改后源码应发生变化').not.toBe(srcV1.combined);
    expect(audit2.stateManagement, '修改后仍应使用明确状态管理').toBe(true);
    expect(audit2.localStorage, '修改后仍应使用 localStorage 持久化').toBe(true);
    expect(audit2.undoMention, '修改后源码应包含撤销（undo/撤销）实现').toBe(true);
    expect(audit2.darkMention, '修改后源码应包含深色主题（dark/深色/深色系颜色）实现').toBe(true);
    expect(audit2.noRemoteUrls, '修改后仍不得依赖外部 CDN/远程脚本').toBe(true);

    // 修改后预览仍可渲染并可交互；截图供人工复核深色主题/撤销
    await expect
      .poll(async () => (await frame.locator('body').innerText().catch(() => '')).trim().length, {
        timeout: TIMEOUTS.previewMs + 60_000,
        message: '修改后预览应仍渲染',
      })
      .toBeGreaterThan(10);
    await page.waitForTimeout(1500);
    const previewAfterModify = await getPreview(user.token, appId);
    expect(previewAfterModify.url, '修改后预览 URL 不变').toBe(previewUrl);
    await saveScreenshot(page, 'real-model-modify-v2');
    (evidence.screenshots as string[]).push('real-model-modify-v2.png');
    await openPanelTab(page, 'versions');
    await expect(versionItem(page, 0)).toBeVisible();
    await expect(versionItem(page, 1)).toBeVisible();
    await expect(versionItem(page, 2)).toBeVisible();

    // 再次按键确认修改后仍响应输入
    const beforeKeysV2 = await snapshotHtml();
    const changedKeysV2: string[] = [];
    for (const key of ['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown']) {
      await page.keyboard.press(key);
      await page.waitForTimeout(450);
      const now = await snapshotHtml();
      if (now !== beforeKeysV2 && !changedKeysV2.includes(key)) changedKeysV2.push(key);
    }
    evidence.keyboardChangedKeysV2 = changedKeysV2;
    console.log(`[real-model] v2 可交互（键盘生效：${changedKeysV2.join(',') || '无'}）`);

    // ---- 3. 证据落盘 + 页面错误检查 ------------------------------------------
    evidence.finishedAt = new Date().toISOString();
    evidence.versions = versions2.map((item) => ({ versionNo: item.versionNo, id: item.id, parentVersionId: item.parentVersionId ?? null, runId: item.runId ?? null, treeHash: item.treeHash ?? null, active: item.active === true }));
    evidence.messages = (await listMessages(user.token, appId)).length;
    const reportPath = path.join(ARTIFACTS_DIR, 'real-model-report.json');
    fs.mkdirSync(ARTIFACTS_DIR, { recursive: true });
    fs.writeFileSync(reportPath, JSON.stringify(evidence, null, 2), 'utf8');
    console.log(`[real-model] 证据报告：${reportPath}`);
    expect(errors.pageErrors, `真实模型验收期间平台页面不应出现未捕获异常：${errors.pageErrors.join(' | ')}`).toEqual([]);
    errors.dispose();
  });
});
