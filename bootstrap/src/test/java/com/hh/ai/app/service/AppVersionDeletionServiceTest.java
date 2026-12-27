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
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.AppVersionController;
import com.hh.ai.app.controller.vo.AppVersionVO;
import com.hh.ai.app.controller.vo.DeleteVersionVO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppTemplateMapper;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Version history deletion + automatic renumbering ({@link AppVersionDeletionService}).
 *
 * <p>Uses a real {@link AppVersionService} (snapshot paths, version list mapping, version lookup),
 * a real {@link AppLockRegistry}, real snapshot files under a {@code @TempDir} and an in-memory
 * fake for the version/template tables behind the Mockito mapper doubles. The fake transaction
 * template snapshots and restores the in-memory tables on failure (simulating rollback), and the
 * fake version table enforces the unique {@code (room_id, version_no)} index so the ascending
 * renumbering order is exercised for real.
 *
 * <p>Covered: middle/first/tail deletion renumbering + snapshot rename, active content preserved,
 * parent lift (to a surviving parent and to null), template source renumbering/clearing (template
 * snapshot copies untouched), active-version rejection ({@code A020014}), active run rejection
 * before and after taking the lock ({@code A020001}), lock contention ({@code A020002}), missing
 * and foreign versions ({@code A020005}), active-version switch race under the lock, missing
 * snapshot tolerance, rollback on DB failure / commit failure / snapshot move failure, and the
 * controller {@code DELETE /apps/{appId}/versions/{versionId}} mapping.
 */
class AppVersionDeletionServiceTest {

    private static final String USER_ID = "user-1";
    private static final String APP_ID = "app-1";
    private static final String V0_ID = "v0";
    private static final String V1_ID = "v1";
    private static final String V2_ID = "v2";
    private static final String V3_ID = "v3";
    private static final String ACTIVE_RUN_ID = "run-1";

    private static final Pattern SET_PATTERN = Pattern.compile(
            "([a-z0-9_]+)\\s*=\\s*#\\{[A-Za-z0-9_]+\\.paramNameValuePairs\\.(MPGENVAL\\d+)}");

    @TempDir
    Path tempDir;

    private AppVersionMapper versionMapper;
    private AppRunMapper runMapper;
    private AppTemplateMapper templateMapper;
    private ChatRoomMapper chatRoomMapper;
    private AppPreviewService previewService;
    private TransactionTemplate transactionTemplate;
    private AppLockRegistry lockRegistry;
    private AppVersionService versionService;
    private AppVersionDeletionService service;

    private final List<AppVersionDO> versionRows = new ArrayList<>();
    private final List<AppTemplateDO> templateRows = new ArrayList<>();
    private Path snapshotRoot;
    private Path snapshotDir;
    private ChatRoomDO room;

    @BeforeEach
    void setUp() {
        initTableInfo(AppVersionDO.class, AppTemplateDO.class);
        Path baseDir = tempDir.toAbsolutePath().normalize();
        WorkspaceProperties workspaceProperties = new WorkspaceProperties(baseDir.toString());
        AppProperties appProperties = new AppProperties();
        snapshotRoot = appProperties.snapshotRoot(baseDir);
        snapshotDir = snapshotRoot.resolve(USER_ID).resolve(APP_ID);

        versionMapper = mock(AppVersionMapper.class);
        runMapper = mock(AppRunMapper.class);
        templateMapper = mock(AppTemplateMapper.class);
        chatRoomMapper = mock(ChatRoomMapper.class);
        previewService = mock(AppPreviewService.class);
        transactionTemplate = mock(TransactionTemplate.class);
        lockRegistry = new AppLockRegistry();
        versionService = new AppVersionService(versionMapper, chatRoomMapper, new AppSnapshotSupport(),
                previewService, workspaceProperties, appProperties);
        service = new AppVersionDeletionService(versionService, versionMapper, runMapper, lockRegistry,
                templateMapper, chatRoomMapper, transactionTemplate);

        when(chatRoomMapper.selectById(anyString())).thenAnswer(invocation ->
                APP_ID.equals(invocation.getArgument(0)) ? room : null);
        when(runMapper.selectActiveByRoom(anyString())).thenReturn(null);

        // --- fake t_app_version table ---
        when(versionMapper.selectById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return versionRows.stream().filter(row -> row.getId().equals(id))
                    .findFirst().map(AppVersionDeletionServiceTest::copyVersion).orElse(null);
        });
        when(versionMapper.selectList(any())).thenAnswer(invocation -> versionRows.stream()
                .sorted(Comparator.comparing(AppVersionDO::getVersionNo))
                .map(AppVersionDeletionServiceTest::copyVersion)
                .toList());
        when(versionMapper.deleteById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return versionRows.removeIf(row -> row.getId().equals(id)) ? 1 : 0;
        });
        doAnswer(invocation -> {
            LambdaUpdateWrapper<?> wrapper = invocation.getArgument(1);
            String id = extractEquality(wrapper, "id");
            AppVersionDO stored = versionRows.stream().filter(row -> row.getId().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("version row not found for update: " + id));
            applyVersionSets(stored, extractSetValues(wrapper));
            return 1;
        }).when(versionMapper).update(isNull(), any());

        // --- fake t_app_template table ---
        when(templateMapper.selectList(any())).thenAnswer(invocation -> templateRows.stream()
                .map(AppVersionDeletionServiceTest::copyTemplate)
                .toList());
        doAnswer(invocation -> {
            LambdaUpdateWrapper<?> wrapper = invocation.getArgument(1);
            String id = extractEquality(wrapper, "id");
            AppTemplateDO stored = templateRows.stream().filter(row -> row.getId().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("template row not found for update: " + id));
            Map<String, Object> sets = extractSetValues(wrapper);
            if (sets.containsKey("source_version_id")) {
                stored.setSourceVersionId((String) sets.get("source_version_id"));
            }
            if (sets.containsKey("source_version_no")) {
                stored.setSourceVersionNo((Integer) sets.get("source_version_no"));
            }
            return 1;
        }).when(templateMapper).update(isNull(), any());

        // --- fake transaction: snapshot tables before the callback, restore on failure ---
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            List<AppVersionDO> versionBackup = copyVersions();
            List<AppTemplateDO> templateBackup = copyTemplates();
            try {
                action.accept(mock(TransactionStatus.class));
            } catch (RuntimeException ex) {
                restoreTables(versionBackup, templateBackup);
                throw ex;
            }
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    // ==================================================================
    // Success paths: renumbering, snapshot files, parent lift, templates
    // ==================================================================

    @Test
    void deleteMiddleVersionRenumbersRemainingAndRenamesSnapshotsAndFixesTemplates() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-removed", V1_ID, 1);
        addTemplate("tpl-moved", V2_ID, 2);
        addTemplate("tpl-unchanged", V0_ID, 0);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        Path templateSnapshot = writeTemplateSnapshot("tpl-removed", "template-copy-removed");

        DeleteVersionVO result = service.deleteVersion(room, V1_ID);

        assertThat(result.getDeletedVersionId()).isEqualTo(V1_ID);
        assertThat(result.getDeletedVersionNo()).isEqualTo(1);
        assertThat(result.getActiveVersionId()).isEqualTo(V2_ID);
        assertThat(result.getActiveVersionNo()).isEqualTo(1);
        assertThat(result.getVersions())
                .extracting(AppVersionVO::getId, AppVersionVO::getVersionNo, AppVersionVO::isActive)
                .containsExactly(tuple(V0_ID, 0, false), tuple(V2_ID, 1, true));
        assertThat(result.getVersions().get(0).getParentVersionId()).isNull();
        assertThat(result.getVersions().get(1).getParentVersionId()).isEqualTo(V0_ID);

        // Database: v1 row gone; v0 unchanged; v2 renumbered 2 -> 1 and re-parented v1 -> v0.
        assertThat(versionRows).extracting(AppVersionDO::getId).containsExactlyInAnyOrder(V0_ID, V2_ID);
        AppVersionDO v0Row = versionRow(V0_ID);
        assertThat(v0Row.getVersionNo()).isZero();
        assertThat(v0Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v0.tar.gz");
        assertThat(v0Row.getParentVersionId()).isNull();
        AppVersionDO v2Row = versionRow(V2_ID);
        assertThat(v2Row.getVersionNo()).isEqualTo(1);
        assertThat(v2Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v1.tar.gz");
        assertThat(v2Row.getParentVersionId()).isEqualTo(V0_ID);
        // snapshot_path must stay resolvable through AppVersionService.resolveSnapshot.
        assertThat(versionService.resolveSnapshot(v2Row)).isEqualTo(snapshotFile(1));

        // Files: v1.tar.gz removed, active v2 content moved to v1.tar.gz, v2.tar.gz gone.
        assertThat(Files.readString(snapshotFile(0))).isEqualTo("snapshot-v0");
        assertThat(Files.readString(snapshotFile(1))).isEqualTo("snapshot-v2");
        assertThat(snapshotFile(2)).doesNotExist();
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz");
        // Template snapshots are independent copies and are never touched.
        assertThat(templateSnapshot).exists().hasContent("template-copy-removed");

        // Templates: deleted source cleared, remaining source renumbered, unchanged source untouched.
        assertThat(templateRow("tpl-removed").getSourceVersionId()).isNull();
        assertThat(templateRow("tpl-removed").getSourceVersionNo()).isNull();
        assertThat(templateRow("tpl-moved").getSourceVersionId()).isEqualTo(V2_ID);
        assertThat(templateRow("tpl-moved").getSourceVersionNo()).isEqualTo(1);
        assertThat(templateRow("tpl-unchanged").getSourceVersionId()).isEqualTo(V0_ID);
        assertThat(templateRow("tpl-unchanged").getSourceVersionNo()).isZero();
        verify(templateMapper, times(2)).update(isNull(), any());

        // Active version id / preview / room row are untouched.
        assertThat(room.getActiveVersionId()).isEqualTo(V2_ID);
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        verifyNoInteractions(previewService);
        verify(versionMapper).deleteById(V1_ID);
        verify(transactionTemplate).executeWithoutResult(any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteFirstVersionShiftsEveryRemainingVersionAndMovesActiveNumber() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-v1", V1_ID, 1);
        addTemplate("tpl-v2", V2_ID, 2);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");

        DeleteVersionVO result = service.deleteVersion(room, V0_ID);

        assertThat(result.getDeletedVersionId()).isEqualTo(V0_ID);
        assertThat(result.getDeletedVersionNo()).isZero();
        assertThat(result.getActiveVersionId()).isEqualTo(V2_ID);
        assertThat(result.getActiveVersionNo()).isEqualTo(1);
        assertThat(result.getVersions())
                .extracting(AppVersionVO::getId, AppVersionVO::getVersionNo, AppVersionVO::isActive)
                .containsExactly(tuple(V1_ID, 0, false), tuple(V2_ID, 1, true));
        // v1's parent was v0, and v0's parent was null -> parent reference must be cleared.
        assertThat(result.getVersions().get(0).getParentVersionId()).isNull();
        assertThat(result.getVersions().get(1).getParentVersionId()).isEqualTo(V1_ID);

        // Database rows: updates happen in ascending old version_no order (v1: 1->0, v2: 2->1);
        // the fake unique index would reject any other order.
        assertThat(versionRows).extracting(AppVersionDO::getId).containsExactlyInAnyOrder(V1_ID, V2_ID);
        AppVersionDO v1Row = versionRow(V1_ID);
        assertThat(v1Row.getVersionNo()).isZero();
        assertThat(v1Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v0.tar.gz");
        assertThat(v1Row.getParentVersionId()).isNull();
        AppVersionDO v2Row = versionRow(V2_ID);
        assertThat(v2Row.getVersionNo()).isEqualTo(1);
        assertThat(v2Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v1.tar.gz");
        assertThat(v2Row.getParentVersionId()).isEqualTo(V1_ID);

        // Files: v1 content now at v0.tar.gz, active v2 content at v1.tar.gz, v2.tar.gz gone.
        assertThat(Files.readString(snapshotFile(0))).isEqualTo("snapshot-v1");
        assertThat(Files.readString(snapshotFile(1))).isEqualTo("snapshot-v2");
        assertThat(snapshotFile(2)).doesNotExist();
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz");

        // Templates follow the new numbers.
        assertThat(templateRow("tpl-v1").getSourceVersionNo()).isZero();
        assertThat(templateRow("tpl-v2").getSourceVersionNo()).isEqualTo(1);
        verify(templateMapper, times(2)).update(isNull(), any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void deleteTailVersionOnlyDropsItsOwnSnapshotAndClearsTemplateSource() throws IOException {
        seedVersions(V0_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-v2", V2_ID, 2);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");

        DeleteVersionVO result = service.deleteVersion(room, V2_ID);

        assertThat(result.getDeletedVersionId()).isEqualTo(V2_ID);
        assertThat(result.getDeletedVersionNo()).isEqualTo(2);
        assertThat(result.getActiveVersionId()).isEqualTo(V0_ID);
        assertThat(result.getActiveVersionNo()).isZero();
        assertThat(result.getVersions())
                .extracting(AppVersionVO::getId, AppVersionVO::getVersionNo, AppVersionVO::isActive)
                .containsExactly(tuple(V0_ID, 0, true), tuple(V1_ID, 1, false));
        assertThat(result.getVersions().get(1).getParentVersionId()).isEqualTo(V0_ID);

        assertThat(versionRows).extracting(AppVersionDO::getId).containsExactlyInAnyOrder(V0_ID, V1_ID);
        assertThat(versionRow(V0_ID).getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v0.tar.gz");
        assertThat(versionRow(V1_ID).getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v1.tar.gz");
        assertThat(versionRow(V1_ID).getParentVersionId()).isEqualTo(V0_ID);

        assertThat(Files.readString(snapshotFile(0))).isEqualTo("snapshot-v0");
        assertThat(Files.readString(snapshotFile(1))).isEqualTo("snapshot-v1");
        assertThat(snapshotFile(2)).doesNotExist();
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz");

        assertThat(templateRow("tpl-v2").getSourceVersionId()).isNull();
        assertThat(templateRow("tpl-v2").getSourceVersionNo()).isNull();
        verify(templateMapper, times(1)).update(isNull(), any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void toleratesMissingSnapshotFilesAndStillRenumbersDatabase() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-v2", V2_ID, 2);
        writeSnapshot(0, "snapshot-v0");
        // Both the deleted v1 snapshot and the moved v2 snapshot are missing on disk.
        Path templateSnapshot = writeTemplateSnapshot("tpl-v2", "template-copy-v2");

        DeleteVersionVO result = service.deleteVersion(room, V1_ID);

        assertThat(result.getDeletedVersionId()).isEqualTo(V1_ID);
        assertThat(result.getDeletedVersionNo()).isEqualTo(1);
        assertThat(result.getActiveVersionNo()).isEqualTo(1);
        assertThat(result.getVersions()).extracting(AppVersionVO::getId, AppVersionVO::getVersionNo)
                .containsExactly(tuple(V0_ID, 0), tuple(V2_ID, 1));
        assertThat(versionRows).extracting(AppVersionDO::getId).containsExactlyInAnyOrder(V0_ID, V2_ID);
        assertThat(versionRow(V2_ID).getVersionNo()).isEqualTo(1);
        assertThat(versionRow(V2_ID).getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v1.tar.gz");
        assertThat(versionRow(V2_ID).getParentVersionId()).isEqualTo(V0_ID);

        assertThat(Files.readString(snapshotFile(0))).isEqualTo("snapshot-v0");
        assertThat(snapshotFile(1)).doesNotExist();
        assertThat(snapshotFile(2)).doesNotExist();
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz");
        assertThat(templateRow("tpl-v2").getSourceVersionNo()).isEqualTo(1);
        assertThat(templateSnapshot).exists().hasContent("template-copy-v2");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void skipsTemplateWhoseSourceVersionIsNotOneOfThisAppsVersions() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-ghost", "ghost-version", 7);
        addTemplate("tpl-v2", V2_ID, 2);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");

        service.deleteVersion(room, V1_ID);

        assertThat(templateRow("tpl-ghost").getSourceVersionId()).isEqualTo("ghost-version");
        assertThat(templateRow("tpl-ghost").getSourceVersionNo()).isEqualTo(7);
        assertThat(templateRow("tpl-v2").getSourceVersionNo()).isEqualTo(1);
        verify(templateMapper, times(1)).update(isNull(), any());
    }

    // ==================================================================
    // Guards
    // ==================================================================

    @Test
    void rejectsDeletingTheActiveVersion() throws IOException {
        seedVersions(V1_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-v1", V1_ID, 1);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");

        assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_VERSION_ACTIVE_UNDELETABLE.code()));

        verifyNoTableOrFileChanges(3);
        assertThat(versionRows).extracting(AppVersionDO::getId).containsExactlyInAnyOrder(V0_ID, V1_ID, V2_ID);
        assertThat(templateRow("tpl-v1").getSourceVersionId()).isEqualTo(V1_ID);
        assertThat(templateRow("tpl-v1").getSourceVersionNo()).isEqualTo(1);
        // Active check happens before the run guard and before any lock is taken.
        verify(runMapper, never()).selectActiveByRoom(anyString());
        verify(chatRoomMapper, never()).selectById(anyString());
    }

    @Test
    void rejectsDeletingTheOnlyActiveVersion() throws IOException {
        seedVersions(V0_ID, version(V0_ID, 0, null));
        writeSnapshot(0, "snapshot-v0");

        assertThatThrownBy(() -> service.deleteVersion(room, V0_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_VERSION_ACTIVE_UNDELETABLE.code()));

        assertThat(versionRows).extracting(AppVersionDO::getId).containsExactly(V0_ID);
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void rejectsDuringAnActiveRunBeforeTakingTheLock() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-v1", V1_ID, 1);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(activeRun());

        assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUN_BUSY.code()));

        verifyNoTableOrFileChanges(3);
        verify(runMapper, times(1)).selectActiveByRoom(APP_ID);
        verify(chatRoomMapper, never()).selectById(anyString());
    }

    @Test
    void rejectsWhenARunStartsBetweenThePreCheckAndTheLock() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        when(runMapper.selectActiveByRoom(APP_ID)).thenReturn(null, activeRun());

        assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUN_BUSY.code()));

        verifyNoTableOrFileChanges(3);
        verify(runMapper, times(2)).selectActiveByRoom(APP_ID);
        verify(chatRoomMapper, never()).selectById(anyString());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void rejectsWhenThePerAppLockIsHeldByAnotherOperation() throws Exception {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");

        withLockHeldByAnotherThread(() -> {
            assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                            .isEqualTo(AppErrorCode.APP_SWITCH_BUSY.code()));
            assertThat(lockRegistry.isLocked(APP_ID)).isTrue();
        });

        verifyNoTableOrFileChanges(3);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void rejectsUnknownAndForeignVersions() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        // A row that exists but belongs to another application.
        versionRows.add(AppVersionDO.builder()
                .id("foreign-v").roomId("app-other").versionNo(0).summary("foreign")
                .snapshotPath("user-2/app-other/v0.tar.gz").treeHash("hash-foreign")
                .fileCount(1).sizeBytes(1L).createTime(new Date()).build());

        assertThatThrownBy(() -> service.deleteVersion(room, "v-missing"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_VERSION_NOT_FOUND.code()));
        assertThatThrownBy(() -> service.deleteVersion(room, "foreign-v"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_VERSION_NOT_FOUND.code()));

        verifyNoTableOrFileChanges(3);
        verify(runMapper, never()).selectActiveByRoom(anyString());
        verify(chatRoomMapper, never()).selectById(anyString());
        assertThat(versionRow("foreign-v")).isNotNull();
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void rejectsWhenTheTargetBecameActiveBeforeTheLockWasAcquired() throws IOException {
        seedVersions(V0_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        // A concurrent activate switched the room to v1 between the pre-check and the lock.
        ChatRoomDO switchedRoom = copyRoom(room);
        switchedRoom.setActiveVersionId(V1_ID);
        when(chatRoomMapper.selectById(APP_ID)).thenReturn(switchedRoom);

        assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_VERSION_ACTIVE_UNDELETABLE.code()));

        verifyNoTableOrFileChanges(3);
        verify(chatRoomMapper, times(1)).selectById(APP_ID);
        verify(runMapper, times(2)).selectActiveByRoom(APP_ID);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    // ==================================================================
    // Rollback / exception semantics
    // ==================================================================

    @Test
    void rollsBackDatabaseAndLeavesFilesUntouchedWhenADatabaseWriteFails() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-removed", V1_ID, 1);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        doAnswer(invocation -> {
            throw new IllegalStateException("simulated template update failure");
        }).when(templateMapper).update(isNull(), any());

        assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> {
                    ServiceException serviceException = (ServiceException) ex;
                    assertThat(serviceException.getErrorCode())
                            .isEqualTo(AppErrorCode.APP_INTERNAL_ERROR.code());
                    assertThat(serviceException.getErrorMessage())
                            .startsWith("删除应用版本失败：")
                            .contains("simulated template update failure");
                    assertThat(serviceException.getCause()).isInstanceOf(IllegalStateException.class);
                });

        // The transaction was rolled back: all rows, parents, snapshot paths and templates restored.
        assertVersionsUnchangedAfterRollback();
        assertFilesUnchanged(3);
        assertThat(templateRow("tpl-removed").getSourceVersionId()).isEqualTo(V1_ID);
        assertThat(templateRow("tpl-removed").getSourceVersionNo()).isEqualTo(1);

        // DB writes were attempted before the failure, then rolled back by the transaction.
        verify(versionMapper).deleteById(V1_ID);
        verify(versionMapper, times(2)).update(isNull(), any());
        verify(transactionTemplate).executeWithoutResult(any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void restoresSnapshotFilesWhenTheTransactionFailsAfterTheFileMoves() throws IOException {
        seedVersions(V2_ID, version(V0_ID, 0, null), version(V1_ID, 1, V0_ID), version(V2_ID, 2, V1_ID));
        addTemplate("tpl-removed", V1_ID, 1);
        addTemplate("tpl-moved", V2_ID, 2);
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(1, "snapshot-v1");
        writeSnapshot(2, "snapshot-v2");
        // Simulate a commit failure after the callback (DB writes + file moves) succeeded: the
        // callback runs to completion, then the commit throws and the DB is rolled back.
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            List<AppVersionDO> versionBackup = copyVersions();
            List<AppTemplateDO> templateBackup = copyTemplates();
            action.accept(mock(TransactionStatus.class));
            restoreTables(versionBackup, templateBackup);
            throw new IllegalStateException("simulated commit failure");
        }).when(transactionTemplate).executeWithoutResult(any());

        assertThatThrownBy(() -> service.deleteVersion(room, V1_ID))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> {
                    ServiceException serviceException = (ServiceException) ex;
                    assertThat(serviceException.getErrorCode())
                            .isEqualTo(AppErrorCode.APP_INTERNAL_ERROR.code());
                    assertThat(serviceException.getErrorMessage())
                            .startsWith("删除应用版本失败：")
                            .contains("simulated commit failure");
                });

        // DB rolled back; the already-performed file moves and staged deletion are reversed.
        assertVersionsUnchangedAfterRollback();
        assertFilesUnchanged(3);
        assertThat(templateRow("tpl-removed").getSourceVersionId()).isEqualTo(V1_ID);
        assertThat(templateRow("tpl-removed").getSourceVersionNo()).isEqualTo(1);
        assertThat(templateRow("tpl-moved").getSourceVersionNo()).isEqualTo(2);
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz", "v2.tar.gz");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void rollsBackDatabaseAndAlreadyPerformedFileMovesWhenASnapshotMoveFails() throws IOException {
        // Sparse numbering [0, 2, 3] so deleting v0 renumbers v2 -> 0 and v3 -> 1; the v3 -> v1
        // move targets an orphan directory and fails after the v2 -> v0 move already succeeded.
        seedVersions(V3_ID, version(V0_ID, 0, null), version(V2_ID, 2, null), version(V3_ID, 3, V2_ID));
        writeSnapshot(0, "snapshot-v0");
        writeSnapshot(2, "snapshot-v2");
        writeSnapshot(3, "snapshot-v3");
        Path orphanDir = snapshotDir.resolve("v1.tar.gz");
        Files.createDirectories(orphanDir);
        Files.writeString(orphanDir.resolve("orphan.txt"), "orphan");

        assertThatThrownBy(() -> service.deleteVersion(room, V0_ID))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> {
                    ServiceException serviceException = (ServiceException) ex;
                    assertThat(serviceException.getErrorCode())
                            .isEqualTo(AppErrorCode.APP_INTERNAL_ERROR.code());
                    assertThat(serviceException.getErrorMessage())
                            .startsWith("删除应用版本失败：")
                            .contains("移动版本快照文件失败");
                });

        // DB writes happened first and were rolled back; the v2 -> v0 rename and the staging of
        // v0 were reversed, leaving the original snapshots in place.
        assertThat(versionRows).extracting(AppVersionDO::getId)
                .containsExactlyInAnyOrder(V0_ID, V2_ID, V3_ID);
        assertThat(versionRow(V0_ID).getVersionNo()).isZero();
        assertThat(versionRow(V0_ID).getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v0.tar.gz");
        assertThat(versionRow(V2_ID).getVersionNo()).isEqualTo(2);
        assertThat(versionRow(V2_ID).getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v2.tar.gz");
        assertThat(versionRow(V3_ID).getVersionNo()).isEqualTo(3);
        assertThat(versionRow(V3_ID).getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v3.tar.gz");
        assertThat(Files.readString(snapshotFile(0))).isEqualTo("snapshot-v0");
        assertThat(Files.readString(snapshotFile(2))).isEqualTo("snapshot-v2");
        assertThat(Files.readString(snapshotFile(3))).isEqualTo("snapshot-v3");
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz", "v2.tar.gz", "v3.tar.gz");
        assertThat(Files.readString(orphanDir.resolve("orphan.txt"))).isEqualTo("orphan");

        verify(versionMapper).deleteById(V0_ID);
        verify(versionMapper, times(2)).update(isNull(), any());
        verify(transactionTemplate).executeWithoutResult(any());
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    // ==================================================================
    // Controller mapping: DELETE /apps/{appId}/versions/{versionId}
    // ==================================================================

    @Test
    void controllerDeleteEndpointDelegatesToDeletionServiceAndReturnsDeleteVersionVO() throws Exception {
        AppService appService = mock(AppService.class);
        AppVersionService controllerVersionService = mock(AppVersionService.class);
        AppVersionDeletionService deletionService = mock(AppVersionDeletionService.class);
        ChatRoomDO controllerRoom = ChatRoomDO.builder()
                .id(APP_ID).ownerId(USER_ID).title("待删版本应用")
                .roomType(AppConstants.ROOM_TYPE_APP).activeVersionId(V2_ID).deleted(0).build();
        when(appService.requireOwnedApp(APP_ID)).thenReturn(controllerRoom);
        DeleteVersionVO deletionResult = DeleteVersionVO.builder()
                .deletedVersionId(V1_ID)
                .deletedVersionNo(1)
                .activeVersionId(V2_ID)
                .activeVersionNo(1)
                .versions(List.of(
                        AppVersionVO.builder().id(V0_ID).versionNo(0).active(false).build(),
                        AppVersionVO.builder().id(V2_ID).versionNo(1).active(true).build()))
                .build();
        when(deletionService.deleteVersion(controllerRoom, V1_ID)).thenReturn(deletionResult);
        MockMvc mockMvc = MockMvcBuilders
                .standaloneSetup(new AppVersionController(appService, controllerVersionService, deletionService))
                .build();

        mockMvc.perform(delete("/apps/{appId}/versions/{versionId}", APP_ID, V1_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("0"))
                .andExpect(jsonPath("$.data.deletedVersionId").value(V1_ID))
                .andExpect(jsonPath("$.data.deletedVersionNo").value(1))
                .andExpect(jsonPath("$.data.activeVersionId").value(V2_ID))
                .andExpect(jsonPath("$.data.activeVersionNo").value(1))
                .andExpect(jsonPath("$.data.versions.length()").value(2))
                .andExpect(jsonPath("$.data.versions[0].id").value(V0_ID))
                .andExpect(jsonPath("$.data.versions[0].versionNo").value(0))
                .andExpect(jsonPath("$.data.versions[0].active").value(false))
                .andExpect(jsonPath("$.data.versions[1].id").value(V2_ID))
                .andExpect(jsonPath("$.data.versions[1].versionNo").value(1))
                .andExpect(jsonPath("$.data.versions[1].active").value(true));

        verify(appService).requireOwnedApp(APP_ID);
        verify(deletionService).deleteVersion(controllerRoom, V1_ID);
        verifyNoInteractions(controllerVersionService);
    }

    @Test
    void controllerDeleteEndpointVerifiesOwnershipBeforeDelegating() {
        AppService appService = mock(AppService.class);
        AppVersionDeletionService deletionService = mock(AppVersionDeletionService.class);
        when(appService.requireOwnedApp(APP_ID))
                .thenThrow(new ClientException(AppErrorCode.APP_NOT_FOUND));
        AppVersionController controller = new AppVersionController(appService,
                mock(AppVersionService.class), deletionService);

        assertThatThrownBy(() -> controller.delete(APP_ID, V1_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_NOT_FOUND.code()));
        verifyNoInteractions(deletionService);
    }

    // ==================================================================
    // Fixtures and helpers
    // ==================================================================

    private record VersionSeed(String id, int versionNo, String parentVersionId) {
    }

    private static VersionSeed version(String id, int versionNo, String parentVersionId) {
        return new VersionSeed(id, versionNo, parentVersionId);
    }

    private void seedVersions(String activeVersionId, VersionSeed... seeds) {
        versionRows.clear();
        templateRows.clear();
        for (VersionSeed seed : seeds) {
            versionRows.add(AppVersionDO.builder()
                    .id(seed.id())
                    .roomId(APP_ID)
                    .versionNo(seed.versionNo())
                    .parentVersionId(seed.parentVersionId())
                    .summary("summary-" + seed.id())
                    .snapshotPath(USER_ID + "/" + APP_ID + "/v" + seed.versionNo() + ".tar.gz")
                    .treeHash("hash-" + seed.id())
                    .fileCount(seed.versionNo() + 1)
                    .sizeBytes(1024L * (seed.versionNo() + 1))
                    .createTime(new Date(1_700_000_000_000L + seed.versionNo() * 1000L))
                    .build());
        }
        room = ChatRoomDO.builder()
                .id(APP_ID)
                .ownerId(USER_ID)
                .title("版本删除测试")
                .agentIds("[]")
                .roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts")
                .activeVersionId(activeVersionId)
                .deleted(0)
                .createTime(new Date())
                .updateTime(new Date())
                .build();
    }

    private void addTemplate(String id, String sourceVersionId, Integer sourceVersionNo) {
        templateRows.add(AppTemplateDO.builder()
                .id(id)
                .userId(USER_ID)
                .name("模板 " + id)
                .sourceAppId(APP_ID)
                .sourceAppName("版本删除测试")
                .sourceVersionId(sourceVersionId)
                .sourceVersionNo(sourceVersionNo)
                .snapshotPath("_templates/" + USER_ID + "/" + id + ".tar.gz")
                .treeHash("tpl-hash-" + id)
                .fileCount(2)
                .sizeBytes(20L)
                .createTime(new Date(1_700_000_000_000L))
                .updateTime(new Date(1_700_000_000_000L))
                .build());
    }

    private Path snapshotFile(int versionNo) {
        return snapshotDir.resolve("v" + versionNo + ".tar.gz");
    }

    private void writeSnapshot(int versionNo, String content) throws IOException {
        Path file = snapshotFile(versionNo);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private Path writeTemplateSnapshot(String templateId, String content) throws IOException {
        Path file = snapshotRoot.resolve("_templates").resolve(USER_ID).resolve(templateId + ".tar.gz");
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private List<String> snapshotDirNames() throws IOException {
        if (!Files.isDirectory(snapshotDir)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(snapshotDir)) {
            return children.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    private AppVersionDO versionRow(String id) {
        return versionRows.stream().filter(row -> row.getId().equals(id)).findFirst().orElse(null);
    }

    private AppTemplateDO templateRow(String id) {
        return templateRows.stream().filter(row -> row.getId().equals(id)).findFirst().orElse(null);
    }

    private static AppRunDO activeRun() {
        return AppRunDO.builder().id(ACTIVE_RUN_ID).roomId(APP_ID).userId(USER_ID)
                .prompt("构建").status("RUNNING").build();
    }

    /**
     * Asserts that no version row, template row or snapshot file changed: used by every guard
     * rejection test. The fake mapper enforces the unique index, so any stray write would also
     * have failed loudly.
     */
    private void verifyNoTableOrFileChanges(int expectedSnapshots) throws IOException {
        assertThat(snapshotDirNames()).hasSize(expectedSnapshots).noneMatch(name -> name.contains(".deleting-"));
        verify(versionMapper, never()).deleteById(anyString());
        verify(versionMapper, never()).update(isNull(), any());
        verify(templateMapper, never()).selectList(any());
        verify(templateMapper, never()).update(isNull(), any());
        verify(transactionTemplate, never()).executeWithoutResult(any());
        verifyNoInteractions(previewService);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    private void assertVersionsUnchangedAfterRollback() {
        assertThat(versionRows).extracting(AppVersionDO::getId)
                .containsExactlyInAnyOrder(V0_ID, V1_ID, V2_ID);
        AppVersionDO v0Row = versionRow(V0_ID);
        assertThat(v0Row.getVersionNo()).isZero();
        assertThat(v0Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v0.tar.gz");
        assertThat(v0Row.getParentVersionId()).isNull();
        AppVersionDO v1Row = versionRow(V1_ID);
        assertThat(v1Row.getVersionNo()).isEqualTo(1);
        assertThat(v1Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v1.tar.gz");
        assertThat(v1Row.getParentVersionId()).isEqualTo(V0_ID);
        AppVersionDO v2Row = versionRow(V2_ID);
        assertThat(v2Row.getVersionNo()).isEqualTo(2);
        assertThat(v2Row.getSnapshotPath()).isEqualTo(USER_ID + "/" + APP_ID + "/v2.tar.gz");
        assertThat(v2Row.getParentVersionId()).isEqualTo(V1_ID);
    }

    private void assertFilesUnchanged(int expectedSnapshots) throws IOException {
        for (int versionNo = 0; versionNo < expectedSnapshots; versionNo++) {
            assertThat(Files.readString(snapshotFile(versionNo))).isEqualTo("snapshot-v" + versionNo);
        }
        List<String> expectedNames = new ArrayList<>();
        for (int versionNo = 0; versionNo < expectedSnapshots; versionNo++) {
            expectedNames.add("v" + versionNo + ".tar.gz");
        }
        assertThat(snapshotDirNames()).containsExactlyElementsOf(expectedNames);
    }

    // ==================================================================
    // In-memory table fake + MyBatis-Plus LambdaUpdateWrapper inspection
    // ==================================================================

    private void applyVersionSets(AppVersionDO stored, Map<String, Object> sets) {
        if (sets.containsKey("version_no")) {
            Integer newNo = (Integer) sets.get("version_no");
            // Same uniqueness rule as uk_app_version_no(room_id, version_no) in PostgreSQL.
            boolean conflict = versionRows.stream().anyMatch(row -> !row.getId().equals(stored.getId())
                    && Objects.equals(row.getVersionNo(), newNo));
            if (conflict) {
                throw new IllegalStateException(
                        "duplicate key value violates unique constraint \"uk_app_version_no\": version_no=" + newNo);
            }
            stored.setVersionNo(newNo);
        }
        if (sets.containsKey("snapshot_path")) {
            stored.setSnapshotPath((String) sets.get("snapshot_path"));
        }
        if (sets.containsKey("parent_version_id")) {
            stored.setParentVersionId((String) sets.get("parent_version_id"));
        }
    }

    private List<AppVersionDO> copyVersions() {
        return versionRows.stream().map(AppVersionDeletionServiceTest::copyVersion).toList();
    }

    private List<AppTemplateDO> copyTemplates() {
        return templateRows.stream().map(AppVersionDeletionServiceTest::copyTemplate).toList();
    }

    private void restoreTables(List<AppVersionDO> versionBackup, List<AppTemplateDO> templateBackup) {
        versionRows.clear();
        versionRows.addAll(versionBackup.stream().map(AppVersionDeletionServiceTest::copyVersion).toList());
        templateRows.clear();
        templateRows.addAll(templateBackup.stream().map(AppVersionDeletionServiceTest::copyTemplate).toList());
    }

    private static AppVersionDO copyVersion(AppVersionDO source) {
        return AppVersionDO.builder()
                .id(source.getId())
                .roomId(source.getRoomId())
                .versionNo(source.getVersionNo())
                .parentVersionId(source.getParentVersionId())
                .runId(source.getRunId())
                .summary(source.getSummary())
                .snapshotPath(source.getSnapshotPath())
                .treeHash(source.getTreeHash())
                .fileCount(source.getFileCount())
                .sizeBytes(source.getSizeBytes())
                .createTime(source.getCreateTime() == null ? null : new Date(source.getCreateTime().getTime()))
                .build();
    }

    private static AppTemplateDO copyTemplate(AppTemplateDO source) {
        return AppTemplateDO.builder()
                .id(source.getId())
                .userId(source.getUserId())
                .name(source.getName())
                .sourceAppId(source.getSourceAppId())
                .sourceAppName(source.getSourceAppName())
                .sourceVersionId(source.getSourceVersionId())
                .sourceVersionNo(source.getSourceVersionNo())
                .snapshotPath(source.getSnapshotPath())
                .treeHash(source.getTreeHash())
                .fileCount(source.getFileCount())
                .sizeBytes(source.getSizeBytes())
                .thumbnailPath(source.getThumbnailPath())
                .createTime(source.getCreateTime())
                .updateTime(source.getUpdateTime())
                .build();
    }

    private static ChatRoomDO copyRoom(ChatRoomDO source) {
        return ChatRoomDO.builder()
                .id(source.getId())
                .ownerId(source.getOwnerId())
                .title(source.getTitle())
                .agentIds(source.getAgentIds())
                .roomType(source.getRoomType())
                .appTemplate(source.getAppTemplate())
                .appTemplateName(source.getAppTemplateName())
                .activeVersionId(source.getActiveVersionId())
                .createTime(source.getCreateTime())
                .updateTime(source.getUpdateTime())
                .deleted(source.getDeleted())
                .build();
    }

    private static Map<String, Object> extractSetValues(LambdaUpdateWrapper<?> wrapper) {
        String sqlSet = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        if (sqlSet == null || sqlSet.isBlank()) {
            return values;
        }
        Matcher matcher = SET_PATTERN.matcher(sqlSet);
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        return values;
    }

    private static String extractEquality(LambdaUpdateWrapper<?> wrapper, String column) {
        String segment = wrapper.getSqlSegment();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Matcher matcher = SET_PATTERN.matcher(segment == null ? "" : segment);
        while (matcher.find()) {
            if (column.equals(matcher.group(1))) {
                Object value = params.get(matcher.group(2));
                return value == null ? null : String.valueOf(value);
            }
        }
        throw new IllegalStateException("No equality condition on column '" + column + "' in wrapper. sqlSet="
                + wrapper.getSqlSet() + ", sqlSegment=" + segment + ", customSqlSegment="
                + wrapper.getCustomSqlSegment() + ", params=" + params);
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
        }, "app-version-delete-lock-holder");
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
