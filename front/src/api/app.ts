import { CREATE_APP_TIMEOUT_MS, LONG_TIMEOUT_MS } from './client';
import client from './client';

/* -------------------------------------------------------------------------- */
/* Types — mirror the backend contract in docs/superpowers/plans/... §3       */
/* -------------------------------------------------------------------------- */

export type PreviewStatus = 'STOPPED' | 'STARTING' | 'RUNNING' | 'ERROR';

export const TERMINAL_RUN_STATUSES = ['SUCCEEDED', 'FAILED', 'TIMED_OUT', 'CANCELLED'] as const;
export type TerminalRunStatus = (typeof TERMINAL_RUN_STATUSES)[number];
export type AppRunStatus = 'QUEUED' | 'PREPARING' | 'RUNNING' | 'VERIFYING' | 'SAVING' | TerminalRunStatus;

export type AppEventType =
  | 'run_status'
  | 'text_delta'
  | 'tool_use'
  | 'tool_result'
  | 'verify_result'
  | 'preview_status'
  | 'version_created'
  | 'error'
  | 'run_finished';

/** Uploaded dialog image referenced by a run / persisted chat message. */
export interface AppAttachmentVO {
  id: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
}

/** Snapshot of the Skill / MCP mounts applied to a run or persisted message. */
export interface AppCapabilityItem {
  id: string;
  name: string;
}

export interface AppCapabilitySnapshot {
  skills: AppCapabilityItem[];
  mcpConfigs: AppCapabilityItem[];
}

export interface UpdateConversationCapabilitiesPayload {
  skillIds: string[];
  mcpConfigIds: string[];
}

export interface PreviewVO {
  status: PreviewStatus;
  url: string;
  port: number | null;
  activeVersionId: string | null;
  lastError: string | null;
}

/**
 * Template preview contract (`GET /app-templates/{templateId}/preview`).
 * `url`/`port` are nullable: the synthesized `ERROR/A020012` response and the
 * rolled-back `ERROR/A020013` response have no port. `errorCode` is only set
 * for `ERROR` (`A020012` = snapshot unavailable, `A020013` = preview capacity,
 * `B020001`/`B020005` = retryable runtime failures).
 */
export interface AppTemplatePreviewVO {
  templateId: string;
  status: PreviewStatus;
  url: string | null;
  port: number | null;
  lastError: string | null;
  errorCode: string | null;
}

export interface AppSummaryVO {
  id: string;
  name: string;
  template: string;
  templateName?: string | null;
  activeVersionId: string | null;
  activeVersionNo: number | null;
  previewStatus: PreviewStatus;
  previewUrl: string | null;
  latestRunStatus: string | null;
  createTime: string;
  updateTime: string;
}

export interface VerifyResult {
  origin?: string | null;
  buildOk?: boolean | null;
  previewOk?: boolean | null;
  consoleErrors?: number | null;
  pageErrors?: number | null;
  summary?: string | null;
  buildOutput?: string | null;
  pageErrorMessages?: string[] | null;
  consoleErrorMessages?: string[] | null;
  durationMs?: number | null;
  [key: string]: unknown;
}

export interface AppRunVO {
  id: string;
  runId?: string;
  appId?: string;
  /** Conversation the run was submitted in (absent for legacy rows). */
  conversationId?: string | null;
  prompt: string;
  status: AppRunStatus;
  phase?: string | null;
  baseVersionId?: string | null;
  resultVersionId?: string | null;
  resultVersionNo?: number | null;
  errorCode?: string | null;
  errorMessage?: string | null;
  modelName?: string | null;
  /** Failed-run id whose draft this run restored (null for normal runs). */
  draftRunId?: string | null;
  /** True when a failed-work draft snapshot is available for this run. */
  draftAvailable?: boolean | null;
  verification?: VerifyResult | null;
  attachments?: AppAttachmentVO[] | null;
  capabilities?: AppCapabilitySnapshot | null;
  createTime?: string | null;
  startTime?: string | null;
  endTime?: string | null;
}

export type AppRunDetailVO = AppRunVO;

export interface AppDetailVO {
  id: string;
  name: string;
  template: string;
  templateName?: string | null;
  activeVersionId: string | null;
  activeVersionNo: number | null;
  defaultModelReady: boolean;
  /** True when a default model is configured and accepts image input. */
  defaultModelSupportsVision: boolean;
  currentRun: AppRunVO | null;
  latestRun: AppRunVO | null;
  preview: PreviewVO;
  /** Current build conversation id (`appId` for the default conversation). */
  currentConversationId?: string | null;
  createTime: string;
  updateTime: string;
}

export interface AppVersionVO {
  id: string;
  versionNo: number;
  summary: string | null;
  parentVersionId: string | null;
  runId: string | null;
  treeHash: string;
  fileCount: number;
  sizeBytes: number;
  active: boolean;
  createTime: string;
}

export interface DeleteVersionResult {
  deletedVersionId: string;
  deletedVersionNo: number;
  activeVersionId: string | null;
  activeVersionNo: number | null;
  /** Remaining versions renumbered `0..N-1`, ascending. */
  versions: AppVersionVO[];
}

export interface AppConversationVO {
  id: string;
  seqNo: number;
  title: string;
  current: boolean;
  messageCount: number;
  /** Skill mounts persisted for this conversation (always an array). */
  skillIds: string[];
  /** MCP config mounts persisted for this conversation (always an array). */
  mcpConfigIds: string[];
  createTime?: string | null;
  updateTime?: string | null;
}

export interface WorkspaceFileVO {
  name: string;
  path: string;
  directory: boolean;
  size: number;
  note?: string | null;
  children?: WorkspaceFileVO[];
}

export interface ChatMessageVO {
  id: string;
  roomId?: string;
  senderType: 'USER' | 'AGENT' | 'SYSTEM' | string;
  senderId?: string;
  senderName?: string | null;
  senderAvatar?: string | null;
  content?: string | null;
  toolEvents?: string | null;
  runId?: string | null;
  attachments?: AppAttachmentVO[] | null;
  capabilities?: AppCapabilitySnapshot | null;
  /** Conversation the message belongs to (absent for legacy rows). */
  conversationId?: string | null;
  createTime?: string | null;
}

export interface AppRunEvent {
  appId?: string;
  runId?: string;
  seq: number;
  type: AppEventType;
  agentId?: string;
  name?: string;
  payload: Record<string, unknown>;
  timestamp?: string;
}

export interface CreateAppPayload {
  name?: string;
  prompt?: string;
  template?: string;
  templateId?: string;
}

export interface CreateAppResult {
  appId: string;
  name?: string;
  template?: string;
  templateName?: string | null;
  versionId?: string;
  versionNo?: number;
  runId?: string | null;
  preview?: PreviewVO;
}

export interface SubmitRunPayload {
  prompt: string;
  baseVersionId?: string;
  clientRequestId?: string;
  /** Skill mounts for this run (replaces the conversation mounts when provided). */
  skillIds: string[];
  /** MCP config mounts for this run (replaces the conversation mounts when provided). */
  mcpConfigIds: string[];
  /** Uploaded image attachments for this run, in display order. */
  attachmentIds: string[];
  /** Optional failed-run id whose draft should be restored as the starting files. */
  draftRunId?: string;
}

export interface SubmitRunResult {
  runId: string;
  status: AppRunStatus;
  created?: boolean;
}

export interface CancelRunResult {
  runId: string;
  status: AppRunStatus;
}

export interface ActivateVersionResult {
  activeVersionId: string;
  preview: PreviewVO;
}

export interface AppTemplateVO {
  id: string;
  name: string;
  sourceAppId?: string | null;
  sourceAppName?: string | null;
  sourceVersionId?: string | null;
  sourceVersionNo?: number | null;
  fileCount?: number | null;
  sizeBytes?: number | null;
  hasThumbnail: boolean;
  createTime?: string | null;
  updateTime?: string | null;
}

export interface CreateAppTemplatePayload {
  name?: string;
}

export interface UpdateAppPayload {
  name: string;
}

/** Optional per-request options shared by the template APIs (abort on unmount). */
export interface AppRequestOptions {
  signal?: AbortSignal;
}

/* -------------------------------------------------------------------------- */
/* API calls                                                                   */
/* -------------------------------------------------------------------------- */

export async function listApps(): Promise<AppSummaryVO[]> {
  const res = await client.get('/apps');
  return (res.data.data ?? []) as AppSummaryVO[];
}

export async function createApp(payload: CreateAppPayload): Promise<CreateAppResult> {
  // Creating an app may prepare the starter / template project, v0 snapshot and
  // runtime container. Template-based creation can take ~360-390s worst case,
  // so it gets a dedicated longer timeout (see docs: 体验模板 §6.6).
  const res = await client.post('/apps', payload, { timeout: CREATE_APP_TIMEOUT_MS });
  return res.data.data as CreateAppResult;
}

export async function getApp(appId: string): Promise<AppDetailVO> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}`);
  return res.data.data as AppDetailVO;
}

export async function updateApp(appId: string, payload: UpdateAppPayload): Promise<AppDetailVO> {
  const res = await client.patch(`/apps/${encodeURIComponent(appId)}`, payload);
  return res.data.data as AppDetailVO;
}

export async function listAppTemplates(): Promise<AppTemplateVO[]> {
  const res = await client.get('/app-templates');
  return (res.data.data ?? []) as AppTemplateVO[];
}

/** Template metadata for the experience page header (`GET /app-templates/{id}`). */
export async function getAppTemplate(templateId: string, options: AppRequestOptions = {}): Promise<AppTemplateVO> {
  const res = await client.get(`/app-templates/${encodeURIComponent(templateId)}`, {
    signal: options.signal,
  });
  return res.data.data as AppTemplateVO;
}

/**
 * Ensure (default, `refresh=true`) or observe + renew (`refresh=false`) the
 * shared template preview environment.
 *
 * - ensure: `GET /app-templates/{id}/preview` (no `refresh` query), long timeout
 *   because the backend may run capacity eviction before returning.
 * - read-only: `GET /app-templates/{id}/preview?refresh=false`, default timeout
 *   (health probe <= 2s).
 */
export async function getAppTemplatePreview(
  templateId: string,
  refresh = true,
  options: AppRequestOptions = {},
): Promise<AppTemplatePreviewVO> {
  const res = await client.get(`/app-templates/${encodeURIComponent(templateId)}/preview`, {
    ...(refresh ? { timeout: LONG_TIMEOUT_MS } : { params: { refresh: 'false' } }),
    signal: options.signal,
  });
  return res.data.data as AppTemplatePreviewVO;
}

export async function createAppTemplateFromApp(
  appId: string,
  payload: CreateAppTemplatePayload = {},
): Promise<AppTemplateVO> {
  // Saving a template captures the homepage screenshot in the runtime container and can
  // take tens of seconds when the preview has to be started first.
  const res = await client.post(`/apps/${encodeURIComponent(appId)}/templates`, payload, {
    timeout: LONG_TIMEOUT_MS,
  });
  return res.data.data as AppTemplateVO;
}

export function appTemplateThumbnailUrl(templateId: string, cacheKey?: string | null): string {
  const params = new URLSearchParams();
  if (cacheKey) {
    params.set('v', cacheKey);
  }
  if (typeof window !== 'undefined') {
    try {
      const token = window.localStorage.getItem('satoken');
      if (token) {
        params.set('satoken', token);
      }
    } catch {
      // localStorage may be unavailable (private mode / SSR); the endpoint will return 401.
    }
  }
  const query = params.toString();
  return `/api/hh/app-templates/${encodeURIComponent(templateId)}/thumbnail${query ? `?${query}` : ''}`;
}

export async function deleteApp(appId: string): Promise<void> {
  await client.delete(`/apps/${encodeURIComponent(appId)}`);
}

export async function listAppMessages(appId: string): Promise<ChatMessageVO[]> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/messages`, { timeout: 30_000 });
  return (res.data.data ?? []) as ChatMessageVO[];
}

export async function submitAppRun(appId: string, payload: SubmitRunPayload): Promise<SubmitRunResult> {
  const res = await client.post(`/apps/${encodeURIComponent(appId)}/runs`, payload, { timeout: 30_000 });
  return res.data.data as SubmitRunResult;
}

/**
 * Upload one dialog image (`POST /apps/{appId}/attachments`, multipart field
 * `file`). The backend validates the real image type and the 5MB limit.
 */
export async function uploadAppAttachment(appId: string, file: File): Promise<AppAttachmentVO> {
  const form = new FormData();
  form.append('file', file);
  const res = await client.post(`/apps/${encodeURIComponent(appId)}/attachments`, form, {
    // The client instance defaults to `application/json`; without this override
    // axios would serialize the FormData to JSON before the browser can add the
    // multipart boundary.
    headers: { 'Content-Type': 'multipart/form-data' },
  });
  return res.data.data as AppAttachmentVO;
}

/** Best-effort cleanup for an uploaded image that will not be sent. */
export async function deleteAppAttachment(appId: string, attachmentId: string): Promise<void> {
  await client.delete(
    `/apps/${encodeURIComponent(appId)}/attachments/${encodeURIComponent(attachmentId)}`,
  );
}

/**
 * Persist the Skill / MCP mounts of one conversation
 * (`PUT /apps/{appId}/conversations/{conversationId}/capabilities`). Returns
 * the authoritative conversation list (same shape as create / activate).
 */
export async function updateAppConversationCapabilities(
  appId: string,
  conversationId: string,
  payload: UpdateConversationCapabilitiesPayload,
): Promise<AppConversationVO[]> {
  const res = await client.put(
    `/apps/${encodeURIComponent(appId)}/conversations/${encodeURIComponent(conversationId)}/capabilities`,
    payload,
  );
  return (res.data.data ?? []) as AppConversationVO[];
}

export async function listAppRuns(appId: string, limit = 20): Promise<AppRunVO[]> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/runs`, { params: { limit } });
  return (res.data.data ?? []) as AppRunVO[];
}

export async function getAppRun(appId: string, runId: string): Promise<AppRunDetailVO> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/runs/${encodeURIComponent(runId)}`);
  return res.data.data as AppRunDetailVO;
}

export async function cancelAppRun(appId: string, runId: string): Promise<CancelRunResult> {
  const res = await client.post(`/apps/${encodeURIComponent(appId)}/runs/${encodeURIComponent(runId)}/cancel`, undefined, {
    timeout: 30_000,
  });
  return res.data.data as CancelRunResult;
}

export async function getAppPreview(appId: string): Promise<PreviewVO> {
  // `GET /preview` ensures/recovers the runtime container; the first npm ci can
  // take a while, so this endpoint gets a much longer timeout than normal REST.
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/preview`, { timeout: LONG_TIMEOUT_MS });
  return res.data.data as PreviewVO;
}

export async function listAppVersions(appId: string): Promise<AppVersionVO[]> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/versions`);
  return (res.data.data ?? []) as AppVersionVO[];
}

export async function activateAppVersion(appId: string, versionId: string): Promise<ActivateVersionResult> {
  // Switching restores the snapshot, may reinstall dependencies and restart the
  // dev server before the health check completes.
  const res = await client.post(
    `/apps/${encodeURIComponent(appId)}/versions/${encodeURIComponent(versionId)}/activate`,
    undefined,
    { timeout: LONG_TIMEOUT_MS },
  );
  return res.data.data as ActivateVersionResult;
}

export async function deleteAppVersion(appId: string, versionId: string): Promise<DeleteVersionResult> {
  // Deleting moves the remaining snapshots on disk and renumbers versions, so
  // it shares the long-running budget with activation.
  const res = await client.delete(
    `/apps/${encodeURIComponent(appId)}/versions/${encodeURIComponent(versionId)}`,
    { timeout: LONG_TIMEOUT_MS },
  );
  return res.data.data as DeleteVersionResult;
}

export async function listAppConversations(appId: string): Promise<AppConversationVO[]> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/conversations`);
  return (res.data.data ?? []) as AppConversationVO[];
}

export async function createAppConversation(appId: string): Promise<AppConversationVO[]> {
  const res = await client.post(`/apps/${encodeURIComponent(appId)}/conversations`, undefined, {
    timeout: LONG_TIMEOUT_MS,
  });
  return (res.data.data ?? []) as AppConversationVO[];
}

export async function activateAppConversation(
  appId: string,
  conversationId: string,
): Promise<AppConversationVO[]> {
  const res = await client.post(
    `/apps/${encodeURIComponent(appId)}/conversations/${encodeURIComponent(conversationId)}/activate`,
    undefined,
    { timeout: LONG_TIMEOUT_MS },
  );
  return (res.data.data ?? []) as AppConversationVO[];
}

/**
 * Permanently delete one non-default conversation
 * (`DELETE /apps/{appId}/conversations/{conversationId}`). Returns the refreshed conversation
 * list; the server falls back to the default conversation when the deleted one was current.
 */
export async function deleteAppConversation(
  appId: string,
  conversationId: string,
): Promise<AppConversationVO[]> {
  const res = await client.delete(
    `/apps/${encodeURIComponent(appId)}/conversations/${encodeURIComponent(conversationId)}`,
    { timeout: LONG_TIMEOUT_MS },
  );
  return (res.data.data ?? []) as AppConversationVO[];
}

export async function listAppFiles(appId: string): Promise<WorkspaceFileVO[]> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/files`);
  return (res.data.data ?? []) as WorkspaceFileVO[];
}

export async function readAppFile(appId: string, path: string): Promise<string> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}/file`, { params: { path } });
  return (res.data.data ?? '') as string;
}

export async function saveAppFileNote(appId: string, path: string, note: string): Promise<void> {
  await client.post(`/apps/${encodeURIComponent(appId)}/notes`, { path, note });
}

export function downloadAppFileUrl(appId: string, path: string): string {
  const query = new URLSearchParams({ path }).toString();
  return `/api/hh/apps/${encodeURIComponent(appId)}/download?${query}`;
}

/**
 * Authenticated URL for an uploaded dialog image. `<img>` cannot send the
 * `satoken` header, so the token travels as the `satoken` query parameter
 * (same convention as template thumbnails and EventSource).
 */
export function appAttachmentUrl(appId: string, attachmentId: string): string {
  const params = new URLSearchParams();
  if (typeof window !== 'undefined') {
    try {
      const token = window.localStorage.getItem('satoken');
      if (token) {
        params.set('satoken', token);
      }
    } catch {
      // localStorage may be unavailable (private mode / SSR); the endpoint will return 401.
    }
  }
  const query = params.toString();
  return `/api/hh/apps/${encodeURIComponent(appId)}/attachments/${encodeURIComponent(attachmentId)}${query ? `?${query}` : ''}`;
}
