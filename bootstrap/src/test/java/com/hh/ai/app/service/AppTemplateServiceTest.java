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
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.app.concurrent.AppLockRegistry;
import com.hh.ai.app.controller.vo.AppTemplateVO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppVersionDO;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.dao.mapper.AppTemplateMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Application template service: snapshot copy + homepage thumbnail on creation, ownership,
 * run/lock guards, and restoring a template snapshot as a new application's project root.
 */
class AppTemplateServiceTest {

    private static final String USER_ID = "user-1";
    private static final String APP_ID = "app-1";
    private static final String TEMPLATE_ID = "tpl-1";
    private static final String VERSION_ID = "ver-1";

    @TempDir
    Path tempDir;

    private AppTemplateMapper templateMapper;
    private AppRunMapper runMapper;
    private AppVersionService versionService;
    private AppPreviewService previewService;
    private AppSnapshotSupport snapshotSupport;
    private AppLockRegistry lockRegistry;
    private WorkspaceProperties workspaceProperties;
    private AppTemplateService service;
    private Path snapshotRoot;
    private ChatRoomDO room;

    @BeforeEach
    void setUp() {
        initTableInfo(AppTemplateDO.class, AppVersionDO.class, ChatRoomDO.class, AppRunDO.class);
        templateMapper = mock(AppTemplateMapper.class);
        runMapper = mock(AppRunMapper.class);
        versionService = mock(AppVersionService.class);
        previewService = mock(AppPreviewService.class);
        snapshotSupport = mock(AppSnapshotSupport.class);
        lockRegistry = new AppLockRegistry();
        workspaceProperties = new WorkspaceProperties(tempDir.toAbsolutePath().normalize().toString());
        service = new AppTemplateService(templateMapper, runMapper, versionService, previewService,
                snapshotSupport, lockRegistry, workspaceProperties);
        snapshotRoot = tempDir.toAbsolutePath().normalize().resolve("_app_versions");
        when(versionService.snapshotRoot()).thenReturn(snapshotRoot);
        when(previewService.roomDir(USER_ID, APP_ID))
                .thenReturn(tempDir.toAbsolutePath().normalize().resolve(USER_ID).resolve(APP_ID));
        when(previewService.artifactsDir(USER_ID, APP_ID))
                .thenReturn(tempDir.toAbsolutePath().normalize().resolve(USER_ID).resolve(APP_ID).resolve("artifacts"));
        Date now = new Date(1_700_000_000_000L);
        room = ChatRoomDO.builder()
                .id(APP_ID).ownerId(USER_ID).title("我的 2048").roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts").activeVersionId(VERSION_ID)
                .createTime(now).updateTime(now).deleted(0).build();
        UserContext.set(LoginUser.builder()
                .userId(USER_ID).username("alice").role("user").avatar("https://example.com/a.png").build());
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void createFromAppCopiesActiveSnapshotCapturesHomepageThumbnailAndPersistsTemplate() throws IOException {
        AppVersionDO active = activeVersion();
        when(versionService.activeVersion(room)).thenReturn(active);
        Path sourceSnapshot = snapshotRoot.resolve("user-1/app-1/v3.tar.gz");
        Files.createDirectories(sourceSnapshot.getParent());
        Files.writeString(sourceSnapshot, "snapshot-bytes");
        when(versionService.resolveSnapshot(active)).thenReturn(sourceSnapshot);
        Path artifact = tempDir.resolve(USER_ID).resolve(APP_ID).resolve("artifacts")
                .resolve("screenshot-desktop-1700000000000.png");
        Files.createDirectories(artifact.getParent());
        Files.writeString(artifact, "png-bytes");
        when(previewService.screenshot(APP_ID, USER_ID, "desktop"))
                .thenReturn("artifacts/screenshot-desktop-1700000000000.png");

        AppTemplateVO vo = service.createFromApp(room, "  我的   模板  ");

        ArgumentCaptor<AppTemplateDO> captor = ArgumentCaptor.forClass(AppTemplateDO.class);
        verify(templateMapper).insert(captor.capture());
        AppTemplateDO saved = captor.getValue();
        assertThat(saved.getUserId()).isEqualTo(USER_ID);
        assertThat(saved.getName()).isEqualTo("我的 模板");
        assertThat(saved.getSourceAppId()).isEqualTo(APP_ID);
        assertThat(saved.getSourceAppName()).isEqualTo("我的 2048");
        assertThat(saved.getSourceVersionId()).isEqualTo(VERSION_ID);
        assertThat(saved.getSourceVersionNo()).isEqualTo(3);
        assertThat(saved.getTreeHash()).isEqualTo("hash-v3");
        assertThat(saved.getFileCount()).isEqualTo(5);
        assertThat(saved.getSizeBytes()).isEqualTo(1234L);
        assertThat(saved.getSnapshotPath()).startsWith("_templates/user-1/").endsWith(".tar.gz");
        assertThat(saved.getThumbnailPath()).isEqualTo("user-1/" + saved.getId() + "/thumbnail.png");

        Path storedSnapshot = service.resolveSnapshot(saved);
        assertThat(storedSnapshot).exists();
        assertThat(Files.readString(storedSnapshot)).isEqualTo("snapshot-bytes");
        Path storedThumbnail = service.resolveThumbnail(saved);
        assertThat(storedThumbnail).exists();
        assertThat(Files.readString(storedThumbnail)).isEqualTo("png-bytes");

        assertThat(vo.getId()).isEqualTo(saved.getId());
        assertThat(vo.getName()).isEqualTo("我的 模板");
        assertThat(vo.getHasThumbnail()).isTrue();
        assertThat(vo.getSourceVersionNo()).isEqualTo(3);
        verify(versionService).ensureActiveFiles(room);
        verify(previewService).screenshot(APP_ID, USER_ID, "desktop");
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void createFromAppFallsBackToTheLatestExistingScreenshotWhenCaptureFails() throws IOException {
        AppVersionDO active = activeVersion();
        when(versionService.activeVersion(room)).thenReturn(active);
        Path sourceSnapshot = snapshotRoot.resolve("user-1/app-1/v3.tar.gz");
        Files.createDirectories(sourceSnapshot.getParent());
        Files.writeString(sourceSnapshot, "snapshot-bytes");
        when(versionService.resolveSnapshot(active)).thenReturn(sourceSnapshot);
        Path artifacts = tempDir.resolve(USER_ID).resolve(APP_ID).resolve("artifacts");
        Files.createDirectories(artifacts);
        Files.writeString(artifacts.resolve("screenshot-desktop-100.png"), "older");
        Files.writeString(artifacts.resolve("screenshot-desktop-200.png"), "newer");
        when(previewService.screenshot(APP_ID, USER_ID, "desktop"))
                .thenThrow(new ServiceException("runtime unavailable", AppErrorCode.APP_RUNTIME_UNAVAILABLE));

        AppTemplateVO vo = service.createFromApp(room, null);

        ArgumentCaptor<AppTemplateDO> captor = ArgumentCaptor.forClass(AppTemplateDO.class);
        verify(templateMapper).insert(captor.capture());
        AppTemplateDO saved = captor.getValue();
        assertThat(saved.getName()).isEqualTo("我的 2048");
        assertThat(vo.getHasThumbnail()).isTrue();
        assertThat(Files.readString(service.resolveThumbnail(saved))).isEqualTo("newer");
    }

    @Test
    void createFromAppStillSucceedsWithoutAThumbnailWhenNoScreenshotIsAvailable() throws IOException {
        AppVersionDO active = activeVersion();
        when(versionService.activeVersion(room)).thenReturn(active);
        Path sourceSnapshot = snapshotRoot.resolve("user-1/app-1/v3.tar.gz");
        Files.createDirectories(sourceSnapshot.getParent());
        Files.writeString(sourceSnapshot, "snapshot-bytes");
        when(versionService.resolveSnapshot(active)).thenReturn(sourceSnapshot);
        when(previewService.screenshot(APP_ID, USER_ID, "desktop"))
                .thenThrow(new ServiceException("runtime unavailable", AppErrorCode.APP_RUNTIME_UNAVAILABLE));

        AppTemplateVO vo = service.createFromApp(room, null);

        ArgumentCaptor<AppTemplateDO> captor = ArgumentCaptor.forClass(AppTemplateDO.class);
        verify(templateMapper).insert(captor.capture());
        assertThat(captor.getValue().getThumbnailPath()).isNull();
        assertThat(vo.getHasThumbnail()).isFalse();
    }

    @Test
    void createFromAppRejectsAnAppWithoutAnActiveVersion() {
        when(versionService.activeVersion(room)).thenReturn(null);

        assertThatThrownBy(() -> service.createFromApp(room, null))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020010"));

        verify(templateMapper, never()).insert(any(AppTemplateDO.class));
        verifyNoInteractions(previewService);
        assertThat(lockRegistry.isLocked(APP_ID)).isFalse();
    }

    @Test
    void createFromAppRejectsWhileARunIsActive() {
        when(runMapper.selectActiveByRoom(APP_ID))
                .thenReturn(AppRunDO.builder().id("run-1").roomId(APP_ID).status("RUNNING").build());

        assertThatThrownBy(() -> service.createFromApp(room, null))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020001"));

        verifyNoInteractions(versionService, previewService, templateMapper);
    }

    @Test
    void restoreTemplateToAppRootRestoresTheSnapshotAndVerifiesItsHash() throws IOException {
        // real snapshot support + real files: template snapshot is restored into the new app root
        AppSnapshotSupport realSupport = new AppSnapshotSupport();
        AppTemplateService realService = new AppTemplateService(templateMapper, runMapper, versionService,
                previewService, realSupport, lockRegistry, workspaceProperties);
        when(versionService.snapshotRoot()).thenReturn(snapshotRoot);
        Path sourceRoot = tempDir.resolve("source-app");
        Files.createDirectories(sourceRoot.resolve("src"));
        Files.writeString(sourceRoot.resolve("index.html"), "<h1>template</h1>");
        Files.writeString(sourceRoot.resolve("src/App.tsx"), "export default function App() { return null; }");
        Path snapshotFile = snapshotRoot.resolve("_templates/user-1/tpl-1.tar.gz");
        var snapshot = realSupport.createSnapshot(sourceRoot, snapshotFile);
        AppTemplateDO template = AppTemplateDO.builder()
                .id("tpl-1").userId(USER_ID).name("模板")
                .snapshotPath("_templates/user-1/tpl-1.tar.gz")
                .treeHash(snapshot.treeHash())
                .fileCount(snapshot.fileCount())
                .sizeBytes(snapshot.sizeBytes())
                .build();
        Path newAppRoot = tempDir.resolve("new-app").resolve("output");

        realService.restoreTemplateToAppRoot(template, newAppRoot);

        assertThat(newAppRoot.resolve("index.html")).hasContent("<h1>template</h1>");
        assertThat(newAppRoot.resolve("src/App.tsx")).hasContent("export default function App() { return null; }");
    }

    @Test
    void restoreTemplateRejectsACorruptedSnapshot() throws IOException {
        AppSnapshotSupport realSupport = new AppSnapshotSupport();
        AppTemplateService realService = new AppTemplateService(templateMapper, runMapper, versionService,
                previewService, realSupport, lockRegistry, workspaceProperties);
        when(versionService.snapshotRoot()).thenReturn(snapshotRoot);
        Path snapshotFile = snapshotRoot.resolve("_templates/user-1/tpl-1.tar.gz");
        Files.createDirectories(snapshotFile.getParent());
        Files.writeString(snapshotFile, "not-a-tar-gz");
        AppTemplateDO template = AppTemplateDO.builder()
                .id("tpl-1").userId(USER_ID).name("模板")
                .snapshotPath("_templates/user-1/tpl-1.tar.gz")
                .treeHash("h")
                .build();

        assertThatThrownBy(() -> realService.restoreTemplateToAppRoot(template, tempDir.resolve("new-app")))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020003"));
    }

    @Test
    void listTemplatesMapsOnlyTheCurrentUsersTemplatesAndThumbnailPresence() throws IOException {
        AppTemplateDO withThumb = AppTemplateDO.builder()
                .id("tpl-1").userId(USER_ID).name("有图模板")
                .sourceVersionNo(2).fileCount(3).sizeBytes(300L)
                .snapshotPath("_templates/user-1/tpl-1.tar.gz").treeHash("h1")
                .thumbnailPath("user-1/tpl-1/thumbnail.png")
                .createTime(new Date(1_000L)).updateTime(new Date(2_000L)).build();
        AppTemplateDO withoutThumb = AppTemplateDO.builder()
                .id("tpl-2").userId(USER_ID).name("无图模板")
                .sourceVersionNo(1).fileCount(2).sizeBytes(200L)
                .snapshotPath("_templates/user-1/tpl-2.tar.gz").treeHash("h2")
                .thumbnailPath("user-1/tpl-2/thumbnail.png")
                .createTime(new Date(500L)).updateTime(new Date(500L)).build();
        Path thumb = service.templateRoot().resolve("user-1/tpl-1/thumbnail.png");
        Files.createDirectories(thumb.getParent());
        Files.writeString(thumb, "png");
        when(templateMapper.selectList(any())).thenReturn(List.of(withThumb, withoutThumb));

        List<AppTemplateVO> result = service.listTemplates();

        assertThat(result).extracting(AppTemplateVO::getId).containsExactly("tpl-1", "tpl-2");
        assertThat(result.get(0).getHasThumbnail()).isTrue();
        assertThat(result.get(1).getHasThumbnail()).isFalse();
        assertThat(result.get(0).getName()).isEqualTo("有图模板");
        assertThat(result.get(0).getSourceVersionNo()).isEqualTo(2);
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("user_id", "ORDER BY create_time DESC");
        assertThat(wrapperValues(captor.getValue())).containsExactly(USER_ID);
    }

    @Test
    void requireOwnedTemplateRejectsMissingTemplatesAndScopesTheQueryToTheCurrentUser() {
        when(templateMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.requireOwnedTemplate(TEMPLATE_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));

        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper).selectOne(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("id =", "user_id =");
        assertThat(wrapperValues(captor.getValue())).containsExactlyInAnyOrder(TEMPLATE_ID, USER_ID);
        assertThatThrownBy(() -> service.requireOwnedTemplate(" "))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008"));
    }

    // ------------------------------------------------------------------
    // Experience page: owned template detail + owner-agnostic lookup for reconciliation
    // ------------------------------------------------------------------

    @Test
    void getTemplateReturnsTheOwnedTemplateAsVO() throws IOException {
        AppTemplateDO template = AppTemplateDO.builder()
                .id(TEMPLATE_ID).userId(USER_ID).name("我的 2048")
                .sourceAppId(APP_ID).sourceAppName("我的 2048")
                .sourceVersionId(VERSION_ID).sourceVersionNo(2)
                .fileCount(4).sizeBytes(100L)
                .snapshotPath("_templates/user-1/tpl-1.tar.gz").treeHash("h1")
                .thumbnailPath("user-1/tpl-1/thumbnail.png")
                .createTime(new Date(1_000L)).updateTime(new Date(2_000L)).build();
        Path thumb = service.templateRoot().resolve("user-1/tpl-1/thumbnail.png");
        Files.createDirectories(thumb.getParent());
        Files.writeString(thumb, "png");
        when(templateMapper.selectOne(any())).thenReturn(template);

        AppTemplateVO vo = service.getTemplate(TEMPLATE_ID);

        assertThat(vo.getId()).isEqualTo(TEMPLATE_ID);
        assertThat(vo.getName()).isEqualTo("我的 2048");
        assertThat(vo.getSourceAppId()).isEqualTo(APP_ID);
        assertThat(vo.getSourceVersionNo()).isEqualTo(2);
        assertThat(vo.getFileCount()).isEqualTo(4);
        assertThat(vo.getHasThumbnail()).isTrue();
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(templateMapper).selectOne(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("id =", "user_id =");
        assertThat(wrapperValues(captor.getValue())).containsExactlyInAnyOrder(TEMPLATE_ID, USER_ID);
    }

    @Test
    void getTemplateRejectsMissingForeignAndBlankIds() {
        when(templateMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.getTemplate(TEMPLATE_ID))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("应用模板不存在或无权访问");
                });
        // Another user's template is filtered out by the owner-scoped query and reported the same
        // way as a missing one (no existence leak).
        assertThatThrownBy(() -> service.getTemplate("someone-elses-template"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));
        // Blank ids are rejected before any query.
        assertThatThrownBy(() -> service.getTemplate("  "))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008"));
        verify(templateMapper, times(2)).selectOne(any());
    }

    @Test
    void findTemplateQueriesByIdWithoutOwnerFilterOrLoggedInUser() {
        AppTemplateDO otherUsersTemplate = AppTemplateDO.builder()
                .id(TEMPLATE_ID).userId("another-user").name("别人的模板")
                .snapshotPath("_templates/another-user/tpl-1.tar.gz").treeHash("h-other")
                .createTime(new Date(1_000L)).updateTime(new Date(1_000L)).build();
        when(templateMapper.selectById(TEMPLATE_ID)).thenReturn(otherUsersTemplate);
        // Startup reconciliation runs without a request user; findTemplate must not need one.
        UserContext.clear();

        AppTemplateDO found = service.findTemplate("  " + TEMPLATE_ID + "  ");

        assertThat(found).isSameAs(otherUsersTemplate);
        verify(templateMapper).selectById(TEMPLATE_ID);
        verify(templateMapper, never()).selectOne(any());
    }

    @Test
    void findTemplateReturnsNullForBlankOrMissingIds() {
        assertThat(service.findTemplate(null)).isNull();
        assertThat(service.findTemplate(" ")).isNull();
        verify(templateMapper, never()).selectById(any());

        when(templateMapper.selectById("missing")).thenReturn(null);
        assertThat(service.findTemplate("missing")).isNull();
        verify(templateMapper).selectById("missing");
    }

    private AppVersionDO activeVersion() {
        return AppVersionDO.builder()
                .id(VERSION_ID).roomId(APP_ID).versionNo(3)
                .summary("完成 2048")
                .snapshotPath("user-1/app-1/v3.tar.gz")
                .treeHash("hash-v3").fileCount(5).sizeBytes(1234L)
                .createTime(new Date()).build();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> wrapperValues(Wrapper wrapper) {
        wrapper.getSqlSegment();
        if (wrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper) {
            return new ArrayList<>(abstractWrapper.getParamNameValuePairs().values());
        }
        return List.of();
    }

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }
}
