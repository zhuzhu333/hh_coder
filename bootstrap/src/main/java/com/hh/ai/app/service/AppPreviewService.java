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
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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
                             AppEventService eventService) {
        this.runtime = runtime;
        this.previewMapper = previewMapper;
        this.runMapper = runMapper;
        this.chatRoomMapper = chatRoomMapper;
        this.workspaceProperties = workspaceProperties;
        this.properties = properties;
        this.eventService = eventService;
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
        String containerName = containerName(appId);
        ExecResult result = runtime.exec(containerName,
                List.of("su", "node", "-s", "/bin/sh", "-c", "cd /app && npm run build"),
                properties.getBuildTimeout());
        String output = AppSanitizer.sanitizeAndTruncate(result.output(), BUILD_OUTPUT_LIMIT);
        boolean ok = result.ok();
        if (result.timedOut()) {
            output = "构建超时（超过 " + properties.getBuildTimeout().toSeconds() + " 秒）\n" + output;
        }
        return new BuildResult(ok, result.exitCode(), output, result.timedOut(),
                System.currentTimeMillis() - start);
    }

    public ConsoleResult consoleCheck(String appId, String userId) {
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
        String containerName = containerName(appId);
        Duration timeout = properties.getToolTimeout().compareTo(Duration.ofSeconds(60)) > 0
                ? properties.getToolTimeout()
                : Duration.ofSeconds(60);
        ExecResult result = runtime.exec(containerName,
                List.of("su", "node", "-s", "/bin/sh", "-c",
                        "node /opt/app-runtime/console-check.mjs http://127.0.0.1:" + CONTAINER_PORT + "/ --json"),
                timeout);
        String output = result.output() == null ? "" : result.output();
        JsonNode node = extractJson(output);
        if (node == null) {
            String message = result.timedOut()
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
     * @return relative artifact path, e.g. {@code artifacts/screenshot-desktop-172....png}
     */
    public String screenshot(String appId, String userId, String device) {
        ensurePreview(appId, userId, null);
        String normalizedDevice = "mobile".equalsIgnoreCase(device) ? "mobile" : "desktop";
        int width = "mobile".equals(normalizedDevice) ? 390 : 1280;
        int height = "mobile".equals(normalizedDevice) ? 844 : 800;
        String containerTmp = "/tmp/hh-shot-" + UUID.randomUUID() + ".png";
        ExecResult result = runtime.exec(containerName(appId),
                List.of("su", "node", "-s", "/bin/sh", "-c",
                        "node /opt/app-runtime/screenshot.mjs http://127.0.0.1:" + CONTAINER_PORT + "/ "
                                + containerTmp + " --width=" + width + " --height=" + height),
                properties.getToolTimeout());
        JsonNode node = extractJson(result.output() == null ? "" : result.output());
        if (result.timedOut() || node == null || !node.path("ok").asBoolean(false)) {
            String detail = node != null && node.path("error").isTextual()
                    ? node.path("error").asText()
                    : (result.timedOut() ? "截图超时" : "截图脚本未返回有效结果");
            throw new ServiceException("应用截图失败：" + AppSanitizer.oneLine(detail, 200),
                    AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
        String fileName = "screenshot-" + normalizedDevice + "-" + Instant.now().toEpochMilli() + ".png";
        Path hostDir = artifactsDir(userId, appId);
        Path hostFile = hostDir.resolve(fileName);
        try {
            Files.createDirectories(hostDir);
        } catch (IOException ex) {
            throw new ServiceException("创建截图产物目录失败", ex, AppErrorCode.APP_INTERNAL_ERROR);
        }
        boolean copied = runtime.copyFromContainer(containerName(appId), containerTmp, hostFile);
        if (!copied) {
            throw new ServiceException("应用截图复制失败", AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        }
        return AppConstants.ARTIFACTS_DIR + "/" + fileName;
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
            if (existing.getHostPort() == null) {
                existing.setHostPort(allocatePort(appId));
                existing.setPreviewUrl(buildPreviewUrl(existing.getHostPort()));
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
            if (changed) {
                existing.setUpdateTime(new Date());
                previewMapper.updateById(existing);
            }
            return existing;
        }
        int port = allocatePort(appId);
        Date now = new Date();
        AppPreviewDO created = AppPreviewDO.builder()
                .roomId(appId)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .containerName(containerName(appId))
                .hostPort(port)
                .previewUrl(buildPreviewUrl(port))
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .createTime(now)
                .updateTime(now)
                .build();
        try {
            previewMapper.insert(created);
            return created;
        } catch (DuplicateKeyException ex) {
            AppPreviewDO raced = previewMapper.selectById(appId);
            if (raced != null) {
                return raced;
            }
            throw ex;
        }
    }

    private int allocatePort(String appId) {
        Set<Integer> used = new HashSet<>();
        for (AppPreviewDO preview : previewMapper.selectList(null)) {
            if (preview.getHostPort() != null) {
                used.add(preview.getHostPort());
            }
        }
        int min = Math.max(1, properties.getPreviewPortMin());
        int max = Math.max(min, properties.getPreviewPortMax());
        for (int port = min; port <= max; port++) {
            if (used.contains(port)) {
                continue;
            }
            if (runtime.isPortFree(port)) {
                return port;
            }
        }
        throw new ServiceException("没有可用的预览端口（范围 " + min + "-" + max + "），请检查端口占用或配置",
                AppErrorCode.APP_RUNTIME_UNAVAILABLE);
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
                .memoryMb(properties.getMemoryMb())
                .cpuCount(properties.getCpuCount())
                .pidsLimit(properties.getPidsLimit())
                .hmrPort(preview.getHostPort())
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
            payload.put("url", preview.getPreviewUrl());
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

    private String buildPreviewUrl(int port) {
        String host = StringUtils.hasText(properties.getPreviewHost())
                ? properties.getPreviewHost().trim()
                : HEALTH_HOST;
        return "http://" + host + ":" + port;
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

    public AppPreviewVO toVO(AppPreviewDO preview, String activeVersionId) {
        String url = preview.getPreviewUrl();
        if (!StringUtils.hasText(url) && preview.getHostPort() != null) {
            url = buildPreviewUrl(preview.getHostPort());
        }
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
                .memoryMb(properties.getMemoryMb())
                .cpuCount(properties.getCpuCount())
                .pidsLimit(properties.getPidsLimit())
                .hmrPort(port)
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
