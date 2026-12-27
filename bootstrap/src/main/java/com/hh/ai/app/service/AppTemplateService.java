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
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.controller.vo.AppTemplateVO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppTemplateMapper;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Date;
import java.util.List;
import java.util.stream.Stream;

/**
 * User-saved application templates.
 *
 * <p>A template is an immutable copy of an application's active version snapshot plus a
 * homepage screenshot used as the template card background. Snapshots live under
 * {@code {snapshot-root}/_templates/{userId}/{templateId}.tar.gz}; thumbnails live outside
 * the application roots under {@code {workspace}/_app_templates/{userId}/{templateId}/}.
 * Creating a new application from a template restores the template snapshot into the new
 * application's project root, so the new app starts from the template's source code rather
 * than the built-in starter.
 */
@Slf4j
@Service
public class AppTemplateService {

    private static final int MAX_NAME_CHARS = 60;
    private static final String TEMPLATE_SNAPSHOT_DIR = "_templates";
    private static final String TEMPLATE_ROOT_DIR = "_app_templates";
    private static final String THUMBNAIL_FILE = "thumbnail.png";
    private static final String SCREENSHOT_PREFIX = "screenshot-desktop-";

    private final AppTemplateMapper templateMapper;
    private final AppRunMapper runMapper;
    private final AppVersionService versionService;
    private final AppPreviewService previewService;
    private final AppSnapshotSupport snapshotSupport;
    private final AppLockRegistry lockRegistry;
    private final WorkspaceProperties workspaceProperties;

    public AppTemplateService(AppTemplateMapper templateMapper,
                              AppRunMapper runMapper,
                              AppVersionService versionService,
                              AppPreviewService previewService,
                              AppSnapshotSupport snapshotSupport,
                              AppLockRegistry lockRegistry,
                              WorkspaceProperties workspaceProperties) {
        this.templateMapper = templateMapper;
        this.runMapper = runMapper;
        this.versionService = versionService;
        this.previewService = previewService;
        this.snapshotSupport = snapshotSupport;
        this.lockRegistry = lockRegistry;
        this.workspaceProperties = workspaceProperties;
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    public List<AppTemplateVO> listTemplates() {
        String userId = currentUserId();
        List<AppTemplateDO> templates = templateMapper.selectList(Wrappers.lambdaQuery(AppTemplateDO.class)
                .eq(AppTemplateDO::getUserId, userId)
                .orderByDesc(AppTemplateDO::getCreateTime));
        return templates.stream().map(this::toVO).toList();
    }

    public AppTemplateDO requireOwnedTemplate(String templateId) {
        if (!StringUtils.hasText(templateId)) {
            throw new ClientException(AppErrorCode.APP_INVALID_REQUEST);
        }
        String userId = currentUserId();
        AppTemplateDO template = templateMapper.selectOne(Wrappers.lambdaQuery(AppTemplateDO.class)
                .eq(AppTemplateDO::getId, templateId.trim())
                .eq(AppTemplateDO::getUserId, userId));
        if (template == null) {
            throw new ClientException(AppErrorCode.APP_TEMPLATE_NOT_FOUND);
        }
        return template;
    }

    /**
     * Current user's view of a template (experience page header metadata).
     *
     * @param templateId template id from {@code t_app_template.id}
     * @return template VO
     * @throws ClientException {@code A020008} when the id is blank, {@code A020011} when the
     *                         template does not exist or is not owned by the current user
     */
    public AppTemplateVO getTemplate(String templateId) {
        return toVO(requireOwnedTemplate(templateId));
    }

    /**
     * Owner-agnostic template lookup by primary key, used only by preview reconciliation/orphan
     * checks (never exposed to user requests).
     *
     * @param templateId template id
     * @return template row, or {@code null} when blank or not found
     */
    public AppTemplateDO findTemplate(String templateId) {
        if (!StringUtils.hasText(templateId)) {
            return null;
        }
        return templateMapper.selectById(templateId.trim());
    }

    public Path thumbnailPathForCurrentUser(String templateId) {
        AppTemplateDO template = requireOwnedTemplate(templateId);
        Path thumbnail = resolveThumbnail(template);
        if (thumbnail == null || !Files.isRegularFile(thumbnail)) {
            throw new ClientException("应用模板缩略图不存在", AppErrorCode.APP_TEMPLATE_NOT_FOUND);
        }
        return thumbnail;
    }

    public AppTemplateVO toVO(AppTemplateDO template) {
        Path thumbnail = resolveThumbnail(template);
        boolean hasThumbnail = thumbnail != null && Files.isRegularFile(thumbnail);
        return AppTemplateVO.builder()
                .id(template.getId())
                .name(template.getName())
                .sourceAppId(template.getSourceAppId())
                .sourceAppName(template.getSourceAppName())
                .sourceVersionId(template.getSourceVersionId())
                .sourceVersionNo(template.getSourceVersionNo())
                .fileCount(template.getFileCount())
                .sizeBytes(template.getSizeBytes())
                .hasThumbnail(hasThumbnail)
                .createTime(template.getCreateTime())
                .updateTime(template.getUpdateTime())
                .build();
    }

    // ------------------------------------------------------------------
    // Create from an application's active version
    // ------------------------------------------------------------------

    /**
     * Saves the source application's active version snapshot as a new template and captures
     * its homepage as the template card thumbnail. The screenshot failure is non-fatal: the
     * template is still created and the UI falls back to a gradient cover.
     */
    public AppTemplateVO createFromApp(ChatRoomDO room, String requestedName) {
        String userId = room.getOwnerId();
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
            AppVersionDO active = versionService.activeVersion(room);
            if (active == null) {
                throw new ClientException(AppErrorCode.APP_TEMPLATE_SOURCE_EMPTY);
            }
            Path sourceSnapshot = versionService.resolveSnapshot(active);
            if (!Files.isRegularFile(sourceSnapshot)) {
                throw new ServiceException("版本快照文件不存在，无法添加到应用模板",
                        AppErrorCode.APP_SNAPSHOT_FAILED);
            }
            String name = resolveTemplateName(requestedName, room.getTitle());
            String templateId = IdWorker.getIdStr();
            Path targetSnapshot = templateSnapshotFile(userId, templateId);
            try {
                Files.createDirectories(targetSnapshot.getParent());
                Files.copy(sourceSnapshot, targetSnapshot, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                deleteQuietly(targetSnapshot);
                throw new ServiceException("保存应用模板快照失败", ex, AppErrorCode.APP_SNAPSHOT_FAILED);
            }
            String thumbnailPath = captureThumbnail(room, userId, templateId);
            Date now = new Date();
            AppTemplateDO template = AppTemplateDO.builder()
                    .id(templateId)
                    .userId(userId)
                    .name(name)
                    .sourceAppId(room.getId())
                    .sourceAppName(AppSanitizer.oneLine(room.getTitle(), 60))
                    .sourceVersionId(active.getId())
                    .sourceVersionNo(active.getVersionNo())
                    .snapshotPath(relativeSnapshotPath(userId, templateId))
                    .treeHash(active.getTreeHash())
                    .fileCount(active.getFileCount() == null ? 0 : active.getFileCount())
                    .sizeBytes(active.getSizeBytes() == null ? 0L : active.getSizeBytes())
                    .thumbnailPath(thumbnailPath)
                    .createTime(now)
                    .updateTime(now)
                    .build();
            try {
                templateMapper.insert(template);
            } catch (RuntimeException ex) {
                cleanupTemplateFiles(template);
                throw new ServiceException("保存应用模板失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                        ex, AppErrorCode.APP_INTERNAL_ERROR);
            }
            log.info("App template created. templateId={}, userId={}, sourceAppId={}, versionNo={}, hasThumbnail={}",
                    templateId, userId, room.getId(), active.getVersionNo(), thumbnailPath != null);
            return toVO(template);
        } finally {
            lockRegistry.unlock(room.getId());
        }
    }

    // ------------------------------------------------------------------
    // Reuse a template as a new application's starting project
    // ------------------------------------------------------------------

    /**
     * Restores the template snapshot into a new (non-existent or empty) application root and
     * verifies its tree hash.
     */
    public void restoreTemplateToAppRoot(AppTemplateDO template, Path appRoot) {
        Path snapshot = resolveSnapshot(template);
        if (!Files.isRegularFile(snapshot)) {
            throw new ServiceException("应用模板快照文件不存在", AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        try {
            snapshotSupport.restoreSnapshot(snapshot, template.getTreeHash(), appRoot);
        } catch (RuntimeException ex) {
            throw new ServiceException("应用模板工程恢复失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
    }

    // ------------------------------------------------------------------
    // Paths / helpers
    // ------------------------------------------------------------------

    public Path templateRoot() {
        return workspaceProperties.basePath().resolve(TEMPLATE_ROOT_DIR).normalize();
    }

    public Path templateSnapshotFile(String userId, String templateId) {
        return versionService.snapshotRoot()
                .resolve(TEMPLATE_SNAPSHOT_DIR)
                .resolve(safeSegment(userId))
                .resolve(safeSegment(templateId) + ".tar.gz")
                .normalize();
    }

    public Path resolveSnapshot(AppTemplateDO template) {
        Path root = versionService.snapshotRoot();
        Path resolved = root.resolve(template.getSnapshotPath()).normalize();
        if (!resolved.startsWith(root)) {
            throw new ServiceException("应用模板快照路径非法", AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        return resolved;
    }

    public Path resolveThumbnail(AppTemplateDO template) {
        if (template == null || !StringUtils.hasText(template.getThumbnailPath())) {
            return null;
        }
        Path root = templateRoot();
        Path resolved = root.resolve(template.getThumbnailPath()).normalize();
        if (!resolved.startsWith(root)) {
            return null;
        }
        return resolved;
    }

    private String relativeSnapshotPath(String userId, String templateId) {
        return TEMPLATE_SNAPSHOT_DIR + "/" + safeSegment(userId) + "/" + safeSegment(templateId) + ".tar.gz";
    }

    private String captureThumbnail(ChatRoomDO room, String userId, String templateId) {
        String relativePath = safeSegment(userId) + "/" + safeSegment(templateId) + "/" + THUMBNAIL_FILE;
        Path target = templateRoot().resolve(relativePath).normalize();
        try {
            // Make sure the preview shows the active version content, not dirty failed-run files.
            versionService.ensureActiveFiles(room);
        } catch (RuntimeException ex) {
            log.warn("Unable to sync app files before template screenshot. appId={}", room.getId(), ex);
        }
        String artifactRelative = null;
        try {
            artifactRelative = previewService.screenshot(room.getId(), userId, "desktop");
        } catch (RuntimeException ex) {
            log.warn("Template homepage screenshot failed, trying the latest existing screenshot. appId={}",
                    room.getId(), ex);
            artifactRelative = latestDesktopScreenshot(room, userId);
        }
        if (!StringUtils.hasText(artifactRelative)) {
            return null;
        }
        Path roomDir = previewService.roomDir(userId, room.getId()).toAbsolutePath().normalize();
        Path source = roomDir.resolve(artifactRelative).normalize();
        if (!source.startsWith(roomDir) || !Files.isRegularFile(source)) {
            return null;
        }
        try {
            Files.createDirectories(target.getParent());
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            return relativePath;
        } catch (IOException ex) {
            log.warn("Failed to store template thumbnail. appId={}, target={}", room.getId(), target, ex);
            return null;
        }
    }

    private String latestDesktopScreenshot(ChatRoomDO room, String userId) {
        Path artifacts = previewService.artifactsDir(userId, room.getId());
        if (!Files.isDirectory(artifacts)) {
            return null;
        }
        try (Stream<Path> files = Files.list(artifacts)) {
            return files
                    .filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.startsWith(SCREENSHOT_PREFIX) && name.endsWith(".png");
                    })
                    .max((left, right) -> left.getFileName().toString().compareTo(right.getFileName().toString()))
                    .map(path -> "artifacts/" + path.getFileName())
                    .orElse(null);
        } catch (IOException ex) {
            return null;
        }
    }

    private void cleanupTemplateFiles(AppTemplateDO template) {
        deleteQuietly(resolveSnapshot(template));
        Path thumbnail = resolveThumbnail(template);
        if (thumbnail != null) {
            deleteQuietly(thumbnail);
        }
    }

    private void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            log.warn("Failed to delete template file. path={}", file, ex);
        }
    }

    private String resolveTemplateName(String requested, String appName) {
        String raw = StringUtils.hasText(requested) ? requested : appName;
        if (!StringUtils.hasText(raw)) {
            raw = "未命名应用模板";
        }
        String name = AppSanitizer.oneLine(raw, MAX_NAME_CHARS);
        return StringUtils.hasText(name) ? name : "未命名应用模板";
    }

    private String safeSegment(String value) {
        if (!StringUtils.hasText(value)) {
            return "unknown";
        }
        String cleaned = value.trim().replaceAll("[^A-Za-z0-9_.-]", "_");
        if (cleaned.equals(".") || cleaned.equals("..")) {
            return "unknown";
        }
        return cleaned;
    }

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }
}
