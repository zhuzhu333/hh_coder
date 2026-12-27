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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.ScreenshotCapture;
import com.hh.ai.app.service.AppEventService;
import com.hh.ai.app.service.AppPreviewService;
import com.hh.ai.app.service.AppVerificationService;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import io.agentscope.core.message.Base64Source;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Platform tools exposed to the built-in app builder agent for the current run only.
 *
 * <p>The tool instance is bound to a single application/run/user; none of the methods accept
 * an app id or a host path, so a prompt-injected or confused model cannot reach another
 * application's files or arbitrary host locations. Results are sanitized and bounded before
 * they are returned to the model or persisted into run events.
 */
@Slf4j
public class AppTools {

    private static final int MAX_RESULT_CHARS = 4500;
    private static final int MAX_OUTPUT_CHARS = 1400;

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
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicInteger verifyFailures = new AtomicInteger();
    private final AtomicInteger verifyAttempts = new AtomicInteger();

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
    }

    @Tool(name = "app_verify",
            description = "在真实应用运行时容器中同步依赖并执行生产构建（含 TypeScript 类型检查），"
                    + "返回结构化结果 {ok, buildOk, exitCode, summary, output}。每次修改源码后必须调用。")
    public String appVerify(
            @ToolParam(name = "type_check",
                    description = "是否执行 TypeScript 类型检查，默认 true（构建脚本已包含）",
                    required = false) Boolean typeCheck) {
        int attempt = verifyAttempts.incrementAndGet();
        int maxRepairRounds = Math.max(1, properties.getMaxRepairRounds());
        if (verifyFailures.get() >= maxRepairRounds) {
            Map<String, Object> blocked = new LinkedHashMap<>();
            blocked.put("ok", false);
            blocked.put("blocked", true);
            blocked.put("repairRoundsExceeded", true);
            blocked.put("summary", "已达到最大自动修复轮次（" + maxRepairRounds
                    + "），请停止修改并在回复中如实说明当前问题，平台将执行最终验证");
            return toJson(blocked);
        }
        BuildResult build = verificationService.runBuild(room);
        boolean previewOk = previewService.isPreviewRunning(appId);
        Map<String, Object> verifyPayload = new LinkedHashMap<>();
        verifyPayload.put("origin", "tool");
        verifyPayload.put("tool", "app_verify");
        verifyPayload.put("buildOk", build.ok());
        verifyPayload.put("previewOk", previewOk);
        verifyPayload.put("consoleErrors", 0);
        verifyPayload.put("pageErrors", 0);
        verifyPayload.put("summary", build.ok()
                ? "构建成功（第 " + attempt + " 次验证）"
                : "构建失败，请根据输出修复（第 " + attempt + " 次验证）");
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
        result.put("typeCheck", typeCheck == null || typeCheck);
        result.put("summary", build.ok()
                ? "构建成功，可以继续调用 app_console 检查页面运行情况"
                : (build.timedOut() ? "构建超时，请检查依赖安装或构建脚本" : "构建失败，请修复错误后重新调用 app_verify"));
        result.put("output", AppSanitizer.sanitizeAndTruncate(build.output(), MAX_OUTPUT_CHARS));
        if (!build.ok()) {
            verifyFailures.incrementAndGet();
        }
        return toJson(result);
    }

    @Tool(name = "app_console",
            description = "用无头 Chromium 打开当前应用的预览页面，收集 pageerror、console.error 与失败网络请求摘要，"
                    + "返回 {ok, available, pageErrors, consoleErrors, failedRequests, title, summary}。")
    public String appConsole(
            @ToolParam(name = "wait_ms",
                    description = "页面加载后额外等待的毫秒数，默认 1500",
                    required = false) Integer waitMs) {
        ConsoleResult console = verificationService.runConsoleCheck(room);
        boolean ok = console.available() && console.pageErrors() == 0 && console.error() == null;
        String summary;
        if (!console.available()) {
            summary = "控制台检查不可用："
                    + (console.error() == null ? "浏览器不可用"
                    : AppSanitizer.oneLine(console.error(), 160));
        } else if (console.pageErrors() > 0) {
            summary = "页面出现 " + console.pageErrors() + " 个运行时错误（pageerror），请修复";
        } else {
            summary = "页面检查通过：无 pageerror，console.error " + console.consoleErrors()
                    + " 条，失败请求 " + console.failedRequests() + " 条";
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
        result.put("summary", summary);
        result.put("pageErrorMessages", limitMessages(console.pageErrorMessages()));
        result.put("consoleErrorMessages", limitMessages(console.consoleErrorMessages()));
        result.put("failedRequestDetails", limitMessages(console.failedRequestDetails()));
        if (console.error() != null) {
            result.put("error", AppSanitizer.oneLine(console.error(), 300));
        }
        return toJson(result);
    }

    @Tool(name = "app_screenshot",
            description = "对当前应用预览页面截图（desktop 或 mobile），返回截图产物相对路径；"
                    + "当默认模型支持图片输入时，工具结果会直接附带 PNG 截图图片，用于核对首屏布局、留白与字体观感。")
    public ToolResultBlock appScreenshot(
            @ToolParam(name = "device",
                    description = "截图设备：desktop（默认）或 mobile",
                    required = false) String device) {
        String normalized = "mobile".equalsIgnoreCase(device) ? "mobile" : "desktop";
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            ScreenshotCapture capture = previewService.captureScreenshot(appId, userId, normalized);
            byte[] png = capture.bytes();
            boolean imageIncluded = imageInputEnabled && png != null && png.length > 0
                    && png.length <= Math.max(1, properties.getScreenshotImageMaxBytes());
            result.put("ok", true);
            result.put("device", normalized);
            result.put("path", capture.path());
            result.put("imageIncluded", imageIncluded);
            if (imageIncluded) {
                result.put("summary", "截图成功，图片已随工具结果返回，请直接查看图片内容进行视觉确认：" + capture.path());
                ImageBlock image = ImageBlock.builder()
                        .source(Base64Source.builder()
                                .mediaType("image/png")
                                .data(Base64.getEncoder().encodeToString(png))
                                .build())
                        .build();
                return ToolResultBlock.builder()
                        .state(ToolResultState.SUCCESS)
                        .output(List.of(TextBlock.builder().text(toJson(result)).build(), image))
                        .build();
            }
            if (!imageInputEnabled) {
                result.put("summary", "截图成功，但当前默认模型未开启“支持图片输入”，仅返回截图路径：" + capture.path());
            } else {
                result.put("summary", "截图成功，但图片过大未随结果返回（超过 "
                        + properties.getScreenshotImageMaxBytes() + " 字节），仅返回截图路径：" + capture.path());
            }
            return ToolResultBlock.success(toJson(result));
        } catch (RuntimeException ex) {
            String message = AppSanitizer.oneLine(ex.getMessage() == null ? "截图失败" : ex.getMessage(), 240);
            result.clear();
            result.put("ok", false);
            result.put("device", normalized);
            result.put("summary", "截图失败：" + message);
            return ToolResultBlock.builder()
                    .state(ToolResultState.ERROR)
                    .output(TextBlock.builder().text(toJson(result)).build())
                    .build();
        }
    }

    @Tool(name = "app_preview",
            description = "确保/查询/刷新当前应用的预览运行状态，返回 {ok, status, url, port, activeVersionId, summary}。")
    public String appPreview(
            @ToolParam(name = "refresh",
                    description = "是否强制刷新预览，默认 false",
                    required = false) Boolean refresh) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            AppPreviewVO preview = previewService.ensurePreview(appId, userId, runId);
            result.put("ok", true);
            result.put("status", preview.getStatus());
            result.put("url", preview.getUrl());
            result.put("port", preview.getPort());
            result.put("activeVersionId", preview.getActiveVersionId());
            result.put("refreshed", Boolean.TRUE.equals(refresh));
            result.put("summary", "预览运行中：" + preview.getUrl());
        } catch (RuntimeException ex) {
            String message = AppSanitizer.oneLine(ex.getMessage() == null ? "预览不可用" : ex.getMessage(), 240);
            result.put("ok", false);
            result.put("status", "ERROR");
            result.put("summary", "预览不可用：" + message);
            result.put("error", message);
        }
        return toJson(result);
    }

    /** Number of app_verify calls attempted in this run (exposed for tests/diagnostics). */
    public int verifyAttempts() {
        return verifyAttempts.get();
    }

    /** Number of failed app_verify calls in this run. */
    public int verifyFailures() {
        return verifyFailures.get();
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
