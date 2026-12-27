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
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.controller.vo.AppAttachmentVO;
import com.hh.ai.app.dao.entity.AppAttachmentDO;
import com.hh.ai.app.dao.mapper.AppAttachmentMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.model.AttachmentPayload;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Uploaded image attachments of APP rooms.
 *
 * <p>Files are stored under {@code {workspace}/{userId}/{appId}/attachments/{attachmentId}.{ext}},
 * deliberately outside {@code output}: they never enter version snapshots, the file tree or
 * template saving. Only real image formats are accepted, identified by file magic bytes (never
 * the client Content-Type or extension), max 5MB per image and max 4 images per run.
 *
 * <p>Every lookup is scoped to the owning app room, so an attachment id from another app or
 * user behaves exactly like a missing one (no content leak).
 */
@Slf4j
@Service
public class AppAttachmentService {

    public static final int MAX_ATTACHMENTS_PER_RUN = AppConstants.MAX_ATTACHMENTS_PER_RUN;
    public static final long MAX_ATTACHMENT_BYTES = AppConstants.MAX_ATTACHMENT_BYTES;

    private static final String ATTACHMENTS_DIR = "attachments";
    private static final int MAX_FILE_NAME_CODE_POINTS = 120;
    private static final String FORMAT_ERROR = "仅支持 PNG、JPEG、WebP、GIF 格式的图片。";
    private static final String SIZE_ERROR = "单张图片不能超过 5MB。";
    private static final String EMPTY_ERROR = "图片文件不能为空。";
    private static final String COUNT_ERROR = "每次最多添加 4 张图片";
    private static final String RUN_MISSING_ERROR = "用户上传的图片不存在或已失效";

    private final AppAttachmentMapper attachmentMapper;
    private final WorkspaceProperties workspaceProperties;
    private final AppConversationService conversationService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AppAttachmentService(AppAttachmentMapper attachmentMapper,
                                WorkspaceProperties workspaceProperties,
                                AppConversationService conversationService) {
        this.attachmentMapper = attachmentMapper;
        this.workspaceProperties = workspaceProperties;
        this.conversationService = conversationService;
    }

    /**
     * Validates and stores one uploaded image: magic-byte format sniffing, 5MB size cap, file
     * write under the app's private attachments directory, then the row insert. A failed insert
     * removes the already-written file so no orphan bytes remain.
     */
    public AppAttachmentVO upload(ChatRoomDO room, String originalFileName, byte[] content) {
        if (room == null || !StringUtils.hasText(room.getId())) {
            throw new ClientException(AppErrorCode.APP_NOT_FOUND);
        }
        if (content == null || content.length == 0) {
            throw new ClientException(EMPTY_ERROR, AppErrorCode.APP_INVALID_REQUEST);
        }
        ImageType type = ImageType.detect(content);
        if (type == null) {
            throw new ClientException(FORMAT_ERROR, AppErrorCode.APP_INVALID_REQUEST);
        }
        if (content.length > MAX_ATTACHMENT_BYTES) {
            throw new ClientException(SIZE_ERROR, AppErrorCode.APP_INVALID_REQUEST);
        }
        String id = IdWorker.getIdStr();
        String storageName = id + "." + type.extension();
        String fileName = sanitizeFileName(originalFileName, type.extension());
        Path dir = attachmentsDir(room);
        Path target = dir.resolve(storageName).normalize();
        if (!target.startsWith(dir)) {
            throw new ServiceException("附件存储路径非法", AppErrorCode.APP_INTERNAL_ERROR);
        }
        try {
            Files.createDirectories(dir);
            Files.write(target, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (IOException ex) {
            log.warn("Failed to store app attachment file. appId={}, attachmentId={}", room.getId(), id, ex);
            throw new ServiceException("图片保存失败，请稍后重试", ex, AppErrorCode.APP_INTERNAL_ERROR);
        }
        Date now = new Date();
        AppAttachmentDO row = AppAttachmentDO.builder()
                .id(id)
                .roomId(room.getId())
                .userId(room.getOwnerId())
                .conversationId(conversationService.currentConversationId(room))
                .fileName(fileName)
                .mimeType(type.mimeType())
                .sizeBytes((long) content.length)
                .storageName(storageName)
                .createTime(now)
                .build();
        try {
            attachmentMapper.insert(row);
        } catch (RuntimeException ex) {
            deleteFileQuietly(target);
            throw ex;
        }
        log.info("App attachment uploaded. appId={}, attachmentId={}, mimeType={}, sizeBytes={}",
                room.getId(), id, type.mimeType(), content.length);
        return toVO(row);
    }

    /**
     * Reads one attachment of the owned app. Missing, foreign or file-less attachments all fail
     * with {@code A020018} without exposing whether a foreign id exists.
     */
    public AttachmentContent read(ChatRoomDO room, String attachmentId) {
        AppAttachmentDO row = findOwned(room, attachmentId);
        if (row == null) {
            throw new ClientException(AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
        }
        Path file = attachmentFile(room, row.getStorageName());
        if (file == null || !Files.isRegularFile(file)) {
            throw new ClientException(AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            return new AttachmentContent(row.getId(), row.getFileName(), row.getMimeType(), bytes);
        } catch (IOException ex) {
            log.warn("Failed to read app attachment file. appId={}, attachmentId={}", room.getId(), row.getId(), ex);
            throw new ClientException(AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
        }
    }

    /**
     * Deletes one attachment row and its file. Idempotent: unknown or foreign ids are ignored
     * so callers cannot distinguish "already gone" from "not yours".
     */
    public void delete(ChatRoomDO room, String attachmentId) {
        AppAttachmentDO row = findOwned(room, attachmentId);
        if (row == null) {
            return;
        }
        attachmentMapper.deleteById(row.getId());
        Path file = attachmentFile(room, row.getStorageName());
        if (file != null) {
            deleteFileQuietly(file);
        }
        log.info("App attachment deleted. appId={}, attachmentId={}", room.getId(), row.getId());
    }

    /**
     * Deletes every attachment row and stored file uploaded in one conversation. Best-effort:
     * failures are logged and never block conversation deletion. Used when a build conversation
     * is permanently deleted.
     */
    public void deleteByConversation(ChatRoomDO room, String conversationId) {
        if (room == null || !StringUtils.hasText(room.getId()) || !StringUtils.hasText(conversationId)) {
            return;
        }
        String appId = room.getId();
        String target = conversationId.trim();
        List<AppAttachmentDO> rows;
        try {
            rows = attachmentMapper.selectList(Wrappers.lambdaQuery(AppAttachmentDO.class)
                    .eq(AppAttachmentDO::getRoomId, appId)
                    .eq(AppAttachmentDO::getConversationId, target));
        } catch (RuntimeException ex) {
            log.warn("Failed to list conversation attachments for deletion. appId={}, conversationId={}",
                    appId, target, ex);
            return;
        }
        if (rows == null || rows.isEmpty()) {
            return;
        }
        for (AppAttachmentDO row : rows) {
            try {
                attachmentMapper.deleteById(row.getId());
            } catch (RuntimeException ex) {
                log.warn("Failed to delete conversation attachment row. appId={}, attachmentId={}",
                        appId, row.getId(), ex);
            }
            try {
                Path file = attachmentFile(room, row.getStorageName());
                if (file != null) {
                    deleteFileQuietly(file);
                }
            } catch (RuntimeException ex) {
                log.warn("Failed to delete conversation attachment file. appId={}, attachmentId={}",
                        appId, row.getId(), ex);
            }
        }
    }

    /**
     * Validates the attachment ids submitted with a run: count (max 4) and ownership of every
     * id, returning snapshots in request order. Does not touch the image bytes.
     */
    public List<AppAttachmentVO> resolveForRun(ChatRoomDO room, List<String> attachmentIds) {
        List<String> ids = AppCapabilityService.normalizeIds(attachmentIds);
        if (ids.size() > MAX_ATTACHMENTS_PER_RUN) {
            throw new ClientException(COUNT_ERROR, AppErrorCode.APP_INVALID_REQUEST);
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        List<AppAttachmentVO> result = new ArrayList<>(ids.size());
        for (String id : ids) {
            AppAttachmentDO row = findOwned(room, id);
            if (row == null) {
                throw new ClientException(AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
            }
            result.add(toVO(row));
        }
        return result;
    }

    /**
     * Re-reads attachment rows and files right before a run executes. Any missing row or file
     * rejects the run ({@code A020018}) instead of silently dropping an image the user selected.
     */
    public List<AttachmentPayload> loadPayloadsForRun(ChatRoomDO room, List<AppAttachmentVO> snapshots) {
        if (snapshots == null || snapshots.isEmpty()) {
            return List.of();
        }
        List<AttachmentPayload> payloads = new ArrayList<>(snapshots.size());
        for (AppAttachmentVO snapshot : snapshots) {
            AppAttachmentDO row = snapshot == null ? null : findOwned(room, snapshot.getId());
            if (row == null) {
                throw new ClientException(RUN_MISSING_ERROR, AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
            }
            Path file = attachmentFile(room, row.getStorageName());
            if (file == null || !Files.isRegularFile(file)) {
                throw new ClientException(RUN_MISSING_ERROR, AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
            }
            try {
                payloads.add(new AttachmentPayload(row.getFileName(), row.getMimeType(), Files.readAllBytes(file)));
            } catch (IOException ex) {
                log.warn("Failed to load app attachment for run. appId={}, attachmentId={}",
                        room.getId(), row.getId(), ex);
                throw new ClientException(RUN_MISSING_ERROR, AppErrorCode.APP_ATTACHMENT_UNAVAILABLE);
            }
        }
        return payloads;
    }

    /** Serializes attachment snapshots for run/message persistence. Empty list -> null. */
    public String toJson(List<AppAttachmentVO> attachments) {
        if (attachments == null || attachments.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(attachments);
        } catch (Exception ex) {
            log.warn("Failed to serialize app attachment snapshots", ex);
            return null;
        }
    }

    /** Parses persisted attachment snapshots; blank or unreadable JSON yields an empty list. */
    public List<AppAttachmentVO> parseSnapshots(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            List<AppAttachmentVO> parsed = objectMapper.readValue(json, new TypeReference<List<AppAttachmentVO>>() {
            });
            return parsed == null ? List.of() : parsed;
        } catch (Exception ex) {
            log.warn("Failed to parse app attachment snapshots", ex);
            return List.of();
        }
    }

    /** Absolute attachments directory of the room ({@code .../{appId}/attachments}). */
    public Path attachmentsDir(ChatRoomDO room) {
        Path base = workspaceProperties.basePath();
        Path dir = workspaceProperties.roomPath(room.getOwnerId(), room.getId())
                .resolve(ATTACHMENTS_DIR).normalize();
        if (!dir.startsWith(base)) {
            throw new ServiceException("附件存储目录非法", AppErrorCode.APP_INTERNAL_ERROR);
        }
        return dir;
    }

    /**
     * Resolves one attachment inside its app's directory, or null when the storage name is
     * blank / escapes the attachments directory.
     */
    private Path attachmentFile(ChatRoomDO room, String storageName) {
        if (room == null || !StringUtils.hasText(storageName)) {
            return null;
        }
        Path dir = attachmentsDir(room);
        Path file = dir.resolve(storageName.trim()).normalize();
        if (!file.startsWith(dir) || file.equals(dir)) {
            return null;
        }
        return file;
    }

    private AppAttachmentDO findOwned(ChatRoomDO room, String attachmentId) {
        if (room == null || !StringUtils.hasText(room.getId()) || !StringUtils.hasText(attachmentId)) {
            return null;
        }
        AppAttachmentDO row = attachmentMapper.selectById(attachmentId.trim());
        if (row == null
                || !room.getId().equals(row.getRoomId())
                || !room.getOwnerId().equals(row.getUserId())) {
            return null;
        }
        return row;
    }

    private AppAttachmentVO toVO(AppAttachmentDO row) {
        return AppAttachmentVO.builder()
                .id(row.getId())
                .fileName(row.getFileName())
                .mimeType(row.getMimeType())
                .sizeBytes(row.getSizeBytes() == null ? 0L : row.getSizeBytes())
                .build();
    }

    private void deleteFileQuietly(Path file) {
        try {
            if (file != null) {
                Files.deleteIfExists(file);
            }
        } catch (IOException ex) {
            log.warn("Failed to delete app attachment file. path={}", file, ex);
        }
    }

    /**
     * Keeps only the base name of a client-supplied file name, strips control characters and
     * bounds its length by code points. Blank names fall back to {@code image.{ext}}.
     */
    static String sanitizeFileName(String originalFileName, String extension) {
        String name = originalFileName == null ? "" : originalFileName;
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("\\p{Cntrl}", "").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = "image." + extension;
        }
        if (name.codePointCount(0, name.length()) > MAX_FILE_NAME_CODE_POINTS) {
            name = name.substring(0, name.offsetByCodePoints(0, MAX_FILE_NAME_CODE_POINTS));
        }
        return name;
    }

    /** Stored bytes plus metadata of one attachment. */
    public record AttachmentContent(String id, String fileName, String mimeType, byte[] bytes) {
    }

    /** Accepted image formats, identified purely from the leading file magic bytes. */
    public enum ImageType {

        PNG("image/png", "png"),
        JPEG("image/jpeg", "jpg"),
        WEBP("image/webp", "webp"),
        GIF("image/gif", "gif");

        private final String mimeType;
        private final String extension;

        ImageType(String mimeType, String extension) {
            this.mimeType = mimeType;
            this.extension = extension;
        }

        public String mimeType() {
            return mimeType;
        }

        public String extension() {
            return extension;
        }

        /** Detects the real image format from magic bytes; returns null for anything else. */
        public static ImageType detect(byte[] content) {
            if (content == null || content.length < 4) {
                return null;
            }
            if (startsWith(content, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
                return PNG;
            }
            if (startsWith(content, 0xFF, 0xD8, 0xFF)) {
                return JPEG;
            }
            if (content.length >= 6
                    && content[0] == 'G' && content[1] == 'I' && content[2] == 'F'
                    && content[3] == '8' && (content[4] == '7' || content[4] == '9')
                    && content[5] == 'a') {
                return GIF;
            }
            if (content.length >= 12
                    && content[0] == 'R' && content[1] == 'I' && content[2] == 'F' && content[3] == 'F'
                    && content[8] == 'W' && content[9] == 'E' && content[10] == 'B' && content[11] == 'P') {
                return WEBP;
            }
            return null;
        }

        private static boolean startsWith(byte[] content, int... prefix) {
            if (content.length < prefix.length) {
                return false;
            }
            for (int i = 0; i < prefix.length; i++) {
                if ((content[i] & 0xFF) != prefix[i]) {
                    return false;
                }
            }
            return true;
        }
    }
}
