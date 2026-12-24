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

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
import com.hh.ai.app.util.AppSanitizer;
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
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Application (APP room) lifecycle facade: ownership checks, creation from the built-in
 * starter, listing/detail, messages and version activation orchestration.
 */
@Slf4j
@Service
public class AppService {

    private static final int MAX_NAME_CHARS = 60;
    private static final int MAX_PROMPT_CHARS = 8000;
    private static final int MAX_TITLE_DERIVED_CHARS = 20;

    private final ChatRoomMapper chatRoomMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final AppPreviewMapper previewMapper;
    private final AppRunMapper runMapper;
    private final AppVersionMapper versionMapper;
    private final ModelConfigService modelConfigService;
    private final AppVersionService versionService;
    private final AppPreviewService previewService;
    private final AppBuilderAgentService builderAgentService;
    private final AppRunCoordinator runCoordinator;
    private final AppLockRegistry lockRegistry;
    private final WorkspaceProperties workspaceProperties;
    private final AppProperties properties;
    private final PathMatchingResourcePatternResolver resourceResolver = new PathMatchingResourcePatternResolver();

    public AppService(ChatRoomMapper chatRoomMapper,
                      ChatMessageMapper chatMessageMapper,
                      AppPreviewMapper previewMapper,
                      AppRunMapper runMapper,
                      AppVersionMapper versionMapper,
                      ModelConfigService modelConfigService,
                      AppVersionService versionService,
                      AppPreviewService previewService,
                      AppBuilderAgentService builderAgentService,
                      AppRunCoordinator runCoordinator,
                      AppLockRegistry lockRegistry,
                      WorkspaceProperties workspaceProperties,
                      AppProperties properties) {
        this.chatRoomMapper = chatRoomMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.previewMapper = previewMapper;
        this.runMapper = runMapper;
        this.versionMapper = versionMapper;
        this.modelConfigService = modelConfigService;
        this.versionService = versionService;
        this.previewService = previewService;
        this.builderAgentService = builderAgentService;
        this.runCoordinator = runCoordinator;
        this.lockRegistry = lockRegistry;
        this.workspaceProperties = workspaceProperties;
        this.properties = properties;
    }

    // ------------------------------------------------------------------
    // Ownership
    // ------------------------------------------------------------------

    public ChatRoomDO requireOwnedApp(String appId) {
        String id = requireText(appId, "应用 ID 不能为空");
        String userId = currentUserId();
        ChatRoomDO room = chatRoomMapper.selectOne(Wrappers.lambdaQuery(ChatRoomDO.class)
                .eq(ChatRoomDO::getId, id)
                .eq(ChatRoomDO::getOwnerId, userId)
                .eq(ChatRoomDO::getDeleted, 0));
        if (room == null || !AppConstants.ROOM_TYPE_APP.equals(room.getRoomType())) {
            throw new ClientException(AppErrorCode.APP_NOT_FOUND);
        }
        return room;
    }

    // ------------------------------------------------------------------
    // Create
    // ------------------------------------------------------------------

    public CreateAppVO createApp(CreateAppRequest request) {
        String userId = currentUserId();
        ModelConfigDO defaultModel = modelConfigService.getDefaultForUser(userId);
        if (defaultModel == null) {
            throw new ClientException(AppErrorCode.APP_DEFAULT_MODEL_MISSING);
        }
        String template = request == null || !StringUtils.hasText(request.getTemplate())
                ? properties.getTemplate()
                : request.getTemplate().trim();
        if (!properties.getTemplate().equals(template)) {
            throw new ClientException("不支持的模板：" + template, AppErrorCode.APP_TEMPLATE_NOT_SUPPORTED);
        }
        String prompt = request == null || !StringUtils.hasText(request.getPrompt())
                ? null
                : request.getPrompt().trim();
        if (prompt != null && prompt.length() > MAX_PROMPT_CHARS) {
            prompt = prompt.substring(0, MAX_PROMPT_CHARS);
        }
        String name = deriveTitle(request == null ? null : request.getName(), prompt);
        // System builder agent is ensured before the room is created; failure here leaves no app behind.
        AgentDO builder = builderAgentService.ensureBuilderAgent(userId);

        String appId = IdWorker.getIdStr();
        Date now = new Date();
        ChatRoomDO room = ChatRoomDO.builder()
                .id(appId)
                .ownerId(userId)
                .title(name)
                .agentIds("[]")
                .roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate(template)
                .createTime(now)
                .updateTime(now)
                .deleted(0)
                .build();
        Path appRoot = previewService.appRoot(userId, appId);
        boolean roomCreated = false;
        try {
            chatRoomMapper.insert(room);
            roomCreated = true;
            copyStarter(template, appRoot);
            AppVersionDO initialVersion = versionService.createInitialVersion(room, "初始模板：" + template);
            room.setActiveVersionId(initialVersion.getId());
            room.setUpdateTime(new Date());
            chatRoomMapper.updateById(room);

            AppPreviewVO preview;
            try {
                preview = previewService.ensurePreview(appId, userId, null);
                preview.setActiveVersionId(initialVersion.getId());
            } catch (RuntimeException ex) {
                log.warn("Preview startup failed while creating app. appId={}", appId, ex);
                preview = previewService.getPreviewView(appId, initialVersion.getId());
            }

            String runId = null;
            if (prompt != null) {
                SubmitRunRequest runRequest = new SubmitRunRequest();
                runRequest.setPrompt(prompt);
                runRequest.setBaseVersionId(initialVersion.getId());
                SubmitRunVO submitted = runCoordinator.submitRun(appId, runRequest);
                runId = submitted.getRunId();
            }
            log.info("App created. appId={}, userId={}, name={}, versionId={}, runId={}, builderAgentId={}",
                    appId, userId, name, initialVersion.getId(), runId, builder.getId());
            return CreateAppVO.builder()
                    .appId(appId)
                    .name(name)
                    .template(template)
                    .versionId(initialVersion.getId())
                    .versionNo(initialVersion.getVersionNo())
                    .runId(runId)
                    .preview(preview)
                    .build();
        } catch (RuntimeException ex) {
            if (roomCreated) {
                cleanupFailedCreation(userId, appId, appRoot);
            }
            throw ex;
        }
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    public List<AppSummaryVO> listApps() {
        String userId = currentUserId();
        List<ChatRoomDO> rooms = chatRoomMapper.selectList(Wrappers.lambdaQuery(ChatRoomDO.class)
                .eq(ChatRoomDO::getOwnerId, userId)
                .eq(ChatRoomDO::getRoomType, AppConstants.ROOM_TYPE_APP)
                .eq(ChatRoomDO::getDeleted, 0)
                .orderByDesc(ChatRoomDO::getUpdateTime));
        if (rooms.isEmpty()) {
            return List.of();
        }
        Map<String, AppPreviewDO> previewByRoom = new HashMap<>();
        for (AppPreviewDO preview : previewMapper.selectList(null)) {
            previewByRoom.put(preview.getRoomId(), preview);
        }
        List<String> roomIds = rooms.stream().map(ChatRoomDO::getId).toList();
        Map<String, AppRunDO> latestRunByRoom = new HashMap<>();
        List<AppRunDO> runs = runMapper.selectList(Wrappers.lambdaQuery(AppRunDO.class)
                .in(AppRunDO::getRoomId, roomIds)
                .orderByDesc(AppRunDO::getCreateTime));
        for (AppRunDO run : runs) {
            latestRunByRoom.putIfAbsent(run.getRoomId(), run);
        }
        Map<String, Integer> versionNoById = new HashMap<>();
        List<String> activeVersionIds = rooms.stream()
                .map(ChatRoomDO::getActiveVersionId)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
        if (!activeVersionIds.isEmpty()) {
            for (AppVersionDO version : versionMapper.selectBatchIds(activeVersionIds)) {
                versionNoById.put(version.getId(), version.getVersionNo());
            }
        }
        List<AppSummaryVO> result = new ArrayList<>(rooms.size());
        for (ChatRoomDO room : rooms) {
            AppPreviewDO preview = previewByRoom.get(room.getId());
            AppRunDO latestRun = latestRunByRoom.get(room.getId());
            result.add(AppSummaryVO.builder()
                    .id(room.getId())
                    .name(room.getTitle())
                    .template(room.getAppTemplate())
                    .activeVersionId(room.getActiveVersionId())
                    .activeVersionNo(versionNoById.get(room.getActiveVersionId()))
                    .previewStatus(preview == null ? AppConstants.PREVIEW_STATUS_STOPPED : preview.getStatus())
                    .previewUrl(preview == null ? null : preview.getPreviewUrl())
                    .latestRunStatus(latestRun == null ? null : latestRun.getStatus())
                    .createTime(room.getCreateTime())
                    .updateTime(room.getUpdateTime())
                    .build());
        }
        return result;
    }

    public AppDetailVO getAppDetail(String appId) {
        ChatRoomDO room = requireOwnedApp(appId);
        String userId = currentUserId();
        AppPreviewVO preview = previewService.getPreviewView(room.getId(), room.getActiveVersionId());
        Integer activeVersionNo = null;
        if (StringUtils.hasText(room.getActiveVersionId())) {
            AppVersionDO activeVersion = versionMapper.selectById(room.getActiveVersionId());
            if (activeVersion != null) {
                activeVersionNo = activeVersion.getVersionNo();
            }
        }
        AppRunDO currentRun = runMapper.selectActiveByRoom(room.getId());
        AppRunDO latestRun = runMapper.selectOne(Wrappers.lambdaQuery(AppRunDO.class)
                .eq(AppRunDO::getRoomId, room.getId())
                .orderByDesc(AppRunDO::getCreateTime)
                .last("LIMIT 1"));
        boolean defaultModelReady = modelConfigService.getDefaultForUser(userId) != null;
        return AppDetailVO.builder()
                .id(room.getId())
                .name(room.getTitle())
                .template(room.getAppTemplate())
                .activeVersionId(room.getActiveVersionId())
                .activeVersionNo(activeVersionNo)
                .defaultModelReady(defaultModelReady)
                .currentRun(currentRun == null ? null : runCoordinator.toRunVO(currentRun))
                .latestRun(latestRun == null ? null : runCoordinator.toRunVO(latestRun))
                .preview(preview)
                .createTime(room.getCreateTime())
                .updateTime(room.getUpdateTime())
                .build();
    }

    public List<ChatMessageVO> listMessages(String appId) {
        ChatRoomDO room = requireOwnedApp(appId);
        LoginUser loginUser = UserContext.requireUser();
        List<ChatMessageDO> messages = chatMessageMapper.selectList(Wrappers.lambdaQuery(ChatMessageDO.class)
                .eq(ChatMessageDO::getRoomId, room.getId())
                .orderByAsc(ChatMessageDO::getCreateTime));
        List<ChatMessageVO> result = new ArrayList<>(messages.size());
        for (ChatMessageDO message : messages) {
            boolean agentSender = AppConstants.SENDER_AGENT.equals(message.getSenderType());
            result.add(ChatMessageVO.builder()
                    .id(message.getId())
                    .roomId(message.getRoomId())
                    .senderType(message.getSenderType())
                    .senderId(message.getSenderId())
                    .senderName(agentSender ? AppConstants.BUILDER_AGENT_NAME : loginUser.getUsername())
                    .senderAvatar(agentSender ? null : loginUser.getAvatar())
                    .content(message.getContent())
                    .toolEvents(message.getToolEvents())
                    .runId(message.getRunId())
                    .createTime(message.getCreateTime())
                    .build());
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Preview / versions
    // ------------------------------------------------------------------

    public AppPreviewVO ensurePreview(String appId) {
        ChatRoomDO room = requireOwnedApp(appId);
        versionService.ensureActiveFiles(room);
        AppPreviewVO preview = previewService.ensurePreview(room.getId(), room.getOwnerId(), null);
        preview.setActiveVersionId(room.getActiveVersionId());
        return preview;
    }

    public ActivateVersionVO activateVersion(String appId, String versionId) {
        ChatRoomDO room = requireOwnedApp(appId);
        AppVersionDO target = versionService.requireVersion(room, versionId);
        if (runMapper.selectActiveByRoom(room.getId()) != null) {
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        if (!lockRegistry.tryLockNow(room.getId())) {
            throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
        }
        try {
            if (runMapper.selectActiveByRoom(room.getId()) != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            versionService.switchActiveVersion(room, target);
            AppPreviewVO preview = previewService.getPreviewView(room.getId(), target.getId());
            preview.setActiveVersionId(target.getId());
            return ActivateVersionVO.builder()
                    .activeVersionId(target.getId())
                    .activeVersionNo(target.getVersionNo())
                    .preview(preview)
                    .build();
        } finally {
            lockRegistry.unlock(room.getId());
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private String deriveTitle(String providedName, String prompt) {
        String name = providedName == null ? "" : providedName.replaceAll("\\s+", " ").trim();
        if (StringUtils.hasText(name)) {
            return AppSanitizer.oneLine(name, MAX_NAME_CHARS);
        }
        if (StringUtils.hasText(prompt)) {
            String normalized = prompt.replaceAll("\\s+", " ").trim();
            if (normalized.length() <= MAX_TITLE_DERIVED_CHARS) {
                return normalized;
            }
            return normalized.substring(0, MAX_TITLE_DERIVED_CHARS) + "…";
        }
        return "未命名应用";
    }

    /**
     * Copies the built-in starter template from the classpath into the application root
     * ({@code {workspace}/{userId}/{appId}/output}).
     */
    private void copyStarter(String template, Path appRoot) {
        String marker = "app-template/" + template + "/";
        try {
            Files.createDirectories(appRoot);
            Resource[] resources = resourceResolver.getResources("classpath*:" + marker + "**");
            int copied = 0;
            for (Resource resource : resources) {
                if (!resource.isReadable()) {
                    continue;
                }
                String url = resource.getURL().toString();
                int index = url.indexOf(marker);
                if (index < 0) {
                    continue;
                }
                String relative = url.substring(index + marker.length());
                int query = relative.indexOf('?');
                if (query >= 0) {
                    relative = relative.substring(0, query);
                }
                relative = URLDecoder.decode(relative, StandardCharsets.UTF_8);
                if (relative.isBlank() || relative.endsWith("/") || relative.equals(".gitignore")
                        || relative.contains("..")) {
                    continue;
                }
                Path target = appRoot.resolve(relative).normalize();
                if (!target.startsWith(appRoot)) {
                    throw new ServiceException("模板文件路径非法：" + relative, AppErrorCode.APP_INTERNAL_ERROR);
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                try (InputStream input = resource.getInputStream()) {
                    Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
                }
                copied++;
            }
            if (copied == 0) {
                throw new ServiceException("内置模板不存在：" + template, AppErrorCode.APP_TEMPLATE_NOT_SUPPORTED);
            }
            log.info("Starter template copied. template={}, files={}, target={}", template, copied, appRoot);
        } catch (ServiceException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ServiceException("初始化应用模板失败", ex, AppErrorCode.APP_INTERNAL_ERROR);
        }
    }

    private void cleanupFailedCreation(String userId, String appId, Path appRoot) {
        try {
            Path roomPath = workspaceProperties.roomPath(userId, appId).normalize();
            Path base = workspaceProperties.basePath();
            if (roomPath.startsWith(base)) {
                deleteRecursively(roomPath);
            }
            Path snapshotDir = versionService.snapshotRoot().resolve(safeSegment(userId)).resolve(safeSegment(appId));
            if (snapshotDir.startsWith(versionService.snapshotRoot())) {
                deleteRecursively(snapshotDir);
            }
            chatRoomMapper.deleteById(appId);
        } catch (RuntimeException ex) {
            log.warn("Failed to clean up app after creation failure. appId={}", appId, ex);
        }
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
            log.warn("Failed to delete path. path={}", path, ex);
        }
    }

    private String safeSegment(String value) {
        if (!StringUtils.hasText(value)) {
            return "unknown";
        }
        return value.trim().replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private String requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new ClientException(message, AppErrorCode.APP_INVALID_REQUEST);
        }
        return value.trim();
    }

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }

    /** Exposed for tests/validation: room ids visible to the current user. */
    public List<ChatRoomDO> listOwnedAppRooms() {
        return chatRoomMapper.selectList(Wrappers.lambdaQuery(ChatRoomDO.class)
                .eq(ChatRoomDO::getOwnerId, currentUserId())
                .eq(ChatRoomDO::getRoomType, AppConstants.ROOM_TYPE_APP)
                .eq(ChatRoomDO::getDeleted, 0)
                .orderByDesc(ChatRoomDO::getUpdateTime));
    }
}
