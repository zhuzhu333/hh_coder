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

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.request.CreateAppRequest;
import com.hh.ai.app.controller.request.SubmitRunRequest;
import com.hh.ai.app.controller.vo.ActivateVersionVO;
import com.hh.ai.app.controller.vo.AppDetailVO;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.controller.vo.AppRunVO;
import com.hh.ai.app.controller.vo.AppSummaryVO;
import com.hh.ai.app.controller.vo.CreateAppVO;
import com.hh.ai.app.controller.vo.SubmitRunVO;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.service.ModelConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.apache.ibatis.builder.MapperBuilderAssistant;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Application lifecycle facade ({@link AppService}): creation without a default model must not
 * leave dirty data, starter copy + initial v0 + builder agent + optional first run, list/detail
 * mapping, ownership isolation and version activation guards.
 *
 * <p>Integration coverage with real PostgreSQL/Redis lives in {@code AppStudioIntegrationTest};
 * here every external collaborator is a Mockito double so the assertions are about the service
 * contract itself.
 */
class AppServiceTest {

    private static final String USER_ID = "user-1";
    private static final String OTHER_USER_ID = "user-2";
    private static final String APP_ID = "app-1";
    private static final String BUILDER_AGENT_ID = "builder-agent-1";
    private static final String V0_ID = "v0";
    private static final String V1_ID = "v1";

    @TempDir
    Path tempDir;

    private ChatRoomMapper chatRoomMapper;
    private ChatMessageMapper chatMessageMapper;
    private AppPreviewMapper previewMapper;
    private AppRunMapper runMapper;
    private AppVersionMapper versionMapper;
    private ModelConfigService modelConfigService;
    private AppVersionService versionService;
    private AppPreviewService previewService;
    private AppBuilderAgentService builderAgentService;
    private AppRunCoordinator runCoordinator;
    private AppLockRegistry lockRegistry;
    private AppProperties properties;
    private WorkspaceProperties workspaceProperties;
    private AppService service;
    private Path baseDir;
    private Path snapshotRoot;
    private List<ChatRoomDO> insertedRooms;

    @BeforeEach
    void setUp() {
        initTableInfo(ChatRoomDO.class, AppRunDO.class, AppVersionDO.class, AppPreviewDO.class);
        baseDir = tempDir.toAbsolutePath().normalize();
        snapshotRoot = baseDir.resolve("_app_versions");
        chatRoomMapper = mock(ChatRoomMapper.class);
        chatMessageMapper = mock(ChatMessageMapper.class);
        previewMapper = mock(AppPreviewMapper.class);
        runMapper = mock(AppRunMapper.class);
        versionMapper = mock(AppVersionMapper.class);
        modelConfigService = mock(ModelConfigService.class);
        versionService = mock(AppVersionService.class);
        previewService = mock(AppPreviewService.class);
        builderAgentService = mock(AppBuilderAgentService.class);
        runCoordinator = mock(AppRunCoordinator.class);
        lockRegistry = new AppLockRegistry();
        properties = new AppProperties();
        workspaceProperties = new WorkspaceProperties(baseDir.toString());
        service = new AppService(chatRoomMapper, chatMessageMapper, previewMapper, runMapper, versionMapper,
                modelConfigService, versionService, previewService, builderAgentService, runCoordinator,
                lockRegistry, workspaceProperties, properties);
        insertedRooms = new ArrayList<>();
        when(chatRoomMapper.insert(any(ChatRoomDO.class))).thenAnswer(invocation -> {
            // snapshot at insert time: the service mutates the same instance afterwards when
            // it activates the initial version, so assertions need the pre-update state.
            insertedRooms.add(copyRoom(invocation.getArgument(0)));
            return 1;
        });

        UserContext.set(LoginUser.builder()
                .userId(USER_ID)
                .username("alice")
                .role("user")
                .avatar("https://example.com/alice.png")
                .build());

        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(ModelConfigDO.builder()
                .id("model-1")
                .userId(USER_ID)
                .name("默认模型")
                .modelName("gpt-4o-mini")
                .enabled(1)
                .build());
        when(builderAgentService.ensureBuilderAgent(USER_ID)).thenReturn(AgentDO.builder()
                .id(BUILDER_AGENT_ID)
                .userId(USER_ID)
                .name(AppConstants.BUILDER_AGENT_NAME)
                .agentType(AppConstants.AGENT_TYPE_APP_BUILDER)
                .modelConfigId("")
                .deleted(0)
                .build());
        when(previewService.appRoot(eq(USER_ID), anyString())).thenAnswer(invocation ->
                baseDir.resolve(USER_ID).resolve((String) invocation.getArgument(1)).resolve("output"));
        when(previewService.ensurePreview(anyString(), eq(USER_ID), isNull()))
                .thenAnswer(invocation -> AppPreviewVO.builder()
                        .status(AppConstants.PREVIEW_STATUS_RUNNING)
                        .url("http://127.0.0.1:20001")
                        .port(20001)
                        .build());
        when(previewService.getPreviewView(anyString(), any())).thenAnswer(invocation -> AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .url("http://127.0.0.1:20001")
                .port(20001)
                .activeVersionId(invocation.getArgument(1))
                .build());
        when(versionService.snapshotRoot()).thenReturn(snapshotRoot);
        when(versionService.createInitialVersion(any(ChatRoomDO.class), anyString())).thenAnswer(invocation -> {
            ChatRoomDO room = invocation.getArgument(0);
            String summary = invocation.getArgument(1);
            return AppVersionDO.builder()
                    .id(V0_ID)
                    .roomId(room.getId())
                    .versionNo(0)
                    .summary(summary)
                    .parentVersionId(null)
                    .runId(null)
                    .createTime(new Date())
                    .build();
        });
        when(runCoordinator.submitRun(anyString(), any(SubmitRunRequest.class))).thenReturn(SubmitRunVO.builder()
                .runId("run-1")
                .status("QUEUED")
                .created(true)
                .build());
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ------------------------------------------------------------------
    // createApp
    // ------------------------------------------------------------------

    @Test
    void createAppWithoutDefaultModelFailsWithA020003AndLeavesNoDirtyData() {
        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(null);
        CreateAppRequest request = new CreateAppRequest();
        request.setName("我的应用");
        request.setPrompt("做一个待办应用");

        assertThatThrownBy(() -> service.createApp(request))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020003");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("默认模型");
                });

        verifyNoInteractions(chatRoomMapper, chatMessageMapper, previewMapper, runMapper, versionMapper,
                versionService, previewService, builderAgentService, runCoordinator);
        verify(modelConfigService, times(1)).getDefaultForUser(USER_ID);
        // nothing was written to the workspace either
        assertThat(baseDir.resolve(USER_ID)).doesNotExist();
    }

    @Test
    void createAppPersistsAppRoomCopiesStarterCreatesV0ActivatesItAndReturnsPreview() throws IOException {
        CreateAppRequest request = new CreateAppRequest();
        request.setName("  我的  待办  ");

        CreateAppVO result = service.createApp(request);

        verify(chatRoomMapper).insert(any(ChatRoomDO.class));
        ChatRoomDO inserted = lastInsertedRoom();
        assertThat(inserted.getId()).isNotBlank();
        assertThat(inserted.getOwnerId()).isEqualTo(USER_ID);
        assertThat(inserted.getTitle()).isEqualTo("我的 待办");
        assertThat(inserted.getRoomType()).isEqualTo(AppConstants.ROOM_TYPE_APP);
        assertThat(inserted.getAppTemplate()).isEqualTo("vite-react-ts");
        assertThat(inserted.getAgentIds()).isEqualTo("[]");
        assertThat(inserted.getDeleted()).isZero();
        assertThat(inserted.getActiveVersionId()).as("active version is set only after v0 exists").isNull();
        assertThat(inserted.getCreateTime()).isNotNull();
        assertThat(inserted.getUpdateTime()).isNotNull();

        // active version pointer updated after the snapshot was created
        ArgumentCaptor<ChatRoomDO> updateCaptor = ArgumentCaptor.forClass(ChatRoomDO.class);
        verify(chatRoomMapper).updateById(updateCaptor.capture());
        ChatRoomDO updated = updateCaptor.getValue();
        assertThat(updated.getId()).isEqualTo(inserted.getId());
        assertThat(updated.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(updated.getUpdateTime()).isAfterOrEqualTo(inserted.getCreateTime());

        // initial version created from the starter summary
        ArgumentCaptor<ChatRoomDO> versionRoomCaptor = ArgumentCaptor.forClass(ChatRoomDO.class);
        verify(versionService).createInitialVersion(versionRoomCaptor.capture(), eq("初始模板：vite-react-ts"));
        assertThat(versionRoomCaptor.getValue().getId()).isEqualTo(inserted.getId());
        assertThat(versionRoomCaptor.getValue().getRoomType()).isEqualTo(AppConstants.ROOM_TYPE_APP);
        verify(builderAgentService).ensureBuilderAgent(USER_ID);

        // starter template really copied from the classpath into {base}/{userId}/{appId}/output
        Path appRoot = baseDir.resolve(USER_ID).resolve(inserted.getId()).resolve("output");
        assertThat(appRoot).isDirectory();
        assertThat(appRoot.resolve("index.html")).isRegularFile();
        assertThat(appRoot.resolve("package.json")).isRegularFile();
        assertThat(appRoot.resolve("vite.config.ts")).isRegularFile();
        assertThat(appRoot.resolve("tsconfig.json")).isRegularFile();
        assertThat(appRoot.resolve("src/App.tsx")).isRegularFile();
        assertThat(appRoot.resolve("src/main.tsx")).isRegularFile();
        assertThat(appRoot.resolve("src/index.css")).isRegularFile();
        assertThat(appRoot.resolve(".gitignore")).as(".gitignore is excluded from the starter copy").doesNotExist();
        assertThat(appRoot.resolve("node_modules")).doesNotExist();
        assertThat(Files.readString(appRoot.resolve("src/main.tsx"))).isNotBlank();

        // response VO
        assertThat(result.getAppId()).isEqualTo(inserted.getId());
        assertThat(result.getName()).isEqualTo("我的 待办");
        assertThat(result.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(result.getVersionId()).isEqualTo(V0_ID);
        assertThat(result.getVersionNo()).isZero();
        assertThat(result.getRunId()).as("no prompt -> no run").isNull();
        assertThat(result.getPreview()).isNotNull();
        assertThat(result.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(result.getPreview().getPort()).isEqualTo(20001);
        assertThat(result.getPreview().getActiveVersionId()).isEqualTo(V0_ID);

        // no run, no chat message written for a name-only creation
        verify(runCoordinator, never()).submitRun(anyString(), any(SubmitRunRequest.class));
        verifyNoInteractions(chatMessageMapper, runMapper, previewMapper);
        // preview started once for the new app
        verify(previewService).ensurePreview(inserted.getId(), USER_ID, null);
    }

    @Test
    void createAppWithNullRequestUsesDefaultTemplateAndUnnamedTitle() {
        CreateAppVO result = service.createApp(null);

        ChatRoomDO inserted = lastInsertedRoom();
        assertThat(inserted.getTitle()).isEqualTo("未命名应用");
        assertThat(inserted.getAppTemplate()).isEqualTo("vite-react-ts");
        assertThat(result.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(result.getRunId()).isNull();
        verify(runCoordinator, never()).submitRun(anyString(), any(SubmitRunRequest.class));
    }

    @Test
    void createAppWithPromptSubmitsFirstRunBasedOnV0() {
        CreateAppRequest request = new CreateAppRequest();
        request.setName("待办");
        request.setPrompt("  做一个支持增删改查的待办应用  ");

        CreateAppVO result = service.createApp(request);

        String appId = lastInsertedRoom().getId();

        ArgumentCaptor<SubmitRunRequest> runCaptor = ArgumentCaptor.forClass(SubmitRunRequest.class);
        verify(runCoordinator).submitRun(eq(appId), runCaptor.capture());
        SubmitRunRequest submitted = runCaptor.getValue();
        assertThat(submitted.getPrompt()).isEqualTo("做一个支持增删改查的待办应用");
        assertThat(submitted.getBaseVersionId()).isEqualTo(V0_ID);
        assertThat(submitted.getClientRequestId()).isNull();
        assertThat(result.getRunId()).isEqualTo("run-1");
        assertThat(result.getVersionId()).isEqualTo(V0_ID);
        verify(builderAgentService).ensureBuilderAgent(USER_ID);
    }

    @Test
    void createAppRejectsUnsupportedTemplateBeforeWritingAnything() {
        CreateAppRequest request = new CreateAppRequest();
        request.setName("Vue 应用");
        request.setTemplate("vue3");

        assertThatThrownBy(() -> service.createApp(request))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020009");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("不支持的模板").contains("vue3");
                });

        verifyNoInteractions(chatRoomMapper, chatMessageMapper, previewMapper, runMapper, versionMapper,
                versionService, previewService, builderAgentService, runCoordinator);
        assertThat(baseDir.resolve(USER_ID)).doesNotExist();
    }

    @Test
    void createAppCleansUpRoomWorkspaceAndSnapshotsWhenInitializationFails() throws IOException {
        when(versionService.createInitialVersion(any(ChatRoomDO.class), anyString())).thenAnswer(invocation -> {
            ChatRoomDO room = invocation.getArgument(0);
            Path snapshotDir = snapshotRoot.resolve(USER_ID).resolve(room.getId());
            Files.createDirectories(snapshotDir);
            Files.writeString(snapshotDir.resolve("v0.tar.gz"), "partial-snapshot");
            throw new ServiceException("保存初始版本失败", AppErrorCode.APP_SNAPSHOT_FAILED);
        });
        CreateAppRequest request = new CreateAppRequest();
        request.setName("会失败的应用");
        request.setPrompt("做一个应用");

        assertThatThrownBy(() -> service.createApp(request))
                .isInstanceOf(ServiceException.class)
                .hasMessage("保存初始版本失败");

        String appId = lastInsertedRoom().getId();
        verify(chatRoomMapper).deleteById(appId);
        assertThat(baseDir.resolve(USER_ID).resolve(appId))
                .as("room workspace removed on failure").doesNotExist();
        assertThat(snapshotRoot.resolve(USER_ID).resolve(appId))
                .as("snapshot directory removed on failure").doesNotExist();
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        verify(runCoordinator, never()).submitRun(anyString(), any(SubmitRunRequest.class));
        verify(previewService, never()).ensurePreview(anyString(), anyString(), any());
    }

    @Test
    void createAppFallsBackToStoredPreviewWhenRuntimeStartupFails() {
        when(previewService.ensurePreview(anyString(), eq(USER_ID), isNull()))
                .thenThrow(new ServiceException("应用运行时不可用：未检测到 Docker",
                        AppErrorCode.APP_RUNTIME_UNAVAILABLE));
        when(previewService.getPreviewView(anyString(), eq(V0_ID))).thenAnswer(invocation -> AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_ERROR)
                .url("http://127.0.0.1:20001")
                .port(20001)
                .activeVersionId(V0_ID)
                .lastError("应用运行时不可用：未检测到 Docker")
                .build());
        CreateAppRequest request = new CreateAppRequest();
        request.setName("无运行时");

        CreateAppVO result = service.createApp(request);

        assertThat(result.getAppId()).isNotBlank();
        assertThat(result.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(result.getPreview().getLastError()).contains("未检测到 Docker");
        assertThat(result.getPreview().getActiveVersionId()).isEqualTo(V0_ID);
        verify(previewService).getPreviewView(result.getAppId(), V0_ID);
        verify(chatRoomMapper).updateById(any(ChatRoomDO.class));
        verify(chatRoomMapper, never()).deleteById(anyString());
    }

    @Test
    void deriveTitlePrefersNameTruncatesPromptAndFallsBackToUnnamed() {
        assertThat(titleFor("  待办  应用  ", null)).isEqualTo("待办 应用");
        assertThat(titleFor(null, "做一个待办")).isEqualTo("做一个待办");
        assertThat(titleFor("   ", "  做一个待办  ")).isEqualTo("做一个待办");
        assertThat(titleFor(null, null)).isEqualTo("未命名应用");
        assertThat(titleFor("  ", "  ")).isEqualTo("未命名应用");

        String longPrompt = "这是一段非常非常非常非常非常非常长的需求描述用于标题推导";
        assertThat(titleFor(null, longPrompt)).isEqualTo(longPrompt.substring(0, 20) + "…");

        String longName = "应用".repeat(40);
        assertThat(titleFor(longName, null)).hasSize(60).endsWith("…");

        // name is sanitized like any other event/tool text: credentials and host paths never leak
        String sanitized = titleFor("我的应用 apiKey=sk-live-SECRET-1234567890", null);
        assertThat(sanitized).doesNotContain("SECRET-1234567890").contains("******");
    }

    @Test
    void createAppClampsOversizedPromptBeforePersistingAndSubmitting() {
        String longPrompt = "需".repeat(9000);
        CreateAppRequest request = new CreateAppRequest();
        request.setName("超长需求");
        request.setPrompt("  " + longPrompt + "  ");

        service.createApp(request);

        ArgumentCaptor<SubmitRunRequest> runCaptor = ArgumentCaptor.forClass(SubmitRunRequest.class);
        verify(runCoordinator).submitRun(anyString(), runCaptor.capture());
        assertThat(runCaptor.getValue().getPrompt()).hasSize(8000);
        assertThat(runCaptor.getValue().getPrompt()).startsWith("需").doesNotContain(" ");
    }

    // ------------------------------------------------------------------
    // listApps
    // ------------------------------------------------------------------

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listAppsMapsOwnedAppRoomsWithPreviewLatestRunAndActiveVersionNo() {
        Date older = new Date(1_000_000L);
        Date newer = new Date(2_000_000L);
        ChatRoomDO app1 = ChatRoomDO.builder()
                .id("app-1").ownerId(USER_ID).title("待办应用").roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts").activeVersionId(V0_ID).deleted(0)
                .createTime(older).updateTime(newer).build();
        ChatRoomDO app2 = ChatRoomDO.builder()
                .id("app-2").ownerId(USER_ID).title("2048").roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts").activeVersionId(V1_ID).deleted(0)
                .createTime(older).updateTime(older).build();
        when(chatRoomMapper.selectList(any())).thenReturn(List.of(app1, app2));
        when(previewMapper.selectList(null)).thenReturn(List.of(
                AppPreviewDO.builder().roomId("app-1").hostPort(20001).previewUrl("http://127.0.0.1:20001")
                        .status(AppConstants.PREVIEW_STATUS_RUNNING).build(),
                AppPreviewDO.builder().roomId("some-other-app").hostPort(20099)
                        .previewUrl("http://127.0.0.1:20099").status(AppConstants.PREVIEW_STATUS_RUNNING).build()));
        AppRunDO newestRun = AppRunDO.builder().id("run-new").roomId("app-1").status("SUCCEEDED")
                .createTime(newer).build();
        AppRunDO olderRun = AppRunDO.builder().id("run-old").roomId("app-1").status("FAILED")
                .createTime(older).build();
        when(runMapper.selectList(any())).thenReturn(List.of(newestRun, olderRun));
        when(versionMapper.selectBatchIds(any())).thenReturn(List.of(
                AppVersionDO.builder().id(V0_ID).roomId("app-1").versionNo(0).build(),
                AppVersionDO.builder().id(V1_ID).roomId("app-2").versionNo(3).build()));

        List<AppSummaryVO> result = service.listApps();

        assertThat(result).hasSize(2);
        AppSummaryVO first = result.get(0);
        assertThat(first.getId()).isEqualTo("app-1");
        assertThat(first.getName()).isEqualTo("待办应用");
        assertThat(first.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(first.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(first.getActiveVersionNo()).isZero();
        assertThat(first.getPreviewStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(first.getPreviewUrl()).isEqualTo("http://127.0.0.1:20001");
        assertThat(first.getLatestRunStatus()).isEqualTo("SUCCEEDED");
        assertThat(first.getCreateTime()).isEqualTo(older);
        assertThat(first.getUpdateTime()).isEqualTo(newer);

        AppSummaryVO second = result.get(1);
        assertThat(second.getId()).isEqualTo("app-2");
        assertThat(second.getActiveVersionId()).isEqualTo(V1_ID);
        assertThat(second.getActiveVersionNo()).isEqualTo(3);
        assertThat(second.getPreviewStatus()).as("no preview row -> STOPPED").isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(second.getPreviewUrl()).isNull();
        assertThat(second.getLatestRunStatus()).as("no run for this app").isNull();

        // the room query itself filters to owned APP rooms (SQL-level filter, not post-filtering)
        ArgumentCaptor<Wrapper> roomWrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(chatRoomMapper).selectList(roomWrapperCaptor.capture());
        assertThat(wrapperSql(roomWrapperCaptor.getValue()))
                .contains("owner_id", "room_type", "deleted", "ORDER BY update_time DESC");
        List<Object> roomFilterValues = wrapperValues(roomWrapperCaptor.getValue());
        assertThat(roomFilterValues).contains("user-1", AppConstants.ROOM_TYPE_APP, 0);
        assertThat(roomFilterValues).doesNotContain(AppConstants.ROOM_TYPE_CHAT, OTHER_USER_ID);

        // runs are fetched for the visible room ids only, newest first, and the newest per room wins
        ArgumentCaptor<Wrapper> runWrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(runMapper).selectList(runWrapperCaptor.capture());
        assertThat(wrapperSql(runWrapperCaptor.getValue())).contains("room_id IN", "ORDER BY create_time DESC");
        assertThat(flattened(wrapperValues(runWrapperCaptor.getValue()))).containsExactlyInAnyOrder("app-1", "app-2");
        assertThat(first.getLatestRunStatus()).isEqualTo("SUCCEEDED");
        verify(previewMapper).selectList(isNull());

        ArgumentCaptor<Collection> versionIdsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(versionMapper).selectBatchIds(versionIdsCaptor.capture());
        assertThat(versionIdsCaptor.getValue()).containsExactlyInAnyOrder(V0_ID, V1_ID);
    }

    @Test
    void listAppsReturnsEmptyListWithoutExtraQueriesWhenUserHasNoApps() {
        when(chatRoomMapper.selectList(any())).thenReturn(List.of());

        List<AppSummaryVO> result = service.listApps();

        assertThat(result).isEmpty();
        verifyNoInteractions(previewMapper, runMapper, versionMapper, previewService);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void listOwnedAppRoomsReusesTheOwnedAppFilter() {
        ChatRoomDO app = ChatRoomDO.builder().id("app-1").ownerId(USER_ID).roomType(AppConstants.ROOM_TYPE_APP).build();
        when(chatRoomMapper.selectList(any())).thenReturn(List.of(app));

        assertThat(service.listOwnedAppRooms()).containsExactly(app);
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(chatRoomMapper).selectList(captor.capture());
        assertThat(wrapperSql(captor.getValue()))
                .contains("owner_id", "room_type", "deleted", "ORDER BY update_time DESC");
        assertThat(wrapperValues(captor.getValue())).contains("user-1", AppConstants.ROOM_TYPE_APP, 0);
    }

    // ------------------------------------------------------------------
    // ownership
    // ------------------------------------------------------------------

    @Test
    void requireOwnedAppRejectsMissingForeignAndChatRoomsWithA020004() {
        when(chatRoomMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.requireOwnedApp(APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("应用不存在或无权访问");
                });

        ChatRoomDO chatRoom = ChatRoomDO.builder()
                .id("chat-1").ownerId(USER_ID).title("旧聊天室").roomType(AppConstants.ROOM_TYPE_CHAT).deleted(0).build();
        when(chatRoomMapper.selectOne(any())).thenReturn(chatRoom);
        assertThatThrownBy(() -> service.requireOwnedApp("chat-1"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));

        ChatRoomDO legacyRoom = ChatRoomDO.builder()
                .id("legacy-1").ownerId(USER_ID).title("旧房间").roomType(null).deleted(0).build();
        when(chatRoomMapper.selectOne(any())).thenReturn(legacyRoom);
        assertThatThrownBy(() -> service.requireOwnedApp("legacy-1"))
                .as("a null roomType is a legacy CHAT room, not an app")
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));

        ChatRoomDO app = ChatRoomDO.builder()
                .id(APP_ID).ownerId(USER_ID).title("应用").roomType(AppConstants.ROOM_TYPE_APP).deleted(0).build();
        when(chatRoomMapper.selectOne(any())).thenReturn(app);
        assertThat(service.requireOwnedApp(APP_ID)).isSameAs(app);

        assertThatThrownBy(() -> service.requireOwnedApp("  "))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("应用 ID 不能为空");
                });
        verify(chatRoomMapper, times(4)).selectOne(any());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void requireOwnedAppQueriesByOwnerAndRoomId() {
        ChatRoomDO app = ChatRoomDO.builder()
                .id(APP_ID).ownerId(USER_ID).roomType(AppConstants.ROOM_TYPE_APP).deleted(0).build();
        when(chatRoomMapper.selectOne(any())).thenReturn(app);

        service.requireOwnedApp(" " + APP_ID + " ");

        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(chatRoomMapper).selectOne(captor.capture());
        assertThat(wrapperSql(captor.getValue())).contains("id =", "owner_id =", "deleted =");
        assertThat(wrapperValues(captor.getValue())).containsExactlyInAnyOrder(APP_ID, USER_ID, 0);
    }

    // ------------------------------------------------------------------
    // getAppDetail / listMessages
    // ------------------------------------------------------------------

    @Test
    void getAppDetailMapsActiveVersionRunsPreviewAndDefaultModelState() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(previewService.getPreviewView(APP_ID, V0_ID)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .url("http://127.0.0.1:20001")
                .port(20001)
                .activeVersionId(V0_ID)
                .build());
        when(versionMapper.selectById(V0_ID)).thenReturn(AppVersionDO.builder()
                .id(V0_ID).roomId(APP_ID).versionNo(0).build());
        AppRunDO currentRun = AppRunDO.builder().id("run-active").roomId(APP_ID).status("RUNNING").build();
        AppRunDO latestRun = AppRunDO.builder().id("run-latest").roomId(APP_ID).status("FAILED").build();
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(currentRun);
        when(runMapper.selectOne(any())).thenReturn(latestRun);
        when(runCoordinator.toRunVO(currentRun)).thenReturn(AppRunVO.builder()
                .runId("run-active").appId(APP_ID).status("RUNNING").phase("BUILDING").build());
        when(runCoordinator.toRunVO(latestRun)).thenReturn(AppRunVO.builder()
                .runId("run-latest").appId(APP_ID).status("FAILED").errorCode("B020002").build());

        AppDetailVO detail = service.getAppDetail(APP_ID);

        assertThat(detail.getId()).isEqualTo(APP_ID);
        assertThat(detail.getName()).isEqualTo("待办应用");
        assertThat(detail.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(detail.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(detail.getActiveVersionNo()).isZero();
        assertThat(detail.isDefaultModelReady()).isTrue();
        assertThat(detail.getCurrentRun()).isNotNull();
        assertThat(detail.getCurrentRun().getRunId()).isEqualTo("run-active");
        assertThat(detail.getCurrentRun().getStatus()).isEqualTo("RUNNING");
        assertThat(detail.getLatestRun()).isNotNull();
        assertThat(detail.getLatestRun().getRunId()).isEqualTo("run-latest");
        assertThat(detail.getLatestRun().getErrorCode()).isEqualTo("B020002");
        assertThat(detail.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(detail.getPreview().getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(detail.getCreateTime()).isEqualTo(room.getCreateTime());
        assertThat(detail.getUpdateTime()).isEqualTo(room.getUpdateTime());
    }

    @Test
    void getAppDetailReportsMissingDefaultModelAndNoRunsWhenAppIsFresh() {
        ChatRoomDO room = appRoom(APP_ID, null);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(previewService.getPreviewView(APP_ID, null)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_STOPPED).build());
        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(null);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(runMapper.selectOne(any())).thenReturn(null);

        AppDetailVO detail = service.getAppDetail(APP_ID);

        assertThat(detail.isDefaultModelReady()).isFalse();
        assertThat(detail.getActiveVersionId()).isNull();
        assertThat(detail.getActiveVersionNo()).isNull();
        assertThat(detail.getCurrentRun()).isNull();
        assertThat(detail.getLatestRun()).isNull();
        assertThat(detail.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        verifyNoInteractions(versionMapper);
        verify(runCoordinator, never()).toRunVO(any());
    }

    @Test
    void getAppDetailRejectsForeignAppBeforeReadingAnythingElse() {
        when(chatRoomMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.getAppDetail("foreign-app"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));

        verifyNoInteractions(previewService, versionMapper, runMapper, runCoordinator);
        verify(modelConfigService, never()).getDefaultForUser(anyString());
    }

    @Test
    void listMessagesMapsUserAndAgentSendersAndKeepsRunIdAndToolEvents() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        Date t1 = new Date(1_000L);
        Date t2 = new Date(2_000L);
        ChatMessageDO userMessage = ChatMessageDO.builder()
                .id("msg-user").roomId(APP_ID).senderType("USER").senderId(USER_ID)
                .content("做一个待办").runId("run-1").createTime(t1).build();
        ChatMessageDO agentMessage = ChatMessageDO.builder()
                .id("msg-agent").roomId(APP_ID).senderType("AGENT").senderId(BUILDER_AGENT_ID)
                .content("已完成").toolEvents("[{\"type\":\"tool_use\"}]").runId("run-1").createTime(t2).build();
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(userMessage, agentMessage));

        List<ChatMessageVO> messages = service.listMessages(APP_ID);

        assertThat(messages).hasSize(2);
        ChatMessageVO user = messages.get(0);
        assertThat(user.getId()).isEqualTo("msg-user");
        assertThat(user.getRoomId()).isEqualTo(APP_ID);
        assertThat(user.getSenderType()).isEqualTo("USER");
        assertThat(user.getSenderId()).isEqualTo(USER_ID);
        assertThat(user.getSenderName()).isEqualTo("alice");
        assertThat(user.getSenderAvatar()).isEqualTo("https://example.com/alice.png");
        assertThat(user.getContent()).isEqualTo("做一个待办");
        assertThat(user.getRunId()).isEqualTo("run-1");
        assertThat(user.getCreateTime()).isEqualTo(t1);
        ChatMessageVO agent = messages.get(1);
        assertThat(agent.getId()).isEqualTo("msg-agent");
        assertThat(agent.getSenderType()).isEqualTo("AGENT");
        assertThat(agent.getSenderName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        assertThat(agent.getSenderAvatar()).isNull();
        assertThat(agent.getContent()).isEqualTo("已完成");
        assertThat(agent.getToolEvents()).isEqualTo("[{\"type\":\"tool_use\"}]");
        assertThat(agent.getRunId()).isEqualTo("run-1");
        assertThat(agent.getCreateTime()).isEqualTo(t2);
    }

    @Test
    void listMessagesRejectsForeignOrNonAppRoom() {
        when(chatRoomMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.listMessages("other-app"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        verifyNoInteractions(chatMessageMapper);
    }

    // ------------------------------------------------------------------
    // ensurePreview
    // ------------------------------------------------------------------

    @Test
    void ensurePreviewRestoresTheActiveVersionFilesBeforeStartingTheRuntime() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(previewService.ensurePreview(APP_ID, USER_ID, null)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .url("http://127.0.0.1:20001")
                .port(20001)
                .build());

        AppPreviewVO preview = service.ensurePreview(APP_ID);

        assertThat(preview.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(preview.getActiveVersionId()).isEqualTo(V0_ID);
        InOrder order = inOrder(versionService, previewService);
        order.verify(versionService).ensureActiveFiles(room);
        order.verify(previewService).ensurePreview(APP_ID, USER_ID, null);
    }

    // ------------------------------------------------------------------
    // activateVersion
    // ------------------------------------------------------------------

    @Test
    void activateVersionRejectsWhileARunIsActive() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        AppVersionDO target = version(V1_ID, APP_ID, 1);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, V1_ID)).thenReturn(target);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(AppRunDO.builder()
                .id("run-active").roomId(APP_ID).status("RUNNING").build());

        assertThatThrownBy(() -> service.activateVersion(APP_ID, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("构建中");
                });

        verify(versionService, never()).switchActiveVersion(any(), any());
        verify(previewService, never()).getPreviewView(anyString(), any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateVersionRejectsWithA020002WhenThePerAppLockIsHeldByARun() throws Exception {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        AppVersionDO target = version(V1_ID, APP_ID, 1);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, V1_ID)).thenReturn(target);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);

        withLockHeldByAnotherThread(APP_ID, () -> assertThatThrownBy(() -> service.activateVersion(APP_ID, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("切换版本");
                }));

        verify(versionService, never()).switchActiveVersion(any(), any());
        verify(previewService, never()).getPreviewView(anyString(), any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateVersionSwitchesAndReturnsUpdatedPreviewUnderTheLock() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        AppVersionDO target = version(V1_ID, APP_ID, 2);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, V1_ID)).thenReturn(target);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(versionService.switchActiveVersion(room, target)).thenReturn(target);
        when(previewService.getPreviewView(APP_ID, V1_ID)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .url("http://127.0.0.1:20001")
                .port(20001)
                .build());

        ActivateVersionVO result = service.activateVersion(APP_ID, V1_ID);

        assertThat(result.getActiveVersionId()).isEqualTo(V1_ID);
        assertThat(result.getActiveVersionNo()).isEqualTo(2);
        assertThat(result.getPreview()).isNotNull();
        assertThat(result.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(result.getPreview().getUrl()).isEqualTo("http://127.0.0.1:20001");
        assertThat(result.getPreview().getActiveVersionId()).isEqualTo(V1_ID);
        verify(versionService).switchActiveVersion(room, target);
        verify(previewService).getPreviewView(APP_ID, V1_ID);
        assertThat(lockRegistry.isLocked(APP_ID)).as("lock released after switch").isFalse();
        // the target version lookup happens before the run-busy checks (pre-lock and under-lock)
        InOrder order = inOrder(versionService, runMapper);
        order.verify(versionService).requireVersion(room, V1_ID);
        order.verify(runMapper, times(2)).selectActiveByRoom(APP_ID);
        order.verify(versionService).switchActiveVersion(room, target);
    }

    @Test
    void activateVersionRejectsUnknownVersionWithA020005WithoutTouchingRunsOrPreview() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, "v-foreign"))
                .thenThrow(new ServiceException("应用版本不存在", AppErrorCode.APP_VERSION_NOT_FOUND));

        assertThatThrownBy(() -> service.activateVersion(APP_ID, "v-foreign"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> {
                    assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020005");
                    assertThat(((ServiceException) ex).getErrorMessage()).contains("版本不存在");
                });

        verify(runMapper, never()).selectActiveByRoom(anyString());
        verify(versionService, never()).switchActiveVersion(any(), any());
        verifyNoInteractions(previewService);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateVersionRechecksRunAfterAcquiringTheLock() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        AppVersionDO target = version(V1_ID, APP_ID, 1);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, V1_ID)).thenReturn(target);
        when(runMapper.selectActiveByRoom(APP_ID))
                .thenReturn(null)
                .thenReturn(AppRunDO.builder().id("run-raced").roomId(APP_ID).status("QUEUED").build());

        assertThatThrownBy(() -> service.activateVersion(APP_ID, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));

        verify(runMapper, times(2)).selectActiveByRoom(APP_ID);
        verify(versionService, never()).switchActiveVersion(any(), any());
        verify(previewService, never()).getPreviewView(anyString(), any());
        assertThat(lockRegistry.isLocked(APP_ID)).as("lock released on the raced busy path").isFalse();
    }

    @Test
    void activateVersionReleasesTheLockWhenTheSwitchFails() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        AppVersionDO target = version(V1_ID, APP_ID, 1);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, V1_ID)).thenReturn(target);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(versionService.switchActiveVersion(room, target))
                .thenThrow(new ServiceException("版本切换失败，已恢复原版本：preview down",
                        AppErrorCode.APP_VERSION_SWITCH_FAILED));

        assertThatThrownBy(() -> service.activateVersion(APP_ID, V1_ID))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020004"));

        verify(versionService).switchActiveVersion(room, target);
        assertThat(lockRegistry.isLocked(APP_ID)).as("lock must be released when switchActiveVersion throws").isFalse();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private String titleFor(String name, String prompt) {
        CreateAppRequest request = new CreateAppRequest();
        request.setName(name);
        request.setPrompt(prompt);
        CreateAppVO result = service.createApp(request);
        return result.getName();
    }

    private ChatRoomDO lastInsertedRoom() {
        assertThat(insertedRooms).as("a room was inserted").isNotEmpty();
        return insertedRooms.get(insertedRooms.size() - 1);
    }

    private static ChatRoomDO copyRoom(ChatRoomDO source) {
        return ChatRoomDO.builder()
                .id(source.getId())
                .ownerId(source.getOwnerId())
                .title(source.getTitle())
                .agentIds(source.getAgentIds())
                .roomType(source.getRoomType())
                .appTemplate(source.getAppTemplate())
                .activeVersionId(source.getActiveVersionId())
                .createTime(source.getCreateTime())
                .updateTime(source.getUpdateTime())
                .deleted(source.getDeleted())
                .build();
    }

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }

    private ChatRoomDO appRoom(String appId, String activeVersionId) {
        Date now = new Date(1_700_000_000_000L);
        return ChatRoomDO.builder()
                .id(appId)
                .ownerId(USER_ID)
                .title("待办应用")
                .agentIds("[]")
                .roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts")
                .activeVersionId(activeVersionId)
                .createTime(now)
                .updateTime(now)
                .deleted(0)
                .build();
    }

    private static AppVersionDO version(String id, String roomId, int versionNo) {
        return AppVersionDO.builder()
                .id(id)
                .roomId(roomId)
                .versionNo(versionNo)
                .summary("摘要")
                .treeHash("hash-" + versionNo)
                .fileCount(8)
                .sizeBytes(1024L)
                .createTime(new Date())
                .build();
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

    private static String wrapperSql(Wrapper<?> wrapper) {
        // MyBatis-Plus fills the parameter map lazily while generating the SQL segment.
        return wrapper.getSqlSegment();
    }

    private static List<Object> wrapperValues(Wrapper<?> wrapper) {
        wrapper.getSqlSegment();
        if (wrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper) {
            return new ArrayList<>(abstractWrapper.getParamNameValuePairs().values());
        }
        return List.of();
    }

    private static List<Object> flattened(List<Object> values) {
        List<Object> all = new ArrayList<>();
        for (Object value : values) {
            if (value instanceof Collection<?> collection) {
                all.addAll(collection);
            } else {
                all.add(value);
            }
        }
        return all;
    }
}
