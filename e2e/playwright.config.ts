import path from 'node:path';
import { defineConfig } from '@playwright/test';
import { E2E_DIR, FRONT_BASE_URL } from './lib/env';

/**
 * HH Coder M1 应用工坊 E2E 配置。
 *  - 串行（workers=1）避免多个 run/容器/预览端口争用；
 *  - retries=0：不靠重试掩盖不稳定；失败保留 trace/screenshot/video；
 *  - globalSetup 确保 mock/后端/前端可用（CI 用 E2E_NO_AUTOSTART=1 显式启动服务）；
 *  - 报告/产物写入 e2e/.artifacts/（已 gitignore，CI 用 upload-artifact 上传）。
 */
export default defineConfig({
  testDir: './tests',
  outputDir: path.join(E2E_DIR, '.artifacts', 'test-results'),
  globalSetup: './global-setup.ts',
  globalTeardown: './global-teardown.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  forbidOnly: Boolean(process.env.CI),
  timeout: 600_000,
  expect: { timeout: 15_000 },
  reporter: [
    ['list'],
    ['html', { outputFolder: path.join(E2E_DIR, '.artifacts', 'playwright-report'), open: 'never' }],
    ['json', { outputFile: path.join(E2E_DIR, '.artifacts', 'results.json') }],
  ],
  use: {
    baseURL: FRONT_BASE_URL,
    viewport: { width: 1440, height: 900 },
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai',
    actionTimeout: 30_000,
    navigationTimeout: 60_000,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
  },
  projects: [
    {
      name: 'chromium',
      use: { browserName: 'chromium' },
    },
  ],
});
