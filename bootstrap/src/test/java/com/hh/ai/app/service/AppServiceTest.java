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
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.mcp.dao.entity.McpConfigDO;
import com.hh.ai.agent.mcp.dao.mapper.McpConfigMapper;
import com.hh.ai.agent.skill.dao.entity.SkillPackageDO;
import com.hh.ai.agent.skill.dao.mapper.SkillPackageMapper;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.request.CreateAppRequest;
import com.hh.ai.app.controller.request.SubmitRunRequest;
import com.hh.ai.app.controller.request.UpdateAppRequest;
import com.hh.ai.app.controller.request.UpdateConversationCapabilitiesRequest;
import com.hh.ai.app.controller.vo.ActivateVersionVO;
import com.hh.ai.app.controller.vo.AppAttachmentVO;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot;
import com.hh.ai.app.controller.vo.AppConversationVO;
import com.hh.ai.app.controller.vo.AppDetailVO;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.controller.vo.AppRunVO;
import com.hh.ai.app.controller.vo.AppSummaryVO;
import com.hh.ai.app.controller.vo.CreateAppVO;
import com.hh.ai.app.controller.vo.SubmitRunVO;
import com.hh.ai.app.dao.entity.AppConversationDO;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppAttachmentMapper;
import com.hh.ai.app.dao.mapper.AppConversationMapper;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.engine.AgentEngine;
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
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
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
    private static final Pattern SET_PATTERN = Pattern.compile(
            "([a-z0-9_]+)\\s*=\\s*#\\{[A-Za-z0-9_]+\\.paramNameValuePairs\\.(MPGENVAL\\d+)}");

    @TempDir
    Path tempDir;

    private ChatRoomMapper chatRoomMapper;
    private ChatMessageMapper chatMessageMapper;
    private AppPreviewMapper previewMapper;
    private AppRunMapper runMapper;
    private AppVersionMapper versionMapper;
    private ModelConfigService modelConfigService;
    private AppVersionService versionService;
    private AppTemplateService templateService;
    private AppPreviewService previewService;
    private AppBuilderAgentService builderAgentService;
    private AppRunCoordinator runCoordinator;
    private AppLockRegistry lockRegistry;
    private AppProperties properties;
    private WorkspaceProperties workspaceProperties;
    private AppConversationMapper conversationMapper;
    private AppConversationService conversationService;
    private SkillPackageMapper skillPackageMapper;
    private McpConfigMapper mcpConfigMapper;
    private AppAttachmentMapper attachmentMapper;
    private AppCapabilityService capabilityService;
    private AppAttachmentService attachmentService;
    private AgentEngine agentEngine;
    private List<AppConversationDO> conversations;
    private List<AppConversationDO> conversationUpdates;
    private AppService service;
    private Path baseDir;
    private Path snapshotRoot;
    private List<ChatRoomDO> insertedRooms;

    @BeforeEach
    void setUp() {
        initTableInfo(ChatRoomDO.class, ChatMessageDO.class, AppRunDO.class, AppVersionDO.class,
                AppPreviewDO.class, AppConversationDO.class);
        baseDir = tempDir.toAbsolutePath().normalize();
        snapshotRoot = baseDir.resolve("_app_versions");
        chatRoomMapper = mock(ChatRoomMapper.class);
        chatMessageMapper = mock(ChatMessageMapper.class);
        previewMapper = mock(AppPreviewMapper.class);
        runMapper = mock(AppRunMapper.class);
        versionMapper = mock(AppVersionMapper.class);
        modelConfigService = mock(ModelConfigService.class);
        versionService = mock(AppVersionService.class);
        templateService = mock(AppTemplateService.class);
        previewService = mock(AppPreviewService.class);
        builderAgentService = mock(AppBuilderAgentService.class);
        runCoordinator = mock(AppRunCoordinator.class);
        lockRegistry = new AppLockRegistry();
        properties = new AppProperties();
        workspaceProperties = new WorkspaceProperties(baseDir.toString());
        conversationMapper = mock(AppConversationMapper.class);
        skillPackageMapper = mock(SkillPackageMapper.class);
        mcpConfigMapper = mock(McpConfigMapper.class);
        attachmentMapper = mock(AppAttachmentMapper.class);
        agentEngine = mock(AgentEngine.class);
        conversationService = new AppConversationService(conversationMapper, chatMessageMapper, chatRoomMapper, runMapper);
        capabilityService = new AppCapabilityService(skillPackageMapper, mcpConfigMapper);
        attachmentService = new AppAttachmentService(attachmentMapper, workspaceProperties, conversationService);
        service = new AppService(chatRoomMapper, chatMessageMapper, previewMapper, runMapper, versionMapper,
                modelConfigService, versionService, templateService, previewService, builderAgentService, runCoordinator,
                lockRegistry, workspaceProperties, properties, conversationService, capabilityService, attachmentService,
                agentEngine);
        // --- in-memory t_app_conversation fake backing the real AppConversationService ---
        conversations = new ArrayList<>();
        conversationUpdates = new ArrayList<>();
        when(conversationMapper.selectList(any())).thenAnswer(invocation -> conversations.stream()
                .sorted(java.util.Comparator.comparingInt(row -> row.getSeqNo() == null ? 0 : row.getSeqNo()))
                .map(AppServiceTest::copyConversation)
                .toList());
        when(conversationMapper.selectById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return conversations.stream()
                    .filter(row -> id.equals(row.getId()))
                    .findFirst()
                    .map(AppServiceTest::copyConversation)
                    .orElse(null);
        });
        when(conversationMapper.insert(any(AppConversationDO.class))).thenAnswer(invocation -> {
            AppConversationDO row = invocation.getArgument(0);
            boolean duplicate = conversations.stream().anyMatch(existing ->
                    Objects.equals(existing.getId(), row.getId())
                            || (Objects.equals(existing.getRoomId(), row.getRoomId())
                            && Objects.equals(existing.getSeqNo(), row.getSeqNo())));
            if (duplicate) {
                throw new DuplicateKeyException("duplicate conversation " + row.getId());
            }
            conversations.add(copyConversation(row));
            return 1;
        });
        when(conversationMapper.delete(any(Wrapper.class))).thenAnswer(invocation -> {
            Wrapper<?> wrapper = invocation.getArgument(0);
            List<Object> values = wrapperValues(wrapper);
            if (values.isEmpty() || !(values.get(0) instanceof String roomId)) {
                return 0;
            }
            int before = conversations.size();
            conversations.removeIf(row -> roomId.equals(row.getRoomId()));
            return before - conversations.size();
        });
        when(conversationMapper.deleteById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            int before = conversations.size();
            conversations.removeIf(row -> id.equals(row.getId()));
            return before - conversations.size();
        });
        when(conversationMapper.updateById(any(AppConversationDO.class))).thenAnswer(invocation -> {
            AppConversationDO update = invocation.getArgument(0);
            conversationUpdates.add(copyConversation(update));
            for (int i = 0; i < conversations.size(); i++) {
                AppConversationDO existing = conversations.get(i);
                if (!Objects.equals(existing.getId(), update.getId())) {
                    continue;
                }
                AppConversationDO merged = copyConversation(existing);
                if (update.getSkillIds() != null) {
                    merged.setSkillIds(update.getSkillIds());
                }
                if (update.getMcpConfigIds() != null) {
                    merged.setMcpConfigIds(update.getMcpConfigIds());
                }
                if (update.getUpdateTime() != null) {
                    merged.setUpdateTime(update.getUpdateTime());
                }
                conversations.set(i, merged);
                return 1;
            }
            return 0;
        });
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
                versionService, previewService, builderAgentService, runCoordinator, conversationMapper);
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
        assertThat(inserted.getCurrentConversationId()).as("room is born pointing at its default conversation")
                .isEqualTo(inserted.getId());
        assertThat(inserted.getCreateTime()).isNotNull();
        assertThat(inserted.getUpdateTime()).isNotNull();

        // default build conversation row is materialized right after the room insert
        ArgumentCaptor<AppConversationDO> conversationCaptor = ArgumentCaptor.forClass(AppConversationDO.class);
        verify(conversationMapper).insert(conversationCaptor.capture());
        AppConversationDO defaultConversation = conversationCaptor.getValue();
        assertThat(defaultConversation.getId()).isEqualTo(inserted.getId());
        assertThat(defaultConversation.getRoomId()).isEqualTo(inserted.getId());
        assertThat(defaultConversation.getUserId()).isEqualTo(USER_ID);
        assertThat(defaultConversation.getSeqNo()).isZero();
        assertThat(defaultConversation.getCreateTime()).isNotNull();
        assertThat(defaultConversation.getUpdateTime()).isNotNull();

        // active version pointer updated after the snapshot was created
        ArgumentCaptor<ChatRoomDO> updateCaptor = ArgumentCaptor.forClass(ChatRoomDO.class);
        verify(chatRoomMapper).updateById(updateCaptor.capture());
        ChatRoomDO updated = updateCaptor.getValue();
        assertThat(updated.getId()).isEqualTo(inserted.getId());
        assertThat(updated.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(updated.getCurrentConversationId()).isEqualTo(inserted.getId());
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
        ArgumentCaptor<ChatMessageDO> greetingCaptor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(chatMessageMapper).insert(greetingCaptor.capture());
        ChatMessageDO greeting = greetingCaptor.getValue();
        assertThat(greeting.getRoomId()).isEqualTo(inserted.getId());
        assertThat(greeting.getConversationId()).as("greeting belongs to the default conversation")
                .isEqualTo(inserted.getId());
        assertThat(greeting.getSenderType()).isEqualTo(AppConstants.SENDER_AGENT);
        assertThat(greeting.getSenderId()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(greeting.getContent()).isEqualTo("需要为你来做点什么！");
        assertThat(greeting.getRunId()).isNull();
        verifyNoInteractions(runMapper, previewMapper);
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
        verify(chatMessageMapper).insert(any(ChatMessageDO.class));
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
        verifyNoInteractions(chatMessageMapper);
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
                versionService, previewService, builderAgentService, runCoordinator, conversationMapper);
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
        verify(chatMessageMapper).deleteByRoomId(appId);
        verify(conversationMapper).delete(any(Wrapper.class));
        assertThat(conversations).as("default conversation row removed on failed creation").isEmpty();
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

    @Test
    void createAppFromCustomTemplateRestoresTemplateProjectAndRecordsTemplateName() throws IOException {
        AppTemplateDO template = AppTemplateDO.builder()
                .id("tpl-1").userId(USER_ID).name("我的 2048 模板")
                .treeHash("hash-1").fileCount(4).sizeBytes(1024L).build();
        when(templateService.requireOwnedTemplate("tpl-1")).thenReturn(template);
        doAnswer(invocation -> {
            Path root = invocation.getArgument(1);
            Files.createDirectories(root);
            Files.writeString(root.resolve("index.html"), "<html>template</html>");
            return null;
        }).when(templateService).restoreTemplateToAppRoot(eq(template), any(Path.class));
        CreateAppRequest request = new CreateAppRequest();
        request.setName("模板衍生应用");
        request.setTemplateId("tpl-1");

        CreateAppVO result = service.createApp(request);

        ChatRoomDO inserted = lastInsertedRoom();
        assertThat(inserted.getAppTemplate()).isEqualTo("tpl-1");
        assertThat(inserted.getAppTemplateName()).isEqualTo("我的 2048 模板");
        verify(templateService).requireOwnedTemplate("tpl-1");
        Path appRoot = baseDir.resolve(USER_ID).resolve(inserted.getId()).resolve("output");
        verify(templateService).restoreTemplateToAppRoot(template, appRoot);
        assertThat(appRoot.resolve("index.html")).hasContent("<html>template</html>");
        verify(versionService).createInitialVersion(any(ChatRoomDO.class), eq("应用模板：我的 2048 模板"));
        assertThat(result.getTemplate()).isEqualTo("tpl-1");
        assertThat(result.getTemplateName()).isEqualTo("我的 2048 模板");
        assertThat(result.getName()).isEqualTo("模板衍生应用");
    }

    @Test
    void createAppRejectsUnknownOrForeignCustomTemplateBeforeWriting() {
        when(templateService.requireOwnedTemplate("foreign-tpl"))
                .thenThrow(new ClientException(AppErrorCode.APP_TEMPLATE_NOT_FOUND));
        CreateAppRequest request = new CreateAppRequest();
        request.setTemplateId("foreign-tpl");

        assertThatThrownBy(() -> service.createApp(request))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));

        verifyNoInteractions(chatRoomMapper, previewService, versionService, builderAgentService, runCoordinator);
    }

    @Test
    void createAppWithPromptAndCustomTemplateSubmitsFirstRunOnTemplateV0() {
        AppTemplateDO template = AppTemplateDO.builder()
                .id("tpl-1").userId(USER_ID).name("模板").build();
        when(templateService.requireOwnedTemplate("tpl-1")).thenReturn(template);
        CreateAppRequest request = new CreateAppRequest();
        request.setName("衍生应用");
        request.setPrompt("把主题改成深色");
        request.setTemplateId("tpl-1");

        CreateAppVO result = service.createApp(request);

        String appId = lastInsertedRoom().getId();
        ArgumentCaptor<SubmitRunRequest> runCaptor = ArgumentCaptor.forClass(SubmitRunRequest.class);
        verify(runCoordinator).submitRun(eq(appId), runCaptor.capture());
        assertThat(runCaptor.getValue().getBaseVersionId()).isEqualTo(V0_ID);
        assertThat(runCaptor.getValue().getPrompt()).isEqualTo("把主题改成深色");
        assertThat(result.getRunId()).isEqualTo("run-1");
        verify(templateService).restoreTemplateToAppRoot(eq(template), any(Path.class));
    }

    @Test
    void updateAppRenamesOwnedAppNormalizesNameAndReturnsDetail() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        Date before = room.getUpdateTime();
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(previewService.getPreviewView(APP_ID, V0_ID)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_RUNNING).activeVersionId(V0_ID).build());
        when(versionMapper.selectById(V0_ID)).thenReturn(AppVersionDO.builder().id(V0_ID).versionNo(0).build());
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(runMapper.selectOne(any())).thenReturn(null);
        UpdateAppRequest request = new UpdateAppRequest();
        request.setName("  新的   应用名称  ");

        AppDetailVO detail = service.updateApp(APP_ID, request);

        assertThat(detail.getName()).isEqualTo("新的 应用名称");
        assertThat(room.getTitle()).isEqualTo("新的 应用名称");
        assertThat(room.getUpdateTime()).isAfter(before);
        // single-column update: only title + update_time; other columns (active_version_id,
        // current_conversation_id, ...) must never be written back from the stale in-memory room
        Map<String, Object> sets = verifyRoomSingleColumnUpdates(1).get(0);
        assertThat(sets).containsOnlyKeys("title", "update_time");
        assertThat(sets.get("title")).isEqualTo("新的 应用名称");
        assertThat(sets.get("update_time")).isInstanceOf(Date.class);
        assertThat(sets).doesNotContainKeys("active_version_id", "current_conversation_id");
    }

    @Test
    void updateAppRejectsBlankNameAndSkipsWriteWhenUnchanged() {
        ChatRoomDO room = appRoom(APP_ID, null);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        UpdateAppRequest blank = new UpdateAppRequest();
        blank.setName("   ");

        assertThatThrownBy(() -> service.updateApp(APP_ID, blank))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008"));
        assertNoRoomRowWrite();

        when(previewService.getPreviewView(APP_ID, null)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_STOPPED).build());
        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(null);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(runMapper.selectOne(any())).thenReturn(null);
        UpdateAppRequest same = new UpdateAppRequest();
        same.setName("待办应用");

        AppDetailVO detail = service.updateApp(APP_ID, same);

        assertThat(detail.getName()).isEqualTo("待办应用");
        assertNoRoomRowWrite();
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
        assertThat(detail.getCurrentConversationId())
                .as("null room pointer falls back to the default conversation id (appId)")
                .isEqualTo(APP_ID);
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
        assertThat(detail.getCurrentConversationId()).isEqualTo(APP_ID);
        assertThat(detail.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        verifyNoInteractions(versionMapper);
        verify(runCoordinator, never()).toRunVO(any());
    }

    @Test
    void getAppDetailReportsDefaultModelVisionSupportState() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(previewService.getPreviewView(APP_ID, V0_ID)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_STOPPED).build());
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(runMapper.selectOne(any())).thenReturn(null);

        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(ModelConfigDO.builder()
                .id("model-vision").userId(USER_ID).name("视觉模型").modelName("gpt-4o")
                .enabled(1).supportsVision(1).build());
        AppDetailVO visionDetail = service.getAppDetail(APP_ID);
        assertThat(visionDetail.isDefaultModelReady()).isTrue();
        assertThat(visionDetail.isDefaultModelSupportsVision()).isTrue();

        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(ModelConfigDO.builder()
                .id("model-text").userId(USER_ID).name("文本模型").modelName("gpt-4o-mini")
                .enabled(1).supportsVision(0).build());
        AppDetailVO textDetail = service.getAppDetail(APP_ID);
        assertThat(textDetail.isDefaultModelReady()).isTrue();
        assertThat(textDetail.isDefaultModelSupportsVision()).isFalse();

        // no default model at all -> ready=false and vision=false (never NPE)
        when(modelConfigService.getDefaultForUser(USER_ID)).thenReturn(null);
        AppDetailVO missingDetail = service.getAppDetail(APP_ID);
        assertThat(missingDetail.isDefaultModelReady()).isFalse();
        assertThat(missingDetail.isDefaultModelSupportsVision()).isFalse();
    }

    @Test
    void getAppDetailReportsTheCurrentConversationPointerWhenSet() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId("app-1-c2");
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(previewService.getPreviewView(APP_ID, V0_ID)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_STOPPED).build());
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(runMapper.selectOne(any())).thenReturn(null);

        AppDetailVO detail = service.getAppDetail(APP_ID);

        assertThat(detail.getCurrentConversationId()).isEqualTo("app-1-c2");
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
        assertThat(user.getConversationId()).as("legacy default-session message keeps its null conversation id")
                .isNull();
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
    void listMessagesDefaultConversationMatchesLegacyNullAndDefaultIds() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        Date base = new Date(1_000L);
        ChatMessageDO legacyUser = ChatMessageDO.builder()
                .id("msg-legacy").roomId(APP_ID).conversationId(null).senderType("USER").senderId(USER_ID)
                .content("旧需求").createTime(base).build();
        ChatMessageDO defaultAgent = ChatMessageDO.builder()
                .id("msg-default").roomId(APP_ID).conversationId(APP_ID).senderType("AGENT")
                .senderId(BUILDER_AGENT_ID).content("问候").createTime(new Date(2_000L)).build();
        ChatMessageDO otherUser = ChatMessageDO.builder()
                .id("msg-c1-user").roomId(APP_ID).conversationId("app-1-c1").senderType("USER").senderId(USER_ID)
                .content("新会话需求").createTime(new Date(3_000L)).build();
        ChatMessageDO otherAgent = ChatMessageDO.builder()
                .id("msg-c1-agent").roomId(APP_ID).conversationId("app-1-c1").senderType("AGENT")
                .senderId(BUILDER_AGENT_ID).content("新会话回复").createTime(new Date(4_000L)).build();
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(legacyUser, defaultAgent, otherUser, otherAgent));

        List<ChatMessageVO> messages = service.listMessages(APP_ID);

        assertThat(messages).extracting(ChatMessageVO::getId).containsExactly("msg-legacy", "msg-default");
        assertThat(messages.get(0).getConversationId()).isNull();
        assertThat(messages.get(1).getConversationId()).isEqualTo(APP_ID);
    }

    @Test
    void listMessagesNewConversationMatchesOnlyItsOwnMessages() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId("app-1-c2");
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        Date base = new Date(1_000L);
        ChatMessageDO legacyUser = ChatMessageDO.builder()
                .id("msg-legacy").roomId(APP_ID).conversationId(null).senderType("USER").senderId(USER_ID)
                .content("旧需求").createTime(base).build();
        ChatMessageDO defaultAgent = ChatMessageDO.builder()
                .id("msg-default").roomId(APP_ID).conversationId(APP_ID).senderType("AGENT")
                .senderId(BUILDER_AGENT_ID).content("问候").createTime(new Date(2_000L)).build();
        ChatMessageDO c1User = ChatMessageDO.builder()
                .id("msg-c1-user").roomId(APP_ID).conversationId("app-1-c1").senderType("USER").senderId(USER_ID)
                .content("上一会话").createTime(new Date(3_000L)).build();
        ChatMessageDO c2User = ChatMessageDO.builder()
                .id("msg-c2-user").roomId(APP_ID).conversationId("app-1-c2").senderType("USER").senderId(USER_ID)
                .content("新会话需求").createTime(new Date(4_000L)).build();
        ChatMessageDO c2Agent = ChatMessageDO.builder()
                .id("msg-c2-agent").roomId(APP_ID).conversationId("app-1-c2").senderType("AGENT")
                .senderId(BUILDER_AGENT_ID).content("新会话回复").createTime(new Date(5_000L)).build();
        when(chatMessageMapper.selectList(any()))
                .thenReturn(List.of(legacyUser, defaultAgent, c1User, c2User, c2Agent));

        List<ChatMessageVO> messages = service.listMessages(APP_ID);

        assertThat(messages).extracting(ChatMessageVO::getId).containsExactly("msg-c2-user", "msg-c2-agent");
        assertThat(messages).allSatisfy(message -> assertThat(message.getConversationId()).isEqualTo("app-1-c2"));
    }

    @Test
    void listMessagesExposesCapabilityAndAttachmentSnapshotsAndNullsThemWhenAbsent() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        ChatMessageDO withComposer = ChatMessageDO.builder()
                .id("msg-composer").roomId(APP_ID).conversationId(APP_ID).senderType("USER").senderId(USER_ID)
                .content("参考图片做一个行程地图")
                .capabilities("{\"skills\":[{\"id\":\"skill-1\",\"name\":\"trip-map-builder\"}],"
                        + "\"mcpConfigs\":[{\"id\":\"mcp-1\",\"name\":\"行情\"}]}")
                .attachments("[{\"id\":\"att-1\",\"fileName\":\"参考图.png\",\"mimeType\":\"image/png\","
                        + "\"sizeBytes\":12345},{\"id\":\"att-2\",\"fileName\":\"second.webp\","
                        + "\"mimeType\":\"image/webp\",\"sizeBytes\":99}]")
                .createTime(new Date(1_000L)).build();
        ChatMessageDO plain = ChatMessageDO.builder()
                .id("msg-plain").roomId(APP_ID).conversationId(APP_ID).senderType("AGENT")
                .senderId(BUILDER_AGENT_ID).content("好的").createTime(new Date(2_000L)).build();
        ChatMessageDO emptySnapshots = ChatMessageDO.builder()
                .id("msg-empty").roomId(APP_ID).conversationId(APP_ID).senderType("USER").senderId(USER_ID)
                .content("普通需求")
                .capabilities("{\"skills\":[],\"mcpConfigs\":[]}")
                .attachments("[]")
                .createTime(new Date(3_000L)).build();
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(withComposer, plain, emptySnapshots));

        List<ChatMessageVO> messages = service.listMessages(APP_ID);

        assertThat(messages).hasSize(3);
        ChatMessageVO composer = messages.get(0);
        assertThat(composer.getCapabilities()).isNotNull();
        assertThat(composer.getCapabilities().getSkills()).singleElement().satisfies(item -> {
            assertThat(item.getId()).isEqualTo("skill-1");
            assertThat(item.getName()).isEqualTo("trip-map-builder");
        });
        assertThat(composer.getCapabilities().getMcpConfigs()).singleElement().satisfies(item -> {
            assertThat(item.getId()).isEqualTo("mcp-1");
            assertThat(item.getName()).isEqualTo("行情");
        });
        assertThat(composer.getAttachments()).extracting(AppAttachmentVO::getId).containsExactly("att-1", "att-2");
        assertThat(composer.getAttachments().get(0).getFileName()).isEqualTo("参考图.png");
        assertThat(composer.getAttachments().get(0).getMimeType()).isEqualTo("image/png");
        assertThat(composer.getAttachments().get(0).getSizeBytes()).isEqualTo(12345L);
        assertThat(composer.getAttachments().get(1).getMimeType()).isEqualTo("image/webp");

        // legacy messages without snapshot columns keep the fields null
        assertThat(messages.get(1).getCapabilities()).isNull();
        assertThat(messages.get(1).getAttachments()).isNull();
        // empty arrays in the snapshot columns normalize to null ("no capabilities / images")
        assertThat(messages.get(2).getCapabilities()).isNull();
        assertThat(messages.get(2).getAttachments()).isNull();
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
        // pre-lock fast 404 -> pre-lock run check -> lock -> room re-read -> run re-check ->
        // target re-read under the lock -> switch
        InOrder order = inOrder(chatRoomMapper, versionService, runMapper);
        order.verify(chatRoomMapper).selectOne(any());
        order.verify(versionService).requireVersion(room, V1_ID);
        order.verify(runMapper).selectActiveByRoom(APP_ID);
        order.verify(chatRoomMapper).selectOne(any());
        order.verify(runMapper).selectActiveByRoom(APP_ID);
        order.verify(versionService).requireVersion(room, V1_ID);
        order.verify(versionService).switchActiveVersion(room, target);
    }

    @Test
    void activateVersionUsesTheRoomAndTargetRereadUnderTheLock() {
        ChatRoomDO staleRoom = appRoom(APP_ID, V0_ID);
        staleRoom.setTitle("旧标题");
        staleRoom.setCurrentConversationId(APP_ID);
        ChatRoomDO lockedRoom = appRoom(APP_ID, V0_ID);
        lockedRoom.setTitle("并发重命名后的标题");
        lockedRoom.setCurrentConversationId(APP_ID + "-c1");
        AppVersionDO staleTarget = version(V1_ID, APP_ID, 1);
        AppVersionDO freshTarget = version(V1_ID, APP_ID, 3);
        when(chatRoomMapper.selectOne(any())).thenReturn(staleRoom, lockedRoom);
        when(versionService.requireVersion(staleRoom, V1_ID)).thenReturn(staleTarget);
        when(versionService.requireVersion(lockedRoom, V1_ID)).thenReturn(freshTarget);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(versionService.switchActiveVersion(lockedRoom, freshTarget)).thenReturn(freshTarget);
        when(previewService.getPreviewView(APP_ID, V1_ID)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .activeVersionId(V1_ID)
                .build());

        ActivateVersionVO result = service.activateVersion(APP_ID, V1_ID);

        assertThat(result.getActiveVersionId()).isEqualTo(V1_ID);
        assertThat(result.getActiveVersionNo())
                .as("version metadata comes from the target re-read under the lock")
                .isEqualTo(3);
        verify(versionService).requireVersion(staleRoom, V1_ID);
        verify(versionService).requireVersion(lockedRoom, V1_ID);
        verify(versionService).switchActiveVersion(lockedRoom, freshTarget);
        verify(versionService, never()).switchActiveVersion(staleRoom, staleTarget);
        // the stale pre-lock room instance is only used for the fast guards; the locked room
        // (carrying the concurrent rename/conversation pointer) is what gets switched
        assertThat(staleRoom.getTitle()).isEqualTo("旧标题");
        assertThat(staleRoom.getCurrentConversationId()).isEqualTo(APP_ID);
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateVersionRejectsATargetThatDisappearedBeforeTheLockWithA020005() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        AppVersionDO target = version(V1_ID, APP_ID, 1);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(versionService.requireVersion(room, V1_ID))
                .thenReturn(target)
                .thenThrow(new ServiceException("应用版本不存在", AppErrorCode.APP_VERSION_NOT_FOUND));
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);

        assertThatThrownBy(() -> service.activateVersion(APP_ID, V1_ID))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> {
                    assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("A020005");
                    assertThat(((ServiceException) ex).getErrorMessage()).contains("版本不存在");
                });

        // the pre-lock lookup saw the target; the lock-held re-lookup rejected it (MINOR-2)
        verify(versionService, times(2)).requireVersion(room, V1_ID);
        verify(versionService, never()).switchActiveVersion(any(), any());
        verify(previewService, never()).getPreviewView(anyString(), any());
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        assertThat(lockRegistry.isLocked(APP_ID)).as("lock released when the locked target vanished").isFalse();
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
        // the target is not re-read under the lock: the raced active run rejects first
        verify(versionService, times(1)).requireVersion(room, V1_ID);
        verify(chatRoomMapper, times(2)).selectOne(any());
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
    // AppVersionService.switchActiveVersion (MAJOR-2 single-column write)
    // ------------------------------------------------------------------

    @Test
    void switchActiveVersionWritesOnlyActiveVersionColumnsThroughSingleColumnUpdate() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setTitle("并发改名后的标题");
        room.setCurrentConversationId(APP_ID + "-c1");
        AppVersionDO previous = version(V0_ID, APP_ID, 0);
        AppVersionDO target = version(V1_ID, APP_ID, 1);
        when(versionMapper.selectById(V0_ID)).thenReturn(previous);
        AppVersionService realVersionService = spy(new AppVersionService(versionMapper, chatRoomMapper,
                new AppSnapshotSupport(), previewService, workspaceProperties, properties));
        doNothing().when(realVersionService).restoreToAppRoot(room, target);
        when(previewService.ensurePreview(APP_ID, USER_ID, null)).thenReturn(AppPreviewVO.builder()
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .activeVersionId(V1_ID)
                .build());

        AppVersionDO activated = realVersionService.switchActiveVersion(room, target);

        assertThat(activated).isSameAs(target);
        // in-memory room still reflects the switch for callers...
        assertThat(room.getActiveVersionId()).isEqualTo(V1_ID);
        assertThat(room.getUpdateTime()).isNotNull();
        // ...but the persisted write touches only active_version_id + update_time, so the
        // concurrent title / conversation pointer on the row are never overwritten
        Map<String, Object> sets = verifyRoomSingleColumnUpdates(1).get(0);
        assertThat(sets).containsOnlyKeys("active_version_id", "update_time");
        assertThat(sets.get("active_version_id")).isEqualTo(V1_ID);
        assertThat(sets.get("update_time")).isInstanceOf(Date.class);
        assertThat(sets).doesNotContainKeys("title", "current_conversation_id");
        verify(previewService).ensurePreview(APP_ID, USER_ID, null);
    }

    // ------------------------------------------------------------------
    // build conversations
    // ------------------------------------------------------------------

    @Test
    void listConversationsSynthesizesTheDefaultConversationForALegacyRoom() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        Date t1 = new Date(1_000L);
        Date t2 = new Date(2_000L);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(
                ChatMessageDO.builder().id("m1").roomId(APP_ID).conversationId(null).senderType("USER")
                        .senderId(USER_ID).content("把界面改成深色主题").createTime(t1).build(),
                ChatMessageDO.builder().id("m2").roomId(APP_ID).conversationId(null).senderType("AGENT")
                        .senderId(BUILDER_AGENT_ID).content("好的").createTime(t2).build()));

        List<AppConversationVO> list = service.listConversations(APP_ID);

        assertThat(list).singleElement().satisfies(vo -> {
            assertThat(vo.getId()).isEqualTo(APP_ID);
            assertThat(vo.getSeqNo()).isZero();
            assertThat(vo.getTitle()).isEqualTo("把界面改成深色主题");
            assertThat(vo.isCurrent()).isTrue();
            assertThat(vo.getMessageCount()).isEqualTo(2);
            assertThat(vo.getCreateTime()).isEqualTo(room.getCreateTime());
            assertThat(vo.getUpdateTime()).isEqualTo(room.getUpdateTime());
        });
        // listing never materializes the synthesized default row or rewrites the room
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        assertNoRoomRowWrite();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void listConversationsReportsTheCurrentFlagAndMessageCountPerConversation() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(conversationRow(APP_ID, APP_ID, 0, new Date(1_000L)));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, new Date(2_000L)));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(
                ChatMessageDO.builder().id("m1").roomId(APP_ID).conversationId(null).senderType("USER")
                        .senderId(USER_ID).content("默认会话需求").createTime(new Date(1_100L)).build(),
                ChatMessageDO.builder().id("m2").roomId(APP_ID).conversationId(APP_ID).senderType("AGENT")
                        .senderId(BUILDER_AGENT_ID).content("默认会话回复").createTime(new Date(1_200L)).build(),
                ChatMessageDO.builder().id("m3").roomId(APP_ID).conversationId(APP_ID + "-c1").senderType("USER")
                        .senderId(USER_ID).content("  新会话   第一个需求  ").createTime(new Date(2_100L)).build(),
                ChatMessageDO.builder().id("m4").roomId(APP_ID).conversationId(APP_ID + "-c1").senderType("AGENT")
                        .senderId(BUILDER_AGENT_ID).content("新会话回复").createTime(new Date(2_200L)).build()));

        List<AppConversationVO> list = service.listConversations(APP_ID);

        assertThat(list).hasSize(2);
        AppConversationVO defaultConversation = list.get(0);
        assertThat(defaultConversation.getId()).isEqualTo(APP_ID);
        assertThat(defaultConversation.getTitle()).isEqualTo("默认会话需求");
        assertThat(defaultConversation.getMessageCount()).isEqualTo(2);
        assertThat(defaultConversation.isCurrent()).isFalse();
        AppConversationVO newConversation = list.get(1);
        assertThat(newConversation.getId()).isEqualTo(APP_ID + "-c1");
        assertThat(newConversation.getSeqNo()).isEqualTo(1);
        assertThat(newConversation.getTitle()).isEqualTo("新会话 第一个需求");
        assertThat(newConversation.getMessageCount()).isEqualTo(2);
        assertThat(newConversation.isCurrent()).isTrue();
    }

    @Test
    void updateConversationCapabilitiesValidatesMountsPersistsAndReturnsTheConversationList() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(conversationRow(APP_ID, APP_ID, 0, new Date(1_000L)));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, new Date(2_000L)));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(SkillPackageDO.builder()
                .id("skill-1").userId(USER_ID).name("trip-map-builder").enabled(1).deleted(0).build()));
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(McpConfigDO.builder()
                .id("mcp-1").userId(USER_ID).name("行情").enabled(1).deleted(0).build()));

        List<AppConversationVO> list = service.updateConversationCapabilities(
                APP_ID, APP_ID + "-c1", capabilitiesRequest(List.of("skill-1"), List.of("mcp-1")));

        assertThat(list).hasSize(2);
        assertThat(list.get(0).getSkillIds()).isEmpty();
        assertThat(list.get(0).getMcpConfigIds()).isEmpty();
        assertThat(list.get(1).getSkillIds()).containsExactly("skill-1");
        assertThat(list.get(1).getMcpConfigIds()).containsExactly("mcp-1");
        assertThat(conversationUpdates).singleElement().satisfies(update -> {
            assertThat(update.getId()).isEqualTo(APP_ID + "-c1");
            assertThat(update.getSkillIds()).isEqualTo("[\"skill-1\"]");
            assertThat(update.getMcpConfigIds()).isEqualTo("[\"mcp-1\"]");
            assertThat(update.getRoomId()).as("only mount columns + update_time are written").isNull();
        });
        // capability writes are explicitly allowed while a run is active: no run guard, no app lock
        verify(runMapper, never()).selectActiveByRoom(anyString());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        // pointer/title/version columns are never rewritten
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        verify(chatRoomMapper, never()).update(isNull(), any());
        verifyNoInteractions(versionService, previewService);
    }

    @Test
    void updateConversationCapabilitiesRejectsUnavailableSkillOrMcpAndInvalidConversation() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, new Date(1_000L)));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        // skill not returned by the owned/enabled/not-deleted filter -> A020016, no conversation write
        when(skillPackageMapper.selectList(any())).thenReturn(List.of());
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.updateConversationCapabilities(
                APP_ID, APP_ID, capabilitiesRequest(List.of("skill-missing"), List.of())))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020016");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("所选 Skill 不存在、已停用或无权访问");
                });

        // skill resolves, MCP does not -> A020017
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(SkillPackageDO.builder()
                .id("skill-1").userId(USER_ID).name("trip-map-builder").enabled(1).deleted(0).build()));
        assertThatThrownBy(() -> service.updateConversationCapabilities(
                APP_ID, APP_ID, capabilitiesRequest(List.of("skill-1"), List.of("mcp-missing"))))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020017");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("所选 MCP 配置不存在、已停用或无权访问");
                });

        // mounts valid, conversation unknown -> A020015
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(McpConfigDO.builder()
                .id("mcp-1").userId(USER_ID).name("行情").enabled(1).deleted(0).build()));
        assertThatThrownBy(() -> service.updateConversationCapabilities(
                APP_ID, "app-1-c9", capabilitiesRequest(List.of("skill-1"), List.of("mcp-1"))))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020015");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("会话不存在");
                });

        assertThat(conversationUpdates).isEmpty();
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        verify(chatRoomMapper, never()).update(isNull(), any());
    }

    @Test
    void updateConversationCapabilitiesWithNullRequestClearsMountsAndMaterializesTheDefaultRow() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        List<AppConversationVO> list = service.updateConversationCapabilities(APP_ID, APP_ID, null);

        assertThat(list).singleElement().satisfies(vo -> {
            assertThat(vo.getId()).isEqualTo(APP_ID);
            assertThat(vo.getSkillIds()).isEmpty();
            assertThat(vo.getMcpConfigIds()).isEmpty();
        });
        // empty mounts never query the Skill / MCP tables
        verifyNoInteractions(skillPackageMapper, mcpConfigMapper);
        // legacy room without a conversation row: default row is materialized and cleared to []
        assertThat(conversations).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(APP_ID);
            assertThat(row.getSeqNo()).isZero();
            assertThat(row.getSkillIds()).isEqualTo("[]");
            assertThat(row.getMcpConfigIds()).isEqualTo("[]");
        });
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        verifyNoInteractions(versionService, previewService, runCoordinator);
    }

    @Test
    void createConversationInsertsNextSequenceMakesItCurrentAndReturnsTheFullList() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());
        Date before = room.getUpdateTime();

        List<AppConversationVO> list = service.createConversation(APP_ID);

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        AppConversationVO defaultConversation = list.get(0);
        assertThat(defaultConversation.getSeqNo()).isZero();
        assertThat(defaultConversation.isCurrent()).isFalse();
        assertThat(defaultConversation.getTitle()).isEqualTo("初始会话");
        assertThat(defaultConversation.getMessageCount()).isZero();
        AppConversationVO created = list.get(1);
        assertThat(created.getId()).isEqualTo(APP_ID + "-c1");
        assertThat(created.getSeqNo()).isEqualTo(1);
        assertThat(created.isCurrent()).isTrue();
        assertThat(created.getTitle()).isEqualTo("新会话 1");
        assertThat(created.getMessageCount()).isZero();
        assertThat(created.getCreateTime()).isNotNull();
        assertThat(created.getUpdateTime()).isNotNull();

        ArgumentCaptor<AppConversationDO> rowCaptor = ArgumentCaptor.forClass(AppConversationDO.class);
        verify(conversationMapper).insert(rowCaptor.capture());
        AppConversationDO insertedRow = rowCaptor.getValue();
        assertThat(insertedRow.getId()).isEqualTo(APP_ID + "-c1");
        assertThat(insertedRow.getRoomId()).isEqualTo(APP_ID);
        assertThat(insertedRow.getUserId()).isEqualTo(USER_ID);
        assertThat(insertedRow.getSeqNo()).isEqualTo(1);

        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(room.getUpdateTime()).isAfter(before);
        assertPointerUpdate(verifyRoomSingleColumnUpdates(1).get(0), APP_ID + "-c1");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        // a conversation switch must not touch versions, files, previews or agent execution
        verifyNoInteractions(versionService, previewService, runCoordinator);
    }

    @Test
    void createConversationMaterializesTheMissingDefaultRowAndContinuesFromTheMaxSequence() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        // legacy room without any conversation row: default (seq 0) is materialized first, then c1
        List<AppConversationVO> first = service.createConversation(APP_ID);

        assertThat(first).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(first.get(0).getSeqNo()).isZero();
        assertThat(first.get(1).getSeqNo()).isEqualTo(1);
        assertThat(first.get(1).isCurrent()).isTrue();
        assertThat(conversations).extracting(AppConversationDO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");

        // next one continues from max(seq_no) + 1 even though c1 is current now
        List<AppConversationVO> second = service.createConversation(APP_ID);

        assertThat(second).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c2");
        assertThat(second.get(2).getSeqNo()).isEqualTo(2);
        assertThat(second.get(2).isCurrent()).isTrue();
        assertThat(conversations).extracting(AppConversationDO::getSeqNo).containsExactly(0, 1, 2);
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c2");
        List<Map<String, Object>> pointerUpdates = verifyRoomSingleColumnUpdates(2);
        assertPointerUpdate(pointerUpdates.get(0), APP_ID + "-c1");
        assertPointerUpdate(pointerUpdates.get(1), APP_ID + "-c2");
    }

    @Test
    void createConversationRetriesAfterADuplicateKeyConflict() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        when(conversationMapper.insert(any(AppConversationDO.class))).thenAnswer(invocation -> {
            AppConversationDO row = invocation.getArgument(0);
            if (attempts.incrementAndGet() == 1) {
                // another writer won the same sequence: the row exists and the insert conflicts
                conversations.add(copyConversation(row));
                throw new DuplicateKeyException("duplicate conversation " + row.getId());
            }
            conversations.add(copyConversation(row));
            return 1;
        });

        List<AppConversationVO> list = service.createConversation(APP_ID);

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(list).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c2");
        assertThat(list.get(2).isCurrent()).isTrue();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c2");
        assertPointerUpdate(verifyRoomSingleColumnUpdates(1).get(0), APP_ID + "-c2");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void createConversationReportsBusyAfterRepeatedConflictsWithoutUpdatingTheRoom() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());
        when(conversationMapper.insert(any(AppConversationDO.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        assertThatThrownBy(() -> service.createConversation(APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002"));

        verify(conversationMapper, times(3)).insert(any(AppConversationDO.class));
        assertNoRoomRowWrite();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateConversationSwitchesToAnExistingConversationAndUpdatesTheRoomPointer() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());
        Date before = room.getUpdateTime();

        List<AppConversationVO> list = service.activateConversation(APP_ID, APP_ID + "-c1");

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(list.get(0).isCurrent()).isFalse();
        assertThat(list.get(1).isCurrent()).isTrue();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(room.getUpdateTime()).isAfter(before);
        assertPointerUpdate(verifyRoomSingleColumnUpdates(1).get(0), APP_ID + "-c1");
        verify(conversationMapper).selectById(APP_ID + "-c1");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
        verifyNoInteractions(versionService, previewService, runCoordinator);
    }

    @Test
    void activateCurrentConversationIsIdempotentWithoutWriting() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());
        Date before = room.getUpdateTime();

        List<AppConversationVO> list = service.activateConversation(APP_ID, "  " + APP_ID + "-c1  ");

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(list.get(1).isCurrent()).isTrue();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(room.getUpdateTime()).isEqualTo(before);
        assertNoRoomRowWrite();
        verify(conversationMapper, never()).selectById(anyString());
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateConversationAllowsTheVirtualDefaultConversationWhenItsRowIsMissing() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        List<AppConversationVO> list = service.activateConversation(APP_ID, APP_ID);

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(list.get(0).isCurrent()).isTrue();
        assertThat(list.get(0).getSeqNo()).isZero();
        assertThat(list.get(1).isCurrent()).isFalse();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertPointerUpdate(verifyRoomSingleColumnUpdates(1).get(0), APP_ID);
        // switching back to the virtual default never materializes a row
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void activateConversationRejectsUnknownForeignAndBlankConversationsWithA020015() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, null));
        conversations.add(AppConversationDO.builder()
                .id("app-2-c1").roomId("app-2").userId(OTHER_USER_ID).seqNo(1)
                .createTime(new Date()).updateTime(new Date()).build());
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        for (String candidate : new String[]{"missing", "app-2-c1", "   ", null}) {
            assertThatThrownBy(() -> service.activateConversation(APP_ID, candidate))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> {
                        assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020015");
                        assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("会话不存在");
                    });
        }

        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertNoRoomRowWrite();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void createAndActivateConversationRejectWhileARunIsActiveWithA020001() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(AppRunDO.builder()
                .id("run-active").roomId(APP_ID).status("RUNNING").build());

        assertThatThrownBy(() -> service.createConversation(APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));
        assertThatThrownBy(() -> service.activateConversation(APP_ID, APP_ID + "-c1"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));
        assertThatThrownBy(() -> service.deleteConversation(APP_ID, APP_ID + "-c1"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));

        verifyNoInteractions(conversationMapper);
        assertNoRoomRowWrite();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void createAndActivateConversationRejectWithA020002WhenThePerAppLockIsHeld() throws Exception {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);

        withLockHeldByAnotherThread(APP_ID, () -> {
            assertThatThrownBy(() -> service.createConversation(APP_ID))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002"));
            assertThatThrownBy(() -> service.activateConversation(APP_ID, APP_ID + "-c1"))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002"));
            assertThatThrownBy(() -> service.deleteConversation(APP_ID, APP_ID + "-c1"))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002"));
        });

        verifyNoInteractions(conversationMapper);
        assertNoRoomRowWrite();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void createConversationRechecksTheActiveRunAfterAcquiringTheLock() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        when(chatRoomMapper.selectOne(any())).thenReturn(room);
        when(runMapper.selectActiveByRoom(APP_ID))
                .thenReturn(null)
                .thenReturn(AppRunDO.builder().id("run-raced").roomId(APP_ID).status("QUEUED").build());

        assertThatThrownBy(() -> service.createConversation(APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));

        verify(runMapper, times(2)).selectActiveByRoom(APP_ID);
        verifyNoInteractions(conversationMapper);
        assertNoRoomRowWrite();
        assertThat(lockRegistry.isLocked(APP_ID)).as("lock released on the raced busy path").isFalse();
    }

    @Test
    void conversationOperationsRejectForeignAppsBeforeTouchingConversationData() {
        when(chatRoomMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.listConversations(APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> service.createConversation(APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> service.activateConversation(APP_ID, APP_ID + "-c1"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> service.deleteConversation(APP_ID, APP_ID + "-c1"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));

        verifyNoInteractions(conversationMapper, chatMessageMapper);
        assertNoRoomRowWrite();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteConversationRemovesOnlyTheSelectedConversationClearsAgentStateAndFallsBackToDefault() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c1", 1, null));
        conversations.add(conversationRow(APP_ID, APP_ID + "-c2", 2, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);

        List<AppConversationVO> list = service.deleteConversation(APP_ID, APP_ID + "-c1");

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c2");
        assertThat(list.get(0).isCurrent()).isTrue();
        assertThat(list.get(1).isCurrent()).isFalse();
        assertThat(conversations).extracting(AppConversationDO::getId).containsExactly(APP_ID, APP_ID + "-c2");
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        verify(conversationMapper).deleteById(APP_ID + "-c1");
        verify(chatMessageMapper).delete(any(Wrapper.class));
        verify(agentEngine).clearSessions(eq(USER_ID), eq(APP_ID + "-c1"), eq(List.of()));
        List<Map<String, Object>> roomUpdates = verifyRoomSingleColumnUpdates(1);
        assertPointerUpdate(roomUpdates.get(0), APP_ID);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteDefaultConversationIsRejectedWithA020020() {
        ChatRoomDO room = appRoom(APP_ID, V0_ID);
        room.setCurrentConversationId(APP_ID);
        conversations.add(conversationRow(APP_ID, APP_ID, 0, null));
        when(chatRoomMapper.selectOne(any())).thenReturn(room);

        assertThatThrownBy(() -> service.deleteConversation(APP_ID, APP_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020020");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("默认会话不可删除");
                });

        assertThat(conversations).hasSize(1);
        verify(conversationMapper, never()).deleteById(anyString());
        verifyNoInteractions(agentEngine);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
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

    private static UpdateConversationCapabilitiesRequest capabilitiesRequest(List<String> skillIds,
                                                                            List<String> mcpConfigIds) {
        UpdateConversationCapabilitiesRequest request = new UpdateConversationCapabilitiesRequest();
        request.setSkillIds(skillIds);
        request.setMcpConfigIds(mcpConfigIds);
        return request;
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
                .appTemplateName(source.getAppTemplateName())
                .activeVersionId(source.getActiveVersionId())
                .currentConversationId(source.getCurrentConversationId())
                .createTime(source.getCreateTime())
                .updateTime(source.getUpdateTime())
                .deleted(source.getDeleted())
                .build();
    }

    private static AppConversationDO copyConversation(AppConversationDO source) {
        if (source == null) {
            return null;
        }
        return AppConversationDO.builder()
                .id(source.getId())
                .roomId(source.getRoomId())
                .userId(source.getUserId())
                .seqNo(source.getSeqNo())
                .skillIds(source.getSkillIds())
                .mcpConfigIds(source.getMcpConfigIds())
                .createTime(source.getCreateTime())
                .updateTime(source.getUpdateTime())
                .build();
    }

    private AppConversationDO conversationRow(String appId, String id, int seqNo, Date createTime) {
        return AppConversationDO.builder()
                .id(id)
                .roomId(appId)
                .userId(USER_ID)
                .seqNo(seqNo)
                .createTime(createTime == null ? new Date(1_700_000_000_000L) : createTime)
                .updateTime(createTime == null ? new Date(1_700_000_000_000L) : createTime)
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

    // ------------------------------------------------------------------
    // single-column room update assertions (MAJOR-2)
    // ------------------------------------------------------------------

    private void assertNoRoomRowWrite() {
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        verify(chatRoomMapper, never()).update(isNull(), any());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private List<Map<String, Object>> verifyRoomSingleColumnUpdates(int expectedCalls) {
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(chatRoomMapper, times(expectedCalls)).update(isNull(), captor.capture());
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        return captor.getAllValues().stream().map(AppServiceTest::extractSetValues).toList();
    }

    private static void assertPointerUpdate(Map<String, Object> sets, String expectedConversationId) {
        assertThat(sets).as("single-column update touches only current_conversation_id and update_time")
                .containsOnlyKeys("current_conversation_id", "update_time");
        assertThat(sets.get("current_conversation_id")).isEqualTo(expectedConversationId);
        assertThat(sets.get("update_time")).isInstanceOf(Date.class);
        assertThat(sets).doesNotContainKeys("title", "active_version_id");
    }

    private static Map<String, Object> extractSetValues(Wrapper<?> wrapper) {
        if (!(wrapper instanceof LambdaUpdateWrapper<?> lambdaUpdate)) {
            throw new AssertionError("expected a LambdaUpdateWrapper but was "
                    + (wrapper == null ? null : wrapper.getClass().getName()));
        }
        String sqlSet = lambdaUpdate.getSqlSet();
        Map<String, Object> params = lambdaUpdate.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        if (sqlSet == null || sqlSet.isBlank()) {
            return values;
        }
        Matcher matcher = SET_PATTERN.matcher(sqlSet);
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        return values;
    }
}
