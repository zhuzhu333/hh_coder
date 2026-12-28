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

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.dao.entity.AppAttachmentDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppRunEventDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppAttachmentMapper;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunEventMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.exception.ClientException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Deletes an owned application and all resources belonging to its conversation space:
 * runtime container + dependency volume, workspace directory (source, artifacts, session
 * files), application version snapshots, runs/events/messages and preview row.
 *
 * <p>Saved application templates are independent copies under the snapshot root's
 * {@code _templates} directory and the template root; deletion never touches them, so a
 * deleted application can still be recreated from a template saved from one of its versions.
 */
@Slf4j
@Service
public class AppDeletionService {

    private final ChatRoomMapper chatRoomMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final AppPreviewMapper previewMapper;
    private final AppRunMapper runMapper;
    private final AppRunEventMapper eventMapper;
    private final AppVersionMapper versionMapper;
    private final AppVersionService versionService;
    private final AppPreviewService previewService;
    private final AppBuilderAgentService builderAgentService;
    private final AgentEngine agentEngine;
    private final AppLockRegistry lockRegistry;
    private final WorkspaceProperties workspaceProperties;
    private final AppConversationService conversationService;
    private final AppAttachmentMapper attachmentMapper;

    public AppDeletionService(ChatRoomMapper chatRoomMapper,
                              ChatMessageMapper chatMessageMapper,
                              AppPreviewMapper previewMapper,
                              AppRunMapper runMapper,
                              AppRunEventMapper eventMapper,
                              AppVersionMapper versionMapper,
                              AppVersionService versionService,
                              AppPreviewService previewService,
                              AppBuilderAgentService builderAgentService,
                              AgentEngine agentEngine,
                              AppLockRegistry lockRegistry,
                              WorkspaceProperties workspaceProperties,
                              AppConversationService conversationService,
                              AppAttachmentMapper attachmentMapper) {
        this.chatRoomMapper = chatRoomMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.previewMapper = previewMapper;
        this.runMapper = runMapper;
        this.eventMapper = eventMapper;
        this.versionMapper = versionMapper;
        this.versionService = versionService;
        this.previewService = previewService;
        this.builderAgentService = builderAgentService;
        this.agentEngine = agentEngine;
        this.lockRegistry = lockRegistry;
        this.workspaceProperties = workspaceProperties;
        this.conversationService = conversationService;
        this.attachmentMapper = attachmentMapper;
    }

    /**
     * Deletes an application. The caller must have verified ownership via
     * {@code AppService.requireOwnedApp}. Deleting while a build is running is rejected.
     */
    public void deleteApp(ChatRoomDO room) {
        String appId = room.getId();
        String userId = room.getOwnerId();
        if (runMapper.selectActiveByRoom(appId) != null) {
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        if (!lockRegistry.tryLockNow(appId)) {
            throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
        }
        try {
            if (runMapper.selectActiveByRoom(appId) != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            // Collect every conversation id (always including the default session = appId)
            // before deleting rows so each Agent session state can be cleared.
            List<String> sessionIds = conversationService.listConversationIds(room);
            previewService.removeAppRuntime(appId);
            clearAgentSessions(room, sessionIds);
            agentEngine.clearRoomSandboxState(appId);

            eventMapper.delete(Wrappers.lambdaQuery(AppRunEventDO.class)
                    .eq(AppRunEventDO::getAppId, appId));
            runMapper.delete(Wrappers.lambdaQuery(AppRunDO.class)
                    .eq(AppRunDO::getRoomId, appId));
            versionMapper.delete(Wrappers.lambdaQuery(AppVersionDO.class)
                    .eq(AppVersionDO::getRoomId, appId));
            previewMapper.deleteById(appId);
            // Uploaded attachment rows go with the app; their files live under the workspace
            // room directory and are removed by deleteWorkspace below.
            attachmentMapper.delete(Wrappers.lambdaQuery(AppAttachmentDO.class)
                    .eq(AppAttachmentDO::getRoomId, appId));
            chatMessageMapper.deleteByRoomId(appId);
            conversationService.deleteConversationsForRoom(appId);
            chatRoomMapper.deleteById(appId);

            deleteWorkspace(userId, appId);
            versionService.deleteAppSnapshots(userId, appId);
            log.info("App deleted with its space resources. appId={}, userId={}", appId, userId);
        } finally {
            lockRegistry.unlock(appId);
        }
    }

    private void clearAgentSessions(ChatRoomDO room, List<String> sessionIds) {
        List<AgentDO> agents = List.of();
        try {
            AgentDO builder = builderAgentService.findBuilderAgent(room.getOwnerId());
            agents = builder == null ? List.of() : List.of(builder);
        } catch (RuntimeException ex) {
            log.warn("Failed to look up the builder agent for session cleanup. appId={}", room.getId(), ex);
        }
        // Session data is best-effort; the workspace directory is removed right after.
        // The default session keeps clearing session files with the builder agent; every other
        // conversation id clears its Agent state store entry (empty agent list = state only).
        for (String sessionId : sessionIds == null ? List.<String>of() : sessionIds) {
            try {
                if (room.getId().equals(sessionId)) {
                    agentEngine.clearSessions(room.getOwnerId(), sessionId, agents);
                } else {
                    agentEngine.clearSessions(room.getOwnerId(), sessionId, List.of());
                }
            } catch (RuntimeException ex) {
                log.warn("Failed to clear app agent sessions during deletion. appId={}, sessionId={}",
                        room.getId(), sessionId, ex);
            }
        }
    }

    private void deleteWorkspace(String userId, String appId) {
        Path base = workspaceProperties.basePath();
        Path roomPath = workspaceProperties.roomPath(userId, appId).normalize();
        if (!roomPath.startsWith(base) || roomPath.equals(base)) {
            log.warn("Skip workspace cleanup outside workspace base. appId={}", appId);
            return;
        }
        deleteRecursively(roomPath);
    }

    private void deleteRecursively(Path path) {
        try {
            if (!Files.exists(path)) {
                return;
            }
            try (Stream<Path> paths = Files.walk(path)) {
                paths.sorted(Comparator.reverseOrder()).forEach(item -> {
                    try {
                        Files.deleteIfExists(item);
                    } catch (IOException ignored) {
                        // best effort
                    }
                });
            }
        } catch (IOException ex) {
            log.warn("Failed to delete app workspace. path={}", path, ex);
        }
    }
}
