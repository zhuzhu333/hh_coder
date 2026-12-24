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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.request.SubmitRunRequest;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.controller.vo.AppRunVO;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.controller.vo.CancelRunVO;
import com.hh.ai.app.controller.vo.SubmitRunVO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppRunEventDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppRunEventMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.enums.AppRunStatus;
import com.hh.ai.app.model.VerifyResult;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.engine.AgentBuilder;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.service.ModelConfigService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEndEvent;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Run orchestration contract ({@link AppRunCoordinator}) with real state-machine objects
 * (real {@link AppLockRegistry}, real {@link AppEventService} writing into an in-memory
 * event log) and Mockito doubles for the persistence/agent/runtime boundaries.
 *
 * <p>Covered: submit validation (missing model, blank prompt, busy, idempotency, foreign base
 * version, version-switch lock), persisted QUEUED run + user message + executor dispatch,
 * QUEUED/orphan/running cancellation, the full success path (gate -> snapshot -> v1 -> active
 * pointer -> version_created/run_finished + assistant message), gate failure / prepare failure /
 * timeout / stream error / tool-call limit restoring the baseline, and restart recovery
 * ({@code SERVER_RESTARTED} + active file restore).
 */
class AppRunCoordinatorTest {

    private static final String USER_ID = "user-1";
    private static final String APP_ID = "app-1";
    private static final String RUN_ID = "run-1";
    private static final String V0_ID = "v0";
    private static final String V1_ID = "v1";
    private static final String BUILDER_AGENT_ID = "builder-agent-1";
    private static final String MODEL_ID = "model-1";
    private static final ObjectMapper JSON = new ObjectMapper();

    private AppRunMapper runMapper;
    private AppVersionMapper versionMapper;
    private ChatRoomMapper roomMapper;
    private ChatMessageMapper messageMapper;
    private AppRunEventMapper eventMapper;
    private AppVersionService versionService;
    private AppPreviewService previewService;
    private AppVerificationService verificationService;
    private AppBuilderAgentService builderAgentService;
    private AgentBuilder agentBuilder;
    private ModelConfigService modelConfigService;
    private AppLockRegistry lockRegistry;
    private AppProperties properties;
    private ThreadPoolTaskExecutor runExecutor;
    private TransactionTemplate transactionTemplate;
    private ScheduledExecutorService scheduler;
    private AppEventService eventService;
    private AppRunCoordinator coordinator;

    private ChatRoomDO room;
    private AgentDO builderAgent;
    private AppVersionDO v0;
    private AppVersionDO v1;
    private VerifyResult gateResult;
    private HarnessAgent harnessAgent;

    private final Map<String, AppRunDO> runs = new ConcurrentHashMap<>();
    private final List<AppRunEventDO> events = new CopyOnWriteArrayList<>();
    private final List<ChatMessageDO> messages = new CopyOnWriteArrayList<>();
    private final List<Runnable> tasks = new CopyOnWriteArrayList<>();
    private final List<AppVersionDO> rootRestores = new CopyOnWriteArrayList<>();
    private final List<ChatRoomDO> activeFileRestores = new CopyOnWriteArrayList<>();
    private final List<PreviewCall> previewCalls = new CopyOnWriteArrayList<>();
    private final List<SavedVersionCall> savedVersions = new CopyOnWriteArrayList<>();
    private final AtomicInteger agentBuilds = new AtomicInteger();
    private final AtomicInteger roomUpdates = new AtomicInteger();

    @BeforeEach
    void setUp() {
        initTableInfo(AppRunDO.class, AppVersionDO.class);
        runMapper = mock(AppRunMapper.class);
        versionMapper = mock(AppVersionMapper.class);
        roomMapper = mock(ChatRoomMapper.class);
        messageMapper = mock(ChatMessageMapper.class);
        eventMapper = mock(AppRunEventMapper.class);
        versionService = mock(AppVersionService.class);
        previewService = mock(AppPreviewService.class);
        verificationService = mock(AppVerificationService.class);
        builderAgentService = mock(AppBuilderAgentService.class);
        agentBuilder = mock(AgentBuilder.class);
        modelConfigService = mock(ModelConfigService.class);
        lockRegistry = new AppLockRegistry();
        properties = new AppProperties();
        properties.setRunTimeout(Duration.ofSeconds(5));
        runExecutor = mock(ThreadPoolTaskExecutor.class);
        transactionTemplate = mock(TransactionTemplate.class);
        scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "app-coordinator-test");
            thread.setDaemon(true);
            return thread;
        });
        eventService = new AppEventService(eventMapper, runMapper, scheduler);

        room = ChatRoomDO.builder()
                .id(APP_ID)
                .ownerId(USER_ID)
                .title("待办应用")
                .agentIds("[]")
                .roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts")
                .activeVersionId(V0_ID)
                .deleted(0)
                .createTime(new Date())
                .updateTime(new Date())
                .build();
        builderAgent = AgentDO.builder()
                .id(BUILDER_AGENT_ID)
                .userId(USER_ID)
                .name(AppConstants.BUILDER_AGENT_NAME)
                .description(AppConstants.BUILDER_AGENT_DESCRIPTION)
                .agentType(AppConstants.AGENT_TYPE_APP_BUILDER)
                .modelConfigId("")
                .sysPrompt("prompt")
                .deleted(0)
                .build();
        v0 = AppVersionDO.builder()
                .id(V0_ID).roomId(APP_ID).versionNo(0).summary("初始模板：vite-react-ts")
                .snapshotPath(USER_ID + "/" + APP_ID + "/v0.tar.gz").treeHash("hash-0")
                .fileCount(8).sizeBytes(1024L).createTime(new Date()).build();
        v1 = AppVersionDO.builder()
                .id(V1_ID).roomId(APP_ID).versionNo(1).parentVersionId(V0_ID).runId(RUN_ID)
                .summary("已完成待办应用").snapshotPath(USER_ID + "/" + APP_ID + "/v1.tar.gz").treeHash("hash-1")
                .fileCount(9).sizeBytes(2048L).createTime(new Date()).build();
        gateResult = passingGate();

        UserContext.set(LoginUser.builder().userId(USER_ID).username("alice").role("user").build());

        // --- persistence fakes: runs / events / messages behave like tiny tables ---
        when(runMapper.insert(any(AppRunDO.class))).thenAnswer(invocation -> {
            AppRunDO run = invocation.getArgument(0);
            runs.put(run.getId(), copyRun(run));
            return 1;
        });
        when(runMapper.selectById(anyString())).thenAnswer(invocation -> copyRun(runs.get(invocation.getArgument(0))));
        when(runMapper.updateById(any(AppRunDO.class))).thenAnswer(invocation -> {
            AppRunDO run = invocation.getArgument(0);
            runs.put(run.getId(), copyRun(run));
            return 1;
        });
        when(runMapper.selectActiveByRoom(anyString())).thenAnswer(invocation -> {
            String roomId = invocation.getArgument(0);
            return runs.values().stream()
                    .filter(run -> roomId.equals(run.getRoomId()) && isActive(run.getStatus()))
                    .map(AppRunCoordinatorTest::copyRun)
                    .findFirst()
                    .orElse(null);
        });
        when(runMapper.selectByClientRequestId(anyString(), anyString())).thenAnswer(invocation -> {
            String roomId = invocation.getArgument(0);
            String clientRequestId = invocation.getArgument(1);
            return runs.values().stream()
                    .filter(run -> roomId.equals(run.getRoomId()) && clientRequestId.equals(run.getClientRequestId()))
                    .map(AppRunCoordinatorTest::copyRun)
                    .findFirst()
                    .orElse(null);
        });
        when(runMapper.cancelQueued(anyString(), anyString(), any(Date.class))).thenAnswer(invocation -> {
            String runId = invocation.getArgument(0);
            AppRunDO existing = runs.get(runId);
            if (existing == null || !AppRunStatus.QUEUED.name().equals(existing.getStatus())) {
                return 0;
            }
            Date now = invocation.getArgument(2);
            existing.setStatus(AppRunStatus.CANCELLED.name());
            existing.setPhase("DONE");
            existing.setErrorCode("CANCELLED");
            existing.setErrorMessage(invocation.getArgument(1));
            existing.setEndTime(now);
            existing.setUpdatedTime(now);
            runs.put(runId, existing);
            return 1;
        });
        when(eventMapper.selectMaxSeq(anyString())).thenAnswer(invocation -> {
            String runId = invocation.getArgument(0);
            return events.stream().filter(event -> runId.equals(event.getRunId()))
                    .mapToInt(AppRunEventDO::getSeq).max().orElse(0);
        });
        when(eventMapper.insert(any(AppRunEventDO.class))).thenAnswer(invocation -> {
            AppRunEventDO event = invocation.getArgument(0);
            events.add(copyEvent(event));
            return 1;
        });
        when(eventMapper.selectAfterSeq(anyString(), anyInt(), anyInt())).thenAnswer(invocation -> {
            String runId = invocation.getArgument(0);
            int afterSeq = invocation.getArgument(1);
            int limit = invocation.getArgument(2);
            return events.stream()
                    .filter(event -> runId.equals(event.getRunId()) && event.getSeq() > afterSeq)
                    .sorted(Comparator.comparingInt(AppRunEventDO::getSeq))
                    .limit(limit)
                    .map(AppRunCoordinatorTest::copyEvent)
                    .toList();
        });
        doAnswer(invocation -> {
            messages.add(copyMessage(invocation.getArgument(0)));
            return 1;
        }).when(messageMapper).insert(any(ChatMessageDO.class));

        // --- rooms / versions / builder / model ---
        when(roomMapper.selectOne(any())).thenReturn(room);
        when(roomMapper.selectById(APP_ID)).thenReturn(room);
        when(roomMapper.updateById(any(ChatRoomDO.class))).thenAnswer(invocation -> {
            roomUpdates.incrementAndGet();
            return 1;
        });
        when(versionMapper.selectById(V0_ID)).thenReturn(v0);
        when(versionMapper.selectById(V1_ID)).thenReturn(v1);
        when(builderAgentService.ensureBuilderAgent(USER_ID)).thenReturn(builderAgent);
        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(ModelConfigDO.builder()
                .id(MODEL_ID).userId(USER_ID).name("默认模型").modelName("gpt-4o-mini").enabled(1).build());
        when(versionService.findVersion(any(ChatRoomDO.class), eq(V0_ID))).thenReturn(v0);
        when(versionService.findVersion(any(ChatRoomDO.class), eq(V1_ID))).thenReturn(v1);
        doAnswer(invocation -> {
            rootRestores.add(invocation.getArgument(1));
            return null;
        }).when(versionService).ensureAppRootMatchesVersion(any(ChatRoomDO.class), any(AppVersionDO.class));
        doAnswer(invocation -> {
            activeFileRestores.add(invocation.getArgument(0));
            return null;
        }).when(versionService).ensureActiveFiles(any(ChatRoomDO.class));
        when(versionService.saveVersion(any(ChatRoomDO.class), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> {
                    savedVersions.add(new SavedVersionCall(invocation.getArgument(0), invocation.getArgument(1),
                            invocation.getArgument(2), invocation.getArgument(3)));
                    return v1;
                });
        when(previewService.ensurePreview(anyString(), anyString(), any())).thenAnswer(invocation -> {
            previewCalls.add(new PreviewCall(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
            return AppPreviewVO.builder().status(AppConstants.PREVIEW_STATUS_RUNNING)
                    .url("http://127.0.0.1:20001").port(20001).build();
        });
        when(verificationService.gate(any(ChatRoomDO.class))).thenAnswer(invocation -> gateResult);

        // --- executor / transaction / agent ---
        doAnswer(invocation -> {
            tasks.add(invocation.getArgument(0));
            return null;
        }).when(runExecutor).execute(any(Runnable.class));
        doAnswer(invocation -> {
            java.util.function.Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
        when(agentBuilder.build(any(AgentDO.class), anyString(), any(Toolkit.class))).thenAnswer(invocation -> {
            agentBuilds.incrementAndGet();
            return harnessAgent;
        });
        stubAgentEvents(Flux.just(textDelta("完成")));

        coordinator = new AppRunCoordinator(runMapper, versionMapper, roomMapper, messageMapper, eventService,
                versionService, previewService, verificationService, builderAgentService, agentBuilder,
                modelConfigService, lockRegistry, properties, runExecutor, transactionTemplate);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
        scheduler.shutdownNow();
    }

    // ==================================================================
    // submission validation
    // ==================================================================

    @Test
    void submitRejectsBlankPromptWithA020008BeforeTouchingOwnershipOrPersistence() {
        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, null))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("请输入需求内容");
                });
        SubmitRunRequest blank = request("   ");
        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, blank))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008"));

        verifyNoInteractions(roomMapper, runMapper, messageMapper, modelConfigService, builderAgentService);
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper);
        assertThat(runs).isEmpty();
        assertThat(messages).isEmpty();
    }

    @Test
    void submitRejectsForeignAppWithA020004() {
        when(roomMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request("做一个待办")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));

        verifyNoInteractions(runMapper, messageMapper, modelConfigService, builderAgentService, eventMapper);
        verify(runExecutor, never()).execute(any(Runnable.class));
    }

    @Test
    void submitRejectsMissingDefaultModelWithA020003WithoutCreatingRunOrMessage() {
        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(null);

        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request("做一个待办")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020003");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("默认模型");
                });

        verify(runMapper, never()).insert(any(AppRunDO.class));
        verify(messageMapper, never()).insert(any(ChatMessageDO.class));
        verify(runExecutor, never()).execute(any(Runnable.class));
        verify(builderAgentService, never()).ensureBuilderAgent(anyString());
        verifyNoInteractions(eventMapper);
        assertThat(runs).isEmpty();
        assertThat(messages).isEmpty();
    }

    @Test
    void submitRejectsWhenAnActiveRunExistsWithA020001() {
        seedRun("run-active", APP_ID, "RUNNING", null);

        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request("再来一个")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("构建中");
                });

        assertThat(runs).containsOnlyKeys("run-active");
        assertThat(messages).isEmpty();
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper);
    }

    @Test
    void submitIsIdempotentForTheSameClientRequestIdWhileTheRunIsActive() {
        AppRunDO existing = AppRunDO.builder()
                .id("run-existing").roomId(APP_ID).userId(USER_ID).agentId(BUILDER_AGENT_ID)
                .prompt("旧需求").clientRequestId("req-1").status("RUNNING").phase("BUILDING")
                .baseVersionId(V0_ID).createTime(new Date()).updatedTime(new Date()).build();
        runs.put(existing.getId(), existing);
        SubmitRunRequest retry = request("新需求");
        retry.setClientRequestId("req-1");

        SubmitRunVO result = coordinator.submitRun(APP_ID, retry);

        assertThat(result.getRunId()).isEqualTo("run-existing");
        assertThat(result.getStatus()).isEqualTo("RUNNING");
        assertThat(result.isCreated()).isFalse();
        assertThat(runs).containsOnlyKeys("run-existing");
        assertThat(messages).isEmpty();
        verify(runMapper, never()).insert(any(AppRunDO.class));
        verify(messageMapper, never()).insert(any(ChatMessageDO.class));
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper);
    }

    @Test
    void submitIsIdempotentForTheSameClientRequestIdAfterTheRunFinished() {
        AppRunDO finished = AppRunDO.builder()
                .id("run-done").roomId(APP_ID).userId(USER_ID).prompt("旧需求")
                .clientRequestId("req-done").status("SUCCEEDED").phase("DONE")
                .baseVersionId(V0_ID).resultVersionId(V1_ID).createTime(new Date()).endTime(new Date()).build();
        runs.put(finished.getId(), finished);
        SubmitRunRequest retry = request("重试旧需求");
        retry.setClientRequestId("req-done");

        SubmitRunVO result = coordinator.submitRun(APP_ID, retry);

        assertThat(result.getRunId()).isEqualTo("run-done");
        assertThat(result.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(result.isCreated()).isFalse();
        assertThat(runs).hasSize(1);
        verify(runMapper, never()).insert(any(AppRunDO.class));
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper, messageMapper);
    }

    @Test
    void submitRejectsClientRequestIdLongerThan64Characters() {
        SubmitRunRequest request = request("做一个待办");
        request.setClientRequestId("r".repeat(65));

        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("clientRequestId").contains("64");
                });

        verify(runMapper, never()).insert(any(AppRunDO.class));
        verify(builderAgentService, never()).ensureBuilderAgent(anyString());
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper);
    }

    @Test
    void submitRejectsBaseVersionThatDoesNotBelongToTheAppWithA020005() {
        when(versionService.findVersion(any(ChatRoomDO.class), eq("v-foreign"))).thenReturn(null);
        SubmitRunRequest request = request("基于别的应用的版本");
        request.setBaseVersionId("v-foreign");

        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020005");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("基线版本不存在");
                });

        verify(runMapper, never()).insert(any(AppRunDO.class));
        verify(builderAgentService, never()).ensureBuilderAgent(anyString());
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper, messageMapper);
    }

    @Test
    void submitRejectsWithA020002WhileAVersionSwitchHoldsTheAppLock() throws Exception {
        withLockHeldByAnotherThread(APP_ID, () -> assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request("做一个待办")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("切换版本");
                }));

        verify(runMapper, never()).insert(any(AppRunDO.class));
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper, messageMapper);
    }

    // ==================================================================
    // successful submission
    // ==================================================================

    @Test
    void submitPersistsQueuedRunAndUserMessageEmitsQueuedEventAndDispatchesExecutor() {
        SubmitRunRequest request = request("  做一个待办应用  ");
        request.setClientRequestId("req-42");
        request.setBaseVersionId(V1_ID);

        SubmitRunVO result = coordinator.submitRun(APP_ID, request);

        assertThat(result.isCreated()).isTrue();
        assertThat(result.getStatus()).isEqualTo("QUEUED");
        String runId = result.getRunId();
        assertThat(runId).isNotBlank();

        AppRunDO run = runs.get(runId);
        assertThat(run).isNotNull();
        assertThat(run.getRoomId()).isEqualTo(APP_ID);
        assertThat(run.getUserId()).isEqualTo(USER_ID);
        assertThat(run.getAgentId()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(run.getPrompt()).isEqualTo("做一个待办应用");
        assertThat(run.getClientRequestId()).isEqualTo("req-42");
        assertThat(run.getStatus()).isEqualTo("QUEUED");
        assertThat(run.getPhase()).isEqualTo("QUEUED");
        assertThat(run.getBaseVersionId()).as("explicit owned base version wins").isEqualTo(V1_ID);
        assertThat(run.getModelConfigId()).isEqualTo(MODEL_ID);
        assertThat(run.getModelName()).isEqualTo("gpt-4o-mini");
        assertThat(run.getCreateTime()).isNotNull();
        assertThat(run.getUpdatedTime()).isNotNull();
        assertThat(run.getStartTime()).isNull();
        assertThat(run.getEndTime()).isNull();
        assertThat(run.getResultVersionId()).isNull();

        ChatMessageDO userMessage = messages.get(0);
        assertThat(messages).hasSize(1);
        assertThat(userMessage.getRoomId()).isEqualTo(APP_ID);
        assertThat(userMessage.getSenderType()).isEqualTo("USER");
        assertThat(userMessage.getSenderId()).isEqualTo(USER_ID);
        assertThat(userMessage.getContent()).isEqualTo("做一个待办应用");
        assertThat(userMessage.getRunId()).isEqualTo(runId);
        assertThat(userMessage.getCreateTime()).isNotNull();

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).hasSize(1);
        AppRunEventDO queued = runEvents.get(0);
        assertThat(queued.getSeq()).isEqualTo(1);
        assertThat(queued.getType()).isEqualTo(AppEventType.RUN_STATUS.code());
        assertThat(queued.getAppId()).isEqualTo(APP_ID);
        assertThat(queued.getAgentId()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(queued.getAgentName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        assertThat(readMap(queued.getPayload()))
                .containsEntry("status", "QUEUED")
                .containsEntry("phase", "QUEUED")
                .containsEntry("message", "已加入构建队列");

        verify(transactionTemplate).executeWithoutResult(any());
        verify(runExecutor).execute(any(Runnable.class));
        assertThat(tasks).hasSize(1);
        assertThat(coordinator.isExecuting(runId)).isTrue();
        verify(roomMapper, never()).updateById(any(ChatRoomDO.class));
        verify(versionService, never()).saveVersion(any(), anyString(), anyString(), anyString());
        verifyNoInteractions(previewService);
        assertThat(agentBuilds.get()).isZero();
    }

    @Test
    void submitDefaultsBaseVersionToTheActiveVersion() {
        SubmitRunVO result = coordinator.submitRun(APP_ID, request("默认基线"));

        assertThat(runs.get(result.getRunId()).getBaseVersionId()).isEqualTo(V0_ID);
        // no explicit base version was requested: the active version is used without a lookup
        verify(versionService, never()).findVersion(any(ChatRoomDO.class), anyString());
    }

    @Test
    void submitTreatsAnActiveUniqueIndexRaceAsBusyWhenAnotherRequestWon() {
        when(runMapper.insert(any(AppRunDO.class)))
                .thenThrow(new DataIntegrityViolationException("uk_app_run_active"));
        AppRunDO winner = AppRunDO.builder()
                .id("run-winner").roomId(APP_ID).userId(USER_ID).prompt("另一个需求")
                .clientRequestId("other-req").status("RUNNING").createTime(new Date()).build();
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null).thenReturn(winner);

        assertThatThrownBy(() -> coordinator.submitRun(APP_ID, request("我的需求")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));

        verify(messageMapper, never()).insert(any(ChatMessageDO.class));
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper);
        assertThat(runs).isEmpty();
    }

    @Test
    void submitTreatsAnActiveUniqueIndexRaceAsIdempotentReplayForTheSameClientRequestId() {
        when(runMapper.insert(any(AppRunDO.class)))
                .thenThrow(new DataIntegrityViolationException("uk_app_run_active"));
        AppRunDO winner = AppRunDO.builder()
                .id("run-winner").roomId(APP_ID).userId(USER_ID).prompt("同一个需求")
                .clientRequestId("req-race").status("RUNNING").createTime(new Date()).build();
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null).thenReturn(winner);
        when(runMapper.selectByClientRequestId(APP_ID, "req-race")).thenReturn(null).thenReturn(winner);
        SubmitRunRequest request = request("同一个需求");
        request.setClientRequestId("req-race");

        SubmitRunVO result = coordinator.submitRun(APP_ID, request);

        assertThat(result.isCreated()).isFalse();
        assertThat(result.getRunId()).isEqualTo("run-winner");
        assertThat(result.getStatus()).isEqualTo("RUNNING");
        verify(messageMapper, never()).insert(any(ChatMessageDO.class));
        verify(runExecutor, never()).execute(any(Runnable.class));
        verifyNoInteractions(eventMapper);
    }

    // ==================================================================
    // cancellation
    // ==================================================================

    @Test
    void cancelQueuedRunMarksCancelledEmitsTerminalEventsAndIsIdempotent() {
        seedRun(RUN_ID, APP_ID, "QUEUED", null);

        CancelRunVO first = coordinator.cancelRun(APP_ID, RUN_ID);

        assertThat(first.getRunId()).isEqualTo(RUN_ID);
        assertThat(first.getStatus()).isEqualTo("CANCELLED");
        AppRunDO run = runs.get(RUN_ID);
        assertThat(run.getStatus()).isEqualTo("CANCELLED");
        assertThat(run.getPhase()).isEqualTo("DONE");
        assertThat(run.getErrorCode()).isEqualTo("CANCELLED");
        assertThat(run.getErrorMessage()).isEqualTo("用户已停止本次运行");
        assertThat(run.getEndTime()).isNotNull();
        assertThat(run.getUpdatedTime()).isNotNull();
        assertThat(run.getResultVersionId()).isNull();

        List<AppRunEventDO> runEvents = eventsFor(RUN_ID);
        assertThat(runEvents).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(runEvents).allSatisfy(event -> {
            assertThat(event.getAppId()).isEqualTo(APP_ID);
            assertThat(event.getAgentId()).isEqualTo(BUILDER_AGENT_ID);
            assertThat(event.getAgentName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        });
        assertThat(readMap(runEvents.get(0).getPayload()))
                .containsEntry("code", "CANCELLED")
                .containsEntry("message", "用户已停止本次运行");
        assertThat(readMap(runEvents.get(1).getPayload()))
                .containsEntry("status", "CANCELLED")
                .containsEntry("phase", "DONE")
                .containsEntry("message", "用户已停止本次运行");
        Map<String, Object> finished = readMap(runEvents.get(2).getPayload());
        assertThat(finished)
                .containsEntry("status", "CANCELLED")
                .containsEntry("errorCode", "CANCELLED")
                .containsEntry("errorMessage", "用户已停止本次运行")
                .doesNotContainKeys("resultVersionId", "versionNo");

        // idempotent: a second cancel on the terminal run returns the current status, no new events
        CancelRunVO second = coordinator.cancelRun(APP_ID, RUN_ID);
        assertThat(second.getStatus()).isEqualTo("CANCELLED");
        assertThat(eventsFor(RUN_ID)).hasSize(3);
        verify(runMapper, times(1)).cancelQueued(eq(RUN_ID), anyString(), any(Date.class));
        verify(runMapper, never()).updateById(any(AppRunDO.class));
        verify(versionService, never()).saveVersion(any(), anyString(), anyString(), anyString());
        assertThat(rootRestores).isEmpty();
        verifyNoInteractions(previewService);
        assertThat(messages).isEmpty();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void cancelTerminalRunIsANoOpReturningTheCurrentStatus() {
        seedRun(RUN_ID, APP_ID, "FAILED", null);
        runs.get(RUN_ID).setErrorCode("B020002");

        CancelRunVO result = coordinator.cancelRun(APP_ID, RUN_ID);

        assertThat(result.getRunId()).isEqualTo(RUN_ID);
        assertThat(result.getStatus()).isEqualTo("FAILED");
        verify(runMapper, never()).cancelQueued(anyString(), anyString(), any(Date.class));
        verify(runMapper, never()).updateById(any(AppRunDO.class));
        verifyNoInteractions(eventMapper, previewService);
        assertThat(rootRestores).isEmpty();
    }

    @Test
    void cancelOrphanedActiveRunWithoutExecutionHandleForceCancelsIt() {
        seedRun(RUN_ID, APP_ID, "RUNNING", null);

        CancelRunVO result = coordinator.cancelRun(APP_ID, RUN_ID);

        assertThat(result.getStatus()).isEqualTo("CANCELLED");
        AppRunDO run = runs.get(RUN_ID);
        assertThat(run.getStatus()).isEqualTo("CANCELLED");
        assertThat(run.getPhase()).isEqualTo("DONE");
        assertThat(run.getErrorCode()).isEqualTo("CANCELLED");
        assertThat(run.getEndTime()).isNotNull();
        List<AppRunEventDO> runEvents = eventsFor(RUN_ID);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(readMap(runEvents.get(2).getPayload()))
                .containsEntry("status", "CANCELLED")
                .containsEntry("errorCode", "CANCELLED");
        verify(runMapper).updateById(any(AppRunDO.class));
        verify(runMapper, never()).cancelQueued(anyString(), anyString(), any(Date.class));
        verify(versionService, never()).saveVersion(any(), anyString(), anyString(), anyString());
        assertThat(rootRestores).isEmpty();
        verifyNoInteractions(previewService);
        assertThat(messages).isEmpty();
    }

    @Test
    void cancelRunningRunDisposesTheStreamRestoresBaselineAndPersistsPartialAssistantMessage() throws Exception {
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();
        stubAgentEvents(sink.asFlux());
        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("做一个待办"));
        String runId = submitted.getRunId();
        assertThat(tasks).hasSize(1);
        Thread worker = new Thread(tasks.get(0), "app-run-worker");
        worker.start();
        try {
            awaitRunStatus(runId, "RUNNING", 5000);
            assertThat(sink.tryEmitNext(textDelta("部分产出内容")).isSuccess()).isTrue();
            awaitEventType(runId, AppEventType.TEXT_DELTA, 5000);
            // the worker is now blocked on the stream latch; give it a moment to publish the subscription
            Thread.sleep(120);

            CancelRunVO cancel = coordinator.cancelRun(APP_ID, runId);

            assertThat(cancel.getRunId()).isEqualTo(runId);
            assertThat(cancel.getStatus()).as("cancel returns the latest persisted status (race with finalizer allowed)")
                    .isIn("RUNNING", "CANCELLED");
            worker.join(8000);
            assertThat(worker.isAlive()).as("run worker must finish after cancellation").isFalse();
        } finally {
            if (worker.isAlive()) {
                worker.interrupt();
            }
        }

        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("CANCELLED");
        assertThat(run.getPhase()).isEqualTo("DONE");
        assertThat(run.getErrorCode()).isEqualTo("CANCELLED");
        assertThat(run.getErrorMessage()).isEqualTo("用户已停止本次运行");
        assertThat(run.getEndTime()).isNotNull();
        assertThat(run.getResultVersionId()).isNull();
        assertThat(room.getActiveVersionId()).as("active version unchanged on cancel").isEqualTo(V0_ID);
        assertThat(roomUpdates.get()).isZero();
        assertThat(savedVersions).isEmpty();

        // baseline restored (PREPARING check + terminal restore) and preview re-ensured without a run
        assertThat(rootRestores).hasSize(2).allSatisfy(version -> assertThat(version.getId()).isEqualTo(V0_ID));
        assertThat(previewCalls).hasSize(2);
        assertThat(previewCalls.get(0).runId()).isEqualTo(runId);
        assertThat(previewCalls.get(1).runId()).isNull();

        // partial assistant output is preserved and linked to the run
        ChatMessageDO agentMessage = messages.stream()
                .filter(message -> "AGENT".equals(message.getSenderType()))
                .findFirst()
                .orElseThrow();
        assertThat(messages).hasSize(2);
        assertThat(agentMessage.getRoomId()).isEqualTo(APP_ID);
        assertThat(agentMessage.getRunId()).isEqualTo(runId);
        assertThat(agentMessage.getSenderId()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(agentMessage.getContent()).isEqualTo("部分产出内容");
        assertThat(agentMessage.getToolEvents()).isNull();
        assertThat(agentMessage.getCreateTime()).isNotNull();

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(),
                AppEventType.TEXT_DELTA.code(),
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(readMap(runEvents.get(3).getPayload())).containsEntry("text", "部分产出内容");
        assertThat(readMap(runEvents.get(4).getPayload()))
                .containsEntry("code", "CANCELLED")
                .containsEntry("message", "用户已停止本次运行");
        assertThat(readMap(runEvents.get(5).getPayload()))
                .containsEntry("status", "CANCELLED")
                .containsEntry("phase", "DONE");
        assertThat(readMap(runEvents.get(6).getPayload()))
                .containsEntry("status", "CANCELLED")
                .containsEntry("errorCode", "CANCELLED")
                .doesNotContainKey("resultVersionId");

        assertThat(coordinator.isExecuting(runId)).isFalse();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        verify(harnessAgent, timeout(3000).atLeastOnce()).interrupt(any(Msg.class));
        verify(harnessAgent).close();
    }

    // ==================================================================
    // success path
    // ==================================================================

    @Test
    void successfulRunSavesVersionActivatesItEmitsEventsAndPersistsAssistantMessageWithToolEvents() throws Exception {
        stubAgentEvents(Flux.just(
                textDelta("已完成待办应用"),
                toolCallStart("call-1", "app_verify"),
                toolResultTextDelta("call-1", "app_verify", "build ok"),
                toolResultEnd("call-1", "app_verify", ToolResultState.SUCCESS),
                agentEnd()));

        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("做一个待办"));
        String runId = submitted.getRunId();
        assertThat(tasks).hasSize(1);
        tasks.get(0).run();

        // --- run row ---
        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(run.getPhase()).isEqualTo("DONE");
        assertThat(run.getResultVersionId()).isEqualTo(V1_ID);
        assertThat(run.getErrorCode()).isNull();
        assertThat(run.getErrorMessage()).isNull();
        assertThat(run.getStartTime()).isNotNull();
        assertThat(run.getEndTime()).isNotNull();
        assertThat(run.getUpdatedTime()).isNotNull();
        JsonNode verification = JSON.readTree(run.getVerification());
        assertThat(verification.path("buildOk").asBoolean()).isTrue();
        assertThat(verification.path("previewOk").asBoolean()).isTrue();
        assertThat(verification.path("pageErrors").asInt()).isZero();
        assertThat(verification.path("summary").asText()).contains("验证通过");
        VerifyResult parsedVerification = coordinator.verificationOf(runId);
        assertThat(parsedVerification).isNotNull();
        assertThat(parsedVerification.ok()).isTrue();

        // --- version + active pointer ---
        assertThat(savedVersions).hasSize(1);
        SavedVersionCall saved = savedVersions.get(0);
        assertThat(saved.room().getId()).isEqualTo(APP_ID);
        assertThat(saved.baseVersionId()).isEqualTo(V0_ID);
        assertThat(saved.runId()).isEqualTo(runId);
        assertThat(saved.summary()).isEqualTo("已完成待办应用");
        assertThat(room.getActiveVersionId()).isEqualTo(V1_ID);
        assertThat(roomUpdates.get()).isEqualTo(1);

        // --- assistant message with text + tool events ---
        assertThat(messages).hasSize(2);
        ChatMessageDO userMessage = messages.get(0);
        ChatMessageDO agentMessage = messages.get(1);
        assertThat(userMessage.getSenderType()).isEqualTo("USER");
        assertThat(agentMessage.getSenderType()).isEqualTo("AGENT");
        assertThat(agentMessage.getRoomId()).isEqualTo(APP_ID);
        assertThat(agentMessage.getRunId()).isEqualTo(runId);
        assertThat(agentMessage.getSenderId()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(agentMessage.getContent()).isEqualTo("已完成待办应用");
        assertThat(agentMessage.getToolEvents()).isNotBlank();
        JsonNode toolEvents = JSON.readTree(agentMessage.getToolEvents());
        assertThat(toolEvents.isArray()).isTrue();
        assertThat(toolEvents).hasSize(2);
        assertThat(toolEvents.get(0).path("type").asText()).isEqualTo("tool_use");
        assertThat(toolEvents.get(0).path("agentId").asText()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(toolEvents.get(0).path("payload").path("tool").asText()).isEqualTo("app_verify");
        assertThat(toolEvents.get(0).path("payload").path("toolCallId").asText()).isEqualTo("call-1");
        assertThat(toolEvents.get(1).path("type").asText()).isEqualTo("tool_result");
        assertThat(toolEvents.get(1).path("payload").path("tool").asText()).isEqualTo("app_verify");
        assertThat(toolEvents.get(1).path("payload").path("ok").asBoolean()).isTrue();
        assertThat(toolEvents.get(1).path("payload").path("summary").asText()).isEqualTo("build ok");

        // --- persisted event sequence ---
        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(),   // QUEUED
                AppEventType.RUN_STATUS.code(),   // PREPARING
                AppEventType.RUN_STATUS.code(),   // RUNNING
                AppEventType.TEXT_DELTA.code(),
                AppEventType.TOOL_USE.code(),
                AppEventType.TOOL_RESULT.code(),
                AppEventType.RUN_STATUS.code(),   // VERIFYING
                AppEventType.VERIFY_RESULT.code(),
                AppEventType.RUN_STATUS.code(),   // SAVING
                AppEventType.VERSION_CREATED.code(),
                AppEventType.RUN_STATUS.code(),   // SUCCEEDED
                AppEventType.RUN_FINISHED.code());
        assertThat(runEvents).allSatisfy(event -> {
            assertThat(event.getAppId()).isEqualTo(APP_ID);
            assertThat(event.getAgentId()).isEqualTo(BUILDER_AGENT_ID);
            assertThat(event.getAgentName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        });
        assertThat(readMap(runEvents.get(0).getPayload())).containsEntry("status", "QUEUED");
        assertThat(readMap(runEvents.get(1).getPayload()))
                .containsEntry("status", "PREPARING")
                .containsEntry("phase", "PREPARING_SANDBOX");
        assertThat(readMap(runEvents.get(2).getPayload()))
                .containsEntry("status", "RUNNING")
                .containsEntry("phase", "BUILDING");
        assertThat(readMap(runEvents.get(3).getPayload())).containsEntry("text", "已完成待办应用");
        assertThat(readMap(runEvents.get(4).getPayload()))
                .containsEntry("tool", "app_verify")
                .containsEntry("toolCallId", "call-1")
                .containsEntry("summary", "调用工具 app_verify");
        assertThat(readMap(runEvents.get(5).getPayload()))
                .containsEntry("tool", "app_verify")
                .containsEntry("toolCallId", "call-1")
                .containsEntry("ok", true)
                .containsEntry("state", "SUCCESS")
                .containsEntry("summary", "build ok");
        assertThat(readMap(runEvents.get(6).getPayload()))
                .containsEntry("status", "VERIFYING")
                .containsEntry("phase", "VERIFYING")
                .containsEntry("message", "正在执行平台最终验证");
        Map<String, Object> gatePayload = readMap(runEvents.get(7).getPayload());
        assertThat(gatePayload)
                .containsEntry("origin", "gate")
                .containsEntry("buildOk", true)
                .containsEntry("previewOk", true)
                .containsEntry("pageErrors", 0)
                .doesNotContainKey("tool");
        assertThat(String.valueOf(gatePayload.get("summary"))).contains("验证通过");
        assertThat(readMap(runEvents.get(8).getPayload()))
                .containsEntry("status", "SAVING")
                .containsEntry("phase", "SAVING");
        assertThat(readMap(runEvents.get(9).getPayload()))
                .containsEntry("versionId", V1_ID)
                .containsEntry("versionNo", 1)
                .containsEntry("summary", "已完成待办应用");
        assertThat(readMap(runEvents.get(10).getPayload()))
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("phase", "DONE")
                .containsEntry("message", "应用已保存为版本 v1");
        Map<String, Object> finishedPayload = readMap(runEvents.get(11).getPayload());
        assertThat(finishedPayload)
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("resultVersionId", V1_ID)
                .containsEntry("versionNo", 1)
                .doesNotContainKeys("errorCode", "errorMessage");

        // --- runtime / lock / cleanup ---
        assertThat(rootRestores).hasSize(1);
        assertThat(rootRestores.get(0).getId()).isEqualTo(V0_ID);
        assertThat(previewCalls).hasSize(2);
        assertThat(previewCalls).allSatisfy(call -> {
            assertThat(call.appId()).isEqualTo(APP_ID);
            assertThat(call.userId()).isEqualTo(USER_ID);
            assertThat(call.runId()).isEqualTo(runId);
        });
        assertThat(activeFileRestores).isEmpty();
        assertThat(coordinator.isExecuting(runId)).isFalse();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        verify(harnessAgent).close();
        verify(harnessAgent, never()).interrupt(any(Msg.class));
    }

    // ==================================================================
    // failure paths
    // ==================================================================

    @Test
    void gateFailureKeepsActiveVersionRestoresBaselineAndEmitsFailureEvents() throws Exception {
        stubAgentEvents(Flux.just(textDelta("生成了半成品")));
        gateResult = VerifyResult.builder()
                .buildOk(true)
                .previewOk(true)
                .consoleAvailable(true)
                .consoleErrors(0)
                .pageErrors(1)
                .failedRequests(0)
                .summary("检测到 1 个页面运行时错误（pageerror），请修复后重试")
                .pageErrorMessages(List.of("TypeError: boom at C:\\orca\\hh_coder\\workspace\\x\\src\\App.tsx"))
                .durationMs(30L)
                .build();

        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("做一个待办"));
        String runId = submitted.getRunId();
        tasks.get(0).run();

        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getPhase()).isEqualTo("DONE");
        assertThat(run.getErrorCode()).isEqualTo(AppErrorCode.APP_VERIFICATION_FAILED.code());
        assertThat(run.getErrorMessage()).contains("平台验证未通过").contains("pageerror");
        assertThat(run.getResultVersionId()).isNull();
        assertThat(run.getEndTime()).isNotNull();
        assertThat(run.getVerification()).contains("\"pageErrors\":1").contains("\"buildOk\":true");
        VerifyResult verification = coordinator.verificationOf(runId);
        assertThat(verification).isNotNull();
        assertThat(verification.ok()).isFalse();
        assertThat(verification.getPageErrors()).isEqualTo(1);
        assertThat(verification.getPageErrorMessages()).hasSize(1);

        // baseline untouched: no version saved, active pointer unchanged, root restored twice
        assertThat(savedVersions).isEmpty();
        assertThat(room.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(roomUpdates.get()).isZero();
        assertThat(rootRestores).hasSize(2).allSatisfy(version -> assertThat(version.getId()).isEqualTo(V0_ID));
        assertThat(previewCalls).hasSize(2);
        assertThat(previewCalls.get(0).runId()).isEqualTo(runId);
        assertThat(previewCalls.get(1).runId()).isNull();

        // partial assistant output preserved
        assertThat(messages).hasSize(2);
        ChatMessageDO agentMessage = messages.get(1);
        assertThat(agentMessage.getSenderType()).isEqualTo("AGENT");
        assertThat(agentMessage.getContent()).isEqualTo("生成了半成品");
        assertThat(agentMessage.getRunId()).isEqualTo(runId);

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(),
                AppEventType.TEXT_DELTA.code(),
                AppEventType.RUN_STATUS.code(),   // VERIFYING
                AppEventType.VERIFY_RESULT.code(),
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(readMap(runEvents.get(4).getPayload())).containsEntry("status", "VERIFYING");
        Map<String, Object> verifyPayload = readMap(runEvents.get(5).getPayload());
        assertThat(verifyPayload)
                .containsEntry("origin", "gate")
                .containsEntry("buildOk", true)
                .containsEntry("previewOk", true)
                .containsEntry("pageErrors", 1);
        assertThat(String.valueOf(verifyPayload.get("summary"))).contains("pageerror");
        @SuppressWarnings("unchecked")
        List<String> pageErrorMessages = (List<String>) verifyPayload.get("pageErrorMessages");
        assertThat(pageErrorMessages).singleElement().satisfies(message ->
                assertThat(message).doesNotContain("hh_coder").contains("[workspace]"));
        assertThat(readMap(runEvents.get(6).getPayload()))
                .containsEntry("code", "B020002")
                .containsEntry("message", run.getErrorMessage());
        assertThat(readMap(runEvents.get(7).getPayload()))
                .containsEntry("status", "FAILED")
                .containsEntry("phase", "DONE");
        Map<String, Object> finishedPayload = readMap(runEvents.get(8).getPayload());
        assertThat(finishedPayload)
                .containsEntry("status", "FAILED")
                .containsEntry("errorCode", "B020002")
                .doesNotContainKeys("resultVersionId", "versionNo");

        assertThat(coordinator.isExecuting(runId)).isFalse();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        verify(harnessAgent, timeout(3000).atLeastOnce()).interrupt(any(Msg.class));
        verify(harnessAgent).close();
    }

    @Test
    void preparingFailureFailsWithTheServiceErrorCodeBeforeBuildingTheAgent() {
        doThrow(new ServiceException("恢复应用版本失败：snapshot missing", AppErrorCode.APP_SNAPSHOT_FAILED))
                .doNothing()
                .when(versionService).ensureAppRootMatchesVersion(any(ChatRoomDO.class), any(AppVersionDO.class));

        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("做一个待办"));
        String runId = submitted.getRunId();
        tasks.get(0).run();

        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getErrorCode()).isEqualTo(AppErrorCode.APP_SNAPSHOT_FAILED.code());
        assertThat(run.getErrorMessage()).contains("恢复应用版本失败").contains("snapshot missing");
        assertThat(run.getResultVersionId()).isNull();
        assertThat(savedVersions).isEmpty();
        assertThat(room.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(roomUpdates.get()).isZero();

        // first ensure failed (PREPARING), second was the baseline restore attempt; preview only
        // ensured by the terminal restore path (no run id)
        verify(versionService, times(2)).ensureAppRootMatchesVersion(any(ChatRoomDO.class), eq(v0));
        assertThat(previewCalls).hasSize(1);
        assertThat(previewCalls.get(0).runId()).isNull();
        assertThat(agentBuilds.get()).as("agent is never built when preparation fails").isZero();
        verify(agentBuilder, never()).build(any(), anyString(), any());
        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).getSenderType()).isEqualTo("USER");

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(),
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(readMap(runEvents.get(2).getPayload()))
                .containsEntry("code", "B020003")
                .containsEntry("message", run.getErrorMessage());
        assertThat(readMap(runEvents.get(4).getPayload()))
                .containsEntry("status", "FAILED")
                .containsEntry("errorCode", "B020003");
        verify(harnessAgent, never()).close();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        assertThat(coordinator.isExecuting(runId)).isFalse();
    }

    @Test
    void runTimeoutDisposesTheStreamFailsWithTimedOutAndRestoresBaseline() throws Exception {
        properties.setRunTimeout(Duration.ofMillis(150));
        stubAgentEvents(Flux.never());

        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("慢任务"));
        String runId = submitted.getRunId();
        long start = System.currentTimeMillis();
        tasks.get(0).run();
        long elapsed = System.currentTimeMillis() - start;

        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("TIMED_OUT");
        assertThat(run.getPhase()).isEqualTo("DONE");
        assertThat(run.getErrorCode()).isEqualTo("TIMED_OUT");
        assertThat(run.getErrorMessage()).contains("运行超时");
        assertThat(run.getEndTime()).isNotNull();
        assertThat(run.getResultVersionId()).isNull();
        assertThat(elapsed).as("timeout path must not wait 15 minutes / the full baseline").isLessThan(5000L);
        assertThat(savedVersions).isEmpty();
        assertThat(room.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(roomUpdates.get()).isZero();
        assertThat(rootRestores).hasSize(2).allSatisfy(version -> assertThat(version.getId()).isEqualTo(V0_ID));
        assertThat(previewCalls).hasSize(2);
        assertThat(previewCalls.get(0).runId()).isEqualTo(runId);
        assertThat(previewCalls.get(1).runId()).isNull();
        assertThat(messages).as("no text and no tools -> no assistant message").hasSize(1);

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(),
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(readMap(runEvents.get(3).getPayload())).containsEntry("code", "TIMED_OUT");
        assertThat(readMap(runEvents.get(5).getPayload()))
                .containsEntry("status", "TIMED_OUT")
                .containsEntry("errorCode", "TIMED_OUT")
                .doesNotContainKeys("resultVersionId", "versionNo");

        verify(harnessAgent, timeout(3000).atLeastOnce()).interrupt(any(Msg.class));
        verify(harnessAgent).close();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        assertThat(coordinator.isExecuting(runId)).isFalse();
    }

    @Test
    void streamErrorFailsWithAgentErrorAndRestoresBaseline() {
        stubAgentEvents(Flux.error(new RuntimeException("model endpoint unreachable")));

        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("做一个待办"));
        String runId = submitted.getRunId();
        tasks.get(0).run();

        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getErrorCode()).isEqualTo("AGENT_ERROR");
        assertThat(run.getErrorMessage()).contains("模型调用失败或已中断").contains("model endpoint unreachable");
        assertThat(run.getResultVersionId()).isNull();
        assertThat(savedVersions).isEmpty();
        assertThat(room.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(rootRestores).hasSize(2).allSatisfy(version -> assertThat(version.getId()).isEqualTo(V0_ID));
        assertThat(messages).hasSize(1);

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(),
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(readMap(runEvents.get(3).getPayload())).containsEntry("code", "AGENT_ERROR");
        assertThat(readMap(runEvents.get(5).getPayload()))
                .containsEntry("status", "FAILED")
                .containsEntry("errorCode", "AGENT_ERROR");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        assertThat(coordinator.isExecuting(runId)).isFalse();
    }

    @Test
    void exceedingTheToolCallLimitStopsTheRunAndFailsWithToolCallLimit() throws Exception {
        properties.setMaxToolCalls(2);
        stubAgentEvents(Flux.just(
                toolCallStart("call-1", "app_verify"),
                toolCallStart("call-2", "app_verify"),
                toolCallStart("call-3", "app_verify"),
                textDelta("should be ignored after the limit"),
                agentEnd()));

        SubmitRunVO submitted = coordinator.submitRun(APP_ID, request("疯狂调用工具"));
        String runId = submitted.getRunId();
        tasks.get(0).run();

        AppRunDO run = runs.get(runId);
        assertThat(run.getStatus()).isEqualTo("FAILED");
        assertThat(run.getErrorCode()).isEqualTo("TOOL_CALL_LIMIT");
        assertThat(run.getErrorMessage()).contains("工具调用次数超过上限").contains("2");
        assertThat(run.getResultVersionId()).isNull();
        assertThat(savedVersions).isEmpty();
        assertThat(room.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(rootRestores).hasSize(2);
        assertThat(previewCalls).hasSize(2);
        assertThat(previewCalls.get(1).runId()).isNull();

        List<AppRunEventDO> runEvents = eventsFor(runId);
        assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_STATUS.code(),
                AppEventType.TOOL_USE.code(), AppEventType.TOOL_USE.code(),
                AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
        assertThat(runEvents).noneMatch(event -> AppEventType.TEXT_DELTA.code().equals(event.getType()));
        assertThat(readMap(runEvents.get(5).getPayload())).containsEntry("code", "TOOL_CALL_LIMIT");
        assertThat(readMap(runEvents.get(7).getPayload()))
                .containsEntry("status", "FAILED")
                .containsEntry("errorCode", "TOOL_CALL_LIMIT");

        // tool-only assistant message is still persisted for the transcript
        assertThat(messages).hasSize(2);
        ChatMessageDO agentMessage = messages.get(1);
        assertThat(agentMessage.getContent()).isEmpty();
        assertThat(JSON.readTree(agentMessage.getToolEvents())).hasSize(2);
        assertThat(coordinator.isExecuting(runId)).isFalse();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    // ==================================================================
    // restart recovery
    // ==================================================================

    @Test
    void recoverInterruptedRunsMarksFailedRestoresActiveFilesAndEmitsServerRestartedEvents() {
        AppRunDO queued = AppRunDO.builder()
                .id("run-q").roomId("app-a").userId(USER_ID).agentId(BUILDER_AGENT_ID).prompt("排队中")
                .status("QUEUED").phase("QUEUED").baseVersionId(V0_ID).createTime(new Date()).updatedTime(new Date()).build();
        AppRunDO running = AppRunDO.builder()
                .id("run-r").roomId("app-b").userId(USER_ID).agentId(BUILDER_AGENT_ID).prompt("运行中")
                .status("RUNNING").phase("BUILDING").baseVersionId(V0_ID).createTime(new Date()).updatedTime(new Date()).build();
        AppRunDO terminal = AppRunDO.builder()
                .id("run-done").roomId("app-c").userId(USER_ID).prompt("已完成")
                .status("SUCCEEDED").phase("DONE").createTime(new Date()).endTime(new Date()).build();
        runs.put(queued.getId(), queued);
        runs.put(running.getId(), running);
        runs.put(terminal.getId(), terminal);
        ChatRoomDO roomA = ChatRoomDO.builder().id("app-a").ownerId(USER_ID).roomType("APP").activeVersionId(V0_ID).deleted(0).build();
        ChatRoomDO roomB = ChatRoomDO.builder().id("app-b").ownerId(USER_ID).roomType("APP").activeVersionId(V0_ID).deleted(0).build();
        when(runMapper.selectAllActive()).thenReturn(List.of(copyRun(queued), copyRun(running)));
        when(roomMapper.selectById("app-a")).thenReturn(roomA);
        when(roomMapper.selectById("app-b")).thenReturn(roomB);
        // restoring one room fails: recovery must still mark the run failed, emit events and continue
        doThrow(new ServiceException("restore failed", AppErrorCode.APP_SNAPSHOT_FAILED))
                .when(versionService).ensureActiveFiles(roomB);

        coordinator.recoverInterruptedRuns();

        for (String runId : List.of("run-q", "run-r")) {
            AppRunDO recovered = runs.get(runId);
            assertThat(recovered.getStatus()).as(runId).isEqualTo("FAILED");
            assertThat(recovered.getPhase()).isEqualTo("DONE");
            assertThat(recovered.getErrorCode()).isEqualTo("SERVER_RESTARTED");
            assertThat(recovered.getErrorMessage()).isEqualTo("服务重启，运行已中断，请重新提交需求");
            assertThat(recovered.getEndTime()).isNotNull();
            assertThat(recovered.getUpdatedTime()).isNotNull();
            assertThat(recovered.getResultVersionId()).isNull();

            List<AppRunEventDO> runEvents = eventsFor(runId);
            assertThat(runEvents).extracting(AppRunEventDO::getSeq).containsExactly(1, 2, 3);
            assertThat(runEvents).extracting(AppRunEventDO::getType).containsExactly(
                    AppEventType.ERROR.code(), AppEventType.RUN_STATUS.code(), AppEventType.RUN_FINISHED.code());
            assertThat(runEvents).allSatisfy(event -> {
                assertThat(event.getAgentId()).isEqualTo(BUILDER_AGENT_ID);
                assertThat(event.getAgentName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
            });
            assertThat(readMap(runEvents.get(0).getPayload()))
                    .containsEntry("code", "SERVER_RESTARTED")
                    .containsEntry("message", "服务重启，运行已中断，请重新提交需求");
            assertThat(readMap(runEvents.get(1).getPayload()))
                    .containsEntry("status", "FAILED")
                    .containsEntry("phase", "DONE")
                    .containsEntry("message", "服务重启，运行已中断，请重新提交需求");
            assertThat(readMap(runEvents.get(2).getPayload()))
                    .containsEntry("status", "FAILED")
                    .containsEntry("errorCode", "SERVER_RESTARTED")
                    .containsEntry("errorMessage", "服务重启，运行已中断，请重新提交需求")
                    .doesNotContainKeys("resultVersionId", "versionNo");
        }
        // terminal runs are never touched
        assertThat(runs.get("run-done").getStatus()).isEqualTo("SUCCEEDED");
        assertThat(eventsFor("run-done")).isEmpty();

        // active version files restored for each affected app, even though one restore failed
        verify(versionService).ensureActiveFiles(roomA);
        verify(versionService).ensureActiveFiles(roomB);
        assertThat(activeFileRestores).containsExactly(roomA);
        verify(versionService, never()).saveVersion(any(), anyString(), anyString(), anyString());
        verifyNoInteractions(previewService);
        assertThat(roomUpdates.get()).isZero();

        // a second recovery pass with no active runs is a no-op
        when(runMapper.selectAllActive()).thenReturn(List.of());
        coordinator.recoverInterruptedRuns();
        assertThat(events).hasSize(6);
        verify(versionService, times(1)).ensureActiveFiles(roomA);
        verify(versionService, times(1)).ensureActiveFiles(roomB);
    }

    @Test
    void recoverInterruptedRunsSurvivesAScanFailureAndEmptyState() {
        doThrow(new RuntimeException("db down")).when(runMapper).selectAllActive();

        coordinator.recoverInterruptedRuns();

        verify(versionService, never()).ensureActiveFiles(any());
        verify(runMapper, never()).updateById(any(AppRunDO.class));
        assertThat(events).isEmpty();

        doReturn(List.of()).when(runMapper).selectAllActive();
        coordinator.recoverInterruptedRuns();
        verify(runMapper, never()).updateById(any(AppRunDO.class));
        verify(versionService, never()).ensureActiveFiles(any());
        assertThat(events).isEmpty();
    }

    // ==================================================================
    // queries / mapping
    // ==================================================================

    @Test
    void getRunDetailRejectsMissingOrForeignRunsWithA020006() {
        seedRun("run-other", "other-app", "SUCCEEDED", null);
        seedRun(RUN_ID, APP_ID, "SUCCEEDED", null);

        assertThatThrownBy(() -> coordinator.getRunDetail(APP_ID, "run-missing"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> {
                    assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020006");
                    assertThat(((ServiceException) ex).getErrorMessage()).isEqualTo("运行记录不存在");
                });
        assertThatThrownBy(() -> coordinator.getRunDetail(APP_ID, "run-other"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020006"));
        assertThatThrownBy(() -> coordinator.getRunDetail(APP_ID, "  "))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020006"));

        AppRunVO detail = coordinator.getRunDetail(APP_ID, RUN_ID);
        assertThat(detail.getRunId()).isEqualTo(RUN_ID);
        assertThat(detail.getAppId()).isEqualTo(APP_ID);
    }

    @Test
    void getRunDetailAndStreamRequireAnOwnedApp() {
        when(roomMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> coordinator.getRunDetail(APP_ID, RUN_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> coordinator.requireRunForStream(APP_ID, RUN_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> coordinator.listRunEvents(APP_ID, RUN_ID, 0, 100))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> coordinator.cancelRun(APP_ID, RUN_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        verifyNoInteractions(runMapper, eventMapper, versionService, previewService);
    }

    @Test
    void listRunsClampsTheLimitQueriesByRoomAndMapsNewestFirst() {
        Date older = new Date(1_000L);
        Date newer = new Date(2_000L);
        AppRunDO newerRun = AppRunDO.builder().id("run-new").roomId(APP_ID).userId(USER_ID).prompt("新")
                .status("SUCCEEDED").phase("DONE").baseVersionId(V0_ID).resultVersionId(V1_ID)
                .verification("{\"buildOk\":true,\"previewOk\":true,\"pageErrors\":0,\"summary\":\"验证通过\"}")
                .errorCode(null).modelName("gpt-4o-mini").createTime(newer).startTime(newer).endTime(newer).build();
        AppRunDO olderRun = AppRunDO.builder().id("run-old").roomId(APP_ID).userId(USER_ID).prompt("旧")
                .status("FAILED").phase("DONE").errorCode("B020002").errorMessage("平台验证未通过")
                .verification("{\"buildOk\":true,\"previewOk\":true,\"pageErrors\":1,\"summary\":\"bad\"}")
                .createTime(older).endTime(older).build();
        when(runMapper.selectList(any())).thenReturn(List.of(newerRun, olderRun));

        List<AppRunVO> result = coordinator.listRuns(APP_ID, 500);

        assertThat(result).hasSize(2);
        assertThat(result.get(0).getRunId()).isEqualTo("run-new");
        assertThat(result.get(0).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(result.get(0).getResultVersionId()).isEqualTo(V1_ID);
        assertThat(result.get(0).getResultVersionNo()).isEqualTo(1);
        assertThat(result.get(0).getVerification().ok()).isTrue();
        assertThat(result.get(0).getModelName()).isEqualTo("gpt-4o-mini");
        assertThat(result.get(1).getRunId()).isEqualTo("run-old");
        assertThat(result.get(1).getStatus()).isEqualTo("FAILED");
        assertThat(result.get(1).getErrorCode()).isEqualTo("B020002");
        assertThat(result.get(1).getResultVersionId()).isNull();
        assertThat(result.get(1).getResultVersionNo()).isNull();
        assertThat(result.get(1).getVerification()).isNotNull();
        assertThat(result.get(1).getVerification().getPageErrors()).isEqualTo(1);
        assertThat(result.get(1).getVerification().ok()).isFalse();

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(runMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("room_id =", "ORDER BY create_time DESC");
        // the limit is clamped to 100 (the parameter map carries the filtered room id)
        assertThat(sql).contains("LIMIT 100");
        assertThat(((com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?>) captor.getValue())
                .getParamNameValuePairs().values()).contains(APP_ID);

        coordinator.listRuns(APP_ID, 0);
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper> lowerCaptor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.Wrapper.class);
        verify(runMapper, times(2)).selectList(lowerCaptor.capture());
        assertThat(lowerCaptor.getValue().getSqlSegment()).contains("LIMIT 1");
        verify(runMapper, never()).selectActiveByRoom(anyString());
    }

    @Test
    void listRunEventsDelegatesToTheEventLogAfterOwnershipChecks() {
        seedRun(RUN_ID, APP_ID, "RUNNING", null);
        eventService.append(APP_ID, RUN_ID, AppEventType.RUN_STATUS, BUILDER_AGENT_ID,
                AppConstants.BUILDER_AGENT_NAME, Map.of("status", "RUNNING"));
        eventService.append(APP_ID, RUN_ID, AppEventType.TEXT_DELTA, BUILDER_AGENT_ID,
                AppConstants.BUILDER_AGENT_NAME, Map.of("text", "增量"));
        eventService.append(APP_ID, RUN_ID, AppEventType.RUN_FINISHED, BUILDER_AGENT_ID,
                AppConstants.BUILDER_AGENT_NAME, Map.of("status", "SUCCEEDED"));

        List<AppRunEventVO> all = coordinator.listRunEvents(APP_ID, RUN_ID, 0, 100);
        assertThat(all).extracting(AppRunEventVO::getSeq).containsExactly(1, 2, 3);
        assertThat(all).extracting(AppRunEventVO::getType)
                .containsExactly("run_status", "text_delta", "run_finished");

        List<AppRunEventVO> after = coordinator.listRunEvents(APP_ID, RUN_ID, 1, 100);
        assertThat(after).extracting(AppRunEventVO::getSeq).containsExactly(2, 3);

        AppRunVO streamView = coordinator.requireRunForStream(APP_ID, RUN_ID);
        assertThat(streamView.getRunId()).isEqualTo(RUN_ID);
        assertThat(streamView.getStatus()).isEqualTo("RUNNING");

        assertThatThrownBy(() -> coordinator.listRunEvents(APP_ID, "run-other", 0, 100))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020006"));
        assertThatThrownBy(() -> coordinator.requireRunForStream(APP_ID, "run-missing"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020006"));
    }

    @Test
    void toRunVOMapsVerificationJsonAndResultVersionNo() {
        Date created = new Date(1_000L);
        Date started = new Date(2_000L);
        Date ended = new Date(3_000L);
        AppRunDO run = AppRunDO.builder()
                .id(RUN_ID).roomId(APP_ID).userId(USER_ID).agentId(BUILDER_AGENT_ID)
                .prompt("做一个待办").status("FAILED").phase("DONE").baseVersionId(V0_ID)
                .resultVersionId(V1_ID).modelName("gpt-4o-mini").errorCode("B020002")
                .errorMessage("平台验证未通过：pageerror")
                .verification("{\"buildOk\":true,\"previewOk\":true,\"consoleAvailable\":true,"
                        + "\"consoleErrors\":1,\"pageErrors\":2,\"failedRequests\":0,"
                        + "\"summary\":\"检测到 2 个页面运行时错误\",\"durationMs\":30}")
                .createTime(created).startTime(started).endTime(ended).build();

        AppRunVO vo = coordinator.toRunVO(run);

        assertThat(vo.getId()).isEqualTo(RUN_ID);
        assertThat(vo.getRunId()).isEqualTo(RUN_ID);
        assertThat(vo.getAppId()).isEqualTo(APP_ID);
        assertThat(vo.getPrompt()).isEqualTo("做一个待办");
        assertThat(vo.getStatus()).isEqualTo("FAILED");
        assertThat(vo.getPhase()).isEqualTo("DONE");
        assertThat(vo.getBaseVersionId()).isEqualTo(V0_ID);
        assertThat(vo.getResultVersionId()).isEqualTo(V1_ID);
        assertThat(vo.getResultVersionNo()).isEqualTo(1);
        assertThat(vo.getErrorCode()).isEqualTo("B020002");
        assertThat(vo.getErrorMessage()).isEqualTo("平台验证未通过：pageerror");
        assertThat(vo.getModelName()).isEqualTo("gpt-4o-mini");
        assertThat(vo.getCreateTime()).isEqualTo(created);
        assertThat(vo.getStartTime()).isEqualTo(started);
        assertThat(vo.getEndTime()).isEqualTo(ended);
        assertThat(vo.getVerification()).isNotNull();
        assertThat(vo.getVerification().isBuildOk()).isTrue();
        assertThat(vo.getVerification().isPreviewOk()).isTrue();
        assertThat(vo.getVerification().getPageErrors()).isEqualTo(2);
        assertThat(vo.getVerification().getConsoleErrors()).isEqualTo(1);
        assertThat(vo.getVerification().getSummary()).contains("2 个页面运行时错误");
        assertThat(vo.getVerification().getDurationMs()).isEqualTo(30L);
        verify(versionMapper).selectById(V1_ID);
    }

    @Test
    void toRunVOToleratesMalformedVerificationAndUnknownResultVersion() {
        AppRunDO malformed = AppRunDO.builder()
                .id("run-bad").roomId(APP_ID).status("QUEUED").verification("{not-json")
                .createTime(new Date()).build();
        AppRunVO first = coordinator.toRunVO(malformed);
        assertThat(first.getVerification()).isNull();
        assertThat(first.getResultVersionId()).isNull();
        assertThat(first.getResultVersionNo()).isNull();
        assertThat(first.getRunId()).isEqualTo("run-bad");

        AppRunDO unknownVersion = AppRunDO.builder()
                .id("run-unknown").roomId(APP_ID).status("SUCCEEDED").resultVersionId("v-missing")
                .createTime(new Date()).build();
        AppRunVO second = coordinator.toRunVO(unknownVersion);
        assertThat(second.getResultVersionId()).isEqualTo("v-missing");
        assertThat(second.getResultVersionNo()).isNull();
        verify(versionMapper).selectById("v-missing");
    }

    @Test
    void buildOnlyDelegatesToTheVerificationService() {
        com.hh.ai.app.model.BuildResult build = new com.hh.ai.app.model.BuildResult(true, 0, "ok", false, 12L);
        when(verificationService.runBuild(room)).thenReturn(build);

        assertThat(coordinator.buildOnly(room)).isSameAs(build);
        verify(verificationService).runBuild(room);
    }

    // ==================================================================
    // helpers
    // ==================================================================

    private void stubAgentEvents(Flux<AgentEvent> stream) {
        harnessAgent = mock(HarnessAgent.class);
        when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(stream);
    }

    private static VerifyResult passingGate() {
        return VerifyResult.builder()
                .buildOk(true)
                .previewOk(true)
                .consoleAvailable(true)
                .consoleErrors(0)
                .pageErrors(0)
                .failedRequests(0)
                .summary("验证通过：构建成功、预览 HTTP 200、无致命页面错误")
                .durationMs(50L)
                .build();
    }

    private static SubmitRunRequest request(String prompt) {
        SubmitRunRequest request = new SubmitRunRequest();
        request.setPrompt(prompt);
        return request;
    }

    private void seedRun(String runId, String roomId, String status, String clientRequestId) {
        Date now = new Date();
        runs.put(runId, AppRunDO.builder()
                .id(runId)
                .roomId(roomId)
                .userId(USER_ID)
                .agentId(BUILDER_AGENT_ID)
                .prompt("历史需求")
                .clientRequestId(clientRequestId)
                .status(status)
                .phase("QUEUED")
                .baseVersionId(V0_ID)
                .modelConfigId(MODEL_ID)
                .modelName("gpt-4o-mini")
                .createTime(now)
                .updatedTime(now)
                .build());
    }

    private void awaitRunStatus(String runId, String expectedStatus, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            AppRunDO run = runs.get(runId);
            if (run != null && expectedStatus.equals(run.getStatus())) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("run " + runId + " did not reach " + expectedStatus + "; current="
                + (runs.get(runId) == null ? null : runs.get(runId).getStatus()));
    }

    private void awaitEventType(String runId, AppEventType type, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (eventsFor(runId).stream().anyMatch(event -> type.code().equals(event.getType()))) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("event " + type.code() + " not emitted for run " + runId);
    }

    private List<AppRunEventDO> eventsFor(String runId) {
        List<AppRunEventDO> result = new ArrayList<>(events.stream()
                .filter(event -> runId.equals(event.getRunId()))
                .toList());
        result.sort(Comparator.comparingInt(AppRunEventDO::getSeq));
        return result;
    }

    private static Map<String, Object> readMap(String json) {
        try {
            return JSON.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {
            });
        } catch (Exception ex) {
            throw new AssertionError("invalid JSON payload: " + json, ex);
        }
    }

    private static boolean isActive(String status) {
        AppRunStatus parsed = AppRunStatus.parse(status);
        return parsed != null && parsed.isActive();
    }

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }

    private void withLockHeldByAnotherThread(String appId, Runnable action) throws Exception {
        ReentrantLock lock = lockRegistry.lockFor(appId);
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            lock.lock();
            acquired.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } finally {
                lock.unlock();
            }
        }, "lock-holder");
        holder.start();
        assertThat(acquired.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            action.run();
        } finally {
            release.countDown();
            holder.join(5000);
        }
    }

    private static AgentEvent textDelta(String text) {
        return new TextBlockDeltaEvent("reply-1", "block-1", text);
    }

    private static AgentEvent toolCallStart(String toolCallId, String toolName) {
        return new ToolCallStartEvent("reply-1", toolCallId, toolName);
    }

    private static AgentEvent toolResultTextDelta(String toolCallId, String toolName, String delta) {
        return new ToolResultTextDeltaEvent("reply-1", toolCallId, toolName, delta);
    }

    private static AgentEvent toolResultEnd(String toolCallId, String toolName, ToolResultState state) {
        return new ToolResultEndEvent("reply-1", toolCallId, toolName, state);
    }

    private static AgentEvent agentEnd() {
        return new AgentEndEvent("reply-1");
    }

    private static AppRunDO copyRun(AppRunDO source) {
        if (source == null) {
            return null;
        }
        return AppRunDO.builder()
                .id(source.getId())
                .roomId(source.getRoomId())
                .userId(source.getUserId())
                .agentId(source.getAgentId())
                .prompt(source.getPrompt())
                .clientRequestId(source.getClientRequestId())
                .status(source.getStatus())
                .phase(source.getPhase())
                .baseVersionId(source.getBaseVersionId())
                .resultVersionId(source.getResultVersionId())
                .modelConfigId(source.getModelConfigId())
                .modelName(source.getModelName())
                .errorCode(source.getErrorCode())
                .errorMessage(source.getErrorMessage())
                .verification(source.getVerification())
                .tokenUsage(source.getTokenUsage())
                .createTime(source.getCreateTime())
                .startTime(source.getStartTime())
                .endTime(source.getEndTime())
                .updatedTime(source.getUpdatedTime())
                .build();
    }

    private static AppRunEventDO copyEvent(AppRunEventDO source) {
        return AppRunEventDO.builder()
                .id(source.getId())
                .runId(source.getRunId())
                .seq(source.getSeq())
                .appId(source.getAppId())
                .type(source.getType())
                .agentId(source.getAgentId())
                .agentName(source.getAgentName())
                .payload(source.getPayload())
                .createTime(source.getCreateTime())
                .build();
    }

    private static ChatMessageDO copyMessage(ChatMessageDO source) {
        return ChatMessageDO.builder()
                .id(source.getId())
                .roomId(source.getRoomId())
                .senderType(source.getSenderType())
                .senderId(source.getSenderId())
                .content(source.getContent())
                .toolEvents(source.getToolEvents())
                .runId(source.getRunId())
                .createTime(source.getCreateTime())
                .build();
    }

    private record PreviewCall(String appId, String userId, String runId) {
    }

    private record SavedVersionCall(ChatRoomDO room, String baseVersionId, String runId, String summary) {
    }
}
