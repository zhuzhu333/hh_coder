/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hh.ai.app.service;

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppTemplatePreviewVO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.app.runtime.ContainerSpec;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Lifecycle of the shared per-template experience preview.
 *
 * <p>Every app template owns at most one preview row ({@code t_app_template_preview}), one
 * preview container {@code hh-tpl-{templateId}} (label {@code hh.app.kind=template-preview}),
 * one named {@code node_modules} volume {@code hh-tpl-{templateId}-modules}, one stable host
 * port and one preview workspace {@code {workspace}/_template_previews/{templateId}/output}
 * restored read-only from the template snapshot. All clients opening the same template share
 * that single instance.</p>
 *
 * <p>Key invariants (see {@code docs/体验模板体验应用模块设计.md} §5):</p>
 * <ul>
 *   <li><b>Single flight:</b> {@code inFlight} maps a template id to a claim token. A claim
 *       means the start task is alive in this process and is authoritative — it is never
 *       expired by age. Concurrent {@code ensure} calls return {@code STARTING} without
 *       writing; a stale {@code STARTING} row with no local claim is taken over immediately.
 *       {@code runStart}'s {@code finally} removes the claim conditionally by token.</li>
 *   <li><b>Lock order:</b> {@code capacityLock → templateLock → allocator.lock}. No path takes
 *       {@code capacityLock} while holding a {@code templateLock}. Template locks are only
 *       held for short database/decision work — snapshot restore, Docker operations, health
 *       probes and capacity eviction all run outside the template lock.</li>
 *   <li><b>Atomic failure settlement:</b> {@code settleClaimFailure} verifies the claim token
 *       under the template lock, then writes ERROR (or deletes a freshly created row) before
 *       conditionally removing the claim.</li>
 *   <li><b>ERROR rows hold no running container:</b> every path that writes ERROR best-effort
 *       removes the container first; the idle cleanup's step 0 and startup reconciliation
 *       converge any leftovers.</li>
 *   <li><b>Read-only observation:</b> {@code refresh=false} may only renew
 *       {@code last_active_time} for a healthy, workspace-ready {@code RUNNING} preview; it
 *       never starts containers, creates rows, allocates ports or persists transient
 *       ERROR/STOPPED states.</li>
 * </ul>
 */
@Slf4j
@Service
public class AppTemplatePreviewService {

    private static final String MARKER_FILE = ".tree-hash";
    private static final String OUTPUT_DIR = "output";
    private static final String STAGING_PREFIX = "output.staging-";
    private static final String OLD_PREFIX = "output.old-";
    private static final String MARKER_TMP_PREFIX = ".tree-hash.tmp-";
    private static final String CONTAINER_APP_ROOT = "/app";
    private static final int CONTAINER_PORT = 5173;
    private static final long HEALTH_POLL_INTERVAL_MILLIS = 700L;
    private static final long IN_FLIGHT_POLL_MILLIS = 100L;
    private static final long REMOVE_WAIT_TIMEOUT_MILLIS = 420_000L;
    private static final int MAX_PORT_ALLOCATE_ATTEMPTS = 3;
    private static final int MAX_ERROR_CHARS = 500;
    private static final int MAX_RUNTIME_DETAIL_CHARS = 400;
    private static final int MAX_LOG_DETAIL_CHARS = 200;
    private static final Pattern SAFE_TEMPLATE_SEGMENT = Pattern.compile("^[A-Za-z0-9_-]+$");
    private static final String DOCKER_UNAVAILABLE_MESSAGE =
            "应用运行时不可用：未检测到 Docker，请确认 Docker Desktop 已启动";
    private static final String START_FAILED_MESSAGE = "模板预览启动失败，请重试";
    private static final String SWAP_FAILED_MESSAGE = "模板预览工作区重建失败，请重试";
    private static final String STATE_SAVE_FAILED_MESSAGE = "模板预览状态保存失败，请重试";
    private static final String PORT_MISSING_MESSAGE = "模板预览端口缺失，请重试";
    private static final String HEALTH_TRANSIENT_MESSAGE = "模板预览健康检查失败，请点击重试恢复";
    private static final String START_TIMEOUT_TRANSIENT_MESSAGE = "模板预览启动超时，请点击重试";

    private final AppTemplateService templateService;
    private final AppTemplatePreviewMapper previewMapper;
    private final AppRuntimeClient runtime;
    private final AppPreviewService appPreviewService;
    private final AppSnapshotSupport snapshotSupport;
    private final AppPreviewPortAllocator portAllocator;
    private final WorkspaceProperties workspaceProperties;
    private final AppProperties properties;
    private final Executor templatePreviewExecutor;

    /** Per-template short critical sections (state row reads/decisions/writes). */
    private final ConcurrentHashMap<String, ReentrantLock> templateLocks = new ConcurrentHashMap<>();

    /** In-process single-flight claims: templateId → claimToken. */
    private final ConcurrentHashMap<String, Long> inFlight = new ConcurrentHashMap<>();

    /** Serializes capacity counting + LRU eviction; always taken before a template lock. */
    private final ReentrantLock capacityLock = new ReentrantLock();

    /** Template ids currently being removed by {@link #removeTemplatePreview(String)}. */
    private final Set<String> removing = ConcurrentHashMap.newKeySet();

    public AppTemplatePreviewService(AppTemplateService templateService,
                                     AppTemplatePreviewMapper previewMapper,
                                     AppRuntimeClient runtime,
                                     AppPreviewService appPreviewService,
                                     AppSnapshotSupport snapshotSupport,
                                     AppPreviewPortAllocator portAllocator,
                                     WorkspaceProperties workspaceProperties,
                                     AppProperties properties,
                                     @Qualifier("templatePreviewExecutor") Executor templatePreviewExecutor) {
        this.templateService = templateService;
        this.previewMapper = previewMapper;
        this.runtime = runtime;
        this.appPreviewService = appPreviewService;
        this.snapshotSupport = snapshotSupport;
        this.portAllocator = portAllocator;
        this.workspaceProperties = workspaceProperties;
        this.properties = properties;
        this.templatePreviewExecutor = templatePreviewExecutor;
    }

    // ------------------------------------------------------------------
    // Public entry points
    // ------------------------------------------------------------------

    /**
     * {@code refresh=true}: ensures the shared preview for the current user's template and
     * returns its current state. May create the row/port and submit the background start task,
     * but never blocks until {@code RUNNING} — with an asynchronous executor the first call
     * returns {@code STARTING}; with a synchronous executor (tests) it may already return
     * {@code RUNNING}/{@code ERROR}.
     *
     * @param templateId template id (validated through {@link AppTemplateService#requireOwnedTemplate})
     * @return current preview state; never {@code null}
     */
    public AppTemplatePreviewVO ensureTemplatePreview(String templateId) {
        AppTemplateDO template = templateService.requireOwnedTemplate(templateId);
        String id = safeTemplateSegment(template.getId());
        if (removing.contains(id)) {
            // The template is being removed; do not start anything for it.
            throw new ClientException(AppErrorCode.APP_TEMPLATE_NOT_FOUND);
        }
        Path snapshot = tryResolveSnapshot(template);
        boolean snapshotExists = snapshot != null && Files.isRegularFile(snapshot);

        // Fast path: a persisted RUNNING preview is reused (and renewed) only after an
        // out-of-lock health + workspace probe. If the snapshot is missing the lock decision
        // below takes precedence and marks the preview unavailable.
        if (snapshotExists) {
            AppTemplatePreviewDO candidate = previewMapper.selectById(id);
            if (candidate != null && AppConstants.PREVIEW_STATUS_RUNNING.equals(candidate.getStatus())) {
                Integer candidatePort = candidate.getHostPort();
                boolean healthy = candidatePort != null && appPreviewService.isHealthy(candidatePort);
                boolean workspaceOk = healthy && workspaceReady(template);
                if (healthy && workspaceOk) {
                    ReentrantLock lock = lockFor(id);
                    lock.lock();
                    try {
                        AppTemplatePreviewDO cur = previewMapper.selectById(id);
                        if (cur == null) {
                            return syntheticStopped(id);
                        }
                        if (AppConstants.PREVIEW_STATUS_RUNNING.equals(cur.getStatus())
                                && Objects.equals(cur.getHostPort(), candidatePort)
                                && treeHashMatches(cur.getTreeHash(), template.getTreeHash())) {
                            Date now = new Date();
                            cur.setLastActiveTime(now);
                            cur.setUpdateTime(now);
                            cur.setLastError(null);
                            cur.setErrorCode(null);
                            if (!StringUtils.hasText(cur.getTreeHash())) {
                                // Heal legacy/reconciled rows: the workspace was just verified against
                                // the template's current tree_hash, so the row may record it.
                                cur.setTreeHash(template.getTreeHash());
                            }
                            previewMapper.updateById(cur);
                            log.debug("Template preview reused. templateId={}, port={}", id, cur.getHostPort());
                            return toVO(cur);
                        }
                        // State changed while probing: return the latest state, never overwrite it.
                        return toVO(cur);
                    } finally {
                        lock.unlock();
                    }
                }
            }
        }

        boolean needStart = false;
        boolean rowCreated = false;
        boolean claimed = false;
        long claimToken = 0L;
        AppTemplatePreviewDO row = null;
        ReentrantLock lock = lockFor(id);
        lock.lock();
        try {
            row = previewMapper.selectById(id);

            // Snapshot missing: never start a container. Mark an existing row unavailable and
            // clean up any container outside the lock; without a row return a synthetic ERROR.
            if (!snapshotExists) {
                if (row != null) {
                    Date now = new Date();
                    applyError(row, AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code(),
                            AppErrorCode.APP_TEMPLATE_UNAVAILABLE.message());
                    row.setLastActiveTime(row.getLastActiveTime() == null ? now : row.getLastActiveTime());
                    previewMapper.updateById(row);
                    lock.unlock();
                    try {
                        removeContainerIfAny(id);
                    } catch (RuntimeException ex) {
                        log.warn("Failed to clean up container for unavailable template preview. templateId={}", id, ex);
                    }
                    return toVOOrStopped(id, previewMapper.selectById(id));
                }
                return syntheticError(id, AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code(),
                        AppErrorCode.APP_TEMPLATE_UNAVAILABLE.message());
            }

            if (row == null) {
                // First experience: allocate a port (high → low), insert STARTING, then claim.
                boolean inserted = false;
                RuntimeException lastInsertFailure = null;
                for (int attempt = 0; attempt < MAX_PORT_ALLOCATE_ATTEMPTS && !inserted && row == null; attempt++) {
                    int port = portAllocator.allocateForTemplate();
                    Date now = new Date();
                    AppTemplatePreviewDO created = AppTemplatePreviewDO.builder()
                            .templateId(id)
                            .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                            .containerName(containerNameFor(id))
                            .hostPort(port)
                            .previewUrl(properties.previewUrl(id, port))
                            .status(AppConstants.PREVIEW_STATUS_STARTING)
                            .createTime(now)
                            .updateTime(now)
                            .lastActiveTime(now)
                            .build();
                    try {
                        previewMapper.insert(created);
                        portAllocator.release(port);
                        row = created;
                        rowCreated = true;
                        inserted = true;
                    } catch (org.springframework.dao.DuplicateKeyException ex) {
                        // The port was never persisted by this attempt; release the reservation.
                        portAllocator.release(port);
                        AppTemplatePreviewDO raced = previewMapper.selectById(id);
                        if (raced != null) {
                            // Primary-key race: another request already created the row for this
                            // template; continue with it as an existing row.
                            row = raced;
                        }
                        // Otherwise it was a host_port unique conflict: retry with a new port.
                    } catch (RuntimeException ex) {
                        portAllocator.release(port);
                        log.warn("Failed to persist template preview row. templateId={}", id, ex);
                        lastInsertFailure = ex;
                        break;
                    }
                }
                if (row == null) {
                    if (lastInsertFailure != null) {
                        return syntheticError(id, AppErrorCode.APP_INTERNAL_ERROR.code(), STATE_SAVE_FAILED_MESSAGE);
                    }
                    return syntheticError(id, AppErrorCode.APP_RUNTIME_UNAVAILABLE.code(), START_FAILED_MESSAGE);
                }
                if (rowCreated) {
                    needStart = true;
                }
            }

            if (!rowCreated) {
                // Normalize a persisted row that predates a field (or was written by an older
                // version): canonical container name, provider, status, preview URL and port.
                boolean changed = false;
                if (!StringUtils.hasText(row.getContainerName())) {
                    row.setContainerName(containerNameFor(id));
                    changed = true;
                }
                if (!StringUtils.hasText(row.getProvider())) {
                    row.setProvider(AppConstants.PREVIEW_PROVIDER_DOCKER);
                    changed = true;
                }
                if (!StringUtils.hasText(row.getStatus())) {
                    row.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
                    changed = true;
                }
                if (row.getHostPort() == null) {
                    int port = portAllocator.allocateForTemplate();
                    try {
                        row.setHostPort(port);
                        row.setPreviewUrl(properties.previewUrl(id, port));
                        row.setUpdateTime(new Date());
                        previewMapper.updateById(row);
                        portAllocator.release(port);
                        changed = false;
                    } catch (RuntimeException ex) {
                        portAllocator.release(port);
                        log.warn("Failed to persist template preview port. templateId={}", id, ex);
                        return syntheticError(id, AppErrorCode.APP_INTERNAL_ERROR.code(), STATE_SAVE_FAILED_MESSAGE);
                    }
                } else if (!StringUtils.hasText(row.getPreviewUrl())) {
                    row.setPreviewUrl(properties.previewUrl(id, row.getHostPort()));
                    changed = true;
                }
                if (changed) {
                    row.setUpdateTime(new Date());
                    previewMapper.updateById(row);
                }

                // Decide whether a start/restore task is needed. A persisted RUNNING row only
                // reaches this point when the out-of-lock probe above failed.
                if (AppConstants.PREVIEW_STATUS_RUNNING.equals(row.getStatus())) {
                    needStart = true;
                } else if (AppConstants.PREVIEW_STATUS_STARTING.equals(row.getStatus())) {
                    if (inFlight.get(id) != null) {
                        // Single flight in progress: return STARTING without writing.
                        return toVO(row);
                    }
                    // STARTING without a local claim: stale row from a restart/crash or another
                    // instance. Take over immediately (never expire claims by age).
                    needStart = true;
                } else {
                    needStart = true;
                }
            }

            if (needStart) {
                if (inFlight.get(id) != null) {
                    // Another request claimed the start concurrently; return the latest state.
                    return toVO(row);
                }
                claimToken = nextClaimToken();
                inFlight.put(id, claimToken);
                if (!rowCreated) {
                    Date now = new Date();
                    row.setStatus(AppConstants.PREVIEW_STATUS_STARTING);
                    row.setLastError(null);
                    row.setErrorCode(null);
                    row.setLastActiveTime(now);
                    row.setUpdateTime(now);
                    previewMapper.updateById(row);
                }
                claimed = true;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }

        if (!claimed) {
            return toVOOrStopped(id, row);
        }

        // Post-claim work runs outside the template lock: capacity eviction (may stop another
        // container) and task submission. On failure the claim is settled atomically.
        boolean submitted = false;
        try {
            boolean capacityOk = enforceCapacity(id);
            if (!capacityOk) {
                return settleClaimFailure(id, claimToken, rowCreated,
                        AppErrorCode.APP_TEMPLATE_PREVIEW_LIMIT.code(),
                        AppErrorCode.APP_TEMPLATE_PREVIEW_LIMIT.message());
            }
            long token = claimToken;
            templatePreviewExecutor.execute(() -> runStart(id, token));
            submitted = true;
            return toVOOrStopped(id, previewMapper.selectById(id));
        } catch (Throwable ex) {
            if (!submitted) {
                log.warn("Failed to submit template preview start task. templateId={}", id, ex);
                return settleClaimFailure(id, claimToken, rowCreated,
                        AppErrorCode.APP_INTERNAL_ERROR.code(), START_FAILED_MESSAGE);
            }
            // The task is already running in the background and owns the claim; do not mark
            // ERROR or clear the claim here — runStart settles the final state.
            log.warn("Template preview start task submitted but post-claim step failed. templateId={}", id, ex);
            return toVOOrStopped(id, row);
        }
    }

    /**
     * {@code refresh=false}: read-only state observation plus renewal. The only write allowed is
     * refreshing {@code last_active_time}/{@code update_time} for a {@code RUNNING} preview that
     * is healthy and whose workspace matches the template. No container is started, no row is
     * created, no port is allocated, and transient ERROR/STOPPED states are never persisted.
     *
     * @param templateId template id (validated through {@link AppTemplateService#requireOwnedTemplate})
     * @return observed state; the returned VO may be transient (ERROR/STOPPED) without touching the row
     */
    public AppTemplatePreviewVO viewTemplatePreview(String templateId) {
        AppTemplateDO template = templateService.requireOwnedTemplate(templateId);
        String id = safeTemplateSegment(template.getId());
        AppTemplatePreviewDO row = previewMapper.selectById(id);
        if (row == null) {
            return syntheticStopped(id);
        }
        String status = StringUtils.hasText(row.getStatus())
                ? row.getStatus() : AppConstants.PREVIEW_STATUS_STOPPED;
        if (AppConstants.PREVIEW_STATUS_RUNNING.equals(status)) {
            boolean treeChanged = StringUtils.hasText(row.getTreeHash())
                    && !hashEquals(row.getTreeHash(), template.getTreeHash());
            boolean workspaceOk = !treeChanged && workspaceReady(template);
            if (treeChanged || !workspaceOk) {
                // Template updated or workspace cache invalid: transient STOPPED (not persisted).
                // The user's "continue experience" action calls ensure and rebuilds.
                return AppTemplatePreviewVO.builder()
                        .templateId(id)
                        .status(AppConstants.PREVIEW_STATUS_STOPPED)
                        .url(urlFor(row))
                        .port(row.getHostPort())
                        .lastError(null)
                        .errorCode(null)
                        .build();
            }
            if (row.getHostPort() == null || !appPreviewService.isHealthy(row.getHostPort())) {
                // One failed health probe must not pollute the shared row: transient ERROR.
                return AppTemplatePreviewVO.builder()
                        .templateId(id)
                        .status(AppConstants.PREVIEW_STATUS_ERROR)
                        .url(urlFor(row))
                        .port(row.getHostPort())
                        .lastError(HEALTH_TRANSIENT_MESSAGE)
                        .errorCode(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code())
                        .build();
            }
            // Healthy and ready: renew last_active_time after re-confirming the row under lock.
            Integer probedPort = row.getHostPort();
            ReentrantLock lock = lockFor(id);
            lock.lock();
            try {
                AppTemplatePreviewDO cur = previewMapper.selectById(id);
                if (cur == null) {
                    return syntheticStopped(id);
                }
                if (AppConstants.PREVIEW_STATUS_RUNNING.equals(cur.getStatus())
                        && Objects.equals(cur.getHostPort(), probedPort)
                        && treeHashMatches(cur.getTreeHash(), template.getTreeHash())
                        && workspaceOk) {
                    Date now = new Date();
                    cur.setLastActiveTime(now);
                    cur.setUpdateTime(now);
                    if (!StringUtils.hasText(cur.getTreeHash())) {
                        // The workspace was verified against the template above; record the hash so
                        // future renewals/ensure probes pass the tree_hash confirmation as well.
                        cur.setTreeHash(template.getTreeHash());
                    }
                    previewMapper.updateById(cur);
                    log.debug("Template preview renewed. templateId={}, port={}", id, cur.getHostPort());
                    return toVO(cur);
                }
                return toVO(cur);
            } finally {
                lock.unlock();
            }
        }
        if (AppConstants.PREVIEW_STATUS_STARTING.equals(status)) {
            if (inFlight.get(id) == null) {
                // Stale STARTING without a live task (restart/crash/multi-instance write):
                // transient timeout error; the user's retry calls ensure and takes over.
                return AppTemplatePreviewVO.builder()
                        .templateId(id)
                        .status(AppConstants.PREVIEW_STATUS_ERROR)
                        .url(urlFor(row))
                        .port(row.getHostPort())
                        .lastError(START_TIMEOUT_TRANSIENT_MESSAGE)
                        .errorCode(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code())
                        .build();
            }
            // A local claim means the task is alive — no age-based expiry.
            return toVO(row);
        }
        // STOPPED / ERROR: return as-is. Never starts, never migrates state.
        return toVO(row);
    }

    /**
     * Startup reconciliation: aligns persisted preview rows with real Docker state and cleans
     * orphan containers, volumes and preview workspaces. Never starts any preview and never
     * touches application previews ({@code hh-app-*}), application data, template snapshots or
     * thumbnails. Each row is isolated in its own try/catch so one bad row cannot abort the
     * rest of the reconciliation.
     */
    public void reconcileOnStartup() {
        int orphansRemoved = 0;
        try {
            Set<String> knownContainers = new HashSet<>();
            Set<String> knownRowIds = new HashSet<>();
            List<AppTemplatePreviewDO> rows = safeSelectAll();
            for (AppTemplatePreviewDO row : rows) {
                if (row == null || !StringUtils.hasText(row.getTemplateId())) {
                    continue;
                }
                String id = row.getTemplateId();
                if (!isSafeTemplateSegment(id)) {
                    log.warn("Skip reconciling template preview row with illegal template id");
                    continue;
                }
                knownRowIds.add(id);
                try {
                    AppTemplateDO template = templateService.findTemplate(id);
                    if (template == null) {
                        // The template row is gone: remove its container, volume, workspace and
                        // preview row (never template snapshots/thumbnails).
                        cleanupResources(id);
                        orphansRemoved++;
                        continue;
                    }
                    String name = containerNameFor(id);
                    knownContainers.add(name);

                    // Snapshot existence is checked once; a missing snapshot makes the preview
                    // unavailable until the snapshot is restored.
                    Path snapshot = tryResolveSnapshot(template);
                    boolean snapshotExists = snapshot != null && Files.isRegularFile(snapshot);
                    if (!snapshotExists) {
                        // Snapshot missing: the preview must become unavailable. Container removal is
                        // best effort — a Docker failure must not prevent the row from being marked
                        // ERROR/A020012 (the cleanup step 0 and the next reconcile retry the removal).
                        try {
                            runtime.removeContainer(name);
                        } catch (RuntimeException ex) {
                            log.warn("Failed to remove container of unavailable template preview. templateId={}", id, ex);
                        }
                        AppTemplatePreviewDO updated = null;
                        ReentrantLock lock = lockFor(id);
                        lock.lock();
                        try {
                            AppTemplatePreviewDO cur = previewMapper.selectById(id);
                            if (cur != null) {
                                applyError(cur, AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code(),
                                        AppErrorCode.APP_TEMPLATE_UNAVAILABLE.message());
                                cur.setContainerName(name);
                                cur.setContainerId(null);
                                previewMapper.updateById(cur);
                                updated = cur;
                            }
                        } finally {
                            lock.unlock();
                        }
                        if (updated != null) {
                            cleanupEmptyNodeModulesMountPoint(previewOutput(id));
                        }
                        continue;
                    }

                    // Probe Docker state outside the template lock.
                    boolean dockerAvailable = runtime.dockerAvailable();
                    boolean containerExists = dockerAvailable && runtime.containerExists(name);
                    boolean runningNow = false;
                    String containerId = null;
                    if (containerExists) {
                        runningNow = runtime.isRunning(name);
                        containerId = runtime.containerId(name);
                    }
                    boolean healthyNow = false;
                    boolean workspaceOk = false;
                    if (runningNow && row.getHostPort() != null) {
                        healthyNow = appPreviewService.isHealthy(row.getHostPort());
                        workspaceOk = workspaceReady(template);
                    }
                    boolean keepRunning = runningNow && healthyNow && workspaceOk;
                    if (runningNow && !keepRunning) {
                        // Running but unhealthy or serving a workspace that does not match the
                        // template hash: stop it so no stale/broken preview is served; the next
                        // ensure restarts/rebuilds it.
                        runtime.stopContainer(name);
                    }
                    String targetStatus;
                    String targetContainerId;
                    if (containerExists) {
                        targetStatus = keepRunning
                                ? AppConstants.PREVIEW_STATUS_RUNNING
                                : AppConstants.PREVIEW_STATUS_STOPPED;
                        targetContainerId = containerId;
                    } else {
                        targetStatus = AppConstants.PREVIEW_STATUS_STOPPED;
                        targetContainerId = null;
                    }
                    AppTemplatePreviewDO updated = null;
                    ReentrantLock lock = lockFor(id);
                    lock.lock();
                    try {
                        AppTemplatePreviewDO cur = previewMapper.selectById(id);
                        if (cur == null) {
                            continue;
                        }
                        cur.setStatus(targetStatus);
                        cur.setLastError(null);
                        cur.setErrorCode(null);
                        cur.setContainerId(targetContainerId);
                        cur.setContainerName(name);
                        if (AppConstants.PREVIEW_STATUS_RUNNING.equals(targetStatus)) {
                            // Refresh activity so a healthy preview surviving a restart is not
                            // immediately reclaimed by the idle cleanup.
                            cur.setTreeHash(template.getTreeHash());
                            cur.setDependencyHash(appPreviewService.dependencyHash(previewOutput(id)));
                            cur.setLastActiveTime(new Date());
                        }
                        cur.setUpdateTime(new Date());
                        previewMapper.updateById(cur);
                        updated = cur;
                    } finally {
                        lock.unlock();
                    }
                    if (updated != null && !AppConstants.PREVIEW_STATUS_RUNNING.equals(updated.getStatus())) {
                        cleanupEmptyNodeModulesMountPoint(previewOutput(id));
                    }
                } catch (RuntimeException ex) {
                    log.warn("Failed to reconcile template preview. templateId={}", id, ex);
                }
            }

            // Orphan managed containers: only kind=template-preview and hh-tpl-* names. Application
            // containers (hh-app-*) and foreign containers are never touched.
            if (runtime.dockerAvailable()) {
                List<String> managed = runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND);
                if (managed != null) {
                    for (String name : managed) {
                        if (name == null || !name.startsWith(AppConstants.TEMPLATE_PREVIEW_CONTAINER_PREFIX)) {
                            continue;
                        }
                        if (knownContainers.contains(name)) {
                            continue;
                        }
                        String orphanId = name.substring(AppConstants.TEMPLATE_PREVIEW_CONTAINER_PREFIX.length());
                        if (!isSafeTemplateSegment(orphanId)) {
                            log.warn("Skip orphan template preview container with illegal name");
                            continue;
                        }
                        try {
                            runtime.removeContainer(name);
                            orphansRemoved++;
                            log.info("Removed orphan template preview container. name={}", name);
                        } catch (RuntimeException ex) {
                            log.warn("Failed to remove orphan template preview container. name={}", name, ex);
                            continue;
                        }
                        boolean templateExists;
                        try {
                            templateExists = templateService.findTemplate(orphanId) != null;
                        } catch (RuntimeException ex) {
                            templateExists = true;
                        }
                        if (!templateExists) {
                            // Template is gone: the dependency volume is an orphan too. If the
                            // template still exists, keep the volume so a re-created preview can
                            // reuse installed dependencies.
                            try {
                                runtime.removeVolume(volumeNameFor(orphanId));
                            } catch (RuntimeException ex) {
                                log.warn("Failed to remove orphan template preview volume. templateId={}", orphanId, ex);
                            }
                        }
                    }
                }
            }

            // Orphan preview workspaces under _template_previews:
            //  - directories whose template is gone or whose state row was removed → delete
            //  - known directories → drop leftover staging/old/marker-temp artifacts
            Path root = previewRoot();
            if (Files.isDirectory(root)) {
                try (Stream<Path> children = Files.list(root)) {
                    for (Path child : children.toList()) {
                        try {
                            if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            String dirName = child.getFileName().toString();
                            if (!isSafeTemplateSegment(dirName)) {
                                continue;
                            }
                            if (Files.isSymbolicLink(child)) {
                                continue;
                            }
                            boolean templateExists = templateService.findTemplate(dirName) != null;
                            if (!templateExists || !knownRowIds.contains(dirName)) {
                                deleteRecursively(child);
                                orphansRemoved++;
                                log.info("Removed orphan template preview workspace. dir={}", dirName);
                            } else {
                                cleanupStaleWorkspaceArtifacts(child);
                            }
                        } catch (RuntimeException ex) {
                            log.warn("Failed to clean template preview workspace entry. entry={}",
                                    child.getFileName(), ex);
                        }
                    }
                } catch (IOException ex) {
                    log.warn("Failed to scan template preview root for orphans: {}", ex.getMessage());
                }
            }

            int runningCount = 0;
            int stoppedCount = 0;
            int errorCount = 0;
            for (AppTemplatePreviewDO current : safeSelectAll()) {
                if (current == null) {
                    continue;
                }
                String status = current.getStatus();
                if (AppConstants.PREVIEW_STATUS_RUNNING.equals(status)) {
                    runningCount++;
                } else if (AppConstants.PREVIEW_STATUS_ERROR.equals(status)) {
                    errorCount++;
                } else {
                    stoppedCount++;
                }
            }
            log.info("Template preview reconcile finished. rows={}, running={}, stopped={}, error={}, orphansRemoved={}",
                    rows.size(), runningCount, stoppedCount, errorCount, orphansRemoved);
        } catch (RuntimeException ex) {
            log.warn("Template preview reconcile on startup failed", ex);
        }
    }

    /**
     * Periodic cleanup (same cadence as application previews):
     * <ol>
     *   <li>best-effort container removal for every {@code ERROR} row (converges the
     *       "ERROR rows hold no running container" invariant);</li>
     *   <li>idle stop for {@code RUNNING} previews not active since {@code idle-ttl} — keeps
     *       row, port, workspace and dependency volume;</li>
     *   <li>over-limit convergence by LRU when the configured max count was lowered or
     *       concurrent starts overshot.</li>
     * </ol>
     */
    @Scheduled(fixedDelayString = "${hh.app.cleanup-interval:PT1M}",
            initialDelayString = "${hh.app.cleanup-interval:PT1M}")
    public void cleanupIdleTemplatePreviews() {
        try {
            long cutoff = System.currentTimeMillis() - properties.getTemplatePreviewIdleTtl().toMillis();
            List<AppTemplatePreviewDO> rows = safeSelectAll();

            // Step 0: best-effort container cleanup for ERROR rows. Row state is untouched.
            for (AppTemplatePreviewDO row : rows) {
                if (row == null || !AppConstants.PREVIEW_STATUS_ERROR.equals(row.getStatus())) {
                    continue;
                }
                String id = row.getTemplateId();
                if (!isSafeTemplateSegment(id)) {
                    continue;
                }
                try {
                    removeContainerIfAny(id);
                } catch (RuntimeException ex) {
                    log.warn("Failed to clean up container of errored template preview. templateId={}", id, ex);
                }
            }

            // Step 1: idle stop. Row, port, workspace and volume are retained for a fast resume.
            for (AppTemplatePreviewDO snapshot : rows) {
                if (snapshot == null || !AppConstants.PREVIEW_STATUS_RUNNING.equals(snapshot.getStatus())) {
                    continue;
                }
                String id = snapshot.getTemplateId();
                if (!isSafeTemplateSegment(id)) {
                    continue;
                }
                ReentrantLock lock = lockFor(id);
                lock.lock();
                try {
                    AppTemplatePreviewDO cur = previewMapper.selectById(id);
                    if (cur == null || !AppConstants.PREVIEW_STATUS_RUNNING.equals(cur.getStatus())) {
                        continue;
                    }
                    Date lastActive = cur.getLastActiveTime();
                    if (lastActive != null && lastActive.getTime() > cutoff) {
                        continue;
                    }
                    try {
                        String name = containerNameFor(id);
                        if (runtime.containerExists(name) && runtime.isRunning(name)) {
                            runtime.stopContainer(name);
                        }
                        cur.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
                        cur.setLastError(null);
                        cur.setErrorCode(null);
                        cur.setUpdateTime(new Date());
                        previewMapper.updateById(cur);
                        cleanupEmptyNodeModulesMountPoint(previewOutput(id));
                        log.info("Idle template preview stopped. templateId={}, port={}", id, cur.getHostPort());
                    } catch (RuntimeException ex) {
                        log.warn("Failed to stop idle template preview. templateId={}", id, ex);
                    }
                } finally {
                    lock.unlock();
                }
            }

            // Step 2: over-limit LRU convergence (same lock order as enforceCapacity).
            int max = properties.getTemplatePreviewMaxCount();
            if (max > 0) {
                capacityLock.lock();
                try {
                    Set<String> tried = new HashSet<>();
                    while (true) {
                        List<AppTemplatePreviewDO> active = activeRows();
                        if (active.size() <= max) {
                            break;
                        }
                        AppTemplatePreviewDO victim = oldestRunningVictim(active, null, tried);
                        if (victim == null) {
                            // Only STARTING previews remain: nothing can be evicted safely here;
                            // ensure's enforceCapacity keeps the limit for new starts.
                            break;
                        }
                        String victimId = victim.getTemplateId();
                        tried.add(victimId);
                        if (!isSafeTemplateSegment(victimId)) {
                            continue;
                        }
                        ReentrantLock victimLock = lockFor(victimId);
                        victimLock.lock();
                        try {
                            evictRunningPreview(victimId, victim.getLastActiveTime());
                        } finally {
                            victimLock.unlock();
                        }
                    }
                } finally {
                    capacityLock.unlock();
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Template preview idle cleanup failed", ex);
        }
    }

    /**
     * Template deletion cleanup contract (no deletion UI yet): removes the preview container,
     * dependency volume, preview workspace and state row. The template snapshot
     * ({@code _templates/...}), thumbnail ({@code _app_templates/...}) and application data are
     * never touched.
     *
     * @param templateId template id
     */
    public void removeTemplatePreview(String templateId) {
        if (!StringUtils.hasText(templateId)) {
            throw new ClientException(AppErrorCode.APP_INVALID_REQUEST);
        }
        String id = templateId.trim();
        // Validate the path segment before touching any state.
        Path previewDir = previewRootFor(id);
        removing.add(id);
        try {
            String name;
            ReentrantLock lock = lockFor(id);
            lock.lock();
            try {
                AppTemplatePreviewDO row = previewMapper.selectById(id);
                name = row != null && StringUtils.hasText(row.getContainerName())
                        ? row.getContainerName() : containerNameFor(id);
            } finally {
                lock.unlock();
            }
            // 1. Stop/remove the container outside the lock so a running task can observe
            //    `removing` and self-clean instead of publishing state.
            removeContainerQuietly(name, id);
            // 2. Wait (bounded) for an in-flight start task to finish; it checks `removing`
            //    before and after creating the container and cleans up its own resources.
            awaitInFlightFinished(id, REMOVE_WAIT_TIMEOUT_MILLIS);
            removeContainerQuietly(name, id);
            try {
                runtime.removeVolume(volumeNameFor(id));
            } catch (RuntimeException ex) {
                log.warn("Failed to remove template preview volume. templateId={}", id, ex);
            }
            // 3. Delete the state row (the port returns to the allocator pool).
            try {
                previewMapper.deleteById(id);
            } catch (RuntimeException ex) {
                log.warn("Failed to delete template preview row. templateId={}", id, ex);
            }
            // 4. Delete only the preview workspace _template_previews/{templateId}.
            deleteRecursively(previewDir);
            log.info("Template preview removed. templateId={}", id);
        } finally {
            removing.remove(id);
        }
    }

    // ------------------------------------------------------------------
    // Paths / diagnostics
    // ------------------------------------------------------------------

    /** Root of template preview workspaces: {@code {workspace}/_template_previews}. */
    public Path previewRoot() {
        return workspaceProperties.basePath()
                .resolve(AppConstants.TEMPLATE_PREVIEW_DIR)
                .normalize();
    }

    /**
     * Preview application root: {@code {workspace}/_template_previews/{templateId}/output}.
     *
     * @param templateId template id; must match {@code ^[A-Za-z0-9_-]+$}
     * @return normalized output directory below {@link #previewRoot()}
     * @throws ServiceException when the id is not a safe path segment
     */
    public Path previewOutput(String templateId) {
        return previewRootFor(templateId).resolve(OUTPUT_DIR).normalize();
    }

    /** Canonical preview container name {@code hh-tpl-{templateId}}. */
    public String containerNameFor(String templateId) {
        return AppConstants.TEMPLATE_PREVIEW_CONTAINER_PREFIX + templateId;
    }

    /** Canonical dependency volume name {@code hh-tpl-{templateId}-modules}. */
    public String volumeNameFor(String templateId) {
        return containerNameFor(templateId) + "-modules";
    }

    /** Returns a copy of the persisted preview row, or {@code null} when there is none. */
    public AppTemplatePreviewDO previewRow(String templateId) {
        return previewMapper.selectById(templateId);
    }

    // ------------------------------------------------------------------
    // Background start task
    // ------------------------------------------------------------------

    /**
     * Background start/restore task for one template, owned by {@code claimToken}. Writes the
     * terminal state ({@code RUNNING}/{@code ERROR}) and always removes its own claim in the
     * {@code finally} (conditionally by token, so it can never remove a newer claim).
     */
    private void runStart(String id, long claimToken) {
        Path staging = null;
        try {
            AppTemplateDO template = templateService.findTemplate(id);
            if (template == null || removing.contains(id)) {
                cleanupResources(id);
                return;
            }
            Path output = previewOutput(id);
            Path marker = previewRootFor(id).resolve(MARKER_FILE);
            String containerName = containerNameFor(id);

            // Clean leftover swap/staging artifacts from a previous crashed task before
            // rebuilding; the reconcile also cleans them. `output` itself is never touched here.
            cleanupStaleWorkspaceArtifacts(previewRootFor(id));

            // 1. Decide whether the workspace has to be rebuilt.
            boolean rebuild = !workspaceReady(template);

            // 2. Rebuild: restore the snapshot into a staging directory next to output (never
            //    touching the live output or the container yet). A missing/corrupt snapshot
            //    never starts a container and marks the preview unavailable.
            if (rebuild) {
                Path snapshot = tryResolveSnapshot(template);
                if (snapshot == null || !Files.isRegularFile(snapshot)) {
                    removeContainerIfAny(id);
                    markError(id, AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code(),
                            AppErrorCode.APP_TEMPLATE_UNAVAILABLE.message());
                    return;
                }
                staging = previewRootFor(id).resolve(STAGING_PREFIX + UUID.randomUUID());
                try {
                    snapshotSupport.restoreSnapshot(snapshot, template.getTreeHash(), staging);
                } catch (Exception ex) {
                    log.warn("Failed to restore template snapshot for preview. templateId={}, reason={}",
                            id, AppSanitizer.oneLine(ex.getMessage() == null ? "unknown" : ex.getMessage(),
                                    MAX_LOG_DETAIL_CHARS));
                    deleteRecursively(staging);
                    removeContainerIfAny(id);
                    markError(id, AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code(),
                            AppErrorCode.APP_TEMPLATE_UNAVAILABLE.message());
                    return;
                }
            }

            // 3. Docker availability.
            if (!runtime.dockerAvailable()) {
                deleteRecursively(staging);
                removeContainerIfAny(id);
                markError(id, AppErrorCode.APP_RUNTIME_UNAVAILABLE.code(), DOCKER_UNAVAILABLE_MESSAGE);
                return;
            }

            AppTemplatePreviewDO currentRow = previewMapper.selectById(id);
            if (currentRow == null) {
                deleteRecursively(staging);
                cleanupResources(id);
                return;
            }
            Integer hostPort = currentRow.getHostPort();
            if (hostPort == null) {
                deleteRecursively(staging);
                removeContainerIfAny(id);
                markError(id, AppErrorCode.APP_INTERNAL_ERROR.code(), PORT_MISSING_MESSAGE);
                return;
            }

            String finalDepHash;
            if (rebuild) {
                // 4. Rebuild: the container's bind mount must point at the swapped directory,
                //    so remove the old container outside the lock first.
                runtime.removeContainer(containerName);
                boolean swapFailed = false;
                boolean cleanupNeeded = false;
                ReentrantLock lock = lockFor(id);
                lock.lock();
                try {
                    if (removing.contains(id) || templateService.findTemplate(id) == null) {
                        cleanupNeeded = true;
                    } else {
                        Path old = previewRootFor(id).resolve(OLD_PREFIX + UUID.randomUUID());
                        boolean oldMoved = false;
                        try {
                            if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
                                moveDirectory(output, old);
                                oldMoved = true;
                            }
                            moveDirectory(staging, output);
                            deleteRecursively(old);
                            writeMarkerAtomically(marker, template.getTreeHash());
                            AppTemplatePreviewDO lockedRow = previewMapper.selectById(id);
                            if (lockedRow == null) {
                                cleanupNeeded = true;
                            } else {
                                lockedRow.setTreeHash(template.getTreeHash());
                                lockedRow.setDependencyHash(appPreviewService.dependencyHash(output));
                                lockedRow.setUpdateTime(new Date());
                                previewMapper.updateById(lockedRow);
                            }
                        } catch (IOException | RuntimeException ex) {
                            swapFailed = true;
                            log.error("Failed to swap template preview workspace. templateId={}, reason={}",
                                    id, AppSanitizer.oneLine(ex.getMessage() == null ? "unknown" : ex.getMessage(),
                                            MAX_LOG_DETAIL_CHARS));
                            // Best effort: if the old output was moved away but the new one could
                            // not be moved in, put the old directory back.
                            if (oldMoved && !Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
                                try {
                                    moveDirectory(old, output);
                                } catch (IOException restoreEx) {
                                    log.warn("Failed to restore previous template preview output. templateId={}", id);
                                }
                            }
                        }
                    }
                } finally {
                    lock.unlock();
                }
                if (swapFailed) {
                    deleteRecursively(staging);
                    removeContainerIfAny(id);
                    markError(id, AppErrorCode.APP_INTERNAL_ERROR.code(), SWAP_FAILED_MESSAGE);
                    return;
                }
                if (cleanupNeeded) {
                    deleteRecursively(staging);
                    cleanupResources(id);
                    return;
                }
                // Re-read outside the lock (a concurrent deletion may have removed the row).
                AppTemplatePreviewDO refreshed = previewMapper.selectById(id);
                if (refreshed == null) {
                    cleanupResources(id);
                    return;
                }
                hostPort = refreshed.getHostPort();
                if (hostPort == null) {
                    removeContainerIfAny(id);
                    markError(id, AppErrorCode.APP_INTERNAL_ERROR.code(), PORT_MISSING_MESSAGE);
                    return;
                }
                finalDepHash = refreshed.getDependencyHash();
                createContainer(template, output, hostPort);
                awaitHealthy(hostPort, maxStartTimeoutMillis(), containerName);
            } else {
                // 5. Reuse the existing workspace and reconcile the container state.
                String depHash = appPreviewService.dependencyHash(output);
                AppTemplatePreviewDO row = previewMapper.selectById(id);
                if (row == null) {
                    cleanupResources(id);
                    return;
                }
                Integer reusedPort = row.getHostPort();
                if (reusedPort == null) {
                    removeContainerIfAny(id);
                    markError(id, AppErrorCode.APP_INTERNAL_ERROR.code(), PORT_MISSING_MESSAGE);
                    return;
                }
                hostPort = reusedPort;
                boolean depChanged = !hashEquals(depHash, row.getDependencyHash());
                boolean exists = runtime.containerExists(containerName);
                long npmTimeout = properties.getNpmInstallTimeout().toMillis();
                long startTimeout = properties.getContainerStartTimeout().toMillis();
                if (!exists) {
                    createContainer(template, output, hostPort);
                    awaitHealthy(hostPort, maxStartTimeoutMillis(), containerName);
                } else if (!runtime.isRunning(containerName)) {
                    runtime.startContainer(containerName);
                    awaitHealthy(hostPort, depChanged ? npmTimeout : startTimeout, containerName);
                } else if (!appPreviewService.isHealthy(hostPort)) {
                    runtime.restartContainer(containerName);
                    awaitHealthy(hostPort, depChanged ? npmTimeout : startTimeout, containerName);
                } else if (depChanged) {
                    // Dependencies changed: restart so the entrypoint re-runs npm ci.
                    runtime.restartContainer(containerName);
                    awaitHealthy(hostPort, npmTimeout, containerName);
                }
                finalDepHash = depHash;
            }

            // 6. Publish RUNNING, re-checking removal/template/row existence under the lock so a
            //    concurrent deletion is never overwritten (the just-created resources are cleaned).
            boolean cleanupNeeded = false;
            ReentrantLock lock = lockFor(id);
            lock.lock();
            try {
                if (removing.contains(id) || templateService.findTemplate(id) == null) {
                    cleanupNeeded = true;
                } else {
                    AppTemplatePreviewDO row = previewMapper.selectById(id);
                    if (row == null) {
                        cleanupNeeded = true;
                    } else {
                        Date now = new Date();
                        row.setStatus(AppConstants.PREVIEW_STATUS_RUNNING);
                        row.setContainerName(containerName);
                        row.setContainerId(safeContainerId(containerName));
                        row.setTreeHash(template.getTreeHash());
                        row.setDependencyHash(finalDepHash);
                        row.setPreviewUrl(properties.previewUrl(id, hostPort));
                        row.setLastError(null);
                        row.setErrorCode(null);
                        row.setLastActiveTime(now);
                        row.setUpdateTime(now);
                        previewMapper.updateById(row);
                        log.info("Template preview running. templateId={}, port={}, container={}",
                                id, hostPort, containerName);
                    }
                }
            } finally {
                lock.unlock();
            }
            if (cleanupNeeded) {
                cleanupResources(id);
                return;
            }
            cleanupEmptyNodeModulesMountPoint(output);
        } catch (ServiceException ex) {
            handleRunStartFailure(id, ex.getErrorCode(), ex.getErrorMessage());
        } catch (RuntimeException ex) {
            handleRunStartFailure(id, AppErrorCode.APP_INTERNAL_ERROR.code(),
                    "模板预览启动失败：" + AppSanitizer.oneLine(
                            ex.getMessage() == null ? "未知错误" : ex.getMessage(), MAX_RUNTIME_DETAIL_CHARS));
        } finally {
            // Never leave an unswapped staging directory behind on failure; on success the
            // staging dir was already moved to output (so this is a no-op).
            deleteRecursively(staging);
            // Conditional removal by token: an old task can never remove a newer claim.
            inFlight.remove(id, claimToken);
        }
    }

    /**
     * Atomically settles a failed claim (capacity failure, task submission failure or a
     * post-claim exception). Container cleanup happens outside the lock; under the template
     * lock the claim token is verified first, then the state is written (or the freshly created
     * row deleted), and only afterwards the claim is removed conditionally — so a request that
     * already took over can never be overwritten by an old failure.
     */
    private AppTemplatePreviewVO settleClaimFailure(String id, long claimToken, boolean rowCreated,
                                                    String code, String message) {
        if (!rowCreated) {
            // An existing row may still own a running container; remove it outside the lock.
            removeContainerIfAny(id);
        }
        ReentrantLock lock = lockFor(id);
        lock.lock();
        try {
            Long currentClaim = inFlight.get(id);
            if (!Objects.equals(currentClaim, claimToken)) {
                // Another path already took over / converged: never overwrite the latest state.
                return toVOOrStopped(id, previewMapper.selectById(id));
            }
            AppTemplatePreviewDO cur = previewMapper.selectById(id);
            if (rowCreated && (cur == null || AppConstants.PREVIEW_STATUS_STARTING.equals(cur.getStatus()))) {
                // Roll back the row created by this request; the port returns to the allocator
                // pool because the row that persisted it is gone.
                if (cur != null) {
                    previewMapper.deleteById(id);
                }
                inFlight.remove(id, claimToken);
                return syntheticError(id, code, message);
            }
            if (cur != null) {
                boolean persisted = false;
                try {
                    applyError(cur, code, message);
                    previewMapper.updateById(cur);
                    persisted = true;
                } catch (RuntimeException ex) {
                    log.warn("Failed to persist template preview error state. templateId={}", id, ex);
                }
                inFlight.remove(id, claimToken);
                if (persisted) {
                    return toVO(cur);
                }
                AppTemplatePreviewDO latest = null;
                try {
                    latest = previewMapper.selectById(id);
                } catch (RuntimeException ignored) {
                    // fall through to synthetic STOPPED
                }
                return toVOOrStopped(id, latest);
            }
            inFlight.remove(id, claimToken);
            return syntheticStopped(id);
        } finally {
            lock.unlock();
        }
    }

    private void handleRunStartFailure(String id, String code, String message) {
        if (isTemplateMissingOrRemoving(id)) {
            cleanupResources(id);
            return;
        }
        removeContainerIfAny(id);
        markError(id, normalizeRunStartErrorCode(code), message);
    }

    /**
     * Error-code contract for a failed start task: persisted {@code error_code} must be one of
     * {@code A020012 / A020013 / B020001 / B020005}. Runtime/Docker failures may surface as a
     * generic {@code ServiceException} whose code is not in that set (for example
     * {@code BaseErrorCode.SERVICE_ERROR} from {@code startContainer}/{@code restartContainer}/
     * {@code removeContainer}); those are runtime failures of the preview container and are
     * normalized to {@code B020001}.
     */
    private static String normalizeRunStartErrorCode(String code) {
        if (AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code().equals(code)
                || AppErrorCode.APP_TEMPLATE_PREVIEW_LIMIT.code().equals(code)
                || AppErrorCode.APP_RUNTIME_UNAVAILABLE.code().equals(code)
                || AppErrorCode.APP_INTERNAL_ERROR.code().equals(code)) {
            return code;
        }
        return AppErrorCode.APP_RUNTIME_UNAVAILABLE.code();
    }

    // ------------------------------------------------------------------
    // Capacity / LRU
    // ------------------------------------------------------------------

    /**
     * Ensures the number of active previews ({@code RUNNING} + {@code STARTING}, excluding the
     * current template) stays below the configured max before starting {@code currentId}. Evicts
     * the least recently active {@code RUNNING} previews one by one; returns {@code false} when
     * the limit is reached and every other active preview is {@code STARTING} (nothing can be
     * reclaimed). Runs outside any template lock, holding only {@code capacityLock}.
     */
    private boolean enforceCapacity(String currentId) {
        int max = properties.getTemplatePreviewMaxCount();
        if (max <= 0) {
            return true;
        }
        capacityLock.lock();
        try {
            Set<String> tried = new HashSet<>();
            while (true) {
                List<AppTemplatePreviewDO> active = activeRows();
                int others = 0;
                for (AppTemplatePreviewDO row : active) {
                    if (!currentId.equals(row.getTemplateId())) {
                        others++;
                    }
                }
                if (others < max) {
                    return true;
                }
                AppTemplatePreviewDO victim = oldestRunningVictim(active, currentId, tried);
                if (victim == null) {
                    // Every other active preview is STARTING (or already tried): capacity full.
                    return false;
                }
                String victimId = victim.getTemplateId();
                tried.add(victimId);
                if (!isSafeTemplateSegment(victimId)) {
                    continue;
                }
                ReentrantLock victimLock = lockFor(victimId);
                victimLock.lock();
                try {
                    // Re-read + re-confirm under the victim's lock; evictRunningPreview skips the
                    // victim if it was renewed or transitioned in the meantime.
                    evictRunningPreview(victimId, victim.getLastActiveTime());
                } finally {
                    victimLock.unlock();
                }
            }
        } finally {
            capacityLock.unlock();
        }
    }

    /**
     * Stops one {@code RUNNING} preview inside its template lock. Skips (returns {@code false})
     * when the row changed state or its {@code last_active_time} moved since the snapshot was
     * read, so a preview renewed concurrently is never stopped by mistake. Retains the row,
     * port, workspace and dependency volume; only the container is stopped.
     */
    private boolean evictRunningPreview(String victimId, Date expectedLastActive) {
        try {
            AppTemplatePreviewDO cur = previewMapper.selectById(victimId);
            if (cur == null || !AppConstants.PREVIEW_STATUS_RUNNING.equals(cur.getStatus())) {
                return false;
            }
            if (!Objects.equals(cur.getLastActiveTime(), expectedLastActive)) {
                return false;
            }
            String name = containerNameFor(victimId);
            if (runtime.containerExists(name) && runtime.isRunning(name)) {
                runtime.stopContainer(name);
            }
            cur.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
            cur.setLastError(null);
            cur.setErrorCode(null);
            cur.setUpdateTime(new Date());
            previewMapper.updateById(cur);
            cleanupEmptyNodeModulesMountPoint(previewOutput(victimId));
            log.info("Template preview evicted by LRU. templateId={}, port={}", victimId, cur.getHostPort());
            return true;
        } catch (RuntimeException ex) {
            log.warn("Failed to evict template preview. templateId={}", victimId, ex);
            return false;
        }
    }

    private AppTemplatePreviewDO oldestRunningVictim(List<AppTemplatePreviewDO> active, String excludeId,
                                                     Set<String> tried) {
        List<AppTemplatePreviewDO> candidates = new ArrayList<>();
        for (AppTemplatePreviewDO row : active) {
            String rowId = row.getTemplateId();
            if (!StringUtils.hasText(rowId) || rowId.equals(excludeId) || tried.contains(rowId)) {
                continue;
            }
            if (AppConstants.PREVIEW_STATUS_RUNNING.equals(row.getStatus())) {
                candidates.add(row);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(Comparator.comparing(AppTemplatePreviewDO::getLastActiveTime,
                Comparator.nullsFirst(Comparator.naturalOrder())));
        return candidates.get(0);
    }

    private List<AppTemplatePreviewDO> activeRows() {
        List<AppTemplatePreviewDO> result = new ArrayList<>();
        for (AppTemplatePreviewDO row : safeSelectAll()) {
            if (row == null || !StringUtils.hasText(row.getTemplateId())) {
                continue;
            }
            if (AppConstants.PREVIEW_STATUS_RUNNING.equals(row.getStatus())
                    || AppConstants.PREVIEW_STATUS_STARTING.equals(row.getStatus())) {
                result.add(row);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Docker / container helpers
    // ------------------------------------------------------------------

    private void createContainer(AppTemplateDO template, Path output, int hostPort) {
        Map<String, String> extraEnv = new LinkedHashMap<>();
        if (StringUtils.hasText(properties.getNpmRegistry())) {
            extraEnv.put("NPM_CONFIG_REGISTRY", properties.getNpmRegistry());
        }
        List<String> capAdd = "public".equalsIgnoreCase(properties.getEgressMode())
                ? List.of("NET_ADMIN")
                : List.of();
        String id = template.getId();
        ContainerSpec spec = ContainerSpec.builder()
                .containerName(containerNameFor(id))
                .image(properties.getRuntimeImage())
                .appId(id)
                .userId(template.getUserId())
                .hostPort(hostPort)
                .containerPort(CONTAINER_PORT)
                .appRoot(output.toAbsolutePath().normalize())
                .nodeModulesVolume(volumeNameFor(id))
                .npmCacheVolume(properties.getNpmCacheVolume())
                .memoryMb(properties.getMemoryMb())
                .cpuCount(properties.getCpuCount())
                .pidsLimit(properties.getPidsLimit())
                .hmrPort(hostPort)
                .hmrEnabled(properties.previewHmrEnabled())
                .egressMode(properties.getEgressMode())
                .extraEnv(extraEnv)
                .capAdd(capAdd)
                .kind(AppConstants.TEMPLATE_PREVIEW_KIND)
                .build();
        try {
            runtime.createContainer(spec);
        } catch (RuntimeException ex) {
            String raw = ex.getMessage() == null ? "" : ex.getMessage();
            String hint = "";
            if (raw.contains("Unable to find image") || raw.contains("No such image")) {
                hint = "；应用运行时镜像不存在，请先构建 " + properties.getRuntimeImage();
            } else if (raw.contains("port is already allocated")
                    || raw.contains("address already in use")
                    || raw.contains("Ports are not available")) {
                hint = "；预览端口已被占用，请释放端口后重试";
            }
            throw new ServiceException("模板预览容器创建失败" + hint, ex, AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
    }

    private void awaitHealthy(int port, long timeoutMillis, String containerName) {
        long deadline = System.currentTimeMillis() + Math.max(1L, timeoutMillis);
        while (System.currentTimeMillis() < deadline) {
            if (appPreviewService.isHealthy(port)) {
                return;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                break;
            }
            try {
                Thread.sleep(Math.min(HEALTH_POLL_INTERVAL_MILLIS, Math.max(1L, remaining)));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ServiceException("模板预览启动被中断", AppErrorCode.APP_RUNTIME_UNAVAILABLE);
            }
        }
        throw new ServiceException("模板预览启动超时（" + containerName + "，端口 " + port + "）",
                AppErrorCode.APP_RUNTIME_UNAVAILABLE);
    }

    private long maxStartTimeoutMillis() {
        return Math.max(properties.getNpmInstallTimeout().toMillis(),
                properties.getContainerStartTimeout().toMillis());
    }

    private void removeContainerIfAny(String templateId) {
        try {
            runtime.removeContainer(containerNameFor(templateId));
        } catch (RuntimeException ex) {
            log.warn("Failed to remove template preview container. templateId={}, reason={}",
                    templateId, AppSanitizer.oneLine(ex.getMessage() == null ? "unknown" : ex.getMessage(),
                            MAX_LOG_DETAIL_CHARS));
        }
    }

    private void removeContainerQuietly(String containerName, String templateId) {
        try {
            runtime.removeContainer(containerName);
        } catch (RuntimeException ex) {
            log.warn("Failed to remove template preview container. templateId={}, reason={}",
                    templateId, AppSanitizer.oneLine(ex.getMessage() == null ? "unknown" : ex.getMessage(),
                            MAX_LOG_DETAIL_CHARS));
        }
    }

    private String safeContainerId(String containerName) {
        try {
            String containerId = runtime.containerId(containerName);
            return containerId == null ? null : AppSanitizer.truncate(containerId, 120);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Best-effort cleanup of every resource owned by a template preview: container, dependency
     * volume, preview workspace and state row. Never touches template snapshots, thumbnails or
     * application data. Used when the template row disappeared or a task discovers a deletion.
     */
    private void cleanupResources(String templateId) {
        try {
            runtime.removeContainer(containerNameFor(templateId));
        } catch (RuntimeException ex) {
            log.warn("Failed to remove template preview container during cleanup. templateId={}", templateId, ex);
        }
        try {
            runtime.removeVolume(volumeNameFor(templateId));
        } catch (RuntimeException ex) {
            log.warn("Failed to remove template preview volume during cleanup. templateId={}", templateId, ex);
        }
        try {
            deleteRecursively(previewRootFor(templateId));
        } catch (RuntimeException ex) {
            log.warn("Failed to remove template preview workspace during cleanup. templateId={}", templateId, ex);
        }
        try {
            previewMapper.deleteById(templateId);
        } catch (RuntimeException ex) {
            log.warn("Failed to delete template preview row during cleanup. templateId={}", templateId, ex);
        }
    }

    private void cleanupEmptyNodeModulesMountPoint(Path output) {
        try {
            if (output == null) {
                return;
            }
            Path mountPoint = output.resolve("node_modules");
            if (Files.isDirectory(mountPoint)) {
                try (Stream<Path> entries = Files.list(mountPoint)) {
                    if (entries.findAny().isEmpty()) {
                        Files.deleteIfExists(mountPoint);
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.debug("Skip removing empty node_modules mount point. output={}", output, ex);
        }
    }

    private boolean isTemplateMissingOrRemoving(String templateId) {
        if (removing.contains(templateId)) {
            return true;
        }
        try {
            return templateService.findTemplate(templateId) == null;
        } catch (RuntimeException ex) {
            // DB failure: do not assume the template is gone; fall back to marking the row ERROR.
            return false;
        }
    }

    private void awaitInFlightFinished(String templateId, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        while (inFlight.get(templateId) != null && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(IN_FLIGHT_POLL_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // ------------------------------------------------------------------
    // Row state helpers
    // ------------------------------------------------------------------

    /** Writes ERROR state on an existing row under the template lock; no-op when the row is gone. */
    private void markError(String id, String code, String message) {
        ReentrantLock lock = lockFor(id);
        lock.lock();
        try {
            AppTemplatePreviewDO row = previewMapper.selectById(id);
            if (row == null) {
                return;
            }
            applyError(row, code, message);
            previewMapper.updateById(row);
        } catch (RuntimeException ex) {
            log.warn("Failed to persist template preview error state. templateId={}", id, ex);
        } finally {
            lock.unlock();
        }
    }

    private void applyError(AppTemplatePreviewDO row, String code, String message) {
        row.setStatus(AppConstants.PREVIEW_STATUS_ERROR);
        row.setErrorCode(code);
        row.setLastError(AppSanitizer.oneLine(message, MAX_ERROR_CHARS));
        row.setContainerId(null);
        row.setUpdateTime(new Date());
    }

    private AppTemplatePreviewVO toVO(AppTemplatePreviewDO row) {
        String status = StringUtils.hasText(row.getStatus())
                ? row.getStatus() : AppConstants.PREVIEW_STATUS_STOPPED;
        boolean error = AppConstants.PREVIEW_STATUS_ERROR.equals(status);
        return AppTemplatePreviewVO.builder()
                .templateId(row.getTemplateId())
                .status(status)
                .url(urlFor(row))
                .port(row.getHostPort())
                .lastError(error ? row.getLastError() : null)
                .errorCode(error ? row.getErrorCode() : null)
                .build();
    }

    private AppTemplatePreviewVO toVOOrStopped(String templateId, AppTemplatePreviewDO row) {
        return row == null ? syntheticStopped(templateId) : toVO(row);
    }

    private AppTemplatePreviewVO syntheticStopped(String templateId) {
        return AppTemplatePreviewVO.builder()
                .templateId(templateId)
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .url(null)
                .port(null)
                .lastError(null)
                .errorCode(null)
                .build();
    }

    private AppTemplatePreviewVO syntheticError(String templateId, String code, String message) {
        return AppTemplatePreviewVO.builder()
                .templateId(templateId)
                .status(AppConstants.PREVIEW_STATUS_ERROR)
                .url(null)
                .port(null)
                .lastError(AppSanitizer.oneLine(message, MAX_ERROR_CHARS))
                .errorCode(code)
                .build();
    }

    private String urlFor(AppTemplatePreviewDO row) {
        if (row == null) {
            return null;
        }
        if (row.getHostPort() != null) {
            return properties.previewUrl(row.getTemplateId(), row.getHostPort());
        }
        return StringUtils.hasText(row.getPreviewUrl()) ? row.getPreviewUrl() : null;
    }

    private List<AppTemplatePreviewDO> safeSelectAll() {
        List<AppTemplatePreviewDO> rows = previewMapper.selectList(null);
        return rows == null ? List.of() : rows;
    }

    private long nextClaimToken() {
        // Monotonic-ish, high-resolution token: a new claim can never collide with the token of
        // a task that just finished and removed its own claim.
        long token = System.nanoTime();
        return token == 0L ? 1L : token;
    }

    // ------------------------------------------------------------------
    // Workspace / path helpers
    // ------------------------------------------------------------------

    private ReentrantLock lockFor(String templateId) {
        return templateLocks.computeIfAbsent(templateId, ignored -> new ReentrantLock());
    }

    /**
     * Validates a template id for use as a single path segment and container/volume suffix.
     * Ids always originate from a {@code t_app_template} row; this is the single gate in front
     * of every path join and container/volume name.
     */
    private String safeTemplateSegment(String templateId) {
        if (!StringUtils.hasText(templateId)) {
            throw new ServiceException("模板预览路径非法", AppErrorCode.APP_INTERNAL_ERROR);
        }
        String trimmed = templateId.trim();
        if (!isSafeTemplateSegment(trimmed)) {
            throw new ServiceException("模板预览路径非法", AppErrorCode.APP_INTERNAL_ERROR);
        }
        return trimmed;
    }

    private static boolean isSafeTemplateSegment(String value) {
        return value != null && !value.isEmpty() && value.length() <= 64
                && SAFE_TEMPLATE_SEGMENT.matcher(value).matches();
    }

    /**
     * Preview directory for one template: {@code {previewRoot}/{safeTemplateSegment}}; the
     * resolved path is verified to stay strictly below {@link #previewRoot()}.
     */
    private Path previewRootFor(String templateId) {
        Path root = previewRoot();
        String segment = safeTemplateSegment(templateId);
        Path dir = root.resolve(segment).normalize();
        if (!dir.startsWith(root) || dir.equals(root)) {
            throw new ServiceException("模板预览路径非法", AppErrorCode.APP_INTERNAL_ERROR);
        }
        return dir;
    }

    private Path tryResolveSnapshot(AppTemplateDO template) {
        if (template == null) {
            return null;
        }
        try {
            return templateService.resolveSnapshot(template);
        } catch (RuntimeException ex) {
            // Illegal snapshot path (B020003) or resolution failure is reported as "template
            // unavailable" (A020012) instead of leaking a B02xxx error to the experience page.
            log.warn("Failed to resolve template snapshot path. templateId={}, reason={}",
                    template.getId(), AppSanitizer.oneLine(ex.getMessage() == null ? "unknown" : ex.getMessage(),
                            MAX_LOG_DETAIL_CHARS));
            return null;
        }
    }

    /**
     * Workspace readiness: {@code output} is a directory and the sibling {@code .tree-hash}
     * marker matches the template's current {@code tree_hash} (case-insensitive). A row's
     * recorded {@code tree_hash} is not used here: in a crash window the marker may already be
     * newer than the row.
     */
    private boolean workspaceReady(AppTemplateDO template) {
        if (template == null) {
            return false;
        }
        String expected = template.getTreeHash() == null ? "" : template.getTreeHash().trim();
        if (expected.isEmpty()) {
            return false;
        }
        try {
            String id = safeTemplateSegment(template.getId());
            Path output = previewOutput(id);
            if (!Files.isDirectory(output)) {
                return false;
            }
            Path marker = previewRootFor(id).resolve(MARKER_FILE);
            if (!Files.isRegularFile(marker)) {
                return false;
            }
            String content = Files.readString(marker, StandardCharsets.UTF_8).trim();
            return expected.equalsIgnoreCase(content);
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    private void writeMarkerAtomically(Path marker, String treeHash) throws IOException {
        Path dir = marker.getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        String content = treeHash == null ? "" : treeHash.trim();
        Path temp = (dir == null ? marker.getParent() : dir).resolve(MARKER_TMP_PREFIX + UUID.randomUUID());
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            try {
                Files.move(temp, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, marker, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // best effort; reconcile cleans .tree-hash.tmp-* as well
            }
        }
    }

    private void cleanupStaleWorkspaceArtifacts(Path previewDir) {
        if (previewDir == null || !Files.isDirectory(previewDir)) {
            return;
        }
        try (Stream<Path> children = Files.list(previewDir)) {
            for (Path child : children.toList()) {
                String name = child.getFileName().toString();
                if (name.startsWith(STAGING_PREFIX) || name.startsWith(OLD_PREFIX)
                        || name.startsWith(MARKER_TMP_PREFIX)) {
                    deleteRecursively(child);
                }
            }
        } catch (IOException ex) {
            log.debug("Skip cleaning stale template preview artifacts: {}", ex.getMessage());
        }
    }

    private static void moveDirectory(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target);
        }
    }

    private void deleteRecursively(Path path) {
        if (path == null) {
            return;
        }
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            try (Stream<Path> walk = Files.walk(path)) {
                List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
                for (Path current : paths) {
                    Files.deleteIfExists(current);
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("Failed to delete template preview path. name={}, reason={}",
                    path.getFileName(), AppSanitizer.oneLine(ex.getMessage() == null ? "unknown" : ex.getMessage(),
                            MAX_LOG_DETAIL_CHARS));
        }
    }

    private static boolean hashEquals(String left, String right) {
        String normalizedLeft = left == null ? "" : left.trim();
        String normalizedRight = right == null ? "" : right.trim();
        return normalizedLeft.equalsIgnoreCase(normalizedRight);
    }

    /**
     * Confirmation used when renewing a {@code RUNNING} preview: a blank recorded tree_hash on the
     * row is not treated as a mismatch (the workspace was just verified against the template),
     * matching the view rule "row.treeHash non-blank and != template.treeHash → stale".
     */
    private static boolean treeHashMatches(String recorded, String expected) {
        return !StringUtils.hasText(recorded) || hashEquals(recorded, expected);
    }
}
