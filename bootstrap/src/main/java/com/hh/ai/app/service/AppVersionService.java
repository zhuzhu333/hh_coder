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
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppVersionVO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.support.SnapshotResult;
import com.hh.ai.app.support.TreeStats;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Immutable application source versions: snapshot creation, hash verification, restoration
 * and version switching.
 *
 * <p>Snapshots live outside the application root under a dedicated snapshot directory
 * ({@code {snapshot-dir}/{userId}/{appId}/v{n}.tar.gz}); the snapshot root defaults to
 * {@code {hh.workspace.base-dir}/_app_versions}. Restores are staged in a sibling directory
 * and swapped into place only after the tree hash matches, so a failed restore or switch
 * never leaves a half-written application root.
 */
@Slf4j
@Service
public class AppVersionService {

    private static final int SUMMARY_MAX_CHARS = 500;

    private final AppVersionMapper versionMapper;
    private final ChatRoomMapper chatRoomMapper;
    private final AppSnapshotSupport snapshotSupport;
    private final AppPreviewService previewService;
    private final WorkspaceProperties workspaceProperties;
    private final AppProperties properties;

    public AppVersionService(AppVersionMapper versionMapper,
                             ChatRoomMapper chatRoomMapper,
                             AppSnapshotSupport snapshotSupport,
                             AppPreviewService previewService,
                             WorkspaceProperties workspaceProperties,
                             AppProperties properties) {
        this.versionMapper = versionMapper;
        this.chatRoomMapper = chatRoomMapper;
        this.snapshotSupport = snapshotSupport;
        this.previewService = previewService;
        this.workspaceProperties = workspaceProperties;
        this.properties = properties;
    }

    // ------------------------------------------------------------------
    // Snapshot storage locations
    // ------------------------------------------------------------------

    public Path snapshotRoot() {
        String configured = properties.getSnapshotDir();
        if (StringUtils.hasText(configured)) {
            return Paths.get(configured.trim()).toAbsolutePath().normalize();
        }
        return workspaceProperties.basePath().resolve("_app_versions").normalize();
    }

    public Path snapshotFile(String userId, String roomId, int versionNo) {
        return snapshotRoot()
                .resolve(safeSegment(userId))
                .resolve(safeSegment(roomId))
                .resolve("v" + versionNo + ".tar.gz")
                .normalize();
    }

    public Path resolveSnapshot(AppVersionDO version) {
        Path root = snapshotRoot();
        Path resolved = root.resolve(version.getSnapshotPath()).normalize();
        if (!resolved.startsWith(root)) {
            throw new ServiceException("版本快照路径非法", AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        return resolved;
    }

    // ------------------------------------------------------------------
    // Failed-work drafts (invisible recovery snapshots; never versions)
    // ------------------------------------------------------------------

    /**
     * Draft snapshot path: {@code {snapshotRoot}/{userId}/{appId}/drafts/{runId}.tar.gz}.
     * Drafts share the app snapshot root (so deleting the app cleans them up) but are not
     * listed as versions and never affect the active version.
     */
    public Path draftSnapshotFile(String userId, String appId, String draftRunId) {
        return snapshotRoot()
                .resolve(safeSegment(userId))
                .resolve(safeSegment(appId))
                .resolve("drafts")
                .resolve(safeSegment(draftRunId) + ".tar.gz")
                .normalize();
    }

    /**
     * Saves the current application root as a draft before a failed/cancelled/timed-out run is
     * rolled back to its baseline. Best-effort cleanup removes drafts beyond the keep count or
     * older than {@code hh.app.draft-ttl}.
     */
    public boolean saveDraftSnapshot(ChatRoomDO room, String runId) {
        if (!properties.isDraftSnapshotEnabled() || !StringUtils.hasText(runId)) {
            return false;
        }
        Path appRoot = previewService.appRoot(room.getOwnerId(), room.getId());
        if (!Files.isDirectory(appRoot)) {
            return false;
        }
        Path file = draftSnapshotFile(room.getOwnerId(), room.getId(), runId);
        snapshotSupport.createSnapshot(appRoot, file);
        cleanupDrafts(room);
        log.info("Failed-work draft saved. appId={}, runId={}", room.getId(), runId);
        return true;
    }

    /** True when a draft snapshot exists for the given run of this application. */
    public boolean draftExists(ChatRoomDO room, String draftRunId) {
        if (room == null || !StringUtils.hasText(draftRunId)) {
            return false;
        }
        return draftExists(room.getOwnerId(), room.getId(), draftRunId);
    }

    public boolean draftExists(String userId, String appId, String draftRunId) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(appId) || !StringUtils.hasText(draftRunId)) {
            return false;
        }
        return Files.isRegularFile(draftSnapshotFile(userId, appId, draftRunId));
    }

    /**
     * Replaces the application root with a previously saved draft snapshot (used when a new
     * run explicitly resumes failed work). The active version is not changed; on failure the
     * run coordinator still restores the base version.
     */
    public boolean restoreDraftToAppRoot(ChatRoomDO room, String draftRunId) {
        Path draft = draftSnapshotFile(room.getOwnerId(), room.getId(), draftRunId);
        if (!Files.isRegularFile(draft)) {
            return false;
        }
        Path roomDir = previewService.roomDir(room.getOwnerId(), room.getId());
        Path appRoot = previewService.appRoot(room.getOwnerId(), room.getId());
        String token = UUID.randomUUID().toString().replace("-", "");
        Path staging = roomDir.resolve("_draft_restore_" + token);
        Path old = roomDir.resolve("_draft_old_" + token);
        try {
            Files.createDirectories(roomDir);
            snapshotSupport.restoreSnapshot(draft, null, staging);
            previewService.stopForAppRootReplace(room.getId());
            boolean hadOld = Files.exists(appRoot);
            if (hadOld) {
                moveDirectory(appRoot, old);
            }
            try {
                moveDirectory(staging, appRoot);
            } catch (RuntimeException moveFailure) {
                if (hadOld && Files.exists(old) && !Files.exists(appRoot)) {
                    try {
                        moveDirectory(old, appRoot);
                    } catch (RuntimeException rollbackFailure) {
                        log.error("Failed to roll back app root after draft restore failure. appId={}",
                                room.getId(), rollbackFailure);
                    }
                }
                throw moveFailure;
            }
            deleteDirectoryIfExists(old);
            log.info("App root restored from failed-work draft. appId={}, draftRunId={}", room.getId(), draftRunId);
            return true;
        } catch (IOException ex) {
            throw new ServiceException("恢复失败草稿失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        } catch (ServiceException ex) {
            cleanupQuietly(staging);
            throw ex;
        } catch (RuntimeException ex) {
            cleanupQuietly(staging);
            throw new ServiceException("恢复失败草稿失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
    }

    /** Draft run ids for this app, newest first (diagnostics/tests). */
    public List<String> listDraftRunIds(ChatRoomDO room) {
        List<Path> files = draftFiles(room);
        List<String> ids = new ArrayList<>();
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (name.endsWith(".tar.gz")) {
                ids.add(name.substring(0, name.length() - ".tar.gz".length()));
            }
        }
        return ids;
    }

    private List<Path> draftFiles(ChatRoomDO room) {
        Path dir = snapshotRoot()
                .resolve(safeSegment(room.getOwnerId()))
                .resolve(safeSegment(room.getId()))
                .resolve("drafts");
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".tar.gz"))
                    .sorted(Comparator.comparingLong((Path path) -> {
                        try {
                            return Files.getLastModifiedTime(path).toMillis();
                        } catch (IOException ex) {
                            return 0L;
                        }
                    }).reversed())
                    .toList();
        } catch (IOException ex) {
            log.warn("Failed to list failed-work drafts. appId={}", room.getId(), ex);
            return List.of();
        }
    }

    private void cleanupDrafts(ChatRoomDO room) {
        List<Path> files = draftFiles(room);
        int keep = Math.max(1, properties.getDraftKeepCount());
        long cutoff = System.currentTimeMillis() - Math.max(1L, properties.getDraftTtl().toMillis());
        for (int i = 0; i < files.size(); i++) {
            Path file = files.get(i);
            try {
                boolean tooOld = Files.getLastModifiedTime(file).toMillis() < cutoff;
                if (i >= keep || tooOld) {
                    Files.deleteIfExists(file);
                }
            } catch (IOException ex) {
                log.warn("Failed to delete old draft snapshot. appId={}", room.getId(), ex);
            }
        }
    }

    /**
     * Deletes all version snapshots owned by an application (its {@code v{n}.tar.gz} directory).
     * Saved application templates live in a separate {@code _templates} directory and are
     * intentionally never touched here.
     */
    public void deleteAppSnapshots(String userId, String appId) {
        String safeUser = safeSegment(userId);
        String safeApp = safeSegment(appId);
        if ("_templates".equals(safeUser)) {
            log.warn("Skip app snapshot cleanup for reserved template directory. userId={}", userId);
            return;
        }
        Path root = snapshotRoot();
        Path appDir = root.resolve(safeUser).resolve(safeApp).normalize();
        if (!appDir.startsWith(root) || appDir.equals(root)) {
            log.warn("Skip snapshot cleanup outside snapshot root. appId={}", appId);
            return;
        }
        deleteDirectoryIfExists(appDir);
    }

    // ------------------------------------------------------------------
    // Create versions
    // ------------------------------------------------------------------

    /**
     * Creates the initial v0 snapshot of the starter application and persists the version row.
     * The caller is responsible for updating {@code t_chat_room.active_version_id}.
     */
    public AppVersionDO createInitialVersion(ChatRoomDO room, String summary) {
        Path appRoot = previewService.appRoot(room.getOwnerId(), room.getId());
        Path file = snapshotFile(room.getOwnerId(), room.getId(), 0);
        SnapshotResult snapshot;
        try {
            snapshot = snapshotSupport.createSnapshot(appRoot, file);
        } catch (RuntimeException ex) {
            throw new ServiceException("创建初始版本快照失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        AppVersionDO version = AppVersionDO.builder()
                .id(IdWorker.getIdStr())
                .roomId(room.getId())
                .versionNo(0)
                .parentVersionId(null)
                .runId(null)
                .summary(limitSummary(summary == null ? "初始模板" : summary))
                .snapshotPath(relativeSnapshotPath(room.getOwnerId(), room.getId(), 0))
                .treeHash(snapshot.treeHash())
                .fileCount(snapshot.fileCount())
                .sizeBytes(snapshot.sizeBytes())
                .createTime(new Date())
                .build();
        try {
            versionMapper.insert(version);
        } catch (RuntimeException ex) {
            deleteQuietly(file);
            throw new ServiceException("保存初始版本失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        log.info("Initial app version created. appId={}, versionId={}, treeHash={}, files={}",
                room.getId(), version.getId(), version.getTreeHash(), version.getFileCount());
        return version;
    }

    /**
     * Snapshots the current application root after a successful run and persists the next
     * immutable version. The caller activates the version and updates the run in one flow.
     */
    public AppVersionDO saveVersion(ChatRoomDO room, String baseVersionId, String runId, String summary) {
        Path appRoot = previewService.appRoot(room.getOwnerId(), room.getId());
        int nextNo = versionMapper.selectMaxVersionNo(room.getId()) + 1;
        Path file = snapshotFile(room.getOwnerId(), room.getId(), nextNo);
        SnapshotResult snapshot;
        try {
            snapshot = snapshotSupport.createSnapshot(appRoot, file);
        } catch (RuntimeException ex) {
            deleteQuietly(file);
            throw new ServiceException("保存应用快照失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        AppVersionDO version = AppVersionDO.builder()
                .id(IdWorker.getIdStr())
                .roomId(room.getId())
                .versionNo(nextNo)
                .parentVersionId(baseVersionId)
                .runId(runId)
                .summary(limitSummary(summary))
                .snapshotPath(relativeSnapshotPath(room.getOwnerId(), room.getId(), nextNo))
                .treeHash(snapshot.treeHash())
                .fileCount(snapshot.fileCount())
                .sizeBytes(snapshot.sizeBytes())
                .createTime(new Date())
                .build();
        try {
            versionMapper.insert(version);
        } catch (RuntimeException ex) {
            deleteQuietly(file);
            throw new ServiceException("保存应用版本失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        log.info("App version saved. appId={}, versionNo={}, versionId={}, treeHash={}, files={}, bytes={}",
                room.getId(), version.getVersionNo(), version.getId(), version.getTreeHash(),
                version.getFileCount(), version.getSizeBytes());
        return version;
    }

    // ------------------------------------------------------------------
    // Queries / verification
    // ------------------------------------------------------------------

    public List<AppVersionVO> listVersions(ChatRoomDO room) {
        String activeId = room.getActiveVersionId();
        return versionMapper.selectList(Wrappers.lambdaQuery(AppVersionDO.class)
                        .eq(AppVersionDO::getRoomId, room.getId())
                        .orderByAsc(AppVersionDO::getVersionNo))
                .stream()
                .map(version -> AppVersionVO.builder()
                        .id(version.getId())
                        .versionNo(version.getVersionNo())
                        .summary(version.getSummary())
                        .parentVersionId(version.getParentVersionId())
                        .runId(version.getRunId())
                        .treeHash(version.getTreeHash())
                        .fileCount(version.getFileCount())
                        .sizeBytes(version.getSizeBytes())
                        .active(version.getId().equals(activeId))
                        .createTime(version.getCreateTime())
                        .build())
                .toList();
    }

    public AppVersionDO findVersion(ChatRoomDO room, String versionId) {
        if (!StringUtils.hasText(versionId)) {
            return null;
        }
        AppVersionDO version = versionMapper.selectById(versionId.trim());
        if (version == null || !room.getId().equals(version.getRoomId())) {
            return null;
        }
        return version;
    }

    public AppVersionDO requireVersion(ChatRoomDO room, String versionId) {
        AppVersionDO version = findVersion(room, versionId);
        if (version == null) {
            throw new ServiceException("应用版本不存在", AppErrorCode.APP_VERSION_NOT_FOUND);
        }
        return version;
    }

    public AppVersionDO activeVersion(ChatRoomDO room) {
        return findVersion(room, room.getActiveVersionId());
    }

    /**
     * Ensures the application root content matches the active version snapshot. Used before
     * preview access, before a run starts and after backend restart so stale/dirty files from
     * a failed or interrupted run never leak into the preview or the next run.
     */
    public void ensureActiveFiles(ChatRoomDO room) {
        AppVersionDO active = activeVersion(room);
        if (active == null) {
            return;
        }
        ensureAppRootMatchesVersion(room, active);
    }

    public void ensureAppRootMatchesVersion(ChatRoomDO room, AppVersionDO version) {
        Path appRoot = previewService.appRoot(room.getOwnerId(), room.getId());
        try {
            TreeStats current = snapshotSupport.computeTreeStats(appRoot);
            if (Files.isDirectory(appRoot) && current.treeHash().equals(version.getTreeHash())) {
                return;
            }
            log.info("Restoring app root to version snapshot. appId={}, versionNo={}, currentHash={}, expectedHash={}",
                    room.getId(), version.getVersionNo(), current.treeHash(), version.getTreeHash());
            restoreToAppRoot(room, version);
        } catch (ServiceException ex) {
            if (AppErrorCode.APP_SNAPSHOT_FAILED.code().equals(ex.getErrorCode())) {
                throw ex;
            }
            throw new ServiceException("恢复应用版本失败：" + AppSanitizer.oneLine(ex.getErrorMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        } catch (RuntimeException ex) {
            throw new ServiceException("恢复应用版本失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
    }

    // ------------------------------------------------------------------
    // Restore / activate
    // ------------------------------------------------------------------

    /**
     * Atomically replaces the application root with the content of the given version.
     * On failure the previous application root is kept intact.
     */
    public void restoreToAppRoot(ChatRoomDO room, AppVersionDO version) {
        Path snapshot = resolveSnapshot(version);
        if (!Files.isRegularFile(snapshot)) {
            throw new ServiceException("版本快照文件不存在", AppErrorCode.APP_SNAPSHOT_FAILED);
        }
        Path roomDir = previewService.roomDir(room.getOwnerId(), room.getId());
        Path appRoot = previewService.appRoot(room.getOwnerId(), room.getId());
        String token = UUID.randomUUID().toString().replace("-", "");
        Path staging = roomDir.resolve("_restore_" + token);
        Path old = roomDir.resolve("_old_" + token);
        try {
            try {
                Files.createDirectories(roomDir);
            } catch (IOException ex) {
                throw new ServiceException("创建应用目录失败：" + AppSanitizer.oneLine(ex.getMessage(), 120),
                        ex, AppErrorCode.APP_SNAPSHOT_FAILED);
            }
            deleteDirectoryIfExists(staging);
            snapshotSupport.restoreSnapshot(snapshot, version.getTreeHash(), staging);
            // The preview container bind-mounts appRoot. On Windows the running container keeps
            // the host directory in use, so the rename below fails with AccessDeniedException.
            // Stop it first; ensurePreview restarts it on the restored files.
            previewService.stopForAppRootReplace(room.getId());
            boolean hadOld = Files.exists(appRoot);
            if (hadOld) {
                moveDirectory(appRoot, old);
            }
            try {
                moveDirectory(staging, appRoot);
            } catch (RuntimeException moveFailure) {
                if (hadOld && Files.exists(old) && !Files.exists(appRoot)) {
                    try {
                        moveDirectory(old, appRoot);
                    } catch (RuntimeException rollbackFailure) {
                        log.error("Failed to roll back app root after restore failure. appId={}",
                                room.getId(), rollbackFailure);
                    }
                }
                throw moveFailure;
            }
            deleteDirectoryIfExists(old);
            log.info("App root restored from snapshot. appId={}, versionNo={}, treeHash={}",
                    room.getId(), version.getVersionNo(), version.getTreeHash());
        } catch (ServiceException ex) {
            cleanupQuietly(staging);
            if (AppErrorCode.APP_SNAPSHOT_FAILED.code().equals(ex.getErrorCode())) {
                throw ex;
            }
            throw new ServiceException("恢复应用版本失败：" + AppSanitizer.oneLine(ex.getErrorMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        } catch (RuntimeException ex) {
            cleanupQuietly(staging);
            throw new ServiceException("恢复应用版本失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
    }

    /**
     * Switches the active version: restores the target snapshot, restarts/refreshes the
     * preview, and only then updates {@code active_version_id}. If the preview cannot be
     * brought up on the target version, the previous version files and preview are restored
     * and the active version stays unchanged. The caller must hold the per-app lock and must
     * have verified there is no active run.
     *
     * @return the newly activated version row
     */
    public AppVersionDO switchActiveVersion(ChatRoomDO room, AppVersionDO target) {
        AppVersionDO previous = activeVersion(room);
        if (previous != null && previous.getId().equals(target.getId())) {
            previewService.ensurePreview(room.getId(), room.getOwnerId(), null);
            return target;
        }
        restoreToAppRoot(room, target);
        try {
            previewService.ensurePreview(room.getId(), room.getOwnerId(), null);
        } catch (RuntimeException ex) {
            String failure = ex instanceof ServiceException serviceException
                    ? serviceException.getErrorMessage()
                    : ex.getMessage();
            log.warn("Preview failed on target version, rolling back. appId={}, targetVersionNo={}",
                    room.getId(), target.getVersionNo(), ex);
            if (previous != null) {
                try {
                    restoreToAppRoot(room, previous);
                } catch (RuntimeException rollbackEx) {
                    log.error("Failed to restore previous version files after switch failure. appId={}",
                            room.getId(), rollbackEx);
                }
                try {
                    previewService.ensurePreview(room.getId(), room.getOwnerId(), null);
                } catch (RuntimeException rollbackEx) {
                    log.error("Failed to restore previous version preview after switch failure. appId={}",
                            room.getId(), rollbackEx);
                }
            }
            throw new ServiceException("版本切换失败，已恢复原版本：" + AppSanitizer.oneLine(failure, 180),
                    ex, AppErrorCode.APP_VERSION_SWITCH_FAILED);
        }
        Date now = new Date();
        room.setActiveVersionId(target.getId());
        room.setUpdateTime(now);
        // Single-column update: a full-row write would overwrite concurrent changes to other
        // columns such as title or current_conversation_id with the stale in-memory room.
        chatRoomMapper.update(null, Wrappers.<ChatRoomDO>lambdaUpdate()
                .eq(ChatRoomDO::getId, room.getId())
                .set(ChatRoomDO::getActiveVersionId, target.getId())
                .set(ChatRoomDO::getUpdateTime, now));
        log.info("Active app version switched. appId={}, fromVersionNo={}, toVersionNo={}",
                room.getId(), previous == null ? null : previous.getVersionNo(), target.getVersionNo());
        return target;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private String relativeSnapshotPath(String userId, String roomId, int versionNo) {
        return safeSegment(userId) + "/" + safeSegment(roomId) + "/v" + versionNo + ".tar.gz";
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

    private String limitSummary(String summary) {
        String value = summary == null ? "" : summary;
        return AppSanitizer.oneLine(value, SUMMARY_MAX_CHARS);
    }

    private void moveDirectory(Path source, Path target) {
        try {
            try {
                Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            // Sanitizing the raw message replaces both absolute paths with "[workspace]", so
            // report the directory names and the exception type/reason instead.
            String detail = ex.getClass().getSimpleName();
            if (ex instanceof java.nio.file.FileSystemException fileSystemException
                    && StringUtils.hasText(fileSystemException.getReason())) {
                detail = AppSanitizer.oneLine(fileSystemException.getReason(), 120);
            }
            throw new ServiceException("移动应用目录失败（" + source.getFileName() + " -> "
                    + target.getFileName() + "，" + detail + "）",
                    ex, AppErrorCode.APP_SNAPSHOT_FAILED);
        }
    }

    private void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException ex) {
            log.warn("Failed to delete file. path={}", file, ex);
        }
    }

    private void cleanupQuietly(Path dir) {
        try {
            deleteDirectoryIfExists(dir);
        } catch (RuntimeException ex) {
            log.warn("Failed to cleanup staging directory. path={}", dir, ex);
        }
    }

    private void deleteDirectoryIfExists(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            });
        } catch (IOException ex) {
            log.warn("Failed to delete directory. path={}", dir, ex);
        }
    }
}
