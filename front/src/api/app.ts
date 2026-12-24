import { LONG_TIMEOUT_MS } from './client';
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

export interface PreviewVO {
  status: PreviewStatus;
  url: string;
  port: number | null;
  activeVersionId: string | null;
  lastError: string | null;
}

export interface AppSummaryVO {
  id: string;
  name: string;
  template: string;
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
  prompt: string;
  status: AppRunStatus;
  phase?: string | null;
  baseVersionId?: string | null;
  resultVersionId?: string | null;
  resultVersionNo?: number | null;
  errorCode?: string | null;
  errorMessage?: string | null;
  modelName?: string | null;
  verification?: VerifyResult | null;
  createTime?: string | null;
  startTime?: string | null;
  endTime?: string | null;
}

export type AppRunDetailVO = AppRunVO;

export interface AppDetailVO {
  id: string;
  name: string;
  template: string;
  activeVersionId: string | null;
  activeVersionNo: number | null;
  defaultModelReady: boolean;
  currentRun: AppRunVO | null;
  latestRun: AppRunVO | null;
  preview: PreviewVO;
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
}

export interface CreateAppResult {
  appId: string;
  name?: string;
  versionId?: string;
  versionNo?: number;
  runId?: string | null;
  preview?: PreviewVO;
}

export interface SubmitRunPayload {
  prompt: string;
  baseVersionId?: string;
  clientRequestId?: string;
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

/* -------------------------------------------------------------------------- */
/* API calls                                                                   */
/* -------------------------------------------------------------------------- */

export async function listApps(): Promise<AppSummaryVO[]> {
  const res = await client.get('/apps');
  return (res.data.data ?? []) as AppSummaryVO[];
}

export async function createApp(payload: CreateAppPayload): Promise<CreateAppResult> {
  // Creating an app may prepare the starter, v0 snapshot and runtime container.
  const res = await client.post('/apps', payload, { timeout: LONG_TIMEOUT_MS });
  return res.data.data as CreateAppResult;
}

export async function getApp(appId: string): Promise<AppDetailVO> {
  const res = await client.get(`/apps/${encodeURIComponent(appId)}`);
  return res.data.data as AppDetailVO;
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
