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
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.controller.vo.AppVersionVO;
import com.hh.ai.app.controller.vo.DeleteVersionVO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppTemplateMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.util.AppSanitizer;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Deletes a single non-active application version and renumbers the remaining versions to a
 * contiguous {@code 0..N-1} sequence.
 *
 * <p>Ordering guarantees: the caller ({@code AppVersionController}) has already verified
 * ownership via {@code AppService.requireOwnedApp}; this service then serializes against runs,
 * version switches, template creation and other deletions through the per-application
 * {@link AppLockRegistry}, checking the active run guard both before and after taking the lock.
 * The active version can never be deleted ({@code A020014}); the active version id, its
 * snapshot content and the preview are left untouched (only its file name / {@code version_no}
 * may shift when an earlier version is removed).
 *
 * <p>Consistency: the database changes (delete target row, renumber remaining rows in
 * ascending old {@code version_no} order so the unique {@code (room_id, version_no)} index is
 * never violated, lift children whose parent was the deleted version, fix template source
 * references) and the snapshot file renames run inside one {@link TransactionTemplate}
 * callback. The deleted snapshot is first staged under a temporary sibling name and the
 * remaining snapshots are renamed in ascending old number order. On any failure the database
 * transaction is rolled back by Spring and the already-performed file moves and staged file
 * are restored in reverse order on a best-effort basis before the exception is rethrown.
 * Missing snapshot files never block the renumbering; they are logged and skipped.
 */
@Slf4j
@Service
public class AppVersionDeletionService {

    private static final String STAGING_SUFFIX = ".deleting-";

    private final AppVersionService versionService;
    private final AppVersionMapper versionMapper;
    private final AppRunMapper runMapper;
    private final AppLockRegistry lockRegistry;
    private final AppTemplateMapper templateMapper;
    private final ChatRoomMapper chatRoomMapper;
    private final TransactionTemplate transactionTemplate;

    public AppVersionDeletionService(AppVersionService versionService,
                                     AppVersionMapper versionMapper,
                                     AppRunMapper runMapper,
                                     AppLockRegistry lockRegistry,
                                     AppTemplateMapper templateMapper,
                                     ChatRoomMapper chatRoomMapper,
                                     TransactionTemplate transactionTemplate) {
        this.versionService = versionService;
        this.versionMapper = versionMapper;
        this.runMapper = runMapper;
        this.lockRegistry = lockRegistry;
        this.templateMapper = templateMapper;
        this.chatRoomMapper = chatRoomMapper;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Deletes one version of an owned application and renumbers the remaining versions.
     *
     * @param room      owned application room (loaded by {@code AppService.requireOwnedApp})
     * @param versionId version id to delete
     * @return deleted version, active version after renumbering and the renumbered version list
     * @throws ClientException {@code A020005} when the version does not exist / belongs to another
     *                         app, {@code A020014} when it is the active version, {@code A020001}
     *                         while a run is active, {@code A020002} when the per-app lock is busy
     * @throws ServiceException {@code B020005} when the database or snapshot file update fails
     */
    public DeleteVersionVO deleteVersion(ChatRoomDO room, String versionId) {
        String appId = room.getId();
        String userId = room.getOwnerId();

        // Pre-lock guards: cheap rejection without taking the per-app lock.
        AppVersionDO target = requireVersion(room, versionId);
        if (target.getId().equals(room.getActiveVersionId())) {
            throw new ClientException(AppErrorCode.APP_VERSION_ACTIVE_UNDELETABLE);
        }
        if (runMapper.selectActiveByRoom(appId) != null) {
            throw new ClientException(AppErrorCode.APP_RUN_BUSY);
        }
        if (!lockRegistry.tryLockNow(appId)) {
            throw new ClientException(AppErrorCode.APP_SWITCH_BUSY);
        }
        try {
            // Re-check under the lock: a run may have started meanwhile and the active version
            // may have been switched (e.g. to the version we are about to delete).
            if (runMapper.selectActiveByRoom(appId) != null) {
                throw new ClientException(AppErrorCode.APP_RUN_BUSY);
            }
            ChatRoomDO currentRoom = chatRoomMapper.selectById(appId);
            if (currentRoom == null) {
                throw new ClientException(AppErrorCode.APP_NOT_FOUND);
            }
            AppVersionDO currentTarget = requireVersion(currentRoom, versionId);
            if (currentTarget.getId().equals(currentRoom.getActiveVersionId())) {
                throw new ClientException(AppErrorCode.APP_VERSION_ACTIVE_UNDELETABLE);
            }

            List<AppVersionDO> versions = versionMapper.selectList(Wrappers.lambdaQuery(AppVersionDO.class)
                    .eq(AppVersionDO::getRoomId, appId)
                    .orderByAsc(AppVersionDO::getVersionNo));
            List<AppVersionDO> remaining = versions.stream()
                    .filter(version -> !version.getId().equals(currentTarget.getId()))
                    .sorted(Comparator.comparing(AppVersionDO::getVersionNo))
                    .toList();

            List<ReorderUpdate> reorders = new ArrayList<>(remaining.size());
            Map<String, Integer> newNoByVersionId = new HashMap<>();
            for (int index = 0; index < remaining.size(); index++) {
                AppVersionDO version = remaining.get(index);
                int oldNo = version.getVersionNo();
                String parentVersionId = version.getParentVersionId();
                if (currentTarget.getId().equals(parentVersionId)) {
                    // Children of the deleted version are re-parented to the deleted version's parent.
                    parentVersionId = currentTarget.getParentVersionId();
                }
                reorders.add(new ReorderUpdate(version.getId(), oldNo, index, parentVersionId,
                        relativeSnapshotPath(userId, appId, index)));
                newNoByVersionId.put(version.getId(), index);
            }

            String token = UUID.randomUUID().toString().replace("-", "");
            Path deletedFile = versionService.snapshotFile(userId, appId, currentTarget.getVersionNo());
            Path stagedFile = deletedFile.resolveSibling(deletedFile.getFileName().toString() + STAGING_SUFFIX + token);
            FileMovePlan filePlan = new FileMovePlan(deletedFile, stagedFile);
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    applyDatabaseChanges(appId, currentTarget, reorders, newNoByVersionId);
                    moveSnapshots(filePlan, userId, appId, currentTarget, reorders);
                });
            } catch (ClientException ex) {
                rollbackSnapshots(filePlan, appId);
                throw ex;
            } catch (RuntimeException ex) {
                rollbackSnapshots(filePlan, appId);
                log.error("Failed to delete app version, database rolled back and snapshot moves reverted best-effort. "
                                + "appId={}, versionId={}, versionNo={}",
                        appId, currentTarget.getId(), currentTarget.getVersionNo(), ex);
                throw new ServiceException("删除应用版本失败：" + AppSanitizer.oneLine(ex.getMessage(), 160),
                        ex, AppErrorCode.APP_INTERNAL_ERROR);
            }
            cleanupStagedFile(filePlan, appId);

            String activeVersionId = currentRoom.getActiveVersionId();
            Integer activeVersionNo = StringUtils.hasText(activeVersionId)
                    ? newNoByVersionId.get(activeVersionId)
                    : null;
            List<AppVersionVO> versionVOs = versionService.listVersions(currentRoom);
            log.info("App version deleted and remaining versions renumbered. appId={}, deletedVersionId={}, "
                            + "deletedVersionNo={}, remainingCount={}, activeVersionId={}, activeVersionNo={}",
                    appId, currentTarget.getId(), currentTarget.getVersionNo(), remaining.size(),
                    activeVersionId, activeVersionNo);
            return DeleteVersionVO.builder()
                    .deletedVersionId(currentTarget.getId())
                    .deletedVersionNo(currentTarget.getVersionNo())
                    .activeVersionId(activeVersionId)
                    .activeVersionNo(activeVersionNo)
                    .versions(versionVOs)
                    .build();
        } finally {
            lockRegistry.unlock(appId);
        }
    }

    // ------------------------------------------------------------------
    // Database part (runs inside the transaction)
    // ------------------------------------------------------------------

    private void applyDatabaseChanges(String appId,
                                      AppVersionDO target,
                                      List<ReorderUpdate> reorders,
                                      Map<String, Integer> newNoByVersionId) {
        // Unique index uk_app_version_no(room_id, version_no): remove the deleted row first,
        // then renumber the remaining rows in ascending old version_no order (newNo <= oldNo
        // for every moved row, so each target slot is already free).
        versionMapper.deleteById(target.getId());
        for (ReorderUpdate reorder : reorders) {
            versionMapper.update(null, Wrappers.<AppVersionDO>lambdaUpdate()
                    .eq(AppVersionDO::getId, reorder.versionId())
                    .set(AppVersionDO::getVersionNo, reorder.newVersionNo())
                    .set(AppVersionDO::getSnapshotPath, reorder.newSnapshotPath())
                    .set(AppVersionDO::getParentVersionId, reorder.newParentVersionId()));
        }
        updateTemplateReferences(appId, target, newNoByVersionId);
    }

    /**
     * Fixes {@code t_app_template} source references for templates saved from this application.
     * Templates pointing at the deleted version lose their source version reference (the
     * template snapshot copy itself is independent and never touched); templates pointing at a
     * remaining version get the new {@code source_version_no}.
     */
    private void updateTemplateReferences(String appId, AppVersionDO target, Map<String, Integer> newNoByVersionId) {
        List<AppTemplateDO> templates = templateMapper.selectList(Wrappers.lambdaQuery(AppTemplateDO.class)
                .eq(AppTemplateDO::getSourceAppId, appId));
        if (templates == null || templates.isEmpty()) {
            return;
        }
        for (AppTemplateDO template : templates) {
            String sourceVersionId = template.getSourceVersionId();
            if (!StringUtils.hasText(sourceVersionId)) {
                continue;
            }
            if (sourceVersionId.equals(target.getId())) {
                templateMapper.update(null, Wrappers.<AppTemplateDO>lambdaUpdate()
                        .eq(AppTemplateDO::getId, template.getId())
                        .set(AppTemplateDO::getSourceVersionId, null)
                        .set(AppTemplateDO::getSourceVersionNo, null));
                log.info("Cleared template source version reference of deleted app version. appId={}, templateId={}, "
                        + "deletedVersionId={}, deletedVersionNo={}", appId, template.getId(), target.getId(),
                        target.getVersionNo());
                continue;
            }
            Integer newVersionNo = newNoByVersionId.get(sourceVersionId);
            if (newVersionNo == null) {
                log.warn("Skip template source version renumbering: source version is not among the remaining "
                                + "app versions. appId={}, templateId={}, sourceVersionId={}",
                        appId, template.getId(), sourceVersionId);
                continue;
            }
            if (!Objects.equals(newVersionNo, template.getSourceVersionNo())) {
                templateMapper.update(null, Wrappers.<AppTemplateDO>lambdaUpdate()
                        .eq(AppTemplateDO::getId, template.getId())
                        .set(AppTemplateDO::getSourceVersionNo, newVersionNo));
                log.info("Renumbered template source version. appId={}, templateId={}, sourceVersionId={}, "
                                + "fromVersionNo={}, toVersionNo={}",
                        appId, template.getId(), sourceVersionId, template.getSourceVersionNo(), newVersionNo);
            }
        }
    }

    // ------------------------------------------------------------------
    // Snapshot file part (runs inside the transaction callback, after the DB writes)
    // ------------------------------------------------------------------

    /**
     * Stages the deleted snapshot under a temporary name, then renames the remaining snapshots
     * to their new {@code v{newNo}.tar.gz} names in ascending old number order. Missing source
     * files are skipped with a warning; any I/O error aborts the transaction and triggers
     * {@link #rollbackSnapshots(FileMovePlan, String)}.
     */
    private void moveSnapshots(FileMovePlan plan, String userId, String appId,
                               AppVersionDO target, List<ReorderUpdate> reorders) {
        if (Files.exists(plan.deletedFile())) {
            moveFile(plan.deletedFile(), plan.stagedFile());
            plan.staged = true;
            log.info("Staged snapshot of deleted app version. appId={}, versionNo={}, staged={}",
                    appId, target.getVersionNo(), plan.stagedFile().getFileName());
        } else {
            log.warn("Snapshot file of deleted app version is missing, skip staging. appId={}, versionNo={}, path={}",
                    appId, target.getVersionNo(), plan.deletedFile());
        }
        for (ReorderUpdate reorder : reorders) {
            if (reorder.oldVersionNo() == reorder.newVersionNo()) {
                continue;
            }
            Path source = versionService.snapshotFile(userId, appId, reorder.oldVersionNo());
            Path dest = versionService.snapshotFile(userId, appId, reorder.newVersionNo());
            if (!Files.exists(source)) {
                log.warn("Snapshot file is missing while renumbering app versions, skip move. appId={}, versionId={}, "
                                + "fromVersionNo={}, toVersionNo={}, path={}",
                        appId, reorder.versionId(), reorder.oldVersionNo(), reorder.newVersionNo(), source);
                continue;
            }
            moveFile(source, dest);
            plan.moves.add(new FileMove(source, dest));
            log.info("Renamed app version snapshot. appId={}, versionId={}, fromVersionNo={}, toVersionNo={}",
                    appId, reorder.versionId(), reorder.oldVersionNo(), reorder.newVersionNo());
        }
    }

    /**
     * Best-effort reverse of {@link #moveSnapshots}: restores performed renames in reverse
     * order (newest move first) and moves the staged deleted snapshot back to its original
     * name. Failures are logged and never mask the original exception.
     */
    private void rollbackSnapshots(FileMovePlan plan, String appId) {
        if (plan == null) {
            return;
        }
        for (int index = plan.moves.size() - 1; index >= 0; index--) {
            FileMove move = plan.moves.get(index);
            try {
                moveFile(move.to(), move.from());
                log.info("Rolled back app version snapshot rename. appId={}, path={}", appId, move.from().getFileName());
            } catch (RuntimeException ex) {
                log.error("Failed to roll back app version snapshot rename. appId={}, from={}, to={}",
                        appId, move.to(), move.from(), ex);
            }
        }
        if (plan.staged) {
            try {
                moveFile(plan.stagedFile(), plan.deletedFile());
                log.info("Restored staged app version snapshot. appId={}, path={}",
                        appId, plan.deletedFile().getFileName());
            } catch (RuntimeException ex) {
                log.error("Failed to restore staged app version snapshot; temporary file is kept for manual "
                        + "recovery. appId={}, staged={}, original={}", appId, plan.stagedFile(), plan.deletedFile(), ex);
            }
        }
    }

    private void cleanupStagedFile(FileMovePlan plan, String appId) {
        if (!plan.staged) {
            return;
        }
        try {
            Files.deleteIfExists(plan.stagedFile());
        } catch (IOException ex) {
            log.warn("Failed to delete staged snapshot file after version deletion; database and remaining "
                    + "snapshots are consistent. appId={}, path={}", appId, plan.stagedFile(), ex);
        }
    }

    private void moveFile(Path source, Path target) {
        try {
            Files.move(source, target);
        } catch (IOException ex) {
            throw new ServiceException("移动版本快照文件失败：" + AppSanitizer.oneLine(ex.getMessage(), 120),
                    ex, AppErrorCode.APP_INTERNAL_ERROR);
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Resolves a version that must belong to the given application, rejecting unknown ids and
     * versions of other applications with the client error {@code A020005} (unlike
     * {@code AppVersionService.requireVersion}, which raises a service-side exception with the
     * same code).
     */
    private AppVersionDO requireVersion(ChatRoomDO room, String versionId) {
        AppVersionDO version = versionService.findVersion(room, versionId);
        if (version == null) {
            throw new ClientException(AppErrorCode.APP_VERSION_NOT_FOUND);
        }
        return version;
    }

    /**
     * Builds the {@code snapshot_path} value stored in {@code t_app_version}: relative to the
     * snapshot root, forward-slash separated, and derived from
     * {@link AppVersionService#snapshotFile(String, String, int)} so that it always resolves
     * back to the same file through {@link AppVersionService#resolveSnapshot(AppVersionDO)}.
     */
    private String relativeSnapshotPath(String userId, String appId, int versionNo) {
        Path root = versionService.snapshotRoot();
        Path file = versionService.snapshotFile(userId, appId, versionNo);
        return root.relativize(file).toString().replace('\\', '/');
    }

    private record ReorderUpdate(String versionId,
                                 int oldVersionNo,
                                 int newVersionNo,
                                 String newParentVersionId,
                                 String newSnapshotPath) {
    }

    private record FileMove(Path from, Path to) {
    }

    private static final class FileMovePlan {

        private final Path deletedFile;
        private final Path stagedFile;
        private final List<FileMove> moves = new ArrayList<>();
        private boolean staged;

        private FileMovePlan(Path deletedFile, Path stagedFile) {
            this.deletedFile = deletedFile;
            this.stagedFile = stagedFile;
        }

        private Path deletedFile() {
            return deletedFile;
        }

        private Path stagedFile() {
            return stagedFile;
        }
    }
}
