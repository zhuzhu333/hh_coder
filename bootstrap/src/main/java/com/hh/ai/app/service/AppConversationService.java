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
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.controller.vo.AppConversationVO;
import com.hh.ai.app.dao.entity.AppConversationDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.mapper.AppConversationMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.framework.exception.ClientException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Build conversations of an APP room.
 *
 * <p>A conversation is the unit that isolates model context: the conversation id doubles as
 * the Agent runtime {@code sessionId}. The default conversation is always present and uses
 * the room id ({@code seqNo = 0}); new conversations get {@code "{appId}-c{seqNo}"}
 * ({@code seqNo = max(seq_no) + 1}). Legacy messages/runs without a conversation id belong
 * to the default conversation.
 *
 * <p>This service only manages conversation rows and the room's current-conversation
 * pointer; it never touches versions, files, previews or Agent state. Callers ({@link AppService})
 * own the ownership check, active-run guard and per-app lock.
 */
@Slf4j
@Service
public class AppConversationService {

    private static final int MAX_TITLE_CHARS = 20;
    private static final String DEFAULT_CONVERSATION_TITLE = "初始会话";
    private static final String NEW_CONVERSATION_TITLE_PREFIX = "新会话 ";
    private static final int CREATE_MAX_ATTEMPTS = 3;

    private final AppConversationMapper conversationMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final ChatRoomMapper chatRoomMapper;
    private final AppRunMapper runMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };

    public AppConversationService(AppConversationMapper conversationMapper,
                                  ChatMessageMapper chatMessageMapper,
                                  ChatRoomMapper chatRoomMapper,
                                  AppRunMapper runMapper) {
        this.conversationMapper = conversationMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.chatRoomMapper = chatRoomMapper;
        this.runMapper = runMapper;
    }

    /**
     * Effective current conversation id of the room: the room pointer when present, otherwise
     * the default conversation id ({@code room.id}). This is the value used by run submission
     * and exposed through {@code AppDetailVO.currentConversationId}.
     */
    public String currentConversationId(ChatRoomDO room) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            return null;
        }
        return StringUtils.hasText(room.getCurrentConversationId())
                ? room.getCurrentConversationId().trim()
                : room.getId();
    }

    /**
     * Lists all conversations of the room ordered by {@code seqNo} ascending. The default
     * conversation ({@code id = room.id}) is always present, synthesized when the legacy room
     * has no row for it. The {@code current} flag falls back to the default conversation when
     * the room pointer references an unknown row (without writing anything).
     */
    public List<AppConversationVO> listConversations(ChatRoomDO room) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            return List.of();
        }
        String appId = room.getId();
        List<AppConversationDO> rows = loadConversationRows(appId);
        Map<String, List<ChatMessageDO>> messagesByConversation = loadMessagesByConversation(appId);

        boolean hasDefaultRow = rows.stream().anyMatch(row -> appId.equals(row.getId()));
        List<AppConversationDO> effectiveRows = new ArrayList<>(rows);
        if (!hasDefaultRow) {
            effectiveRows.add(AppConversationDO.builder()
                    .id(appId)
                    .roomId(appId)
                    .userId(room.getOwnerId())
                    .seqNo(0)
                    .createTime(room.getCreateTime())
                    .updateTime(room.getUpdateTime())
                    .build());
        }
        effectiveRows.sort(Comparator
                .comparingInt((AppConversationDO row) -> row.getSeqNo() == null ? 0 : row.getSeqNo())
                .thenComparing(row -> row.getId() == null ? "" : row.getId()));

        Set<String> knownIds = new LinkedHashSet<>();
        for (AppConversationDO row : effectiveRows) {
            if (StringUtils.hasText(row.getId())) {
                knownIds.add(row.getId());
            }
        }
        String requestedCurrent = currentConversationId(room);
        String effectiveCurrent = requestedCurrent != null && knownIds.contains(requestedCurrent)
                ? requestedCurrent
                : appId;

        List<AppConversationVO> result = new ArrayList<>(effectiveRows.size());
        for (AppConversationDO row : effectiveRows) {
            String id = row.getId();
            int seqNo = row.getSeqNo() == null ? 0 : row.getSeqNo();
            List<ChatMessageDO> messages = messagesByConversation.getOrDefault(id, List.of());
            result.add(AppConversationVO.builder()
                    .id(id)
                    .seqNo(seqNo)
                    .title(resolveTitle(messages, seqNo))
                    .current(id.equals(effectiveCurrent))
                    .messageCount(messages.size())
                    .skillIds(parseIds(row.getSkillIds()))
                    .mcpConfigIds(parseIds(row.getMcpConfigIds()))
                    .createTime(row.getCreateTime())
                    .updateTime(row.getUpdateTime())
                    .build());
        }
        return result;
    }

    /**
     * Creates a new conversation ({@code "{appId}-c{seqNo}"}, next sequence number) and makes
     * it the room's current conversation. The default conversation row is materialized first
     * when missing. The caller must hold the per-app lock and have verified there is no
     * active run.
     */
    public List<AppConversationVO> createConversation(ChatRoomDO room) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        String appId = room.getId();
        Date now = new Date();
        for (int attempt = 1; attempt <= CREATE_MAX_ATTEMPTS; attempt++) {
            ensureDefaultConversationRow(room);
            List<AppConversationDO> rows = loadConversationRows(appId);
            int maxRowSeq = rows.stream()
                    .mapToInt(row -> row.getSeqNo() == null ? 0 : row.getSeqNo())
                    .max()
                    .orElse(0);
            // Also keep sequence numbers monotonic across deleted conversations that still own runs,
            // so a new conversation never reuses an id referenced by historical run records.
            int maxSeq = Math.max(maxRowSeq, maxRunConversationSeq(appId));
            int nextSeq = Math.max(maxSeq + 1, 1);
            String conversationId = appId + "-c" + nextSeq;
            AppConversationDO row = AppConversationDO.builder()
                    .id(conversationId)
                    .roomId(appId)
                    .userId(room.getOwnerId())
                    .seqNo(nextSeq)
                    .createTime(now)
                    .updateTime(now)
                    .build();
            try {
                conversationMapper.insert(row);
            } catch (DuplicateKeyException ex) {
                // Concurrent create on the same sequence (normally prevented by the per-app
                // lock): re-read the sequence and retry, then report a busy conflict.
                log.warn("Conversation create conflicted, retrying. appId={}, attempt={}, conversationId={}",
                        appId, attempt, conversationId);
                if (attempt >= CREATE_MAX_ATTEMPTS) {
                    throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
                }
                continue;
            }
            room.setCurrentConversationId(conversationId);
            room.setUpdateTime(now);
            // Single-column update: never write the whole room row back, so a concurrent
            // rename / version activation cannot be overwritten with stale columns.
            chatRoomMapper.update(null, Wrappers.<ChatRoomDO>lambdaUpdate()
                    .eq(ChatRoomDO::getId, appId)
                    .set(ChatRoomDO::getCurrentConversationId, conversationId)
                    .set(ChatRoomDO::getUpdateTime, now));
            log.info("App conversation created. appId={}, conversationId={}, seqNo={}",
                    appId, conversationId, nextSeq);
            return listConversations(room);
        }
        throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
    }

    /**
     * Switches the room's current conversation. Activating the already-current conversation is
     * an idempotent success. The default conversation is always addressable even when its row
     * has not been materialized yet; any other id must exist and belong to this room.
     */
    public List<AppConversationVO> activateConversation(ChatRoomDO room, String conversationId) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        String appId = room.getId();
        String target = conversationId == null ? null : conversationId.trim();
        if (!StringUtils.hasText(target)) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        if (target.equals(currentConversationId(room))) {
            return listConversations(room);
        }
        if (!target.equals(appId)) {
            AppConversationDO row = conversationMapper.selectById(target);
            if (row == null || !appId.equals(row.getRoomId())) {
                throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
            }
        }
        Date now = new Date();
        room.setCurrentConversationId(target);
        room.setUpdateTime(now);
        // Single-column update: never write the whole room row back (see createConversation).
        chatRoomMapper.update(null, Wrappers.<ChatRoomDO>lambdaUpdate()
                .eq(ChatRoomDO::getId, appId)
                .set(ChatRoomDO::getCurrentConversationId, target)
                .set(ChatRoomDO::getUpdateTime, now));
        log.info("App conversation activated. appId={}, conversationId={}", appId, target);
        return listConversations(room);
    }

    /**
     * Permanently deletes one non-default build conversation: its messages and conversation row
     * are physically removed, and if it was current the room pointer falls back to the default
     * conversation ({@code appId}). Attachment rows/files and Agent state are cleaned up by the
     * caller. Runs are kept (they are app-level history) and sequence numbers are never reused
     * while a run still references them.
     *
     * <p>The caller owns the ownership check, active-run guard and per-app lock.
     */
    @Transactional
    public void deleteConversation(ChatRoomDO room, String conversationId) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        String appId = room.getId();
        String target = conversationId == null ? null : conversationId.trim();
        if (!StringUtils.hasText(target)) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        if (target.equals(appId)) {
            // The default conversation is always present as the fallback container; deleting it
            // has no meaning because listing would synthesize it again.
            throw new ClientException(AppErrorCode.APP_CONVERSATION_DEFAULT_UNDELETABLE);
        }
        AppConversationDO row = conversationMapper.selectById(target);
        if (row == null || !appId.equals(row.getRoomId())) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        chatMessageMapper.delete(Wrappers.lambdaQuery(ChatMessageDO.class)
                .eq(ChatMessageDO::getRoomId, appId)
                .eq(ChatMessageDO::getConversationId, target));
        conversationMapper.deleteById(target);
        boolean wasCurrent = target.equals(currentConversationId(room));
        if (wasCurrent) {
            Date now = new Date();
            room.setCurrentConversationId(appId);
            room.setUpdateTime(now);
            // Single-column update: never write the whole room row back (see createConversation).
            chatRoomMapper.update(null, Wrappers.<ChatRoomDO>lambdaUpdate()
                    .eq(ChatRoomDO::getId, appId)
                    .set(ChatRoomDO::getCurrentConversationId, appId)
                    .set(ChatRoomDO::getUpdateTime, now));
        }
        log.info("App conversation deleted. appId={}, conversationId={}, wasCurrent={}",
                appId, target, wasCurrent);
    }

    /**
     * Materializes the default conversation row ({@code id = room.id}, {@code seqNo = 0}) when
     * it does not exist yet. Existing rows are left untouched (idempotent).
     */
    public void createDefaultConversation(ChatRoomDO room) {
        ensureDefaultConversationRow(room);
    }

    /**
     * Deletes every conversation row of the room. Used when the application is deleted or
     * when creation fails and has to be cleaned up.
     */
    public void deleteConversationsForRoom(String roomId) {
        if (!StringUtils.hasText(roomId)) {
            return;
        }
        conversationMapper.delete(Wrappers.lambdaQuery(AppConversationDO.class)
                .eq(AppConversationDO::getRoomId, roomId.trim()));
    }

    /**
     * All Agent session ids that may hold state for this application: always includes the
     * default session {@code room.id}, plus every conversation row and the current pointer
     * (so stale pointers are cleaned as well).
     */
    public List<String> listConversationIds(ChatRoomDO room) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            return List.of();
        }
        String appId = room.getId();
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        ids.add(appId);
        for (AppConversationDO row : loadConversationRows(appId)) {
            if (StringUtils.hasText(row.getId())) {
                ids.add(row.getId());
            }
        }
        if (StringUtils.hasText(room.getCurrentConversationId())) {
            ids.add(room.getCurrentConversationId().trim());
        }
        return new ArrayList<>(ids);
    }

    /**
     * Messages of the room's current conversation ordered by {@code createTime} ascending.
     * The default conversation additionally matches legacy rows whose {@code conversationId}
     * is absent; any other conversation matches its own id only.
     */
    public List<ChatMessageDO> listCurrentMessages(ChatRoomDO room) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            return List.of();
        }
        String appId = room.getId();
        String currentId = currentConversationId(room);
        if (!StringUtils.hasText(currentId)) {
            return List.of();
        }
        List<ChatMessageDO> messages = chatMessageMapper.selectList(Wrappers.lambdaQuery(ChatMessageDO.class)
                .eq(ChatMessageDO::getRoomId, appId)
                .orderByAsc(ChatMessageDO::getCreateTime));
        if (messages == null || messages.isEmpty()) {
            return List.of();
        }
        if (appId.equals(currentId)) {
            return messages.stream()
                    .filter(message -> !StringUtils.hasText(message.getConversationId())
                            || currentId.equals(message.getConversationId()))
                    .toList();
        }
        return messages.stream()
                .filter(message -> currentId.equals(message.getConversationId()))
                .toList();
    }

    // ------------------------------------------------------------------
    // Mounted Skill / MCP capabilities
    // ------------------------------------------------------------------

    /**
     * Reads the Skill / MCP mounts persisted on one conversation of the room. Unknown or foreign
     * conversations and unmaterialized default rows read as empty mounts (never an error here;
     * callers decide whether an unknown conversation is acceptable).
     */
    public MountedCapabilities readCapabilities(ChatRoomDO room, String conversationId) {
        if (room == null || !StringUtils.hasText(room.getId()) || !StringUtils.hasText(conversationId)) {
            return MountedCapabilities.empty();
        }
        String appId = room.getId();
        String target = conversationId.trim();
        AppConversationDO row = conversationMapper.selectById(target);
        if (row == null || !appId.equals(row.getRoomId())) {
            return MountedCapabilities.empty();
        }
        return new MountedCapabilities(parseIds(row.getSkillIds()), parseIds(row.getMcpConfigIds()));
    }

    /**
     * Replaces the Skill / MCP mounts of one conversation. The default conversation
     * ({@code id = appId}) is materialized first when missing; any other id must already exist
     * and belong to this room, otherwise {@code A020015}. Only the mount columns and
     * {@code update_time} are written (never a stale full-row write).
     *
     * <p>The caller owns capability validation and the active-run policy; this method neither
     * takes the per-app lock nor checks for an active run.
     */
    public void updateCapabilities(ChatRoomDO room, String conversationId,
                                   List<String> skillIds, List<String> mcpConfigIds) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        String appId = room.getId();
        String target = conversationId == null ? null : conversationId.trim();
        if (!StringUtils.hasText(target)) {
            throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
        }
        if (target.equals(appId)) {
            ensureDefaultConversationRow(room);
        } else {
            AppConversationDO row = conversationMapper.selectById(target);
            if (row == null || !appId.equals(row.getRoomId())) {
                throw new ClientException(AppErrorCode.APP_CONVERSATION_NOT_FOUND);
            }
        }
        AppConversationDO update = AppConversationDO.builder()
                .id(target)
                .skillIds(toJsonArray(AppCapabilityService.normalizeIds(skillIds)))
                .mcpConfigIds(toJsonArray(AppCapabilityService.normalizeIds(mcpConfigIds)))
                .updateTime(new Date())
                .build();
        conversationMapper.updateById(update);
    }

    // ------------------------------------------------------------------
    // Internal helpers
    // ------------------------------------------------------------------

    private void ensureDefaultConversationRow(ChatRoomDO room) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            return;
        }
        String appId = room.getId().trim();
        if (conversationMapper.selectById(appId) != null) {
            return;
        }
        Date now = new Date();
        AppConversationDO row = AppConversationDO.builder()
                .id(appId)
                .roomId(appId)
                .userId(room.getOwnerId())
                .seqNo(0)
                .createTime(room.getCreateTime() != null ? room.getCreateTime() : now)
                .updateTime(room.getUpdateTime() != null ? room.getUpdateTime() : now)
                .build();
        try {
            conversationMapper.insert(row);
        } catch (DuplicateKeyException ex) {
            log.debug("Default conversation row already exists. appId={}", appId);
        }
    }

    private List<AppConversationDO> loadConversationRows(String appId) {
        List<AppConversationDO> rows = conversationMapper.selectList(Wrappers.lambdaQuery(AppConversationDO.class)
                .eq(AppConversationDO::getRoomId, appId)
                .orderByAsc(AppConversationDO::getSeqNo));
        return rows == null ? List.of() : new ArrayList<>(rows);
    }

    /**
     * Highest {@code {appId}-c{n}} sequence number referenced by the room's run history, or 0
     * when there is none. Keeps new conversation ids monotonic after a conversation is deleted.
     */
    private int maxRunConversationSeq(String appId) {
        List<AppRunDO> runs = runMapper.selectList(Wrappers.lambdaQuery(AppRunDO.class)
                .eq(AppRunDO::getRoomId, appId)
                .select(AppRunDO::getConversationId));
        if (runs == null || runs.isEmpty()) {
            return 0;
        }
        String prefix = appId + "-c";
        int max = 0;
        for (AppRunDO run : runs) {
            String cid = run.getConversationId();
            if (cid == null || !cid.startsWith(prefix)) {
                continue;
            }
            String suffix = cid.substring(prefix.length());
            if (!StringUtils.hasText(suffix)) {
                continue;
            }
            try {
                max = Math.max(max, Integer.parseInt(suffix));
            } catch (NumberFormatException ignored) {
                // ignore malformed historical ids
            }
        }
        return max;
    }

    /**
     * Groups all messages of the room by conversation id (absent ids belong to the default
     * conversation {@code room.id}); order inside each group is {@code createTime} ascending.
     */
    private Map<String, List<ChatMessageDO>> loadMessagesByConversation(String appId) {
        List<ChatMessageDO> messages = chatMessageMapper.selectList(Wrappers.lambdaQuery(ChatMessageDO.class)
                .eq(ChatMessageDO::getRoomId, appId)
                .orderByAsc(ChatMessageDO::getCreateTime));
        Map<String, List<ChatMessageDO>> grouped = new LinkedHashMap<>();
        if (messages == null) {
            return grouped;
        }
        for (ChatMessageDO message : messages) {
            String key = StringUtils.hasText(message.getConversationId())
                    ? message.getConversationId()
                    : appId;
            grouped.computeIfAbsent(key, ignored -> new ArrayList<>()).add(message);
        }
        return grouped;
    }

    private List<String> parseIds(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            List<String> parsed = objectMapper.readValue(json, STRING_LIST_TYPE);
            if (parsed == null) {
                return List.of();
            }
            return AppCapabilityService.normalizeIds(parsed);
        } catch (Exception ex) {
            log.warn("Failed to parse conversation capability ids", ex);
            return List.of();
        }
    }

    private String toJsonArray(List<String> ids) {
        try {
            return objectMapper.writeValueAsString(ids == null ? List.of() : ids);
        } catch (Exception ex) {
            log.warn("Failed to serialize conversation capability ids", ex);
            return "[]";
        }
    }

    private String resolveTitle(List<ChatMessageDO> messages, int seqNo) {
        for (ChatMessageDO message : messages) {
            if (!AppConstants.SENDER_USER.equals(message.getSenderType())) {
                continue;
            }
            String normalized = normalizeTitle(message.getContent());
            if (normalized != null) {
                return normalized;
            }
        }
        return seqNo == 0 ? DEFAULT_CONVERSATION_TITLE : NEW_CONVERSATION_TITLE_PREFIX + seqNo;
    }

    private String normalizeTitle(String content) {
        if (content == null) {
            return null;
        }
        String collapsed = content.replaceAll("\\s+", " ").trim();
        if (!StringUtils.hasText(collapsed)) {
            return null;
        }
        // Truncate by Unicode code points so an emoji (surrogate pair) is never cut in half.
        if (collapsed.codePointCount(0, collapsed.length()) <= MAX_TITLE_CHARS) {
            return collapsed;
        }
        int endIndex = collapsed.offsetByCodePoints(0, MAX_TITLE_CHARS);
        return collapsed.substring(0, endIndex) + "…";
    }

    /** Skill / MCP ids currently mounted on a conversation; both lists are never null. */
    public record MountedCapabilities(List<String> skillIds, List<String> mcpConfigIds) {

        public MountedCapabilities {
            skillIds = skillIds == null ? List.of() : List.copyOf(skillIds);
            mcpConfigIds = mcpConfigIds == null ? List.of() : List.copyOf(mcpConfigIds);
        }

        public static MountedCapabilities empty() {
            return new MountedCapabilities(List.of(), List.of());
        }
    }
}
