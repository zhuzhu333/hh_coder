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
package com.hh.ai.app.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.model.AppVerificationLedger;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.InteractionResult;
import com.hh.ai.app.model.PreviewCheckResult;
import com.hh.ai.app.model.ScreenshotCapture;
import com.hh.ai.app.service.AppEventService;
import com.hh.ai.app.service.AppPreviewService;
import com.hh.ai.app.service.AppVerificationService;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.app.util.AppScreenshotCodec;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Platform tools exposed to the built-in app builder agent for the current run only.
 *
 * <p>The tool instance is bound to a single application/run/user; none of the methods accept
 * an app id or a host path, so a prompt-injected or confused model cannot reach another
 * application's files or arbitrary host locations. Results are sanitized and bounded before
 * they are returned to the model or persisted into run events.</p>
 *
 * <p>Verification tools share a per-run {@link AppVerificationLedger}: repeated calls against
 * the same source fingerprint are short-circuited (cached success or "source unchanged" hint),
 * failed repair rounds are only counted when the source actually changed, and the platform
 * final gate can reuse fresh tool verification results.</p>
 */
@Slf4j
public class AppTools {

    private static final int MAX_RESULT_CHARS = 4500;
    private static final int MAX_OUTPUT_CHARS = 1400;
    private static final int MAX_INTERACT_STEPS = 20;
    private static final int MAX_INTERACT_PLAN_CHARS = 20000;
    private static final int MAX_SELECTOR_CHARS = 200;

    private final String appId;
    private final String runId;
    private final String userId;
    private final String agentId;
    private final String agentName;
    private final ChatRoomDO room;
    private final AppPreviewService previewService;
    private final AppVerificationService verificationService;
    private final AppEventService eventService;
    private final AppProperties properties;
    private final boolean imageInputEnabled;
    private final AppVerificationLedger ledger;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AppTools(String appId,
                    String runId,
                    String userId,
                    String agentId,
                    String agentName,
                    ChatRoomDO room,
                    AppPreviewService previewService,
                    AppVerificationService verificationService,
                    AppEventService eventService,
                    AppProperties properties,
                    boolean imageInputEnabled) {
        this(appId, runId, userId, agentId, agentName, room, previewService, verificationService,
                eventService, properties, imageInputEnabled, new AppVerificationLedger());
    }

    public AppTools(String appId,
                    String runId,
                    String userId,
                    String agentId,
                    String agentName,
                    ChatRoomDO room,
                    AppPreviewService previewService,
                    AppVerificationService verificationService,
                    AppEventService eventService,
                    AppProperties properties,
                    boolean imageInputEnabled,
                    AppVerificationLedger ledger) {
        this.appId = appId;
        this.runId = runId;
        this.userId = userId;
        this.agentId = agentId;
        this.agentName = agentName;
        this.room = room;
        this.previewService = previewService;
        this.verificationService = verificationService;
        this.eventService = eventService;
        this.properties = properties;
        this.imageInputEnabled = imageInputEnabled;
        this.ledger = ledger == null ? new AppVerificationLedger() : ledger;
    }

    // ------------------------------------------------------------------
    // Build / typecheck
    // ------------------------------------------------------------------

    @Tool(name = "app_verify",
            description = "在真实应用运行时容器中执行构建验证，返回结构化结果 "
                    + "{ok, buildOk, exitCode, summary, output, cached, mode}。type_check=true（默认）执行完整 "
                    + "npm run build（含 TypeScript 类型检查）；type_check=false 只执行 Vite 快速构建（不含类型检查，"
                    + "仅用于内层修改循环，不能替代最终门禁的完整构建）。同一份源码的重复调用会直接返回缓存结果，"
                    + "不计入修复轮次。")
    public String appVerify(
            @ToolParam(name = "type_check",
                    description = "是否执行完整类型检查+构建，默认 true；false 时只跑 Vite 快速构建",
                    required = false) Boolean typeCheck) {
        long started = System.currentTimeMillis();
        boolean full = typeCheck == null || typeCheck;
        int attempt = ledger.nextVerifyAttempt();
        int maxRepairRounds = Math.max(1, properties.getMaxRepairRounds());
        if (ledger.repairFailures() >= maxRepairRounds) {
            recordTool("app_verify", started);
            return toJson(blockedPayload(maxRepairRounds));
        }
        String fingerprint = fingerprint();
        BuildResult build = null;
        boolean cached = false;
        if (properties.isToolResultCacheEnabled()) {
            build = full ? ledger.cachedFullBuild(fingerprint) : ledger.cachedFastBuild(fingerprint);
            cached = build != null;
        }
        if (build == null) {
            build = full ? verificationService.runBuild(room) : verificationService.runFastBuild(room);
            if (full) {
                ledger.recordFullBuild(fingerprint, build);
            } else {
                ledger.recordFastBuild(fingerprint, build);
            }
            if (!build.ok()) {
                ledger.registerFailure(fingerprint);
            }
        }
        boolean previewOk = previewService.isPreviewRunning(appId);

        String summary;
        if (build.ok()) {
            summary = cached
                    ? "构建结果缓存命中（源码未变化），可以继续调用 app_console 或 app_check 检查页面运行情况"
                    : "构建成功，可以继续调用 app_console 或 app_check 检查页面运行情况（第 " + attempt + " 次验证）";
        } else if (cached) {
            summary = "源码未变化，上次构建仍失败；请先修改源码后再验证（本次未计入修复轮次）";
        } else {
            summary = build.timedOut()
                    ? "构建超时，请检查依赖安装或构建脚本（第 " + attempt + " 次验证）"
                    : "构建失败，请修复错误后重新调用 app_verify（第 " + attempt + " 次验证）";
        }

        Map<String, Object> verifyPayload = new LinkedHashMap<>();
        verifyPayload.put("origin", "tool");
        verifyPayload.put("tool", "app_verify");
        verifyPayload.put("buildOk", build.ok());
        verifyPayload.put("previewOk", previewOk);
        verifyPayload.put("consoleErrors", 0);
        verifyPayload.put("pageErrors", 0);
        verifyPayload.put("cached", cached);
        verifyPayload.put("mode", full ? "full" : "fast");
        verifyPayload.put("summary", summary);
        if (build.output() != null && !build.output().isBlank()) {
            verifyPayload.put("buildOutput", AppSanitizer.sanitizeAndTruncate(build.output(), 1000));
        }
        verifyPayload.put("durationMs", build.durationMs());
        emitVerify(verifyPayload);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", build.ok());
        result.put("buildOk", build.ok());
        result.put("exitCode", build.exitCode());
        result.put("timedOut", build.timedOut());
        result.put("attempt", attempt);
        result.put("typeCheck", full);
        result.put("mode", full ? "full" : "fast");
        result.put("cached", cached);
        result.put("sourceUnchanged", cached);
        result.put("summary", summary);
        result.put("output", AppSanitizer.sanitizeAndTruncate(build.output(), MAX_OUTPUT_CHARS));
        recordTool("app_verify", started);
        return toJson(result);
    }

    @Tool(name = "app_typecheck",
            description = "只运行 TypeScript 增量类型检查（tsc -b），不执行 Vite 打包，速度快，用于内层修改循环；"
                    + "不能替代交付前的完整 app_verify/app_check。同一份源码重复调用返回缓存结果。")
    public String appTypecheck() {
        long started = System.currentTimeMillis();
        int attempt = ledger.nextVerifyAttempt();
        int maxRepairRounds = Math.max(1, properties.getMaxRepairRounds());
        if (ledger.repairFailures() >= maxRepairRounds) {
            recordTool("app_typecheck", started);
            return toJson(blockedPayload(maxRepairRounds));
        }
        String fingerprint = fingerprint();
        BuildResult build = null;
        boolean cached = false;
        if (properties.isToolResultCacheEnabled()) {
            build = ledger.cachedTypecheck(fingerprint);
            cached = build != null;
        }
        if (build == null) {
            build = verificationService.runTypecheck(room);
            ledger.recordTypecheck(fingerprint, build);
            if (!build.ok()) {
                ledger.registerFailure(fingerprint);
            }
        }
        boolean previewOk = previewService.isPreviewRunning(appId);
        String summary = build.ok()
                ? (cached ? "类型检查缓存命中（源码未变化），类型无误" : "类型检查通过")
                : (cached
                        ? "源码未变化，上次类型检查仍失败；请先修改源码后再验证（本次未计入修复轮次）"
                        : "类型检查失败，请修复错误后重新检查");

        Map<String, Object> verifyPayload = new LinkedHashMap<>();
        verifyPayload.put("origin", "tool");
        verifyPayload.put("tool", "app_typecheck");
        verifyPayload.put("buildOk", build.ok());
        verifyPayload.put("previewOk", previewOk);
        verifyPayload.put("consoleErrors", 0);
        verifyPayload.put("pageErrors", 0);
        verifyPayload.put("cached", cached);
        verifyPayload.put("mode", "typecheck");
        verifyPayload.put("summary", summary);
        if (build.output() != null && !build.output().isBlank()) {
            verifyPayload.put("buildOutput", AppSanitizer.sanitizeAndTruncate(build.output(), 1000));
        }
        verifyPayload.put("durationMs", build.durationMs());
        emitVerify(verifyPayload);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", build.ok());
        result.put("exitCode", build.exitCode());
        result.put("timedOut", build.timedOut());
        result.put("attempt", attempt);
        result.put("mode", "typecheck");
        result.put("cached", cached);
        result.put("sourceUnchanged", cached);
        result.put("summary", summary);
        result.put("output", AppSanitizer.sanitizeAndTruncate(build.output(), MAX_OUTPUT_CHARS));
        recordTool("app_typecheck", started);
        return toJson(result);
    }

    // ------------------------------------------------------------------
    // Browser console / screenshot
    // ------------------------------------------------------------------

    @Tool(name = "app_console",
            description = "用无头 Chromium 打开当前应用的预览页面，收集 pageerror、console.error 与失败网络请求摘要，"
                    + "返回 {ok, available, pageErrors, consoleErrors, failedRequests, blockingFailedRequests, title, summary}。"
                    + "wait_ms 控制页面加载后的额外等待毫秒数（默认由平台配置，最大 30000）。")
    public String appConsole(
            @ToolParam(name = "wait_ms",
                    description = "页面加载后额外等待的毫秒数，默认 1500，范围 0-30000",
                    required = false) Integer waitMs) {
        long started = System.currentTimeMillis();
        int wait = clampWaitMs(waitMs);
        String fingerprint = fingerprint();
        ConsoleResult console = null;
        boolean cached = false;
        if (properties.isToolResultCacheEnabled()) {
            console = ledger.cachedConsole(fingerprint, wait);
            cached = console != null;
        }
        if (console == null) {
            console = verificationService.runConsoleCheck(room, wait);
            ledger.recordConsole(fingerprint, wait, console);
        }
        int blocking = console.available() ? verificationService.blockingRequestCount(console) : 0;
        boolean ok = console.available() && console.pageErrors() == 0 && blocking == 0;
        String summary;
        if (!console.available()) {
            summary = "控制台检查不可用："
                    + (console.error() == null ? "浏览器不可用"
                    : AppSanitizer.oneLine(console.error(), 160));
        } else if (console.pageErrors() > 0) {
            summary = "页面出现 " + console.pageErrors() + " 个运行时错误（pageerror），请修复";
        } else if (blocking > 0) {
            summary = "页面存在 " + blocking + " 个阻断性请求失败（应用同源资源 HTTP 4xx/5xx），请修复";
        } else {
            summary = "页面检查通过：无 pageerror，console.error " + console.consoleErrors()
                    + " 条，失败请求 " + console.failedRequests() + " 条"
                    + (cached ? "（缓存命中）" : "");
        }
        Map<String, Object> verifyPayload = new LinkedHashMap<>();
        verifyPayload.put("origin", "tool");
        verifyPayload.put("tool", "app_console");
        verifyPayload.put("available", console.available());
        verifyPayload.put("buildOk", true);
        verifyPayload.put("previewOk", console.available());
        verifyPayload.put("pageErrors", console.pageErrors());
        verifyPayload.put("consoleErrors", console.consoleErrors());
        verifyPayload.put("failedRequests", console.failedRequests());
        verifyPayload.put("blockingFailedRequests", blocking);
        verifyPayload.put("waitMs", wait);
        verifyPayload.put("cached", cached);
        verifyPayload.put("summary", summary);
        verifyPayload.put("durationMs", console.durationMs());
        emitVerify(verifyPayload);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", ok);
        result.put("available", console.available());
        result.put("title", console.title());
        result.put("pageErrors", console.pageErrors());
        result.put("consoleErrors", console.consoleErrors());
        result.put("failedRequests", console.failedRequests());
        result.put("blockingFailedRequests", blocking);
        result.put("waitMs", wait);
        result.put("cached", cached);
        result.put("summary", summary);
        result.put("pageErrorMessages", limitMessages(console.pageErrorMessages()));
        result.put("consoleErrorMessages", limitMessages(console.consoleErrorMessages()));
        result.put("failedRequestDetails", limitMessages(console.failedRequestDetails()));
        if (console.error() != null) {
            result.put("error", AppSanitizer.oneLine(console.error(), 300));
        }
        recordTool("app_console", started);
        return toJson(result);
    }

    @Tool(name = "app_screenshot",
            description = "对当前应用预览页面截图（device: desktop/tablet/mobile），返回截图产物相对路径；"
                    + "支持 full_page 整页截图、scroll_y 向下滚动像素、selector 对指定元素截图。"
                    + "当默认模型支持图片输入时，工具结果会附带压缩后的截图图片用于视觉核对。")
    public ToolResultBlock appScreenshot(
            @ToolParam(name = "device",
                    description = "截图设备：desktop（默认，1280x800）、tablet（768x1024）或 mobile（390x844）",
                    required = false) String device,
            @ToolParam(name = "full_page",
                    description = "是否截整页，默认 false",
                    required = false) Boolean fullPage,
            @ToolParam(name = "scroll_y",
                    description = "截图前向下滚动的像素数（0-20000），默认 0",
                    required = false) Integer scrollY,
            @ToolParam(name = "selector",
                    description = "只截取第一个匹配该 CSS 选择器的元素（最长 200 字符）",
                    required = false) String selector) {
        long started = System.currentTimeMillis();
        String normalized = normalizeDevice(device);
        boolean wholePage = Boolean.TRUE.equals(fullPage);
        int scroll = scrollY == null ? 0 : Math.max(0, Math.min(20000, scrollY));
        String normalizedSelector = selector == null || selector.isBlank() ? null : selector.trim();
        if (normalizedSelector != null && !validSelector(normalizedSelector)) {
            return ToolResultBlock.builder()
                    .state(ToolResultState.ERROR)
                    .output(TextBlock.builder().text(toJson(errorPayload(
                            "selector 非法：长度需在 1-200 字符之间且不能包含控制字符"))).build())
                    .build();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String fingerprint = fingerprint();
            String cacheKey = normalized + "|" + wholePage + "|" + scroll + "|" + normalizedSelector;
            ScreenshotCapture capture = null;
            boolean cached = false;
            if (properties.isToolResultCacheEnabled()) {
                capture = ledger.cachedScreenshot(fingerprint, cacheKey);
                cached = capture != null;
            }
            if (capture == null) {
                capture = normalizedSelector != null || wholePage || scroll > 0
                        ? previewService.captureScreenshot(appId, userId, normalized, wholePage, scroll, normalizedSelector)
                        : previewService.captureScreenshot(appId, userId, normalized);
                ledger.recordScreenshot(fingerprint, cacheKey, capture);
            }
            byte[] png = capture.bytes();
            result.put("ok", true);
            result.put("device", normalized);
            result.put("fullPage", wholePage);
            result.put("scrollY", scroll);
            if (normalizedSelector != null) {
                result.put("selector", normalizedSelector);
            }
            result.put("path", capture.path());
            result.put("cached", cached);
            result.put("imageIncluded", false);
            if (imageInputEnabled && png != null && png.length > 0) {
                AppScreenshotCodec.EncodedImage encoded = AppScreenshotCodec.forModel(
                        png, properties.getScreenshotImageMaxEdge());
                boolean fits = encoded.bytes().length > 0
                        && encoded.bytes().length <= Math.max(1, properties.getScreenshotImageMaxBytes());
                if (fits) {
                    result.put("imageIncluded", true);
                    result.put("mediaType", encoded.mediaType());
                    result.put("summary", "截图成功，图片已随工具结果返回，请直接查看图片内容进行视觉确认：" + capture.path());
                    recordTool("app_screenshot", started);
                    return imageResult(result, List.of(imageBlock(encoded)));
                }
                result.put("summary", "截图成功，但图片过大未随结果返回（超过 "
                        + properties.getScreenshotImageMaxBytes() + " 字节），仅返回截图路径：" + capture.path());
                recordTool("app_screenshot", started);
                return ToolResultBlock.success(toJson(result));
            }
            if (!imageInputEnabled) {
                result.put("summary", "截图成功，但当前默认模型未开启“支持图片输入”，仅返回截图路径：" + capture.path());
            } else {
                result.put("summary", "截图成功，但没有可返回的图片数据，仅返回截图路径：" + capture.path());
            }
            recordTool("app_screenshot", started);
            return ToolResultBlock.success(toJson(result));
        } catch (RuntimeException ex) {
            String message = AppSanitizer.oneLine(ex.getMessage() == null ? "截图失败" : ex.getMessage(), 240);
            result.clear();
            result.put("ok", false);
            result.put("device", normalized);
            result.put("summary", "截图失败：" + message);
            recordTool("app_screenshot", started);
            return ToolResultBlock.builder()
                    .state(ToolResultState.ERROR)
                    .output(TextBlock.builder().text(toJson(result)).build())
                    .build();
        }
    }

    /** Convenience overload retained for tests/callers that only pass a device. */
    public ToolResultBlock appScreenshot(String device) {
        return appScreenshot(device, null, null, null);
    }

    @Tool(name = "app_preview",
            description = "确保/查询/刷新当前应用的预览运行状态，返回 {ok, status, url, port, activeVersionId, summary}。"
                    + "refresh=true 会重启预览容器并等待其恢复健康。")
    public String appPreview(
            @ToolParam(name = "refresh",
                    description = "是否重启并刷新预览容器，默认 false",
                    required = false) Boolean refresh) {
        long started = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        boolean refreshRequested = Boolean.TRUE.equals(refresh);
        try {
            AppPreviewVO preview = refreshRequested
                    ? previewService.refreshPreview(appId, userId, runId)
                    : previewService.ensurePreview(appId, userId, runId);
            result.put("ok", true);
            result.put("status", preview.getStatus());
            result.put("url", preview.getUrl());
            result.put("port", preview.getPort());
            result.put("activeVersionId", preview.getActiveVersionId());
            result.put("refreshed", refreshRequested);
            result.put("summary", refreshRequested
                    ? "预览已刷新并恢复运行：" + preview.getUrl()
                    : "预览运行中：" + preview.getUrl());
        } catch (RuntimeException ex) {
            String message = AppSanitizer.oneLine(ex.getMessage() == null ? "预览不可用" : ex.getMessage(), 240);
            result.put("ok", false);
            result.put("status", "ERROR");
            result.put("summary", "预览不可用：" + message);
            result.put("error", message);
        }
        recordTool("app_preview", started);
        return toJson(result);
    }

    // ------------------------------------------------------------------
    // Combined check and interaction verification
    // ------------------------------------------------------------------

    @Tool(name = "app_check",
            description = "一次调用完成完整构建 + 无头 Chromium 控制台检查 + 一个或多个设备截图（同一浏览器会话），"
                    + "返回 {ok, buildOk, buildCached, pageErrors, consoleErrors, failedRequests, blockingFailedRequests, "
                    + "title, screenshots, summary}，视觉模型开启时附带截图图片。默认推荐用本工具做完整自验证；"
                    + "源码未变且已有完整构建结果时会复用构建。")
    public ToolResultBlock appCheck(
            @ToolParam(name = "devices",
                    description = "逗号分隔的截图设备，如 desktop、desktop,mobile；可选 desktop/tablet/mobile，默认 desktop",
                    required = false) String devices,
            @ToolParam(name = "wait_ms",
                    description = "页面加载后额外等待的毫秒数，默认 1500，范围 0-30000",
                    required = false) Integer waitMs,
            @ToolParam(name = "full_page",
                    description = "是否整页截图，默认 false",
                    required = false) Boolean fullPage) {
        long started = System.currentTimeMillis();
        int attempt = ledger.nextVerifyAttempt();
        int maxRepairRounds = Math.max(1, properties.getMaxRepairRounds());
        if (ledger.repairFailures() >= maxRepairRounds) {
            recordTool("app_check", started);
            return ToolResultBlock.success(toJson(blockedPayload(maxRepairRounds)));
        }
        String fingerprint = fingerprint();
        try {
            BuildResult build = null;
            boolean buildCached = false;
            if (properties.isToolResultCacheEnabled()) {
                build = ledger.cachedFullBuild(fingerprint);
                buildCached = build != null;
            }
            if (build == null) {
                build = verificationService.runBuild(room);
                ledger.recordFullBuild(fingerprint, build);
                if (!build.ok()) {
                    ledger.registerFailure(fingerprint);
                }
            }
            if (!build.ok()) {
                Map<String, Object> verifyPayload = new LinkedHashMap<>();
                verifyPayload.put("origin", "tool");
                verifyPayload.put("tool", "app_check");
                verifyPayload.put("buildOk", false);
                verifyPayload.put("previewOk", false);
                verifyPayload.put("pageErrors", 0);
                verifyPayload.put("consoleErrors", 0);
                verifyPayload.put("cached", buildCached);
                verifyPayload.put("summary", build.timedOut()
                        ? "构建超时，请检查依赖安装或构建脚本"
                        : "构建失败，请查看输出并修复");
                verifyPayload.put("durationMs", build.durationMs());
                emitVerify(verifyPayload);

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("ok", false);
                result.put("buildOk", false);
                result.put("buildCached", buildCached);
                result.put("exitCode", build.exitCode());
                result.put("timedOut", build.timedOut());
                result.put("attempt", attempt);
                result.put("summary", buildCached
                        ? "源码未变化，上次完整构建仍失败；请先修改源码后再检查（本次未计入修复轮次）"
                        : "完整构建失败，请修复后重新调用 app_check");
                result.put("output", AppSanitizer.sanitizeAndTruncate(build.output(), MAX_OUTPUT_CHARS));
                recordTool("app_check", started);
                return ToolResultBlock.success(toJson(result));
            }
            int wait = clampWaitMs(waitMs);
            boolean wholePage = Boolean.TRUE.equals(fullPage);
            List<String> deviceList = parseDevices(devices);
            PreviewCheckResult check = previewService.combinedCheck(
                    appId, userId, deviceList, wholePage, wait);
            ConsoleResult console = check.console();
            if (console.available()) {
                ledger.recordConsole(fingerprint, wait, console);
            }
            if (!check.screenshots().isEmpty()) {
                ledger.recordScreenshot(fingerprint, "app_check|" + deviceList + "|" + wholePage,
                        check.screenshots().get(0));
            }
            int blocking = console.available() ? verificationService.blockingRequestCount(console) : 0;
            boolean ok = console.available() && console.pageErrors() == 0 && blocking == 0 && check.ok();
            String summary;
            if (!console.available()) {
                summary = "页面检查不可用："
                        + (console.error() == null ? "浏览器不可用" : AppSanitizer.oneLine(console.error(), 160));
            } else if (console.pageErrors() > 0) {
                summary = "页面出现 " + console.pageErrors() + " 个运行时错误（pageerror），请修复";
            } else if (blocking > 0) {
                summary = "页面存在 " + blocking + " 个阻断性请求失败（应用同源资源 HTTP 4xx/5xx），请修复";
            } else if (!check.ok()) {
                summary = "页面可以加载，但部分设备截图失败；请重试或单独调用 app_screenshot 排查";
            } else {
                summary = "检查通过：构建成功、页面无 pageerror、截图 " + check.screenshots().size() + " 张";
            }
            Map<String, Object> verifyPayload = new LinkedHashMap<>();
            verifyPayload.put("origin", "tool");
            verifyPayload.put("tool", "app_check");
            verifyPayload.put("buildOk", true);
            verifyPayload.put("previewOk", console.available());
            verifyPayload.put("consoleAvailable", console.available());
            verifyPayload.put("pageErrors", console.pageErrors());
            verifyPayload.put("consoleErrors", console.consoleErrors());
            verifyPayload.put("failedRequests", console.failedRequests());
            verifyPayload.put("blockingFailedRequests", blocking);
            verifyPayload.put("cached", buildCached);
            verifyPayload.put("waitMs", wait);
            verifyPayload.put("screenshotCount", check.screenshots().size());
            verifyPayload.put("summary", summary);
            verifyPayload.put("durationMs", System.currentTimeMillis() - started);
            emitVerify(verifyPayload);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", ok);
            result.put("buildOk", true);
            result.put("buildCached", buildCached);
            result.put("attempt", attempt);
            result.put("consoleAvailable", console.available());
            result.put("title", console.title());
            result.put("pageErrors", console.pageErrors());
            result.put("consoleErrors", console.consoleErrors());
            result.put("failedRequests", console.failedRequests());
            result.put("blockingFailedRequests", blocking);
            result.put("waitMs", wait);
            result.put("fullPage", wholePage);
            result.put("summary", summary);
            result.put("pageErrorMessages", limitMessages(console.pageErrorMessages()));
            result.put("consoleErrorMessages", limitMessages(console.consoleErrorMessages()));
            result.put("failedRequestDetails", limitMessages(console.failedRequestDetails()));
            if (console.error() != null) {
                result.put("error", AppSanitizer.oneLine(console.error(), 300));
            }
            List<ImageBlock> images = new ArrayList<>();
            List<Map<String, Object>> shotMeta = new ArrayList<>();
            for (ScreenshotCapture capture : check.screenshots()) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("path", capture.path());
                meta.put("imageIncluded", false);
                appendModelImage(resultMetaForImage(meta), capture.bytes(), images);
                shotMeta.add(meta);
            }
            result.put("screenshots", shotMeta);
            recordTool("app_check", started);
            return imageResult(result, images);
        } catch (RuntimeException ex) {
            String message = AppSanitizer.oneLine(ex.getMessage() == null ? "检查失败" : ex.getMessage(), 240);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", false);
            result.put("summary", "应用检查失败：" + message);
            recordTool("app_check", started);
            return ToolResultBlock.builder()
                    .state(ToolResultState.ERROR)
                    .output(TextBlock.builder().text(toJson(result)).build())
                    .build();
        }
    }

    @Tool(name = "app_interact",
            description = "在当前应用预览中执行有界交互验证并截图。steps 为 JSON 数组（最多 20 步），"
                    + "支持动作：click、fill、type、press、wait_for、expect_text、expect_visible、expect_value、"
                    + "expect_storage、screenshot、reload、wait。目标可用 selector、text、test_id 或 role(+name) 指定。"
                    + "返回 {ok, steps, pageErrors, consoleErrors, failedRequests, screenshots, summary}；"
                    + "用于验证游戏操作、待办增删、表单提交、刷新后 localStorage 恢复等交互。")
    public ToolResultBlock appInteract(
            @ToolParam(name = "steps",
                    description = "JSON 数组，例如 [{\"action\":\"click\",\"text\":\"添加\"},{\"action\":\"expect_text\",\"text\":\"新任务\"}]",
                    required = true) String steps,
            @ToolParam(name = "screenshot",
                    description = "是否在步骤结束后自动截一张最终截图，默认 true",
                    required = false) Boolean screenshot) {
        long started = System.currentTimeMillis();
        try {
            if (steps == null || steps.isBlank() || steps.length() > MAX_INTERACT_PLAN_CHARS) {
                return interactionError("steps 必须是非空 JSON 数组且长度不超过 " + MAX_INTERACT_PLAN_CHARS + " 字符", started);
            }
            JsonNode stepsNode = objectMapper.readTree(steps);
            if (stepsNode == null || !stepsNode.isArray()) {
                return interactionError("steps 必须是 JSON 数组", started);
            }
            if (stepsNode.size() == 0 || stepsNode.size() > MAX_INTERACT_STEPS) {
                return interactionError("steps 步数必须在 1-" + MAX_INTERACT_STEPS + " 之间", started);
            }
            for (JsonNode step : stepsNode) {
                if (!step.isObject() || step.path("action").asText("").isBlank()) {
                    return interactionError("每个步骤必须是包含 action 的 JSON 对象", started);
                }
            }
            Map<String, Object> plan = new LinkedHashMap<>();
            plan.put("steps", stepsNode);
            plan.put("screenshot", screenshot == null || screenshot);
            plan.put("full_page", false);
            String planJson = objectMapper.writeValueAsString(plan);
            String fingerprint = fingerprint();
            InteractionResult outcome = previewService.interact(appId, userId, planJson);
            if (outcome.ok()) {
                ledger.recordInteraction(fingerprint);
            }
            String summary;
            if (!outcome.available()) {
                summary = "交互验证不可用：" + (outcome.error() == null
                        ? (outcome.console() == null ? "浏览器不可用"
                        : AppSanitizer.oneLine(outcome.console().error(), 160))
                        : AppSanitizer.oneLine(outcome.error(), 160));
            } else if (outcome.ok()) {
                summary = "交互验证通过：" + outcome.steps().size() + " 步全部成功";
            } else {
                long failed = outcome.steps().stream().filter(step -> !Boolean.TRUE.equals(step.get("ok"))).count();
                summary = failed > 0
                        ? "交互验证失败：有 " + failed + " 步未通过，请查看 steps 与 pageErrors 后修复"
                        : "交互验证失败：" + (outcome.error() == null ? "页面存在运行时错误或断言未通过"
                        : AppSanitizer.oneLine(outcome.error(), 160));
            }
            ConsoleResult console = outcome.console();
            Map<String, Object> verifyPayload = new LinkedHashMap<>();
            verifyPayload.put("origin", "tool");
            verifyPayload.put("tool", "app_interact");
            verifyPayload.put("buildOk", true);
            verifyPayload.put("previewOk", outcome.available());
            verifyPayload.put("consoleAvailable", console != null && console.available());
            verifyPayload.put("pageErrors", console == null ? 0 : console.pageErrors());
            verifyPayload.put("consoleErrors", console == null ? 0 : console.consoleErrors());
            verifyPayload.put("failedRequests", console == null ? 0 : console.failedRequests());
            verifyPayload.put("summary", summary);
            verifyPayload.put("durationMs", outcome.durationMs());
            emitVerify(verifyPayload);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", outcome.ok());
            result.put("available", outcome.available());
            result.put("title", console == null ? null : console.title());
            result.put("pageErrors", console == null ? 0 : console.pageErrors());
            result.put("consoleErrors", console == null ? 0 : console.consoleErrors());
            result.put("failedRequests", console == null ? 0 : console.failedRequests());
            result.put("summary", summary);
            result.put("steps", limitSteps(outcome.steps()));
            if (console != null) {
                result.put("pageErrorMessages", limitMessages(console.pageErrorMessages()));
                result.put("consoleErrorMessages", limitMessages(console.consoleErrorMessages()));
                result.put("failedRequestDetails", limitMessages(console.failedRequestDetails()));
            }
            if (outcome.error() != null) {
                result.put("error", AppSanitizer.oneLine(outcome.error(), 300));
            }
            List<ImageBlock> images = new ArrayList<>();
            List<Map<String, Object>> shotMeta = new ArrayList<>();
            for (ScreenshotCapture capture : outcome.screenshots()) {
                Map<String, Object> meta = new LinkedHashMap<>();
                meta.put("path", capture.path());
                meta.put("imageIncluded", false);
                appendModelImage(meta, capture.bytes(), images);
                shotMeta.add(meta);
            }
            result.put("screenshots", shotMeta);
            recordTool("app_interact", started);
            return imageResult(result, images);
        } catch (JsonProcessingException ex) {
            recordTool("app_interact", started);
            return interactionError("steps 不是合法 JSON：" + AppSanitizer.oneLine(ex.getOriginalMessage(), 160), started);
        } catch (RuntimeException ex) {
            String message = AppSanitizer.oneLine(ex.getMessage() == null ? "交互验证失败" : ex.getMessage(), 240);
            recordTool("app_interact", started);
            return interactionError(message, started);
        }
    }

    // ------------------------------------------------------------------
    // Diagnostics / helpers
    // ------------------------------------------------------------------

    /** Number of app_verify/app_check attempts in this run (exposed for tests/diagnostics). */
    public int verifyAttempts() {
        return ledger.verifyAttempts();
    }

    /** Distinct-source build failures counted against the repair budget in this run. */
    public int verifyFailures() {
        return ledger.repairFailures();
    }

    private String fingerprint() {
        try {
            return verificationService.sourceFingerprint(room);
        } catch (RuntimeException ex) {
            log.warn("Failed to compute source fingerprint. appId={}", appId, ex);
            return null;
        }
    }

    private int clampWaitMs(Integer waitMs) {
        int max = Math.max(0, properties.getConsoleWaitMaxMs());
        int value = waitMs == null ? properties.getConsoleWaitDefaultMs() : waitMs;
        return Math.max(0, Math.min(max, value));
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

    private List<String> parseDevices(String devices) {
        Set<String> normalized = new LinkedHashSet<>();
        if (devices != null) {
            for (String part : devices.split(",")) {
                if (part != null && !part.isBlank()) {
                    normalized.add(normalizeDevice(part.trim()));
                }
            }
        }
        if (normalized.isEmpty()) {
            normalized.add("desktop");
        }
        return new ArrayList<>(normalized);
    }

    private boolean validSelector(String selector) {
        if (selector.length() > MAX_SELECTOR_CHARS) {
            return false;
        }
        for (int i = 0; i < selector.length(); i++) {
            if (Character.isISOControl(selector.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private Map<String, Object> blockedPayload(int maxRepairRounds) {
        Map<String, Object> blocked = new LinkedHashMap<>();
        blocked.put("ok", false);
        blocked.put("blocked", true);
        blocked.put("repairRoundsExceeded", true);
        blocked.put("summary", "已达到最大自动修复轮次（" + maxRepairRounds
                + "），请停止修改并在回复中如实说明当前问题，平台将执行最终验证");
        return blocked;
    }

    private Map<String, Object> errorPayload(String summary) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", false);
        payload.put("summary", summary);
        return payload;
    }

    private ToolResultBlock interactionError(String message, long started) {
        recordTool("app_interact", started);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", false);
        result.put("available", false);
        result.put("summary", message);
        result.put("error", message);
        return ToolResultBlock.builder()
                .state(ToolResultState.ERROR)
                .output(TextBlock.builder().text(toJson(result)).build())
                .build();
    }

    private void recordTool(String toolName, long started) {
        ledger.recordToolCall(toolName, System.currentTimeMillis() - started);
    }

    private ImageBlock imageBlock(AppScreenshotCodec.EncodedImage encoded) {
        return ImageBlock.builder()
                .source(Base64Source.builder()
                        .mediaType(encoded.mediaType())
                        .data(Base64.getEncoder().encodeToString(encoded.bytes()))
                        .build())
                .build();
    }

    /**
     * Encodes a screenshot for the model and fills the metadata map with imageIncluded/mediaType.
     * Adds no image block when vision is disabled or the encoded bytes exceed the configured cap.
     */
    private void appendModelImage(Map<String, Object> meta, byte[] originalPng, List<ImageBlock> images) {
        if (!imageInputEnabled || originalPng == null || originalPng.length == 0) {
            meta.put("imageIncluded", false);
            if (!imageInputEnabled) {
                meta.put("note", "当前默认模型未开启“支持图片输入”，仅返回截图路径");
            }
            return;
        }
        AppScreenshotCodec.EncodedImage encoded = AppScreenshotCodec.forModel(
                originalPng, properties.getScreenshotImageMaxEdge());
        int maxBytes = Math.max(1, properties.getScreenshotImageMaxBytes());
        if (encoded.bytes().length == 0 || encoded.bytes().length > maxBytes) {
            meta.put("imageIncluded", false);
            meta.put("note", "图片过大未随结果返回（超过 " + maxBytes + " 字节），仅返回截图路径");
            return;
        }
        meta.put("imageIncluded", true);
        meta.put("mediaType", encoded.mediaType());
        images.add(imageBlock(encoded));
    }

    /** Small indirection that keeps the metadata map mutation explicit at call sites. */
    private static Map<String, Object> resultMetaForImage(Map<String, Object> meta) {
        return meta;
    }

    private ToolResultBlock imageResult(Map<String, Object> result, List<ImageBlock> images) {
        List<ContentBlock> output = new ArrayList<>();
        output.add(TextBlock.builder().text(toJson(result)).build());
        output.addAll(images);
        return ToolResultBlock.builder()
                .state(ToolResultState.SUCCESS)
                .output(output)
                .build();
    }

    private void emitVerify(Map<String, Object> payload) {
        try {
            eventService.append(appId, runId, AppEventType.VERIFY_RESULT, agentId, agentName, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit verify_result event. appId={}, runId={}", appId, runId, ex);
        }
    }

    private List<String> limitMessages(List<String> values) {
        if (values == null) {
            return new ArrayList<>();
        }
        return values.stream().limit(10)
                .map(value -> AppSanitizer.sanitizeAndTruncate(value, 300))
                .toList();
    }

    private List<Map<String, Object>> limitSteps(List<Map<String, Object>> steps) {
        if (steps == null) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> limited = new ArrayList<>();
        for (Map<String, Object> step : steps.stream().limit(MAX_INTERACT_STEPS + 1).toList()) {
            Map<String, Object> copy = new LinkedHashMap<>();
            copy.put("index", step.get("index"));
            copy.put("action", step.get("action"));
            copy.put("ok", step.get("ok"));
            if (step.get("error") != null) {
                copy.put("error", AppSanitizer.sanitizeAndTruncate(
                        String.valueOf(step.get("error")), 300));
            }
            limited.add(copy);
        }
        return limited;
    }

    private String toJson(Map<String, Object> value) {
        try {
            String json = objectMapper.writeValueAsString(value);
            if (json.length() > MAX_RESULT_CHARS) {
                Map<String, Object> trimmed = new LinkedHashMap<>();
                trimmed.put("ok", value.get("ok"));
                trimmed.put("truncated", true);
                trimmed.put("summary", AppSanitizer.oneLine(String.valueOf(value.get("summary")), 500));
                return objectMapper.writeValueAsString(trimmed);
            }
            return json;
        } catch (JsonProcessingException ex) {
            return "{\"ok\":false,\"summary\":\"tool result serialization failed\"}";
        }
    }
}
