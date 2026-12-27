/**
 * 后端 API 客户端（Node 原生 fetch；供 globalSetup、specs 复用）。
 * 接口契约见 docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md §3。
 */
import {
  ADMIN_PASSWORD,
  ADMIN_USERNAME,
  BACKEND_API,
  MOCK_MODEL,
  MOCK_MODEL_NAME,
  TERMINAL_RUN_STATUSES,
  TIMEOUTS,
} from './env';

export interface ApiEnvelope<T> {
  code: string;
  message?: string;
  data?: T;
  requestId?: string;
}

export class ApiError extends Error {
  readonly code: string;
  readonly status: number;
  readonly method: string;
  readonly path: string;
  readonly raw: string;

  constructor(message: string, code: string, status: number, method: string, path: string, raw: string) {
    super(`${method} ${path} -> code=${code} status=${status}: ${message}`);
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
    this.method = method;
    this.path = path;
    this.raw = raw;
  }
}

export interface LoginVO {
  userId: string;
  role?: string;
  token: string;
  avatar?: string;
}

export interface ModelConfigVO {
  id: string;
  name: string;
  provider?: string;
  endpointUrl?: string;
  modelName?: string;
  enabled?: boolean;
}

export type RunStatus =
  | 'QUEUED'
  | 'PREPARING'
  | 'RUNNING'
  | 'VERIFYING'
  | 'SAVING'
  | 'SUCCEEDED'
  | 'FAILED'
  | 'TIMED_OUT'
  | 'CANCELLED';

export interface PreviewVO {
  status: 'STOPPED' | 'STARTING' | 'RUNNING' | 'ERROR' | string;
  url: string | null;
  port: number | null;
  activeVersionId: string | null;
  lastError?: string | null;
  error?: string | null;
}

export interface AppRunVO {
  id?: string;
  runId: string;
  appId?: string;
  /** 提交该 run 时所处的构建会话 id（设计 §3.2/§3.3；历史数据可能为空）。 */
  conversationId?: string | null;
  prompt?: string;
  status: RunStatus | string;
  phase?: string | null;
  baseVersionId?: string | null;
  resultVersionId?: string | null;
  resultVersionNo?: number | null;
  errorCode?: string | null;
  errorMessage?: string | null;
  modelName?: string | null;
  verification?: unknown;
  createTime?: string;
  startTime?: string | null;
  endTime?: string | null;
}

export interface AppSummaryVO {
  id: string;
  name: string;
  template?: string;
  templateName?: string;
  activeVersionId?: string | null;
  activeVersionNo?: number | null;
  previewStatus?: string | null;
  previewUrl?: string | null;
  latestRunStatus?: string | null;
  createTime?: string;
  updateTime?: string;
}

export interface AppDetailVO {
  id: string;
  name: string;
  template?: string;
  templateName?: string;
  activeVersionId?: string | null;
  activeVersionNo?: number | null;
  /** 当前构建会话 id（默认会话为 appId；设计 §3.2）。 */
  currentConversationId?: string | null;
  defaultModelReady?: boolean;
  currentRun?: AppRunVO | null;
  latestRun?: AppRunVO | null;
  preview: PreviewVO;
  createTime?: string;
  updateTime?: string;
}

export interface AppVersionVO {
  id: string;
  versionNo: number;
  summary?: string | null;
  parentVersionId?: string | null;
  runId?: string | null;
  treeHash?: string;
  fileCount?: number;
  sizeBytes?: number;
  active?: boolean;
  createTime?: string;
}

/** `DELETE /apps/{appId}/versions/{versionId}` 响应（设计 §3.1）。 */
export interface DeleteVersionResult {
  deletedVersionId: string;
  deletedVersionNo: number;
  activeVersionId: string | null;
  activeVersionNo: number | null;
  /** 重排后的版本列表（versionNo 升序，0..N-1）。 */
  versions: AppVersionVO[];
}

/** 应用构建会话（设计 §3.2）。 */
export interface AppConversationVO {
  id: string;
  seqNo: number;
  title: string;
  current: boolean;
  messageCount: number;
  createTime?: string | null;
  updateTime?: string | null;
}

export interface AppTemplateVO {
  id: string;
  name: string;
  sourceAppId?: string;
  sourceAppName?: string;
  sourceVersionId?: string;
  sourceVersionNo?: number | null;
  fileCount?: number;
  sizeBytes?: number;
  hasThumbnail?: boolean;
  createTime?: string;
  updateTime?: string;
}

/** `GET /app-templates/{templateId}/preview` 响应（设计 §6.3）。 */
export interface AppTemplatePreviewVO {
  templateId: string;
  status: 'STOPPED' | 'STARTING' | 'RUNNING' | 'ERROR' | string;
  url: string | null;
  port: number | null;
  lastError?: string | null;
  errorCode?: string | null;
}

export interface TemplateThumbnailResult {
  status: number;
  contentType: string;
  bytes: number;
  isPng: boolean;
}

export interface CreateAppResult {
  appId: string;
  name: string;
  versionId: string;
  versionNo?: number;
  runId?: string | null;
  preview: PreviewVO;
}

export interface CreateRunResult {
  runId: string;
  status: RunStatus | string;
  created?: boolean;
}

export interface WorkspaceFileNode {
  name: string;
  path?: string;
  directory?: boolean;
  size?: number;
  note?: string | null;
  children?: WorkspaceFileNode[];
}

export interface RawResponse {
  status: number;
  ok: boolean;
  text: string;
  json: unknown;
  headers: Headers;
}

export interface RequestOptions {
  token?: string;
  body?: unknown;
  timeoutMs?: number;
}

export interface TestUser {
  username: string;
  password: string;
  userId: string;
  token: string;
  modelConfigId: string;
}

let userSequence = 0;

/** 底层 HTTP（不解析 Result），用于安全测试校验状态码/原始响应。 */
export async function rawRequest(
  method: string,
  pathOrUrl: string,
  options: RequestOptions & { headers?: Record<string, string> } = {},
): Promise<RawResponse> {
  const url = /^https?:\/\//.test(pathOrUrl) ? pathOrUrl : `${BACKEND_API}${pathOrUrl}`;
  const headers: Record<string, string> = { Accept: 'application/json', ...(options.headers ?? {}) };
  if (options.token) {
    headers['satoken'] = options.token;
  }
  let body: string | undefined;
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(options.body);
  }
  const response = await fetch(url, {
    method,
    headers,
    body,
    signal: AbortSignal.timeout(options.timeoutMs ?? 30_000),
  });
  const text = await response.text();
  let json: unknown = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = null;
  }
  return { status: response.status, ok: response.ok, text, json, headers: response.headers };
}

/** 请求 Result<T> 接口：非 0 code 或非 2xx 抛 ApiError。 */
export async function apiRequest<T>(method: string, path: string, options: RequestOptions = {}): Promise<T> {
  const url = /^https?:\/\//.test(path) ? path : `${BACKEND_API}${path}`;
  const response = await rawRequest(method, url, options);
  const envelope = response.json as ApiEnvelope<T> | null;
  if (!response.ok) {
    throw new ApiError(
      envelope?.message || `HTTP ${response.status}`,
      envelope?.code ?? `HTTP_${response.status}`,
      response.status,
      method,
      path,
      response.text.slice(0, 800),
    );
  }
  if (!envelope || typeof envelope !== 'object' || typeof envelope.code !== 'string') {
    throw new ApiError('响应不是 Result<T> 结构', 'BAD_ENVELOPE', response.status, method, path, response.text.slice(0, 800));
  }
  if (envelope.code !== '0') {
    throw new ApiError(
      envelope.message || '业务错误',
      envelope.code,
      response.status,
      method,
      path,
      response.text.slice(0, 800),
    );
  }
  return envelope.data as T;
}

export function apiGet<T>(path: string, token?: string, options: RequestOptions = {}): Promise<T> {
  return apiRequest<T>('GET', path, { ...options, token: token ?? options.token });
}

export function apiPost<T>(path: string, body?: unknown, token?: string, options: RequestOptions = {}): Promise<T> {
  return apiRequest<T>('POST', path, { ...options, token: token ?? options.token, body });
}

export function apiPut<T>(path: string, body?: unknown, token?: string, options: RequestOptions = {}): Promise<T> {
  return apiRequest<T>('PUT', path, { ...options, token: token ?? options.token, body });
}

/** 捕获 ApiError（安全/越权用例）；非 ApiError 原样抛出。 */
export async function captureApiError(promise: Promise<unknown>): Promise<ApiError> {
  try {
    await promise;
  } catch (error) {
    if (error instanceof ApiError) return error;
    throw error;
  }
  throw new Error('期望请求失败（非 0 code / HTTP 错误），但请求成功返回');
}

function asArray<T>(data: unknown): T[] {
  if (Array.isArray(data)) return data as T[];
  if (data && typeof data === 'object') {
    const record = data as Record<string, unknown>;
    for (const key of ['records', 'list', 'items', 'rows', 'content']) {
      if (Array.isArray(record[key])) return record[key] as T[];
    }
  }
  return [];
}

// ---------------------------------------------------------------------------
// 认证 / 模型
// ---------------------------------------------------------------------------

export async function login(username: string, password: string): Promise<LoginVO> {
  return apiPost<LoginVO>('/auth/login', { username, password });
}

export async function loginAdmin(): Promise<{ token: string; userId: string; username: string }> {
  const result = await login(ADMIN_USERNAME, ADMIN_PASSWORD);
  if (!result?.token) {
    throw new Error('admin 登录失败：响应缺少 token（检查 admin 账号密码/E2E_ADMIN_USERNAME/E2E_ADMIN_PASSWORD）');
  }
  return { token: result.token, userId: result.userId, username: ADMIN_USERNAME };
}

export async function listModelConfigs(token: string): Promise<ModelConfigVO[]> {
  return asArray<ModelConfigVO>(await apiGet<unknown>('/model-configs', token));
}

export async function createModelConfig(
  token: string,
  payload: { name: string; provider: string; apiKey?: string; endpointUrl: string; modelName: string },
): Promise<string> {
  const id = await apiPost<string>('/model-configs', payload, token);
  return String(id);
}

export async function enableModelConfig(token: string, id: string): Promise<void> {
  await apiPost<void>(`/model-configs/${id}/enable`, undefined, token);
}

export async function testModelConfig(token: string, id: string): Promise<string[]> {
  const data = await apiPost<unknown>('/model-configs/test', { id }, token);
  return asArray<string>(data);
}

/**
 * 确保 admin 拥有启用的脚本化模型（复用同 endpoint+modelName 的已有配置；不存在则创建并启用）。
 * 返回连通性测试结果（真实后端 → AgentScope → mock 的流式调用）。
 */
export async function ensureAdminModel(options: { runConnectivityTest?: boolean } = {}): Promise<{
  token: string;
  userId: string;
  modelConfigId: string;
  created: boolean;
  connectivity: string[] | null;
}> {
  const admin = await loginAdmin();
  const existing = await listModelConfigs(admin.token);
  let model = existing.find(
    (item) => item.endpointUrl === MOCK_MODEL.endpointUrl && item.modelName === MOCK_MODEL_NAME,
  );
  let created = false;
  if (!model) {
    const baseName = MOCK_MODEL.name;
    let name = baseName;
    if (existing.some((item) => item.name === name)) {
      name = `${baseName}-${Date.now().toString(36)}`;
    }
    let id: string;
    try {
      id = await createModelConfig(admin.token, { ...MOCK_MODEL, name });
    } catch (error) {
      // 名称冲突等：重新按 endpoint 匹配；仍无则用唯一名创建
      const retryList = await listModelConfigs(admin.token);
      const matched = retryList.find(
        (item) => item.endpointUrl === MOCK_MODEL.endpointUrl && item.modelName === MOCK_MODEL_NAME,
      );
      if (matched) {
        id = matched.id;
      } else {
        id = await createModelConfig(admin.token, { ...MOCK_MODEL, name: `${baseName}-${Date.now().toString(36)}` });
        created = true;
      }
    }
    model = { id, name, endpointUrl: MOCK_MODEL.endpointUrl, modelName: MOCK_MODEL_NAME };
    created = true;
  }
  if (!model.enabled) {
    await enableModelConfig(admin.token, model.id);
  }
  let connectivity: string[] | null = null;
  if (options.runConnectivityTest !== false) {
    connectivity = await testModelConfig(admin.token, model.id);
    if (connectivity.length === 0 || !connectivity.some((item) => item && item.trim().length > 0)) {
      throw new Error(`admin 脚本化模型连通性测试返回空结果：${JSON.stringify(connectivity)}`);
    }
  }
  return { token: admin.token, userId: admin.userId, modelConfigId: model.id, created, connectivity };
}

export interface ModelConfigInput {
  name: string;
  provider: string;
  apiKey?: string;
  endpointUrl: string;
  modelName: string;
}

/** 注册（公开 /auth/register，失败时回退 admin 建用户）+ 登录 + 创建并启用专属模型（默认脚本化 mock 模型）。 */
export async function provisionUser(prefix: string, options: { model?: ModelConfigInput } = {}): Promise<TestUser> {
  userSequence += 1;
  const stamp = Date.now().toString(36);
  const random = Math.random().toString(36).slice(2, 6);
  const safePrefix = prefix.replace(/[^a-z0-9]/gi, '').toLowerCase().slice(0, 10) || 'u';
  const username = `e2e_${safePrefix}_${stamp}_${userSequence}_${random}`.slice(0, 48);
  const password = `E2e_${stamp}_${userSequence}_${random}`;
  try {
    await apiPost<string>('/auth/register', { username, password });
  } catch (registerError) {
    // 回退：由 admin 通过 /users 建用户（兼容注册被限制的环境）
    const admin = await loginAdmin();
    try {
      await apiPost<string>('/users', { username, password, role: 'user' }, admin.token);
    } catch (adminError) {
      throw new Error(
        `创建测试用户失败：register=${(registerError as Error).message}; admin create=${(adminError as Error).message}`,
      );
    }
  }
  const logged = await login(username, password);
  if (!logged?.token) {
    throw new Error(`测试用户 ${username} 登录失败：响应缺少 token`);
  }
  const modelConfigId = await createModelConfig(logged.token, { ...(options.model ?? MOCK_MODEL) });
  await enableModelConfig(logged.token, modelConfigId);
  return { username, password, userId: logged.userId, token: logged.token, modelConfigId };
}

// ---------------------------------------------------------------------------
// 应用 / run / 版本 / 文件
// ---------------------------------------------------------------------------

export function runIdOf(run: AppRunVO): string {
  return run.runId || run.id || '';
}

export function isTerminalStatus(status: string | null | undefined): boolean {
  return Boolean(status && (TERMINAL_RUN_STATUSES as readonly string[]).includes(status));
}

export async function listApps(token: string): Promise<AppSummaryVO[]> {
  return asArray<AppSummaryVO>(await apiGet<unknown>('/apps', token));
}

/**
 * 创建应用。容器首次启动/依赖安装（npm ci）依赖公网 registry，偶发瞬时网络错误会让
 * 后端返回运行时不可用（B020001）或请求超时；此时自动重试一次（应用名加 -r2 避免冲突，
 * 首次可能已落库的残留应用不影响后续断言，因为调用方使用返回的 appId）。
 *
 * `templateId`：使用用户保存的应用模板创建应用（`AppService.createApp` 的模板分支，独立工作区/v0/容器）。
 * `POST /apps` 是同步路径（含新应用容器 `ensurePreview`，最坏约 360–390s），超时与前端
 * `CREATE_APP_TIMEOUT_MS=480_000` 对齐，避免请求先超时而后端实际创建成功导致“重试即重复应用”。
 * 注意：自动重试会给应用名附加 `-r2`；模板并发/计数断言应按实际返回的 appId 集合判断，不能假设只创建了 1 个应用。
 */
export async function createApp(
  token: string,
  payload: { name?: string; prompt?: string; template?: string; templateId?: string } = {},
): Promise<CreateAppResult> {
  const maxAttempts = 2;
  let lastError: unknown;
  for (let attempt = 1; attempt <= maxAttempts; attempt += 1) {
    const attemptPayload =
      attempt === 1 ? payload : { ...payload, name: `${payload.name ?? 'E2E 应用'}-r${attempt}` };
    try {
      const data = await apiPost<Record<string, unknown>>('/apps', attemptPayload, token, { timeoutMs: 480_000 });
      const appId = String(data.appId ?? data.id ?? '');
      if (!appId) {
        throw new Error(`POST /apps 响应缺少 appId：${JSON.stringify(data).slice(0, 300)}`);
      }
      return {
        appId,
        name: String(data.name ?? attemptPayload.name ?? ''),
        versionId: String(data.versionId ?? ''),
        versionNo: typeof data.versionNo === 'number' ? data.versionNo : undefined,
        runId: data.runId ? String(data.runId) : null,
        preview: (data.preview as PreviewVO) ?? { status: 'STOPPED', url: null, port: null, activeVersionId: null },
      };
    } catch (error) {
      lastError = error;
      const retryable =
        (error instanceof ApiError && error.code === 'B020001') ||
        (!(error instanceof ApiError) &&
          /AbortError|aborted|timeout|timed out|fetch failed|ECONN|socket|network/i.test(String(error)));
      if (!retryable || attempt >= maxAttempts) {
        throw error;
      }
      console.warn(
        `[api] POST /apps 第 ${attempt} 次失败（${String(error).slice(0, 160)}）；3s 后重试（可能是容器 npm ci 瞬时网络错误）…`,
      );
      await new Promise((resolve) => setTimeout(resolve, 3000));
    }
  }
  throw lastError;
}

export async function getApp(token: string, appId: string): Promise<AppDetailVO> {
  const data = await apiGet<AppDetailVO>(`/apps/${appId}`, token);
  return { ...data, id: data.id || appId };
}

/** 删除应用（`DELETE /apps/{appId}`）；有活动 run 时后端拒绝（`A020001`）。 */
export async function deleteApp(token: string, appId: string): Promise<void> {
  await apiRequest<void>('DELETE', `/apps/${appId}`, { token, timeoutMs: 120_000 });
}

// ---------------------------------------------------------------------------
// 应用模板 / 模板体验预览（体验模板模块，设计 §6）
// ---------------------------------------------------------------------------

export async function listAppTemplates(token: string): Promise<AppTemplateVO[]> {
  return asArray<AppTemplateVO>(await apiGet<unknown>('/app-templates', token));
}

/** 当前用户的模板详情（`GET /app-templates/{templateId}`；不存在/非本人 → `A020011`）。 */
export async function getAppTemplate(token: string, templateId: string): Promise<AppTemplateVO> {
  return apiGet<AppTemplateVO>(`/app-templates/${encodeURIComponent(templateId)}`, token);
}

/** 把应用当前激活版本保存为应用模板（`POST /apps/{appId}/templates`，含首页截图）。 */
export async function createAppTemplate(
  token: string,
  appId: string,
  payload: { name?: string } = {},
): Promise<AppTemplateVO> {
  const body = payload.name ? { name: payload.name } : {};
  return apiPost<AppTemplateVO>(`/apps/${appId}/templates`, body, token, { timeoutMs: 120_000 });
}

/**
 * 模板预览：`refresh=true`（缺省）为 ensure（必要时启动/恢复）；`refresh=false` 为只读状态 + 续期
 * （不启动、不建行，健康失败/模板更新/残留超时只返回瞬态 ERROR/STOPPED）。
 */
export async function getTemplatePreview(
  token: string,
  templateId: string,
  refresh = true,
): Promise<AppTemplatePreviewVO> {
  const query = refresh ? '' : '?refresh=false';
  const data = await apiGet<AppTemplatePreviewVO>(
    `/app-templates/${encodeURIComponent(templateId)}/preview${query}`,
    token,
    { timeoutMs: refresh ? 180_000 : 30_000 },
  );
  return { ...data, templateId: data.templateId || templateId };
}

/** 读取模板缩略图原始响应（校验 200 + image/png + PNG magic；用于“缩略图未被体验删除”断言）。 */
export async function fetchTemplateThumbnail(
  token: string,
  templateId: string,
): Promise<TemplateThumbnailResult> {
  const response = await fetch(`${BACKEND_API}/app-templates/${encodeURIComponent(templateId)}/thumbnail`, {
    headers: { satoken: token },
    signal: AbortSignal.timeout(30_000),
  });
  const buffer = Buffer.from(await response.arrayBuffer());
  return {
    status: response.status,
    contentType: response.headers.get('content-type') ?? '',
    bytes: buffer.length,
    isPng:
      buffer.length >= 8 &&
      buffer.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])),
  };
}

export async function listVersions(token: string, appId: string): Promise<AppVersionVO[]> {
  return asArray<AppVersionVO>(await apiGet<unknown>(`/apps/${appId}/versions`, token));
}

export async function activateVersion(token: string, appId: string, versionId: string): Promise<{ activeVersionId: string; preview: PreviewVO }> {
  const data = await apiPost<{ activeVersionId: string; preview: PreviewVO }>(
    `/apps/${appId}/versions/${versionId}/activate`,
    undefined,
    token,
    { timeoutMs: 180_000 },
  );
  return data;
}

/**
 * 删除应用版本（`DELETE /apps/{appId}/versions/{versionId}`，设计 §3.1）。
 * 仅非当前激活版本可删；删除后剩余版本按原 versionNo 升序重排为 0..N-1，激活版本 id 不变。
 * 典型错误码：`A020001` 活动 run、`A020002` 应用锁占用、`A020004` 应用不存在/无权、
 * `A020005` 版本不存在、`A020014` 当前激活版本不可删除。
 */
export async function deleteVersion(token: string, appId: string, versionId: string): Promise<DeleteVersionResult> {
  const data = await apiRequest<DeleteVersionResult>(
    'DELETE',
    `/apps/${appId}/versions/${encodeURIComponent(versionId)}`,
    { token, timeoutMs: 180_000 },
  );
  return {
    deletedVersionId: String(data.deletedVersionId ?? versionId),
    deletedVersionNo: data.deletedVersionNo,
    activeVersionId: data.activeVersionId ?? null,
    activeVersionNo: typeof data.activeVersionNo === 'number' ? data.activeVersionNo : null,
    versions: asArray<AppVersionVO>(data.versions),
  };
}

export async function getPreview(token: string, appId: string): Promise<PreviewVO> {
  return apiGet<PreviewVO>(`/apps/${appId}/preview`, token, { timeoutMs: 120_000 });
}

export async function submitRun(
  token: string,
  appId: string,
  payload: { prompt: string; baseVersionId?: string; clientRequestId?: string },
): Promise<CreateRunResult> {
  const data = await apiPost<CreateRunResult>(`/apps/${appId}/runs`, payload, token, { timeoutMs: 30_000 });
  return { runId: String(data.runId ?? ''), status: data.status, created: data.created };
}

export async function listRuns(token: string, appId: string, limit = 20): Promise<AppRunVO[]> {
  return asArray<AppRunVO>(await apiGet<unknown>(`/apps/${appId}/runs?limit=${limit}`, token));
}

export async function getRun(token: string, appId: string, runId: string): Promise<AppRunVO> {
  const data = await apiGet<AppRunVO>(`/apps/${appId}/runs/${runId}`, token);
  return { ...data, runId: runIdOf(data) || runId };
}

export async function cancelRun(token: string, appId: string, runId: string): Promise<{ runId: string; status: string }> {
  const data = await apiPost<{ runId: string; status: string }>(`/apps/${appId}/runs/${runId}/cancel`, undefined, token, {
    timeoutMs: 60_000,
  });
  return data;
}

export interface AppMessageVO {
  id?: string;
  role?: string;
  /** `USER` / `AGENT`（后端 ChatMessageVO 字段；旧字段 `role` 保留兼容）。 */
  senderType?: string;
  senderName?: string;
  content?: string;
  roomId?: string;
  runId?: string | null;
  /** 消息所属构建会话 id（设计 §3.2；历史数据可能为空）。 */
  conversationId?: string | null;
  toolEvents?: unknown;
  createTime?: string;
}

export async function listMessages(token: string, appId: string): Promise<AppMessageVO[]> {
  return asArray<AppMessageVO>(await apiGet<unknown>(`/apps/${appId}/messages`, token));
}

/** 会话列表（`GET /apps/{appId}/conversations`，seqNo 升序；默认会话 id=appId 始终存在）。 */
export async function listConversations(token: string, appId: string): Promise<AppConversationVO[]> {
  return asArray<AppConversationVO>(await apiGet<unknown>(`/apps/${appId}/conversations`, token));
}

/** 新建会话并设为当前（`POST /apps/{appId}/conversations`）；返回更新后的完整会话列表。 */
export async function createConversation(token: string, appId: string): Promise<AppConversationVO[]> {
  return asArray<AppConversationVO>(
    await apiPost<unknown>(`/apps/${appId}/conversations`, undefined, token, { timeoutMs: 60_000 }),
  );
}

/** 切换当前会话（`POST /apps/{appId}/conversations/{conversationId}/activate`）；返回更新后的完整会话列表。 */
export async function activateConversation(
  token: string,
  appId: string,
  conversationId: string,
): Promise<AppConversationVO[]> {
  return asArray<AppConversationVO>(
    await apiPost<unknown>(
      `/apps/${appId}/conversations/${encodeURIComponent(conversationId)}/activate`,
      undefined,
      token,
      { timeoutMs: 60_000 },
    ),
  );
}

/** 永久删除会话（`DELETE /apps/{appId}/conversations/{conversationId}`）；返回刷新后的完整会话列表。 */
export async function deleteConversation(
  token: string,
  appId: string,
  conversationId: string,
): Promise<AppConversationVO[]> {
  return asArray<AppConversationVO>(
    await apiRequest<unknown>(
      'DELETE',
      `/apps/${appId}/conversations/${encodeURIComponent(conversationId)}`,
      { token, timeoutMs: 60_000 },
    ),
  );
}

export async function listFiles(token: string, appId: string): Promise<WorkspaceFileNode[]> {
  return asArray<WorkspaceFileNode>(await apiGet<unknown>(`/apps/${appId}/files`, token));
}

/** 递归展开文件树，返回非目录文件的相对路径（path 优先，其次逐级拼接 name）。 */
export function flattenFilePaths(nodes: WorkspaceFileNode[], prefix = ''): string[] {
  const result: string[] = [];
  for (const node of nodes) {
    if (!node || typeof node !== 'object') continue;
    const nodePath = node.path || (prefix ? `${prefix}/${node.name}` : node.name);
    if (node.directory === true) {
      result.push(...flattenFilePaths(node.children ?? [], nodePath));
    } else {
      result.push(nodePath);
    }
  }
  return result;
}

/** 读取应用根文本文件（兼容 Result<string> 包装与纯文本两种响应）。 */
export async function getFileText(token: string, appId: string, filePath: string): Promise<string> {
  const response = await rawRequest('GET', `/apps/${appId}/file?path=${encodeURIComponent(filePath)}`, { token, timeoutMs: 30_000 });
  if (!response.ok) {
    throw new ApiError(
      `读取文件失败：HTTP ${response.status}`,
      `HTTP_${response.status}`,
      response.status,
      'GET',
      `/apps/${appId}/file?path=${filePath}`,
      response.text.slice(0, 400),
    );
  }
  const json = response.json;
  if (json && typeof json === 'object' && !Array.isArray(json) && typeof (json as ApiEnvelope<unknown>).code === 'string') {
    const envelope = json as ApiEnvelope<string>;
    if (envelope.code !== '0') {
      throw new ApiError(
        envelope.message || '读取文件业务错误',
        envelope.code,
        response.status,
        'GET',
        `/apps/${appId}/file?path=${filePath}`,
        response.text.slice(0, 400),
      );
    }
    return envelope.data === undefined || envelope.data === null ? '' : String(envelope.data);
  }
  return response.text;
}

// ---------------------------------------------------------------------------
// 轮询等待
// ---------------------------------------------------------------------------

export interface WaitOptions {
  timeoutMs?: number;
  intervalMs?: number;
  label?: string;
}

export async function pollUntil<T>(
  probe: () => Promise<T>,
  predicate: (value: T) => boolean,
  options: WaitOptions = {},
): Promise<T> {
  const timeoutMs = options.timeoutMs ?? TIMEOUTS.runMs;
  const intervalMs = options.intervalMs ?? TIMEOUTS.pollMs;
  const deadline = Date.now() + timeoutMs;
  let lastValue: T | undefined;
  let lastError: unknown;
  let attempts = 0;
  while (Date.now() < deadline) {
    attempts += 1;
    try {
      const value = await probe();
      lastValue = value;
      if (predicate(value)) return value;
    } catch (error) {
      lastError = error;
    }
    await new Promise((resolve) => setTimeout(resolve, intervalMs));
  }
  const detail = lastValue !== undefined ? JSON.stringify(lastValue).slice(0, 600) : `error=${String(lastError)}`;
  throw new Error(
    `轮询超时（${options.label ?? 'pollUntil'}，${Math.round(timeoutMs / 1000)}s，尝试 ${attempts} 次）：${detail}`,
  );
}

export interface WaitForRunOptions extends WaitOptions {
  onTransition?: (run: AppRunVO) => void;
}

/** 轮询 run 直到终态；记录状态迁移。 */
export async function waitForRun(
  token: string,
  appId: string,
  runId: string,
  options: WaitForRunOptions = {},
): Promise<AppRunVO> {
  const timeoutMs = options.timeoutMs ?? TIMEOUTS.runMs;
  const intervalMs = options.intervalMs ?? TIMEOUTS.pollMs;
  const deadline = Date.now() + timeoutMs;
  let lastStatus = '';
  let lastRun: AppRunVO | null = null;
  let lastError: unknown;
  while (Date.now() < deadline) {
    try {
      const run = await getRun(token, appId, runId);
      lastRun = run;
      const status = String(run.status);
      if (status !== lastStatus) {
        lastStatus = status;
        options.onTransition?.(run);
      }
      if (isTerminalStatus(status)) {
        return run;
      }
    } catch (error) {
      lastError = error;
    }
    await new Promise((resolve) => setTimeout(resolve, intervalMs));
  }
  throw new Error(
    `等待 run ${runId} 终态超时（${Math.round(timeoutMs / 1000)}s）：lastStatus=${lastStatus} lastError=${String(lastError)} lastRun=${JSON.stringify(lastRun)?.slice(0, 500)}`,
  );
}

/** 取最新 run（createApp 未返回 runId 时兜底）；要求 listRuns 倒序。 */
export async function waitForLatestRun(token: string, appId: string, options: WaitOptions = {}): Promise<AppRunVO> {
  return pollUntil(
    async () => {
      const runs = await listRuns(token, appId, 5);
      return runs[0] ?? null;
    },
    (run): run is AppRunVO => Boolean(run && runIdOf(run)),
    { label: 'waitForLatestRun', timeoutMs: options.timeoutMs ?? 30_000, intervalMs: 500 },
  );
}

/** 等待 run 进入活动态（非终态，优先 RUNNING）；用于并发/切换互斥测试。 */
export async function waitForRunActive(
  token: string,
  appId: string,
  runId: string,
  options: WaitOptions = {},
): Promise<AppRunVO> {
  return pollUntil(
    () => getRun(token, appId, runId),
    (run) => !isTerminalStatus(String(run.status)),
    { label: 'waitForRunActive', timeoutMs: options.timeoutMs ?? 60_000, intervalMs: 300 },
  );
}

/** 等待应用满足条件（如 activeVersionNo / currentRun / preview）。 */
export async function waitForApp(
  token: string,
  appId: string,
  predicate: (app: AppDetailVO) => boolean,
  options: WaitOptions = {},
): Promise<AppDetailVO> {
  return pollUntil(() => getApp(token, appId), predicate, { label: 'waitForApp', ...options });
}

/** 等待预览进入 RUNNING；ERROR 直接抛出 lastError。 */
export async function waitForPreviewRunning(token: string, appId: string, options: WaitOptions = {}): Promise<PreviewVO> {
  return pollUntil(
    () => getPreview(token, appId),
    (preview) => {
      if (preview.status === 'ERROR') {
        throw new Error(`预览进入 ERROR：${preview.lastError ?? preview.error ?? 'unknown error'}`);
      }
      return preview.status === 'RUNNING' && Boolean(preview.url);
    },
    { label: 'waitForPreviewRunning', timeoutMs: options.timeoutMs ?? TIMEOUTS.previewMs, intervalMs: options.intervalMs ?? 1000 },
  );
}

/**
 * 等待模板预览进入 RUNNING 并返回 VO（E2E 预热/断言用）。
 *
 * 语义 = 「**必要时 ensure（refresh=true）并等待 RUNNING**」，不是纯只读轮询：
 * 模板预览是异步按需启动的，`refresh=false` 对「无行 / STOPPED」只返回 STOPPED、永不启动，
 * 因此首次调用（beforeAll 预热、F4/S1/S5/F7/F8/F10 等用例独立运行/worker 重启）必须先 ensure：
 * - 进入循环先 `GET .../preview`（refresh=true，缺省）ensure 一次：
 *   - 返回 `RUNNING && url` → 直接返回；
 *   - 返回 `STARTING` → 之后每 intervalMs 轮询 `refresh=false`（只读+续期），直到 RUNNING/ERROR；
 *   - 返回 `ERROR`：`A020012`（模板不可用）/`A020013`（容量上限）直接失败（不可重试/需等待容量）；
 *     其余运行时错误（`B020001`/`B020005`/其它）再 ensure 恢复（有界：最多 4 次 ensure）；
 *   - 返回 `STOPPED`（竞态/异常）→ 重新 ensure（有界）。
 * - 轮询期间观察到 `STOPPED`/`ERROR` 同理：STOPPED 重新 ensure；A020012/A020013 立即失败；
 *   其它 ERROR 重新 ensure（有限次，避免无限重试掩盖真实失败）。
 * - `A020011`（模板不存在/非本人）与 `A020008`（templateId 非法）立即抛出，不重试；网络/超时错误继续轮询直到超时。
 * 默认超时 360s（首次模板预览需在容器内 npm ci，后端等待上限 300s + 余量）。
 * 注意：`refresh=true` 在已 RUNNING 且健康时只做健康探测 + 续期（幂等），不会重启容器，可安全重复调用。
 */
export async function waitForTemplatePreviewRunning(
  token: string,
  templateId: string,
  options: WaitOptions = {},
): Promise<AppTemplatePreviewVO> {
  const timeoutMs = options.timeoutMs ?? 360_000;
  const intervalMs = options.intervalMs ?? 1000;
  const deadline = Date.now() + timeoutMs;
  let last: AppTemplatePreviewVO | null = null;
  let lastError: unknown;
  let ensureCount = 0;
  const maxEnsures = 4;
  let needEnsure = true;

  const describe = (vo: AppTemplatePreviewVO | null): string =>
    `status=${vo?.status ?? 'n/a'} url=${vo?.url ?? 'null'} code=${vo?.errorCode ?? '-'} lastError=${vo?.lastError ?? '-'}`;
  const delay = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

  while (Date.now() < deadline) {
    let current: AppTemplatePreviewVO | null = null;
    let ensuredThisRound = false;
    let exhausted = false;
    try {
      if (needEnsure) {
        if (ensureCount >= maxEnsures) {
          exhausted = true;
        } else {
          ensuredThisRound = true;
          needEnsure = false;
          // 只有成功拿到响应的 ensure 才计入次数；网络/超时失败不计次、继续重试到超时
          current = await getTemplatePreview(token, templateId, true);
          ensureCount += 1;
        }
      } else {
        current = await getTemplatePreview(token, templateId, false);
      }
    } catch (error) {
      lastError = error;
      if (error instanceof ApiError && (error.code === 'A020011' || error.code === 'A020008')) {
        throw error;
      }
      // 网络/超时等：下轮继续 ensure（ensure 幂等；若已 RUNNING 只健康探测+续期）
      needEnsure = true;
      await delay(intervalMs);
      continue;
    }
    if (exhausted || !current) {
      throw new Error(
        `模板预览 ensure ${maxEnsures} 次后仍未进入 RUNNING（最后一次：${describe(last)}）；请检查后端日志/容器状态`,
      );
    }

    last = current;
    if (current.status === 'RUNNING' && current.url) {
      return current;
    }
    if (current.status === 'ERROR') {
      const code = current.errorCode ?? '';
      if (code === 'A020012' || code === 'A020013') {
        throw new Error(
          `模板预览不可用或容量失败（code=${code}，lastError=${current.lastError ?? ''}）${ensuredThisRound ? ' [ensure]' : ' [poll]'}`,
        );
      }
      // 运行时错误（B020001/B020005/未知）：下一次 ensure 恢复（有界）
      needEnsure = true;
    } else if (current.status === 'STOPPED') {
      // ensure 后仍 STOPPED（竞态/异常）：重新 ensure（有界）
      needEnsure = true;
    }
    // STARTING：继续只读轮询（needEnsure 保持 false）
    await delay(intervalMs);
  }
  throw new Error(
    `等待模板预览 RUNNING 超时（${Math.round(timeoutMs / 1000)}s）：${describe(last)}；ensure 次数=${ensureCount}${
      lastError ? ` lastError=${String(lastError)}` : ''
    }`,
  );
}

/** 轮询文件内容直到包含关键字（如慢速取消场景检测 App.tsx 已被部分改写）。 */
export async function waitForFileContains(
  token: string,
  appId: string,
  filePath: string,
  needle: string,
  options: WaitOptions = {},
): Promise<string> {
  let lastContent = '';
  try {
    return await pollUntil(
      async () => {
        try {
          lastContent = await getFileText(token, appId, filePath);
        } catch {
          lastContent = '';
        }
        return lastContent;
      },
      (content) => content.includes(needle),
      { label: `waitForFileContains(${filePath})`, timeoutMs: options.timeoutMs ?? 40_000, intervalMs: options.intervalMs ?? 500 },
    );
  } catch (error) {
    throw new Error(`${(error as Error).message}; lastContentLen=${lastContent.length}`);
  }
}

/** 等待应用进入活动 run 状态（currentRun 非空）。 */
export async function waitForActiveRun(token: string, appId: string, options: WaitOptions = {}): Promise<AppRunVO> {
  const app = await waitForApp(token, appId, (detail) => Boolean(detail.currentRun && runIdOf(detail.currentRun)), {
    label: 'waitForActiveRun',
    timeoutMs: options.timeoutMs ?? 30_000,
    intervalMs: 300,
  });
  return app.currentRun as AppRunVO;
}
