'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  getAppTemplate,
  getAppTemplatePreview,
  type AppTemplatePreviewVO,
  type AppTemplateVO,
} from '@/api/app';
import { ApiError, apiErrorCode, apiErrorMessage } from '@/api/client';
import { resolvePreviewUrl, samePreviewOrigin } from '@/lib/preview';

/** `starting` poll interval for `GET .../preview?refresh=false`. */
export const POLL_INTERVAL_MS = 1500;
/** `running` renew/status-check interval (also refreshes `last_active_time`). */
export const RENEW_INTERVAL_MS = 60_000;
/** From start to first terminal state; longer than the backend's 300s start cap. */
export const START_TIMEOUT_MS = 420_000;
/** Non-blocking backoff after a `running` renew network failure: 5s, then 10s. */
export const NETWORK_BACKOFF_MS: readonly [number, number] = [5_000, 10_000];

export type TemplateExperiencePhase =
  | 'loading'
  | 'starting'
  | 'running'
  | 'paused'
  | 'error'
  | 'unavailable'
  | 'notFound';

export interface UseTemplatePreviewOptions {
  templateId: string;
  /** Test-only overrides; the route page uses the defaults above. */
  pollIntervalMs?: number;
  renewIntervalMs?: number;
  startTimeoutMs?: number;
  networkBackoffMs?: readonly [number, number];
}

export interface UseTemplatePreviewResult {
  meta: AppTemplateVO | null;
  metaError: string | null;
  preview: AppTemplatePreviewVO | null;
  phase: TemplateExperiencePhase;
  iframeLoaded: boolean;
  iframeKey: number;
  refreshing: boolean;
  networkTrouble: boolean;
  iframeUrl: string | null;
  notFoundMessage: string | null;
  onIframeLoad: () => void;
  retry: () => void;
  continueExperience: () => void;
}

/** `A020011` (or a bare HTTP 404) means "template missing / not yours". */
function isTemplateNotFound(error: unknown): boolean {
  if (apiErrorCode(error) === 'A020011') {
    return true;
  }
  return error instanceof ApiError && error.status === 404;
}

/** Backend message for the not-found card; HTTP 404 without `A020011` uses the default copy. */
function notFoundMessageFrom(error: unknown): string | null {
  if (!(error instanceof ApiError)) {
    return null;
  }
  if (apiErrorCode(error) !== 'A020011') {
    return null;
  }
  return error.message || null;
}

/**
 * State machine, polling, renewal and cancellation for the template experience
 * page (`/console/templates/{templateId}`).
 *
 * Lifecycle (see docs/体验模板体验应用模块设计.md §7.3/§7.4):
 * - initial: `getAppTemplate` + ensure (`refresh=true`) in parallel; `STOPPED`
 *   on a first ensure is retried once while keeping `loading`.
 * - `starting`: poll `refresh=false` every 1.5s; a start timeout (>420s) turns
 *   into a retryable error.
 * - `running`: renew `refresh=false` every 60s via a `setTimeout` chain; a
 *   transient network failure keeps the iframe and shows a non-blocking notice
 *   (5s/10s backoff) while `STOPPED`/`ERROR`/`A020011` move to their states.
 * - `paused` / `error`: no automatic polling; `retry` / `continueExperience`
 *   call ensure (`refresh=true`) again.
 * - cleanup aborts the in-flight requests, clears every timer and bumps the
 *   generation so stale responses are dropped.
 */
export function useTemplatePreview({
  templateId,
  pollIntervalMs = POLL_INTERVAL_MS,
  renewIntervalMs = RENEW_INTERVAL_MS,
  startTimeoutMs = START_TIMEOUT_MS,
  networkBackoffMs = NETWORK_BACKOFF_MS,
}: UseTemplatePreviewOptions): UseTemplatePreviewResult {
  const [meta, setMeta] = useState<AppTemplateVO | null>(null);
  const [metaError, setMetaError] = useState<string | null>(null);
  const [preview, setPreview] = useState<AppTemplatePreviewVO | null>(null);
  const [phase, setPhase] = useState<TemplateExperiencePhase>('loading');
  const [iframeLoaded, setIframeLoaded] = useState(false);
  const [iframeKey, setIframeKey] = useState(0);
  const [refreshing, setRefreshing] = useState(false);
  const [networkTrouble, setNetworkTrouble] = useState(false);
  const [notFoundMessage, setNotFoundMessage] = useState<string | null>(null);

  const phaseRef = useRef<TemplateExperiencePhase>('loading');
  const ensureRef = useRef<(() => void) | null>(null);
  const generationRef = useRef(0);
  const backoffFirst = networkBackoffMs[0];
  const backoffLast = networkBackoffMs[1];

  useEffect(() => {
    const controller = new AbortController();
    generationRef.current += 1;
    const generation = generationRef.current;
    let disposed = false;
    const isCurrent = () => !disposed && generationRef.current === generation && !controller.signal.aborted;

    /* ----------------------------- engine state ---------------------------- */
    let currentPhase: TemplateExperiencePhase = 'loading';
    let currentPreview: AppTemplatePreviewVO | null = null;
    let currentIframeKey = 0;
    let networkFailures = 0;
    let refreshingNow = false;
    let pendingReload = false;
    let pollInFlight = false;
    let renewInFlight = false;
    let pollTimer: ReturnType<typeof setTimeout> | null = null;
    let renewTimer: ReturnType<typeof setTimeout> | null = null;
    let startTimer: ReturnType<typeof setTimeout> | null = null;

    phaseRef.current = 'loading';
    setMeta(null);
    setMetaError(null);
    setPreview(null);
    setPhase('loading');
    setIframeLoaded(false);
    setIframeKey(0);
    setRefreshing(false);
    setNetworkTrouble(false);
    setNotFoundMessage(null);

    /* ------------------------------- helpers ------------------------------- */
    const setPhaseBoth = (next: TemplateExperiencePhase) => {
      currentPhase = next;
      phaseRef.current = next;
      setPhase(next);
    };

    const updatePreview = (next: AppTemplatePreviewVO | null) => {
      currentPreview = next;
      setPreview(next);
    };

    const clearPollTimer = () => {
      if (pollTimer !== null) {
        clearTimeout(pollTimer);
        pollTimer = null;
      }
    };

    const clearRenewTimer = () => {
      if (renewTimer !== null) {
        clearTimeout(renewTimer);
        renewTimer = null;
      }
    };

    const clearStartTimer = () => {
      if (startTimer !== null) {
        clearTimeout(startTimer);
        startTimer = null;
      }
    };

    const clearTimers = () => {
      clearPollTimer();
      clearRenewTimer();
      clearStartTimer();
    };

    const buildErrorPreview = (partial: {
      url: string | null;
      port: number | null;
      lastError: string;
      errorCode: string | null;
    }): AppTemplatePreviewVO => ({
      templateId,
      status: 'ERROR',
      url: partial.url,
      port: partial.port,
      lastError: partial.lastError,
      errorCode: partial.errorCode,
    });

    const normalizeErrorPreview = (next: AppTemplatePreviewVO): AppTemplatePreviewVO => {
      if (next.errorCode === 'A020012') {
        return { ...next, lastError: next.lastError || '模板暂不可用：模板快照缺失或已损坏' };
      }
      if (next.errorCode === 'A020013') {
        return { ...next, lastError: next.lastError || '模板预览资源已达上限，请稍后重试' };
      }
      return { ...next, lastError: next.lastError || '模板体验环境启动失败，请重试。' };
    };

    /* ----------------------------- transitions ----------------------------- */
    function enterNotFound(message: string | null) {
      clearTimers();
      pendingReload = false;
      updatePreview(null);
      setNotFoundMessage(message);
      setNetworkTrouble(false);
      setRefreshing(false);
      setIframeLoaded(false);
      setPhaseBoth('notFound');
    }

    function enterUnavailable(next: AppTemplatePreviewVO) {
      clearTimers();
      pendingReload = false;
      updatePreview(next);
      setNetworkTrouble(false);
      setIframeLoaded(false);
      setPhaseBoth('unavailable');
    }

    function enterError(next: AppTemplatePreviewVO) {
      clearTimers();
      pendingReload = false;
      updatePreview(next);
      setNetworkTrouble(false);
      setIframeLoaded(false);
      setPhaseBoth('error');
    }

    function enterPaused(next: AppTemplatePreviewVO) {
      clearTimers();
      pendingReload = false;
      updatePreview(next);
      setNetworkTrouble(false);
      setIframeLoaded(false);
      setPhaseBoth('paused');
    }

    function enterRunning(next: AppTemplatePreviewVO, options: { bumpIframeKey: boolean }) {
      clearTimers();
      pendingReload = false;
      updatePreview(next);
      if (options.bumpIframeKey) {
        currentIframeKey += 1;
        setIframeKey(currentIframeKey);
      }
      setIframeLoaded(false);
      networkFailures = 0;
      setNetworkTrouble(false);
      setPhaseBoth('running');
      scheduleRenew(renewIntervalMs);
    }

    function schedulePoll() {
      clearPollTimer();
      pollTimer = setTimeout(() => {
        pollTimer = null;
        void pollOnce();
      }, pollIntervalMs);
    }

    function scheduleRenew(delayMs: number) {
      clearRenewTimer();
      renewTimer = setTimeout(() => {
        renewTimer = null;
        void renewOnce();
      }, delayMs);
    }

    function scheduleStartTimeout() {
      clearStartTimer();
      startTimer = setTimeout(() => {
        startTimer = null;
        if (!isCurrent() || currentPhase !== 'starting') {
          return;
        }
        clearPollTimer();
        enterError(
          buildErrorPreview({
            url: currentPreview?.url ?? null,
            port: currentPreview?.port ?? null,
            lastError: '模板预览启动超时，请重试',
            errorCode: null,
          }),
        );
      }, startTimeoutMs);
    }

    function enterStarting(next: AppTemplatePreviewVO) {
      clearTimers();
      updatePreview(next);
      networkFailures = 0;
      setNetworkTrouble(false);
      setIframeLoaded(false);
      setPhaseBoth('starting');
      schedulePoll();
      scheduleStartTimeout();
    }

    function handlePreviewError(next: AppTemplatePreviewVO) {
      const normalized = normalizeErrorPreview(next);
      if (normalized.errorCode === 'A020012') {
        enterUnavailable(normalized);
      } else {
        enterError(normalized);
      }
    }

    /* -------------------------- observed transitions ----------------------- */
    function applyObserved(next: AppTemplatePreviewVO, source: 'poll' | 'renew') {
      switch (next.status) {
        case 'RUNNING': {
          if (source === 'poll') {
            // First entry bumps the iframe key; resuming after paused/error sets
            // `pendingReload` when ensure returned STARTING.
            const bump = currentIframeKey === 0 || pendingReload;
            enterRunning(next, { bumpIframeKey: bump });
          } else {
            const oldUrl = resolvePreviewUrl(currentPreview);
            const newUrl = resolvePreviewUrl(next);
            if (samePreviewOrigin(oldUrl, newUrl)) {
              // Same origin/port: keep the current iframe URL and key so play
              // state in the preview origin is not dropped by a needless reload.
              updatePreview({
                ...next,
                url: currentPreview?.url ?? next.url,
                port: currentPreview?.port ?? next.port,
              });
              networkFailures = 0;
              setNetworkTrouble(false);
              scheduleRenew(renewIntervalMs);
            } else {
              enterRunning(next, { bumpIframeKey: true });
            }
          }
          break;
        }
        case 'STARTING': {
          if (source === 'poll') {
            updatePreview(next);
            schedulePoll();
          } else {
            enterStarting(next);
          }
          break;
        }
        case 'STOPPED':
          enterPaused(next);
          break;
        case 'ERROR':
          handlePreviewError(next);
          break;
        default:
          break;
      }
    }

    async function pollOnce(): Promise<void> {
      if (!isCurrent() || currentPhase !== 'starting' || pollInFlight) {
        return;
      }
      pollInFlight = true;
      try {
        const next = await getAppTemplatePreview(templateId, false, { signal: controller.signal });
        if (!isCurrent() || currentPhase !== 'starting') {
          return;
        }
        applyObserved(next, 'poll');
      } catch (error) {
        if (!isCurrent() || currentPhase !== 'starting') {
          return;
        }
        if (isTemplateNotFound(error)) {
          enterNotFound(notFoundMessageFrom(error));
          return;
        }
        // Startup-stage network/timeout failure: retryable error state.
        enterError(
          buildErrorPreview({
            url: currentPreview?.url ?? null,
            port: currentPreview?.port ?? null,
            lastError: apiErrorMessage(error, '预览服务暂不可用，请稍后重试'),
            errorCode: null,
          }),
        );
      } finally {
        pollInFlight = false;
      }
    }

    async function renewOnce(): Promise<void> {
      if (!isCurrent() || currentPhase !== 'running' || renewInFlight) {
        return;
      }
      renewInFlight = true;
      try {
        const next = await getAppTemplatePreview(templateId, false, { signal: controller.signal });
        if (!isCurrent() || currentPhase !== 'running') {
          return;
        }
        networkFailures = 0;
        applyObserved(next, 'renew');
      } catch (error) {
        if (!isCurrent() || currentPhase !== 'running') {
          return;
        }
        if (isTemplateNotFound(error)) {
          // Template deleted / access revoked while experiencing: terminal state.
          enterNotFound(notFoundMessageFrom(error));
          return;
        }
        // Non-blocking: keep the iframe, show the notice, retry with 5s/10s backoff.
        networkFailures += 1;
        setNetworkTrouble(true);
        scheduleRenew(networkFailures <= 1 ? backoffFirst : backoffLast);
      } finally {
        renewInFlight = false;
      }
    }

    function applyEnsureResult(next: AppTemplatePreviewVO) {
      switch (next.status) {
        case 'RUNNING':
          // paused→continue / error→retry landed directly on RUNNING: reload iframe.
          enterRunning(next, { bumpIframeKey: true });
          break;
        case 'STARTING':
          // When the ensure response is STARTING, the iframe must reload once the
          // following poll reaches RUNNING.
          pendingReload = true;
          enterStarting(next);
          break;
        case 'STOPPED':
          if (currentPhase === 'paused') {
            // Still stopped: stay paused and let the user retry.
            updatePreview(next);
            setNetworkTrouble(false);
          } else {
            enterError(
              buildErrorPreview({
                url: next.url,
                port: next.port,
                lastError: '模板体验环境启动失败，请重试。',
                errorCode: null,
              }),
            );
          }
          break;
        case 'ERROR':
          handlePreviewError(next);
          break;
        default:
          break;
      }
    }

    async function runEnsure(): Promise<void> {
      if (!isCurrent() || refreshingNow) {
        return;
      }
      if (currentPhase !== 'paused' && currentPhase !== 'error') {
        return;
      }
      refreshingNow = true;
      setRefreshing(true);
      try {
        const next = await getAppTemplatePreview(templateId, true, { signal: controller.signal });
        if (!isCurrent()) {
          return;
        }
        applyEnsureResult(next);
      } catch (error) {
        if (!isCurrent()) {
          return;
        }
        if (isTemplateNotFound(error)) {
          enterNotFound(notFoundMessageFrom(error));
          return;
        }
        enterError(
          buildErrorPreview({
            url: currentPreview?.url ?? null,
            port: currentPreview?.port ?? null,
            lastError: apiErrorMessage(error, '预览服务暂不可用，请稍后重试'),
            errorCode: null,
          }),
        );
      } finally {
        refreshingNow = false;
        if (isCurrent()) {
          setRefreshing(false);
        }
      }
    }

    function applyInitialResult(next: AppTemplatePreviewVO) {
      if (next.status === 'RUNNING') {
        enterRunning(next, { bumpIframeKey: true });
      } else if (next.status === 'STARTING') {
        enterStarting(next);
      } else if (next.status === 'ERROR') {
        handlePreviewError(next);
      } else {
        enterError(
          buildErrorPreview({
            url: next.url,
            port: next.port,
            lastError: '模板体验环境启动失败，请重试。',
            errorCode: null,
          }),
        );
      }
    }

    async function loadMeta(): Promise<void> {
      try {
        const value = await getAppTemplate(templateId, { signal: controller.signal });
        if (!isCurrent() || currentPhase === 'notFound') {
          return;
        }
        setMeta(value);
      } catch (error) {
        if (!isCurrent() || currentPhase === 'notFound') {
          return;
        }
        if (isTemplateNotFound(error)) {
          enterNotFound(notFoundMessageFrom(error));
          return;
        }
        setMetaError('模板信息加载失败，请稍后重试');
      }
    }

    async function runInitialEnsure(): Promise<void> {
      let next: AppTemplatePreviewVO;
      try {
        next = await getAppTemplatePreview(templateId, true, { signal: controller.signal });
      } catch (error) {
        if (!isCurrent() || currentPhase !== 'loading') {
          return;
        }
        if (isTemplateNotFound(error)) {
          enterNotFound(notFoundMessageFrom(error));
          return;
        }
        enterError(
          buildErrorPreview({
            url: null,
            port: null,
            lastError: apiErrorMessage(error, '预览服务暂不可用，请稍后重试'),
            errorCode: null,
          }),
        );
        return;
      }
      if (!isCurrent() || currentPhase !== 'loading') {
        return;
      }
      if (next.status === 'STOPPED') {
        // Race/anomaly fallback: stay in `loading` and ensure once more; only a
        // second STOPPED becomes a retryable error.
        try {
          next = await getAppTemplatePreview(templateId, true, { signal: controller.signal });
        } catch (error) {
          if (!isCurrent() || currentPhase !== 'loading') {
            return;
          }
          if (isTemplateNotFound(error)) {
            enterNotFound(notFoundMessageFrom(error));
            return;
          }
          enterError(
            buildErrorPreview({
              url: null,
              port: null,
              lastError: apiErrorMessage(error, '预览服务暂不可用，请稍后重试'),
              errorCode: null,
            }),
          );
          return;
        }
        if (!isCurrent() || currentPhase !== 'loading') {
          return;
        }
        if (next.status === 'STOPPED') {
          enterError(
            buildErrorPreview({
              url: next.url,
              port: next.port,
              lastError: '模板体验环境启动失败，请重试。',
              errorCode: null,
            }),
          );
          return;
        }
      }
      applyInitialResult(next);
    }

    /* -------------------------- visibility wake-up ------------------------- */
    function handleVisibilityChange() {
      if (typeof document === 'undefined' || document.visibilityState !== 'visible') {
        return;
      }
      if (!isCurrent()) {
        return;
      }
      if (currentPhase === 'running') {
        clearRenewTimer();
        void renewOnce();
      } else if (currentPhase === 'starting') {
        clearPollTimer();
        void pollOnce();
      }
      // `paused` stays paused: resuming is an explicit user action.
    }

    /* -------------------------------- wiring ------------------------------- */
    ensureRef.current = () => {
      void runEnsure();
    };
    document.addEventListener('visibilitychange', handleVisibilityChange);
    void Promise.allSettled([loadMeta(), runInitialEnsure()]);

    return () => {
      disposed = true;
      generationRef.current += 1;
      controller.abort();
      clearTimers();
      ensureRef.current = null;
      document.removeEventListener('visibilitychange', handleVisibilityChange);
    };
    // `backoffFirst`/`backoffLast` are the primitive values of `networkBackoffMs`.
  }, [templateId, pollIntervalMs, renewIntervalMs, startTimeoutMs, backoffFirst, backoffLast]);

  const handleIframeLoad = useCallback(() => {
    if (phaseRef.current === 'running') {
      setIframeLoaded(true);
    }
  }, []);

  const retry = useCallback(() => {
    ensureRef.current?.();
  }, []);

  const continueExperience = useCallback(() => {
    ensureRef.current?.();
  }, []);

  return {
    meta,
    metaError,
    preview,
    phase,
    iframeLoaded,
    iframeKey,
    refreshing,
    networkTrouble,
    iframeUrl: resolvePreviewUrl(preview),
    notFoundMessage,
    onIframeLoad: handleIframeLoad,
    retry,
    continueExperience,
  };
}
