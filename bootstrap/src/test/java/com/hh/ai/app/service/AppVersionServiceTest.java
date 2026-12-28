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

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppVersionMapper;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Restoring an application version must stop the preview container before swapping the
 * bind-mounted application root, otherwise the running container keeps the host directory in
 * use and the directory move fails (AccessDeniedException on Windows/Docker Desktop).
 */
class AppVersionServiceTest {

    private static final String USER_ID = "user-1";
    private static final String APP_ID = "app-1";

    @TempDir
    Path tempDir;

    private AppPreviewService previewService;
    private AppVersionService versionService;
    private Path appRoot;
    private ChatRoomDO room;
    private AppVersionDO target;

    @BeforeEach
    void setUp() throws Exception {
        previewService = mock(AppPreviewService.class);
        WorkspaceProperties workspaceProperties = new WorkspaceProperties(tempDir.toString());
        appRoot = workspaceProperties.roomPath(USER_ID, APP_ID).resolve("output");
        when(previewService.appRoot(USER_ID, APP_ID)).thenReturn(appRoot);
        when(previewService.roomDir(USER_ID, APP_ID)).thenReturn(workspaceProperties.roomPath(USER_ID, APP_ID));

        versionService = new AppVersionService(
                mock(AppVersionMapper.class),
                mock(ChatRoomMapper.class),
                new AppSnapshotSupport(),
                previewService,
                workspaceProperties,
                new AppProperties());

        // Current application root holds the source of the currently active version (v3).
        Files.createDirectories(appRoot);
        Files.writeString(appRoot.resolve("index.html"), "current-v3");

        // Target version v2 snapshot.
        Path snapshotSource = tempDir.resolve("snapshot-src");
        Files.createDirectories(snapshotSource);
        Files.writeString(snapshotSource.resolve("index.html"), "restored-v2");
        Path snapshotFile = versionService.snapshotFile(USER_ID, APP_ID, 2);
        var snapshot = new AppSnapshotSupport().createSnapshot(snapshotSource, snapshotFile);

        target = AppVersionDO.builder()
                .id("v2")
                .roomId(APP_ID)
                .versionNo(2)
                .snapshotPath(USER_ID + "/" + APP_ID + "/v2.tar.gz")
                .treeHash(snapshot.treeHash())
                .build();

        room = new ChatRoomDO();
        room.setId(APP_ID);
        room.setOwnerId(USER_ID);
    }

    @Test
    void restoreStopsPreviewBeforeSwappingApplicationRoot() throws Exception {
        AtomicBoolean stoppedWhileOldRootStillPresent = new AtomicBoolean(false);
        org.mockito.Mockito.doAnswer(invocation -> {
            stoppedWhileOldRootStillPresent.set(
                    Files.isRegularFile(appRoot.resolve("index.html"))
                            && "current-v3".equals(Files.readString(appRoot.resolve("index.html"))));
            return null;
        }).when(previewService).stopForAppRootReplace(APP_ID);

        versionService.restoreToAppRoot(room, target);

        verify(previewService).stopForAppRootReplace(APP_ID);
        assertThat(stoppedWhileOldRootStillPresent)
                .as("preview must be stopped before the mounted application root is moved aside")
                .isTrue();
        assertThat(Files.readString(appRoot.resolve("index.html"))).isEqualTo("restored-v2");
    }

    @Test
    void restoreKeepsOldRootWhenPreviewCannotBeStopped() throws Exception {
        doThrow(new ServiceException("stop failed", AppErrorCode.APP_SNAPSHOT_FAILED))
                .when(previewService).stopForAppRootReplace(anyString());

        assertThatThrownBy(() -> versionService.restoreToAppRoot(room, target))
                .isInstanceOf(ServiceException.class);

        assertThat(Files.readString(appRoot.resolve("index.html"))).isEqualTo("current-v3");
    }

    @Test
    void draftSnapshotKeepsLatestTwoAndCanBeRestored() throws Exception {
        Files.writeString(appRoot.resolve("index.html"), "draft-1");
        versionService.saveDraftSnapshot(room, "run-1");
        Thread.sleep(20);
        Files.writeString(appRoot.resolve("index.html"), "draft-2");
        versionService.saveDraftSnapshot(room, "run-2");
        Thread.sleep(20);
        Files.writeString(appRoot.resolve("index.html"), "draft-3");
        versionService.saveDraftSnapshot(room, "run-3");

        assertThat(versionService.listDraftRunIds(room)).containsExactly("run-3", "run-2");
        assertThat(versionService.draftExists(USER_ID, APP_ID, "run-3")).isTrue();
        assertThat(versionService.draftExists(USER_ID, APP_ID, "run-1")).isFalse();

        Files.writeString(appRoot.resolve("index.html"), "changed-after-draft");
        assertThat(versionService.restoreDraftToAppRoot(room, "run-3")).isTrue();
        assertThat(Files.readString(appRoot.resolve("index.html"))).isEqualTo("draft-3");
        verify(previewService).stopForAppRootReplace(APP_ID);
    }
}
