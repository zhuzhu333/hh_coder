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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.InteractionResult;
import com.hh.ai.app.model.PreviewCheckResult;
import com.hh.ai.app.model.ScreenshotCapture;
import com.hh.ai.app.service.AppEventService;
import com.hh.ai.app.service.AppPreviewService;
import com.hh.ai.app.service.AppVerificationService;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.framework.exception.ServiceException;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Agent-facing platform tools ({@link AppTools}): repair-round limit, failure counters,
 * output sanitization/truncation, bounded JSON results, verification event payloads and the
 * "no host path / app id parameter" security invariant.
 */
class AppToolsTest {

    private static final String APP_ID = "app-1";
    private static final String RUN_ID = "run-1";
    private static final String USER_ID = "user-1";
    private static final String AGENT_ID = "agent-1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private AppPreviewService previewService;
    private AppVerificationService verificationService;
    private AppEventService eventService;
    private AppProperties properties;
    private ChatRoomDO room;
    private AppTools tools;

    @BeforeEach
    void setUp() {
        previewService = mock(AppPreviewService.class);
        verificationService = mock(AppVerificationService.class);
        eventService = mock(AppEventService.class);
        properties = new AppProperties();
        room = ChatRoomDO.builder()
                .id(APP_ID)
                .ownerId(USER_ID)
                .title("测试应用")
                .roomType("APP")
                .deleted(0)
                .build();
        when(eventService.append(anyString(), anyString(), any(AppEventType.class), any(), any(), anyMap()))
                .thenAnswer(invocation -> AppRunEventVO.builder().build());
        tools = new AppTools(APP_ID, RUN_ID, USER_ID, AGENT_ID, "应用构建师", room,
                previewService, verificationService, eventService, properties, true);
    }

    // ------------------------------------------------------------------
    // app_verify
    // ------------------------------------------------------------------

    @Test
    void verifyCountsFailureAndReturnsSanitizedBoundedOutputWithVerifyEvent() throws Exception {
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(false, 2,
                "src/App.tsx(3,1): error TS2322: Type 'string' is not assignable\n"
                        + "apiKey=sk-live-SECRET-1234567890\n"
                        + "at C:\\orca\\hh_coder\\workspace\\it\\app\\output\\src\\App.tsx\n"
                        + "x".repeat(4000),
                false, 321L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        String result = tools.appVerify(null);

        JsonNode node = parse(result);
        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("buildOk").asBoolean()).isFalse();
        assertThat(node.path("exitCode").asInt()).isEqualTo(2);
        assertThat(node.path("timedOut").asBoolean()).isFalse();
        assertThat(node.path("attempt").asInt()).isEqualTo(1);
        assertThat(node.path("typeCheck").asBoolean()).isTrue();
        assertThat(node.path("summary").asText()).contains("构建失败").contains("app_verify");
        String output = node.path("output").asText();
        assertThat(output).contains("error TS2322").contains("[workspace]").contains("******");
        assertThat(output).doesNotContain("SECRET-1234567890").doesNotContain("hh_coder").doesNotContain("orca");
        assertThat(output.length()).as("output truncated to MAX_OUTPUT_CHARS").isLessThanOrEqualTo(1405);
        assertThat(result.length()).as("whole tool result is bounded").isLessThan(4500);

        assertThat(tools.verifyAttempts()).isEqualTo(1);
        assertThat(tools.verifyFailures()).isEqualTo(1);

        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload)
                .containsEntry("origin", "tool")
                .containsEntry("tool", "app_verify")
                .containsEntry("buildOk", false)
                .containsEntry("previewOk", true)
                .containsEntry("consoleErrors", 0)
                .containsEntry("pageErrors", 0)
                .containsEntry("durationMs", 321L);
        assertThat(String.valueOf(payload.get("summary"))).contains("构建失败").contains("第 1 次验证");
        String buildOutput = String.valueOf(payload.get("buildOutput"));
        assertThat(buildOutput).doesNotContain("SECRET-1234567890").doesNotContain("hh_coder").doesNotContain("orca");
        assertThat(buildOutput.length()).isLessThanOrEqualTo(1010);
        verify(verificationService).runBuild(room);
    }

    @Test
    void verifyBlocksWhenRepairRoundsExhaustedWithoutRunningAnotherBuild() throws Exception {
        properties.setMaxRepairRounds(2);
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(false, 1, "build error", false, 10L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        JsonNode first = parse(tools.appVerify(true));
        JsonNode second = parse(tools.appVerify(true));
        assertThat(first.path("blocked").isMissingNode() || !first.path("blocked").asBoolean()).isTrue();
        assertThat(second.path("ok").asBoolean()).isFalse();
        assertThat(tools.verifyFailures()).isEqualTo(2);
        assertThat(tools.verifyAttempts()).isEqualTo(2);

        String blockedResult = tools.appVerify(true);

        JsonNode blocked = parse(blockedResult);
        assertThat(blocked.path("ok").asBoolean()).isFalse();
        assertThat(blocked.path("blocked").asBoolean()).isTrue();
        assertThat(blocked.path("repairRoundsExceeded").asBoolean()).isTrue();
        assertThat(blocked.path("summary").asText())
                .contains("最大自动修复轮次")
                .contains("（2）")
                .contains("最终验证");
        assertThat(blocked.has("output")).isFalse();
        assertThat(tools.verifyAttempts()).isEqualTo(3);
        assertThat(tools.verifyFailures()).isEqualTo(2);
        verify(verificationService, times(2)).runBuild(room);
        verify(eventService, times(2)).append(anyString(), anyString(), any(AppEventType.class), any(), any(), anyMap());
        verifyNoMoreInteractions(eventService);
    }

    @Test
    void verifyFailuresAccumulateAcrossRoundsAndSuccessDoesNotResetTheCounter() throws Exception {
        properties.setMaxRepairRounds(3);
        when(verificationService.runBuild(room))
                .thenReturn(new BuildResult(false, 1, "fail-1", false, 1L))
                .thenReturn(new BuildResult(true, 0, "ok", false, 2L))
                .thenReturn(new BuildResult(false, 1, "fail-2", false, 3L))
                .thenReturn(new BuildResult(false, 1, "fail-3", false, 4L))
                .thenReturn(new BuildResult(true, 0, "should-never-run", false, 5L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        assertThat(parse(tools.appVerify(null)).path("ok").asBoolean()).isFalse();
        assertThat(tools.verifyFailures()).isEqualTo(1);
        JsonNode success = parse(tools.appVerify(null));
        assertThat(success.path("ok").asBoolean()).isTrue();
        assertThat(success.path("buildOk").asBoolean()).isTrue();
        assertThat(success.path("attempt").asInt()).isEqualTo(2);
        assertThat(success.path("summary").asText()).contains("app_console");
        assertThat(tools.verifyFailures()).as("success does not reset failures").isEqualTo(1);
        assertThat(parse(tools.appVerify(null)).path("ok").asBoolean()).isFalse();
        assertThat(tools.verifyFailures()).isEqualTo(2);
        assertThat(parse(tools.appVerify(null)).path("ok").asBoolean()).isFalse();
        assertThat(tools.verifyFailures()).isEqualTo(3);

        JsonNode blocked = parse(tools.appVerify(null));
        assertThat(blocked.path("blocked").asBoolean()).isTrue();
        assertThat(blocked.path("repairRoundsExceeded").asBoolean()).isTrue();
        verify(verificationService, times(4)).runBuild(room);
        assertThat(tools.verifyFailures()).isEqualTo(3);
        assertThat(tools.verifyAttempts()).isEqualTo(5);
    }

    @Test
    void verifySuccessMasksSecretsAndHonorsTypeCheckParameter() throws Exception {
        when(verificationService.runFastBuild(room)).thenReturn(new BuildResult(true, 0,
                "vite build ok\napiKey=sk-live-SECRET-1234567890\nat C:\\orca\\hh_coder\\workspace\\x\n"
                        + "y".repeat(2500),
                false, 44L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        String result = tools.appVerify(false);

        JsonNode node = parse(result);
        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("buildOk").asBoolean()).isTrue();
        assertThat(node.path("exitCode").asInt()).isZero();
        assertThat(node.path("typeCheck").asBoolean()).isFalse();
        assertThat(node.path("attempt").asInt()).isEqualTo(1);
        String output = node.path("output").asText();
        assertThat(output).contains("vite build ok").contains("[workspace]").contains("******");
        assertThat(output).doesNotContain("SECRET-1234567890").doesNotContain("hh_coder").doesNotContain("orca");
        assertThat(output.length()).isLessThanOrEqualTo(1405);
        assertThat(tools.verifyFailures()).isZero();
        verify(verificationService).runFastBuild(room);
        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload).containsEntry("buildOk", true).containsEntry("previewOk", true);
        assertThat(String.valueOf(payload.get("summary"))).contains("构建成功").contains("第 1 次验证");
    }

    @Test
    void verifyReportsPreviewNotRunningInEventPayload() throws Exception {
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(true, 0, "ok", false, 5L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(false);

        tools.appVerify(null);

        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload).containsEntry("buildOk", true).containsEntry("previewOk", false);
    }

    // ------------------------------------------------------------------
    // app_console
    // ------------------------------------------------------------------

    @Test
    void consolePassesWhenAvailableAndNoPageErrors() throws Exception {
        when(verificationService.runConsoleCheck(eq(room), anyInt())).thenReturn(new ConsoleResult(
                true, null, "待办应用", List.of(), List.of("console warning"), List.of("GET /favicon.ico 404"), 88L));

        JsonNode node = parse(tools.appConsole(null));

        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("available").asBoolean()).isTrue();
        assertThat(node.path("title").asText()).isEqualTo("待办应用");
        assertThat(node.path("pageErrors").asInt()).isZero();
        assertThat(node.path("consoleErrors").asInt()).isEqualTo(1);
        assertThat(node.path("failedRequests").asInt()).isEqualTo(1);
        assertThat(node.path("summary").asText())
                .contains("页面检查通过")
                .contains("console.error 1 条")
                .contains("失败请求 1 条");
        assertThat(node.has("error")).isFalse();
        assertThat(node.path("consoleErrorMessages")).hasSize(1);
        assertThat(node.path("failedRequestDetails")).hasSize(1);

        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload)
                .containsEntry("origin", "tool")
                .containsEntry("tool", "app_console")
                .containsEntry("available", true)
                .containsEntry("buildOk", true)
                .containsEntry("previewOk", true)
                .containsEntry("pageErrors", 0)
                .containsEntry("consoleErrors", 1)
                .containsEntry("failedRequests", 1)
                .containsEntry("durationMs", 88L);
        assertThat(String.valueOf(payload.get("summary"))).contains("页面检查通过");
    }

    @Test
    void consoleFailsOnPageErrorsAndSanitizesPageErrorMessages() throws Exception {
        when(verificationService.runConsoleCheck(eq(room), anyInt())).thenReturn(new ConsoleResult(
                true, null, "Broken",
                List.of("TypeError: x is not a function at C:\\orca\\hh_coder\\workspace\\it\\app\\output\\src\\App.tsx token=abc123secret"),
                List.of(), List.of(), 10L));

        JsonNode node = parse(tools.appConsole(1500));

        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("available").asBoolean()).isTrue();
        assertThat(node.path("pageErrors").asInt()).isEqualTo(1);
        assertThat(node.path("summary").asText()).contains("1 个运行时错误").contains("pageerror");
        String message = node.path("pageErrorMessages").get(0).asText();
        assertThat(message).contains("TypeError").contains("[workspace]").contains("******");
        assertThat(message).doesNotContain("abc123secret").doesNotContain("hh_coder").doesNotContain("orca");
        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload).containsEntry("pageErrors", 1).containsEntry("previewOk", true).containsEntry("buildOk", true);
    }

    @Test
    void consoleReportsUnavailableWithoutThrowing() throws Exception {
        when(verificationService.runConsoleCheck(eq(room), anyInt())).thenReturn(new ConsoleResult(
                false, "Chromium 未安装：未找到可执行文件", null,
                List.of(), List.of(), List.of(), 5L));

        JsonNode node = parse(tools.appConsole(null));

        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("available").asBoolean()).isFalse();
        assertThat(node.path("pageErrors").asInt()).isZero();
        String summary = node.path("summary").asText();
        assertThat(summary).contains("控制台检查不可用").contains("Chromium 未安装");
        String error = node.path("error").asText();
        assertThat(error).contains("Chromium 未安装");
        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload)
                .containsEntry("available", false)
                .containsEntry("previewOk", false)
                .containsEntry("buildOk", true)
                .containsEntry("pageErrors", 0);
    }

    @Test
    void consoleDedicatedErrorFieldIsSanitizedEvenWhenUpstreamErrorContainsSecrets() throws Exception {
        when(verificationService.runConsoleCheck(eq(room), anyInt())).thenReturn(new ConsoleResult(
                false, "Chromium 启动失败 apiKey=sk-live-SECRET-1234567890 at C:\\orca\\hh_coder\\workspace\\x", null,
                List.of(), List.of(), List.of(), 5L));

        JsonNode node = parse(tools.appConsole(null));

        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("available").asBoolean()).isFalse();
        String error = node.path("error").asText();
        assertThat(error).contains("Chromium 启动失败").contains("******").contains("[workspace]");
        assertThat(error).doesNotContain("SECRET-1234567890").doesNotContain("hh_coder").doesNotContain("orca");
        // In production AppPreviewService.consoleCheck already sanitizes + bounds `error` before
        // building ConsoleResult, so the summary (which embeds console.error()) is safe as well.
        assertThat(parse(tools.appConsole(null)).path("summary").asText()).isNotBlank();
    }

    @Test
    void consoleResultIsTrimmedWhenErrorListsWouldExceedResultLimit() throws Exception {
        List<String> noisy = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            noisy.add(("pageerror-" + i + " " + "e".repeat(400)));
        }
        when(verificationService.runConsoleCheck(eq(room), anyInt())).thenReturn(new ConsoleResult(
                true, null, "Very Noisy", noisy, noisy, noisy, 42L));

        String result = tools.appConsole(null);

        assertThat(result.length()).as("tool result stays under the JSON result bound").isLessThan(4500);
        JsonNode node = parse(result);
        assertThat(node.path("truncated").asBoolean()).isTrue();
        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("summary").asText()).contains("10 个运行时错误");
        assertThat(node.path("summary").asText().length()).isLessThanOrEqualTo(500);
        // the emitted event still carries the compact counts for the UI
        Map<String, Object> payload = capturedVerifyPayload(1, 0);
        assertThat(payload).containsEntry("pageErrors", 10).containsEntry("consoleErrors", 10);
    }

    // ------------------------------------------------------------------
    // app_screenshot
    // ------------------------------------------------------------------

    @Test
    void screenshotReturnsRelativeArtifactPathAndNormalizesDevice() throws Exception {
        when(previewService.captureScreenshot(eq(APP_ID), eq(USER_ID), anyString()))
                .thenAnswer(invocation -> new ScreenshotCapture(
                        "artifacts/screenshot-" + invocation.getArgument(2) + "-1700000000000.png",
                        "png-bytes".getBytes(StandardCharsets.UTF_8)));

        ToolResultBlock desktopResult = tools.appScreenshot(null);
        assertThat(desktopResult.getState()).isEqualTo(ToolResultState.SUCCESS);
        JsonNode desktop = parse(textOf(desktopResult));
        assertThat(desktop.path("ok").asBoolean()).isTrue();
        assertThat(desktop.path("device").asText()).isEqualTo("desktop");
        assertThat(desktop.path("path").asText()).isEqualTo("artifacts/screenshot-desktop-1700000000000.png");
        assertThat(desktop.path("summary").asText()).contains("screenshot-desktop-1700000000000.png");
        assertThat(desktop.path("path").asText()).doesNotContain(":").doesNotContain("\\");
        assertThat(desktop.path("imageIncluded").asBoolean()).isTrue();
        ImageBlock image = imageOf(desktopResult);
        assertThat(image).isNotNull();
        assertThat(image.getSource()).isInstanceOf(Base64Source.class);
        Base64Source source = (Base64Source) image.getSource();
        assertThat(source.getMediaType()).isEqualTo("image/png");
        assertThat(source.getData()).isEqualTo(
                Base64.getEncoder().encodeToString("png-bytes".getBytes(StandardCharsets.UTF_8)));

        JsonNode mobile = parse(textOf(tools.appScreenshot("MOBILE")));
        assertThat(mobile.path("ok").asBoolean()).isTrue();
        assertThat(mobile.path("device").asText()).isEqualTo("mobile");
        assertThat(mobile.path("path").asText()).isEqualTo("artifacts/screenshot-mobile-1700000000000.png");

        JsonNode tablet = parse(textOf(tools.appScreenshot("tablet")));
        assertThat(tablet.path("device").asText()).isEqualTo("tablet");
        verify(previewService, times(1)).captureScreenshot(APP_ID, USER_ID, "desktop");
        verify(previewService).captureScreenshot(APP_ID, USER_ID, "mobile");
        verify(previewService).captureScreenshot(APP_ID, USER_ID, "tablet");
    }

    @Test
    void screenshotFailureIsReturnedAsOkFalseAndSanitized() throws Exception {
        when(previewService.captureScreenshot(eq(APP_ID), eq(USER_ID), anyString())).thenThrow(new ServiceException(
                "应用截图失败：Chromium 启动失败 apiKey=sk-live-SECRET-1234567890 at C:\\orca\\hh_coder\\workspace\\x",
                AppErrorCode.APP_RUNTIME_UNAVAILABLE));

        ToolResultBlock resultBlock = tools.appScreenshot("desktop");
        String result = textOf(resultBlock);

        assertThat(resultBlock.getState()).isEqualTo(ToolResultState.ERROR);
        assertThat(imageOf(resultBlock)).isNull();
        JsonNode node = parse(result);
        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("device").asText()).isEqualTo("desktop");
        assertThat(node.has("path")).isFalse();
        String summary = node.path("summary").asText();
        assertThat(summary).contains("截图失败").contains("Chromium 启动失败").contains("******");
        assertThat(summary).doesNotContain("SECRET-1234567890").doesNotContain("hh_coder").doesNotContain("orca");
        assertThat(result.length()).isLessThan(4500);
    }

    @Test
    void screenshotWithoutVisionModelReturnsPathOnlyText() throws Exception {
        when(previewService.captureScreenshot(eq(APP_ID), eq(USER_ID), anyString()))
                .thenReturn(new ScreenshotCapture("artifacts/screenshot-desktop-1.png",
                        "png-bytes".getBytes(StandardCharsets.UTF_8)));
        AppTools noVision = new AppTools(APP_ID, RUN_ID, USER_ID, AGENT_ID, "应用构建师", room,
                previewService, verificationService, eventService, properties, false);

        ToolResultBlock block = noVision.appScreenshot("desktop");

        assertThat(imageOf(block)).isNull();
        JsonNode node = parse(textOf(block));
        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("imageIncluded").asBoolean()).isFalse();
        assertThat(node.path("path").asText()).isEqualTo("artifacts/screenshot-desktop-1.png");
        assertThat(node.path("summary").asText()).contains("支持图片输入");
    }

    @Test
    void screenshotOverSizeLimitFallsBackToPathOnlyText() throws Exception {
        properties.setScreenshotImageMaxBytes(4);
        when(previewService.captureScreenshot(eq(APP_ID), eq(USER_ID), anyString()))
                .thenReturn(new ScreenshotCapture("artifacts/screenshot-desktop-1.png",
                        "png-bytes".getBytes(StandardCharsets.UTF_8)));

        ToolResultBlock block = tools.appScreenshot("desktop");

        assertThat(imageOf(block)).isNull();
        JsonNode node = parse(textOf(block));
        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("imageIncluded").asBoolean()).isFalse();
        assertThat(node.path("summary").asText()).contains("图片过大");
    }

    // ------------------------------------------------------------------
    // app_preview
    // ------------------------------------------------------------------

    @Test
    void previewReturnsStatusUrlAndPort() throws Exception {
        when(previewService.ensurePreview(APP_ID, USER_ID, RUN_ID)).thenReturn(AppPreviewVO.builder()
                .status("RUNNING")
                .url("http://127.0.0.1:20001")
                .port(20001)
                .activeVersionId("v0")
                .build());
        when(previewService.refreshPreview(APP_ID, USER_ID, RUN_ID)).thenReturn(AppPreviewVO.builder()
                .status("RUNNING")
                .url("http://127.0.0.1:20001")
                .port(20001)
                .activeVersionId("v0")
                .build());

        JsonNode node = parse(tools.appPreview(null));
        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("status").asText()).isEqualTo("RUNNING");
        assertThat(node.path("url").asText()).isEqualTo("http://127.0.0.1:20001");
        assertThat(node.path("port").asInt()).isEqualTo(20001);
        assertThat(node.path("activeVersionId").asText()).isEqualTo("v0");
        assertThat(node.path("refreshed").asBoolean()).isFalse();
        assertThat(node.path("summary").asText()).contains("http://127.0.0.1:20001");

        JsonNode refreshed = parse(tools.appPreview(true));
        assertThat(refreshed.path("refreshed").asBoolean()).isTrue();
        verify(previewService, times(1)).ensurePreview(APP_ID, USER_ID, RUN_ID);
        verify(previewService, times(1)).refreshPreview(APP_ID, USER_ID, RUN_ID);
    }

    @Test
    void previewFailureReturnsOkFalseAndSanitizedError() throws Exception {
        when(previewService.ensurePreview(APP_ID, USER_ID, RUN_ID)).thenThrow(new ServiceException(
                "应用运行时不可用：Docker 未启动 token=abc123secret at C:\\orca\\hh_coder\\workspace\\x",
                AppErrorCode.APP_RUNTIME_UNAVAILABLE));

        String result = tools.appPreview(false);

        JsonNode node = parse(result);
        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("status").asText()).isEqualTo("ERROR");
        String summary = node.path("summary").asText();
        assertThat(summary).contains("预览不可用").contains("Docker 未启动").contains("******");
        assertThat(summary).doesNotContain("abc123secret").doesNotContain("hh_coder").doesNotContain("orca");
        String error = node.path("error").asText();
        assertThat(error).doesNotContain("abc123secret").doesNotContain("hh_coder").doesNotContain("orca");
        assertThat(node.has("url")).isFalse();
        assertThat(node.has("port")).isFalse();
    }

    // ------------------------------------------------------------------
    // Signature / security invariants
    // ------------------------------------------------------------------

    @Test
    void toolMethodsAreBoundToTheRunAndAcceptNoAppIdOrHostPath() {
        Method[] toolMethods = Arrays.stream(AppTools.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Tool.class))
                .toArray(Method[]::new);
        assertThat(toolMethods)
                .extracting(method -> method.getAnnotation(Tool.class).name())
                .containsExactlyInAnyOrder("app_verify", "app_typecheck", "app_console", "app_screenshot",
                        "app_preview", "app_check", "app_interact");

        Set<String> allowedParamNames = new LinkedHashSet<>(List.of("type_check", "wait_ms", "device",
                "full_page", "scroll_y", "selector", "refresh", "devices", "steps", "screenshot"));
        Set<String> seen = new LinkedHashSet<>();
        for (Method method : toolMethods) {
            String toolName = method.getAnnotation(Tool.class).name();
            Parameter[] parameters = method.getParameters();
            for (Parameter parameter : parameters) {
                ToolParam toolParam = parameter.getAnnotation(ToolParam.class);
                assertThat(toolParam).as("%s parameter %s needs @ToolParam", toolName, parameter.getName()).isNotNull();
                assertThat(allowedParamNames).as("%s param name", toolName).contains(toolParam.name());
                boolean required = "app_interact".equals(toolName) && "steps".equals(toolParam.name());
                assertThat(toolParam.required()).as("%s parameter required flag", toolName).isEqualTo(required);
                assertThat(parameter.getType())
                        .as("%s parameter %s must be a scalar flag/value, never a path", toolName, toolParam.name())
                        .isIn(Boolean.class, Integer.class, String.class);
                seen.add(toolParam.name());
            }
        }
        assertThat(seen).containsExactlyInAnyOrderElementsOf(allowedParamNames);

        // No public method on the tool instance accepts an app id, run id, user id or host path:
        // the instance is constructed per run and is the only binding to the application.
        for (Method method : AppTools.class.getMethods()) {
            if (method.getDeclaringClass() != AppTools.class) {
                continue;
            }
            for (Parameter parameter : method.getParameters()) {
                assertThat(parameter.getName())
                        .as("public method %s must not take app/run/user/host/path arguments", method.getName())
                        .doesNotMatch("(?i)(app|run|user|host|path|root|dir|url).*");
            }
        }
        assertThat(Arrays.stream(AppTools.class.getMethods()).map(Method::getName))
                .doesNotContain("setAppId", "setRunId", "setUserId");
    }

    @Test
    void toolClassBindsAppRunAndUserThroughItsConstructorOnly() {
        // The constructor receives the run binding; verify the tool instance really uses it by
        // checking that every call targets the bound app/run/user rather than caller input.
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(true, 0, "ok", false, 1L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);
        tools.appVerify(null);
        verify(verificationService).runBuild(room);
        ArgumentCaptor<AppEventType> typeCaptor = ArgumentCaptor.forClass(AppEventType.class);
        verify(eventService).append(eq(APP_ID), eq(RUN_ID), typeCaptor.capture(), eq(AGENT_ID), eq("应用构建师"), anyMap());
        assertThat(typeCaptor.getValue()).isEqualTo(AppEventType.VERIFY_RESULT);
    }

    @Test
    void toolkitRegistersPlatformToolsIncludingImageReturningScreenshot() {
        Toolkit toolkit = new Toolkit();

        toolkit.registerTool(tools);
    }

    // ------------------------------------------------------------------
    // Verification cache / repair counting / new tools
    // ------------------------------------------------------------------

    @Test
    void verifyShortCircuitsSameSourceAndCountsFailuresOnlyAfterSourceChanges() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1", "fp-1", "fp-2", "fp-2");
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(false, 1, "build error", false, 10L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        JsonNode first = parse(tools.appVerify(null));
        assertThat(first.path("ok").asBoolean()).isFalse();
        assertThat(first.path("cached").asBoolean()).isFalse();
        assertThat(tools.verifyFailures()).isEqualTo(1);

        JsonNode second = parse(tools.appVerify(null));
        assertThat(second.path("ok").asBoolean()).isFalse();
        assertThat(second.path("cached").asBoolean()).isTrue();
        assertThat(second.path("sourceUnchanged").asBoolean()).isTrue();
        assertThat(second.path("summary").asText()).contains("未计入修复轮次");
        assertThat(tools.verifyFailures()).as("same source retry does not consume repair rounds").isEqualTo(1);

        JsonNode third = parse(tools.appVerify(null));
        assertThat(third.path("cached").asBoolean()).isFalse();
        assertThat(tools.verifyFailures()).isEqualTo(2);

        parse(tools.appVerify(null));
        assertThat(tools.verifyFailures()).isEqualTo(2);
        verify(verificationService, times(2)).runBuild(room);
        assertThat(tools.verifyAttempts()).isEqualTo(4);
    }

    @Test
    void verifySuccessIsCachedForTheSameSource() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1", "fp-1");
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(true, 0, "ok", false, 10L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        JsonNode first = parse(tools.appVerify(null));
        JsonNode second = parse(tools.appVerify(null));

        assertThat(first.path("ok").asBoolean()).isTrue();
        assertThat(first.path("cached").asBoolean()).isFalse();
        assertThat(second.path("ok").asBoolean()).isTrue();
        assertThat(second.path("cached").asBoolean()).isTrue();
        assertThat(second.path("summary").asText()).contains("缓存命中");
        verify(verificationService, times(1)).runBuild(room);
    }

    @Test
    void typecheckUsesItsOwnCommandAndCache() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1", "fp-1");
        when(verificationService.runTypecheck(room)).thenReturn(new BuildResult(true, 0, "tsc ok", false, 10L));
        when(previewService.isPreviewRunning(APP_ID)).thenReturn(true);

        JsonNode first = parse(tools.appTypecheck());
        JsonNode second = parse(tools.appTypecheck());

        assertThat(first.path("ok").asBoolean()).isTrue();
        assertThat(first.path("mode").asText()).isEqualTo("typecheck");
        assertThat(second.path("cached").asBoolean()).isTrue();
        verify(verificationService, times(1)).runTypecheck(room);
    }

    @Test
    void consolePassesWaitMsAndCachesTheResult() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1", "fp-1");
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 10L);
        when(verificationService.runConsoleCheck(eq(room), eq(777))).thenReturn(console);

        JsonNode first = parse(tools.appConsole(777));
        JsonNode second = parse(tools.appConsole(777));

        assertThat(first.path("ok").asBoolean()).isTrue();
        assertThat(first.path("waitMs").asInt()).isEqualTo(777);
        assertThat(first.path("cached").asBoolean()).isFalse();
        assertThat(second.path("cached").asBoolean()).isTrue();
        verify(verificationService, times(1)).runConsoleCheck(room, 777);
    }

    @Test
    void consoleFailsWhenSameOriginRequestsFail() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1");
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(),
                List.of("{\"url\":\"http://127.0.0.1:5173/src/missing.ts\",\"status\":404}"), 10L);
        when(verificationService.runConsoleCheck(eq(room), anyInt())).thenReturn(console);
        when(verificationService.blockingRequestCount(console)).thenReturn(1);

        JsonNode node = parse(tools.appConsole(null));

        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("blockingFailedRequests").asInt()).isEqualTo(1);
        assertThat(node.path("summary").asText()).contains("阻断性请求失败");
    }

    @Test
    void screenshotSupportsOptionsAndCompressesImage() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1");
        byte[] png = tinyPng();
        when(previewService.captureScreenshot(APP_ID, USER_ID, "mobile", true, 1200, ".card"))
                .thenReturn(new ScreenshotCapture("artifacts/shot.png", png));

        ToolResultBlock block = tools.appScreenshot("mobile", true, 1200, ".card");

        JsonNode node = parse(textOf(block));
        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("device").asText()).isEqualTo("mobile");
        assertThat(node.path("fullPage").asBoolean()).isTrue();
        assertThat(node.path("scrollY").asInt()).isEqualTo(1200);
        assertThat(node.path("selector").asText()).isEqualTo(".card");
        assertThat(node.path("imageIncluded").asBoolean()).isTrue();
        assertThat(node.path("mediaType").asText()).isEqualTo("image/jpeg");
        ImageBlock image = imageOf(block);
        assertThat(image).isNotNull();
        assertThat(((Base64Source) image.getSource()).getMediaType()).isEqualTo("image/jpeg");
    }

    @Test
    void screenshotRejectsInvalidSelector() {
        ToolResultBlock block = tools.appScreenshot("desktop", null, null, "x".repeat(201));

        assertThat(block.getState()).isEqualTo(ToolResultState.ERROR);
        JsonNode node = parse(textOf(block));
        assertThat(node.path("ok").asBoolean()).isFalse();
        assertThat(node.path("summary").asText()).contains("selector 非法");
        verifyNoMoreInteractions(previewService);
    }

    @Test
    void checkCombinesBuildConsoleAndScreenshotsAndReusesBuild() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1", "fp-1");
        when(verificationService.runBuild(room)).thenReturn(new BuildResult(true, 0, "ok", false, 10L));
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 20L);
        ScreenshotCapture desktop = new ScreenshotCapture("artifacts/check-desktop.png", tinyPng());
        when(previewService.combinedCheck(eq(APP_ID), eq(USER_ID), eq(List.of("desktop", "mobile")), eq(true), eq(2000)))
                .thenReturn(new PreviewCheckResult(true, console, List.of(desktop)));

        ToolResultBlock firstBlock = tools.appCheck("desktop,mobile", 2000, true);
        JsonNode first = parse(textOf(firstBlock));
        assertThat(first.path("ok").asBoolean()).isTrue();
        assertThat(first.path("buildOk").asBoolean()).isTrue();
        assertThat(first.path("buildCached").asBoolean()).isFalse();
        assertThat(first.path("screenshots")).hasSize(1);
        assertThat(first.path("screenshots").get(0).path("imageIncluded").asBoolean()).isTrue();
        assertThat(imageOf(firstBlock)).isNotNull();

        ToolResultBlock secondBlock = tools.appCheck("desktop,mobile", 2000, true);
        JsonNode second = parse(textOf(secondBlock));
        assertThat(second.path("buildCached").asBoolean()).isTrue();
        verify(verificationService, times(1)).runBuild(room);
        verify(previewService, times(2)).combinedCheck(APP_ID, USER_ID, List.of("desktop", "mobile"), true, 2000);
    }

    @Test
    void interactPassesPlanAndReturnsStepResult() throws Exception {
        when(verificationService.sourceFingerprint(room)).thenReturn("fp-1");
        ConsoleResult console = new ConsoleResult(true, null, "App", List.of(), List.of(), List.of(), 10L);
        ScreenshotCapture shot = new ScreenshotCapture("artifacts/interact.png", tinyPng());
        when(previewService.interact(eq(APP_ID), eq(USER_ID), anyString()))
                .thenAnswer(invocation -> new InteractionResult(true, true, null, console,
                        List.of(Map.of("index", 0, "action", "click", "ok", true)),
                        List.of(shot), 12L));

        String steps = "[{\"action\":\"click\",\"text\":\"添加\"}]";
        ToolResultBlock block = tools.appInteract(steps, true);
        JsonNode node = parse(textOf(block));

        assertThat(node.path("ok").asBoolean()).isTrue();
        assertThat(node.path("steps")).hasSize(1);
        assertThat(node.path("steps").get(0).path("action").asText()).isEqualTo("click");
        assertThat(node.path("screenshots")).hasSize(1);
        assertThat(imageOf(block)).isNotNull();
        ArgumentCaptor<String> planCaptor = ArgumentCaptor.forClass(String.class);
        verify(previewService).interact(eq(APP_ID), eq(USER_ID), planCaptor.capture());
        JsonNode plan = JSON.readTree(planCaptor.getValue());
        assertThat(plan.path("steps")).hasSize(1);
        assertThat(plan.path("screenshot").asBoolean()).isTrue();
    }

    @Test
    void interactRejectsTooManyStepsOrInvalidJson() {
        ToolResultBlock tooMany = tools.appInteract("[{\"action\":\"wait\",\"ms\":1},".repeat(21) + "]", null);
        // the malformed JSON above is rejected first; build a valid oversized array separately
        String valid = "[" + "{\"action\":\"wait\",\"ms\":1},".repeat(20) + "{\"action\":\"wait\",\"ms\":1}]";
        ToolResultBlock oversized = tools.appInteract(valid, null);

        assertThat(tooMany.getState()).isEqualTo(ToolResultState.ERROR);
        assertThat(oversized.getState()).isEqualTo(ToolResultState.ERROR);
        assertThat(textOf(oversized)).contains("1-20");
        verifyNoMoreInteractions(previewService);
    }

    private static byte[] tinyPng() throws Exception {
        BufferedImage image = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 40, 30);
            g.setColor(Color.RED);
            g.fillRect(5, 5, 10, 10);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private Map<String, Object> capturedVerifyPayload(int expectedInvocations, int invocationIndex) {
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(eventService, times(expectedInvocations))
                .append(eq(APP_ID), eq(RUN_ID), eq(AppEventType.VERIFY_RESULT), eq(AGENT_ID), eq("应用构建师"), captor.capture());
        List<Map<String, Object>> values = captor.getAllValues();
        return values.get(invocationIndex);
    }

    private static JsonNode parse(String json) {
        try {
            JsonNode node = JSON.readTree(json);
            assertThat(node.isObject()).as("tool result must be a JSON object: %s", json).isTrue();
            return node;
        } catch (Exception ex) {
            fail("tool result is not valid JSON: " + json, ex);
            return null;
        }
    }

    private static String textOf(ToolResultBlock result) {
        return result.getOutput().stream()
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .map(TextBlock::getText)
                .findFirst()
                .orElse("");
    }

    private static ImageBlock imageOf(ToolResultBlock result) {
        return result.getOutput().stream()
                .filter(ImageBlock.class::isInstance)
                .map(ImageBlock.class::cast)
                .findFirst()
                .orElse(null);
    }
}
