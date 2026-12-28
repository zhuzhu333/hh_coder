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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.request.SubmitRunRequest;
import com.hh.ai.app.controller.vo.AppAttachmentVO;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.controller.vo.AppRunVO;
import com.hh.ai.app.controller.vo.CancelRunVO;
import com.hh.ai.app.controller.vo.SubmitRunVO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.enums.AppRunStatus;
import com.hh.ai.app.model.AttachmentPayload;
import com.hh.ai.app.model.AppVerificationLedger;
import com.hh.ai.app.model.BuildResult;
import com.hh.ai.app.model.ConsoleResult;
import com.hh.ai.app.model.VerifyResult;
import com.hh.ai.app.support.AppUserMessageBuilder;
import com.hh.ai.app.tools.AppTools;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.engine.AgentBuilder;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.service.ModelConfigService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionMode;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import reactor.core.Disposable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates application runs: submission/idempotency, the persisted run state machine,
 * agent execution (AgentScope), platform verification gate, version saving, failure
 * recovery and cancellation.
 *
 * <p>One active run per application is guaranteed by the persisted state machine, a partial
 * unique index on {@code t_app_run}, and the per-app lock shared with version switching.
 * Runs execute on a dedicated bounded executor so HTTP submission returns immediately and
 * closing the browser does not abort an in-flight run.
 */
@Slf4j
@Service
public class AppRunCoordinator {

    private static final String SERVER_RESTARTED_CODE = "SERVER_RESTARTED";
    private static final String SERVER_RESTARTED_MESSAGE = "服务重启，运行已中断，请重新提交需求";
    private static final String CANCELLED_MESSAGE = "用户已停止本次运行";
    private static final int MAX_PROMPT_CHARS = 8000;

    private final AppRunMapper runMapper;
    private final AppVersionMapper versionMapper;
    private final ChatRoomMapper roomMapper;
    private final ChatMessageMapper messageMapper;
    private final AppEventService eventService;
    private final AppVersionService versionService;
    private final AppPreviewService previewService;
    private final AppVerificationService verificationService;
    private final AppBuilderAgentService builderAgentService;
    private final AgentBuilder agentBuilder;
    private final ModelConfigService modelConfigService;
    private final AppLockRegistry lockRegistry;
    private final AppProperties properties;
    private final ThreadPoolTaskExecutor runExecutor;
    private final ThreadPoolTaskExecutor prewarmExecutor;
    private final TransactionTemplate transactionTemplate;
    private final AppConversationService conversationService;
    private final AppCapabilityService capabilityService;
    private final AppAttachmentService attachmentService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, ActiveExecution> executions = new ConcurrentHashMap<>();

    public AppRunCoordinator(AppRunMapper runMapper,
                             AppVersionMapper versionMapper,
                             ChatRoomMapper roomMapper,
                             ChatMessageMapper messageMapper,
                             AppEventService eventService,
                             AppVersionService versionService,
                             AppPreviewService previewService,
                             AppVerificationService verificationService,
                             AppBuilderAgentService builderAgentService,
                             AgentBuilder agentBuilder,
                             ModelConfigService modelConfigService,
                             AppLockRegistry lockRegistry,
                             AppProperties properties,
                             @Qualifier("appRunExecutor") ThreadPoolTaskExecutor runExecutor,
                             TransactionTemplate transactionTemplate,
                             AppConversationService conversationService,
                             AppCapabilityService capabilityService,
                             AppAttachmentService attachmentService,
                             @Qualifier("appPrewarmExecutor") ThreadPoolTaskExecutor prewarmExecutor) {
        this.runMapper = runMapper;
        this.versionMapper = versionMapper;
        this.roomMapper = roomMapper;
        this.messageMapper = messageMapper;
        this.eventService = eventService;
        this.versionService = versionService;
        this.previewService = previewService;
        this.verificationService = verificationService;
        this.builderAgentService = builderAgentService;
        this.agentBuilder = agentBuilder;
        this.modelConfigService = modelConfigService;
        this.lockRegistry = lockRegistry;
        this.properties = properties;
        this.runExecutor = runExecutor;
        this.transactionTemplate = transactionTemplate;
        this.conversationService = conversationService;
        this.capabilityService = capabilityService;
        this.attachmentService = attachmentService;
        this.prewarmExecutor = prewarmExecutor;
    }

    // ------------------------------------------------------------------
    // Submission / queries / cancel
    // ------------------------------------------------------------------

    public SubmitRunVO submitRun(String appId, SubmitRunRequest request) {
        if (request == null || !StringUtils.hasText(request.getPrompt())) {
            throw new ClientException("请输入需求内容", AppErrorCode.APP_INVALID_REQUEST);
        }
        // Cheap pre-lock validation first: ownership (A020004), prompt clamp and default model.
        ChatRoomDO room = requireOwnedApp(appId);
        String prompt = request.getPrompt().trim();
        if (prompt.length() > MAX_PROMPT_CHARS) {
            prompt = prompt.substring(0, MAX_PROMPT_CHARS);
        }
        ModelConfigDO defaultModel = modelConfigService.getDefaultForUser(room.getOwnerId());
        if (defaultModel == null) {
            throw new ClientException(AppErrorCode.APP_DEFAULT_MODEL_MISSING);
        }
        String clientRequestId = StringUtils.hasText(request.getClientRequestId())
                ? request.getClientRequestId().trim() : null;
        if (clientRequestId != null && clientRequestId.length() > 64) {
            throw new ClientException("clientRequestId 长度不能超过 64", AppErrorCode.APP_INVALID_REQUEST);
        }
        String runId = IdWorker.getIdStr();
        // Serialize submission with conversation/version mutations on the same per-app lock.
        // The room is re-read under the lock so the run and its user message are always bound
        // to the latest current conversation and base version.
        if (!lockRegistry.tryLockNow(room.getId())) {
            // Idempotent replay keeps working even while an executing run holds the lock (a
            // client retry with the same clientRequestId must return the existing run).
            if (clientRequestId != null) {
                AppRunDO existing = runMapper.selectByClientRequestId(room.getId(), clientRequestId);
                if (existing != null) {
                    return SubmitRunVO.builder()
                            .runId(existing.getId())
                            .status(existing.getStatus())
                            .created(false)
                            .build();
                }
            }
            // An executing run holds the same lock: keep the original A020001 "active run"
            // semantics in that case instead of reporting the generic lock-busy A020002.
            if (runMapper.selectActiveByRoom(room.getId()) != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
        }
        PreparedSubmission prepared;
        try {
            prepared = prepareSubmissionLocked(room, request, prompt, defaultModel, clientRequestId, runId);
        } finally {
            lockRegistry.unlock(room.getId());
        }
        if (prepared.replay() != null) {
            return prepared.replay();
        }
        // Dispatch only after releasing the per-app lock: executeRun acquires the same lock on
        // its own worker thread, so it must not race with the submission critical section.
        emitRunStatus(room.getId(), runId, prepared.builder().getId(), prepared.builder().getName(),
                AppRunStatus.QUEUED, "QUEUED", "已加入构建队列");
        executions.put(runId, new ActiveExecution(runId, room.getId(), prepared.userId()));
        runExecutor.execute(() -> executeRun(runId));
        log.info("App run submitted. appId={}, runId={}, userId={}, model={}",
                room.getId(), runId, prepared.userId(), defaultModel.getModelName());
        return SubmitRunVO.builder()
                .runId(runId)
                .status(AppRunStatus.QUEUED.name())
                .created(true)
                .build();
    }

    /**
     * Persists a QUEUED run + its user message while the caller holds the per-app lock. The
     * room is re-read under the lock; client-request-id replay, active-run busy and base
     * version errors keep their original semantics and happen before anything is written.
     */
    private PreparedSubmission prepareSubmissionLocked(ChatRoomDO room, SubmitRunRequest request, String prompt,
                                                       ModelConfigDO defaultModel, String clientRequestId,
                                                       String runId) {
        ChatRoomDO latestRoom = requireOwnedApp(room.getId());
        String userId = latestRoom.getOwnerId();
        String conversationId = StringUtils.hasText(latestRoom.getCurrentConversationId())
                ? latestRoom.getCurrentConversationId().trim()
                : latestRoom.getId();
        if (clientRequestId != null) {
            AppRunDO existing = runMapper.selectByClientRequestId(latestRoom.getId(), clientRequestId);
            if (existing != null) {
                return PreparedSubmission.ofReplay(existing);
            }
        }
        AppRunDO active = runMapper.selectActiveByRoom(latestRoom.getId());
        if (active != null) {
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        String baseVersionId = latestRoom.getActiveVersionId();
        if (StringUtils.hasText(request.getBaseVersionId())) {
            AppVersionDO requestedBase = versionService.findVersion(latestRoom, request.getBaseVersionId());
            if (requestedBase == null) {
                throw new ClientException("指定的基线版本不存在", AppErrorCode.APP_VERSION_NOT_FOUND);
            }
            baseVersionId = requestedBase.getId();
        }
        if (!StringUtils.hasText(baseVersionId)) {
            throw new ClientException("应用缺少可用版本，请重新创建应用", AppErrorCode.APP_INVALID_REQUEST);
        }
        String draftRunId = StringUtils.hasText(request.getDraftRunId())
                ? request.getDraftRunId().trim() : null;
        if (draftRunId != null && (draftRunId.length() > 64
                || !versionService.draftExists(latestRoom, draftRunId))) {
            throw new ClientException("指定的失败草稿不存在", AppErrorCode.APP_INVALID_REQUEST);
        }
        // Run-scoped Skill / MCP mounts: an explicit request list replaces the conversation
        // mount ([] clears it); an absent (null) list keeps whatever the conversation mounts.
        // Both paths are validated strictly here (A020016 / A020017) before any run row exists.
        AppConversationService.MountedCapabilities mounted =
                conversationService.readCapabilities(latestRoom, conversationId);
        AppCapabilitySnapshot capabilitySnapshot = capabilityService.resolve(userId,
                request.getSkillIds() != null ? request.getSkillIds() : mounted.skillIds(),
                request.getMcpConfigIds() != null ? request.getMcpConfigIds() : mounted.mcpConfigIds());
        List<String> effectiveSkillIds = capabilityService.skillIds(capabilitySnapshot);
        List<String> effectiveMcpConfigIds = capabilityService.mcpConfigIds(capabilitySnapshot);
        boolean replaceMounts = request.getSkillIds() != null || request.getMcpConfigIds() != null;
        String capabilitiesJson = capabilityService.toJson(capabilitySnapshot);
        // Uploaded reference images: count (A020008), per-id ownership (A020018) and vision
        // capability of the run's default model (A020019); snapshots keep the request order.
        // All validation finishes before the conversation mount or any run row is written, so a
        // rejected submission leaves the existing mounts and history untouched.
        List<AppAttachmentVO> attachmentSnapshots =
                attachmentService.resolveForRun(latestRoom, request.getAttachmentIds());
        if (!attachmentSnapshots.isEmpty() && !supportsVision(defaultModel)) {
            throw new ClientException(AppErrorCode.APP_VISION_MODEL_REQUIRED);
        }
        String attachmentsJson = attachmentService.toJson(attachmentSnapshots);
        AgentDO builder = builderAgentService.ensureBuilderAgent(userId);
        String baseId = baseVersionId;
        String promptValue = prompt;
        String conversationValue = conversationId;
        Date now = new Date();
        try {
            transactionTemplate.executeWithoutResult(status -> {
                // Mount replacement joins the run + user-message insert in the same transaction
                // so a failed insert cannot leave the conversation pointing at rejected mounts.
                if (replaceMounts) {
                    conversationService.updateCapabilities(latestRoom, conversationValue,
                            effectiveSkillIds, effectiveMcpConfigIds);
                }
                AppRunDO run = AppRunDO.builder()
                        .id(runId)
                        .roomId(latestRoom.getId())
                        .userId(userId)
                        .agentId(builder.getId())
                        .prompt(promptValue)
                        .conversationId(conversationValue)
                        .clientRequestId(clientRequestId)
                        .status(AppRunStatus.QUEUED.name())
                        .phase("QUEUED")
                        .baseVersionId(baseId)
                        .modelConfigId(defaultModel.getId())
                        .modelName(defaultModel.getModelName())
                        .capabilities(capabilitiesJson)
                        .attachments(attachmentsJson)
                        .draftRunId(draftRunId)
                        .createTime(now)
                        .updatedTime(now)
                        .build();
                runMapper.insert(run);
                ChatMessageDO message = ChatMessageDO.builder()
                        .roomId(latestRoom.getId())
                        .conversationId(conversationValue)
                        .senderType(AppConstants.SENDER_USER)
                        .senderId(userId)
                        .content(promptValue)
                        .runId(runId)
                        .capabilities(capabilitiesJson)
                        .attachments(attachmentsJson)
                        .createTime(now)
                        .build();
                messageMapper.insert(message);
            });
        } catch (DataIntegrityViolationException ex) {
            AppRunDO existingActive = runMapper.selectActiveByRoom(latestRoom.getId());
            if (existingActive != null && clientRequestId != null
                    && clientRequestId.equals(existingActive.getClientRequestId())) {
                return PreparedSubmission.ofReplay(existingActive);
            }
            if (existingActive != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            if (clientRequestId != null) {
                AppRunDO existing = runMapper.selectByClientRequestId(latestRoom.getId(), clientRequestId);
                if (existing != null) {
                    return PreparedSubmission.ofReplay(existing);
                }
            }
            log.warn("Run submission conflicted. appId={}, runId={}", latestRoom.getId(), runId, ex);
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        return new PreparedSubmission(runId, userId, builder, null);
    }

    public List<AppRunVO> listRuns(String appId, int limit) {
        ChatRoomDO room = requireOwnedApp(appId);
        int safeLimit = Math.max(1, Math.min(limit, 100));
        return runMapper.selectList(Wrappers.lambdaQuery(AppRunDO.class)
                        .eq(AppRunDO::getRoomId, room.getId())
                        .orderByDesc(AppRunDO::getCreateTime)
                        .last("LIMIT " + safeLimit))
                .stream()
                .map(this::toRunVO)
                .toList();
    }

    public AppRunVO getRunDetail(String appId, String runId) {
        ChatRoomDO room = requireOwnedApp(appId);
        AppRunDO run = requireRun(room, runId);
        return toRunVO(run);
    }

    public List<AppRunEventVO> listRunEvents(String appId, String runId, int afterSeq, int limit) {
        ChatRoomDO room = requireOwnedApp(appId);
        requireRun(room, runId);
        return eventService.listAfter(runId, afterSeq, limit);
    }

    public AppRunVO requireRunForStream(String appId, String runId) {
        ChatRoomDO room = requireOwnedApp(appId);
        return toRunVO(requireRun(room, runId));
    }

    /**
     * Cancels an active run. Idempotent: cancelling a terminal run returns its current status.
     * A queued run is cancelled directly; a running run is interrupted, its stream disposed and
     * its baseline version restored by the run thread before the terminal event is emitted.
     */
    public CancelRunVO cancelRun(String appId, String runId) {
        ChatRoomDO room = requireOwnedApp(appId);
        AppRunDO run = requireRun(room, runId);
        AppRunStatus current = AppRunStatus.parse(run.getStatus());
        if (current != null && current.isTerminal()) {
            return CancelRunVO.builder().runId(runId).status(run.getStatus()).build();
        }
        ActiveExecution active = executions.get(runId);
        if (active != null) {
            active.cancelRequested.set(true);
        }
        if (current == AppRunStatus.QUEUED) {
            int updated = runMapper.cancelQueued(runId, CANCELLED_MESSAGE, new Date());
            if (updated == 1) {
                AppRunDO latest = runMapper.selectById(runId);
                String agentId = latest == null ? null : latest.getAgentId();
                emitError(appId, runId, agentId, AppConstants.BUILDER_AGENT_NAME,
                        "CANCELLED", CANCELLED_MESSAGE);
                emitRunStatus(appId, runId, agentId, AppConstants.BUILDER_AGENT_NAME,
                        AppRunStatus.CANCELLED, "DONE", CANCELLED_MESSAGE);
                emitRunFinished(appId, runId, agentId, AppConstants.BUILDER_AGENT_NAME,
                        AppRunStatus.CANCELLED, null, null, "CANCELLED", CANCELLED_MESSAGE);
                log.info("Queued app run cancelled. appId={}, runId={}", appId, runId);
                return CancelRunVO.builder().runId(runId).status(AppRunStatus.CANCELLED.name()).build();
            }
        }
        if (active != null) {
            Disposable subscription = active.subscription.get();
            if (subscription != null && !subscription.isDisposed()) {
                subscription.dispose();
            }
            HarnessAgent harnessAgent = active.harnessAgent;
            if (harnessAgent != null) {
                interruptAsync(harnessAgent, CANCELLED_MESSAGE);
            }
            log.info("App run cancel requested. appId={}, runId={}, currentStatus={}", appId, runId, run.getStatus());
        } else {
            // No execution handle (e.g. a run orphaned by an abnormal termination): mark terminal.
            Date now = new Date();
            run.setStatus(AppRunStatus.CANCELLED.name());
            run.setPhase("DONE");
            run.setErrorCode("CANCELLED");
            run.setErrorMessage(CANCELLED_MESSAGE);
            run.setEndTime(now);
            run.setUpdatedTime(now);
            runMapper.updateById(run);
            emitError(appId, runId, run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                    "CANCELLED", CANCELLED_MESSAGE);
            emitRunStatus(appId, runId, run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                    AppRunStatus.CANCELLED, "DONE", CANCELLED_MESSAGE);
            emitRunFinished(appId, runId, run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                    AppRunStatus.CANCELLED, null, null, "CANCELLED", CANCELLED_MESSAGE);
            log.info("Orphaned app run force-cancelled. appId={}, runId={}", appId, runId);
        }
        AppRunDO latest = runMapper.selectById(runId);
        return CancelRunVO.builder()
                .runId(runId)
                .status(latest == null ? run.getStatus() : latest.getStatus())
                .build();
    }

    // ------------------------------------------------------------------
    // Startup recovery
    // ------------------------------------------------------------------

    /**
     * Marks every non-terminal run left over from a previous process as FAILED
     * ({@code SERVER_RESTARTED}) and restores the affected application roots to their active
     * versions so a crash can never leave an app stuck in RUNNING or with dirty files.
     */
    public void recoverInterruptedRuns() {
        List<AppRunDO> activeRuns;
        try {
            activeRuns = runMapper.selectAllActive();
        } catch (RuntimeException ex) {
            log.warn("Failed to scan interrupted app runs on startup", ex);
            return;
        }
        if (activeRuns.isEmpty()) {
            log.info("No interrupted app runs to recover.");
            return;
        }
        for (AppRunDO run : activeRuns) {
            try {
                Date now = new Date();
                run.setStatus(AppRunStatus.FAILED.name());
                run.setPhase("DONE");
                run.setErrorCode(SERVER_RESTARTED_CODE);
                run.setErrorMessage(SERVER_RESTARTED_MESSAGE);
                run.setEndTime(now);
                run.setUpdatedTime(now);
                runMapper.updateById(run);
                emitError(run.getRoomId(), run.getId(), run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                        SERVER_RESTARTED_CODE, SERVER_RESTARTED_MESSAGE);
                emitRunStatus(run.getRoomId(), run.getId(), run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                        AppRunStatus.FAILED, "DONE", SERVER_RESTARTED_MESSAGE);
                emitRunFinished(run.getRoomId(), run.getId(), run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                        AppRunStatus.FAILED, null, null, SERVER_RESTARTED_CODE, SERVER_RESTARTED_MESSAGE);
                ChatRoomDO room = roomMapper.selectById(run.getRoomId());
                if (room != null) {
                    if (properties.isDraftSnapshotEnabled()) {
                        try {
                            versionService.saveDraftSnapshot(room, run.getId());
                        } catch (RuntimeException ex) {
                            log.warn("Failed to save draft for interrupted run. appId={}, runId={}",
                                    room.getId(), run.getId(), ex);
                        }
                    }
                    try {
                        versionService.ensureActiveFiles(room);
                    } catch (RuntimeException ex) {
                        log.warn("Failed to restore app root after interrupted run. appId={}, runId={}",
                                room.getId(), run.getId(), ex);
                    }
                }
                log.warn("Interrupted app run marked FAILED (SERVER_RESTARTED). appId={}, runId={}",
                        run.getRoomId(), run.getId());
            } catch (RuntimeException ex) {
                log.warn("Failed to recover interrupted run. runId={}", run.getId(), ex);
            }
        }
    }

    // ------------------------------------------------------------------
    // Execution
    // ------------------------------------------------------------------

    private void executeRun(String runId) {
        ActiveExecution active = executions.get(runId);
        if (active == null) {
            return;
        }
        AppRunDO run = runMapper.selectById(runId);
        if (run == null || isTerminal(run)) {
            executions.remove(runId, active);
            return;
        }
        String appId = run.getRoomId();
        String userId = run.getUserId();
        boolean locked = lockRegistry.tryLock(appId, 30_000L);
        if (!locked) {
            failWithoutRoom(run, active, AppRunStatus.FAILED, "APP_BUSY",
                    "应用正在执行其他操作（版本切换或构建），请稍后重试");
            executions.remove(runId, active);
            return;
        }
        ChatRoomDO room = null;
        AppVersionDO baseVersion = null;
        try {
            // Re-read under the lock: the run may have been cancelled while queueing.
            run = runMapper.selectById(runId);
            if (run == null || isTerminal(run)) {
                return;
            }
            room = roomMapper.selectById(appId);
            if (room == null) {
                finalizeTerminal(run, active, null, null, AppRunStatus.FAILED, "APP_NOT_FOUND",
                        "应用不存在", null);
                return;
            }
            baseVersion = versionService.findVersion(room, run.getBaseVersionId());
            if (baseVersion == null) {
                finalizeTerminal(run, active, null, null, AppRunStatus.FAILED, "BASE_VERSION_MISSING",
                        "基线版本不存在，无法开始构建", null);
                return;
            }
            AgentDO builder = builderAgentService.ensureBuilderAgent(userId);
            active.agentId = builder.getId();
            active.agentName = builder.getName();
            if (active.cancelRequested.get()) {
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                        CANCELLED_MESSAGE, null);
                return;
            }

            // Run-scoped capabilities: the snapshot persisted at submission provides the extra
            // Skill / MCP ids handed to the AgentBuilder; it filters out anything disabled or
            // deleted since submission without failing the run.
            AppCapabilitySnapshot runCapabilities = capabilityService.parseSnapshot(run.getCapabilities());
            List<String> runSkillIds = capabilityService.skillIds(runCapabilities);
            List<String> runMcpConfigIds = capabilityService.mcpConfigIds(runCapabilities);
            // Run-scoped reference images: re-read rows + bytes now. A missing row/file fails the
            // run (A020018) and a default model that no longer accepts images fails it (A020019),
            // so an image the user selected is never silently dropped.
            ModelConfigDO builderModel = modelConfigService.getDefaultForUser(userId);
            boolean builderVision = supportsVision(builderModel);
            boolean hasAttachments = StringUtils.hasText(run.getAttachments());
            List<AppAttachmentVO> attachmentSnapshots = attachmentService.parseSnapshots(run.getAttachments());
            if (hasAttachments && attachmentSnapshots.isEmpty()) {
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                        AppErrorCode.APP_ATTACHMENT_UNAVAILABLE.code(),
                        "用户上传的图片不存在或已失效", null);
                return;
            }
            List<AttachmentPayload> attachmentPayloads = List.of();
            if (!attachmentSnapshots.isEmpty()) {
                if (!builderVision) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                            AppErrorCode.APP_VISION_MODEL_REQUIRED.code(),
                            AppErrorCode.APP_VISION_MODEL_REQUIRED.message(), null);
                    return;
                }
                try {
                    attachmentPayloads = attachmentService.loadPayloadsForRun(room, attachmentSnapshots);
                } catch (RuntimeException ex) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                            AppErrorCode.APP_ATTACHMENT_UNAVAILABLE.code(),
                            readableMessage(ex, "用户上传的图片不存在或已失效"), null);
                    return;
                }
            }

            // PREPARING: ensure application root == base version; start the preview container
            // in parallel with the first model turns when prewarm is enabled.
            transition(run, AppRunStatus.PREPARING, "PREPARING_SANDBOX", "正在准备应用运行环境与沙箱", true);
            try {
                if (StringUtils.hasText(run.getDraftRunId())) {
                    if (!versionService.restoreDraftToAppRoot(room, run.getDraftRunId())) {
                        throw new ServiceException("失败草稿不存在或已清理，无法继续",
                                AppErrorCode.APP_SNAPSHOT_FAILED);
                    }
                } else {
                    versionService.ensureAppRootMatchesVersion(room, baseVersion);
                }
                startPreviewPrewarm(appId, userId, runId, active);
            } catch (RuntimeException ex) {
                if (active.cancelRequested.get()) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                            CANCELLED_MESSAGE, null);
                    return;
                }
                String message = readableMessage(ex, "应用运行环境准备失败");
                String code = errorCodeOf(ex, "RUNTIME_UNAVAILABLE");
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED, code, message, null);
                return;
            }
            if (active.cancelRequested.get()) {
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                        CANCELLED_MESSAGE, null);
                return;
            }
            active.baseFingerprint = safeFingerprint(room);
            AppVerificationLedger ledger = new AppVerificationLedger();
            active.ledger = ledger;

            // Build the agent with run-scoped platform tools; mounted Skill/MCP ids add to the
            // builder agent's own binding for this run only (never persisted on the agent row).
            AppTools appTools = new AppTools(appId, runId, userId, builder.getId(), builder.getName(),
                    room, previewService, verificationService, eventService, properties, builderVision, ledger);
            Toolkit toolkit = new Toolkit();
            toolkit.registerTool(appTools);
            HarnessAgent harnessAgent;
            try {
                harnessAgent = agentBuilder.build(builder, appId, toolkit, builderVision,
                        properties.getMaxAgentIters(), runSkillIds, runMcpConfigIds);
            } catch (RuntimeException ex) {
                if (active.cancelRequested.get()) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                            CANCELLED_MESSAGE, null);
                    return;
                }
                log.warn("Failed to build app agent. appId={}, runId={}", appId, runId, ex);
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED, "AGENT_BUILD_FAILED",
                        "应用构建 Agent 初始化失败：" + readableMessage(ex, "未知错误"), null);
                return;
            }
            active.harnessAgent = harnessAgent;

            // App builder runs are unattended and have no confirmation UI. AgentScope evaluates
            // non-read-only MCP tools as ASK by default, which would leave a mounted MCP tool
            // call (e.g. image generation) paused in an ASKING state forever. Grant a per-run
            // permission context in BYPASS mode for this (user, session) so every mounted MCP
            // tool executes directly; the context is scoped to the builder's own session.
            String sessionId = StringUtils.hasText(run.getConversationId()) ? run.getConversationId() : appId;
            harnessAgent.replacePermissionContext(userId, sessionId,
                    PermissionContextState.builder().mode(PermissionMode.BYPASS).build());

            transition(run, AppRunStatus.RUNNING, "BUILDING", "正在生成应用", false);
            if (active.cancelRequested.get()) {
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                        CANCELLED_MESSAGE, null);
                return;
            }

            // RUNNING: stream the agent; events are persisted by AppEventService before broadcast.
            // The conversation id is the Agent session id: a new conversation starts with an
            // empty model context while still sharing the app-level workspace ({@code appId}).
            // The loop below supports two bounded continuations inside the same run:
            //   1) an evidence nudge when the agent ended without verifying its latest edits;
            //   2) gate repair rounds that feed platform gate failures back to the same agent.
            RuntimeContext context = RuntimeContext.builder()
                    .sessionId(sessionId)
                    .userId(userId)
                    .build();
            final AppRunDO eventRun = run;
            // TextBlock(prompt + 图片说明) + one ImageBlock(Base64Source) per uploaded image.
            UserMessage userMessage = AppUserMessageBuilder.build(run.getPrompt(), attachmentPayloads);
            long deadlineNanos = System.nanoTime() + properties.getRunTimeout().toNanos();
            UserMessage nextMessage = userMessage;
            boolean evidenceChecked = false;
            int gateRepairRoundsUsed = 0;
            String lastFailedGateKey = null;
            VerifyResult gate = null;
            while (true) {
                boolean finished = streamAgentRound(harnessAgent, nextMessage, context, eventRun, active, deadlineNanos);
                if (active.cancelRequested.get()) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                            CANCELLED_MESSAGE, null);
                    return;
                }
                if (!finished || active.timedOut) {
                    String message = "运行超时（超过 " + properties.getRunTimeout().toMinutes() + " 分钟）";
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.TIMED_OUT, "TIMED_OUT",
                            message, null);
                    return;
                }
                if (active.failCode != null) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                            active.failCode, active.failMessage, null);
                    return;
                }
                Throwable streamError = active.error.get();
                if (streamError != null) {
                    String message = "模型调用失败或已中断：" + readableMessage(streamError, "未知错误");
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED, "AGENT_ERROR",
                            message, null);
                    return;
                }

                if (!evidenceChecked) {
                    evidenceChecked = true;
                    String gap = evidenceGap(ledger, safeFingerprint(room), builderVision, active);
                    if (gap != null && !ledger.evidenceNudged()) {
                        ledger.markEvidenceNudged();
                        ledger.incrementAutoContinueRounds();
                        log.info("App run auto-continue for missing verification evidence. appId={}, runId={}",
                                appId, runId);
                        nextMessage = new UserMessage(gap);
                        continue;
                    }
                }

                // VERIFYING: platform final gate (independent from the agent's self-verification).
                transition(run, AppRunStatus.VERIFYING, "VERIFYING", "正在执行平台最终验证", false);
                gate = verificationService.gate(room, ledger);
                run.setVerification(toJson(gate));
                run.setUpdatedTime(new Date());
                runMapper.updateById(run);
                emitVerifyResult(run, "gate", null, gate);
                if (active.cancelRequested.get()) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                            CANCELLED_MESSAGE, gate);
                    return;
                }
                if (gate.ok()) {
                    break;
                }
                String failureKey = safeFingerprint(room) + "|" + gateFailureKey(gate);
                if (lastFailedGateKey != null && lastFailedGateKey.equals(failureKey)) {
                    log.info("App run gate repair made no progress; stopping. appId={}, runId={}", appId, runId);
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                            AppErrorCode.APP_VERIFICATION_FAILED.code(),
                            "平台验证未通过：" + gate.getSummary(), gate);
                    return;
                }
                lastFailedGateKey = failureKey;
                if (gateRepairRoundsUsed >= Math.max(0, properties.getGateRepairRounds())) {
                    finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                            AppErrorCode.APP_VERIFICATION_FAILED.code(),
                            "平台验证未通过：" + gate.getSummary(), gate);
                    return;
                }
                gateRepairRoundsUsed++;
                ledger.incrementGateRepairRounds();
                log.info("App run gate failed, auto-repairing. appId={}, runId={}, round={}",
                        appId, runId, gateRepairRoundsUsed);
                transition(run, AppRunStatus.RUNNING, "BUILDING", "平台验证未通过，正在自动修复", false);
                nextMessage = new UserMessage(gateRepairPrompt(gate));
            }

            // SAVING: snapshot + immutable version + active pointer + run/message update.
            if (active.cancelRequested.get()) {
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.CANCELLED, "CANCELLED",
                        CANCELLED_MESSAGE, gate);
                return;
            }
            transition(run, AppRunStatus.SAVING, "SAVING", "验证通过，正在保存应用版本", false);
            String summary = buildVersionSummary(active, run);
            AppVersionDO version;
            try {
                version = versionService.saveVersion(room, baseVersion.getId(), runId, summary);
            } catch (RuntimeException ex) {
                log.warn("Failed to save app version. appId={}, runId={}", appId, runId, ex);
                finalizeTerminal(run, active, room, baseVersion, AppRunStatus.FAILED,
                        AppErrorCode.APP_SNAPSHOT_FAILED.code(),
                        "保存应用版本失败：" + readableMessage(ex, "未知错误"), gate);
                return;
            }
            Date endTime = new Date();
            room.setActiveVersionId(version.getId());
            room.setUpdateTime(endTime);
            // Single-column update: keep concurrent changes to other room columns (title,
            // current_conversation_id, ...) intact instead of writing a stale whole row back.
            roomMapper.update(null, Wrappers.<ChatRoomDO>lambdaUpdate()
                    .eq(ChatRoomDO::getId, room.getId())
                    .set(ChatRoomDO::getActiveVersionId, version.getId())
                    .set(ChatRoomDO::getUpdateTime, endTime));
            run.setStatus(AppRunStatus.SUCCEEDED.name());
            run.setPhase("DONE");
            run.setResultVersionId(version.getId());
            run.setErrorCode(null);
            run.setErrorMessage(null);
            run.setEndTime(endTime);
            run.setUpdatedTime(endTime);
            run.setVerification(toJson(gate));
            runMapper.updateById(run);
            persistAssistantMessage(run, active);
            flushPendingText(run, active);
            emitRunMetrics(run, active);
            try {
                previewService.ensurePreview(appId, userId, runId);
            } catch (RuntimeException ex) {
                log.warn("Preview refresh after successful run failed. appId={}, runId={}", appId, runId, ex);
            }
            emitVersionCreated(run, version);
            emitRunStatus(appId, runId, active.agentId, active.agentName,
                    AppRunStatus.SUCCEEDED, "DONE", "应用已保存为版本 v" + version.getVersionNo());
            emitRunFinished(appId, runId, active.agentId, active.agentName,
                    AppRunStatus.SUCCEEDED, version.getId(), version.getVersionNo(), null, null);
            eventService.forgetRun(runId);
            log.info("App run succeeded. appId={}, runId={}, versionNo={}, versionId={}, userId={}",
                    appId, runId, version.getVersionNo(), version.getId(), userId);
        } catch (Throwable ex) {
            log.error("Unexpected failure while executing app run. appId={}, runId={}", appId, runId, ex);
            try {
                AppRunDO latest = runMapper.selectById(runId);
                if (latest != null && !isTerminal(latest)) {
                    finalizeTerminal(latest, active, room, baseVersion, AppRunStatus.FAILED,
                            "INTERNAL_ERROR", "应用构建过程发生内部错误，请重试", null);
                }
            } catch (RuntimeException nested) {
                log.error("Failed to finalize run after unexpected error. runId={}", runId, nested);
            }
        } finally {
            closeAgent(active);
            if (active.prewarmFuture != null) {
                active.prewarmFuture.cancel(true);
            }
            executions.remove(runId, active);
            lockRegistry.unlock(appId);
        }
    }

    // ------------------------------------------------------------------
    // Agent event handling
    // ------------------------------------------------------------------

    private void handleAgentEvent(AppRunDO run, ActiveExecution active, AgentEvent event) {
        try {
            if (active.failCode != null) {
                return;
            }
            String appId = run.getRoomId();
            String runId = run.getId();
            if (event instanceof TextBlockDeltaEvent deltaEvent) {
                String delta = deltaEvent.getDelta();
                if (StringUtils.hasText(delta)) {
                    synchronized (active.text) {
                        active.text.append(delta);
                    }
                    bufferTextDelta(run, active, delta);
                }
                return;
            }
            // Preserve ordering: text produced before a tool event is flushed before the tool event.
            flushPendingText(run, active);
            if (event instanceof ToolCallStartEvent toolEvent) {
                int count = active.toolCalls.incrementAndGet();
                if (count > Math.max(1, properties.getMaxToolCalls())) {
                    active.failCode = "TOOL_CALL_LIMIT";
                    active.failMessage = "工具调用次数超过上限（" + properties.getMaxToolCalls() + "）";
                    Disposable subscription = active.subscription.get();
                    if (subscription != null && !subscription.isDisposed()) {
                        subscription.dispose();
                    }
                    HarnessAgent harnessAgent = active.harnessAgent;
                    if (harnessAgent != null) {
                        interruptAsync(harnessAgent, "工具调用次数超过上限");
                    }
                    log.warn("App run exceeded tool call limit. appId={}, runId={}, limit={}",
                            appId, runId, properties.getMaxToolCalls());
                    return;
                }
                String toolName = toolEvent.getToolCallName();
                String toolCallId = toolEvent.getToolCallId();
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("tool", toolName);
                payload.put("toolCallId", toolCallId);
                payload.put("summary", "调用工具 " + toolName);
                synchronized (active.toolEvents) {
                    active.toolEvents.add(new GraphNodeResponse("tool_use", active.agentId, active.agentName,
                            new LinkedHashMap<>(payload)));
                }
                eventService.append(appId, runId, AppEventType.TOOL_USE,
                        active.agentId, active.agentName, payload);
                return;
            }
            if (event instanceof ToolResultTextDeltaEvent resultDelta) {
                String toolCallId = resultDelta.getToolCallId();
                String delta = resultDelta.getDelta();
                if (StringUtils.hasText(toolCallId) && StringUtils.hasText(delta)) {
                    active.toolResultBuffers.merge(toolCallId, delta, (left, right) -> {
                        String merged = left + right;
                        return merged.length() > 800 ? merged.substring(merged.length() - 800) : merged;
                    });
                }
                return;
            }
            if (event instanceof ToolResultEndEvent resultEvent) {
                String toolName = resultEvent.getToolCallName();
                String toolCallId = resultEvent.getToolCallId();
                ToolResultState state = resultEvent.getState();
                boolean ok = state == ToolResultState.SUCCESS;
                String rawSummary = toolCallId == null ? null : active.toolResultBuffers.remove(toolCallId);
                String summary = AppSanitizer.oneLine(
                        StringUtils.hasText(rawSummary) ? rawSummary : (state == null ? "" : state.name()), 300);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("tool", toolName);
                payload.put("toolCallId", toolCallId);
                payload.put("ok", ok);
                payload.put("state", state == null ? null : state.name());
                payload.put("summary", summary);
                synchronized (active.toolEvents) {
                    active.toolEvents.add(new GraphNodeResponse("tool_result", active.agentId, active.agentName,
                            new LinkedHashMap<>(payload)));
                }
                eventService.append(appId, runId, AppEventType.TOOL_RESULT,
                        active.agentId, active.agentName, payload);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to handle agent event. runId={}, event={}", run.getId(),
                    event == null ? null : event.getClass().getSimpleName(), ex);
        }
    }

    // ------------------------------------------------------------------
    // Streaming rounds / buffered events / evidence helpers
    // ------------------------------------------------------------------

    /**
     * Streams one agent round and waits for its completion, honouring the overall run deadline.
     * A new latch/subscription is created per round so gate repair and evidence nudges can
     * continue the same AgentScope session within the original run timeout.
     */
    private boolean streamAgentRound(HarnessAgent harnessAgent, UserMessage message, RuntimeContext context,
                                     AppRunDO run, ActiveExecution active, long deadlineNanos) {
        CountDownLatch latch = new CountDownLatch(1);
        active.latch = latch;
        active.error.set(null);
        active.subscription.set(null);
        try {
            Disposable subscription = harnessAgent.streamEvents(message, context)
                    .doOnNext(event -> handleAgentEvent(run, active, event))
                    .doOnError(ex -> {
                        active.error.compareAndSet(null, ex);
                        log.warn("App agent stream failed. appId={}, runId={}", run.getRoomId(), run.getId(), ex);
                    })
                    .doFinally(signal -> {
                        flushPendingText(run, active);
                        latch.countDown();
                    })
                    .subscribe();
            active.subscription.set(subscription);
            if (active.cancelRequested.get() && !subscription.isDisposed()) {
                subscription.dispose();
                interruptAsync(harnessAgent, CANCELLED_MESSAGE);
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            boolean finished = remainingNanos > 0 && latch.await(remainingNanos, TimeUnit.NANOSECONDS);
            if (!finished) {
                active.timedOut = true;
                Disposable current = active.subscription.get();
                if (current != null && !current.isDisposed()) {
                    current.dispose();
                }
                interruptAsync(harnessAgent, "运行超时");
                latch.await(3, TimeUnit.SECONDS);
            }
            return finished;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            active.timedOut = true;
            return false;
        } catch (RuntimeException ex) {
            active.error.compareAndSet(null, ex);
            return true;
        }
    }

    private void bufferTextDelta(AppRunDO run, ActiveExecution active, String delta) {
        boolean flush;
        boolean scheduleTimer = false;
        int maxPendingChars = 1500;
        int flushMs = Math.max(10, properties.getEventDeltaFlushMs());
        synchronized (active.textDeltaLock) {
            active.pendingText.append(delta);
            if (active.ledger != null) {
                active.ledger.recordTextDeltaMerged();
            }
            long now = System.currentTimeMillis();
            flush = active.pendingText.length() >= maxPendingChars
                    || now - active.lastTextFlushAt >= flushMs;
            if (!flush && active.textFlushScheduled.compareAndSet(false, true)) {
                scheduleTimer = true;
            }
        }
        if (flush) {
            flushPendingText(run, active);
        } else if (scheduleTimer) {
            // Flush even when the model pauses without emitting another event, so streamed text
            // reaches the UI within one flush window.
            CompletableFuture.delayedExecutor(flushMs, TimeUnit.MILLISECONDS).execute(() -> {
                active.textFlushScheduled.set(false);
                flushPendingText(run, active);
            });
        }
    }

    private void flushPendingText(AppRunDO run, ActiveExecution active) {
        String text;
        synchronized (active.textDeltaLock) {
            if (active.pendingText.length() == 0) {
                return;
            }
            text = active.pendingText.toString();
            active.pendingText.setLength(0);
            active.lastTextFlushAt = System.currentTimeMillis();
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("text", text);
            eventService.append(run.getRoomId(), run.getId(), AppEventType.TEXT_DELTA,
                    active.agentId, active.agentName, payload);
            if (active.ledger != null) {
                active.ledger.recordTextDeltaFlush();
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to flush buffered text delta. runId={}", run.getId(), ex);
        }
    }

    private void startPreviewPrewarm(String appId, String userId, String runId, ActiveExecution active) {
        if (!properties.isPreviewPrewarmEnabled()) {
            previewService.ensurePreview(appId, userId, runId);
            return;
        }
        try {
            active.prewarmFuture = CompletableFuture.runAsync(() -> {
                try {
                    previewService.ensurePreview(appId, userId, runId);
                } catch (RuntimeException ex) {
                    log.warn("Preview prewarm failed; tools/gate will retry synchronously. appId={}, runId={}",
                            appId, runId, ex);
                }
            }, prewarmExecutor);
        } catch (RuntimeException ex) {
            log.warn("Failed to schedule preview prewarm; preview will start lazily. appId={}", appId, ex);
        }
    }

    private String safeFingerprint(ChatRoomDO room) {
        try {
            return verificationService.sourceFingerprint(room);
        } catch (RuntimeException ex) {
            log.warn("Failed to compute source fingerprint. appId={}", room == null ? null : room.getId(), ex);
            return null;
        }
    }

    /**
     * Returns a continuation prompt when the agent ended with edits but without fresh
     * verification evidence. Returns null when evidence is sufficient or the source did not
     * change during this run.
     */
    private String evidenceGap(AppVerificationLedger ledger, String fingerprint, boolean vision,
                               ActiveExecution active) {
        if (ledger == null || fingerprint == null || fingerprint.isBlank()) {
            return null;
        }
        if (fingerprint.equals(active.baseFingerprint)) {
            return null;
        }
        if (!ledger.hasSuccessfulFullBuild(fingerprint)) {
            return "你本轮修改了源码，但尚未对当前源码完成成功的完整构建验证。请调用 app_check（推荐，一次完成完整构建+页面检查+截图）"
                    + "或 app_verify 后再调用 app_console；验证通过后再给出最终总结。";
        }
        ConsoleResult console = ledger.anyConsoleForFingerprint(fingerprint);
        if (console == null || !console.available()) {
            return "你本轮修改了源码，完整构建已成功，但还没有当前源码的页面控制台检查结果。请调用 app_console 或 app_check "
                    + "验证页面；通过后再给出最终总结。";
        }
        if (vision && !ledger.hasScreenshotForFingerprint(fingerprint)
                && !ledger.hasInteractionForFingerprint(fingerprint)) {
            return "你本轮修改了源码并完成了构建与控制台检查，但还没有对当前源码截图做视觉核对。请调用 app_screenshot"
                    + "（或 app_check / app_interact）后根据截图确认布局，再给出最终总结。";
        }
        return null;
    }

    private String gateFailureKey(VerifyResult gate) {
        if (gate == null) {
            return "";
        }
        StringBuilder key = new StringBuilder();
        key.append(gate.getSummary() == null ? "" : gate.getSummary());
        key.append('|').append(gate.getPageErrors());
        key.append('|').append(gate.getBlockingFailedRequests());
        key.append('|').append(gate.getBuildOutput() == null ? ""
                : AppSanitizer.sanitizeAndTruncate(gate.getBuildOutput(), 600));
        if (gate.getPageErrorMessages() != null) {
            key.append('|').append(String.join(";", gate.getPageErrorMessages()));
        }
        if (gate.getFailedRequestDetails() != null) {
            key.append('|').append(String.join(";", gate.getFailedRequestDetails()));
        }
        return key.toString();
    }

    private String gateRepairPrompt(VerifyResult gate) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("平台最终门禁未通过，请在当前应用上修复以下问题，然后重新调用 app_check（或 app_verify + app_console）验证；")
                .append("修复并验证通过后再给出简洁的最终总结。\n");
        prompt.append("门禁摘要：").append(gate.getSummary()).append('\n');
        if (StringUtils.hasText(gate.getBuildOutput())) {
            prompt.append("构建输出（节选）：\n")
                    .append(AppSanitizer.sanitizeAndTruncate(gate.getBuildOutput(), 1800)).append('\n');
        }
        appendDiagnosticLines(prompt, "页面错误", gate.getPageErrorMessages());
        appendDiagnosticLines(prompt, "控制台错误", gate.getConsoleErrorMessages());
        appendDiagnosticLines(prompt, "失败请求", gate.getFailedRequestDetails());
        return AppSanitizer.sanitizeAndTruncate(prompt.toString(), 4000);
    }

    private void appendDiagnosticLines(StringBuilder target, String label, List<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        target.append(label).append("：\n");
        values.stream().limit(5).forEach(value ->
                target.append("- ").append(AppSanitizer.sanitizeAndTruncate(value, 400)).append('\n'));
    }

    /**
     * Emits one structured metrics log line per run (tool distribution/durations, verification
     * cache reuse, gate repair/auto-continue counts, buffered event stats).
     */
    private void emitRunMetrics(AppRunDO run, ActiveExecution active) {
        if (!active.metricsEmitted.compareAndSet(false, true)) {
            return;
        }
        Map<String, Object> metrics;
        if (active.ledger != null) {
            metrics = active.ledger.snapshotMetrics();
        } else {
            metrics = new LinkedHashMap<>();
        }
        metrics.put("runId", run.getId());
        metrics.put("appId", run.getRoomId());
        metrics.put("status", run.getStatus());
        metrics.put("toolEvents", active.toolCalls.get());
        try {
            log.info("App run metrics runId={} appId={} metrics={}",
                    run.getId(), run.getRoomId(), objectMapper.writeValueAsString(metrics));
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            log.info("App run metrics runId={} appId={} metrics={}",
                    run.getId(), run.getRoomId(), metrics);
        }
    }

    // ------------------------------------------------------------------
    // Terminal handling
    // ------------------------------------------------------------------

    private void failWithoutRoom(AppRunDO run, ActiveExecution active, AppRunStatus target,
                                 String errorCode, String errorMessage) {
        try {
            persistAssistantMessage(run, active);
            Date now = new Date();
            run.setStatus(target.name());
            run.setPhase("DONE");
            run.setErrorCode(errorCode);
            run.setErrorMessage(AppSanitizer.oneLine(errorMessage, 600));
            run.setEndTime(now);
            run.setUpdatedTime(now);
            runMapper.updateById(run);
            emitError(run.getRoomId(), run.getId(), active.agentId, active.agentName, errorCode, errorMessage);
            emitRunStatus(run.getRoomId(), run.getId(), active.agentId, active.agentName,
                    target, "DONE", errorMessage);
            emitRunFinished(run.getRoomId(), run.getId(), active.agentId, active.agentName,
                    target, null, null, errorCode, errorMessage);
        } catch (RuntimeException ex) {
            log.warn("Failed to finalize run without room. runId={}", run.getId(), ex);
        }
    }

    /**
     * Transitions a non-terminal run into a terminal state, restores the baseline version and
     * preview, persists the assistant message, and emits {@code error} / {@code run_status} /
     * {@code run_finished} events. Safe to call from failure/cancel/timeout paths.
     */
    private void finalizeTerminal(AppRunDO run, ActiveExecution active, ChatRoomDO room,
                                  AppVersionDO baseVersion, AppRunStatus target, String errorCode,
                                  String errorMessage, VerifyResult verification) {
        String appId = run.getRoomId();
        String runId = run.getId();
        AppRunStatus current = AppRunStatus.parse(run.getStatus());
        if (current != null && current.isTerminal()) {
            return;
        }
        flushPendingText(run, active);
        String agentId = active.agentId != null ? active.agentId : run.getAgentId();
        String agentName = active.agentName != null ? active.agentName : AppConstants.BUILDER_AGENT_NAME;
        Disposable subscription = active.subscription.get();
        if (subscription != null && !subscription.isDisposed()) {
            subscription.dispose();
        }
        HarnessAgent harnessAgent = active.harnessAgent;
        if (harnessAgent != null && target != AppRunStatus.SUCCEEDED) {
            interruptAsync(harnessAgent, errorMessage == null ? "运行已终止" : errorMessage);
        }
        // Persist partial assistant output / tool records before restoring files.
        try {
            persistAssistantMessage(run, active);
        } catch (RuntimeException ex) {
            log.warn("Failed to persist assistant message on terminal run. runId={}", runId, ex);
        }
        emitRunMetrics(run, active);
        // Preserve the failed work as an invisible draft before the invariant-mandated rollback.
        if (target != AppRunStatus.SUCCEEDED && properties.isDraftSnapshotEnabled() && room != null) {
            try {
                versionService.saveDraftSnapshot(room, runId);
            } catch (RuntimeException ex) {
                log.warn("Failed to save failed-work draft snapshot. appId={}, runId={}", appId, runId, ex);
            }
        }
        // Restore baseline files and preview so the app stays on the previously active version.
        if (room != null && baseVersion != null) {
            try {
                versionService.ensureAppRootMatchesVersion(room, baseVersion);
                log.info("Baseline version restored after terminal run. appId={}, runId={}, versionNo={}",
                        appId, runId, baseVersion.getVersionNo());
            } catch (RuntimeException ex) {
                log.error("Failed to restore baseline version after run failure. appId={}, runId={}",
                        appId, runId, ex);
            }
            try {
                previewService.ensurePreview(appId, room.getOwnerId(), null);
            } catch (RuntimeException ex) {
                log.warn("Failed to restore preview after run failure. appId={}, runId={}", appId, runId, ex);
            }
        }
        String safeCode = AppSanitizer.oneLine(errorCode == null ? "FAILED" : errorCode, 60);
        String safeMessage = AppSanitizer.oneLine(
                errorMessage == null ? "应用构建失败，请重试" : errorMessage, 600);
        Date now = new Date();
        run.setStatus(target.name());
        run.setPhase("DONE");
        run.setErrorCode(safeCode);
        run.setErrorMessage(safeMessage);
        run.setEndTime(now);
        run.setUpdatedTime(now);
        if (verification != null) {
            run.setVerification(toJson(verification));
        }
        try {
            runMapper.updateById(run);
        } catch (RuntimeException ex) {
            log.error("Failed to persist terminal run state. runId={}", runId, ex);
        }
        emitError(appId, runId, agentId, agentName, safeCode, safeMessage);
        emitRunStatus(appId, runId, agentId, agentName, target, "DONE", safeMessage);
        emitRunFinished(appId, runId, agentId, agentName, target, null, null, safeCode, safeMessage);
        eventService.forgetRun(runId);
        log.info("App run terminal. appId={}, runId={}, status={}, errorCode={}, userId={}",
                appId, runId, target, safeCode, run.getUserId());
    }

    private void persistAssistantMessage(AppRunDO run, ActiveExecution active) {
        if (!active.messagePersisted.compareAndSet(false, true)) {
            return;
        }
        String content;
        synchronized (active.text) {
            content = active.text.toString();
        }
        List<GraphNodeResponse> toolEvents;
        synchronized (active.toolEvents) {
            toolEvents = List.copyOf(active.toolEvents);
        }
        if (!StringUtils.hasText(content) && toolEvents.isEmpty()) {
            active.messagePersisted.set(false);
            return;
        }
        String toolJson = null;
        if (!toolEvents.isEmpty()) {
            try {
                toolJson = objectMapper.writeValueAsString(toolEvents);
            } catch (Exception ex) {
                log.warn("Failed to serialize app tool events. runId={}", run.getId(), ex);
            }
        }
        try {
            ChatMessageDO message = ChatMessageDO.builder()
                    .roomId(run.getRoomId())
                    .conversationId(StringUtils.hasText(run.getConversationId())
                            ? run.getConversationId() : run.getRoomId())
                    .senderType(AppConstants.SENDER_AGENT)
                    .senderId(active.agentId != null ? active.agentId : run.getAgentId())
                    .content(content)
                    .toolEvents(toolJson)
                    .runId(run.getId())
                    .createTime(new Date())
                    .build();
            messageMapper.insert(message);
        } catch (RuntimeException ex) {
            log.warn("Failed to persist assistant message. runId={}", run.getId(), ex);
            active.messagePersisted.set(false);
        }
    }

    // ------------------------------------------------------------------
    // Event helpers
    // ------------------------------------------------------------------

    private void transition(AppRunDO run, AppRunStatus next, String phase, String message, boolean setStartTime) {
        AppRunStatus current = AppRunStatus.parse(run.getStatus());
        if (current == null || !current.canTransitionTo(next)) {
            throw new IllegalStateException("Illegal run status transition: " + run.getStatus() + " -> " + next);
        }
        Date now = new Date();
        run.setStatus(next.name());
        run.setPhase(phase);
        run.setUpdatedTime(now);
        if (setStartTime && run.getStartTime() == null) {
            run.setStartTime(now);
        }
        runMapper.updateById(run);
        emitRunStatus(run.getRoomId(), run.getId(), run.getAgentId(), AppConstants.BUILDER_AGENT_NAME,
                next, phase, message);
    }

    private void emitRunStatus(String appId, String runId, String agentId, String agentName,
                               AppRunStatus status, String phase, String message) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("status", status.name());
            payload.put("phase", phase);
            if (StringUtils.hasText(message)) {
                payload.put("message", message);
            }
            eventService.append(appId, runId, AppEventType.RUN_STATUS, agentId, agentName, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit run_status event. appId={}, runId={}, status={}", appId, runId, status, ex);
        }
    }

    private void emitError(String appId, String runId, String agentId, String agentName,
                           String code, String message) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("code", code);
            payload.put("message", message);
            eventService.append(appId, runId, AppEventType.ERROR, agentId, agentName, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit error event. appId={}, runId={}", appId, runId, ex);
        }
    }

    private void emitRunFinished(String appId, String runId, String agentId, String agentName,
                                 AppRunStatus status, String resultVersionId, Integer versionNo,
                                 String errorCode, String errorMessage) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("status", status.name());
            if (resultVersionId != null) {
                payload.put("resultVersionId", resultVersionId);
            }
            if (versionNo != null) {
                payload.put("versionNo", versionNo);
            }
            if (errorCode != null) {
                payload.put("errorCode", errorCode);
            }
            if (errorMessage != null) {
                payload.put("errorMessage", errorMessage);
            }
            eventService.append(appId, runId, AppEventType.RUN_FINISHED, agentId, agentName, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit run_finished event. appId={}, runId={}", appId, runId, ex);
        }
    }

    private void emitVersionCreated(AppRunDO run, AppVersionDO version) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("versionId", version.getId());
            payload.put("versionNo", version.getVersionNo());
            payload.put("summary", version.getSummary());
            eventService.append(run.getRoomId(), run.getId(), AppEventType.VERSION_CREATED,
                    run.getAgentId(), AppConstants.BUILDER_AGENT_NAME, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit version_created event. runId={}", run.getId(), ex);
        }
    }

    private void emitVerifyResult(AppRunDO run, String origin, String tool, VerifyResult result) {
        try {
            Map<String, Object> payload = eventService.verificationPayload(origin, tool, result);
            eventService.append(run.getRoomId(), run.getId(), AppEventType.VERIFY_RESULT,
                    run.getAgentId(), AppConstants.BUILDER_AGENT_NAME, payload);
        } catch (RuntimeException ex) {
            log.warn("Failed to emit verify_result event. runId={}", run.getId(), ex);
        }
    }

    // ------------------------------------------------------------------
    // Mapping / utilities
    // ------------------------------------------------------------------

    public AppRunVO toRunVO(AppRunDO run) {
        VerifyResult verification = parseVerification(run.getVerification());
        Integer resultVersionNo = null;
        if (StringUtils.hasText(run.getResultVersionId())) {
            AppVersionDO version = versionMapper.selectById(run.getResultVersionId());
            if (version != null) {
                resultVersionNo = version.getVersionNo();
            }
        }
        AppCapabilitySnapshot capabilities = capabilityService.parseSnapshot(run.getCapabilities());
        List<AppAttachmentVO> attachments = attachmentService.parseSnapshots(run.getAttachments());
        AppRunStatus runStatus = AppRunStatus.parse(run.getStatus());
        Boolean draftAvailable = false;
        if (runStatus != null && runStatus.isTerminal() && runStatus != AppRunStatus.SUCCEEDED) {
            draftAvailable = versionService.draftExists(run.getUserId(), run.getRoomId(), run.getId());
        }
        return AppRunVO.builder()
                .id(run.getId())
                .runId(run.getId())
                .appId(run.getRoomId())
                .prompt(run.getPrompt())
                .conversationId(run.getConversationId())
                .status(run.getStatus())
                .phase(run.getPhase())
                .baseVersionId(run.getBaseVersionId())
                .resultVersionId(run.getResultVersionId())
                .resultVersionNo(resultVersionNo)
                .errorCode(run.getErrorCode())
                .errorMessage(run.getErrorMessage())
                .modelName(run.getModelName())
                .draftRunId(run.getDraftRunId())
                .draftAvailable(draftAvailable)
                .attachments(attachments.isEmpty() ? null : attachments)
                .capabilities(capabilities)
                .verification(verification)
                .createTime(run.getCreateTime())
                .startTime(run.getStartTime())
                .endTime(run.getEndTime())
                .build();
    }

    private VerifyResult parseVerification(String json) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            return objectMapper.readValue(json, VerifyResult.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            return null;
        }
    }

    private String buildVersionSummary(ActiveExecution active, AppRunDO run) {
        String text;
        synchronized (active.text) {
            text = active.text.toString();
        }
        String summary = AppSanitizer.oneLine(text, 180);
        if (!StringUtils.hasText(summary)) {
            summary = AppSanitizer.oneLine(run.getPrompt(), 180);
        }
        if (!StringUtils.hasText(summary)) {
            summary = "应用构建完成";
        }
        return summary;
    }

    private ChatRoomDO requireOwnedApp(String appId) {
        if (!StringUtils.hasText(appId)) {
            throw new ClientException("应用 ID 不能为空", AppErrorCode.APP_INVALID_REQUEST);
        }
        ChatRoomDO room = roomMapper.selectOne(Wrappers.lambdaQuery(ChatRoomDO.class)
                .eq(ChatRoomDO::getId, appId.trim())
                .eq(ChatRoomDO::getOwnerId, UserContext.requireUser().getUserId())
                .eq(ChatRoomDO::getDeleted, 0));
        if (room == null || !AppConstants.ROOM_TYPE_APP.equals(room.getRoomType())) {
            throw new ClientException(AppErrorCode.APP_NOT_FOUND);
        }
        return room;
    }

    private AppRunDO requireRun(ChatRoomDO room, String runId) {
        if (!StringUtils.hasText(runId)) {
            throw new ServiceException("运行 ID 不能为空", AppErrorCode.APP_RUN_NOT_FOUND);
        }
        AppRunDO run = runMapper.selectById(runId.trim());
        if (run == null || !room.getId().equals(run.getRoomId())) {
            throw new ServiceException("运行记录不存在", AppErrorCode.APP_RUN_NOT_FOUND);
        }
        return run;
    }

    private boolean supportsVision(ModelConfigDO model) {
        return model != null && Integer.valueOf(1).equals(model.getSupportsVision());
    }

    private boolean isTerminal(AppRunDO run) {
        AppRunStatus status = AppRunStatus.parse(run.getStatus());
        return status == null || status.isTerminal();
    }

    private String readableMessage(Throwable ex, String fallback) {
        if (ex == null) {
            return fallback;
        }
        String message = null;
        if (ex instanceof AbstractException abstractException) {
            message = abstractException.getErrorMessage();
        }
        if (!StringUtils.hasText(message)) {
            message = ex.getMessage();
        }
        if (!StringUtils.hasText(message)) {
            return fallback;
        }
        return AppSanitizer.oneLine(message, 240);
    }

    private String errorCodeOf(Throwable ex, String fallback) {
        if (ex instanceof AbstractException abstractException && StringUtils.hasText(abstractException.getErrorCode())) {
            return abstractException.getErrorCode();
        }
        return fallback;
    }

    private void interruptAsync(HarnessAgent harnessAgent, String message) {
        if (harnessAgent == null) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                harnessAgent.interrupt(new UserMessage(message == null ? "" : message));
            } catch (RuntimeException ex) {
                log.warn("Failed to interrupt app agent", ex);
            }
        });
    }

    private void closeAgent(ActiveExecution active) {
        HarnessAgent harnessAgent = active.harnessAgent;
        if (harnessAgent == null) {
            return;
        }
        active.harnessAgent = null;
        try {
            harnessAgent.close();
        } catch (Exception ex) {
            log.warn("Failed to close app agent. runId={}", active.runId, ex);
        }
    }

    /** Test/diagnostic helper: whether a run execution handle is currently active. */
    public boolean isExecuting(String runId) {
        return executions.containsKey(runId);
    }

    /**
     * Snapshot of a single verification result for diagnostics/tests. Returns null when the
     * run has no persisted verification.
     */
    public VerifyResult verificationOf(String runId) {
        AppRunDO run = runMapper.selectById(runId);
        return run == null ? null : parseVerification(run.getVerification());
    }

    /** Used by tests to inspect the current agent tool call count for an executing run. */
    public int activeToolCalls(String runId) {
        ActiveExecution active = executions.get(runId);
        return active == null ? 0 : active.toolCalls.get();
    }

    /** Lightweight diagnostic of the last build result (unused in production flow). */
    public BuildResult buildOnly(ChatRoomDO room) {
        return verificationService.runBuild(room);
    }

    /**
     * Outcome of the lock-held submission phase: either a replay of an existing run
     * ({@code replay != null}) or a newly persisted QUEUED run to emit/dispatch after unlock.
     */
    private record PreparedSubmission(String runId, String userId, AgentDO builder, SubmitRunVO replay) {

        private static PreparedSubmission ofReplay(AppRunDO run) {
            return new PreparedSubmission(run.getId(), null, null, SubmitRunVO.builder()
                    .runId(run.getId())
                    .status(run.getStatus())
                    .created(false)
                    .build());
        }
    }

    private static final class ActiveExecution {

        private final String runId;
        private final String appId;
        private final String userId;
        private final StringBuilder text = new StringBuilder();
        private final List<GraphNodeResponse> toolEvents =
                Collections.synchronizedList(new ArrayList<>());
        private final Map<String, String> toolResultBuffers = new ConcurrentHashMap<>();
        private final Object textDeltaLock = new Object();
        private final StringBuilder pendingText = new StringBuilder();
        private long lastTextFlushAt = System.currentTimeMillis();
        private final AtomicBoolean metricsEmitted = new AtomicBoolean(false);
        private final AtomicBoolean textFlushScheduled = new AtomicBoolean(false);
        private final AtomicBoolean cancelRequested = new AtomicBoolean(false);
        private final AtomicBoolean messagePersisted = new AtomicBoolean(false);
        private final AtomicInteger toolCalls = new AtomicInteger();
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();
        private volatile HarnessAgent harnessAgent;
        private volatile String failCode;
        private volatile String failMessage;
        private volatile boolean timedOut;
        private volatile String agentId;
        private volatile String agentName = AppConstants.BUILDER_AGENT_NAME;
        private volatile CountDownLatch latch = new CountDownLatch(1);
        private volatile AppVerificationLedger ledger;
        private volatile String baseFingerprint;
        private volatile CompletableFuture<Void> prewarmFuture;

        private ActiveExecution(String runId, String appId, String userId) {
            this.runId = runId;
            this.appId = appId;
            this.userId = userId;
        }
    }
}
