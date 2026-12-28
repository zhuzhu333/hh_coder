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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.enums.AppRunStatus;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.InteractionResult;
import com.hh.ai.app.model.PreviewCheckResult;
import com.hh.ai.app.model.ScreenshotCapture;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.app.runtime.ContainerSpec;
import com.hh.ai.app.runtime.ExecResult;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lifecycle of the per-application Node runtime sandbox and the stable preview endpoint.
 *
 * <p>Each APP room owns one Docker container ({@code hh-app-{appId}}) with a stable host port
 * persisted in {@code t_app_preview}. The application root is bind-mounted at {@code /app}
 * and {@code node_modules} lives in a named volume, so host output never contains
 * {@code node_modules}. Containers are started lazily, idle-reclaimed, reconciled after a
 * backend restart and reused across version switches with the same origin.
 */
@Slf4j
@Service
public class AppPreviewService {

    private static final String HEALTH_HOST = "127.0.0.1";
    private static final String CONTAINER_APP_ROOT = "/app";
    private static final int CONTAINER_PORT = 5173;
    private static final long HEALTH_POLL_INTERVAL_MILLIS = 700L;
    private static final int BUILD_OUTPUT_LIMIT = 3000;
    private static final int CONSOLE_OUTPUT_LIMIT = 20_000;

    private final AppRuntimeClient runtime;
    private final AppPreviewMapper previewMapper;
    private final AppRunMapper runMapper;
    private final ChatRoomMapper chatRoomMapper;
    private final WorkspaceProperties workspaceProperties;
    private final AppProperties properties;
    private final AppEventService eventService;
    private final AppPreviewPortAllocator portAllocator;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final Map<String, Object> previewLocks = new ConcurrentHashMap<>();

    public AppPreviewService(AppRuntimeClient runtime,
                             AppPreviewMapper previewMapper,
                             AppRunMapper runMapper,
                             ChatRoomMapper chatRoomMapper,
                             WorkspaceProperties workspaceProperties,
                             AppProperties properties,
                             AppEventService eventService,
                             AppPreviewPortAllocator portAllocator) {
        this.runtime = runtime;
        this.previewMapper = previewMapper;
        this.runMapper = runMapper;
        this.chatRoomMapper = chatRoomMapper;
        this.workspaceProperties = workspaceProperties;
        this.properties = properties;
        this.eventService = eventService;
        this.portAllocator = portAllocator;
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    public Path appRoot(String userId, String appId) {
        return workspaceProperties.roomPath(userId, appId).resolve(AppConstants.OUTPUT_DIR).normalize();
    }

    public Path roomDir(String userId, String appId) {
        return workspaceProperties.roomPath(userId, appId).normalize();
    }

    public Path artifactsDir(String userId, String appId) {
        return roomDir(userId, appId).resolve(AppConstants.ARTIFACTS_DIR).normalize();
    }

    public AppPreviewDO findPreview(String appId) {
        return previewMapper.selectById(appId);
    }

    /**
     * Read-only view of the persisted preview state. Never starts a container.
     */
    public AppPreviewVO getPreviewView(String appId, String activeVersionId) {
        AppPreviewDO preview = previewMapper.selectById(appId);
        if (preview == null) {
            return AppPreviewVO.builder()
                    .status(AppConstants.PREVIEW_STATUS_STOPPED)
                    .activeVersionId(activeVersionId)
                    .build();
        }
        return toVO(preview, activeVersionId);
    }

    public boolean isHealthy(int port) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + HEALTH_HOST + ":" + port + "/"))
                    .timeout(Duration.ofSeconds(2))
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode() == 200;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Ensure / start / recover
    // ------------------------------------------------------------------

    /**
     * Ensures the runtime container for the app is running, dependency state is in sync and
     * the preview responds HTTP 200. When {@code runId} is provided, {@code preview_status}
     * events are emitted to that run.
     */
    public AppPreviewVO ensurePreview(String appId, String userId, String runId) {
        synchronized (previewLocks.computeIfAbsent(appId, ignored -> new Object())) {
            return doEnsurePreview(appId, userId, runId);
        }
    }

    private AppPreviewVO doEnsurePreview(String appId, String userId, String runId) {
        AppPreviewDO preview = getOrCreatePreview(appId, userId);
        Path appRoot = appRoot(userId, appId);
        if (!Files.isDirectory(appRoot)) {
            markPreviewError(preview, "应用源码目录不存在，请重新打开应用或切换版本恢复", runId);
            throw new ServiceException("应用源码目录不存在", AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
        if (!runtime.dockerAvailable()) {
            String message = "应用运行时不可用：未检测到 Docker，请确认 Docker Desktop 已启动";
            markPreviewError(preview, message, runId);
            throw new ServiceException(message, AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
        String containerName = containerName(appId);
        String depHash = dependencyHash(appRoot);
        boolean depChanged = !depHash.equals(preview.getDependencyHash());
        String oldStatus = preview.getStatus();
        try {
            boolean exists = runtime.containerExists(containerName);
            if (!exists) {
                updateStatus(preview, AppConstants.PREVIEW_STATUS_STARTING, null, runId);
                log.info("Creating app runtime container. appId={}, name={}, port={}, image={}",
                        appId, containerName, preview.getHostPort(), properties.getRuntimeImage());
                createContainer(preview, appId, userId, appRoot);
                long timeoutMillis = Math.max(properties.getNpmInstallTimeout().toMillis(),
                        properties.getContainerStartTimeout().toMillis());
                awaitHealthy(preview, timeoutMillis, "应用预览启动超时");
            } else if (!runtime.isRunning(containerName)) {
                updateStatus(preview, AppConstants.PREVIEW_STATUS_STARTING, null, runId);
                log.info("Starting stopped app runtime container. appId={}, name={}", appId, containerName);
                runtime.startContainer(containerName);
                long timeoutMillis = depChanged
                        ? properties.getNpmInstallTimeout().toMillis()
                        : properties.getContainerStartTimeout().toMillis();
                awaitHealthy(preview, timeoutMillis, "应用预览恢复超时");
            } else if (depChanged) {
                updateStatus(preview, AppConstants.PREVIEW_STATUS_STARTING, null, runId);
                log.info("Dependencies changed, restarting app runtime container. appId={}, oldHash={}, newHash={}",
                        appId, preview.getDependencyHash(), depHash);
                runtime.restartContainer(containerName);
                awaitHealthy(preview, properties.getNpmInstallTimeout().toMillis(), "应用依赖安装或预览重启超时");
            } else if (!isHealthy(preview.getHostPort())) {
                // Container claims to run but the dev server is not reachable: restart to recover.
                updateStatus(preview, AppConstants.PREVIEW_STATUS_STARTING, null, runId);
                log.warn("Preview unhealthy, restarting container. appId={}, port={}", appId, preview.getHostPort());
                runtime.restartContainer(containerName);
                awaitHealthy(preview, properties.getContainerStartTimeout().toMillis(), "应用预览健康检查失败");
            }
            AppPreviewDO updated = previewMapper.selectById(appId);
            Date now = new Date();
            updated.setContainerId(safeContainerId(containerName));
            updated.setContainerName(containerName);
            updated.setStatus(AppConstants.PREVIEW_STATUS_RUNNING);
            updated.setLastError(null);
            updated.setDependencyHash(depHash);
            updated.setLastActiveTime(now);
            updated.setUpdateTime(now);
            previewMapper.updateById(updated);
            // Docker creates an empty node_modules mount point on the host when the container
            // starts; remove it once the container is healthy (dependencies only live in the
            // named volume), so the host application root stays free of node_modules.
            cleanupEmptyNodeModulesMountPoint(appId);
            if (!AppConstants.PREVIEW_STATUS_RUNNING.equals(oldStatus) || runId != null) {
                emitPreviewStatus(runId, updated, AppConstants.PREVIEW_STATUS_RUNNING, null);
            }
            return toVO(updated, null);
        } catch (ServiceException ex) {
            markPreviewError(preview, ex.getErrorMessage(), runId);
            throw ex;
        } catch (RuntimeException ex) {
            String message = "应用运行时启动失败：" + AppSanitizer.oneLine(
                    ex.getMessage() == null ? "未知错误" : ex.getMessage(), 200);
            markPreviewError(preview, message, runId);
            throw new ServiceException(message, ex, AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
    }

    /**
     * Stops the runtime container when the app is idle (default 30 minutes) but keeps the
     * persisted port/preview URL so the next access restores the same origin. Applications
     * with an active run are never reclaimed.
     */
    @Scheduled(fixedDelayString = "${hh.app.cleanup-interval:PT1M}",
            initialDelayString = "${hh.app.cleanup-interval:PT1M}")
    public void cleanupIdlePreviews() {
        try {
            long cutoff = System.currentTimeMillis() - properties.getContainerIdleTtl().toMillis();
            List<AppPreviewDO> previews = previewMapper.selectList(null);
            for (AppPreviewDO preview : previews) {
                if (!AppConstants.PREVIEW_STATUS_RUNNING.equals(preview.getStatus())) {
                    continue;
                }
                Date lastActive = preview.getLastActiveTime();
                if (lastActive != null && lastActive.getTime() > cutoff) {
                    continue;
                }
                AppRunDO activeRun = runMapper.selectActiveByRoom(preview.getRoomId());
                if (activeRun != null) {
                    continue;
                }
                String name = preview.getContainerName() == null
                        ? containerName(preview.getRoomId())
                        : preview.getContainerName();
                try {
                    if (runtime.containerExists(name) && runtime.isRunning(name)) {
                        runtime.stopContainer(name);
                    }
                    preview.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
                    preview.setUpdateTime(new Date());
                    previewMapper.updateById(preview);
                    cleanupEmptyNodeModulesMountPoint(preview.getRoomId());
                    log.info("Idle preview container stopped. appId={}, name={}, port={}",
                            preview.getRoomId(), name, preview.getHostPort());
                } catch (RuntimeException ex) {
                    log.warn("Failed to stop idle preview container. appId={}, name={}",
                            preview.getRoomId(), name, ex);
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Idle preview cleanup failed", ex);
        }
    }

    /**
     * Reconciles persisted preview state against real Docker state after a backend restart
     * and removes orphaned managed containers.
     */
    public void reconcileOnStartup() {
        try {
            Set<String> known = new HashSet<>();
            for (AppPreviewDO preview : previewMapper.selectList(null)) {
                String name = preview.getContainerName() == null
                        ? containerName(preview.getRoomId())
                        : preview.getContainerName();
                known.add(name);
                try {
                    if (runtime.containerExists(name)) {
                        boolean running = runtime.isRunning(name);
                        String containerId = runtime.containerId(name);
                        if (running && preview.getHostPort() != null && isHealthy(preview.getHostPort())) {
                            preview.setStatus(AppConstants.PREVIEW_STATUS_RUNNING);
                            preview.setLastError(null);
                            preview.setLastActiveTime(new Date());
                            cleanupEmptyNodeModulesMountPoint(preview.getRoomId());
                        } else if (running) {
                            preview.setStatus(AppConstants.PREVIEW_STATUS_ERROR);
                            preview.setLastError("应用预览健康检查失败，下次访问时将自动恢复");
                        } else {
                            preview.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
                        }
                        preview.setContainerId(containerId);
                        preview.setContainerName(name);
                    } else {
                        preview.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
                        preview.setContainerId(null);
                    }
                    preview.setUpdateTime(new Date());
                    previewMapper.updateById(preview);
                    if (!AppConstants.PREVIEW_STATUS_RUNNING.equals(preview.getStatus())) {
                        cleanupEmptyNodeModulesMountPoint(preview.getRoomId());
                    }
                } catch (RuntimeException ex) {
                    log.warn("Failed to reconcile preview state. appId={}", preview.getRoomId(), ex);
                }
            }
            if (runtime.dockerAvailable()) {
                String prefix = containerPrefix();
                for (String name : runtime.listManagedContainers()) {
                    if (!known.contains(name) && name.startsWith(prefix)) {
                        try {
                            runtime.removeContainer(name);
                            log.info("Removed orphan app runtime container. name={}", name);
                        } catch (RuntimeException ex) {
                            log.warn("Failed to remove orphan container. name={}", name, ex);
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Preview reconcile on startup failed", ex);
        }
    }

    // ------------------------------------------------------------------
    // Build / console / screenshot (executed inside the runtime container)
    // ------------------------------------------------------------------

    public BuildResult build(String appId, String userId) {
        return build(appId, userId, true);
    }

    /**
     * Runs the production build. When {@code typeCheck} is false the TypeScript step is skipped
     * and only the Vite bundling step runs (fast inner-loop check; not sufficient for the final
     * gate, which always runs the full build).
     */
    public BuildResult build(String appId, String userId, boolean typeCheck) {
        return runBuildCommand(appId, userId,
                typeCheck ? "npm run build" : "./node_modules/.bin/vite build",
                typeCheck ? "构建" : "快速构建");
    }

    /**
     * Runs only the incremental TypeScript check ({@code tsc -b}) without bundling. Produces a
     * {@link BuildResult} so callers can use the same structured output/sanitization.
     */
    public BuildResult typecheck(String appId, String userId) {
        return runBuildCommand(appId, userId,
                "./node_modules/.bin/tsc -b --pretty false", "类型检查");
    }

    private BuildResult runBuildCommand(String appId, String userId, String command, String label) {
        long start = System.currentTimeMillis();
        try {
            ensurePreview(appId, userId, null);
        } catch (RuntimeException ex) {
            String message = ex instanceof ServiceException serviceException
                    ? serviceException.getErrorMessage()
                    : "应用运行时不可用";
            return new BuildResult(false, -1, AppSanitizer.sanitizeAndTruncate(message, BUILD_OUTPUT_LIMIT),
                    false, System.currentTimeMillis() - start);
        }
        String fullCommand = "cd /app && " + inContainerTimeout(command, properties.getBuildTimeout());
        ExecResult result = execToolCommand(appId, userId, fullCommand, properties.getBuildTimeout());
        String output = AppSanitizer.sanitizeAndTruncate(result.output(), BUILD_OUTPUT_LIMIT);
        boolean timedOut = isTimeoutResult(result);
        boolean ok = result.ok() && !timedOut;
        if (timedOut) {
            output = label + "超时（超过 " + properties.getBuildTimeout().toSeconds() + " 秒）\n" + output;
        }
        return new BuildResult(ok, result.exitCode(), output, timedOut,
                System.currentTimeMillis() - start);
    }

    public ConsoleResult consoleCheck(String appId, String userId) {
        return consoleCheck(appId, userId, properties.getConsoleWaitDefaultMs());
    }

    public ConsoleResult consoleCheck(String appId, String userId, int waitMs) {
        long start = System.currentTimeMillis();
        try {
            ensurePreview(appId, userId, null);
        } catch (RuntimeException ex) {
            String message = ex instanceof ServiceException serviceException
                    ? serviceException.getErrorMessage()
                    : "应用运行时不可用";
            return new ConsoleResult(false, AppSanitizer.oneLine(message, 300), null,
                    List.of(), List.of(), List.of(), System.currentTimeMillis() - start);
        }
        Duration timeout = properties.getToolTimeout().compareTo(Duration.ofSeconds(60)) > 0
                ? properties.getToolTimeout()
                : Duration.ofSeconds(60);
        String command = "HH_HARD_TIMEOUT_MS=" + scriptHardTimeoutMillis(timeout) + " "
                + inContainerTimeout("node /opt/app-runtime/console-check.mjs http://127.0.0.1:"
                        + CONTAINER_PORT + "/ --wait-ms=" + clampWaitMs(waitMs) + " --json", timeout);
        ExecResult result = execToolCommand(appId, userId, command, timeout);
        String output = result.output() == null ? "" : result.output();
        JsonNode node = extractJson(output);
        if (node == null) {
            String message = isTimeoutResult(result)
                    ? "控制台检查超时"
                    : "控制台检查未返回有效结果：" + AppSanitizer.oneLine(output, 240);
            return new ConsoleResult(false, AppSanitizer.sanitizeAndTruncate(message, 300), null,
                    List.of(), List.of(), List.of(), System.currentTimeMillis() - start);
        }
        String error = node.path("error").isTextual() ? node.path("error").asText() : null;
        // A hard failure (navigation error / missing Chromium / main document 4xx/5xx) is
        // reported as {ok:false, url, error, durationMs} without the diagnostic arrays; only a
        // successful page load carries pageErrors/consoleErrors, so treat any error field as
        // "check unavailable" rather than faking a clean result.
        boolean available = error == null
                && (node.path("ok").asBoolean(false) || node.has("pageErrors") || node.has("consoleErrors"));
        List<String> pageErrors = stringList(node.path("pageErrors"), 300);
        List<String> consoleErrors = stringList(node.path("consoleErrors"), 300);
        List<String> failedRequests = stringList(node.path("failedRequests"), 300);
        String title = node.path("title").isTextual() ? AppSanitizer.oneLine(node.path("title").asText(), 120) : null;
        return new ConsoleResult(available, error == null ? null : AppSanitizer.oneLine(error, 300), title,
                pageErrors, consoleErrors, failedRequests, System.currentTimeMillis() - start);
    }

    /**
     * Captures a screenshot inside the runtime container and copies it into a host artifact
     * directory that is outside the application root (never exposed to the preview).
     *
     * <p>The screenshot is written into a temporary directory under the bind-mounted
     * application root ({@code /app/.hh-screenshots}) so the host can read it straight from
     * the mount. This avoids {@code docker cp} for container files: on Docker Desktop for
     * Windows it can fail with a spurious {@code mkdirat app/node_modules: file exists}
     * error when the source container has nested bind/volume mounts. The temporary file is
     * moved into the artifact directory and removed immediately, and the directory is
     * excluded from snapshots and workspace listings as a safety net.
     *
     * @return relative artifact path, e.g. {@code artifacts/screenshot-desktop-172....png}
     */
    public String screenshot(String appId, String userId, String device) {
        return captureScreenshot(appId, userId, device).path();
    }

    /**
     * Captures a screenshot inside the runtime container, copies it into the host artifact
     * directory and returns both the relative artifact path and the PNG bytes. The bytes let
     * the builder agent actually see the rendered page instead of only receiving a path.
     *
     * @return relative artifact path plus raw PNG bytes
     */
    public ScreenshotCapture captureScreenshot(String appId, String userId, String device) {
        return captureScreenshot(appId, userId, device, false, 0, null);
    }

    /**
     * Captures a screenshot with optional full-page, scroll offset and element selector support.
     * The selector is shell-quoted before it is placed on the container command line.
     */
    public ScreenshotCapture captureScreenshot(String appId, String userId, String device,
                                               boolean fullPage, int scrollY, String selector) {
        ensurePreview(appId, userId, null);
        String normalizedDevice = normalizeDevice(device);
        int width = viewportWidth(normalizedDevice);
        int height = viewportHeight(normalizedDevice);
        String token = UUID.randomUUID().toString().replace("-", "");
        String containerTmpDir = CONTAINER_APP_ROOT + "/.hh-screenshots";
        String containerTmp = containerTmpDir + "/" + token + ".png";
        Duration timeout = properties.getToolTimeout();
        StringBuilder extraArgs = new StringBuilder();
        if (fullPage) {
            extraArgs.append(" --full-page");
        }
        if (scrollY > 0) {
            extraArgs.append(" --scroll-y=").append(Math.min(scrollY, 20000));
        }
        if (StringUtils.hasText(selector)) {
            extraArgs.append(" --selector=").append(shellQuote(selector.trim()));
        }
        String command = "mkdir -p " + containerTmpDir + " && HH_HARD_TIMEOUT_MS="
                + scriptHardTimeoutMillis(timeout) + " "
                + inContainerTimeout("node /opt/app-runtime/screenshot.mjs http://127.0.0.1:"
                        + CONTAINER_PORT + "/ " + containerTmp + " --width=" + width + " --height=" + height
                        + extraArgs,
                        timeout);
        ExecResult result = execToolCommand(appId, userId, command, timeout);
        JsonNode node = extractJson(result.output() == null ? "" : result.output());
        if (result.timedOut() || node == null || !node.path("ok").asBoolean(false)) {
            boolean timedOut = isTimeoutResult(result);
            String detail = node != null && node.path("error").isTextual()
                    ? node.path("error").asText()
                    : (timedOut ? "截图超时" : "截图脚本未返回有效结果");
            throw new ServiceException("应用截图失败：" + AppSanitizer.oneLine(detail, 200),
                    AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
        String fileName = "screenshot-" + normalizedDevice + "-" + Instant.now().toEpochMilli() + ".png";
        Path hostDir = artifactsDir(userId, appId);
        Path hostFile = hostDir.resolve(fileName);
        Path appRoot = appRoot(userId, appId).toAbsolutePath().normalize();
        Path stagedDir = appRoot.resolve(".hh-screenshots").normalize();
        Path stagedFile = stagedDir.resolve(token + ".png").normalize();
        try {
            Files.createDirectories(hostDir);
            boolean copied = false;
            if (stagedFile.startsWith(appRoot) && Files.isRegularFile(stagedFile)) {
                Files.copy(stagedFile, hostFile, StandardCopyOption.REPLACE_EXISTING);
                copied = true;
            }
            if (!copied) {
                // Fallback for runtimes where the bind mount is not directly visible host-side.
                copied = runtime.copyFromContainer(containerName(appId), containerTmp, hostFile);
            }
            if (!copied) {
                throw new ServiceException("应用截图复制失败", AppErrorCode.APP_RUNTIME_UNAVAILABLE);
            }
        } catch (IOException ex) {
            throw new ServiceException("保存应用截图失败", ex, AppErrorCode.APP_INTERNAL_ERROR);
        } finally {
            try {
                Files.deleteIfExists(stagedFile);
                if (Files.isDirectory(stagedDir)) {
                    try (var children = Files.list(stagedDir)) {
                        if (children.findAny().isEmpty()) {
                            Files.deleteIfExists(stagedDir);
                        }
                    }
                }
            } catch (IOException ignored) {
                // best-effort cleanup; .hh-screenshots is excluded from snapshots and listings
            }
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(hostFile);
        } catch (IOException ex) {
            throw new ServiceException("读取应用截图失败", ex, AppErrorCode.APP_INTERNAL_ERROR);
        }
        return new ScreenshotCapture(AppConstants.ARTIFACTS_DIR + "/" + fileName, bytes);
    }

    /**
     * Combined build/browser check: runs the console/network check and takes screenshots for
     * one or more devices in a single Chromium session. Diagnostics arrays come from the
     * desktop (first) device; every device gets its own artifact screenshot.
     */
    public PreviewCheckResult combinedCheck(String appId, String userId, List<String> devices,
                                            boolean fullPage, int waitMs) {
        long start = System.currentTimeMillis();
        try {
            ensurePreview(appId, userId, null);
        } catch (RuntimeException ex) {
            String message = unavailableMessage(ex);
            return new PreviewCheckResult(false,
                    new ConsoleResult(false, message, null, List.of(), List.of(), List.of(),
                            System.currentTimeMillis() - start),
                    List.of());
        }
        List<String> normalizedDevices = normalizeDevices(devices);
        Duration timeout = properties.getToolTimeout();
        String token = UUID.randomUUID().toString().replace("-", "");
        String containerTmpDir = CONTAINER_APP_ROOT + "/.hh-screenshots";
        String containerOutDir = containerTmpDir + "/" + token;
        String command = "mkdir -p " + containerTmpDir + " && HH_HARD_TIMEOUT_MS="
                + scriptHardTimeoutMillis(timeout) + " "
                + inContainerTimeout("node /opt/app-runtime/check.mjs http://127.0.0.1:"
                        + CONTAINER_PORT + "/ --out-dir " + containerOutDir
                        + " --devices=" + String.join(",", normalizedDevices)
                        + " --wait-ms=" + clampWaitMs(waitMs)
                        + (fullPage ? " --full-page" : "") + " --json", timeout);
        Path appRoot = appRoot(userId, appId).toAbsolutePath().normalize();
        Path stagedDir = appRoot.resolve(".hh-screenshots").resolve(token).normalize();
        ExecResult result = execToolCommand(appId, userId, command, timeout);
        try {
            JsonNode node = extractJson(result.output() == null ? "" : result.output());
            if (result.timedOut() || node == null) {
                String message = isTimeoutResult(result)
                        ? "页面检查超时"
                        : "页面检查未返回有效结果：" + AppSanitizer.oneLine(
                                result.output() == null ? "" : result.output(), 240);
                return new PreviewCheckResult(false,
                        new ConsoleResult(false, AppSanitizer.sanitizeAndTruncate(message, 300), null,
                                List.of(), List.of(), List.of(), System.currentTimeMillis() - start),
                        List.of());
            }
            String error = node.path("error").isTextual() ? node.path("error").asText() : null;
            boolean available = error == null
                    && (node.path("ok").asBoolean(false) || node.has("pageErrors") || node.has("consoleErrors"));
            ConsoleResult console = new ConsoleResult(
                    available,
                    error == null ? null : AppSanitizer.oneLine(error, 300),
                    node.path("title").isTextual() ? AppSanitizer.oneLine(node.path("title").asText(), 120) : null,
                    stringList(node.path("pageErrors"), 300),
                    stringList(node.path("consoleErrors"), 300),
                    stringList(node.path("failedRequests"), 300),
                    System.currentTimeMillis() - start);
            List<ScreenshotCapture> screenshots = new ArrayList<>();
            if (node.path("screenshots").isArray()) {
                Path hostDir = artifactsDir(userId, appId);
                try {
                    Files.createDirectories(hostDir);
                    long stamp = System.currentTimeMillis();
                    int index = 0;
                    for (JsonNode shot : node.path("screenshots")) {
                        if (!shot.path("ok").asBoolean(false)) {
                            continue;
                        }
                        String device = normalizeDevice(shot.path("device").asText("desktop"));
                        Path stagedFile = stagedDir.resolve(device + ".png").normalize();
                        String fileName = "check-" + device + "-" + stamp + "-" + (index++) + ".png";
                        Path hostFile = hostDir.resolve(fileName);
                        if (copyStagedOrContainer(stagedFile, containerOutDir + "/" + device + ".png",
                                appId, hostFile)) {
                            screenshots.add(new ScreenshotCapture(
                                    AppConstants.ARTIFACTS_DIR + "/" + fileName, Files.readAllBytes(hostFile)));
                        }
                    }
                } catch (IOException ex) {
                    log.warn("Failed to copy combined check screenshots. appId={}", appId, ex);
                }
            }
            return new PreviewCheckResult(node.path("ok").asBoolean(false), console, screenshots);
        } finally {
            cleanupStagedDir(stagedDir, appRoot);
        }
    }

    /**
     * Executes a bounded browser interaction plan (JSON) in the runtime container and copies
     * any screenshots it produces into the host artifact directory.
     */
    public InteractionResult interact(String appId, String userId, String planJson) {
        long start = System.currentTimeMillis();
        try {
            ensurePreview(appId, userId, null);
        } catch (RuntimeException ex) {
            String message = unavailableMessage(ex);
            return new InteractionResult(false, false, message,
                    new ConsoleResult(false, message, null, List.of(), List.of(), List.of(),
                            System.currentTimeMillis() - start),
                    List.of(), List.of(), System.currentTimeMillis() - start);
        }
        Duration timeout = properties.getToolTimeout();
        String token = UUID.randomUUID().toString().replace("-", "");
        String containerTmpDir = CONTAINER_APP_ROOT + "/.hh-screenshots";
        String containerPlan = containerTmpDir + "/" + token + ".json";
        String containerOutDir = containerTmpDir + "/" + token;
        Path appRoot = appRoot(userId, appId).toAbsolutePath().normalize();
        Path stagingRoot = appRoot.resolve(".hh-screenshots").normalize();
        Path stagedPlan = stagingRoot.resolve(token + ".json").normalize();
        Path stagedDir = stagingRoot.resolve(token).normalize();
        ExecResult result;
        try {
            Files.createDirectories(stagingRoot);
            Files.writeString(stagedPlan, planJson, StandardCharsets.UTF_8);
            String command = "mkdir -p " + containerTmpDir + " && HH_HARD_TIMEOUT_MS="
                    + scriptHardTimeoutMillis(timeout) + " "
                    + inContainerTimeout("node /opt/app-runtime/interact.mjs http://127.0.0.1:"
                            + CONTAINER_PORT + "/ " + containerPlan + " " + containerOutDir + " --json", timeout);
            result = execToolCommand(appId, userId, command, timeout);
        } catch (IOException ex) {
            return new InteractionResult(false, false, "写入交互计划失败",
                    new ConsoleResult(false, "写入交互计划失败", null, List.of(), List.of(), List.of(),
                            System.currentTimeMillis() - start),
                    List.of(), List.of(), System.currentTimeMillis() - start);
        } finally {
            try {
                Files.deleteIfExists(stagedPlan);
            } catch (IOException ignored) {
                // best effort
            }
        }
        try {
            JsonNode node = extractJson(result.output() == null ? "" : result.output());
            if (result.timedOut() || node == null) {
                String message = isTimeoutResult(result)
                        ? "交互验证超时"
                        : "交互验证未返回有效结果：" + AppSanitizer.oneLine(
                                result.output() == null ? "" : result.output(), 240);
                return new InteractionResult(false, false, message,
                        new ConsoleResult(false, AppSanitizer.sanitizeAndTruncate(message, 300), null,
                                List.of(), List.of(), List.of(), System.currentTimeMillis() - start),
                        List.of(), List.of(), System.currentTimeMillis() - start);
            }
            String error = node.path("error").isTextual() ? node.path("error").asText() : null;
            boolean available = error == null || node.has("pageErrors") || node.has("consoleErrors")
                    || node.has("steps");
            ConsoleResult console = new ConsoleResult(
                    available,
                    error == null ? null : AppSanitizer.oneLine(error, 300),
                    node.path("title").isTextual() ? AppSanitizer.oneLine(node.path("title").asText(), 120) : null,
                    stringList(node.path("pageErrors"), 300),
                    stringList(node.path("consoleErrors"), 300),
                    stringList(node.path("failedRequests"), 300),
                    System.currentTimeMillis() - start);
            List<Map<String, Object>> steps = new ArrayList<>();
            if (node.path("steps").isArray()) {
                for (JsonNode step : node.path("steps")) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("index", step.path("index").asInt());
                    item.put("action", step.path("action").asText(""));
                    item.put("ok", step.path("ok").asBoolean(false));
                    if (step.hasNonNull("error")) {
                        item.put("error", AppSanitizer.oneLine(step.path("error").asText(), 500));
                    }
                    steps.add(item);
                }
            }
            List<ScreenshotCapture> screenshots = new ArrayList<>();
            if (Files.isDirectory(stagedDir)) {
                Path hostDir = artifactsDir(userId, appId);
                try {
                    Files.createDirectories(hostDir);
                    List<Path> files;
                    try (var stream = Files.list(stagedDir)) {
                        files = stream.filter(Files::isRegularFile)
                                .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png"))
                                .sorted()
                                .limit(12)
                                .toList();
                    }
                    long stamp = System.currentTimeMillis();
                    int index = 0;
                    for (Path stagedFile : files) {
                        String baseName = stagedFile.getFileName().toString().replaceAll("[^A-Za-z0-9._-]", "_");
                        String fileName = "interact-" + stamp + "-" + (index++) + "-" + baseName;
                        Path hostFile = hostDir.resolve(fileName);
                        String containerFile = containerOutDir + "/" + stagedFile.getFileName();
                        if (copyStagedOrContainer(stagedFile, containerFile, appId, hostFile)) {
                            screenshots.add(new ScreenshotCapture(
                                    AppConstants.ARTIFACTS_DIR + "/" + fileName, Files.readAllBytes(hostFile)));
                        }
                    }
                } catch (IOException ex) {
                    log.warn("Failed to copy interaction screenshots. appId={}", appId, ex);
                }
            }
            return new InteractionResult(node.path("ok").asBoolean(false), available, error, console,
                    steps, screenshots, System.currentTimeMillis() - start);
        } finally {
            cleanupStagedDir(stagedDir, appRoot);
        }
    }

    /**
     * Restarts the preview container and waits for it to become healthy again. Used by the
     * agent-facing {@code app_preview(refresh=true)} tool.
     */
    public AppPreviewVO refreshPreview(String appId, String userId, String runId) {
        synchronized (previewLocks.computeIfAbsent(appId, ignored -> new Object())) {
            AppPreviewDO preview = getOrCreatePreview(appId, userId);
            Path appRoot = appRoot(userId, appId);
            if (!Files.isDirectory(appRoot)) {
                markPreviewError(preview, "应用源码目录不存在，请重新打开应用或切换版本恢复", runId);
                throw new ServiceException("应用源码目录不存在", AppErrorCode.APP_RUNTIME_UNAVAILABLE);
            }
            if (!runtime.dockerAvailable()) {
                String message = "应用运行时不可用：未检测到 Docker，请确认 Docker Desktop 已启动";
                markPreviewError(preview, message, runId);
                throw new ServiceException(message, AppErrorCode.APP_RUNTIME_UNAVAILABLE);
            }
            String name = containerName(appId);
            String depHash = dependencyHash(appRoot);
            boolean depChanged = !depHash.equals(preview.getDependencyHash());
            try {
                if (runtime.containerExists(name)) {
                    updateStatus(preview, AppConstants.PREVIEW_STATUS_STARTING, null, runId);
                    if (runtime.isRunning(name)) {
                        runtime.restartContainer(name);
                    } else {
                        runtime.startContainer(name);
                    }
                    long timeoutMillis = depChanged
                            ? properties.getNpmInstallTimeout().toMillis()
                            : properties.getContainerStartTimeout().toMillis();
                    awaitHealthy(preview, timeoutMillis, "应用预览刷新超时");
                    preview.setDependencyHash(depHash);
                    preview.setUpdateTime(new Date());
                    previewMapper.updateById(preview);
                }
            } catch (ServiceException ex) {
                markPreviewError(preview, ex.getErrorMessage(), runId);
                throw ex;
            } catch (RuntimeException ex) {
                String message = "应用预览刷新失败：" + AppSanitizer.oneLine(
                        ex.getMessage() == null ? "未知错误" : ex.getMessage(), 200);
                markPreviewError(preview, message, runId);
                throw new ServiceException(message, ex, AppErrorCode.APP_RUNTIME_UNAVAILABLE);
            }
            return doEnsurePreview(appId, userId, runId);
        }
    }

    /**
     * Executes a platform script/build inside the runtime container with a container-side
     * watchdog. If the host-side exec timed out (only the docker CLI was killed) or the
     * container reports fork exhaustion, the container is recycled once and the command is
     * retried so leftover Chromium/zombie processes cannot permanently wedge the app.
     */
    private ExecResult execToolCommand(String appId, String userId, String command, Duration timeout) {
        ExecResult result = execToolOnce(appId, command, timeout);
        if (!isForkExhausted(result.output()) && !result.timedOut()) {
            return result;
        }
        log.warn("App runtime tool execution needs container recovery. appId={}, timedOut={}, forkExhausted={}",
                appId, result.timedOut(), isForkExhausted(result.output()));
        try {
            recycleRuntimeContainer(appId, userId);
        } catch (RuntimeException ex) {
            log.warn("Failed to recycle app runtime container after tool failure. appId={}", appId, ex);
            return result;
        }
        return execToolOnce(appId, command, timeout);
    }

    private ExecResult execToolOnce(String appId, String command, Duration timeout) {
        return runtime.exec(containerName(appId),
                List.of("su", "node", "-s", "/bin/sh", "-c", command), timeout);
    }

    private void recycleRuntimeContainer(String appId, String userId) {
        synchronized (previewLocks.computeIfAbsent(appId, ignored -> new Object())) {
            String name = containerName(appId);
            log.warn("Recycling app runtime container. appId={}, name={}", appId, name);
            if (runtime.containerExists(name)) {
                runtime.removeContainer(name);
            }
            doEnsurePreview(appId, userId, null);
        }
    }

    /**
     * Wraps a container command in GNU timeout so an in-container watchdog always terminates
     * the process group (including Chromium children), even if the host-side docker exec
     * client is killed or the backend restarts. Leaves a small buffer for the host timeout.
     */
    static String inContainerTimeout(String command, Duration hostTimeout) {
        long seconds = Math.max(5L, hostTimeout.toSeconds() - 10L);
        return "timeout --signal=TERM --kill-after=3 " + seconds + "s " + command;
    }

    /** Script-level hard deadline, slightly before the container timeout, in milliseconds. */
    static long scriptHardTimeoutMillis(Duration hostTimeout) {
        return Math.max(3000L, hostTimeout.toMillis() - 20_000L);
    }

    static boolean isForkExhausted(String output) {
        if (output == null || output.isEmpty()) {
            return false;
        }
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("cannot create child process")
                || lower.contains("cannot fork")
                || lower.contains("resource temporarily unavailable");
    }

    private static boolean isTimeoutResult(ExecResult result) {
        return result.timedOut() || result.exitCode() == 124 || result.exitCode() == 137;
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private AppPreviewDO getOrCreatePreview(String appId, String userId) {
        AppPreviewDO existing = previewMapper.selectById(appId);
        if (existing != null) {
            boolean changed = false;
            if (!StringUtils.hasText(existing.getContainerName())) {
                existing.setContainerName(containerName(appId));
                changed = true;
            }
            if (!StringUtils.hasText(existing.getProvider())) {
                existing.setProvider(AppConstants.PREVIEW_PROVIDER_DOCKER);
                changed = true;
            }
            if (!StringUtils.hasText(existing.getStatus())) {
                existing.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
                changed = true;
            }
            if (existing.getHostPort() == null) {
                // Reserve a port through the shared allocator (it also avoids template preview
                // ports). The reservation is released once the row is persisted, or when the
                // update fails and the port never became visible in the table.
                int port = portAllocator.allocateForApp();
                try {
                    existing.setHostPort(port);
                    existing.setPreviewUrl(buildPreviewUrl(appId, port));
                    existing.setUpdateTime(new Date());
                    previewMapper.updateById(existing);
                    portAllocator.release(port);
                } catch (RuntimeException ex) {
                    portAllocator.release(port);
                    AppPreviewDO reread = previewMapper.selectById(appId);
                    if (reread != null && reread.getHostPort() != null) {
                        return reread;
                    }
                    throw ex;
                }
                return existing;
            }
            if (changed) {
                existing.setUpdateTime(new Date());
                previewMapper.updateById(existing);
            }
            return existing;
        }
        int port = portAllocator.allocateForApp();
        Date now = new Date();
        AppPreviewDO created = AppPreviewDO.builder()
                .roomId(appId)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .containerName(containerName(appId))
                .hostPort(port)
                .previewUrl(buildPreviewUrl(appId, port))
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .createTime(now)
                .updateTime(now)
                .build();
        try {
            previewMapper.insert(created);
            portAllocator.release(port);
            return created;
        } catch (DuplicateKeyException ex) {
            portAllocator.release(port);
            AppPreviewDO raced = previewMapper.selectById(appId);
            if (raced != null) {
                return raced;
            }
            throw ex;
        } catch (RuntimeException ex) {
            portAllocator.release(port);
            throw ex;
        }
    }

    private void createContainer(AppPreviewDO preview, String appId, String userId, Path appRoot) {
        Map<String, String> extraEnv = new LinkedHashMap<>();
        if (StringUtils.hasText(properties.getNpmRegistry())) {
            extraEnv.put("NPM_CONFIG_REGISTRY", properties.getNpmRegistry());
        }
        List<String> capAdd = "public".equalsIgnoreCase(properties.getEgressMode())
                ? List.of("NET_ADMIN")
                : List.of();
        ContainerSpec spec = ContainerSpec.builder()
                .containerName(containerName(appId))
                .image(properties.getRuntimeImage())
                .appId(appId)
                .userId(userId)
                .hostPort(preview.getHostPort())
                .containerPort(CONTAINER_PORT)
                .appRoot(appRoot.toAbsolutePath().normalize())
                .nodeModulesVolume(volumeName(appId))
                .npmCacheVolume(properties.getNpmCacheVolume())
                .memoryMb(properties.getMemoryMb())
                .cpuCount(properties.getCpuCount())
                .pidsLimit(properties.getPidsLimit())
                .hmrPort(preview.getHostPort())
                .hmrEnabled(properties.previewHmrEnabled())
                .egressMode(properties.getEgressMode())
                .extraEnv(extraEnv)
                .capAdd(capAdd)
                .build();
        try {
            runtime.createContainer(spec);
        } catch (RuntimeException ex) {
            String raw = ex.getMessage() == null ? "" : ex.getMessage();
            String hint = "";
            if (raw.contains("Unable to find image") || raw.contains("No such image")) {
                hint = "；应用运行时镜像不存在，请先构建 " + properties.getRuntimeImage();
            }
            throw new ServiceException("应用运行时容器创建失败" + hint, ex, AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
    }

    private void awaitHealthy(AppPreviewDO preview, long timeoutMillis, String timeoutMessage) {
        long deadline = System.currentTimeMillis() + Math.max(1000L, timeoutMillis);
        Integer port = preview.getHostPort();
        while (System.currentTimeMillis() < deadline) {
            if (port != null && isHealthy(port)) {
                return;
            }
            try {
                Thread.sleep(HEALTH_POLL_INTERVAL_MILLIS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ServiceException("应用预览启动被中断", AppErrorCode.APP_RUNTIME_UNAVAILABLE);
            }
        }
        throw new ServiceException(timeoutMessage + "（" + preview.getContainerName() + "，端口 " + port + "）",
                AppErrorCode.APP_RUNTIME_UNAVAILABLE);
    }

    private void updateStatus(AppPreviewDO preview, String status, String error, String runId) {
        preview.setStatus(status);
        preview.setLastError(error);
        preview.setUpdateTime(new Date());
        previewMapper.updateById(preview);
        emitPreviewStatus(runId, preview, status, error);
    }

    private void markPreviewError(AppPreviewDO preview, String message, String runId) {
        try {
            preview.setStatus(AppConstants.PREVIEW_STATUS_ERROR);
            preview.setLastError(AppSanitizer.oneLine(message, 500));
            preview.setUpdateTime(new Date());
            previewMapper.updateById(preview);
            emitPreviewStatus(runId, preview, AppConstants.PREVIEW_STATUS_ERROR,
                    AppSanitizer.oneLine(message, 500));
        } catch (RuntimeException ex) {
            log.warn("Failed to persist preview error state. appId={}", preview.getRoomId(), ex);
        }
    }

    private void emitPreviewStatus(String runId, AppPreviewDO preview, String status, String error) {
        if (!StringUtils.hasText(runId)) {
            return;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("status", status);
            payload.put("url", previewUrlFor(preview));
            payload.put("port", preview.getHostPort());
            if (StringUtils.hasText(error)) {
                payload.put("error", error);
            }
            eventService.append(preview.getRoomId(), runId, AppEventType.PREVIEW_STATUS,
                    null, null, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit preview_status event. appId={}, runId={}", preview.getRoomId(), runId, ex);
        }
    }

    private String buildPreviewUrl(String appId, int port) {
        return properties.previewUrl(appId, port);
    }

    private String containerName(String appId) {
        return containerPrefix() + appId;
    }

    private String containerPrefix() {
        return "hh-app-";
    }

    /**
     * Docker creates an empty {@code node_modules} directory inside the bind-mounted app root
     * as the mount point for the named dependency volume. Installed dependencies only live in
     * the volume, never on the host; once the container stops we remove that empty mount point
     * so the host output directory stays free of {@code node_modules}.
     */
    private void cleanupEmptyNodeModulesMountPoint(String appId) {
        try {
            ChatRoomDO room = chatRoomMapper.selectById(appId);
            if (room == null) {
                return;
            }
            Path mountPoint = appRoot(room.getOwnerId(), appId).resolve("node_modules");
            if (Files.isDirectory(mountPoint)) {
                try (java.util.stream.Stream<Path> entries = Files.list(mountPoint)) {
                    if (entries.findAny().isEmpty()) {
                        Files.deleteIfExists(mountPoint);
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.debug("Skip removing empty node_modules mount point. appId={}", appId, ex);
        }
    }

    private String volumeName(String appId) {
        return "hh-app-" + appId + "-modules";
    }

    private String safeContainerId(String containerName) {
        try {
            String id = runtime.containerId(containerName);
            return id == null ? null : AppSanitizer.truncate(id, 120);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Hash over package.json + package-lock.json. The runtime entrypoint uses the same two
     * files (hashed into node_modules/.hh-lock-hash) to decide whether {@code npm ci} is
     * required.
     */
    public String dependencyHash(Path appRoot) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            boolean any = false;
            for (String name : List.of("package.json", "package-lock.json")) {
                Path file = appRoot.resolve(name);
                if (Files.isRegularFile(file)) {
                    any = true;
                    digest.update(name.getBytes(StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                    digest.update(Files.readAllBytes(file));
                    digest.update((byte) 0);
                }
            }
            if (!any) {
                return "none";
            }
            return toHex(digest.digest());
        } catch (Exception ex) {
            return "unavailable";
        }
    }

    private String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }

    /**
     * 按当前配置动态计算预览地址：有宿主端口时始终由 {@link AppProperties#previewUrl(String, int)}
     * 生成（配置 URL 模板即返回公网地址，否则返回本地地址），不依赖历史 {@code preview_url}；
     * 仅当端口缺失时回退到持久化字段。
     */
    public String previewUrlFor(AppPreviewDO preview) {
        if (preview == null) {
            return null;
        }
        if (preview.getHostPort() != null) {
            return buildPreviewUrl(preview.getRoomId(), preview.getHostPort());
        }
        return preview.getPreviewUrl();
    }

    public AppPreviewVO toVO(AppPreviewDO preview, String activeVersionId) {
        String url = previewUrlFor(preview);
        return AppPreviewVO.builder()
                .status(StringUtils.hasText(preview.getStatus())
                        ? preview.getStatus() : AppConstants.PREVIEW_STATUS_STOPPED)
                .url(url)
                .port(preview.getHostPort())
                .activeVersionId(activeVersionId)
                .lastError(preview.getLastError())
                .build();
    }

    private JsonNode extractJson(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        String candidate = text.substring(start, end + 1);
        try {
            return objectMapper.readTree(candidate);
        } catch (Exception ex) {
            return null;
        }
    }

    private String normalizeDevice(String device) {
        if ("mobile".equalsIgnoreCase(device)) {
            return "mobile";
        }
        if ("tablet".equalsIgnoreCase(device)) {
            return "tablet";
        }
        return "desktop";
    }

    private int viewportWidth(String device) {
        return switch (device) {
            case "mobile" -> 390;
            case "tablet" -> 768;
            default -> 1280;
        };
    }

    private int viewportHeight(String device) {
        return switch (device) {
            case "mobile" -> 844;
            case "tablet" -> 1024;
            default -> 800;
        };
    }

    private List<String> normalizeDevices(List<String> devices) {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (devices != null) {
            for (String device : devices) {
                if (StringUtils.hasText(device)) {
                    normalized.add(normalizeDevice(device.trim()));
                }
            }
        }
        if (normalized.isEmpty()) {
            normalized.add("desktop");
        }
        return new ArrayList<>(normalized);
    }

    private int clampWaitMs(int waitMs) {
        int max = Math.max(0, properties.getConsoleWaitMaxMs());
        return Math.max(0, Math.min(max, waitMs));
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }

    private String unavailableMessage(RuntimeException ex) {
        if (ex instanceof ServiceException serviceException) {
            return AppSanitizer.oneLine(serviceException.getErrorMessage(), 300);
        }
        return "应用运行时不可用";
    }

    private boolean copyStagedOrContainer(Path stagedFile, String containerFile, String appId, Path hostFile) {
        try {
            Files.createDirectories(hostFile.getParent());
            if (Files.isRegularFile(stagedFile)) {
                Files.copy(stagedFile, hostFile, StandardCopyOption.REPLACE_EXISTING);
                return true;
            }
        } catch (IOException ex) {
            log.warn("Failed to copy staged screenshot. appId={}", appId, ex);
        }
        return runtime.copyFromContainer(containerName(appId), containerFile, hostFile);
    }

    private void cleanupStagedDir(Path stagedDir, Path appRoot) {
        if (stagedDir == null) {
            return;
        }
        try {
            if (Files.isDirectory(stagedDir)) {
                try (var paths = Files.walk(stagedDir)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // best effort
                        }
                    });
                }
            }
            Path parent = stagedDir.getParent();
            if (parent != null && parent.startsWith(appRoot) && Files.isDirectory(parent)) {
                try (var children = Files.list(parent)) {
                    if (children.findAny().isEmpty()) {
                        Files.deleteIfExists(parent);
                    }
                }
            }
        } catch (IOException ignored) {
            // .hh-screenshots is excluded from snapshots/listings as a safety net
        }
    }

    private List<String> stringList(JsonNode arrayNode, int maxChars) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return new ArrayList<>();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : arrayNode) {
            if (result.size() >= 20) {
                break;
            }
            String text = item.isTextual() ? item.asText() : item.toString();
            result.add(AppSanitizer.sanitizeAndTruncate(text, maxChars));
        }
        return result;
    }

    /** Test/diagnostic helper: returns true when the preview row exists and is RUNNING. */
    public boolean isPreviewRunning(String appId) {
        AppPreviewDO preview = previewMapper.selectById(appId);
        return preview != null
                && AppConstants.PREVIEW_STATUS_RUNNING.equals(preview.getStatus())
                && preview.getHostPort() != null
                && isHealthy(preview.getHostPort());
    }

    /** Exposed for tests: resolves the configured container name for an app id. */
    public String containerNameFor(String appId) {
        return containerName(appId);
    }

    /** Returns a copy of the preview row or null. */
    public AppPreviewDO previewRow(String appId) {
        return previewMapper.selectById(appId);
    }

    /** Whether the given app currently has an active run (used by idle cleanup/tests). */
    public AppRunDO activeRun(String appId) {
        return runMapper.selectActiveByRoom(appId);
    }

    /**
     * Stops the app runtime container before the host application root directory is moved
     * aside or replaced (version restore / switch).
     *
     * <p>The container bind-mounts {@code output}. While it is running, Docker Desktop keeps
     * the host directory in use, so Windows refuses to rename it ({@code AccessDeniedException}).
     * Stopping the container first releases that handle; the next {@code ensurePreview}
     * starts the container again against the replaced directory. Unlike
     * {@link #stopIfRunning(String)} this method does not swallow a stop failure, because
     * continuing would leave the directory locked and fail in a confusing way.</p>
     */
    public void stopForAppRootReplace(String appId) {
        AppPreviewDO preview = previewMapper.selectById(appId);
        if (preview == null) {
            return;
        }
        String name = StringUtils.hasText(preview.getContainerName())
                ? preview.getContainerName()
                : containerName(appId);
        try {
            if (runtime.containerExists(name) && runtime.isRunning(name)) {
                runtime.stopContainer(name);
            }
        } catch (RuntimeException ex) {
            throw new ServiceException("停止应用预览容器失败，无法替换应用目录："
                    + AppSanitizer.oneLine(ex.getMessage() == null ? "未知错误" : ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        preview.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
        preview.setUpdateTime(new Date());
        previewMapper.updateById(preview);
        cleanupEmptyNodeModulesMountPoint(appId);
    }

    /** Helper used by the recovery runner: stop the container for a deleted app, if any. */
    public void stopIfRunning(String appId) {
        AppPreviewDO preview = previewMapper.selectById(appId);
        if (preview == null) {
            return;
        }
        String name = preview.getContainerName() == null ? containerName(appId) : preview.getContainerName();
        try {
            if (runtime.containerExists(name) && runtime.isRunning(name)) {
                runtime.stopContainer(name);
            }
            preview.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
            preview.setUpdateTime(new Date());
            previewMapper.updateById(preview);
            cleanupEmptyNodeModulesMountPoint(appId);
        } catch (RuntimeException ex) {
            log.warn("Failed to stop preview for appId={}", appId, ex);
        }
    }

    /**
     * Best-effort removal of all runtime resources owned by an application being deleted:
     * its container and its named {@code node_modules} volume. Failures are logged and do not
     * abort deletion; database/workspace cleanup still proceeds.
     */
    public void removeAppRuntime(String appId) {
        AppPreviewDO preview = previewMapper.selectById(appId);
        String name = preview == null || !StringUtils.hasText(preview.getContainerName())
                ? containerName(appId)
                : preview.getContainerName();
        try {
            runtime.removeContainer(name);
        } catch (RuntimeException ex) {
            log.warn("Failed to remove app container during deletion. appId={}, name={}", appId, name, ex);
        }
        try {
            runtime.removeVolume(volumeName(appId));
        } catch (RuntimeException ex) {
            log.warn("Failed to remove app dependency volume during deletion. appId={}", appId, ex);
        }
    }

    /** Exposed for tests: builds the container spec without starting Docker. */
    public ContainerSpec buildContainerSpecForTest(String appId, String userId, int port, Path appRoot) {
        Map<String, String> extraEnv = new LinkedHashMap<>();
        if (StringUtils.hasText(properties.getNpmRegistry())) {
            extraEnv.put("NPM_CONFIG_REGISTRY", properties.getNpmRegistry());
        }
        List<String> capAdd = "public".equalsIgnoreCase(properties.getEgressMode()) ? List.of("NET_ADMIN") : List.of();
        return ContainerSpec.builder()
                .containerName(containerName(appId))
                .image(properties.getRuntimeImage())
                .appId(appId)
                .userId(userId)
                .hostPort(port)
                .containerPort(CONTAINER_PORT)
                .appRoot(appRoot.toAbsolutePath().normalize())
                .nodeModulesVolume(volumeName(appId))
                .npmCacheVolume(properties.getNpmCacheVolume())
                .memoryMb(properties.getMemoryMb())
                .cpuCount(properties.getCpuCount())
                .pidsLimit(properties.getPidsLimit())
                .hmrPort(port)
                .hmrEnabled(properties.previewHmrEnabled())
                .egressMode(properties.getEgressMode())
                .extraEnv(extraEnv)
                .capAdd(capAdd)
                .build();
    }

    /** Used by tests to verify rejection of invalid room state. */
    public static boolean isTerminalRun(AppRunDO run) {
        AppRunStatus status = run == null ? null : AppRunStatus.parse(run.getStatus());
        return status == null || status.isTerminal();
    }
}
