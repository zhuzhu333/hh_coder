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
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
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
import com.hh.ai.engine.AgentEngine;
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
import java.util.function.Function;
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
    private final AppTemplateService templateService;
    private final AppPreviewService previewService;
    private final AppBuilderAgentService builderAgentService;
    private final AppRunCoordinator runCoordinator;
    private final AppLockRegistry lockRegistry;
    private final WorkspaceProperties workspaceProperties;
    private final AppProperties properties;
    private final AppConversationService conversationService;
    private final AppCapabilityService capabilityService;
    private final AppAttachmentService attachmentService;
    private final AgentEngine agentEngine;
    private final PathMatchingResourcePatternResolver resourceResolver = new PathMatchingResourcePatternResolver();

    public AppService(ChatRoomMapper chatRoomMapper,
                      ChatMessageMapper chatMessageMapper,
                      AppPreviewMapper previewMapper,
                      AppRunMapper runMapper,
                      AppVersionMapper versionMapper,
                      ModelConfigService modelConfigService,
                      AppVersionService versionService,
                      AppTemplateService templateService,
                      AppPreviewService previewService,
                      AppBuilderAgentService builderAgentService,
                      AppRunCoordinator runCoordinator,
                      AppLockRegistry lockRegistry,
                      WorkspaceProperties workspaceProperties,
                      AppProperties properties,
                      AppConversationService conversationService,
                      AppCapabilityService capabilityService,
                      AppAttachmentService attachmentService,
                      AgentEngine agentEngine) {
        this.chatRoomMapper = chatRoomMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.previewMapper = previewMapper;
        this.runMapper = runMapper;
        this.versionMapper = versionMapper;
        this.modelConfigService = modelConfigService;
        this.versionService = versionService;
        this.templateService = templateService;
        this.previewService = previewService;
        this.builderAgentService = builderAgentService;
        this.runCoordinator = runCoordinator;
        this.lockRegistry = lockRegistry;
        this.workspaceProperties = workspaceProperties;
        this.properties = properties;
        this.conversationService = conversationService;
        this.capabilityService = capabilityService;
        this.attachmentService = attachmentService;
        this.agentEngine = agentEngine;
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
        AppTemplateDO customTemplate = null;
        String template;
        String templateName = null;
        if (request != null && StringUtils.hasText(request.getTemplateId())) {
            customTemplate = templateService.requireOwnedTemplate(request.getTemplateId());
            template = customTemplate.getId();
            templateName = customTemplate.getName();
        } else {
            template = request == null || !StringUtils.hasText(request.getTemplate())
                    ? properties.getTemplate()
                    : request.getTemplate().trim();
            if (!properties.getTemplate().equals(template)) {
                throw new ClientException("不支持的模板：" + template, AppErrorCode.APP_TEMPLATE_NOT_SUPPORTED);
            }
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
                .appTemplateName(templateName)
                .currentConversationId(appId)
                .createTime(now)
                .updateTime(now)
                .deleted(0)
                .build();
        Path appRoot = previewService.appRoot(userId, appId);
        boolean roomCreated = false;
        try {
            chatRoomMapper.insert(room);
            roomCreated = true;
            // Every APP room owns at least its default build conversation (id = appId).
            conversationService.createDefaultConversation(room);
            if (customTemplate != null) {
                templateService.restoreTemplateToAppRoot(customTemplate, appRoot);
            } else {
                copyStarter(template, appRoot);
            }
            AppVersionDO initialVersion = versionService.createInitialVersion(room,
                    customTemplate != null ? "应用模板：" + templateName : "初始模板：" + template);
            room.setActiveVersionId(initialVersion.getId());
            room.setUpdateTime(new Date());
            chatRoomMapper.updateById(room);

            if (prompt == null) {
                // Entering without a requirement lands on the workbench first; the builder
                // greets the user so the conversation panel is never empty.
                chatMessageMapper.insert(ChatMessageDO.builder()
                        .roomId(appId)
                        .conversationId(appId)
                        .senderType(AppConstants.SENDER_AGENT)
                        .senderId(builder.getId())
                        .content(AppConstants.GREETING_MESSAGE)
                        .createTime(new Date())
                        .build());
            }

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
                    .templateName(templateName)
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
                    .templateName(room.getAppTemplateName())
                    .activeVersionId(room.getActiveVersionId())
                    .activeVersionNo(versionNoById.get(room.getActiveVersionId()))
                    .previewStatus(preview == null ? AppConstants.PREVIEW_STATUS_STOPPED : preview.getStatus())
                    .previewUrl(preview == null ? null : previewUrlForSummary(preview))
                    .latestRunStatus(latestRun == null ? null : latestRun.getStatus())
                    .createTime(room.getCreateTime())
                    .updateTime(room.getUpdateTime())
                    .build());
        }
        return result;
    }

    /**
     * 列表摘要同样按当前预览模式动态计算地址，避免旧记录残留本地/公网地址。
     */
    private String previewUrlForSummary(AppPreviewDO preview) {
        if (preview.getHostPort() != null) {
            return properties.previewUrl(preview.getRoomId(), preview.getHostPort());
        }
        return preview.getPreviewUrl();
    }

    public AppDetailVO getAppDetail(String appId) {
        ChatRoomDO room = requireOwnedApp(appId);
        return toDetailVO(room, currentUserId());
    }

    /**
     * Renames an owned application. The name is trimmed, collapsed to one line and bounded
     * to the same length as on creation; blank names are rejected.
     */
    public AppDetailVO updateApp(String appId, UpdateAppRequest request) {
        ChatRoomDO room = requireOwnedApp(appId);
        String rawName = request == null ? null : request.getName();
        String normalized = rawName == null ? "" : rawName.replaceAll("\\s+", " ").trim();
        if (!StringUtils.hasText(normalized)) {
            throw new ClientException("应用名称不能为空", AppErrorCode.APP_INVALID_REQUEST);
        }
        String name = AppSanitizer.oneLine(normalized, MAX_NAME_CHARS);
        if (!name.equals(room.getTitle())) {
            Date now = new Date();
            room.setTitle(name);
            room.setUpdateTime(now);
            // Single-column update: never write the whole room row back, otherwise a stale
            // in-memory room would overwrite a concurrent current_conversation_id / active_version_id.
            chatRoomMapper.update(null, Wrappers.<ChatRoomDO>lambdaUpdate()
                    .eq(ChatRoomDO::getId, room.getId())
                    .set(ChatRoomDO::getTitle, name)
                    .set(ChatRoomDO::getUpdateTime, now));
        }
        return toDetailVO(room, currentUserId());
    }

    private AppDetailVO toDetailVO(ChatRoomDO room, String userId) {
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
        ModelConfigDO defaultModel = modelConfigService.getDefaultForUser(userId);
        boolean defaultModelReady = defaultModel != null;
        boolean defaultModelSupportsVision = defaultModelReady
                && Integer.valueOf(1).equals(defaultModel.getSupportsVision());
        return AppDetailVO.builder()
                .id(room.getId())
                .name(room.getTitle())
                .template(room.getAppTemplate())
                .templateName(room.getAppTemplateName())
                .activeVersionId(room.getActiveVersionId())
                .activeVersionNo(activeVersionNo)
                .currentConversationId(conversationService.currentConversationId(room))
                .defaultModelReady(defaultModelReady)
                .defaultModelSupportsVision(defaultModelSupportsVision)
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
        List<ChatMessageDO> messages = conversationService.listCurrentMessages(room);
        List<ChatMessageVO> result = new ArrayList<>(messages.size());
        for (ChatMessageDO message : messages) {
            boolean agentSender = AppConstants.SENDER_AGENT.equals(message.getSenderType());
            AppCapabilitySnapshot capabilities = capabilityService.parseSnapshot(message.getCapabilities());
            List<AppAttachmentVO> attachments = attachmentService.parseSnapshots(message.getAttachments());
            result.add(ChatMessageVO.builder()
                    .id(message.getId())
                    .roomId(message.getRoomId())
                    .conversationId(message.getConversationId())
                    .senderType(message.getSenderType())
                    .senderId(message.getSenderId())
                    .senderName(agentSender ? AppConstants.BUILDER_AGENT_NAME : loginUser.getUsername())
                    .senderAvatar(agentSender ? null : loginUser.getAvatar())
                    .content(message.getContent())
                    .toolEvents(message.getToolEvents())
                    .runId(message.getRunId())
                    .attachments(attachments.isEmpty() ? null : attachments)
                    .capabilities(capabilities)
                    .createTime(message.getCreateTime())
                    .build());
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Build conversations
    // ------------------------------------------------------------------

    public List<AppConversationVO> listConversations(String appId) {
        ChatRoomDO room = requireOwnedApp(appId);
        return conversationService.listConversations(room);
    }

    /**
     * Creates a new build conversation and makes it current. Guarded like version switching:
     * an active run rejects with A020001, a held per-app lock with A020002. Versions, files,
     * preview and Agent state are untouched.
     */
    public List<AppConversationVO> createConversation(String appId) {
        ChatRoomDO room = requireOwnedApp(appId);
        return withConversationLock(room, conversationService::createConversation);
    }

    /**
     * Switches the current build conversation. Activating the current conversation is
     * idempotent; unknown/foreign conversations are rejected with A020015.
     */
    public List<AppConversationVO> activateConversation(String appId, String conversationId) {
        ChatRoomDO room = requireOwnedApp(appId);
        return withConversationLock(room, lockedRoom ->
                conversationService.activateConversation(lockedRoom, conversationId));
    }

    /**
     * Permanently deletes a non-default build conversation and returns the refreshed conversation
     * list. Guarded like create/activate: active run → {@code A020001}, held per-app lock →
     * {@code A020002}, unknown/foreign conversation → {@code A020015}, default conversation →
     * {@code A020020}. The conversation's messages, attachments, mounted capabilities and Agent
     * session state are removed; if it was current, the default conversation becomes current.
     * App files, versions, preview and run history are untouched.
     */
    public List<AppConversationVO> deleteConversation(String appId, String conversationId) {
        ChatRoomDO room = requireOwnedApp(appId);
        return withConversationLock(room, lockedRoom -> {
            String target = conversationId == null ? null : conversationId.trim();
            conversationService.deleteConversation(lockedRoom, target);
            cleanupDeletedConversation(lockedRoom, target);
            return conversationService.listConversations(lockedRoom);
        });
    }

    /** Best-effort cleanup of resources owned by a just-deleted conversation. */
    private void cleanupDeletedConversation(ChatRoomDO room, String conversationId) {
        try {
            attachmentService.deleteByConversation(room, conversationId);
        } catch (RuntimeException ex) {
            log.warn("Failed to clean conversation attachments. appId={}, conversationId={}",
                    room.getId(), conversationId, ex);
        }
        try {
            // Non-default conversation: clear only the Agent state store entry for its session id.
            agentEngine.clearSessions(room.getOwnerId(), conversationId, List.of());
        } catch (RuntimeException ex) {
            log.warn("Failed to clear deleted conversation Agent state. appId={}, conversationId={}",
                    room.getId(), conversationId, ex);
        }
    }

    /**
     * Replaces the mounted Skill / MCP capabilities of one conversation. Unlike conversation
     * creation/activation this mutation is allowed while a run is active (it touches only the
     * conversation mount columns and never files/versions), so it deliberately skips the
     * active-run guard and the per-app lock.
     *
     * <p>Validation order: Skill/MCP ownership/availability ({@code A020016}/{@code A020017})
     * first, then conversation membership ({@code A020015}). Returns the refreshed conversation
     * list (same shape as create/activate).
     */
    public List<AppConversationVO> updateConversationCapabilities(
            String appId, String conversationId, UpdateConversationCapabilitiesRequest request) {
        ChatRoomDO room = requireOwnedApp(appId);
        AppCapabilitySnapshot resolved = capabilityService.resolve(room.getOwnerId(),
                request == null ? null : request.getSkillIds(),
                request == null ? null : request.getMcpConfigIds());
        conversationService.updateCapabilities(room, conversationId,
                capabilityService.skillIds(resolved), capabilityService.mcpConfigIds(resolved));
        return conversationService.listConversations(room);
    }

    /**
     * Runs a conversation mutation under the same guards as version activation: no active run
     * and the per-app lock (re-checking the run under the lock), reloading the owned room under
     * the lock so the current-conversation pointer is not stale.
     */
    private List<AppConversationVO> withConversationLock(
            ChatRoomDO room, Function<ChatRoomDO, List<AppConversationVO>> action) {
        if (runMapper.selectActiveByRoom(room.getId()) != null) {
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        if (!lockRegistry.tryLockNow(room.getId())) {
            throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
        }
        try {
            ChatRoomDO lockedRoom = requireOwnedApp(room.getId());
            if (runMapper.selectActiveByRoom(lockedRoom.getId()) != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            return action.apply(lockedRoom);
        } finally {
            lockRegistry.unlock(room.getId());
        }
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
        // Pre-lock fast 404: reject an unknown/foreign version before touching runs or the lock.
        versionService.requireVersion(room, versionId);
        if (runMapper.selectActiveByRoom(room.getId()) != null) {
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        if (!lockRegistry.tryLockNow(room.getId())) {
            throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
        }
        try {
            // Re-read the room and the target version under the lock: a concurrent rename,
            // conversation switch or version deletion must not be overwritten or raced.
            ChatRoomDO lockedRoom = requireOwnedApp(room.getId());
            if (runMapper.selectActiveByRoom(lockedRoom.getId()) != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            AppVersionDO lockedTarget = versionService.requireVersion(lockedRoom, versionId);
            versionService.switchActiveVersion(lockedRoom, lockedTarget);
            AppPreviewVO preview = previewService.getPreviewView(lockedRoom.getId(), lockedTarget.getId());
            preview.setActiveVersionId(lockedTarget.getId());
            return ActivateVersionVO.builder()
                    .activeVersionId(lockedTarget.getId())
                    .activeVersionNo(lockedTarget.getVersionNo())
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
            chatMessageMapper.deleteByRoomId(appId);
            conversationService.deleteConversationsForRoom(appId);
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
