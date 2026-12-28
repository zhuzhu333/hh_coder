'use client';

import Link from 'next/link';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  ArrowLeft,
  BookmarkPlus,
  Check,
  ExternalLink,
  FileCode2,
  GitBranch,
  History,
  Loader2,
  MessageSquarePlus,
  PanelLeftClose,
  PanelLeftOpen,
  PanelRightClose,
  PanelRightOpen,
  Pencil,
  RefreshCw,
  Send,
  Sparkles,
  Square,
  Trash2,
  X,
} from 'lucide-react';
import {
  activateAppConversation,
  activateAppVersion,
  cancelAppRun,
  createAppConversation,
  createAppTemplateFromApp,
  deleteAppConversation,
  deleteAppVersion,
  deleteAppAttachment,
  getApp,
  getAppPreview,
  getAppRun,
  listAppConversations,
  listAppFiles,
  listAppMessages,
  listAppRuns,
  listAppVersions,
  readAppFile,
  saveAppFileNote,
  submitAppRun,
  updateApp,
  updateAppConversationCapabilities,
  uploadAppAttachment,
  type AppAttachmentVO,
  type AppCapabilitySnapshot,
  type AppConversationVO,
  type AppDetailVO,
  type AppRunEvent,
  type AppRunStatus,
  type AppRunVO,
  type AppVersionVO,
  type ChatMessageVO,
  type PreviewStatus,
  type PreviewVO,
  type WorkspaceFileVO,
} from '@/api/app';
import { apiErrorCode, apiErrorMessage } from '@/api/client';
import { listMcpConfigs, type McpConfigVO } from '@/api/mcp-config';
import { listSkillPackages, type SkillPackageVO } from '@/api/skill-package';
import { useAppRunEvents, type RunFinishedPayload } from '@/hooks/useAppRunEvents';
import {
  applyRunEvent,
  createRunTimelineState,
  isTerminalRunStatus,
  phaseLabel,
  previewStatusLabel,
  previewStatusTone,
  runIdOf,
  runStatusLabel,
  runStatusTone,
  runWaitingHint,
  type RunTimelineState,
} from '@/lib/app-events';
import { resolvePreviewUrl } from '@/lib/preview';
import { hasAgentMessageForRun, mergeAppMessages, type OptimisticUserMessage } from '@/lib/messages';
import { FilesPanel } from './FilesPanel';
import { MessageList, type LiveAgentBubble } from './MessageList';
import { PreviewFrame } from './PreviewFrame';
import { RunsPanel } from './RunsPanel';
import { VersionsPanel } from './VersionsPanel';
import {
  ComposerImagePreviews,
  ComposerMounts,
  ComposerToolbar,
  type ComposerListStatus,
  type ComposerToolOption,
  type PendingImage,
} from './ComposerTools';
import { Modal } from '@/components/ui/Modal';

type PanelTab = 'versions' | 'runs' | 'files';

const PANEL_TAB_LABELS: Record<PanelTab, string> = {
  versions: '版本',
  runs: '运行',
  files: '文件',
};

const IMAGE_ACCEPT_TYPES = ['image/png', 'image/jpeg', 'image/webp', 'image/gif'];
const MAX_IMAGE_BYTES = 5 * 1024 * 1024;
const MAX_IMAGES = 4;

const IMAGE_FORMAT_ERROR = '仅支持 PNG、JPEG、WebP、GIF 格式的图片。';
const IMAGE_SIZE_ERROR = '单张图片不能超过 5MB。';
const IMAGE_COUNT_ERROR = '每次最多添加 4 张图片。';
const IMAGE_VISION_ERROR = '当前默认模型不支持图片输入，无法添加图片。请先到「模型配置」开启“图片输入”。';
const IMAGE_UPLOADING_ERROR = '图片正在上传，请稍候再发送';

interface BannerState {
  kind: 'error' | 'info';
  message: string;
  action?: 'models';
}

interface ActiveRunState {
  id: string;
  prompt: string;
  status: AppRunStatus | null;
  phase: string | null;
}

const RUN_STATUS_SET = new Set<string>([
  'QUEUED',
  'PREPARING',
  'RUNNING',
  'VERIFYING',
  'SAVING',
  'SUCCEEDED',
  'FAILED',
  'TIMED_OUT',
  'CANCELLED',
]);
const PREVIEW_STATUS_SET = new Set<string>(['STOPPED', 'STARTING', 'RUNNING', 'ERROR']);

function newClientRequestId(): string {
  try {
    if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
      return crypto.randomUUID();
    }
  } catch {
    // fall through to the timestamp-based id
  }
  return `req-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function defaultFailureMessage(status: string | null | undefined): string {
  switch (status) {
    case 'CANCELLED':
      return '已停止构建，应用已恢复到上一个版本';
    case 'TIMED_OUT':
      return '运行超时，应用已恢复到上一个版本，可重新提交';
    case 'FAILED':
      return '构建失败，应用已恢复到上一个版本，请查看运行过程后重试';
    default:
      return '运行未成功完成，应用已恢复到上一个版本，请重试';
  }
}

/**
 * Conversation switch/create failures: `A020002` (the per-app lock is held by
 * another mutating operation) gets a plain, actionable message; everything else
 * keeps the API message / fallback.
 */
function conversationErrorMessage(error: unknown, fallback: string): string {
  if (apiErrorCode(error) === 'A020002') {
    return '应用正在执行其他操作，请稍后重试';
  }
  return apiErrorMessage(error, fallback);
}

/** Conversation deletion failures with actionable messages for its specific error codes. */
function deleteConversationErrorMessage(error: unknown): string {
  const code = apiErrorCode(error);
  if (code === 'A020001') {
    return '应用正在构建中，请等待当前运行结束后再删除会话';
  }
  if (code === 'A020002') {
    return '应用正在执行其他操作，请稍后重试';
  }
  if (code === 'A020015') {
    return '会话不存在或已删除';
  }
  if (code === 'A020020') {
    return '默认会话不可删除';
  }
  return apiErrorMessage(error, '删除会话失败，请稍后重试');
}

/** Current conversation: explicit `current` flag, then fallback id, then first. */
function pickCurrentConversation(
  list: AppConversationVO[],
  fallbackId?: string | null,
): AppConversationVO | null {
  for (const item of list) {
    if (item.current) {
      return item;
    }
  }
  if (fallbackId) {
    const byId = list.find((item) => item.id === fallbackId);
    if (byId) {
      return byId;
    }
  }
  return list.length > 0 ? list[0] : null;
}

function createPreviewUrl(file: File): string | null {
  try {
    if (typeof URL !== 'undefined' && typeof URL.createObjectURL === 'function') {
      return URL.createObjectURL(file);
    }
  } catch {
    // jsdom / restricted environments: fall back to a placeholder thumbnail.
  }
  return null;
}

function revokePreviewUrl(url: string | null): void {
  if (!url) {
    return;
  }
  try {
    if (typeof URL !== 'undefined' && typeof URL.revokeObjectURL === 'function') {
      URL.revokeObjectURL(url);
    }
  } catch {
    // ignore revoke failures
  }
}

/** Best-effort server cleanup for an uploaded image that will not be sent. */
function cleanupAttachment(appId: string, attachmentId: string): void {
  try {
    const result = deleteAppAttachment(appId, attachmentId);
    if (result && typeof (result as Promise<void>).catch === 'function') {
      void (result as Promise<void>).catch(() => {});
    }
  } catch {
    // cleanup is best-effort: ignore failures
  }
}

function buildCapabilitySnapshot(
  skillIds: string[],
  mcpConfigIds: string[],
  skillNames: Map<string, string>,
  mcpNames: Map<string, string>,
): AppCapabilitySnapshot | null {
  if (skillIds.length === 0 && mcpConfigIds.length === 0) {
    return null;
  }
  return {
    skills: skillIds.map((id) => ({ id, name: skillNames.get(id) ?? id })),
    mcpConfigs: mcpConfigIds.map((id) => ({ id, name: mcpNames.get(id) ?? id })),
  };
}

function countFiles(nodes: WorkspaceFileVO[]): number {
  return nodes.reduce((total, node) => {
    if (node.directory) {
      return total + countFiles(node.children ?? []);
    }
    return total + 1;
  }, 0);
}

function updateFileNote(nodes: WorkspaceFileVO[], path: string, note: string): WorkspaceFileVO[] {
  return nodes.map((node) => {
    if (node.path === path) {
      return { ...node, note };
    }
    if (node.directory && node.children && node.children.length > 0) {
      return { ...node, children: updateFileNote(node.children, path, note) };
    }
    return node;
  });
}

interface PreviewEnsureState {
  /** Bumped when a new app is loaded so stale polling loops stop touching state. */
  generation: number;
  inFlight: boolean;
  reloadQueued: boolean;
  timer: ReturnType<typeof setTimeout> | null;
  resume: (() => void) | null;
}

/** Abort a pending STARTING poll wait (unmount / app change). */
function cancelPreviewWait(state: PreviewEnsureState): void {
  if (state.timer) {
    clearTimeout(state.timer);
    state.timer = null;
  }
  const resume = state.resume;
  state.resume = null;
  if (resume) {
    resume();
  }
}

interface WorkbenchProps {
  appId: string;
}

/**
 * Atoms-style application workbench: preview-first main area (sandboxed iframe
 * in a browser frame), collapsible natural-language build panel on the left,
 * and a versions / runs / files panel on the right. All state is restored from
 * the backend on refresh; nothing is kept only in React memory.
 */
export function Workbench({ appId }: WorkbenchProps) {
  /* ----------------------------- core state ----------------------------- */
  const [reloadKey, setReloadKey] = useState(0);
  const [loading, setLoading] = useState(true);
  const [loaded, setLoaded] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [notFound, setNotFound] = useState(false);

  const [detail, setDetail] = useState<AppDetailVO | null>(null);
  const [messages, setMessages] = useState<ChatMessageVO[]>([]);
  const [versions, setVersions] = useState<AppVersionVO[]>([]);
  const [runs, setRuns] = useState<AppRunVO[]>([]);
  const [conversations, setConversations] = useState<AppConversationVO[]>([]);
  const [files, setFiles] = useState<WorkspaceFileVO[]>([]);
  const [filesLoading, setFilesLoading] = useState(false);
  const [filesError, setFilesError] = useState<string | null>(null);

  const [preview, setPreview] = useState<PreviewVO | null>(null);
  const [previewKey, setPreviewKey] = useState(0);
  const [previewBusy, setPreviewBusy] = useState(false);

  const [activeRun, setActiveRun] = useState<ActiveRunState | null>(null);
  const [selectedRunId, setSelectedRunId] = useState<string | null>(null);
  const [timelines, setTimelines] = useState<Record<string, RunTimelineState>>({});
  const [optimistic, setOptimistic] = useState<OptimisticUserMessage | null>(null);
  const [banner, setBanner] = useState<BannerState | null>(null);

  const [panelTab, setPanelTab] = useState<PanelTab>('versions');
  const [buildCollapsed, setBuildCollapsed] = useState(false);
  const [sidePanelCollapsed, setSidePanelCollapsed] = useState(false);
  const [prompt, setPrompt] = useState('');
  const [resumeDraftRunId, setResumeDraftRunId] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [switchingVersionId, setSwitchingVersionId] = useState<string | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<AppVersionVO | null>(null);
  const [deletingVersionId, setDeletingVersionId] = useState<string | null>(null);
  const [deleteError, setDeleteError] = useState<string | null>(null);
  const [conversationBusy, setConversationBusy] = useState(false);
  const [deleteConversationTarget, setDeleteConversationTarget] = useState<AppConversationVO | null>(null);
  const [deletingConversationId, setDeletingConversationId] = useState<string | null>(null);
  const [deleteConversationError, setDeleteConversationError] = useState<string | null>(null);
  const [renaming, setRenaming] = useState(false);
  const [nameDraft, setNameDraft] = useState('');
  const [nameSaving, setNameSaving] = useState(false);
  const [templateModalOpen, setTemplateModalOpen] = useState(false);
  const [templateName, setTemplateName] = useState('');
  const [templateSaving, setTemplateSaving] = useState(false);
  const [templateError, setTemplateError] = useState<string | null>(null);

  const [selectedFilePath, setSelectedFilePath] = useState<string | null>(null);
  const [fileContent, setFileContent] = useState<string | null>(null);
  const [fileContentLoading, setFileContentLoading] = useState(false);
  const [fileContentError, setFileContentError] = useState<string | null>(null);
  const [fileNote, setFileNote] = useState('');
  const [noteSaving, setNoteSaving] = useState(false);
  const [noteMessage, setNoteMessage] = useState<string | null>(null);
  const [noteError, setNoteError] = useState<string | null>(null);

  const [skillPackages, setSkillPackages] = useState<SkillPackageVO[]>([]);
  const [mcpConfigs, setMcpConfigs] = useState<McpConfigVO[]>([]);
  const [skillListStatus, setSkillListStatus] = useState<ComposerListStatus>('loading');
  const [mcpListStatus, setMcpListStatus] = useState<ComposerListStatus>('loading');
  const [selectedSkillIds, setSelectedSkillIds] = useState<string[]>([]);
  const [selectedMcpIds, setSelectedMcpIds] = useState<string[]>([]);
  const [pendingImages, setPendingImages] = useState<PendingImage[]>([]);

  /* ------------------------------- refs --------------------------------- */
  const mountedRef = useRef(true);
  const detailRef = useRef<AppDetailVO | null>(null);
  /** Id of the run currently executing on this page; `null` during historical replays. */
  const activeRunIdRef = useRef<string | null>(null);
  const selectedPathRef = useRef<string | null>(null);
  const promptInputRef = useRef<HTMLTextAreaElement | null>(null);
  const streamRunIdRef = useRef<string | null>(null);
  const finishedHandledRef = useRef<Set<string>>(new Set());
  const pendingImagesRef = useRef<PendingImage[]>([]);
  const removedImageKeysRef = useRef<Set<string>>(new Set());
  const draftGenerationRef = useRef(0);
  const capabilityQueueRef = useRef<Promise<void>>(Promise.resolve());
  const capabilitySeqRef = useRef(0);
  const currentConversationIdRef = useRef<string | null>(null);
  const confirmedCapabilitiesRef = useRef<{
    conversationId: string | null;
    skillIds: string[];
    mcpConfigIds: string[];
  }>({ conversationId: null, skillIds: [], mcpConfigIds: [] });
  const previewStateRef = useRef<PreviewEnsureState>({
    generation: 0,
    inFlight: false,
    reloadQueued: false,
    timer: null,
    resume: null,
  });

  useEffect(() => {
    detailRef.current = detail;
  }, [detail]);

  useEffect(() => {
    activeRunIdRef.current = activeRun?.id ?? null;
  }, [activeRun]);

  useEffect(() => {
    selectedPathRef.current = selectedFilePath;
  }, [selectedFilePath]);

  useEffect(() => {
    mountedRef.current = true;
    const previewState = previewStateRef.current;
    return () => {
      mountedRef.current = false;
      cancelPreviewWait(previewState);
      pendingImagesRef.current.forEach((item) => {
        revokePreviewUrl(item.previewUrl);
        // Uploaded images that were never sent must not become server orphans
        // when the workbench unmounts (navigating away from the app).
        if (!item.uploading && item.attachment) {
          cleanupAttachment(item.appId, item.attachment.id);
        }
      });
      pendingImagesRef.current = [];
    };
  }, []);

  /* --------------------------- preview ensuring -------------------------- */
  /**
   * `GET /apps/{id}/preview` ensures/recovers the runtime container and can
   * take tens of seconds on first start, so it runs with a long timeout and a
   * standalone busy flag instead of blocking the page. While the backend
   * reports STARTING we poll until RUNNING/ERROR. A `reload` request reloads
   * the iframe (same origin/port, so app localStorage is preserved) once the
   * preview is confirmed RUNNING.
   */
  const ensurePreview = useCallback(
    async (options?: { reload?: boolean }): Promise<void> => {
      const state = previewStateRef.current;
      const generation = state.generation;
      if (options?.reload) {
        state.reloadQueued = true;
      }
      if (state.inFlight) {
        return;
      }
      state.inFlight = true;
      setPreviewBusy(true);
      const isStale = () => !mountedRef.current || state.generation !== generation;
      const maxAttempts = 80;
      for (let attempt = 0; attempt < maxAttempts; attempt += 1) {
        if (isStale()) {
          break;
        }
        try {
          const next = await getAppPreview(appId);
          if (isStale()) {
            break;
          }
          if (next && next.status) {
            setPreview(next);
          }
          if (next?.status === 'RUNNING') {
            if (state.reloadQueued) {
              state.reloadQueued = false;
              setPreviewKey((key) => key + 1);
            }
            break;
          }
          if (next?.status === 'STARTING') {
            // The runtime is still booting (the first npm ci can be slow): wait
            // briefly and ask the backend again until RUNNING / ERROR. A reload
            // requested meanwhile is consumed as soon as the preview is up.
            await new Promise<void>((resolve) => {
              state.resume = resolve;
              state.timer = setTimeout(() => {
                state.timer = null;
                state.resume = null;
                resolve();
              }, 1500);
            });
            continue;
          }
          state.reloadQueued = false;
          break;
        } catch (error) {
          if (isStale()) {
            break;
          }
          const message = apiErrorMessage(error, '预览服务暂不可用，请稍后重试');
          setPreview((prev) => ({
            status: 'ERROR',
            url: prev?.url ?? '',
            port: prev?.port ?? null,
            activeVersionId: prev?.activeVersionId ?? detailRef.current?.activeVersionId ?? null,
            lastError: message,
          }));
          state.reloadQueued = false;
          break;
        }
      }
      if (state.generation === generation) {
        state.inFlight = false;
        if (mountedRef.current) {
          setPreviewBusy(false);
        }
      }
    },
    [appId],
  );

  /* ----------------------------- file loading ---------------------------- */
  const loadFiles = useCallback(
    async (options?: { refreshSelected?: boolean }): Promise<void> => {
      setFilesLoading(true);
      setFilesError(null);
      try {
        const list = await listAppFiles(appId);
        if (!mountedRef.current) {
          return;
        }
        setFiles(Array.isArray(list) ? list : []);
        const openPath = options?.refreshSelected ? selectedPathRef.current : null;
        if (openPath) {
          try {
            const text = await readAppFile(appId, openPath);
            if (mountedRef.current && selectedPathRef.current === openPath) {
              setFileContent(text);
              setFileContentError(null);
            }
          } catch {
            // Keep showing the previous content; the user can re-open the file.
          }
        }
      } catch (error) {
        if (mountedRef.current) {
          setFilesError(apiErrorMessage(error, '应用文件列表加载失败，请稍后重试'));
        }
      } finally {
        if (mountedRef.current) {
          setFilesLoading(false);
        }
      }
    },
    [appId],
  );

  /* ---------------------------- full refresh ----------------------------- */
  const refreshAll = useCallback(
    async (options?: { reloadPreview?: boolean }): Promise<void> => {
      try {
        const [freshDetail, freshMessages, freshVersions, freshRuns, freshConversations] = await Promise.all([
          getApp(appId),
          listAppMessages(appId),
          listAppVersions(appId),
          listAppRuns(appId),
          listAppConversations(appId),
        ]);
        if (!mountedRef.current) {
          return;
        }
        setDetail(freshDetail);
        setMessages(Array.isArray(freshMessages) ? freshMessages : []);
        setVersions(Array.isArray(freshVersions) ? freshVersions : []);
        setRuns(Array.isArray(freshRuns) ? freshRuns : []);
        setConversations(Array.isArray(freshConversations) ? freshConversations : []);
        if (freshDetail.preview) {
          setPreview(freshDetail.preview);
        }
        const currentId = runIdOf(freshDetail.currentRun);
        if (currentId) {
          setActiveRun({
            id: currentId,
            prompt: freshDetail.currentRun?.prompt ?? '',
            status: freshDetail.currentRun?.status ?? null,
            phase: freshDetail.currentRun?.phase ?? null,
          });
          setSelectedRunId(currentId);
        } else {
          setActiveRun(null);
        }
        void loadFiles({ refreshSelected: true });
        if (options?.reloadPreview !== false) {
          void ensurePreview({ reload: true });
        }
      } catch {
        // Keep the current view; the safety poll or a manual refresh will retry.
      }
    },
    [appId, ensurePreview, loadFiles],
  );

  /* ----------------------------- SSE events ------------------------------ */
  const handleRunEvent = useCallback((event: AppRunEvent) => {
    const runId = event.runId || streamRunIdRef.current || 'active';
    setTimelines((prev) => {
      const current = prev[runId] ?? createRunTimelineState(runId);
      const next = applyRunEvent(current, event);
      if (next === current) {
        return prev;
      }
      return { ...prev, [runId]: next };
    });
    if (event.type === 'preview_status') {
      // Only a live run's preview status may drive the iframe. Historical runs are
      // replayed from the persisted event log, where old preview URLs (for example a
      // previous public-gateway origin, or an old port) may no longer be valid; those
      // events must update the timeline only and never replace the preview ensured from
      // the current app detail.
      const eventRunId = event.runId ?? streamRunIdRef.current;
      const liveRunId = activeRunIdRef.current;
      if (!liveRunId || eventRunId !== liveRunId) {
        return;
      }
      const payload = event.payload ?? {};
      const statusRaw = typeof payload.status === 'string' ? payload.status : null;
      if (statusRaw && PREVIEW_STATUS_SET.has(statusRaw)) {
        const status = statusRaw as PreviewStatus;
        const url = typeof payload.url === 'string' && payload.url ? payload.url : null;
        const port = typeof payload.port === 'number' && Number.isFinite(payload.port) ? payload.port : null;
        const error =
          (typeof payload.error === 'string' && payload.error) ||
          (typeof payload.lastError === 'string' && payload.lastError) ||
          null;
        setPreview((prev) => ({
          status,
          url: url ?? prev?.url ?? '',
          port: port ?? prev?.port ?? null,
          activeVersionId: prev?.activeVersionId ?? detailRef.current?.activeVersionId ?? null,
          lastError: error,
        }));
        if (status === 'RUNNING') {
          setPreviewKey((key) => key + 1);
        }
      }
    }
  }, []);

  const handleRunFinished = useCallback(
    (runId: string, payload: RunFinishedPayload) => {
      if (finishedHandledRef.current.has(runId)) {
        return;
      }
      finishedHandledRef.current.add(runId);
      const status =
        typeof payload.status === 'string' && RUN_STATUS_SET.has(payload.status)
          ? (payload.status as AppRunStatus)
          : null;
      setActiveRun((prev) => (prev && prev.id === runId ? null : prev));
      setSelectedRunId(runId);
      setOptimistic(null);
      setCancelling(false);
      if (status === 'SUCCEEDED') {
        setBanner(null);
      } else if (status === 'CANCELLED') {
        setBanner({ kind: 'info', message: payload.errorMessage || defaultFailureMessage(status) });
      } else {
        setBanner({ kind: 'error', message: payload.errorMessage || defaultFailureMessage(status) });
      }
      void refreshAll({ reloadPreview: true });
    },
    [refreshAll],
  );

  /**
   * Safety net for cancelled/finished runs when the SSE stream is unavailable:
   * poll the run detail while a run is active and finalize from the terminal
   * run record (also synthesizing a `run_finished` timeline step).
   */
  const handleCompletedRunFromPoll = useCallback(
    (runId: string, run: AppRunVO) => {
      const payload: RunFinishedPayload = {
        status: run.status,
        resultVersionId: run.resultVersionId ?? undefined,
        versionNo: run.resultVersionNo ?? undefined,
        errorCode: run.errorCode ?? undefined,
        errorMessage: run.errorMessage ?? undefined,
      };
      setTimelines((prev) => {
        const current = prev[runId] ?? createRunTimelineState(runId);
        if (current.finished) {
          return prev;
        }
        const synthetic: AppRunEvent = {
          appId,
          runId,
          seq: current.lastSeq + 1,
          type: 'run_finished',
          payload: { ...payload },
          timestamp: run.endTime ?? new Date().toISOString(),
        };
        return { ...prev, [runId]: applyRunEvent(current, synthetic) };
      });
      handleRunFinished(runId, payload);
    },
    [appId, handleRunFinished],
  );

  /* --------------------------- initial data load ------------------------- */
  useEffect(() => {
    let cancelled = false;
    const ps = previewStateRef.current;
    cancelPreviewWait(ps);
    ps.generation += 1;
    ps.inFlight = false;
    ps.reloadQueued = false;
    finishedHandledRef.current = new Set();
    setLoading(true);
    setLoaded(false);
    setLoadError(null);
    setNotFound(false);
    setDetail(null);
    setMessages([]);
    setVersions([]);
    setRuns([]);
    setConversations([]);
    setFiles([]);
    setFilesError(null);
    setFilesLoading(false);
    setPreview(null);
    setPreviewKey(0);
    setPreviewBusy(false);
    setActiveRun(null);
    setSelectedRunId(null);
    setTimelines({});
    setOptimistic(null);
    setBanner(null);
    setPanelTab('versions');
    setBuildCollapsed(false);
    setSidePanelCollapsed(false);
    setPrompt('');
    setResumeDraftRunId(null);
    setSubmitting(false);
    setCancelling(false);
    setSwitchingVersionId(null);
    setDeleteTarget(null);
    setDeletingVersionId(null);
    setDeleteError(null);
    setConversationBusy(false);
    setDeleteConversationTarget(null);
    setDeletingConversationId(null);
    setDeleteConversationError(null);
    setRenaming(false);
    setNameDraft('');
    setNameSaving(false);
    setTemplateModalOpen(false);
    setTemplateName('');
    setTemplateSaving(false);
    setTemplateError(null);
    setSelectedFilePath(null);
    selectedPathRef.current = null;
    setFileContent(null);
    setFileContentLoading(false);
    setFileContentError(null);
    setFileNote('');
    setNoteSaving(false);
    setNoteMessage(null);
    setNoteError(null);
    setSkillPackages([]);
    setMcpConfigs([]);
    setSkillListStatus('loading');
    setMcpListStatus('loading');
    setSelectedSkillIds([]);
    setSelectedMcpIds([]);
    // Drop any draft images from the previous app/reload; already-uploaded ones
    // are cleaned up server-side so they do not become orphans.
    pendingImagesRef.current.forEach((item) => {
      revokePreviewUrl(item.previewUrl);
      if (!item.uploading && item.attachment) {
        cleanupAttachment(item.appId, item.attachment.id);
      }
    });
    pendingImagesRef.current = [];
    setPendingImages([]);
    removedImageKeysRef.current.clear();
    draftGenerationRef.current += 1;
    capabilitySeqRef.current += 1;
    capabilityQueueRef.current = Promise.resolve();
    confirmedCapabilitiesRef.current = { conversationId: null, skillIds: [], mcpConfigIds: [] };

    // Skill / MCP lists power the composer menus only: load them concurrently
    // and best-effort so a failure never blocks the workbench itself.
    void listSkillPackages()
      .then((list) => {
        if (cancelled) {
          return;
        }
        setSkillPackages(Array.isArray(list) ? list : []);
        setSkillListStatus('ready');
      })
      .catch(() => {
        if (cancelled) {
          return;
        }
        setSkillPackages([]);
        setSkillListStatus('error');
      });
    void listMcpConfigs()
      .then((list) => {
        if (cancelled) {
          return;
        }
        setMcpConfigs(Array.isArray(list) ? list : []);
        setMcpListStatus('ready');
      })
      .catch(() => {
        if (cancelled) {
          return;
        }
        setMcpConfigs([]);
        setMcpListStatus('error');
      });

    const load = async () => {
      try {
        const [freshDetail, freshMessages, freshVersions, freshRuns, freshConversations] = await Promise.all([
          getApp(appId),
          listAppMessages(appId),
          listAppVersions(appId),
          listAppRuns(appId),
          listAppConversations(appId),
        ]);
        if (cancelled) {
          return;
        }
        setDetail(freshDetail);
        setMessages(Array.isArray(freshMessages) ? freshMessages : []);
        setVersions(Array.isArray(freshVersions) ? freshVersions : []);
        setRuns(Array.isArray(freshRuns) ? freshRuns : []);
        const nextConversations = Array.isArray(freshConversations) ? freshConversations : [];
        setConversations(nextConversations);
        const initialCurrent = pickCurrentConversation(nextConversations, freshDetail.currentConversationId ?? null);
        const initialSkillIds = initialCurrent?.skillIds ?? [];
        const initialMcpIds = initialCurrent?.mcpConfigIds ?? [];
        setSelectedSkillIds(initialSkillIds);
        setSelectedMcpIds(initialMcpIds);
        currentConversationIdRef.current =
          initialCurrent?.id ?? freshDetail.currentConversationId ?? appId;
        confirmedCapabilitiesRef.current = {
          conversationId: initialCurrent?.id ?? freshDetail.currentConversationId ?? appId,
          skillIds: initialSkillIds,
          mcpConfigIds: initialMcpIds,
        };
        setPreview(freshDetail.preview ?? null);
        const currentId = runIdOf(freshDetail.currentRun);
        const latestId = runIdOf(freshDetail.latestRun);
        if (currentId) {
          setActiveRun({
            id: currentId,
            prompt: freshDetail.currentRun?.prompt ?? '',
            status: freshDetail.currentRun?.status ?? null,
            phase: freshDetail.currentRun?.phase ?? null,
          });
          setSelectedRunId(currentId);
          setPanelTab('runs');
        } else if (latestId) {
          setSelectedRunId(latestId);
          const latestStatus = freshDetail.latestRun?.status;
          if (latestStatus === 'FAILED' || latestStatus === 'TIMED_OUT') {
            setBanner({
              kind: 'error',
              message: freshDetail.latestRun?.errorMessage || defaultFailureMessage(latestStatus),
            });
          } else if (latestStatus === 'CANCELLED') {
            setBanner({
              kind: 'info',
              message: freshDetail.latestRun?.errorMessage || defaultFailureMessage('CANCELLED'),
            });
          }
        }
        setLoaded(true);
        setLoading(false);
      } catch (error) {
        if (cancelled) {
          return;
        }
        const code = apiErrorCode(error);
        setNotFound(code === 'A020004' || code === 'HTTP_404');
        setLoadError(apiErrorMessage(error, '加载应用失败，请稍后重试'));
        setLoading(false);
      }
    };
    void load();
    return () => {
      cancelled = true;
    };
  }, [appId, reloadKey]);

  /* -------------------- ensure preview + load files once ----------------- */
  useEffect(() => {
    if (!loaded) {
      return;
    }
    void ensurePreview();
    void loadFiles();
  }, [loaded, ensurePreview, loadFiles]);

  /* ----------------- safety poll while a run is active ------------------ */
  useEffect(() => {
    if (!activeRun) {
      return;
    }
    const runId = activeRun.id;
    let cancelled = false;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let attempts = 0;
    const poll = async () => {
      if (cancelled || attempts >= 120) {
        return;
      }
      attempts += 1;
      try {
        const run = await getAppRun(appId, runId);
        if (cancelled) {
          return;
        }
        if (run && isTerminalRunStatus(run.status)) {
          handleCompletedRunFromPoll(runId, run);
          return;
        }
      } catch {
        // transient poll failure — retry until the cap
      }
      if (!cancelled) {
        timer = setTimeout(() => void poll(), 2500);
      }
    };
    timer = setTimeout(() => void poll(), 2500);
    return () => {
      cancelled = true;
      if (timer) {
        clearTimeout(timer);
      }
    };
  }, [activeRun, appId, handleCompletedRunFromPoll]);

  /* ---------------------------- derived stream --------------------------- */
  const targetRunId = activeRun?.id ?? selectedRunId ?? null;
  const targetTimeline = targetRunId ? timelines[targetRunId] ?? null : null;
  const detailLatestId = runIdOf(detail?.latestRun ?? null);
  const detailCurrentId = runIdOf(detail?.currentRun ?? null);
  const targetRunFromList = targetRunId ? runs.find((run) => runIdOf(run) === targetRunId) ?? null : null;
  const targetRunFromDetail =
    targetRunId && targetRunId === detailLatestId
      ? detail?.latestRun ?? null
      : targetRunId && targetRunId === detailCurrentId
        ? detail?.currentRun ?? null
        : null;
  const targetRun = targetRunFromList ?? targetRunFromDetail;
  const targetRunStatus = targetTimeline?.status ?? activeRun?.status ?? targetRun?.status ?? null;
  const replayMode = !activeRun && isTerminalRunStatus(targetRunStatus);
  const streamEnabled =
    loaded && Boolean(targetRunId) && !(Boolean(targetTimeline?.finished) && !activeRun);

  useEffect(() => {
    streamRunIdRef.current = targetRunId;
  }, [targetRunId]);

  useAppRunEvents({
    appId,
    runId: targetRunId,
    enabled: streamEnabled,
    initialAfterSeq: targetTimeline?.lastSeq ?? 0,
    replay: replayMode,
    onEvent: handleRunEvent,
    onFinished: (payload) => {
      const runId = streamRunIdRef.current;
      if (runId) {
        handleRunFinished(runId, payload);
      }
    },
  });

  /* ------------------------------ handlers ------------------------------- */
  const running = Boolean(activeRun);

  const currentConversation = conversations.find((item) => item.current) ?? null;
  const currentConversationId =
    currentConversation?.id ?? detail?.currentConversationId ?? conversations[0]?.id ?? null;
  /** Guard against a value that is missing from the option list. */
  const conversationSelectValue = conversations.some((item) => item.id === currentConversationId)
    ? (currentConversationId ?? '')
    : (conversations[0]?.id ?? '');
  const canDeleteConversation = Boolean(currentConversation) && currentConversation?.seqNo !== 0;
  const conversationDeleteDisabled =
    running ||
    submitting ||
    conversationBusy ||
    deletingConversationId !== null ||
    !canDeleteConversation;
  const conversationDeleteTitle = !currentConversation
    ? '暂无可删除的会话'
    : currentConversation.seqNo === 0
      ? '默认会话不可删除'
      : deletingConversationId
        ? '正在删除会话…'
        : running
          ? '应用正在运行，暂不能删除会话'
          : `删除会话「${currentConversation.title}」`;

  const messagesForDisplay = useMemo(() => mergeAppMessages(messages, optimistic), [messages, optimistic]);

  const liveBubble: LiveAgentBubble | null = useMemo(() => {
    if (!activeRun) {
      return null;
    }
    if (hasAgentMessageForRun(messages, activeRun.id)) {
      return null;
    }
    const timeline = timelines[activeRun.id];
    const status = timeline?.status ?? activeRun.status ?? null;
    const phase = timeline?.phase ?? activeRun.phase ?? null;
    const text = timeline?.text ?? '';
    const tools = timeline?.tools ?? [];
    return {
      runId: activeRun.id,
      status,
      phase,
      text,
      tools,
      waitingHint: runWaitingHint(status, phase),
      terminal: isTerminalRunStatus(status),
    };
  }, [activeRun, messages, timelines]);

  /* --------------------- composer capabilities & images ------------------ */
  const activeConversationId = currentConversationId ?? detail?.currentConversationId ?? appId;
  useEffect(() => {
    currentConversationIdRef.current = activeConversationId;
  }, [activeConversationId]);

  const availableSkills = useMemo(
    () => skillPackages.filter((item) => item.enabled !== false),
    [skillPackages],
  );
  const availableMcps = useMemo(
    () => mcpConfigs.filter((item) => item.enabled !== false),
    [mcpConfigs],
  );
  const skillNameById = useMemo(
    () => new Map(availableSkills.map((item) => [item.id, item.name])),
    [availableSkills],
  );
  const mcpNameById = useMemo(
    () => new Map(availableMcps.map((item) => [item.id, item.name])),
    [availableMcps],
  );
  // Conversation IDs that no longer exist in the available list (deleted /
  // disabled Skills or MCP configs) are ignored for rendering and never sent.
  const effectiveSkillIds = useMemo(() => {
    if (skillListStatus !== 'ready') {
      return selectedSkillIds;
    }
    return selectedSkillIds.filter((id) => skillNameById.has(id));
  }, [selectedSkillIds, skillListStatus, skillNameById]);
  const effectiveMcpIds = useMemo(() => {
    if (mcpListStatus !== 'ready') {
      return selectedMcpIds;
    }
    return selectedMcpIds.filter((id) => mcpNameById.has(id));
  }, [selectedMcpIds, mcpListStatus, mcpNameById]);
  // While the option lists are still loading, avoid flashing raw IDs as chip
  // names: show the saved mounts as soon as the list resolves (or, on load
  // failure, fall back to the raw IDs so the user can still see / remove them).
  const mountedSkills = useMemo(() => {
    if (skillListStatus === 'loading') {
      return [];
    }
    return effectiveSkillIds.map((id) => ({ id, name: skillNameById.get(id) ?? id }));
  }, [skillListStatus, effectiveSkillIds, skillNameById]);
  const mountedMcps = useMemo(() => {
    if (mcpListStatus === 'loading') {
      return [];
    }
    return effectiveMcpIds.map((id) => ({ id, name: mcpNameById.get(id) ?? id }));
  }, [mcpListStatus, effectiveMcpIds, mcpNameById]);
  const skillOptions = useMemo<ComposerToolOption[]>(
    () =>
      availableSkills.map((item) => ({ id: item.id, name: item.name, description: item.description ?? null })),
    [availableSkills],
  );
  const mcpOptions = useMemo<ComposerToolOption[]>(
    () =>
      availableMcps.map((item) => ({ id: item.id, name: item.name, description: item.description ?? null })),
    [availableMcps],
  );
  const uploadingCount = useMemo(() => pendingImages.filter((item) => item.uploading).length, [pendingImages]);
  const composerLocked = running || submitting || conversationBusy;

  const updatePendingImages = (updater: (prev: PendingImage[]) => PendingImage[]) => {
    const next = updater(pendingImagesRef.current);
    pendingImagesRef.current = next;
    setPendingImages(next);
  };

  const clearPendingImages = (cleanup: boolean) => {
    const items = pendingImagesRef.current;
    if (items.length === 0) {
      return;
    }
    items.forEach((item) => {
      revokePreviewUrl(item.previewUrl);
      if (item.uploading) {
        removedImageKeysRef.current.add(item.key);
      } else if (cleanup && item.attachment) {
        cleanupAttachment(item.appId, item.attachment.id);
      }
    });
    updatePendingImages(() => []);
  };

  const startImageUpload = (file: File) => {
    const key = `img-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
    const previewUrl = createPreviewUrl(file);
    const generation = draftGenerationRef.current;
    const uploadAppId = appId;
    updatePendingImages((prev) => [
      ...prev,
      { key, fileName: file.name, appId: uploadAppId, previewUrl, uploading: true, attachment: null },
    ]);
    void (async () => {
      try {
        const attachment = await uploadAppAttachment(uploadAppId, file);
        if (!attachment || !attachment.id) {
          throw new Error('图片上传失败，请稍后重试');
        }
        if (!mountedRef.current) {
          cleanupAttachment(uploadAppId, attachment.id);
          return;
        }
        if (generation !== draftGenerationRef.current || removedImageKeysRef.current.has(key)) {
          // The draft was cleared or the image was removed while uploading:
          // clean up the now-orphaned server attachment.
          removedImageKeysRef.current.delete(key);
          revokePreviewUrl(previewUrl);
          cleanupAttachment(uploadAppId, attachment.id);
          return;
        }
        updatePendingImages((prev) =>
          prev.map((item) => (item.key === key ? { ...item, uploading: false, attachment } : item)),
        );
      } catch (error) {
        if (!mountedRef.current) {
          return;
        }
        const removedWhileUploading = removedImageKeysRef.current.delete(key);
        if (removedWhileUploading || generation !== draftGenerationRef.current) {
          return;
        }
        revokePreviewUrl(previewUrl);
        updatePendingImages((prev) => prev.filter((item) => item.key !== key));
        setBanner({ kind: 'error', message: apiErrorMessage(error, '图片上传失败，请稍后重试') });
      }
    })();
  };

  const handleImageFilesSelected = (files: File[]) => {
    if (files.length === 0 || composerLocked) {
      return;
    }
    if (detail && detail.defaultModelSupportsVision === false) {
      setBanner({ kind: 'error', message: IMAGE_VISION_ERROR, action: 'models' });
      return;
    }
    setBanner(null);
    for (const file of files) {
      const type = (file.type || '').toLowerCase();
      if (!IMAGE_ACCEPT_TYPES.includes(type)) {
        setBanner({ kind: 'error', message: IMAGE_FORMAT_ERROR });
        return;
      }
      if (file.size > MAX_IMAGE_BYTES) {
        setBanner({ kind: 'error', message: IMAGE_SIZE_ERROR });
        return;
      }
      if (pendingImagesRef.current.length >= MAX_IMAGES) {
        setBanner({ kind: 'error', message: IMAGE_COUNT_ERROR });
        return;
      }
      startImageUpload(file);
    }
  };

  const handleRemoveImage = (key: string) => {
    if (composerLocked) {
      return;
    }
    const item = pendingImagesRef.current.find((entry) => entry.key === key);
    if (!item) {
      return;
    }
    revokePreviewUrl(item.previewUrl);
    updatePendingImages((prev) => prev.filter((entry) => entry.key !== key));
    if (item.uploading) {
      removedImageKeysRef.current.add(key);
    } else if (item.attachment) {
      cleanupAttachment(item.appId, item.attachment.id);
    }
  };

  const enqueueCapabilitySave = (
    conversationId: string,
    nextSkillIds: string[],
    nextMcpIds: string[],
    prevSkillIds: string[],
    prevMcpIds: string[],
  ) => {
    setSelectedSkillIds(nextSkillIds);
    setSelectedMcpIds(nextMcpIds);
    setBanner(null);
    const seq = capabilitySeqRef.current + 1;
    capabilitySeqRef.current = seq;
    const run = async () => {
      try {
        const list = await updateAppConversationCapabilities(appId, conversationId, {
          skillIds: nextSkillIds,
          mcpConfigIds: nextMcpIds,
        });
        if (!mountedRef.current) {
          return;
        }
        if (currentConversationIdRef.current === conversationId) {
          confirmedCapabilitiesRef.current = {
            conversationId,
            skillIds: nextSkillIds,
            mcpConfigIds: nextMcpIds,
          };
        }
        // Serialized queue: only the newest save for the conversation still on
        // screen may update the conversation list (a stale response from a
        // conversation the user already left must not revert the selection).
        if (
          seq === capabilitySeqRef.current &&
          currentConversationIdRef.current === conversationId &&
          Array.isArray(list)
        ) {
          setConversations(list);
        }
      } catch (error) {
        if (!mountedRef.current || seq !== capabilitySeqRef.current) {
          return;
        }
        // A late failure for a conversation the user already left must neither
        // roll back the new conversation's mounts nor raise an error banner there.
        if (currentConversationIdRef.current !== conversationId) {
          return;
        }
        const confirmed = confirmedCapabilitiesRef.current;
        if (confirmed.conversationId === conversationId) {
          setSelectedSkillIds(confirmed.skillIds);
          setSelectedMcpIds(confirmed.mcpConfigIds);
        } else {
          setSelectedSkillIds(prevSkillIds);
          setSelectedMcpIds(prevMcpIds);
        }
        setBanner({ kind: 'error', message: apiErrorMessage(error, '挂载能力保存失败，请稍后重试') });
      }
    };
    capabilityQueueRef.current = capabilityQueueRef.current.then(run, run);
  };

  const handleToggleSkill = (id: string) => {
    if (composerLocked) {
      return;
    }
    const prevSkills = effectiveSkillIds;
    const prevMcps = effectiveMcpIds;
    const nextSkills = prevSkills.includes(id)
      ? prevSkills.filter((item) => item !== id)
      : [...prevSkills, id];
    enqueueCapabilitySave(activeConversationId, nextSkills, prevMcps, prevSkills, prevMcps);
  };

  const handleToggleMcp = (id: string) => {
    if (composerLocked) {
      return;
    }
    const prevSkills = effectiveSkillIds;
    const prevMcps = effectiveMcpIds;
    const nextMcps = prevMcps.includes(id)
      ? prevMcps.filter((item) => item !== id)
      : [...prevMcps, id];
    enqueueCapabilitySave(activeConversationId, prevSkills, nextMcps, prevSkills, prevMcps);
  };

  const handleSubmit = async () => {
    if (submitting || running || conversationBusy) {
      return;
    }
    if (pendingImagesRef.current.some((item) => item.uploading)) {
      setBanner({ kind: 'error', message: IMAGE_UPLOADING_ERROR });
      return;
    }
    const text = prompt.trim();
    if (detail && detail.defaultModelReady === false) {
      setBanner({ kind: 'error', message: '尚未启用默认模型，请先到「模型配置」启用默认模型后再构建。', action: 'models' });
      return;
    }
    if (!text) {
      setBanner({ kind: 'error', message: '请先描述你想构建或修改的内容。' });
      return;
    }
    const submittedSkills = effectiveSkillIds;
    const submittedMcps = effectiveMcpIds;
    const submittedAttachments = pendingImagesRef.current
      .filter((item) => !item.uploading && item.attachment !== null)
      .map((item) => item.attachment as AppAttachmentVO);
    const submittedAttachmentIds = submittedAttachments.map((item) => item.id);
    const submittedCapabilities = buildCapabilitySnapshot(
      submittedSkills,
      submittedMcps,
      skillNameById,
      mcpNameById,
    );
    setSubmitting(true);
    setBanner(null);
    try {
      const result = await submitAppRun(appId, {
        prompt: text,
        baseVersionId: detail?.activeVersionId ?? undefined,
        clientRequestId: newClientRequestId(),
        skillIds: submittedSkills,
        mcpConfigIds: submittedMcps,
        attachmentIds: submittedAttachmentIds,
        draftRunId: resumeDraftRunId ?? undefined,
      });
      if (!mountedRef.current) {
        return;
      }
      const runId = result.runId;
      const status: AppRunStatus = result.status ?? 'QUEUED';
      const now = new Date().toISOString();
      finishedHandledRef.current.delete(runId);
      setPrompt('');
      setResumeDraftRunId(null);
      // Sent images are now part of the run/message: clear the pending list
      // without deleting their server records; Skill/MCP mounts stay mounted.
      draftGenerationRef.current += 1;
      clearPendingImages(false);
      setOptimistic({
        runId,
        prompt: text,
        createdAt: now,
        attachments: submittedAttachments.length > 0 ? submittedAttachments : null,
        capabilities: submittedCapabilities,
      });
      setActiveRun({ id: runId, prompt: text, status, phase: null });
      setSelectedRunId(runId);
      setPanelTab('runs');
      setRuns((prev) => {
        if (prev.some((run) => runIdOf(run) === runId)) {
          return prev;
        }
        const optimisticRun: AppRunVO = {
          id: runId,
          runId,
          appId,
          prompt: text,
          status,
          phase: null,
          createTime: now,
          startTime: null,
          endTime: null,
          modelName: null,
          attachments: submittedAttachments.length > 0 ? submittedAttachments : null,
          capabilities: submittedCapabilities,
        };
        return [optimisticRun, ...prev];
      });
      // Replace the optimistic user bubble with the persisted message (with
      // its real id / runId) and include the run in history.
      listAppMessages(appId)
        .then((list) => {
          if (mountedRef.current) {
            setMessages(Array.isArray(list) ? list : []);
          }
        })
        .catch(() => {});
      listAppRuns(appId)
        .then((list) => {
          if (mountedRef.current && Array.isArray(list)) {
            setRuns(list);
          }
        })
        .catch(() => {});
      // Let the conversation selector pick up the title derived from the first
      // user prompt of the current conversation.
      listAppConversations(appId)
        .then((list) => {
          if (mountedRef.current && Array.isArray(list)) {
            setConversations(list);
          }
        })
        .catch(() => {});
    } catch (error) {
      if (!mountedRef.current) {
        return;
      }
      const code = apiErrorCode(error);
      if (code === 'A020003') {
        setBanner({ kind: 'error', message: '尚未启用默认模型，请先到「模型配置」启用默认模型后再构建。', action: 'models' });
        setDetail((prev) => (prev ? { ...prev, defaultModelReady: false } : prev));
      } else if (code === 'A020019') {
        // The default model no longer accepts images: keep the draft and the
        // pending images so the user can model-configure or remove them.
        setBanner({
          kind: 'error',
          message: apiErrorMessage(error, '当前默认模型不支持图片输入，请先启用支持图片输入的模型或移除图片'),
          action: 'models',
        });
        setDetail((prev) => (prev ? { ...prev, defaultModelSupportsVision: false } : prev));
      } else if (code === 'A020001') {
        setBanner({ kind: 'error', message: apiErrorMessage(error, '应用正在构建中，请等待当前运行结束或先停止') });
        setPanelTab('runs');
        // Another run is already active (e.g. started in another tab): resync
        // the current run so the UI reflects it and attaches to its stream.
        void refreshAll({ reloadPreview: false });
      } else {
        setBanner({ kind: 'error', message: apiErrorMessage(error, '提交需求失败，请稍后重试') });
      }
    } finally {
      if (mountedRef.current) {
        setSubmitting(false);
      }
    }
  };

  const handleStop = async () => {
    if (!activeRun || cancelling) {
      return;
    }
    const runId = activeRun.id;
    setCancelling(true);
    setBanner(null);
    try {
      const result = await cancelAppRun(appId, runId);
      if (!mountedRef.current) {
        return;
      }
      if (result?.status) {
        setActiveRun((prev) => (prev && prev.id === runId ? { ...prev, status: result.status } : prev));
      }
    } catch (error) {
      if (mountedRef.current) {
        setBanner({ kind: 'error', message: apiErrorMessage(error, '停止运行失败，请稍后重试') });
      }
    } finally {
      if (mountedRef.current) {
        setCancelling(false);
      }
    }
  };

  const handleActivateVersion = async (version: AppVersionVO) => {
    if (switchingVersionId || running || deletingVersionId) {
      return;
    }
    setSwitchingVersionId(version.id);
    setBanner(null);
    try {
      const result = await activateAppVersion(appId, version.id);
      if (!mountedRef.current) {
        return;
      }
      const activeId = result?.activeVersionId ?? version.id;
      setVersions((prev) => prev.map((item) => ({ ...item, active: item.id === activeId })));
      setDetail((prev) =>
        prev ? { ...prev, activeVersionId: activeId, activeVersionNo: version.versionNo } : prev,
      );
      if (result?.preview) {
        setPreview(result.preview);
      }
      // Confirm the preview is running and reload the iframe once it is (same
      // origin/port, so the generated app keeps its localStorage).
      void ensurePreview({ reload: true });
      const [freshVersions, freshRuns] = await Promise.all([
        listAppVersions(appId).catch(() => null),
        listAppRuns(appId).catch(() => null),
      ]);
      if (!mountedRef.current) {
        return;
      }
      if (freshVersions && Array.isArray(freshVersions)) {
        setVersions(freshVersions);
        // The server list is authoritative for the active version's display
        // number: another tab may have deleted/renumbered versions meanwhile.
        const serverActive =
          freshVersions.find((item) => item.active) ?? freshVersions.find((item) => item.id === activeId) ?? null;
        if (serverActive) {
          setDetail((prev) =>
            prev
              ? { ...prev, activeVersionId: serverActive.id, activeVersionNo: serverActive.versionNo }
              : prev,
          );
        }
      }
      if (freshRuns && Array.isArray(freshRuns)) {
        setRuns(freshRuns);
      }
      void loadFiles({ refreshSelected: true });
    } catch (error) {
      if (!mountedRef.current) {
        return;
      }
      setBanner({ kind: 'error', message: apiErrorMessage(error, '版本切换失败，请稍后重试') });
      void refreshAll({ reloadPreview: false });
    } finally {
      if (mountedRef.current) {
        setSwitchingVersionId(null);
      }
    }
  };

  const handleOpenDeleteVersion = (version: AppVersionVO) => {
    if (version.active || running || switchingVersionId || deletingVersionId) {
      return;
    }
    setDeleteError(null);
    setDeleteTarget(version);
  };

  const handleCloseDeleteVersion = () => {
    if (deletingVersionId) {
      return;
    }
    setDeleteTarget(null);
    setDeleteError(null);
  };

  const handleConfirmDeleteVersion = async () => {
    if (!deleteTarget || deletingVersionId) {
      return;
    }
    const target = deleteTarget;
    setDeletingVersionId(target.id);
    setDeleteError(null);
    try {
      const result = await deleteAppVersion(appId, target.id);
      if (!mountedRef.current) {
        return;
      }
      const deletedVersionNo = result?.deletedVersionNo ?? target.versionNo;
      if (Array.isArray(result?.versions)) {
        setVersions(result.versions);
      } else {
        setVersions((prev) =>
          prev
            .filter((item) => item.id !== target.id)
            .sort((a, b) => a.versionNo - b.versionNo)
            .map((item, index) => ({ ...item, versionNo: index })),
        );
      }
      setDetail((prev) =>
        prev
          ? {
              ...prev,
              activeVersionId: result?.activeVersionId ?? prev.activeVersionId,
              activeVersionNo: result?.activeVersionNo ?? prev.activeVersionNo,
            }
          : prev,
      );
      setDeleteTarget(null);
      setDeleteError(null);
      setBanner({
        kind: 'info',
        message: `已删除版本 v${deletedVersionNo}，剩余版本已自动重新编号。`,
      });
      // Refresh runs and versions from the server. The active version's files
      // and preview are unchanged, so the iframe is intentionally not reloaded.
      void Promise.all([listAppRuns(appId).catch(() => null), listAppVersions(appId).catch(() => null)]).then(
        ([freshRuns, freshVersions]) => {
          if (!mountedRef.current) {
            return;
          }
          if (freshRuns && Array.isArray(freshRuns)) {
            setRuns(freshRuns);
          }
          if (freshVersions && Array.isArray(freshVersions)) {
            setVersions(freshVersions);
          }
        },
      );
    } catch (error) {
      if (!mountedRef.current) {
        return;
      }
      const code = apiErrorCode(error);
      let message: string;
      if (code === 'A020001') {
        message = '应用正在构建中，请等待当前运行结束或先停止后再删除版本。';
      } else if (code === 'A020002') {
        message = '应用正在执行其他操作，请稍后重试删除版本。';
      } else if (code === 'A020005') {
        message = '版本不存在或已删除';
      } else if (code === 'A020014') {
        message = '当前激活版本不可删除，请先切换到其他版本';
      } else {
        message = apiErrorMessage(error, '删除版本失败，请稍后重试。');
      }
      setDeleteError(message);
    } finally {
      if (mountedRef.current) {
        setDeletingVersionId(null);
      }
    }
  };

  /** Restore the mounted Skill / MCP chips from a conversation record. */
  const applyConversationMounts = (target: AppConversationVO | null, fallbackConversationId: string) => {
    const nextSkills = target?.skillIds ?? [];
    const nextMcps = target?.mcpConfigIds ?? [];
    const targetId = target?.id ?? fallbackConversationId;
    setSelectedSkillIds(nextSkills);
    setSelectedMcpIds(nextMcps);
    // Update the ref eagerly so a capability save still in flight for the
    // previous conversation cannot be mistaken for the current one.
    currentConversationIdRef.current = targetId;
    confirmedCapabilitiesRef.current = {
      conversationId: targetId,
      skillIds: nextSkills,
      mcpConfigIds: nextMcps,
    };
  };

  const handleSelectConversation = async (conversationId: string) => {
    if (!conversationId || conversationId === currentConversationId || running || submitting || conversationBusy) {
      return;
    }
    setConversationBusy(true);
    setBanner(null);
    try {
      const list = await activateAppConversation(appId, conversationId);
      if (!mountedRef.current) {
        return;
      }
      const nextConversations = Array.isArray(list) ? list : [];
      setConversations(nextConversations);
      // Switching clears the composer draft (prompt + pending images) and
      // restores the target conversation's Skill / MCP mounts.
      applyConversationMounts(pickCurrentConversation(nextConversations, conversationId), conversationId);
      draftGenerationRef.current += 1;
      clearPendingImages(true);
      setOptimistic(null);
      setPrompt('');
      const freshMessages = await listAppMessages(appId);
      if (!mountedRef.current) {
        return;
      }
      setMessages(Array.isArray(freshMessages) ? freshMessages : []);
    } catch (error) {
      if (mountedRef.current) {
        setBanner({ kind: 'error', message: conversationErrorMessage(error, '切换会话失败，请稍后重试') });
      }
    } finally {
      if (mountedRef.current) {
        setConversationBusy(false);
      }
    }
  };

  const handleNewConversation = async () => {
    if (running || submitting || conversationBusy) {
      return;
    }
    setBanner(null);
    // Already on an empty conversation: do not create another one; just reset
    // the composer and focus it. The default conversation (seqNo 0) is never
    // treated as an "already new" session, so clicking 新会话 there still
    // creates c1 and gives visible feedback.
    const currentSeqNo = currentConversation?.seqNo ?? 0;
    const alreadyEmpty =
      currentSeqNo > 0 &&
      messages.length === 0 &&
      (currentConversation?.messageCount ?? 0) === 0 &&
      !liveBubble &&
      !optimistic;
    if (alreadyEmpty) {
      const targetConversation = pickCurrentConversation(conversations, currentConversationId);
      applyConversationMounts(targetConversation, activeConversationId);
      draftGenerationRef.current += 1;
      clearPendingImages(true);
      setPrompt('');
      setOptimistic(null);
      promptInputRef.current?.focus();
      return;
    }
    setConversationBusy(true);
    try {
      const list = await createAppConversation(appId);
      if (!mountedRef.current) {
        return;
      }
      const nextConversations = Array.isArray(list) ? list : [];
      setConversations(nextConversations);
      // A new conversation starts with empty mounts (as stored on the server)
      // and never inherits the previous conversation's draft or images.
      applyConversationMounts(pickCurrentConversation(nextConversations, null), appId);
      draftGenerationRef.current += 1;
      clearPendingImages(true);
      setMessages([]);
      setOptimistic(null);
      setPrompt('');
      promptInputRef.current?.focus();
    } catch (error) {
      if (mountedRef.current) {
        setBanner({ kind: 'error', message: conversationErrorMessage(error, '开启新会话失败，请稍后重试') });
      }
    } finally {
      if (mountedRef.current) {
        setConversationBusy(false);
      }
    }
  };

  const handleOpenDeleteConversation = () => {
    if (
      !currentConversation ||
      currentConversation.seqNo === 0 ||
      running ||
      submitting ||
      conversationBusy ||
      deletingConversationId
    ) {
      return;
    }
    setDeleteConversationError(null);
    setDeleteConversationTarget(currentConversation);
  };

  const handleCloseDeleteConversation = () => {
    if (deletingConversationId) {
      return;
    }
    setDeleteConversationTarget(null);
    setDeleteConversationError(null);
  };

  const handleConfirmDeleteConversation = async () => {
    if (!deleteConversationTarget || deletingConversationId || running || submitting) {
      return;
    }
    const target = deleteConversationTarget;
    setDeletingConversationId(target.id);
    setConversationBusy(true);
    setDeleteConversationError(null);
    try {
      const list = await deleteAppConversation(appId, target.id);
      if (!mountedRef.current) {
        return;
      }
      const nextConversations = Array.isArray(list)
        ? list
        : conversations.filter((item) => item.id !== target.id);
      setConversations(nextConversations);
      // The server points a deleted current conversation back to the default one; restore its
      // mounts and replace the message list so no message of the deleted conversation remains.
      const nextCurrent = pickCurrentConversation(nextConversations, null);
      applyConversationMounts(nextCurrent, nextCurrent?.id ?? appId);
      setDetail((prev) =>
        prev ? { ...prev, currentConversationId: nextCurrent?.id ?? appId } : prev,
      );
      draftGenerationRef.current += 1;
      clearPendingImages(true);
      setOptimistic(null);
      setPrompt('');
      setMessages([]);
      setDeleteConversationTarget(null);
      setDeleteConversationError(null);
      setBanner({
        kind: 'info',
        message: `已删除会话「${target.title}」，该会话不可恢复。`,
      });
      try {
        const freshMessages = await listAppMessages(appId);
        if (mountedRef.current) {
          setMessages(Array.isArray(freshMessages) ? freshMessages : []);
        }
      } catch {
        if (mountedRef.current) {
          setBanner({ kind: 'error', message: '会话已删除，但刷新消息失败，请刷新页面重试。' });
        }
      }
    } catch (error) {
      if (mountedRef.current) {
        setDeleteConversationError(deleteConversationErrorMessage(error));
      }
    } finally {
      if (mountedRef.current) {
        setDeletingConversationId(null);
        setConversationBusy(false);
      }
    }
  };

  const handleSelectRun = (runId: string) => {
    if (running && activeRun && runId !== activeRun.id) {
      return;
    }
    setSelectedRunId(runId);
  };

  const handleSelectFile = async (file: WorkspaceFileVO) => {
    selectedPathRef.current = file.path;
    setSelectedFilePath(file.path);
    setFileContent(null);
    setFileContentError(null);
    setFileContentLoading(true);
    setFileNote(file.note ?? '');
    setNoteMessage(null);
    setNoteError(null);
    try {
      const text = await readAppFile(appId, file.path);
      if (!mountedRef.current || selectedPathRef.current !== file.path) {
        return;
      }
      setFileContent(text);
    } catch (error) {
      if (!mountedRef.current || selectedPathRef.current !== file.path) {
        return;
      }
      setFileContentError(apiErrorMessage(error, '读取文件失败，请稍后重试'));
    } finally {
      if (mountedRef.current && selectedPathRef.current === file.path) {
        setFileContentLoading(false);
      }
    }
  };

  const handleSaveNote = async () => {
    const path = selectedPathRef.current;
    if (!path || noteSaving) {
      return;
    }
    setNoteSaving(true);
    setNoteMessage(null);
    setNoteError(null);
    try {
      await saveAppFileNote(appId, path, fileNote);
      if (!mountedRef.current) {
        return;
      }
      setNoteMessage('备注已保存');
      setFiles((prev) => updateFileNote(prev, path, fileNote));
    } catch (error) {
      if (mountedRef.current) {
        setNoteError(apiErrorMessage(error, '保存备注失败，请稍后重试'));
      }
    } finally {
      if (mountedRef.current) {
        setNoteSaving(false);
      }
    }
  };

  const handleRetryPreview = () => {
    void ensurePreview({ reload: true });
  };

  const handleStartRename = () => {
    if (!detail) {
      return;
    }
    setNameDraft(detail.name || '');
    setRenaming(true);
    setBanner(null);
  };

  const handleCancelRename = () => {
    if (nameSaving) {
      return;
    }
    setRenaming(false);
    setNameDraft('');
  };

  const handleSaveName = async () => {
    if (!detail || nameSaving) {
      return;
    }
    const nextName = nameDraft.replace(/\s+/g, ' ').trim();
    if (!nextName) {
      setBanner({ kind: 'error', message: '应用名称不能为空。' });
      return;
    }
    if (nextName === detail.name) {
      setRenaming(false);
      return;
    }
    setNameSaving(true);
    setBanner(null);
    try {
      const updated = await updateApp(appId, { name: nextName });
      if (!mountedRef.current) {
        return;
      }
      setDetail((prev) =>
        prev
          ? {
              ...prev,
              name: updated?.name || nextName,
              updateTime: updated?.updateTime ?? prev.updateTime,
            }
          : prev,
      );
      setRenaming(false);
      setNameDraft('');
      setBanner({ kind: 'info', message: '应用名称已更新。' });
    } catch (error) {
      if (mountedRef.current) {
        setBanner({ kind: 'error', message: apiErrorMessage(error, '修改应用名称失败，请稍后重试') });
      }
    } finally {
      if (mountedRef.current) {
        setNameSaving(false);
      }
    }
  };

  const handleNameKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
    if (event.nativeEvent.isComposing) {
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      void handleSaveName();
    } else if (event.key === 'Escape') {
      event.preventDefault();
      handleCancelRename();
    }
  };

  const handleOpenTemplateModal = () => {
    if (!detail) {
      return;
    }
    setTemplateName(detail.name || '');
    setTemplateError(null);
    setTemplateModalOpen(true);
  };

  const handleCloseTemplateModal = () => {
    if (templateSaving) {
      return;
    }
    setTemplateModalOpen(false);
    setTemplateError(null);
  };

  const handleAddTemplate = async () => {
    if (!detail || templateSaving) {
      return;
    }
    if (!detail.activeVersionId) {
      setTemplateError('当前应用还没有可用版本，无法添加为应用模板。');
      return;
    }
    setTemplateSaving(true);
    setTemplateError(null);
    try {
      const created = await createAppTemplateFromApp(appId, {
        ...(templateName.trim() ? { name: templateName.trim() } : {}),
      });
      if (!mountedRef.current) {
        return;
      }
      const savedName = created?.name || templateName.trim() || detail.name || '未命名应用';
      setTemplateModalOpen(false);
      setBanner({
        kind: 'info',
        message:
          created?.hasThumbnail === false
            ? `已添加为应用模板「${savedName}」，但首页缩略图生成失败，将使用默认封面。`
            : `已添加为应用模板「${savedName}」，并已截取应用首页作为模板卡片背景。可在首页的应用模板中选择使用。`,
      });
    } catch (error) {
      if (mountedRef.current) {
        setTemplateError(apiErrorMessage(error, '添加到应用模板失败，请稍后重试'));
      }
    } finally {
      if (mountedRef.current) {
        setTemplateSaving(false);
      }
    }
  };

  const handleRefreshLists = () => {
    void refreshAll({ reloadPreview: false });
  };

  const handlePromptKeyDown = (event: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.nativeEvent.isComposing) {
      return;
    }
    if (event.key === 'Enter' && !event.shiftKey) {
      event.preventDefault();
      void handleSubmit();
    }
  };

  /* ----------------------------- derived UI ------------------------------ */
  const previewUrl = useMemo(() => resolvePreviewUrl(preview), [preview]);
  const latestRunForDraft = runs[0] ?? detail?.latestRun ?? null;
  const draftResumeCandidate =
    latestRunForDraft && latestRunForDraft.draftAvailable === true ? latestRunForDraft : null;

  // A new (non-default) conversation with no messages gets its own empty hint
  // explaining that the model starts with a fresh context.
  const isFreshConversation =
    (currentConversation?.seqNo ?? 0) > 0 && messagesForDisplay.length === 0 && !liveBubble;
  const emptyHint = isFreshConversation
    ? '这是一个新会话，模型不会携带之前会话的上下文；应用当前文件与版本均保留。在下方描述你想修改或新增的内容即可。'
    : undefined;

  const runsForPanel = useMemo(() => {
    if (!activeRun) {
      return runs;
    }
    if (runs.some((run) => runIdOf(run) === activeRun.id)) {
      return runs;
    }
    const optimisticRun: AppRunVO = {
      id: activeRun.id,
      runId: activeRun.id,
      appId,
      prompt: activeRun.prompt,
      status: activeRun.status ?? 'QUEUED',
      phase: activeRun.phase,
      createTime: optimistic?.createdAt ?? null,
    };
    return [optimisticRun, ...runs];
  }, [runs, activeRun, appId, optimistic]);

  const selectedRun: AppRunVO | null =
    targetRun ??
    (activeRun && targetRunId === activeRun.id
      ? {
          id: activeRun.id,
          runId: activeRun.id,
          appId,
          prompt: activeRun.prompt,
          status: (activeRun.status ?? 'QUEUED') as AppRunStatus,
          phase: activeRun.phase,
          createTime: null,
        }
      : null);

  const badgeStatus = activeRun?.status ?? (targetRunId ? targetRunStatus : null) ?? detail?.latestRun?.status ?? null;
  const badgePhase =
    badgeStatus && !isTerminalRunStatus(badgeStatus) ? activeRun?.phase ?? targetTimeline?.phase ?? null : null;
  const badgeTone = badgeStatus ? runStatusTone(badgeStatus) : 'idle';
  const badgeLabel = badgeStatus ? runStatusLabel(badgeStatus) : '空闲';
  const badgeTitle = badgeStatus ?? 'IDLE';

  /* ------------------------------ render --------------------------------- */
  if (loading && !detail) {
    return (
      <div className="workbench-page" data-testid="app-workbench">
        <div className="workbench-loading" role="status" aria-live="polite">
          <span className="spinner" aria-hidden="true" />
          <span>正在加载应用…</span>
        </div>
      </div>
    );
  }

  if (loadError && !detail) {
    return (
      <div className="workbench-page" data-testid="app-workbench">
        <div className="workbench-error">
          <span className="empty-icon" aria-hidden="true">
            <AlertTriangle size={22} />
          </span>
          <h1 className="workbench-error-title">{notFound ? '应用不存在或无权访问' : '应用加载失败'}</h1>
          <p className="workbench-error-desc">{loadError}</p>
          <div className="workbench-error-actions">
            {!notFound ? (
              <button type="button" className="btn btn-primary" onClick={() => setReloadKey((key) => key + 1)}>
                <RefreshCw size={15} aria-hidden="true" />
                重新加载
              </button>
            ) : null}
            <Link href="/console/apps" className="btn btn-secondary">
              <ArrowLeft size={15} aria-hidden="true" />
              返回应用工坊
            </Link>
          </div>
        </div>
      </div>
    );
  }

  if (!detail) {
    return (
      <div className="workbench-page" data-testid="app-workbench">
        <div className="workbench-loading" role="status">
          <span className="spinner" aria-hidden="true" />
          <span>正在加载应用…</span>
        </div>
      </div>
    );
  }

  const activeVersionNo = detail.activeVersionNo ?? 0;
  const deleteInFlight = deletingVersionId !== null;

  return (
    <div className="workbench-page" data-testid="app-workbench" data-app-id={appId}>
      <header className="workbench-header">
        <div className="wb-title-group">
          <Link href="/console/apps" className="icon-btn wb-back" aria-label="返回应用工坊" title="返回应用工坊">
            <ArrowLeft size={18} aria-hidden="true" />
          </Link>
          <div className="wb-title-text">
            {renaming ? (
              <div className="wb-name-editor">
                <input
                  className="wb-name-input"
                  data-testid="app-name-input"
                  value={nameDraft}
                  onChange={(event) => setNameDraft(event.target.value)}
                  onKeyDown={handleNameKeyDown}
                  disabled={nameSaving}
                  maxLength={60}
                  aria-label="应用名称"
                  autoFocus
                />
                <button
                  type="button"
                  className="icon-btn wb-name-action"
                  data-testid="app-name-save"
                  onClick={() => void handleSaveName()}
                  disabled={nameSaving}
                  aria-label="保存应用名称"
                  title="保存应用名称"
                >
                  {nameSaving ? (
                    <Loader2 size={15} className="spin" aria-hidden="true" />
                  ) : (
                    <Check size={15} aria-hidden="true" />
                  )}
                </button>
                <button
                  type="button"
                  className="icon-btn wb-name-action"
                  data-testid="app-name-cancel"
                  onClick={handleCancelRename}
                  disabled={nameSaving}
                  aria-label="取消修改应用名称"
                  title="取消"
                >
                  <X size={15} aria-hidden="true" />
                </button>
              </div>
            ) : (
              <div className="wb-name-row">
                <h1 className="wb-name" data-testid="app-header-name" title={detail.name || '未命名应用'}>
                  {detail.name || '未命名应用'}
                </h1>
                <button
                  type="button"
                  className="icon-btn wb-name-edit"
                  data-testid="app-name-edit-button"
                  onClick={handleStartRename}
                  aria-label="编辑应用名称"
                  title="编辑应用名称"
                >
                  <Pencil size={14} aria-hidden="true" />
                </button>
              </div>
            )}
            <div className="wb-sub">
              <span
                className="badge badge-success wb-version-badge"
                data-testid="active-version-badge"
                data-version-no={activeVersionNo}
                aria-label={`当前激活版本 v${activeVersionNo}`}
                title={`当前激活版本 v${activeVersionNo}`}
              >
                v{activeVersionNo}
                <span className="wb-version-text">激活版本</span>
              </span>
              <span className={`badge badge-${previewStatusTone(preview?.status)} wb-preview-status`} title={preview?.lastError ?? undefined}>
                <span className={`dot dot-${previewStatusTone(preview?.status)}`} aria-hidden="true" />
                {previewStatusLabel(preview?.status)}
              </span>
              <span className="wb-template" title="应用模板">
                {detail.templateName || detail.template || 'vite-react-ts'}
              </span>
            </div>
          </div>
        </div>
        <div className="wb-actions">
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            data-testid="add-template-button"
            onClick={handleOpenTemplateModal}
            disabled={running || !detail.activeVersionId}
            title={
              running
                ? '应用正在构建中，请等待当前运行结束后再添加到应用模板'
                : detail.activeVersionId
                  ? '将当前激活版本保存为应用模板，并截取应用首页作为模板卡片背景'
                  : '当前应用还没有可用版本'
            }
          >
            <BookmarkPlus size={14} aria-hidden="true" />
            添加到应用模板
          </button>
          <button
            type="button"
            className="btn btn-secondary btn-sm"
            data-testid="preview-refresh-button"
            onClick={handleRetryPreview}
            disabled={previewBusy}
            aria-label="刷新预览"
            title="刷新预览（重新确认运行时并刷新 iframe）"
          >
            <RefreshCw size={14} className={previewBusy ? 'spin' : undefined} aria-hidden="true" />
            刷新预览
          </button>
          <a
            className="btn btn-secondary btn-sm"
            data-testid="preview-new-window"
            href={previewUrl ?? '#'}
            target="_blank"
            rel="noopener noreferrer"
            aria-disabled={previewUrl ? undefined : true}
            title={previewUrl ? '在新窗口打开预览' : '预览地址尚未就绪'}
            onClick={(event) => {
              if (!previewUrl) {
                event.preventDefault();
              }
            }}
          >
            <ExternalLink size={14} aria-hidden="true" />
            新窗口打开
          </a>
        </div>
      </header>

      {banner ? (
        <div
          className={`banner ${banner.kind === 'error' ? 'banner-error' : 'banner-info'} wb-banner`}
          data-testid="error-banner"
          data-kind={banner.kind}
          role={banner.kind === 'error' ? 'alert' : 'status'}
        >
          <AlertTriangle size={16} aria-hidden="true" />
          <span className="banner-text">{banner.message}</span>
          {banner.action === 'models' ? (
            <Link href="/console/models" className="btn btn-secondary btn-sm">
              去配置模型
            </Link>
          ) : null}
          <button
            type="button"
            className="icon-btn banner-close"
            aria-label="关闭提示"
            title="关闭提示"
            onClick={() => setBanner(null)}
          >
            <X size={15} aria-hidden="true" />
          </button>
        </div>
      ) : null}

      <div
        className="workbench-body"
        data-testid="workbench-body"
        data-collapsed={buildCollapsed ? 'true' : 'false'}
        data-side-collapsed={sidePanelCollapsed ? 'true' : 'false'}
      >
        <aside
          className={`build-panel${buildCollapsed ? ' is-collapsed' : ''}`}
          data-collapsed={buildCollapsed ? 'true' : 'false'}
          aria-label="构建面板"
        >
          {buildCollapsed ? (
            <div className="build-collapsed">
              <button
                type="button"
                className="icon-btn"
                onClick={() => setBuildCollapsed(false)}
                aria-label="展开构建面板"
                title="展开构建面板"
                data-testid="build-panel-toggle"
              >
                <PanelLeftOpen size={17} aria-hidden="true" />
              </button>
              <span className="build-collapsed-label">构建</span>
              {running ? <span className="dot dot-active pulse" aria-hidden="true" /> : null}
            </div>
          ) : (
            <>
              <div className="build-head">
                <div className="build-head-title">
                  <span className="build-head-icon" aria-hidden="true">
                    <Sparkles size={15} />
                  </span>
                  <span>构建需求</span>
                </div>
                <div className="build-head-right">
                  <span
                    className={`badge badge-${badgeTone} run-status-badge`}
                    data-testid="run-status-badge"
                    data-status={badgeTitle}
                    data-phase={badgePhase ?? ''}
                    title={badgeTitle}
                  >
                    {badgeStatus && !isTerminalRunStatus(badgeStatus) ? (
                      <span className="dot dot-active pulse" aria-hidden="true" />
                    ) : null}
                    {badgeLabel}
                    {badgePhase ? ` · ${phaseLabel(badgePhase)}` : ''}
                  </span>
                  <button
                    type="button"
                    className="icon-btn"
                    onClick={() => setBuildCollapsed(true)}
                    aria-label="收起构建面板"
                    title="收起构建面板"
                    data-testid="build-panel-toggle"
                  >
                    <PanelLeftClose size={17} aria-hidden="true" />
                  </button>
                </div>
              </div>

              <div className="build-conversation-bar" data-testid="build-conversation-bar">
                <select
                  className="build-conversation-select"
                  data-testid="conversation-select"
                  aria-label="切换会话"
                  value={conversationSelectValue}
                  onChange={(event) => void handleSelectConversation(event.target.value)}
                  disabled={running || submitting || conversationBusy}
                  title="切换历史会话；切回后模型会继续使用该会话的上下文"
                >
                  {conversations.length === 0 ? (
                    <option value="">暂无会话</option>
                  ) : (
                    conversations.map((conversation) => (
                      <option key={conversation.id} value={conversation.id}>
                        {conversation.title}
                      </option>
                    ))
                  )}
                </select>
                <button
                  type="button"
                  className="btn btn-secondary btn-sm build-new-conversation-btn"
                  data-testid="new-conversation-button"
                  aria-label="开启新会话"
                  onClick={() => void handleNewConversation()}
                  disabled={running || submitting || conversationBusy}
                  title="开启新会话：模型将不携带之前对话的上下文，应用与版本保留，历史会话可随时切换回"
                >
                  {conversationBusy ? (
                    <Loader2 size={13} className="spin" aria-hidden="true" />
                  ) : (
                    <MessageSquarePlus size={13} aria-hidden="true" />
                  )}
                  新会话
                </button>
                <button
                  type="button"
                  className="icon-btn build-delete-conversation-btn"
                  data-testid="delete-conversation-button"
                  aria-label="删除当前会话"
                  onClick={handleOpenDeleteConversation}
                  disabled={conversationDeleteDisabled}
                  title={conversationDeleteTitle}
                >
                  {deletingConversationId ? (
                    <Loader2 size={14} className="spin" aria-hidden="true" />
                  ) : (
                    <Trash2 size={14} aria-hidden="true" />
                  )}
                </button>
              </div>

              <MessageList
                appId={appId}
                messages={messagesForDisplay}
                liveBubble={liveBubble}
                emptyHint={
                  emptyHint ?? '在下方描述你想构建或修改的内容，应用构建师会开始工作；每次成功修改都会保存为新版本。'
                }
              />

              {detail.defaultModelReady === false ? (
                <div className="model-warning model-warning-compact" data-testid="default-model-warning" role="status">
                  <AlertTriangle size={15} aria-hidden="true" />
                  <span>
                    尚未启用默认模型，暂时无法继续构建。请先到{' '}
                    <Link href="/console/models" className="inline-link">
                      模型配置
                    </Link>{' '}
                    启用默认模型。
                  </span>
                </div>
              ) : null}

              <div className="build-composer">
                {draftResumeCandidate ? (
                  <div
                    className="model-warning model-warning-compact"
                    data-testid="draft-resume-banner"
                    role="status"
                  >
                    <span>
                      {resumeDraftRunId === draftResumeCandidate.id
                        ? '本次构建将基于上次失败前保存的草稿继续，验证通过后才会保存为新版本。'
                        : '上次构建失败前的工作已保存为草稿，可在此基础上继续。'}
                    </span>
                    {resumeDraftRunId === draftResumeCandidate.id ? (
                      <button
                        type="button"
                        className="btn"
                        data-testid="draft-resume-cancel"
                        onClick={() => setResumeDraftRunId(null)}
                      >
                        取消
                      </button>
                    ) : (
                      <button
                        type="button"
                        className="btn"
                        data-testid="draft-resume-button"
                        onClick={() => {
                          setResumeDraftRunId(draftResumeCandidate.id);
                          setPrompt((prev) =>
                            prev.trim() ? prev : '继续完成上次未完成的工作，修复剩余问题并验证通过。',
                          );
                        }}
                      >
                        从失败草稿继续
                      </button>
                    )}
                  </div>
                ) : null}
                <ComposerMounts
                  skills={mountedSkills}
                  mcpConfigs={mountedMcps}
                  onRemoveSkill={handleToggleSkill}
                  onRemoveMcp={handleToggleMcp}
                  disabled={composerLocked}
                />
                <ComposerImagePreviews
                  images={pendingImages}
                  onRemove={handleRemoveImage}
                  disabled={composerLocked}
                />
                <label className="sr-only" htmlFor="build-prompt">
                  描述你的构建或修改需求
                </label>
                <textarea
                  id="build-prompt"
                  ref={promptInputRef}
                  data-testid="build-prompt-input"
                  className="build-textarea"
                  value={prompt}
                  onChange={(event) => setPrompt(event.target.value)}
                  onKeyDown={handlePromptKeyDown}
                  rows={3}
                  placeholder={
                    conversationBusy
                      ? '正在切换会话，请稍候…'
                      : running
                        ? '应用构建师正在运行，点击右侧「停止」可中断本次构建…'
                        : '继续描述你想修改或新增的功能，例如：把界面改成深色主题，并增加撤销上一步功能'
                  }
                  disabled={composerLocked}
                  aria-label="构建需求输入"
                />
                <ComposerToolbar
                  skillOptions={skillOptions}
                  mcpOptions={mcpOptions}
                  skillListStatus={skillListStatus}
                  mcpListStatus={mcpListStatus}
                  selectedSkillIds={mountedSkills.map((item) => item.id)}
                  selectedMcpIds={mountedMcps.map((item) => item.id)}
                  disabled={composerLocked}
                  onToggleSkill={handleToggleSkill}
                  onToggleMcp={handleToggleMcp}
                  onImageFilesSelected={handleImageFilesSelected}
                />
                <div className="build-actions">
                  <span className="build-hint">
                    {running ? '运行中，可点击「停止」中断；停止后应用恢复上一个版本' : 'Enter 发送 · Shift+Enter 换行'}
                  </span>
                  <div className="build-buttons">
                    {running ? (
                      <button
                        type="button"
                        data-testid="run-stop-button"
                        className="btn btn-danger"
                        onClick={() => void handleStop()}
                        disabled={cancelling}
                        aria-label="停止运行"
                        title="停止当前运行"
                      >
                        {cancelling ? (
                          <Loader2 size={15} className="spin" aria-hidden="true" />
                        ) : (
                          <Square size={14} fill="currentColor" aria-hidden="true" />
                        )}
                        {cancelling ? '停止中…' : '停止'}
                      </button>
                    ) : null}
                    <button
                      type="button"
                      data-testid="build-submit-button"
                      className="btn btn-primary"
                      onClick={() => void handleSubmit()}
                      disabled={running || submitting || conversationBusy || uploadingCount > 0}
                      aria-label="发送构建需求"
                      title={
                        running
                          ? '应用正在运行，请等待结束或先停止'
                          : conversationBusy
                            ? '正在切换会话，请稍候'
                            : uploadingCount > 0
                              ? '图片正在上传，请稍候'
                              : '发送需求'
                      }
                    >
                      {submitting ? (
                        <Loader2 size={15} className="spin" aria-hidden="true" />
                      ) : (
                        <Send size={15} aria-hidden="true" />
                      )}
                      {submitting ? '提交中…' : '发送'}
                    </button>
                  </div>
                </div>
              </div>
            </>
          )}
        </aside>

        <main className="preview-area" aria-label="应用预览">
          <PreviewFrame
            preview={preview}
            previewUrl={previewUrl}
            iframeKey={previewKey}
            busy={previewBusy}
            onRetry={handleRetryPreview}
          />
        </main>

        <aside
          className={`side-panel${sidePanelCollapsed ? ' is-collapsed' : ''}`}
          data-testid="side-panel"
          data-collapsed={sidePanelCollapsed ? 'true' : 'false'}
          aria-label="应用信息面板"
        >
          {sidePanelCollapsed ? (
            <div className="side-collapsed" data-testid="side-panel-collapsed">
              <button
                type="button"
                className="icon-btn"
                data-testid="side-panel-toggle"
                onClick={() => setSidePanelCollapsed(false)}
                aria-label="展开右侧面板"
                title="展开右侧面板"
              >
                <PanelRightOpen size={17} aria-hidden="true" />
              </button>
              <span className="side-collapsed-label">{PANEL_TAB_LABELS[panelTab]}</span>
              {running ? (
                <span
                  className="dot dot-active pulse"
                  data-testid="side-collapsed-running"
                  aria-hidden="true"
                />
              ) : null}
            </div>
          ) : (
            <>
          <div className="panel-tabs" role="tablist" aria-label="应用信息">
            <button
              type="button"
              role="tab"
              aria-selected={panelTab === 'versions'}
              data-testid="panel-tab-versions"
              className={`panel-tab${panelTab === 'versions' ? ' is-active' : ''}`}
              onClick={() => setPanelTab('versions')}
            >
              <GitBranch size={14} aria-hidden="true" />
              版本
              <span className="tab-count">{versions.length}</span>
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={panelTab === 'runs'}
              data-testid="panel-tab-runs"
              className={`panel-tab${panelTab === 'runs' ? ' is-active' : ''}`}
              onClick={() => setPanelTab('runs')}
            >
              <History size={14} aria-hidden="true" />
              运行
              <span className="tab-count">{runsForPanel.length}</span>
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={panelTab === 'files'}
              data-testid="panel-tab-files"
              className={`panel-tab${panelTab === 'files' ? ' is-active' : ''}`}
              onClick={() => setPanelTab('files')}
            >
              <FileCode2 size={14} aria-hidden="true" />
              文件
              <span className="tab-count">{countFiles(files)}</span>
            </button>
            <button
              type="button"
              className="icon-btn panel-collapse-btn"
              data-testid="side-panel-toggle"
              onClick={() => setSidePanelCollapsed(true)}
              aria-label="收起右侧面板"
              title="收起右侧面板"
            >
              <PanelRightClose size={16} aria-hidden="true" />
            </button>
          </div>
          <div className="panel-content" role="tabpanel">
            {panelTab === 'versions' ? (
              <VersionsPanel
                versions={versions}
                activeRun={running}
                switchingVersionId={switchingVersionId}
                deletingVersionId={deletingVersionId}
                onActivate={(version) => void handleActivateVersion(version)}
                onDelete={handleOpenDeleteVersion}
                onRefresh={handleRefreshLists}
              />
            ) : null}
            {panelTab === 'runs' ? (
              <RunsPanel
                runs={runsForPanel}
                selectedRunId={targetRunId}
                activeRunId={activeRun?.id ?? null}
                activeRunPrompt={activeRun?.prompt ?? null}
                activeRunStatus={activeRun?.status ?? null}
                timeline={targetTimeline}
                selectedRun={selectedRun}
                onSelectRun={handleSelectRun}
                onRefresh={handleRefreshLists}
              />
            ) : null}
            {panelTab === 'files' ? (
              <FilesPanel
                appId={appId}
                files={files}
                loading={filesLoading}
                error={filesError}
                selectedPath={selectedFilePath}
                content={fileContent}
                contentLoading={fileContentLoading}
                contentError={fileContentError}
                note={fileNote}
                noteSaving={noteSaving}
                noteMessage={noteMessage}
                noteError={noteError}
                onSelectFile={(file) => void handleSelectFile(file)}
                onRefresh={() => void loadFiles({ refreshSelected: true })}
                onNoteChange={setFileNote}
                onSaveNote={() => void handleSaveNote()}
              />
            ) : null}
          </div>
            </>
          )}
        </aside>
      </div>

      <Modal open={templateModalOpen} title="添加到应用模板" onClose={handleCloseTemplateModal}>
        <div className="template-modal" data-testid="template-modal">
          <p className="template-modal-desc">
            将当前激活版本 <strong>v{activeVersionNo}</strong> 的项目工程保存为应用模板，并自动截取应用首页作为模板卡片背景。之后在首页选择该模板创建应用时，会直接复用这份工程并在此基础上继续修改。
          </p>
          <label className="field">
            <span className="field-label">模板名称</span>
            <input
              className="input"
              data-testid="template-name-input"
              value={templateName}
              onChange={(event) => setTemplateName(event.target.value)}
              placeholder={detail.name || '应用模板名称'}
              maxLength={60}
              disabled={templateSaving}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  event.preventDefault();
                  void handleAddTemplate();
                }
              }}
            />
          </label>
          {templateError ? (
            <div className="banner banner-error" role="alert" data-testid="template-error">
              <AlertTriangle size={16} aria-hidden="true" />
              <span className="banner-text">{templateError}</span>
            </div>
          ) : null}
          <div className="template-modal-actions">
            <button
              type="button"
              className="btn btn-secondary"
              onClick={handleCloseTemplateModal}
              disabled={templateSaving}
            >
              取消
            </button>
            <button
              type="button"
              className="btn btn-primary"
              data-testid="template-confirm-button"
              onClick={() => void handleAddTemplate()}
              disabled={templateSaving || !detail.activeVersionId}
            >
              {templateSaving ? (
                <Loader2 size={15} className="spin" aria-hidden="true" />
              ) : (
                <BookmarkPlus size={15} aria-hidden="true" />
              )}
              {templateSaving ? '正在保存并截取首页…' : '添加到应用模板'}
            </button>
          </div>
        </div>
      </Modal>

      <Modal open={deleteTarget !== null} title="删除版本" onClose={handleCloseDeleteVersion}>
        <div className="template-modal" data-testid="version-delete-modal">
          <p className="template-modal-desc">
            确定要删除版本 <strong>v{deleteTarget?.versionNo ?? 0}</strong> 吗？删除后不可恢复。
          </p>
          <ul className="delete-modal-list">
            <li>该版本的快照与版本记录会被移除，删除后不可恢复。</li>
            <li>剩余版本会自动重新编号（例如删除 v1 后，原 v2 会变为 v1）。</li>
            <li>当前激活版本不可删除；删除版本不会改变激活版本的文件、预览与运行记录。</li>
          </ul>
          {deleteError ? (
            <div className="banner banner-error" role="alert" data-testid="version-delete-error">
              <AlertTriangle size={16} aria-hidden="true" />
              <span className="banner-text">{deleteError}</span>
            </div>
          ) : null}
          <div className="template-modal-actions">
            <button
              type="button"
              className="btn btn-secondary"
              data-testid="version-delete-cancel-button"
              onClick={handleCloseDeleteVersion}
              disabled={deleteInFlight}
            >
              取消
            </button>
            <button
              type="button"
              className="btn btn-danger"
              data-testid="version-delete-confirm-button"
              onClick={() => void handleConfirmDeleteVersion()}
              disabled={deleteInFlight || !deleteTarget}
            >
              {deleteInFlight ? (
                <Loader2 size={15} className="spin" aria-hidden="true" />
              ) : (
                <Trash2 size={15} aria-hidden="true" />
              )}
              {deleteInFlight ? '正在删除…' : '确认删除'}
            </button>
          </div>
        </div>
      </Modal>

      <Modal
        open={deleteConversationTarget !== null}
        title="删除会话"
        onClose={handleCloseDeleteConversation}
      >
        <div className="template-modal" data-testid="conversation-delete-modal">
          <p className="template-modal-desc">
            确定要删除会话<strong>「{deleteConversationTarget?.title ?? ''}」</strong>吗？删除后不可恢复。
          </p>
          <ul className="delete-modal-list">
            <li>该会话中的全部消息、上传图片与该会话挂载的 Skill / MCP 会被永久删除，无法恢复。</li>
            <li>该会话对应的模型上下文也会被清除；应用的文件、版本、预览与运行记录不受影响。</li>
            <li>如果删除的是当前会话，将自动切回默认会话（初始会话）。</li>
          </ul>
          {deleteConversationError ? (
            <div className="banner banner-error" role="alert" data-testid="conversation-delete-error">
              <AlertTriangle size={16} aria-hidden="true" />
              <span className="banner-text">{deleteConversationError}</span>
            </div>
          ) : null}
          <div className="template-modal-actions">
            <button
              type="button"
              className="btn btn-secondary"
              data-testid="conversation-delete-cancel-button"
              onClick={handleCloseDeleteConversation}
              disabled={deletingConversationId !== null}
            >
              取消
            </button>
            <button
              type="button"
              className="btn btn-danger"
              data-testid="conversation-delete-confirm-button"
              onClick={() => void handleConfirmDeleteConversation()}
              disabled={deletingConversationId !== null || !deleteConversationTarget}
            >
              {deletingConversationId !== null ? (
                <Loader2 size={15} className="spin" aria-hidden="true" />
              ) : (
                <Trash2 size={15} aria-hidden="true" />
              )}
              {deletingConversationId !== null ? '正在删除…' : '确认删除'}
            </button>
          </div>
        </div>
      </Modal>
    </div>
  );
}
