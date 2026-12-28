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

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.dao.entity.AppAttachmentDO;
import com.hh.ai.app.dao.entity.AppConversationDO;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppRunEventDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppAttachmentMapper;
import com.hh.ai.app.dao.mapper.AppConversationMapper;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunEventMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.exception.ClientException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Application deletion: cleans the app's own workspace, snapshots, runtime resources,
 * messages, runs/events and version rows, while saved templates (independent snapshot and
 * thumbnail copies) must survive. Active runs and lock contention reject deletion.
 */
class AppDeletionServiceTest {

    private static final String USER_ID = "user-1";
    private static final String APP_ID = "app-1";

    @TempDir
    Path tempDir;

    private ChatRoomMapper chatRoomMapper;
    private ChatMessageMapper chatMessageMapper;
    private AppPreviewMapper previewMapper;
    private AppRunMapper runMapper;
    private AppRunEventMapper eventMapper;
    private AppVersionMapper versionMapper;
    private AppPreviewService previewService;
    private AppBuilderAgentService builderAgentService;
    private AgentEngine agentEngine;
    private AppLockRegistry lockRegistry;
    private WorkspaceProperties workspaceProperties;
    private AppVersionService versionService;
    private AppConversationMapper conversationMapper;
    private AppConversationService conversationService;
    private AppAttachmentMapper attachmentMapper;
    private AppDeletionService service;
    private Path baseDir;
    private ChatRoomDO room;
    private AgentDO builder;

    @BeforeEach
    void setUp() {
        initTableInfo(ChatRoomDO.class, AppRunDO.class, AppRunEventDO.class, AppVersionDO.class, AppPreviewDO.class,
                AppConversationDO.class, AppAttachmentDO.class);
        baseDir = tempDir.toAbsolutePath().normalize();
        workspaceProperties = new WorkspaceProperties(baseDir.toString());
        chatRoomMapper = mock(ChatRoomMapper.class);
        chatMessageMapper = mock(ChatMessageMapper.class);
        previewMapper = mock(AppPreviewMapper.class);
        runMapper = mock(AppRunMapper.class);
        eventMapper = mock(AppRunEventMapper.class);
        versionMapper = mock(AppVersionMapper.class);
        previewService = mock(AppPreviewService.class);
        builderAgentService = mock(AppBuilderAgentService.class);
        agentEngine = mock(AgentEngine.class);
        lockRegistry = new AppLockRegistry();
        versionService = new AppVersionService(versionMapper, chatRoomMapper, new AppSnapshotSupport(),
                previewService, workspaceProperties, new AppProperties());
        conversationMapper = mock(AppConversationMapper.class);
        attachmentMapper = mock(AppAttachmentMapper.class);
        conversationService = new AppConversationService(conversationMapper, chatMessageMapper, chatRoomMapper, runMapper);
        service = new AppDeletionService(chatRoomMapper, chatMessageMapper, previewMapper, runMapper, eventMapper,
                versionMapper, versionService, previewService, builderAgentService, agentEngine,
                lockRegistry, workspaceProperties, conversationService, attachmentMapper);
        room = ChatRoomDO.builder()
                .id(APP_ID).ownerId(USER_ID).title("待删应用")
                .roomType(AppConstants.ROOM_TYPE_APP).deleted(0).build();
        builder = AgentDO.builder()
                .id("builder-1").userId(USER_ID).name(AppConstants.BUILDER_AGENT_NAME)
                .agentType(AppConstants.AGENT_TYPE_APP_BUILDER).deleted(0).build();
        when(builderAgentService.findBuilderAgent(USER_ID)).thenReturn(builder);
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null);
        when(conversationMapper.selectList(any())).thenReturn(List.of(
                conversationRow(APP_ID, 0, new Date(1_000L)),
                conversationRow(APP_ID + "-c1", 1, new Date(2_000L))));
    }

    @Test
    void deleteAppRemovesTheAppsSpaceResourcesButKeepsSavedTemplateSnapshots() throws IOException {
        Path roomDir = baseDir.resolve(USER_ID).resolve(APP_ID);
        Path sourceFile = roomDir.resolve("output").resolve("src").resolve("App.tsx");
        Files.createDirectories(sourceFile.getParent());
        Files.writeString(sourceFile, "export default function App() { return null; }");
        Path artifact = roomDir.resolve("artifacts").resolve("screenshot-desktop-1.png");
        Files.createDirectories(artifact.getParent());
        Files.writeString(artifact, "png");
        Path attachmentFile = roomDir.resolve("attachments").resolve("att-1.png");
        Files.createDirectories(attachmentFile.getParent());
        Files.writeString(attachmentFile, "png-bytes");
        Path appSnapshotDir = baseDir.resolve("_app_versions").resolve(USER_ID).resolve(APP_ID);
        Files.createDirectories(appSnapshotDir);
        Files.writeString(appSnapshotDir.resolve("v0.tar.gz"), "snapshot");
        Path templateSnapshot = baseDir.resolve("_app_versions").resolve("_templates")
                .resolve(USER_ID).resolve("tpl-1.tar.gz");
        Files.createDirectories(templateSnapshot.getParent());
        Files.writeString(templateSnapshot, "template-snapshot");
        Path templateThumbnail = baseDir.resolve("_app_templates").resolve(USER_ID)
                .resolve("tpl-1").resolve("thumbnail.png");
        Files.createDirectories(templateThumbnail.getParent());
        Files.writeString(templateThumbnail, "template-thumbnail");

        service.deleteApp(room);

        verify(previewService).removeAppRuntime(APP_ID);
        verify(agentEngine).clearSessions(USER_ID, APP_ID, List.of(builder));
        verify(agentEngine).clearSessions(USER_ID, APP_ID + "-c1", List.of());
        verify(agentEngine).clearRoomSandboxState(APP_ID);
        verify(eventMapper).delete(any(Wrapper.class));
        verify(runMapper).delete(any(Wrapper.class));
        verify(versionMapper).delete(any(Wrapper.class));
        verify(previewMapper).deleteById(APP_ID);
        // attachment rows are removed explicitly; the files go with the workspace room directory
        ArgumentCaptor<Wrapper> attachmentDeleteCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(attachmentMapper).delete(attachmentDeleteCaptor.capture());
        assertThat(attachmentDeleteCaptor.getValue().getSqlSegment()).contains("room_id =");
        assertThat(wrapperValues(attachmentDeleteCaptor.getValue())).contains(APP_ID);
        verify(chatMessageMapper).deleteByRoomId(APP_ID);
        ArgumentCaptor<Wrapper> conversationDeleteCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(conversationMapper).delete(conversationDeleteCaptor.capture());
        assertThat(conversationDeleteCaptor.getValue().getSqlSegment()).contains("room_id =");
        assertThat(wrapperValues(conversationDeleteCaptor.getValue())).contains(APP_ID);
        verify(chatRoomMapper).deleteById(APP_ID);

        assertThat(roomDir).doesNotExist();
        assertThat(attachmentFile).doesNotExist();
        assertThat(appSnapshotDir).doesNotExist();
        assertThat(templateSnapshot).exists().hasContent("template-snapshot");
        assertThat(templateThumbnail).exists().hasContent("template-thumbnail");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteAppRejectsWhileARunIsActive() {
        when(runMapper.selectActiveByRoom(APP_ID))
                .thenReturn(AppRunDO.builder().id("run-1").roomId(APP_ID).status("RUNNING").build());

        assertThatThrownBy(() -> service.deleteApp(room))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));

        verifyNoInteractions(previewService, agentEngine, eventMapper, versionMapper, previewMapper,
                chatMessageMapper, chatRoomMapper, conversationMapper);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteAppRejectsWhenThePerAppLockIsBusy() throws Exception {
        withLockHeldByAnotherThread(() -> {
            assertThatThrownBy(() -> service.deleteApp(room))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002"));
            verifyNoInteractions(previewService, agentEngine, chatRoomMapper, conversationMapper);
        });
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteAppContinuesWhenClearingAgentSessionsFails() {
        doThrow(new RuntimeException("redis down"))
                .when(agentEngine).clearSessions(anyString(), anyString(), anyList());

        service.deleteApp(room);

        verify(chatMessageMapper).deleteByRoomId(APP_ID);
        verify(chatRoomMapper).deleteById(APP_ID);
        verify(conversationMapper).delete(any(Wrapper.class));
        verify(previewService).removeAppRuntime(APP_ID);
        assertThat(baseDir.resolve(USER_ID).resolve(APP_ID)).doesNotExist();
        verify(builderAgentService, never()).ensureBuilderAgent(any());
    }

    @Test
    void deleteAppClearsAgentStateForEveryConversationEvenWhenTheDefaultRowIsMissing() {
        when(conversationMapper.selectList(any())).thenReturn(List.of(
                conversationRow(APP_ID + "-c1", 1, new Date(2_000L))));
        room.setCurrentConversationId(APP_ID + "-c9");

        service.deleteApp(room);

        // default session (appId) is always cleared with the builder agent, every other known
        // conversation id (rows + stale current pointer) clears its Agent state store entry
        verify(agentEngine).clearSessions(USER_ID, APP_ID, List.of(builder));
        verify(agentEngine).clearSessions(USER_ID, APP_ID + "-c1", List.of());
        verify(agentEngine).clearSessions(USER_ID, APP_ID + "-c9", List.of());
        verify(agentEngine, never()).clearSessions(eq(USER_ID), eq(APP_ID + "-c1"), eq(List.of(builder)));
        verify(conversationMapper).delete(any(Wrapper.class));
        verify(chatRoomMapper).deleteById(APP_ID);
    }

    @Test
    void deleteAppStillClearsConversationAgentStateWhenTheBuilderLookupFails() {
        when(builderAgentService.findBuilderAgent(USER_ID)).thenThrow(new RuntimeException("db down"));

        service.deleteApp(room);

        verify(agentEngine).clearSessions(USER_ID, APP_ID, List.of());
        verify(agentEngine).clearSessions(USER_ID, APP_ID + "-c1", List.of());
        verify(chatMessageMapper).deleteByRoomId(APP_ID);
        verify(conversationMapper).delete(any(Wrapper.class));
        verify(chatRoomMapper).deleteById(APP_ID);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    private static AppConversationDO conversationRow(String id, int seqNo, Date createTime) {
        return AppConversationDO.builder()
                .id(id)
                .roomId(APP_ID)
                .userId(USER_ID)
                .seqNo(seqNo)
                .createTime(createTime)
                .updateTime(createTime)
                .build();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> wrapperValues(Wrapper wrapper) {
        wrapper.getSqlSegment();
        if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> abstractWrapper) {
            return new ArrayList<>(abstractWrapper.getParamNameValuePairs().values());
        }
        return List.of();
    }

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }

    private void withLockHeldByAnotherThread(Runnable action) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            lockRegistry.lockFor(APP_ID).lock();
            locked.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                lockRegistry.lockFor(APP_ID).unlock();
            }
        }, "app-delete-lock-holder");
        holder.start();
        assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            action.run();
        } finally {
            release.countDown();
            holder.join(5_000L);
        }
    }
}
