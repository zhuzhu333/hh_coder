'use client';

import Link from 'next/link';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  ArrowLeft,
  ExternalLink,
  FileCode2,
  GitBranch,
  History,
  Loader2,
  PanelLeftClose,
  PanelLeftOpen,
  RefreshCw,
  Send,
  Sparkles,
  Square,
  X,
} from 'lucide-react';
import {
  activateAppVersion,
  cancelAppRun,
  getApp,
  getAppPreview,
  getAppRun,
  listAppFiles,
  listAppMessages,
  listAppRuns,
  listAppVersions,
  readAppFile,
  saveAppFileNote,
  submitAppRun,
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

type PanelTab = 'versions' | 'runs' | 'files';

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
  const [prompt, setPrompt] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [switchingVersionId, setSwitchingVersionId] = useState<string | null>(null);

  const [selectedFilePath, setSelectedFilePath] = useState<string | null>(null);
  const [fileContent, setFileContent] = useState<string | null>(null);
  const [fileContentLoading, setFileContentLoading] = useState(false);
  const [fileContentError, setFileContentError] = useState<string | null>(null);
  const [fileNote, setFileNote] = useState('');
  const [noteSaving, setNoteSaving] = useState(false);
  const [noteMessage, setNoteMessage] = useState<string | null>(null);
  const [noteError, setNoteError] = useState<string | null>(null);

  /* ------------------------------- refs --------------------------------- */
  const mountedRef = useRef(true);
  const detailRef = useRef<AppDetailVO | null>(null);
  const selectedPathRef = useRef<string | null>(null);
  const streamRunIdRef = useRef<string | null>(null);
  const finishedHandledRef = useRef<Set<string>>(new Set());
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
    selectedPathRef.current = selectedFilePath;
  }, [selectedFilePath]);

  useEffect(() => {
    mountedRef.current = true;
    const previewState = previewStateRef.current;
    return () => {
      mountedRef.current = false;
      cancelPreviewWait(previewState);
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
        const [freshDetail, freshMessages, freshVersions, freshRuns] = await Promise.all([
          getApp(appId),
          listAppMessages(appId),
          listAppVersions(appId),
          listAppRuns(appId),
        ]);
        if (!mountedRef.current) {
          return;
        }
        setDetail(freshDetail);
        setMessages(Array.isArray(freshMessages) ? freshMessages : []);
        setVersions(Array.isArray(freshVersions) ? freshVersions : []);
        setRuns(Array.isArray(freshRuns) ? freshRuns : []);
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
    setPrompt('');
    setSubmitting(false);
    setCancelling(false);
    setSwitchingVersionId(null);
    setSelectedFilePath(null);
    selectedPathRef.current = null;
    setFileContent(null);
    setFileContentLoading(false);
    setFileContentError(null);
    setFileNote('');
    setNoteSaving(false);
    setNoteMessage(null);
    setNoteError(null);

    const load = async () => {
      try {
        const [freshDetail, freshMessages, freshVersions, freshRuns] = await Promise.all([
          getApp(appId),
          listAppMessages(appId),
          listAppVersions(appId),
          listAppRuns(appId),
        ]);
        if (cancelled) {
          return;
        }
        setDetail(freshDetail);
        setMessages(Array.isArray(freshMessages) ? freshMessages : []);
        setVersions(Array.isArray(freshVersions) ? freshVersions : []);
        setRuns(Array.isArray(freshRuns) ? freshRuns : []);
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

  const handleSubmit = async () => {
    if (submitting || running) {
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
    setSubmitting(true);
    setBanner(null);
    try {
      const result = await submitAppRun(appId, {
        prompt: text,
        baseVersionId: detail?.activeVersionId ?? undefined,
        clientRequestId: newClientRequestId(),
      });
      if (!mountedRef.current) {
        return;
      }
      const runId = result.runId;
      const status: AppRunStatus = result.status ?? 'QUEUED';
      const now = new Date().toISOString();
      finishedHandledRef.current.delete(runId);
      setPrompt('');
      setOptimistic({ runId, prompt: text, createdAt: now });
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
    } catch (error) {
      if (!mountedRef.current) {
        return;
      }
      const code = apiErrorCode(error);
      if (code === 'A020003') {
        setBanner({ kind: 'error', message: '尚未启用默认模型，请先到「模型配置」启用默认模型后再构建。', action: 'models' });
        setDetail((prev) => (prev ? { ...prev, defaultModelReady: false } : prev));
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
    if (switchingVersionId || running) {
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

  return (
    <div className="workbench-page" data-testid="app-workbench" data-app-id={appId}>
      <header className="workbench-header">
        <div className="wb-title-group">
          <Link href="/console/apps" className="icon-btn wb-back" aria-label="返回应用工坊" title="返回应用工坊">
            <ArrowLeft size={18} aria-hidden="true" />
          </Link>
          <div className="wb-title-text">
            <h1 className="wb-name" data-testid="app-header-name" title={detail.name || '未命名应用'}>
              {detail.name || '未命名应用'}
            </h1>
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
                {detail.template || 'vite-react-ts'}
              </span>
            </div>
          </div>
        </div>
        <div className="wb-actions">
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

      <div className="workbench-body" data-collapsed={buildCollapsed ? 'true' : 'false'}>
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

              <MessageList
                messages={messagesForDisplay}
                liveBubble={liveBubble}
                emptyHint="在下方描述你想构建或修改的内容，应用构建师会开始工作；每次成功修改都会保存为新版本。"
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
                <label className="sr-only" htmlFor="build-prompt">
                  描述你的构建或修改需求
                </label>
                <textarea
                  id="build-prompt"
                  data-testid="build-prompt-input"
                  className="build-textarea"
                  value={prompt}
                  onChange={(event) => setPrompt(event.target.value)}
                  onKeyDown={handlePromptKeyDown}
                  rows={3}
                  placeholder={
                    running
                      ? '应用构建师正在运行，点击右侧「停止」可中断本次构建…'
                      : '继续描述你想修改或新增的功能，例如：把界面改成深色主题，并增加撤销上一步功能'
                  }
                  disabled={running || submitting}
                  aria-label="构建需求输入"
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
                      disabled={running || submitting}
                      aria-label="发送构建需求"
                      title={running ? '应用正在运行，请等待结束或先停止' : '发送需求'}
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

        <aside className="side-panel" aria-label="应用信息面板">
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
          </div>
          <div className="panel-content" role="tabpanel">
            {panelTab === 'versions' ? (
              <VersionsPanel
                versions={versions}
                activeRun={running}
                switchingVersionId={switchingVersionId}
                onActivate={(version) => void handleActivateVersion(version)}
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
        </aside>
      </div>
    </div>
  );
}
