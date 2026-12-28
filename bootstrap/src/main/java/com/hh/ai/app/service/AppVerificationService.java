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
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.AppVerificationLedger;
import com.hh.ai.app.model.VerifyResult;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * Verification helpers shared by the platform gate and the agent-facing tools.
 *
 * <p>Build execution and browser checks always run inside the per-app runtime container. The
 * platform final gate is independent of the agent's self-verification: build success, preview
 * HTTP 200 and no fatal page errors are required; console errors and failed requests are
 * recorded for the run report.
 */
@Slf4j
@Service
public class AppVerificationService {

    private final AppPreviewService previewService;
    private final AppSnapshotSupport snapshotSupport;
    private final AppProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AppVerificationService(AppPreviewService previewService,
                                  AppSnapshotSupport snapshotSupport,
                                  AppProperties properties) {
        this.previewService = previewService;
        this.snapshotSupport = snapshotSupport;
        this.properties = properties;
    }

    public BuildResult runBuild(ChatRoomDO room) {
        return runFullBuild(room);
    }

    public BuildResult runFullBuild(ChatRoomDO room) {
        return previewService.build(room.getId(), room.getOwnerId(), true);
    }

    public BuildResult runFastBuild(ChatRoomDO room) {
        return previewService.build(room.getId(), room.getOwnerId(), false);
    }

    public BuildResult runTypecheck(ChatRoomDO room) {
        return previewService.typecheck(room.getId(), room.getOwnerId());
    }

    public ConsoleResult runConsoleCheck(ChatRoomDO room) {
        return runConsoleCheck(room, properties.getConsoleWaitDefaultMs());
    }

    public ConsoleResult runConsoleCheck(ChatRoomDO room, int waitMs) {
        return previewService.consoleCheck(room.getId(), room.getOwnerId(), waitMs);
    }

    /**
     * Stable SHA-256 tree hash of the current application source (same exclude rules as version
     * snapshots). Returns null when the tree cannot be read, which disables ledger caching
     * rather than risking a stale verification result.
     */
    public String sourceFingerprint(ChatRoomDO room) {
        try {
            return snapshotSupport.computeTreeStats(
                    previewService.appRoot(room.getOwnerId(), room.getId())).treeHash();
        } catch (RuntimeException ex) {
            log.warn("Failed to compute source fingerprint for appId={}", room.getId(), ex);
            return null;
        }
    }

    /**
     * Same-origin application request failures that should block the gate: HTTP >= 400 for
     * resources served by the app's preview origin, excluding the harmless favicon probe and
     * third-party URLs. Network-level failures (status 0, e.g. aborted HMR requests) are not
     * blocking.
     */
    public List<String> blockingFailedRequests(ConsoleResult console) {
        List<String> blocking = new ArrayList<>();
        if (console == null || console.failedRequestDetails() == null
                || console.failedRequestDetails().isEmpty()) {
            return blocking;
        }
        for (String detail : console.failedRequestDetails()) {
            if (detail == null || detail.isBlank()) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(detail);
                if (!node.isObject()) {
                    continue;
                }
                int status = node.path("status").asInt(0);
                if (status < 400) {
                    continue;
                }
                String url = node.path("url").asText("");
                URI uri = URI.create(url);
                if (!"http".equalsIgnoreCase(uri.getScheme())
                        || !"127.0.0.1".equals(uri.getHost())
                        || uri.getPort() != 5173) {
                    continue;
                }
                String path = uri.getPath() == null ? "" : uri.getPath();
                if (path.equals("/favicon.ico")) {
                    continue;
                }
                blocking.add(detail);
            } catch (Exception ignored) {
                // Legacy/non-JSON details are informational only.
            }
        }
        return blocking;
    }

    public int blockingRequestCount(ConsoleResult console) {
        return blockingFailedRequests(console).size();
    }

    /**
     * Platform final gate: runs after the agent stream ends. Fails when the build fails, the
     * preview does not answer HTTP 200, or the headless browser reports page errors.
     *
     * <p>When Chromium is not available in the runtime image the console check is reported as
     * unavailable instead of being faked; the gate then relies on build success and preview
     * health, as documented in the requirements.
     */
    public VerifyResult gate(ChatRoomDO room) {
        return gate(room, null);
    }

    /**
     * Platform final gate. Reuses build/console results from the same run's ledger when the
     * source fingerprint is unchanged (and the console wait was at least the default), so the
     * platform does not repeat the exact checks the agent just performed. Preview health is
     * always checked live.
     */
    public VerifyResult gate(ChatRoomDO room, AppVerificationLedger ledger) {
        long start = System.currentTimeMillis();
        String fingerprint = sourceFingerprint(room);
        boolean buildReused = false;
        BuildResult build = ledger == null ? null : ledger.fullBuildForFingerprint(fingerprint);
        if (build != null) {
            buildReused = true;
        } else {
            build = runFullBuild(room);
            if (ledger != null) {
                ledger.recordFullBuild(fingerprint, build);
            }
        }
        if (!build.ok()) {
            if (ledger != null) {
                ledger.recordGate(buildReused, false);
            }
            String summary = build.timedOut()
                    ? "构建超时，请检查依赖安装或构建脚本"
                    : "构建失败，请查看构建输出并修复错误";
            return VerifyResult.builder()
                    .buildOk(false)
                    .previewOk(false)
                    .consoleAvailable(false)
                    .consoleErrors(0)
                    .pageErrors(0)
                    .failedRequests(0)
                    .summary(summary)
                    .buildOutput(build.output())
                    .pageErrorMessages(new ArrayList<>())
                    .consoleErrorMessages(new ArrayList<>())
                    .failedRequestDetails(new ArrayList<>())
                    .durationMs(System.currentTimeMillis() - start)
                    .buildReused(buildReused)
                    .build();
        }
        boolean previewOk;
        try {
            previewService.ensurePreview(room.getId(), room.getOwnerId(), null);
            previewOk = previewService.isPreviewRunning(room.getId());
        } catch (RuntimeException ex) {
            log.warn("Preview health check failed for appId={}", room.getId(), ex);
            previewOk = false;
        }
        int defaultWaitMs = Math.max(0, properties.getConsoleWaitDefaultMs());
        boolean consoleReused = false;
        ConsoleResult console = null;
        if (previewOk && ledger != null) {
            ConsoleResult cached = ledger.consoleForFingerprint(fingerprint, defaultWaitMs);
            if (cached != null && cached.available()) {
                console = cached;
                consoleReused = true;
            }
        }
        if (console == null) {
            console = previewOk
                    ? runConsoleCheck(room, defaultWaitMs)
                    : new ConsoleResult(false, "预览不可达，跳过控制台检查", null,
                    List.of(), List.of(), List.of(), 0L);
            if (previewOk && ledger != null) {
                ledger.recordConsole(fingerprint, defaultWaitMs, console);
            }
        }
        if (ledger != null) {
            ledger.recordGate(buildReused, consoleReused);
        }
        boolean consoleAvailable = console.available();
        int pageErrors = consoleAvailable ? console.pageErrors() : 0;
        int consoleErrors = consoleAvailable ? console.consoleErrors() : 0;
        int failedRequests = consoleAvailable ? console.failedRequests() : 0;
        int blockingRequests = consoleAvailable ? blockingRequestCount(console) : 0;
        boolean ok = previewOk && pageErrors == 0 && blockingRequests == 0;
        String summary = buildSummary(ok, previewOk, console, blockingRequests);
        return VerifyResult.builder()
                .buildOk(true)
                .previewOk(previewOk)
                .consoleAvailable(consoleAvailable)
                .consoleErrors(consoleErrors)
                .pageErrors(pageErrors)
                .failedRequests(failedRequests)
                .blockingFailedRequests(blockingRequests)
                .summary(summary)
                .buildOutput(build.output())
                .pageErrorMessages(consoleAvailable ? limit(console.pageErrorMessages()) : new ArrayList<>())
                .consoleErrorMessages(consoleAvailable ? limit(console.consoleErrorMessages()) : new ArrayList<>())
                .failedRequestDetails(consoleAvailable ? limit(console.failedRequestDetails()) : new ArrayList<>())
                .durationMs(System.currentTimeMillis() - start)
                .buildReused(buildReused)
                .consoleReused(consoleReused)
                .build();
    }

    private String buildSummary(boolean ok, boolean previewOk, ConsoleResult console, int blockingRequests) {
        if (!previewOk) {
            return "预览健康检查失败：应用未返回 HTTP 200";
        }
        if (!console.available()) {
            return "验证通过：构建成功、预览 HTTP 200；控制台检查不可用（"
                    + AppSanitizer.oneLine(console.error() == null ? "未安装浏览器" : console.error(), 100) + "）";
        }
        if (console.pageErrors() > 0) {
            return "检测到 " + console.pageErrors() + " 个页面运行时错误（pageerror），请修复后重试";
        }
        if (blockingRequests > 0) {
            return "检测到 " + blockingRequests + " 个阻断性请求失败（应用同源资源 HTTP 4xx/5xx），请修复后重试";
        }
        if (ok) {
            StringBuilder summary = new StringBuilder("验证通过：构建成功、预览 HTTP 200、无致命页面错误");
            if (console.consoleErrors() > 0) {
                summary.append("；console.error ").append(console.consoleErrors()).append(" 条");
            }
            if (console.failedRequests() > 0) {
                summary.append("；失败请求 ").append(console.failedRequests()).append(" 条");
            }
            return summary.toString();
        }
        return "验证未通过";
    }

    private List<String> limit(List<String> values) {
        if (values == null) {
            return new ArrayList<>();
        }
        return values.stream().limit(10).map(value -> AppSanitizer.sanitizeAndTruncate(value, 300)).toList();
    }
}
