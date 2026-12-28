# 应用构建师自动完成与性能优化验收记录

记录时间：2026-12-28
计划文档：`docs/2026-12-28-应用构建师自动完成与性能优化计划.md`

## 1. 本次交付范围

按计划完成 OPT-01 ~ OPT-13、OPT-15、OPT-16；OPT-14（并发上限评估）按用户要求不做。主要变更：

- 门禁失败同 run 自动回喂修复（默认 2 轮）、无进展提前停止；失败/取消/超时/重启恢复前保存失败草稿，支持新 run 带 `draftRunId` 从草稿继续（工作台显示入口）。
- 同 run 源码指纹验证缓存 + 平台门禁复用；重复验证短路；修复轮次只在源码变化后的失败时计数。
- 流式文本 delta 合并落库、事件 seq 内存递增。
- 工具参数修复（`wait_ms`/`type_check`/`refresh`）；新增 `app_check`、`app_interact`、`app_typecheck`；截图支持 tablet/整页/滚动/元素选择器，回传图片压缩为 JPEG 并限制保留数量。
- 预览预热并行 + 共享 npm 缓存卷（`--prefer-offline`）。
- 证据账本自动续跑提示；提示词流程图更新；每 run 结构化指标日志。
- 最终门禁额外阻断应用同源资源 HTTP 4xx/5xx 失败（favicon 除外），console.error 仍不阻断。

## 2. 已执行验证

### 2.1 后端

命令：`mvn -B test`（JDK 25 / Maven 3.9）

结果：**BUILD SUCCESS，Tests run: 609, Failures: 0, Errors: 0, Skipped: 35**。跳过项为需要真实 Docker 等门控的集成测试（未设置 `HH_DOCKER_TESTS=true`）。

新增/扩展覆盖：

- `AppVerificationLedgerTest`：指纹缓存、失败计数、门禁/续跑/事件/工具统计。
- `AppVerificationServiceTest`：门禁复用新鲜构建/控制台、源码变化重算、等待时间要求、同源失败请求阻断规则。
- `AppToolsTest`：重复验证缓存与修复轮次、typecheck、console wait_ms/阻断、截图选项与压缩、`app_check` 构建复用、`app_interact` 计划与限制。
- `AppRunCoordinatorTest`：门禁自动修复成功/预算耗尽/无进展、证据续跑（无修改不续跑）、失败草稿保存、`draftRunId` 恢复与缺失草稿拒绝、预热路径。
- `AppEventServiceTest`：seq 内存缓存与 `forgetRun` 重置。
- `AppScreenshotCodecTest`：大图下采样/JPEG 编码与降级。
- `ToolImageChatFormatterTest`：最近 2 张工具截图保留。
- `ContainerSpecTest`：npm 缓存卷挂载。
- `AppVersionServiceTest`：草稿保存、保留数量清理、草稿恢复。
- `AppPropertiesTest`：新增配置默认值。

### 2.2 前端

- `npx tsc --noEmit`：通过（无输出）。
- `npm run lint`：0 warnings / 0 errors。
- `npm test -- --run`：**11 files / 194 tests passed**（含 Workbench 原有 57 个用例）。

### 2.3 运行时脚本与镜像

- `node --check` 通过：`console-check.mjs`、`screenshot.mjs`、`check.mjs`、`interact.mjs`。
- 子代理在宿主机用真实 Chromium（playwright-core 1.66.1）做了 25 个 smoke 用例，覆盖新参数、JSON 形状、失败路径与看门狗；未在应用运行时容器内执行完整链路。
- 已执行 `docker build -t hh-coder-app-runtime:local docker/app-runtime` 重建镜像成功（包含新脚本、Dockerfile COPY/chmod、entrypoint `--prefer-offline`）。

## 3. 未执行项与已知限制

1. **真实模型验收未执行**：本机无可用真实编码模型 API Key；未验证真实模型在自动续跑/门禁回喂流程中的稳定性，也未做真实模型生成质量验收。
2. **E2E 未执行**：未运行真实后端+容器+浏览器的脚本化模型 E2E（含 `app_check`/`app_interact`、门禁自动修复、草稿继续入口的浏览器链路）。
3. **Docker 门控集成测试未执行**：未设置 `HH_DOCKER_TESTS=true` 运行全量集成测试；`app_check`/`app_interact` 在真实容器内的端到端需要另行复跑。
4. 新脚本与 `--prefer-offline` 只有重建镜像后才生效；已有运行中的旧容器需重建（或按恢复逻辑替换）才能使用新脚本与共享缓存配置。
5. 门禁阻断规则目前只覆盖同源 HTTP >= 400（排除 favicon）；外部资源失败、console.error、status 0 网络失败仍记录但不阻断，需结合真实使用情况继续复核。
6. `app_check`/`app_interact` 的视觉图片同样是压缩后的 JPEG；模型未开启图片输入时只返回路径文本。

## 4. 结论

本次计划除 OPT-14 外全部实现并通过本地单元/组件测试与脚本 smoke；真实模型、真实容器内新工具端到端与浏览器 E2E 验收尚未执行，需在具备真实模型 Key 与 Docker 的环境补跑后再宣称完成真实环境验收。
