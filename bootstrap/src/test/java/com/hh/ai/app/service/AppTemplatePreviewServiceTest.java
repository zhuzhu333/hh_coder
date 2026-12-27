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

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppTemplatePreviewVO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.app.runtime.ContainerSpec;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.support.SnapshotResult;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import org.apache.ibatis.session.ResultHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Template preview lifecycle tests (pure unit tests: no Docker / DB / HTTP).
 *
 * <p>The mapper is an in-memory {@link FakeTemplatePreviewMapper} (ConcurrentHashMap + deep-copied
 * rows) so concurrent single-flight scenarios observe consistent state; template metadata is
 * stubbed through {@link AppTemplateService}; runtime operations go through a Mockito
 * {@link AppRuntimeClient}; the workspace is a real {@code @TempDir} driven by the real
 * {@link AppSnapshotSupport}, {@link AppProperties}, {@link WorkspaceProperties} and
 * {@link AppPreviewPortAllocator}. The executor is either inline (deterministic) or a controllable
 * {@link TestExecutor} (queue / reject / post-task hook) for single-flight and failure tests.</p>
 */
class AppTemplatePreviewServiceTest {

    private static final String OWNER = "user-1";
    private static final String OTHER_USER = "user-2";
    private static final String TPL = "tpl-1";
    private static final String CONTAINER = "hh-tpl-tpl-1";
    private static final String VOLUME = "hh-tpl-tpl-1-modules";
    private static final int FIRST_PORT = 20999;
    private static final int SECOND_PORT = 20998;
    private static final int THIRD_PORT = 20997;
    private static final String A020012 = AppErrorCode.APP_TEMPLATE_UNAVAILABLE.message();
    private static final String A020013 = AppErrorCode.APP_TEMPLATE_PREVIEW_LIMIT.message();
    private static final String DOCKER_DOWN = "应用运行时不可用：未检测到 Docker，请确认 Docker Desktop 已启动";

    @TempDir
    Path tempDir;

    private WorkspaceProperties workspaceProperties;
    private AppProperties properties;
    private AppTemplateService templateService;
    private AppPreviewService appPreviewService;
    private AppRuntimeClient runtime;
    private FakeTemplatePreviewMapper previewMapper;
    private AppPreviewMapper appPreviewMapper;
    private AppSnapshotSupport snapshotSupport;
    private AppPreviewPortAllocator portAllocator;
    private TestExecutor executor;
    private AppTemplatePreviewService service;
    private final Map<String, AppTemplateDO> templates = new ConcurrentHashMap<>();
    private final Map<String, Path> snapshotFiles = new ConcurrentHashMap<>();
    private Path workspaceRoot;

    // ==================================================================
    // Fixture
    // ==================================================================

    @BeforeEach
    void setUp() {
        workspaceRoot = tempDir.resolve("workspace").toAbsolutePath().normalize();
        workspaceProperties = new WorkspaceProperties(workspaceRoot.toString());
        properties = new AppProperties();
        properties.setPreviewPortMin(20000);
        properties.setPreviewPortMax(20999);
        properties.setPreviewHost("");
        properties.setNpmRegistry("");
        properties.setTemplatePreviewMaxCount(4);
        properties.setTemplatePreviewIdleTtl(Duration.ofMinutes(30));
        properties.setNpmInstallTimeout(Duration.ofMinutes(5));
        properties.setContainerStartTimeout(Duration.ofSeconds(60));

        snapshotSupport = new AppSnapshotSupport();
        previewMapper = new FakeTemplatePreviewMapper();
        appPreviewMapper = mock(AppPreviewMapper.class);
        runtime = mock(AppRuntimeClient.class);
        appPreviewService = mock(AppPreviewService.class);
        executor = new TestExecutor();

        when(runtime.isPortFree(anyInt())).thenReturn(true);
        when(runtime.dockerAvailable()).thenReturn(true);
        when(runtime.containerExists(anyString())).thenReturn(false);
        when(runtime.isRunning(anyString())).thenReturn(false);
        when(runtime.createContainer(any(ContainerSpec.class))).thenReturn("cid-1");
        when(runtime.containerId(anyString())).thenReturn("cid-1");
        when(runtime.listManagedContainers(anyString())).thenReturn(List.of());
        when(runtime.listManagedContainers()).thenReturn(List.of());
        when(appPreviewService.isHealthy(anyInt())).thenReturn(true);
        when(appPreviewService.dependencyHash(any(Path.class))).thenReturn("dep-hash");

        templateService = mock(AppTemplateService.class);
        when(templateService.requireOwnedTemplate(any())).thenAnswer(invocation -> {
            String templateId = invocation.getArgument(0);
            if (!StringUtils.hasText(templateId)) {
                throw new ClientException(AppErrorCode.APP_INVALID_REQUEST);
            }
            AppTemplateDO template = templates.get(templateId.trim());
            if (template == null || !OWNER.equals(template.getUserId())) {
                throw new ClientException(AppErrorCode.APP_TEMPLATE_NOT_FOUND);
            }
            return template;
        });
        when(templateService.findTemplate(any())).thenAnswer(invocation -> {
            String templateId = invocation.getArgument(0);
            if (!StringUtils.hasText(templateId)) {
                return null;
            }
            return templates.get(templateId.trim());
        });
        when(templateService.resolveSnapshot(any())).thenAnswer(invocation -> {
            AppTemplateDO template = invocation.getArgument(0);
            return template == null ? null : snapshotFiles.get(template.getId());
        });

        portAllocator = new AppPreviewPortAllocator(appPreviewMapper, previewMapper, runtime, properties);
        service = new AppTemplatePreviewService(templateService, previewMapper, runtime, appPreviewService,
                snapshotSupport, portAllocator, workspaceProperties, properties, executor);
    }

    // ==================================================================
    // Auth / entry
    // ==================================================================

    @Test
    void ensureRejectsBlankTemplateIdWithInvalidRequestAndDoesNothing() {
        assertThatThrownBy(() -> service.ensureTemplatePreview("   "))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008"));

        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        assertThat(freePort()).isEqualTo(FIRST_PORT);
    }

    @Test
    void ensureRejectsMissingOrForeignTemplateWithNotFoundAndDoesNothing() throws IOException {
        registerTemplate("other-tpl", OTHER_USER);

        assertThatThrownBy(() -> service.ensureTemplatePreview("other-tpl"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("应用模板不存在或无权访问");
                });
        assertThatThrownBy(() -> service.ensureTemplatePreview("missing-tpl"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));

        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        assertThat(executor.executeCalls()).isZero();
        assertThat(freePort()).isEqualTo(FIRST_PORT);
    }

    @Test
    void viewRejectsMissingOrForeignTemplateWithNotFoundAndDoesNothing() throws IOException {
        registerTemplate("other-tpl", OTHER_USER);

        assertThatThrownBy(() -> service.viewTemplatePreview("other-tpl"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));
        assertThatThrownBy(() -> service.viewTemplatePreview("missing-tpl"))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));

        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        verifyNoInteractions(appPreviewService);
    }

    // ==================================================================
    // Snapshot missing / corrupt
    // ==================================================================

    @Test
    void ensureWithMissingSnapshotReturnsSyntheticErrorWithoutRowPortOrContainer() throws IOException {
        registerTemplate(TPL, OWNER);
        Files.delete(snapshotFiles.get(TPL));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getTemplateId()).isEqualTo(TPL);
        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("A020012");
        assertThat(vo.getLastError()).isEqualTo(A020012);
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getPort()).isNull();
        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        assertThat(executor.executeCalls()).isZero();
        // No port was reserved: the top of the range is still free.
        assertThat(freePort()).isEqualTo(FIRST_PORT);
    }

    @Test
    void ensureWithMissingSnapshotMarksRunningRowUnavailableRemovesContainerAndRecoversAfterFix()
            throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        AppTemplatePreviewVO first = service.ensureTemplatePreview(TPL);
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(first.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);

        // Snapshot disappears while the preview is RUNNING (and the container is still healthy).
        Files.delete(snapshotFiles.get(TPL));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("A020012");
        assertThat(vo.getLastError()).isEqualTo(A020012);
        // The row keeps its stable port/url for diagnostics/retry, but is ERROR.
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("A020012");
        assertThat(row.getLastError()).isEqualTo(A020012);
        assertThat(row.getContainerId()).isNull();
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        // The running container is removed after the row is marked unavailable.
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        // Workspace is retained (marker still holds the old hash → rebuild once the snapshot is back).
        assertThat(service.previewOutput(TPL)).isDirectory();
        assertThat(marker(TPL)).isEqualTo(template.getTreeHash());
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).stopContainer(anyString());

        // Fix the snapshot (same content → same tree_hash) and retry: same port, RUNNING again.
        // The container was removed while the snapshot was missing, so the retry recreates it.
        when(runtime.containerExists(CONTAINER)).thenReturn(false);
        when(runtime.isRunning(CONTAINER)).thenReturn(false);
        registerTemplate(TPL, OWNER);
        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);

        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        assertThat(retried.getLastError()).isNull();
        assertThat(retried.getErrorCode()).isNull();
        assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get(TPL).getErrorCode()).isNull();
        verify(runtime, times(2)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void ensureWithMissingSnapshotMarksStoppedRowUnavailableWithoutStarting() throws IOException {
        registerTemplate(TPL, OWNER);
        seedRow(TPL, AppConstants.PREVIEW_STATUS_STOPPED, FIRST_PORT, null);
        Files.delete(snapshotFiles.get(TPL));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("A020012");
        assertThat(vo.getLastError()).isEqualTo(A020012);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("A020012");
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isZero();
        assertThat(freePort()).isEqualTo(SECOND_PORT);
    }

    @Test
    void ensureTreatsUnresolvableSnapshotPathAsTemplateUnavailable() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        when(templateService.resolveSnapshot(template))
                .thenThrow(new ServiceException("应用模板快照路径非法", AppErrorCode.APP_SNAPSHOT_FAILED));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("A020012");
        assertThat(vo.getLastError()).isEqualTo(A020012);
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getPort()).isNull();
        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        assertThat(freePort()).isEqualTo(FIRST_PORT);
    }

    @Test
    void corruptSnapshotCleansStagingRemovesOldContainerAndRetrySucceedsAfterRepair() throws IOException {
        registerTemplate(TPL, OWNER);
        Path snapshotFile = snapshotFiles.get(TPL);
        // Corrupt the snapshot archive in place (tree_hash in the template row stays the same).
        Files.writeString(snapshotFile, "this is not a tar.gz archive");
        seedRow(TPL, AppConstants.PREVIEW_STATUS_STOPPED, FIRST_PORT, null);
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("A020012");
        assertThat(vo.getLastError()).isEqualTo(A020012);
        assertThat(vo.getLastError()).doesNotContain(tempDir.toString());
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("A020012");
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        // Staging cleaned, no output/marker created.
        assertThat(listNames(service.previewRoot().resolve(TPL))).noneMatch(name -> name.startsWith("output.staging-"));
        assertThat(service.previewOutput(TPL)).doesNotExist();
        assertThat(executor.executeCalls()).isEqualTo(1);

        // Repair the snapshot and retry: rebuild succeeds on the same persisted port.
        registerTemplate(TPL, OWNER);
        AppTemplatePreviewVO repaired = service.ensureTemplatePreview(TPL);

        assertThat(repaired.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(repaired.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.previewOutput(TPL).resolve("index.html")).hasContent("<h1>v1-tpl-1</h1>");
        assertThat(marker(TPL)).isEqualTo(templates.get(TPL).getTreeHash());
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    // ==================================================================
    // First launch
    // ==================================================================

    @Test
    void publicPreviewModeUsesUrlTemplateForTemplatePreviewAndDisablesHmr() throws IOException {
        registerTemplate(TPL, OWNER);
        properties.setPreviewUrlTemplate("https://{appId}.docs.example.com");
        properties.setPreviewHmrMode("auto");
        properties.setPreviewGatewayToken("shared-token");

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getUrl()).isEqualTo("https://" + TPL + ".docs.example.com");
        assertThat(previewMapper.get(TPL).getPreviewUrl()).isEqualTo("https://" + TPL + ".docs.example.com");
        ArgumentCaptor<ContainerSpec> captor = ArgumentCaptor.forClass(ContainerSpec.class);
        verify(runtime).createContainer(captor.capture());
        assertThat(captor.getValue().isHmrEnabled()).isFalse();
        assertThat(captor.getValue().toDockerArgs())
                .containsSubsequence("-e", "VITE_HMR_PORT=", "-e", "HH_PREVIEW_HMR=off");
    }

    @Test
    void firstEnsureAllocatesHighPortRestoresWorkspaceAndStartsContainerWithExpectedSpec() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        properties.setNpmRegistry("https://registry.npmmirror.com");
        // Simulate Docker creating the empty node_modules mount point inside the bind mount.
        when(runtime.createContainer(any(ContainerSpec.class))).thenAnswer(invocation -> {
            ContainerSpec spec = invocation.getArgument(0);
            Files.createDirectories(spec.getAppRoot().resolve("node_modules"));
            return "cid-1";
        });
        // Unrelated data that must never be touched by the experience path.
        Path snapshotFile = snapshotFiles.get(TPL);
        byte[] snapshotBytes = Files.readAllBytes(snapshotFile);
        Path thumbnail = workspaceRoot.resolve("_app_templates").resolve(OWNER).resolve(TPL).resolve("thumbnail.png");
        Files.createDirectories(thumbnail.getParent());
        Files.writeString(thumbnail, "png-bytes");
        Path appData = workspaceRoot.resolve(OWNER).resolve("app-1").resolve("output").resolve("keep.txt");
        Files.createDirectories(appData.getParent());
        Files.writeString(appData, "user app data");

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getTemplateId()).isEqualTo(TPL);
        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(vo.getLastError()).isNull();
        assertThat(vo.getErrorCode()).isNull();
        assertThat(executor.executeCalls()).isEqualTo(1);

        // --- ContainerSpec assertions -------------------------------------------------------
        ArgumentCaptor<ContainerSpec> specCaptor = ArgumentCaptor.forClass(ContainerSpec.class);
        verify(runtime).createContainer(specCaptor.capture());
        ContainerSpec spec = specCaptor.getValue();
        assertThat(spec.getContainerName()).isEqualTo(CONTAINER);
        assertThat(spec.getKind()).isEqualTo(AppConstants.TEMPLATE_PREVIEW_KIND);
        assertThat(spec.getAppId()).isEqualTo(TPL);
        assertThat(spec.getUserId()).isEqualTo(OWNER);
        assertThat(spec.getImage()).isEqualTo(properties.getRuntimeImage());
        assertThat(spec.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(spec.getContainerPort()).isEqualTo(5173);
        assertThat(spec.getHmrPort()).isEqualTo(FIRST_PORT);
        assertThat(spec.getAppRoot()).isEqualTo(service.previewOutput(TPL).toAbsolutePath().normalize());
        assertThat(spec.getNodeModulesVolume()).isEqualTo(VOLUME);
        assertThat(spec.getMemoryMb()).isEqualTo(properties.getMemoryMb());
        assertThat(spec.getCpuCount()).isEqualTo(properties.getCpuCount());
        assertThat(spec.getPidsLimit()).isEqualTo(properties.getPidsLimit());
        assertThat(spec.getEgressMode()).isEqualTo("public");
        assertThat(spec.getCapAdd()).containsExactly("NET_ADMIN");
        assertThat(spec.getExtraEnv()).containsEntry("NPM_CONFIG_REGISTRY", "https://registry.npmmirror.com");
        List<String> dockerArgs = spec.toDockerArgs();
        assertThat(dockerArgs).containsSubsequence("--name", CONTAINER);
        assertThat(dockerArgs).containsSubsequence("--label", "hh.app.managed=true");
        assertThat(dockerArgs).containsSubsequence("--label", "hh.app.id=" + TPL);
        assertThat(dockerArgs).containsSubsequence("--label", "hh.app.user=" + OWNER);
        assertThat(dockerArgs).containsSubsequence("--label", "hh.app.kind=template-preview");
        assertThat(dockerArgs).containsSubsequence("-p", "127.0.0.1:" + FIRST_PORT + ":5173");
        assertThat(dockerArgs).containsSubsequence("-v",
                service.previewOutput(TPL).toAbsolutePath().normalize() + ":/app");
        assertThat(dockerArgs).containsSubsequence("-v", VOLUME + ":/app/node_modules");
        assertThat(dockerArgs).containsSubsequence("-e", "VITE_HMR_PORT=" + FIRST_PORT);
        assertThat(dockerArgs).containsSubsequence("-e", "APP_PORT=5173");
        assertThat(dockerArgs).containsSubsequence("-e", "HH_EGRESS_MODE=public");
        assertThat(dockerArgs).containsSubsequence("-e", "NPM_CONFIG_REGISTRY=https://registry.npmmirror.com");
        assertThat(dockerArgs).containsSubsequence("--memory", properties.getMemoryMb() + "m");
        assertThat(dockerArgs).contains("--cap-add=NET_ADMIN");

        // --- Row assertions -----------------------------------------------------------------
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getTemplateId()).isEqualTo(TPL);
        assertThat(row.getProvider()).isEqualTo(AppConstants.PREVIEW_PROVIDER_DOCKER);
        assertThat(row.getContainerName()).isEqualTo(CONTAINER);
        assertThat(row.getContainerId()).isEqualTo("cid-1");
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(row.getPreviewUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getTreeHash()).isEqualTo(template.getTreeHash());
        assertThat(row.getDependencyHash()).isEqualTo("dep-hash");
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getLastActiveTime()).isNotNull();
        assertThat(previewMapper.rowCount()).isEqualTo(1);
        assertThat(service.previewRow(TPL).getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(service.containerNameFor(TPL)).isEqualTo(CONTAINER);
        assertThat(service.volumeNameFor(TPL)).isEqualTo(VOLUME);

        // --- Workspace assertions -----------------------------------------------------------
        assertThat(service.previewRoot()).isEqualTo(workspaceRoot.resolve("_template_previews"));
        assertThat(service.previewOutput(TPL)).isEqualTo(workspaceRoot.resolve("_template_previews").resolve(TPL).resolve("output"));
        assertThat(service.previewOutput(TPL).resolve("index.html")).hasContent("<h1>v1-tpl-1</h1>");
        assertThat(service.previewOutput(TPL).resolve("package.json")).exists();
        assertThat(service.previewOutput(TPL).resolve("src/App.tsx")).exists();
        assertThat(marker(TPL)).isEqualTo(template.getTreeHash());
        // Docker's empty node_modules mount point is removed once the preview is healthy.
        assertThat(service.previewOutput(TPL).resolve("node_modules")).doesNotExist();
        assertThat(service.previewRoot().resolve(TPL).resolve(".tree-hash")).exists();

        // --- Read-only boundary: snapshot / thumbnail / app data untouched ------------------
        assertThat(snapshotFile).exists();
        assertThat(Files.readAllBytes(snapshotFile)).isEqualTo(snapshotBytes);
        assertThat(thumbnail).exists();
        assertThat(Files.readString(thumbnail)).isEqualTo("png-bytes");
        assertThat(appData).exists();
        assertThat(Files.readString(appData)).isEqualTo("user app data");
        // The experience path only writes the preview row (no app rows / app data).
        assertThat(previewMapper.insertCalls()).isEqualTo(1);
    }

    @Test
    void ensureNormalizesLegacyRowMissingContainerNamePreviewUrlAndPort() throws IOException {
        registerTemplate(TPL, OWNER);
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        AppTemplatePreviewDO legacy = AppTemplatePreviewDO.builder()
                .templateId(TPL)
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .lastActiveTime(old)
                .createTime(old)
                .updateTime(old)
                .build();
        previewMapper.put(legacy);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getContainerName()).isEqualTo(CONTAINER);
        assertThat(row.getProvider()).isEqualTo(AppConstants.PREVIEW_PROVIDER_DOCKER);
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(row.getPreviewUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        ArgumentCaptor<ContainerSpec> spec = ArgumentCaptor.forClass(ContainerSpec.class);
        verify(runtime).createContainer(spec.capture());
        assertThat(spec.getValue().getHostPort()).isEqualTo(FIRST_PORT);
        // The reserved port was released after persisting: only the row now holds 20999.
        assertThat(freePort()).isEqualTo(SECOND_PORT);
    }

    // ==================================================================
    // RUNNING reuse / self-heal
    // ==================================================================

    @Test
    void ensureReusesHealthyRunningPreviewAndRenewsLastActive() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(oldActive));
        Date oldUpdate = previewMapper.get(TPL).getUpdateTime();
        assertThat(oldUpdate).isNotNull();

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getLastActiveTime()).isAfter(oldActive);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        assertThat(executor.executeCalls()).isEqualTo(1);
        // No workspace rebuild: existing output content is preserved.
        assertThat(service.previewOutput(TPL).resolve("index.html")).hasContent("<h1>v1-tpl-1</h1>");
    }

    @Test
    void ensureReturnsLatestStateWithoutOverwriteWhenRowChangesDuringHealthProbe() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(oldActive));
        when(appPreviewService.isHealthy(FIRST_PORT)).thenAnswer(invocation -> {
            // While the out-of-lock probe is running, another path stops the preview.
            previewMapper.mutate(TPL, row -> row.setStatus(AppConstants.PREVIEW_STATUS_STOPPED));
            return true;
        });

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(row.getLastActiveTime()).isEqualTo(oldActive);
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).stopContainer(anyString());
    }

    @Test
    void ensureSelfHealsUnhealthyRunningPreviewByRestartingContainer() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Path keep = service.previewOutput(TPL).resolve("keep.txt");
        Files.writeString(keep, "runtime state");
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        // 1st probe (before lock) unhealthy; 2nd check inside runStart unhealthy → restart;
        // 3rd probe inside awaitHealthy healthy.
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false, false, true);
        doAnswer(invocation -> {
            // The row must already be STARTING before the background task touches Docker.
            assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
            return null;
        }).when(runtime).restartContainer(CONTAINER);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        verify(runtime, times(1)).restartContainer(CONTAINER);
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(2);
        assertThat(keep).exists();
        assertThat(marker(TPL)).isEqualTo(templates.get(TPL).getTreeHash());
    }

    @Test
    void ensureRebuildsWorkspaceAndContainerWhenTemplateTreeHashChanges() throws IOException {
        AppTemplateDO v1 = registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.previewOutput(TPL).resolve("index.html")).hasContent("<h1>v1-tpl-1</h1>");

        AppTemplateDO v2 = registerTemplate(TPL, OWNER, "v2-tpl-1");
        assertThat(v2.getTreeHash()).isNotEqualTo(v1.getTreeHash());

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).as("the persisted port (origin) must stay stable across rebuilds")
                .isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getTreeHash()).isEqualTo(v2.getTreeHash());
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(service.previewOutput(TPL).resolve("index.html")).hasContent("<h1>v2-tpl-1</h1>");
        assertThat(marker(TPL)).isEqualTo(v2.getTreeHash());
        verify(runtime, times(2)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        ArgumentCaptor<ContainerSpec> specs = ArgumentCaptor.forClass(ContainerSpec.class);
        verify(runtime, times(2)).createContainer(specs.capture());
        assertThat(specs.getAllValues()).extracting(ContainerSpec::getHostPort)
                .containsExactly(FIRST_PORT, FIRST_PORT);
        assertThat(executor.executeCalls()).isEqualTo(2);
        // Old output directory was swapped out and removed; no staging/old leftovers.
        assertThat(listNames(service.previewRoot().resolve(TPL)))
                .noneMatch(name -> name.startsWith("output.old-") || name.startsWith("output.staging-"));
        // The new snapshot remains the only source of truth and is never modified.
        assertThat(Files.readAllBytes(snapshotFiles.get(TPL))).isNotEmpty();
    }

    @Test
    void ensureStartsStoppedContainerWithoutRebuildingWorkspace() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Path keep = service.previewOutput(TPL).resolve("keep.txt");
        Files.writeString(keep, "state kept across stop/start");
        previewMapper.mutate(TPL, row -> {
            row.setStatus(AppConstants.PREVIEW_STATUS_STOPPED);
            row.setLastActiveTime(new Date(System.currentTimeMillis() - 600_000L));
        });
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(false);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getLastError()).isNull();
        verify(runtime, times(1)).startContainer(CONTAINER);
        verify(runtime, never()).restartContainer(anyString());
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(keep).exists();
        assertThat(marker(TPL)).isEqualTo(templates.get(TPL).getTreeHash());
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    @Test
    void ensureRecreatesMissingContainerWhenWorkspaceIsReady() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Path keep = service.previewOutput(TPL).resolve("keep.txt");
        Files.writeString(keep, "state kept across container recreation");
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(new Date(System.currentTimeMillis() - 600_000L)));
        when(runtime.containerExists(CONTAINER)).thenReturn(false);
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false, true);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        verify(runtime, times(2)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        assertThat(keep).exists();
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    @Test
    void ensureRestartsHealthyContainerWhenDependencyHashChanged() throws IOException {
        registerTemplate(TPL, OWNER);
        AtomicInteger depCalls = new AtomicInteger();
        when(appPreviewService.dependencyHash(any(Path.class)))
                .thenAnswer(invocation -> depCalls.incrementAndGet() == 1 ? "dep-hash" : "dep-hash-2");
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get(TPL).getDependencyHash()).isEqualTo("dep-hash");
        // Simulate a stale STOPPED row while the container itself is still running and healthy.
        previewMapper.mutate(TPL, row -> row.setStatus(AppConstants.PREVIEW_STATUS_STOPPED));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(true);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getDependencyHash()).isEqualTo("dep-hash-2");
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, times(1)).restartContainer(CONTAINER);
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    @Test
    void ensureFailsWithRuntimeUnavailableWhenDockerIsUnavailableThenRetriesSuccessfully() throws IOException {
        registerTemplate(TPL, OWNER);
        when(runtime.dockerAvailable()).thenReturn(false);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).contains("未检测到 Docker");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
        assertThat(row.getLastError()).contains("未检测到 Docker");
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        // No staging/output left behind: the workspace is only swapped in when Docker is usable.
        assertThat(listNames(service.previewRoot().resolve(TPL))).noneMatch(name -> name.startsWith("output"));
        assertThat(executor.executeCalls()).isEqualTo(1);

        // Docker becomes available: retry reuses the persisted port and succeeds.
        when(runtime.dockerAvailable()).thenReturn(true);
        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);

        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getErrorCode()).isNull();
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    @Test
    void ensureHealthTimeoutMarksRuntimeErrorRemovesCreatedContainerAndRetrySucceeds() throws IOException {
        registerTemplate(TPL, OWNER);
        properties.setNpmInstallTimeout(Duration.ofMillis(80));
        properties.setContainerStartTimeout(Duration.ofMillis(80));
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).contains("模板预览启动超时").contains(CONTAINER).contains(String.valueOf(FIRST_PORT));
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
        assertThat(row.getLastError()).isEqualTo(vo.getLastError());
        // The created container is removed after the health timeout: ERROR rows hold no container.
        InOrder order = inOrder(runtime);
        order.verify(runtime).createContainer(any(ContainerSpec.class));
        order.verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        // Workspace and marker were swapped in before the container start, so the retry only
        // needs to start the container (no re-extract).
        assertThat(service.previewOutput(TPL)).isDirectory();
        assertThat(marker(TPL)).isEqualTo(templates.get(TPL).getTreeHash());

        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(true);
        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);

        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        verify(runtime, times(2)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    @Test
    void ensureContainerCreateFailureMapsToRuntimeUnavailableWithPortOccupiedHint() throws IOException {
        registerTemplate(TPL, OWNER);
        when(runtime.createContainer(any(ContainerSpec.class))).thenThrow(new ServiceException(
                "docker run failed: Bind for 127.0.0.1:" + FIRST_PORT + " failed: port is already allocated",
                AppErrorCode.APP_RUNTIME_UNAVAILABLE));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).contains("模板预览容器创建失败").contains("预览端口已被占用");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
        InOrder order = inOrder(runtime);
        order.verify(runtime).createContainer(any(ContainerSpec.class));
        order.verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        assertThat(executor.executeCalls()).isEqualTo(1);

        // A later retry recovers on the same port.
        when(runtime.createContainer(any(ContainerSpec.class))).thenReturn("cid-2");
        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);
        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
    }

    @Test
    void ensureContainerCreateFailureForMissingImageNamesTheRuntimeImage() throws IOException {
        registerTemplate(TPL, OWNER);
        when(runtime.createContainer(any(ContainerSpec.class))).thenThrow(
                new RuntimeException("Unable to find image '" + properties.getRuntimeImage() + "' locally"));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).contains("模板预览容器创建失败")
                .contains("应用运行时镜像不存在，请先构建 " + properties.getRuntimeImage());
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
    }

    // ==================================================================
    // Single flight / claims
    // ==================================================================

    @Test
    void tenConcurrentEnsuresSubmitSingleTaskAndCreateSingleContainer() throws Exception {
        registerTemplate(TPL, OWNER);
        executor.queueMode();
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AppTemplatePreviewVO>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return service.ensureTemplatePreview(TPL);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<AppTemplatePreviewVO> future : futures) {
                AppTemplatePreviewVO vo = future.get(10, TimeUnit.SECONDS);
                assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
                assertThat(vo.getTemplateId()).isEqualTo(TPL);
                assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
                assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
                assertThat(vo.getLastError()).isNull();
                assertThat(vo.getErrorCode()).isNull();
            }
            assertThat(previewMapper.rowCount()).isEqualTo(1);
            assertThat(executor.executeCalls()).as("10 concurrent ensures must submit exactly one task")
                    .isEqualTo(1);
            assertThat(executor.queuedCount()).isEqualTo(1);
            assertThat(executor.inlineTaskRuns()).as("the queued task has not run yet").isZero();
            verify(runtime, never()).createContainer(any(ContainerSpec.class));
            assertThat(inFlightMap(service)).containsKey(TPL);

            executor.runQueued();

            assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(previewMapper.get(TPL).getHostPort()).isEqualTo(FIRST_PORT);
            verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
            assertThat(inFlightMap(service)).doesNotContainKey(TPL);

            AppTemplatePreviewVO reused = service.ensureTemplatePreview(TPL);
            assertThat(reused.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(reused.getPort()).isEqualTo(FIRST_PORT);
            assertThat(executor.executeCalls()).isEqualTo(1);
            verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void startingWithClaimIsNeverTakenOverEvenWhenLastActiveIsVeryOld() throws IOException {
        registerTemplate(TPL, OWNER);
        executor.queueMode();
        AppTemplatePreviewVO first = service.ensureTemplatePreview(TPL);
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        // Even a day-old last_active_time must not expire a live claim (no age-based takeover).
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(new Date(System.currentTimeMillis() - 86_400_000L)));

        AppTemplatePreviewVO second = service.ensureTemplatePreview(TPL);

        assertThat(second.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(second.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewVO viewed = service.viewTemplatePreview(TPL);
        assertThat(viewed.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(viewed.getPort()).isEqualTo(FIRST_PORT);
        assertThat(executor.executeCalls()).isEqualTo(1);
        assertThat(executor.queuedCount()).isEqualTo(1);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).containsKey(TPL);

        executor.runQueued();

        assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(1);
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
    }

    @Test
    void staleStartingRowWithoutLocalClaimIsTakenOverImmediately() throws IOException {
        registerTemplate(TPL, OWNER);
        seedRow(TPL, AppConstants.PREVIEW_STATUS_STARTING, FIRST_PORT, null);
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getContainerName()).isEqualTo(CONTAINER);
        assertThat(row.getTreeHash()).isEqualTo(templates.get(TPL).getTreeHash());
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
    }

    @Test
    void newRowDuplicateKeyRaceReusesTheRacedRowAndReleasesTheReservedPort() throws IOException {
        registerTemplate(TPL, OWNER);
        Date now = new Date();
        AppTemplatePreviewDO raced = AppTemplatePreviewDO.builder()
                .templateId(TPL)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .containerName(CONTAINER)
                .hostPort(SECOND_PORT)
                .previewUrl("http://127.0.0.1:" + SECOND_PORT)
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .lastActiveTime(now)
                .createTime(now)
                .updateTime(now)
                .build();
        // First insert collides on the primary key; the racing writer's row is visible on re-read.
        previewMapper.failNextInsertsWithDuplicateKey(1, () -> previewMapper.put(raced));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(SECOND_PORT);
        assertThat(previewMapper.rowCount()).isEqualTo(1);
        assertThat(previewMapper.insertCalls()).isEqualTo(1);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getHostPort()).isEqualTo(SECOND_PORT);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        ArgumentCaptor<ContainerSpec> spec = ArgumentCaptor.forClass(ContainerSpec.class);
        verify(runtime).createContainer(spec.capture());
        assertThat(spec.getValue().getHostPort()).isEqualTo(SECOND_PORT);
        // The reservation for the first candidate port (20999) was released on the duplicate:
        // only the raced row's 20998 is persisted, so 20999 is the next free template port.
        assertThat(portAllocator.allocateForTemplate()).isEqualTo(FIRST_PORT);
        portAllocator.release(FIRST_PORT);
        assertThat(executor.executeCalls()).isEqualTo(1);
    }

    @Test
    void newRowPortConflictRetriesWithTheNextPortAndSucceeds() throws IOException {
        registerTemplate(TPL, OWNER);
        // The first insert collides on host_port: another preview row already holds 20999, so the
        // retry must move on to 20998 while 20999 stays used by the other row.
        previewMapper.failNextInsertsWithDuplicateKey(1,
                () -> previewMapper.put(otherRow("tpl-other", FIRST_PORT)));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getPort()).isEqualTo(SECOND_PORT);
        assertThat(previewMapper.insertCalls()).isEqualTo(2);
        assertThat(previewMapper.get(TPL).getHostPort()).isEqualTo(SECOND_PORT);
        assertThat(previewMapper.get("tpl-other").getHostPort()).isEqualTo(FIRST_PORT);
        // 20999 is persisted by the other row and 20998 by this attempt → next free is 20997.
        assertThat(portAllocator.allocateForTemplate()).isEqualTo(THIRD_PORT);
        portAllocator.release(THIRD_PORT);
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void newRowPortConflictExhaustsAttemptsAndReturnsRuntimeError() throws IOException {
        registerTemplate(TPL, OWNER);
        // Each attempt collides with a row that already owns the candidate port (20999, 20998,
        // 20997): 3 attempts in total, then the request gives up with ERROR/B020001.
        AtomicInteger conflicts = new AtomicInteger();
        previewMapper.failNextInsertsWithDuplicateKey(3, () -> {
            int conflict = conflicts.incrementAndGet();
            previewMapper.put(otherRow("tpl-other-" + conflict, 21000 - conflict));
        });

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).isEqualTo("模板预览启动失败，请重试");
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getPort()).isNull();
        assertThat(previewMapper.get(TPL)).isNull();
        assertThat(previewMapper.rowCount()).isEqualTo(3);
        assertThat(previewMapper.insertCalls()).isEqualTo(3);
        assertThat(executor.executeCalls()).isZero();
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        // 20999..20997 are held by the other rows, so the next free template port is 20996.
        assertThat(freePort()).isEqualTo(20996);
    }

    @Test
    void executeRejectedBeforeSubmitRollsBackNewRowAndClearsClaimThenRetrySucceeds() throws IOException {
        registerTemplate(TPL, OWNER);
        executor.rejectNext(new RejectedExecutionException("pool full"));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020005");
        assertThat(vo.getLastError()).isEqualTo("模板预览启动失败，请重试");
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getPort()).isNull();
        assertThat(previewMapper.rowCount()).as("a freshly created row is rolled back").isZero();
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(freePort()).isEqualTo(FIRST_PORT);

        // Retry (executor recovered) works and does not stay stuck in STARTING.
        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);

        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.rowCount()).isEqualTo(1);
        assertThat(executor.executeCalls()).isEqualTo(2);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void executeRejectedForExistingRowMarksRuntimeErrorRemovesContainerAndKeepsPort() throws IOException {
        registerTemplate(TPL, OWNER);
        seedRow(TPL, AppConstants.PREVIEW_STATUS_STOPPED, FIRST_PORT, null);
        executor.rejectNext(new RejectedExecutionException("pool full"));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020005");
        assertThat(vo.getLastError()).isEqualTo("模板预览启动失败，请重试");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020005");
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
        assertThat(executor.executeCalls()).isEqualTo(1);

        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);
        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void enforceCapacityDatabaseFailureRollsBackNewRowAndClearsClaim() throws IOException {
        registerTemplate(TPL, OWNER);
        // selectList call #1 is the allocator scanning the template table; call #2 is enforceCapacity.
        previewMapper.failSelectListAtCall(2);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020005");
        assertThat(vo.getLastError()).isEqualTo("模板预览启动失败，请重试");
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getPort()).isNull();
        assertThat(previewMapper.rowCount()).isZero();
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
        assertThat(executor.executeCalls()).isZero();
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(freePort()).isEqualTo(FIRST_PORT);

        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);
        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void enforceCapacityDatabaseFailureMarksExistingRowErrorAndRemovesContainer() throws IOException {
        registerTemplate(TPL, OWNER);
        seedRow(TPL, AppConstants.PREVIEW_STATUS_STOPPED, FIRST_PORT, null);
        // The row already has a port, so the first selectList call is enforceCapacity itself.
        previewMapper.failSelectListAtCall(1);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020005");
        assertThat(vo.getLastError()).isEqualTo("模板预览启动失败，请重试");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020005");
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
        assertThat(executor.executeCalls()).isZero();

        AppTemplatePreviewVO retried = service.ensureTemplatePreview(TPL);
        assertThat(retried.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(retried.getPort()).isEqualTo(FIRST_PORT);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void settleClaimFailureDoesNotOverrideStateWhenTheClaimWasAlreadyReplaced() throws IOException {
        registerTemplate(TPL, OWNER);
        // While the task is being submitted another path replaces the claim and converges the row
        // to RUNNING; the rejected-submit settlement must not overwrite or delete that state.
        executor.rejectNext(new RejectedExecutionException("rejected"), () -> {
            inFlightMap(service).put(TPL, 424242L);
            previewMapper.mutate(TPL, row -> {
                row.setStatus(AppConstants.PREVIEW_STATUS_RUNNING);
                row.setTreeHash(templates.get(TPL).getTreeHash());
                row.setLastActiveTime(new Date());
            });
        });

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.rowCount()).isEqualTo(1);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(inFlightMap(service)).containsEntry(TPL, 424242L);
        assertThat(executor.executeCalls()).isEqualTo(1);
    }

    @Test
    void postSubmitReadbackFailureOnlyWarnsAndReturnsTheLocalRowWithoutMarkingError() throws IOException {
        registerTemplate(TPL, OWNER);
        // The inline task completes (RUNNING, claim removed), then the post-submit read-back blows up.
        executor.afterTask(() -> previewMapper.failNextSelectById());

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        // The local row snapshot (STARTING) is returned; the task owns the final state.
        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(vo.getLastError()).isNull();
        assertThat(vo.getErrorCode()).isNull();
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).stopContainer(anyString());
    }

    // ==================================================================
    // Read-only observation (refresh=false)
    // ==================================================================

    @Test
    void viewWithoutRowReturnsSyntheticStoppedWithoutCreatingRowOrPort() throws IOException {
        registerTemplate(TPL, OWNER);

        AppTemplatePreviewVO vo = service.viewTemplatePreview(TPL);

        assertThat(vo.getTemplateId()).isEqualTo(TPL);
        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(vo.getUrl()).isNull();
        assertThat(vo.getPort()).isNull();
        assertThat(vo.getLastError()).isNull();
        assertThat(vo.getErrorCode()).isNull();
        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        verifyNoInteractions(appPreviewService);
        assertThat(executor.executeCalls()).isZero();
        assertThat(freePort()).isEqualTo(FIRST_PORT);
    }

    @Test
    void viewRunningHealthyPreviewRenewsLastActive() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(oldActive));
        int updatesBefore = previewMapper.updateCalls();

        AppTemplatePreviewVO vo = service.viewTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getLastError()).isNull();
        assertThat(vo.getErrorCode()).isNull();
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastActiveTime()).isAfter(oldActive);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore + 1);
        assertThat(executor.executeCalls()).isEqualTo(1);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
    }

    @Test
    void viewRunningUnhealthyReturnsTransientErrorWithoutPersistingThenEnsureRecovers() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(oldActive));
        int updatesBefore = previewMapper.updateCalls();
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false);

        AppTemplatePreviewVO vo = service.viewTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).isEqualTo("模板预览健康检查失败，请点击重试恢复");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        assertThat(vo.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        // Transient only: the row stays RUNNING with no error and no renewal write.
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getLastActiveTime()).isEqualTo(oldActive);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);
        assertThat(executor.executeCalls()).isEqualTo(1);
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);

        // ensure (refresh=true) is the recovery path: unhealthy RUNNING → STARTING → restart → RUNNING.
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false, true);
        AppTemplatePreviewVO recovered = service.ensureTemplatePreview(TPL);

        assertThat(recovered.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(recovered.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get(TPL).getLastError()).isNull();
        verify(runtime, times(2)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(2);
    }

    @Test
    void viewRunningWithStaleWorkspaceReturnsTransientStoppedWithoutPersisting() throws IOException {
        AppTemplateDO v1 = registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(oldActive));
        int updatesBefore = previewMapper.updateCalls();

        // Template updated: the row still points at the old tree_hash/workspace.
        AppTemplateDO v2 = registerTemplate(TPL, OWNER, "v2-tpl-1");
        assertThat(v2.getTreeHash()).isNotEqualTo(v1.getTreeHash());
        AppTemplatePreviewVO staleByHash = service.viewTemplatePreview(TPL);

        assertThat(staleByHash.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(staleByHash.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(staleByHash.getPort()).isEqualTo(FIRST_PORT);
        assertThat(staleByHash.getLastError()).isNull();
        assertThat(staleByHash.getErrorCode()).isNull();
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getTreeHash()).isEqualTo(v1.getTreeHash());
        assertThat(row.getLastActiveTime()).isEqualTo(oldActive);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);
        assertThat(executor.executeCalls()).isEqualTo(1);

        // "Continue experience" → ensure rebuilds the workspace and container on the same port.
        AppTemplatePreviewVO rebuilt = service.ensureTemplatePreview(TPL);
        assertThat(rebuilt.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(rebuilt.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getTreeHash()).isEqualTo(v2.getTreeHash());
        assertThat(marker(TPL)).isEqualTo(v2.getTreeHash());

        // Same tree_hash but the workspace marker is broken → transient STOPPED again.
        Date activeAfterRebuild = previewMapper.get(TPL).getLastActiveTime();
        updatesBefore = previewMapper.updateCalls();
        Files.writeString(service.previewRoot().resolve(TPL).resolve(".tree-hash"), "corrupted-marker");
        AppTemplatePreviewVO staleByMarker = service.viewTemplatePreview(TPL);

        assertThat(staleByMarker.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(staleByMarker.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get(TPL).getLastActiveTime()).isEqualTo(activeAfterRebuild);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);
    }

    @Test
    void viewStartingUsesClaimPresenceAndStaleStartingReturnsTransientTimeout() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        executor.queueMode();
        AppTemplatePreviewVO first = service.ensureTemplatePreview("tpl-1");
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(System.currentTimeMillis() - 3_600_000L)));
        int updatesBefore = previewMapper.updateCalls();

        // STARTING with a live local claim → STARTING, no write, no age expiry.
        AppTemplatePreviewVO inFlightView = service.viewTemplatePreview("tpl-1");
        assertThat(inFlightView.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(inFlightView.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);

        // STARTING without a local claim (restart/crash residue) → transient timeout error.
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_STARTING, SECOND_PORT, null);
        updatesBefore = previewMapper.updateCalls();
        AppTemplatePreviewVO stale = service.viewTemplatePreview("tpl-2");
        assertThat(stale.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(stale.getErrorCode()).isEqualTo("B020001");
        assertThat(stale.getLastError()).isEqualTo("模板预览启动超时，请点击重试");
        assertThat(stale.getPort()).isEqualTo(SECOND_PORT);
        assertThat(stale.getUrl()).isEqualTo("http://127.0.0.1:" + SECOND_PORT);
        AppTemplatePreviewDO staleRow = previewMapper.get("tpl-2");
        assertThat(staleRow.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(staleRow.getLastError()).isNull();
        assertThat(staleRow.getErrorCode()).isNull();
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);

        // Retry through ensure takes over the stale row immediately (new claim + task).
        AppTemplatePreviewVO takeover = service.ensureTemplatePreview("tpl-2");
        assertThat(takeover.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(takeover.getPort()).isEqualTo(SECOND_PORT);
        assertThat(executor.executeCalls()).isEqualTo(2);
        assertThat(executor.queuedCount()).isEqualTo(2);

        executor.runQueued();

        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-1").getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get("tpl-2").getHostPort()).isEqualTo(SECOND_PORT);
        verify(runtime, times(2)).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).isEmpty();
    }

    @Test
    void viewStoppedAndErrorRowsAreReturnedAsIsWithoutSideEffects() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_STOPPED, FIRST_PORT, null);
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(old));
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_ERROR, SECOND_PORT, null);
        previewMapper.mutate("tpl-2", row -> {
            row.setLastActiveTime(old);
            row.setErrorCode("B020001");
            row.setLastError("运行时不可用");
        });
        int updatesBefore = previewMapper.updateCalls();

        AppTemplatePreviewVO stopped = service.viewTemplatePreview("tpl-1");
        AppTemplatePreviewVO errored = service.viewTemplatePreview("tpl-2");

        assertThat(stopped.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(stopped.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(stopped.getPort()).isEqualTo(FIRST_PORT);
        assertThat(stopped.getLastError()).isNull();
        assertThat(stopped.getErrorCode()).isNull();
        assertThat(errored.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(errored.getErrorCode()).isEqualTo("B020001");
        assertThat(errored.getLastError()).isEqualTo("运行时不可用");
        assertThat(errored.getUrl()).isEqualTo("http://127.0.0.1:" + SECOND_PORT);
        assertThat(errored.getPort()).isEqualTo(SECOND_PORT);
        // Neither row is modified, started, or migrated.
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(executor.executeCalls()).isZero();
        verifyNoInteractions(runtime);
        verifyNoInteractions(appPreviewService);
    }

    // ==================================================================
    // Capacity limit / LRU
    // ==================================================================

    @Test
    void capacityEvictsLeastRecentlyActiveRunningPreviewKeepingRowPortWorkspaceAndVolume()
            throws IOException {
        properties.setTemplatePreviewMaxCount(2);
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        assertThat(service.ensureTemplatePreview("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        long now = System.currentTimeMillis();
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now - 60_000L)));
        previewMapper.mutate("tpl-2", row -> row.setLastActiveTime(new Date(now - 30_000L)));
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(true);

        AppTemplatePreviewVO third = service.ensureTemplatePreview("tpl-3");

        assertThat(third.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(third.getPort()).isEqualTo(THIRD_PORT);
        AppTemplatePreviewDO victim = previewMapper.get("tpl-1");
        assertThat(victim.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(victim.getLastError()).isNull();
        assertThat(victim.getErrorCode()).isNull();
        assertThat(victim.getHostPort()).as("eviction keeps the persisted port").isEqualTo(FIRST_PORT);
        assertThat(victim.getPreviewUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(service.previewOutput("tpl-1")).isDirectory();
        assertThat(marker("tpl-1")).isEqualTo(templates.get("tpl-1").getTreeHash());
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-1");
        verify(runtime, never()).stopContainer("hh-tpl-tpl-2");
        verify(runtime, never()).removeVolume(anyString());
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, times(3)).createContainer(any(ContainerSpec.class));
        assertThat(executor.executeCalls()).isEqualTo(3);
    }

    @Test
    void capacitySkipsAVictimRenewedBeforeTheEvictionConfirmationAndEvictsTheNextOldest()
            throws IOException {
        properties.setTemplatePreviewMaxCount(2);
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        assertThat(service.ensureTemplatePreview("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        long now = System.currentTimeMillis();
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now - 120_000L)));
        previewMapper.mutate("tpl-2", row -> row.setLastActiveTime(new Date(now - 90_000L)));
        when(runtime.containerExists("hh-tpl-tpl-2")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-2")).thenReturn(true);
        // While the victim's row is re-read under its lock (after tpl-1 was picked as oldest),
        // tpl-1 is renewed; the eviction must skip it and evict tpl-2 instead.
        AtomicBoolean armed = new AtomicBoolean(true);
        previewMapper.onSelectById(id -> {
            if ("tpl-1".equals(id) && armed.compareAndSet(true, false)) {
                previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now + 60_000L)));
            }
        });

        AppTemplatePreviewVO third = service.ensureTemplatePreview("tpl-3");

        assertThat(third.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        verify(runtime, never()).stopContainer("hh-tpl-tpl-1");
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-2");
        verify(runtime, times(3)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void capacityFullOfStartingPreviewsRollsBackNewRowAndReleasesPort() throws IOException {
        properties.setTemplatePreviewMaxCount(1);
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        executor.queueMode();
        AppTemplatePreviewVO first = service.ensureTemplatePreview("tpl-1");
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(first.getPort()).isEqualTo(FIRST_PORT);

        AppTemplatePreviewVO blocked = service.ensureTemplatePreview("tpl-2");

        assertThat(blocked.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(blocked.getErrorCode()).isEqualTo("A020013");
        assertThat(blocked.getLastError()).isEqualTo(A020013);
        assertThat(blocked.getUrl()).isNull();
        assertThat(blocked.getPort()).isNull();
        assertThat(previewMapper.rowCount()).isEqualTo(1);
        assertThat(previewMapper.get("tpl-2")).isNull();
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(executor.executeCalls()).as("the blocked preview never submits a task").isEqualTo(1);
        assertThat(executor.queuedCount()).isEqualTo(1);
        assertThat(inFlightMap(service)).doesNotContainKey("tpl-2");
        // The rolled-back row's port (20998) is released; 20999 is still persisted by tpl-1.
        assertThat(portAllocator.allocateForTemplate()).isEqualTo(SECOND_PORT);
        portAllocator.release(SECOND_PORT);
        // refresh=false sees no row for the blocked template → synthetic STOPPED.
        assertThat(service.viewTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);

        executor.runQueued();
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
    }

    @Test
    void capacityFullOfStartingPreviewsMarksExistingRowLimitErrorAndRemovesContainer() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        // tpl-2 first becomes RUNNING (limit still 4).
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        // tpl-1 starts in the background (STARTING with a queued task).
        executor.queueMode();
        AppTemplatePreviewVO first = service.ensureTemplatePreview("tpl-1");
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        assertThat(first.getPort()).as("tpl-2 already holds 20999, so tpl-1 gets 20998").isEqualTo(SECOND_PORT);
        // tpl-2's container goes away / is not counted: mark its row STOPPED, then lower the limit
        // to 1 so the only other active preview is tpl-1 (STARTING).
        previewMapper.mutate("tpl-2", row -> row.setStatus(AppConstants.PREVIEW_STATUS_STOPPED));
        properties.setTemplatePreviewMaxCount(1);
        when(runtime.containerExists("hh-tpl-tpl-2")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-2")).thenReturn(true);

        AppTemplatePreviewVO blocked = service.ensureTemplatePreview("tpl-2");

        assertThat(blocked.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(blocked.getErrorCode()).isEqualTo("A020013");
        assertThat(blocked.getLastError()).isEqualTo(A020013);
        // The existing row keeps its port/url/workspace but is ERROR and its container is removed.
        assertThat(blocked.getPort()).isEqualTo(FIRST_PORT);
        assertThat(blocked.getUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get("tpl-2");
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("A020013");
        assertThat(row.getLastError()).isEqualTo(A020013);
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(service.previewOutput("tpl-2")).isDirectory();
        verify(runtime, atLeast(1)).removeContainer("hh-tpl-tpl-2");
        assertThat(executor.executeCalls()).isEqualTo(2);
        assertThat(executor.queuedCount()).isEqualTo(1);
        assertThat(inFlightMap(service)).doesNotContainKey("tpl-2");
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);

        executor.runQueued();
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(previewMapper.get("tpl-2").getErrorCode()).isEqualTo("A020013");
    }

    @Test
    void capacityLimitIsDisabledWhenMaxCountIsNonPositive() throws IOException {
        properties.setTemplatePreviewMaxCount(0);
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);

        assertThat(service.ensureTemplatePreview("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);

        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, times(3)).createContainer(any(ContainerSpec.class));
        assertThat(previewMapper.get("tpl-3").getHostPort()).isEqualTo(THIRD_PORT);
    }

    @Test
    void evictionStopFailureOnlyWarnsAndKeepsOtherRowsConsistent() throws IOException {
        properties.setTemplatePreviewMaxCount(2);
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        assertThat(service.ensureTemplatePreview("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        long now = System.currentTimeMillis();
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now - 120_000L)));
        previewMapper.mutate("tpl-2", row -> row.setLastActiveTime(new Date(now - 60_000L)));
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.containerExists("hh-tpl-tpl-2")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-2")).thenReturn(true);
        doThrow(new RuntimeException("docker stop failed")).when(runtime).stopContainer("hh-tpl-tpl-1");

        AppTemplatePreviewVO third = service.ensureTemplatePreview("tpl-3");

        assertThat(third.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        // tpl-1's stop failed: its row stays RUNNING (no corrupted state) and the next-oldest
        // tpl-2 is evicted instead so the new preview can start within the limit.
        AppTemplatePreviewDO failedVictim = previewMapper.get("tpl-1");
        assertThat(failedVictim.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(failedVictim.getLastError()).isNull();
        assertThat(failedVictim.getErrorCode()).isNull();
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-1");
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-2");
        verify(runtime, times(3)).createContainer(any(ContainerSpec.class));
    }

    // ==================================================================
    // Idle cleanup
    // ==================================================================

    @Test
    void cleanupIdleStopsExpiredRunningPreviewKeepingRowPortWorkspaceAndVolume() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        Path output = service.previewOutput(TPL);
        Files.writeString(output.resolve("keep.txt"), "cached workspace content");
        // Empty node_modules mount point that Docker leaves behind when the container stops.
        Files.createDirectories(output.resolve("node_modules"));
        Date old = new Date(System.currentTimeMillis() - Duration.ofMinutes(40).toMillis());
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(old));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);

        service.cleanupIdleTemplatePreviews();

        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(row.getPreviewUrl()).isEqualTo("http://127.0.0.1:" + FIRST_PORT);
        assertThat(row.getLastActiveTime()).isEqualTo(old);
        assertThat(output).isDirectory();
        assertThat(output.resolve("keep.txt")).hasContent("cached workspace content");
        assertThat(marker(TPL)).isEqualTo(templates.get(TPL).getTreeHash());
        assertThat(output.resolve("node_modules")).doesNotExist();
        verify(runtime, times(1)).stopContainer(CONTAINER);
        // The only removeContainer call is the pre-swap one from the first rebuild; idle cleanup
        // and the stop path never remove the container.
        verify(runtime, times(1)).removeContainer(CONTAINER);
        verify(runtime, never()).removeVolume(anyString());
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
    }

    @Test
    void cleanupIdleTreatsNullLastActiveAsExpiredAndSkipsFreshRunningPreview() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        Date now = new Date();
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, null);
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(now));
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_RUNNING, SECOND_PORT, null);
        previewMapper.mutate("tpl-2", row -> row.setLastActiveTime(null));
        when(runtime.containerExists("hh-tpl-tpl-2")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-2")).thenReturn(true);

        service.cleanupIdleTemplatePreviews();

        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, never()).stopContainer("hh-tpl-tpl-1");
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-2");
        assertThat(previewMapper.get("tpl-2").getHostPort()).isEqualTo(SECOND_PORT);
    }

    @Test
    void cleanupIdleStopFailureOnlyWarnsAndKeepsTheRowConsistent() throws IOException {
        registerTemplate(TPL, OWNER);
        seedRow(TPL, AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, null);
        Date old = new Date(System.currentTimeMillis() - Duration.ofMinutes(40).toMillis());
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(old));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        doThrow(new RuntimeException("docker stop failed")).when(runtime).stopContainer(CONTAINER);
        int updatesBefore = previewMapper.updateCalls();

        service.cleanupIdleTemplatePreviews();

        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getLastActiveTime()).isEqualTo(old);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore);
        verify(runtime, times(1)).stopContainer(CONTAINER);
    }

    @Test
    void cleanupIdleRemovesLeftoverContainersOfErroredRowsWithoutChangingRows() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        long now = System.currentTimeMillis();
        Date old = new Date(now - Duration.ofMinutes(40).toMillis());
        Date fixedUpdate = new Date(now - 12_345L);
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_ERROR, FIRST_PORT, null);
        previewMapper.mutate("tpl-1", row -> {
            row.setLastActiveTime(old);
            row.setErrorCode("B020001");
            row.setLastError("boom");
            row.setUpdateTime(fixedUpdate);
        });
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_ERROR, SECOND_PORT, null);
        previewMapper.mutate("tpl-2", row -> {
            row.setLastActiveTime(new Date(now));
            row.setErrorCode("A020012");
            row.setLastError(A020012);
        });
        seedRow("tpl-3", AppConstants.PREVIEW_STATUS_ERROR, THIRD_PORT, null);
        previewMapper.mutate("tpl-3", row -> {
            row.setLastActiveTime(old);
            row.setErrorCode("B020005");
            row.setLastError("internal");
        });
        doThrow(new RuntimeException("rm failed")).when(runtime).removeContainer("hh-tpl-tpl-3");

        service.cleanupIdleTemplatePreviews();

        // Step 0 is best-effort: every ERROR row gets a container removal attempt, failures only warn,
        // and the persisted row state is not touched.
        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-1");
        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-2");
        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-3");
        verify(runtime, never()).containerExists(anyString());
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).removeVolume(anyString());
        AppTemplatePreviewDO first = previewMapper.get("tpl-1");
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(first.getErrorCode()).isEqualTo("B020001");
        assertThat(first.getLastError()).isEqualTo("boom");
        assertThat(first.getLastActiveTime()).isEqualTo(old);
        assertThat(first.getUpdateTime()).isEqualTo(fixedUpdate);
        assertThat(previewMapper.get("tpl-2").getErrorCode()).isEqualTo("A020012");
        assertThat(previewMapper.get("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(previewMapper.get("tpl-3").getErrorCode()).isEqualTo("B020005");
    }

    @Test
    void cleanupIdleOverLimitConvergenceStopsTheOldestRunningPreview() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        assertThat(service.ensureTemplatePreview("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        properties.setTemplatePreviewMaxCount(2);
        long now = System.currentTimeMillis();
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now - 90_000L)));
        previewMapper.mutate("tpl-2", row -> row.setLastActiveTime(new Date(now - 60_000L)));
        previewMapper.mutate("tpl-3", row -> row.setLastActiveTime(new Date(now - 30_000L)));
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(true);

        service.cleanupIdleTemplatePreviews();

        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(previewMapper.get("tpl-1").getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-1");
        verify(runtime, never()).stopContainer("hh-tpl-tpl-2");
        verify(runtime, never()).stopContainer("hh-tpl-tpl-3");
    }

    @Test
    void cleanupIdleOverLimitSkipsARenewedVictimAndStopsTheNextOldest() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        assertThat(service.ensureTemplatePreview("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.ensureTemplatePreview("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        properties.setTemplatePreviewMaxCount(2);
        long now = System.currentTimeMillis();
        previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now - 120_000L)));
        previewMapper.mutate("tpl-2", row -> row.setLastActiveTime(new Date(now - 90_000L)));
        previewMapper.mutate("tpl-3", row -> row.setLastActiveTime(new Date(now - 30_000L)));
        when(runtime.containerExists("hh-tpl-tpl-2")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-2")).thenReturn(true);
        // Step 1 re-reads each RUNNING row once (call #1 for tpl-1); step 2 re-reads the victim
        // under its lock (call #2), where tpl-1 is renewed → must be skipped in favour of tpl-2.
        AtomicInteger selectsOfTpl1 = new AtomicInteger();
        previewMapper.onSelectById(id -> {
            if ("tpl-1".equals(id) && selectsOfTpl1.incrementAndGet() == 2) {
                previewMapper.mutate("tpl-1", row -> row.setLastActiveTime(new Date(now + 60_000L)));
            }
        });

        service.cleanupIdleTemplatePreviews();

        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewMapper.get("tpl-2").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(previewMapper.get("tpl-3").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, never()).stopContainer("hh-tpl-tpl-1");
        verify(runtime, times(1)).stopContainer("hh-tpl-tpl-2");
    }

    // ==================================================================
    // Startup reconciliation
    // ==================================================================

    @Test
    void reconcileKeepsHealthyRunningPreviewRefreshesActivityAndClearsErrors() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        prepareWorkspace(template, template.getTreeHash());
        seedRow(TPL, AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, template.getTreeHash());
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> {
            row.setLastActiveTime(old);
            row.setContainerId("old-cid");
            row.setLastError("stale error");
            row.setErrorCode("B020001");
        });
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        when(runtime.containerId(CONTAINER)).thenReturn("cid-full");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of(CONTAINER));

        service.reconcileOnStartup();

        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getLastActiveTime()).isAfter(old);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getContainerId()).isEqualTo("cid-full");
        assertThat(row.getContainerName()).isEqualTo(CONTAINER);
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        verify(runtime, never()).removeContainer(anyString());
        verify(runtime, never()).removeVolume(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileMarksUnavailableWhenSnapshotMissingOrUnresolvableAndRemovesContainer() throws IOException {
        AppTemplateDO t1 = registerTemplate("tpl-1", OWNER);
        prepareWorkspace(t1, t1.getTreeHash());
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, t1.getTreeHash());
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.containerId("hh-tpl-tpl-1")).thenReturn("cid-1");
        Files.delete(snapshotFiles.get("tpl-1"));
        // tpl-2: resolveSnapshot throws B020003 (illegal snapshot path) → treated as missing, no NPE.
        AppTemplateDO t2 = registerTemplate("tpl-2", OWNER);
        prepareWorkspace(t2, t2.getTreeHash());
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_RUNNING, SECOND_PORT, t2.getTreeHash());
        when(templateService.resolveSnapshot(t2))
                .thenThrow(new ServiceException("应用模板快照路径非法", AppErrorCode.APP_SNAPSHOT_FAILED));
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND))
                .thenReturn(List.of("hh-tpl-tpl-1", "hh-tpl-tpl-2"));
        Files.createDirectories(service.previewOutput("tpl-1").resolve("node_modules"));

        service.reconcileOnStartup();

        for (String[] expected : new String[][]{{"tpl-1", String.valueOf(FIRST_PORT)}, {"tpl-2", String.valueOf(SECOND_PORT)}}) {
            String id = expected[0];
            String name = "hh-tpl-" + id;
            AppTemplatePreviewDO row = previewMapper.get(id);
            assertThat(row.getStatus()).as(id).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
            assertThat(row.getErrorCode()).as(id).isEqualTo("A020012");
            assertThat(row.getLastError()).as(id).isEqualTo(A020012);
            assertThat(row.getContainerId()).as(id).isNull();
            assertThat(row.getContainerName()).as(id).isEqualTo(name);
            assertThat(row.getHostPort()).isEqualTo(Integer.parseInt(expected[1]));
            assertThat(service.previewOutput(id)).as(id).isDirectory();
            assertThat(service.previewOutput(id).resolve("node_modules")).as(id).doesNotExist();
        }
        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-1");
        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-2");
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileStopsUnhealthyRunningContainerAndMarksPreviewStopped() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        prepareWorkspace(template, template.getTreeHash());
        seedRow(TPL, AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, template.getTreeHash());
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        when(runtime.containerId(CONTAINER)).thenReturn("cid-1");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of(CONTAINER));
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false);
        Files.createDirectories(service.previewOutput(TPL).resolve("node_modules"));

        service.reconcileOnStartup();

        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getContainerId()).isEqualTo("cid-1");
        assertThat(row.getContainerName()).isEqualTo(CONTAINER);
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(service.previewOutput(TPL)).isDirectory();
        assertThat(service.previewOutput(TPL).resolve("node_modules")).doesNotExist();
        verify(runtime, times(1)).stopContainer(CONTAINER);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileStopsRunningPreviewWhoseWorkspaceDoesNotMatchTemplate() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        // No output directory prepared: the container runs but the workspace is not ready.
        seedRow(TPL, AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, template.getTreeHash());
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        when(runtime.containerId(CONTAINER)).thenReturn("cid-1");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of(CONTAINER));

        service.reconcileOnStartup();

        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(row.getLastError()).isNull();
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getContainerId()).isEqualTo("cid-1");
        verify(runtime, times(1)).stopContainer(CONTAINER);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        assertThat(service.previewOutput(TPL)).doesNotExist();
    }

    @Test
    void reconcileConvergesStoppedMissingAndErroredRowsToRealContainerState() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        AppTemplateDO t4 = registerTemplate("tpl-4", OWNER);
        // tpl-1: RUNNING row, container exists but is stopped.
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, null);
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(false);
        when(runtime.containerId("hh-tpl-tpl-1")).thenReturn("cid-stopped");
        // tpl-2: STARTING row, no container.
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_STARTING, SECOND_PORT, null);
        // tpl-3: ERROR row, no container → clean STOPPED with errors cleared.
        seedRow("tpl-3", AppConstants.PREVIEW_STATUS_ERROR, THIRD_PORT, null);
        previewMapper.mutate("tpl-3", row -> {
            row.setErrorCode("A020012");
            row.setLastError("old error");
            row.setContainerId("cid-old");
        });
        // tpl-4: ERROR row, but the container is running, healthy and the workspace is ready → RUNNING.
        prepareWorkspace(t4, t4.getTreeHash());
        seedRow("tpl-4", AppConstants.PREVIEW_STATUS_ERROR, 20996, t4.getTreeHash());
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate("tpl-4", row -> {
            row.setErrorCode("B020001");
            row.setLastError("old error");
            row.setLastActiveTime(old);
        });
        when(runtime.containerExists("hh-tpl-tpl-4")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-4")).thenReturn(true);
        when(runtime.containerId("hh-tpl-tpl-4")).thenReturn("cid-4");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND))
                .thenReturn(List.of("hh-tpl-tpl-1", "hh-tpl-tpl-2", "hh-tpl-tpl-3", "hh-tpl-tpl-4"));

        service.reconcileOnStartup();

        AppTemplatePreviewDO first = previewMapper.get("tpl-1");
        assertThat(first.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(first.getLastError()).isNull();
        assertThat(first.getErrorCode()).isNull();
        assertThat(first.getContainerId()).isEqualTo("cid-stopped");
        assertThat(first.getContainerName()).isEqualTo("hh-tpl-tpl-1");

        AppTemplatePreviewDO second = previewMapper.get("tpl-2");
        assertThat(second.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(second.getLastError()).isNull();
        assertThat(second.getErrorCode()).isNull();
        assertThat(second.getContainerId()).isNull();
        assertThat(second.getContainerName()).isEqualTo("hh-tpl-tpl-2");

        AppTemplatePreviewDO third = previewMapper.get("tpl-3");
        assertThat(third.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(third.getLastError()).isNull();
        assertThat(third.getErrorCode()).isNull();
        assertThat(third.getContainerId()).isNull();
        assertThat(third.getContainerName()).isEqualTo("hh-tpl-tpl-3");

        AppTemplatePreviewDO fourth = previewMapper.get("tpl-4");
        assertThat(fourth.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(fourth.getLastError()).isNull();
        assertThat(fourth.getErrorCode()).isNull();
        assertThat(fourth.getContainerId()).isEqualTo("cid-4");
        assertThat(fourth.getContainerName()).isEqualTo("hh-tpl-tpl-4");
        assertThat(fourth.getLastActiveTime()).isAfter(old);
        // Reconciliation never starts, restarts or stops containers for these rows.
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).removeContainer(anyString());
        verify(runtime, never()).removeVolume(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileRemovesPreviewResourcesOfDeletedTemplateButNeverSnapshotsThumbnailsOrAppData()
            throws IOException {
        AppTemplateDO keep = registerTemplate("tpl-keep", OWNER);
        prepareWorkspace(keep, keep.getTreeHash());
        seedRow("tpl-keep", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, keep.getTreeHash());
        when(runtime.containerExists("hh-tpl-tpl-keep")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-keep")).thenReturn(true);
        when(runtime.containerId("hh-tpl-tpl-keep")).thenReturn("cid-keep");

        AppTemplateDO gone = registerTemplate("tpl-gone", OWNER);
        prepareWorkspace(gone, gone.getTreeHash());
        seedRow("tpl-gone", AppConstants.PREVIEW_STATUS_RUNNING, SECOND_PORT, gone.getTreeHash());
        when(runtime.containerExists("hh-tpl-tpl-gone")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-gone")).thenReturn(true);

        Path snapshotFile = snapshotFiles.get("tpl-gone");
        byte[] snapshotBytes = Files.readAllBytes(snapshotFile);
        Path thumbnail = workspaceRoot.resolve("_app_templates").resolve(OWNER).resolve("tpl-gone").resolve("thumbnail.png");
        Files.createDirectories(thumbnail.getParent());
        Files.writeString(thumbnail, "thumb");
        Path appData = workspaceRoot.resolve(OWNER).resolve("app-1").resolve("output").resolve("keep.txt");
        Files.createDirectories(appData.getParent());
        Files.writeString(appData, "app-data");
        // The template row is gone; only the preview row/container/workspace remain.
        templates.remove("tpl-gone");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND))
                .thenReturn(List.of("hh-tpl-tpl-keep", "hh-tpl-tpl-gone"));

        service.reconcileOnStartup();

        assertThat(previewMapper.get("tpl-gone")).isNull();
        assertThat(service.previewRoot().resolve("tpl-gone")).doesNotExist();
        verify(runtime, atLeast(1)).removeContainer("hh-tpl-tpl-gone");
        verify(runtime, atLeast(1)).removeVolume("hh-tpl-tpl-gone-modules");
        // Never touch the kept preview or the non-preview resources.
        AppTemplatePreviewDO kept = previewMapper.get("tpl-keep");
        assertThat(kept.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(service.previewRoot().resolve("tpl-keep")).isDirectory();
        verify(runtime, never()).removeContainer("hh-tpl-tpl-keep");
        verify(runtime, never()).removeVolume("hh-tpl-tpl-keep-modules");
        assertThat(snapshotFile).exists();
        assertThat(Files.readAllBytes(snapshotFile)).isEqualTo(snapshotBytes);
        assertThat(thumbnail).exists();
        assertThat(Files.readString(thumbnail)).isEqualTo("thumb");
        assertThat(appData).exists();
        assertThat(Files.readString(appData)).isEqualTo("app-data");
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileRemovesOnlyTemplatePreviewOrphanContainers() throws IOException {
        AppTemplateDO kept = registerTemplate("tpl-1", OWNER);
        prepareWorkspace(kept, kept.getTreeHash());
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, kept.getTreeHash());
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.containerId("hh-tpl-tpl-1")).thenReturn("cid-1");
        // A template that still exists but has no preview row: its container is an orphan, but the
        // dependency volume is kept so a re-created preview can reuse installed dependencies.
        registerTemplate("tpl-existing", OWNER);
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of(
                "hh-tpl-tpl-1",
                "hh-tpl-tpl-orphan",
                "hh-tpl-tpl-existing",
                "hh-app-app-123",
                "hh-app-app-456",
                "foreign-container"));

        service.reconcileOnStartup();

        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-orphan");
        verify(runtime, times(1)).removeVolume("hh-tpl-tpl-orphan-modules");
        verify(runtime, times(1)).removeContainer("hh-tpl-tpl-existing");
        verify(runtime, never()).removeVolume("hh-tpl-tpl-existing-modules");
        verify(runtime, never()).removeContainer("hh-tpl-tpl-1");
        // Application containers (hh-app-*), foreign containers and the kind-less listing are never touched.
        verify(runtime, never()).removeContainer("hh-app-app-123");
        verify(runtime, never()).removeContainer("hh-app-app-456");
        verify(runtime, never()).removeContainer("foreign-container");
        verify(runtime, never()).removeVolume("hh-app-app-123-modules");
        verify(runtime, never()).removeVolume("hh-app-app-456-modules");
        verify(runtime, never()).listManagedContainers();
        verify(runtime, times(1)).listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND);
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
    }

    @Test
    void reconcileCleansStaleWorkspaceArtifactsAndOrphanDirectories() throws IOException {
        AppTemplateDO kept = registerTemplate("tpl-1", OWNER);
        prepareWorkspace(kept, kept.getTreeHash());
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, kept.getTreeHash());
        when(runtime.containerExists("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-1")).thenReturn(true);
        when(runtime.containerId("hh-tpl-tpl-1")).thenReturn("cid-1");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of("hh-tpl-tpl-1"));
        // A template exists but its state row was removed: its workspace directory is an orphan.
        registerTemplate("tpl-existing", OWNER);

        Path root = service.previewRoot();
        Path keptDir = root.resolve("tpl-1");
        Files.createDirectories(keptDir.resolve("output.staging-old").resolve("nested"));
        Files.writeString(keptDir.resolve("output.staging-old").resolve("nested/file.txt"), "stale staging");
        Files.createDirectories(keptDir.resolve("output.old-old").resolve("nested"));
        Files.writeString(keptDir.resolve("output.old-old").resolve("nested/file.txt"), "stale old");
        Files.writeString(keptDir.resolve(".tree-hash.tmp-old"), "stale marker tmp");
        Path orphanDir = root.resolve("tpl-orphan");
        Files.createDirectories(orphanDir.resolve("nested"));
        Files.writeString(orphanDir.resolve("nested/file.txt"), "orphan");
        Path noRowDir = root.resolve("tpl-existing");
        Files.createDirectories(noRowDir);
        Files.writeString(noRowDir.resolve("file.txt"), "no row");
        Path strayFile = root.resolve("stray.txt");
        Files.writeString(strayFile, "not a template preview directory");
        // Unrelated resources outside _template_previews that must stay untouched.
        Path snapshot = workspaceRoot.resolve("_templates").resolve(OWNER).resolve("tpl-1.tar.gz");
        Files.createDirectories(snapshot.getParent());
        Files.writeString(snapshot, "snapshot");
        Path thumbnail = workspaceRoot.resolve("_app_templates").resolve(OWNER).resolve("tpl-1").resolve("thumbnail.png");
        Files.createDirectories(thumbnail.getParent());
        Files.writeString(thumbnail, "thumb");
        Path appData = workspaceRoot.resolve(OWNER).resolve("app-1").resolve("output").resolve("keep.txt");
        Files.createDirectories(appData.getParent());
        Files.writeString(appData, "app-data");

        service.reconcileOnStartup();

        assertThat(keptDir.resolve("output.staging-old")).doesNotExist();
        assertThat(keptDir.resolve("output.old-old")).doesNotExist();
        assertThat(keptDir.resolve(".tree-hash.tmp-old")).doesNotExist();
        assertThat(keptDir.resolve("output")).isDirectory();
        assertThat(keptDir.resolve("output/index.html")).exists();
        assertThat(keptDir.resolve(".tree-hash")).exists();
        assertThat(orphanDir).doesNotExist();
        assertThat(noRowDir).doesNotExist();
        assertThat(strayFile).exists();
        assertThat(snapshot).exists();
        assertThat(Files.readString(snapshot)).isEqualTo("snapshot");
        assertThat(thumbnail).exists();
        assertThat(Files.readString(thumbnail)).isEqualTo("thumb");
        assertThat(appData).exists();
        assertThat(Files.readString(appData)).isEqualTo("app-data");
        assertThat(previewMapper.get("tpl-1").getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        verify(runtime, never()).removeContainer(anyString());
        verify(runtime, never()).removeVolume(anyString());
    }

    @Test
    void reconcileContinuesAfterASingleRowFailureAndNeverStartsPreviews() throws IOException {
        registerTemplate("tpl-bad", OWNER);
        AppTemplateDO good = registerTemplate("tpl-good", OWNER);
        prepareWorkspace(good, good.getTreeHash());
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        seedRow("tpl-bad", AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, null);
        previewMapper.mutate("tpl-bad", row -> row.setLastActiveTime(old));
        seedRow("tpl-good", AppConstants.PREVIEW_STATUS_RUNNING, SECOND_PORT, good.getTreeHash());
        previewMapper.mutate("tpl-good", row -> row.setLastActiveTime(old));
        when(templateService.findTemplate("tpl-bad")).thenThrow(new RuntimeException("db hiccup"));
        when(runtime.containerExists("hh-tpl-tpl-good")).thenReturn(true);
        when(runtime.isRunning("hh-tpl-tpl-good")).thenReturn(true);
        when(runtime.containerId("hh-tpl-tpl-good")).thenReturn("cid-good");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of("hh-tpl-tpl-good"));

        service.reconcileOnStartup();

        // The failing row is left untouched; the following row is still reconciled.
        AppTemplatePreviewDO bad = previewMapper.get("tpl-bad");
        assertThat(bad.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(bad.getLastActiveTime()).isEqualTo(old);
        AppTemplatePreviewDO goodRow = previewMapper.get("tpl-good");
        assertThat(goodRow.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(goodRow.getLastActiveTime()).isAfter(old);
        assertThat(goodRow.getContainerId()).isEqualTo("cid-good");
        assertThat(goodRow.getErrorCode()).isNull();
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).removeContainer(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileConvergesStoppedErrorAndStartingRowsWithoutStartingAnyPreview() throws IOException {
        registerTemplate("tpl-1", OWNER);
        registerTemplate("tpl-2", OWNER);
        registerTemplate("tpl-3", OWNER);
        seedRow("tpl-1", AppConstants.PREVIEW_STATUS_STOPPED, FIRST_PORT, null);
        seedRow("tpl-2", AppConstants.PREVIEW_STATUS_ERROR, SECOND_PORT, null);
        previewMapper.mutate("tpl-2", row -> {
            row.setErrorCode("B020001");
            row.setLastError("boom");
        });
        seedRow("tpl-3", AppConstants.PREVIEW_STATUS_STARTING, THIRD_PORT, null);
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of());

        service.reconcileOnStartup();

        for (String id : List.of("tpl-1", "tpl-2", "tpl-3")) {
            AppTemplatePreviewDO row = previewMapper.get(id);
            assertThat(row.getStatus()).as(id).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
            assertThat(row.getLastError()).as(id).isNull();
            assertThat(row.getErrorCode()).as(id).isNull();
            assertThat(row.getContainerId()).as(id).isNull();
            assertThat(row.getContainerName()).as(id).isEqualTo("hh-tpl-" + id);
        }
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        verify(runtime, never()).stopContainer(anyString());
        verify(runtime, never()).removeContainer(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    // ==================================================================
    // Removal contract
    // ==================================================================

    @Test
    void removeTemplatePreviewDeletesPreviewResourcesButNeverSnapshotThumbnailOrAppData() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        byte[] snapshotBefore = Files.readAllBytes(snapshotFiles.get(TPL));
        Path thumbnail = workspaceRoot.resolve("_app_templates").resolve(OWNER).resolve(TPL).resolve("thumbnail.png");
        Files.createDirectories(thumbnail.getParent());
        Files.writeString(thumbnail, "thumb");
        Path appData = workspaceRoot.resolve(OWNER).resolve("app-1").resolve("output").resolve("keep.txt");
        Files.createDirectories(appData.getParent());
        Files.writeString(appData, "app-data");
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);

        service.removeTemplatePreview(TPL);

        assertThat(previewMapper.get(TPL)).isNull();
        assertThat(previewMapper.rowCount()).isZero();
        assertThat(service.previewRoot().resolve(TPL)).doesNotExist();
        assertThat(service.previewRoot()).isDirectory();
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, times(1)).removeVolume(VOLUME);
        assertThat(removingSet(service)).doesNotContain(TPL);
        // Template snapshot, thumbnail and application data are never touched.
        assertThat(snapshotFiles.get(TPL)).exists();
        assertThat(Files.readAllBytes(snapshotFiles.get(TPL))).isEqualTo(snapshotBefore);
        assertThat(thumbnail).exists();
        assertThat(Files.readString(thumbnail)).isEqualTo("thumb");
        assertThat(appData).exists();
        assertThat(Files.readString(appData)).isEqualTo("app-data");

        // `removing` was reset and the port returned to the pool: the template can be previewed again.
        AppTemplatePreviewVO again = service.ensureTemplatePreview(TPL);
        assertThat(again.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(again.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.rowCount()).isEqualTo(1);

        // Removing a template that has no preview row/resources is a clean no-op contract.
        service.removeTemplatePreview("tpl-none");
        verify(runtime, atLeast(1)).removeContainer("hh-tpl-tpl-none");
        verify(runtime, atLeast(1)).removeVolume("hh-tpl-tpl-none-modules");
        assertThat(removingSet(service)).doesNotContain("tpl-none");
        assertThat(previewMapper.get(TPL)).isNotNull();
    }

    @Test
    void removeTemplatePreviewWaitsForTheInFlightTaskWhichSelfCleansInsteadOfPublishing()
            throws Exception {
        registerTemplate(TPL, OWNER);
        CountDownLatch createEntered = new CountDownLatch(1);
        CountDownLatch releaseCreate = new CountDownLatch(1);
        CountDownLatch secondRemove = new CountDownLatch(1);
        AtomicInteger removeCalls = new AtomicInteger();
        when(runtime.createContainer(any(ContainerSpec.class))).thenAnswer(invocation -> {
            createEntered.countDown();
            if (!releaseCreate.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting to release createContainer");
            }
            return "cid-created";
        });
        doAnswer(invocation -> {
            if (removeCalls.incrementAndGet() >= 2) {
                secondRemove.countDown();
            }
            return null;
        }).when(runtime).removeContainer(CONTAINER);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            // 1. The inline start task is running in this thread and blocks inside createContainer.
            Future<AppTemplatePreviewVO> ensureFuture = pool.submit(() -> service.ensureTemplatePreview(TPL));
            assertThat(createEntered.await(5, TimeUnit.SECONDS)).isTrue();
            // 2. Removal starts: sets `removing`, removes the container, then waits for the claim.
            Future<?> removeFuture = pool.submit(() -> service.removeTemplatePreview(TPL));
            assertThat(secondRemove.await(5, TimeUnit.SECONDS))
                    .as("removeTemplatePreview removes the container before waiting for the in-flight task")
                    .isTrue();
            // While `removing` is set, ensure refuses to start anything for the template.
            assertThatThrownBy(() -> service.ensureTemplatePreview(TPL))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));
            // 3. Release the task: it sees `removing` before publishing RUNNING and cleans up its
            //    just-created container/workspace/row; only then does removal finish.
            releaseCreate.countDown();
            AppTemplatePreviewVO ensureResult = ensureFuture.get(10, TimeUnit.SECONDS);
            removeFuture.get(10, TimeUnit.SECONDS);

            assertThat(ensureResult.getTemplateId()).isEqualTo(TPL);
            assertThat(ensureResult.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
            assertThat(ensureResult.getUrl()).isNull();
            assertThat(ensureResult.getPort()).isNull();
            assertThat(previewMapper.rowCount()).isZero();
            assertThat(service.previewRoot().resolve(TPL)).doesNotExist();
            assertThat(inFlightMap(service)).isEmpty();
            assertThat(removingSet(service)).isEmpty();
            assertThat(removeCalls.get()).as("pre-swap remove + removal remove + task self-clean + final remove")
                    .isGreaterThanOrEqualTo(3);
            verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
            verify(runtime, atLeast(1)).removeVolume(VOLUME);
            assertThat(service.previewRow(TPL)).isNull();

            // `removing` was reset: the template can be previewed again on the released port.
            AppTemplatePreviewVO again = service.ensureTemplatePreview(TPL);
            assertThat(again.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(again.getPort()).isEqualTo(FIRST_PORT);
            assertThat(previewMapper.rowCount()).isEqualTo(1);
        } finally {
            releaseCreate.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void runStartCleansUpWhenTheTemplateRowDisappearsBeforeTheTaskRuns() throws IOException {
        registerTemplate(TPL, OWNER);
        executor.queueMode();
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        templates.remove(TPL);

        executor.runQueued();

        assertThat(previewMapper.rowCount()).isZero();
        assertThat(service.previewRoot().resolve(TPL)).doesNotExist();
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, atLeast(1)).removeVolume(VOLUME);
        assertThat(inFlightMap(service)).isEmpty();
        assertThat(executor.executeCalls()).isEqualTo(1);
    }

    @Test
    void runStartCleansUpWhenThePreviewRowWasDeletedBeforeTheTaskRuns() throws IOException {
        registerTemplate(TPL, OWNER);
        executor.queueMode();
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_STARTING);
        previewMapper.deleteById(TPL);

        executor.runQueued();

        assertThat(previewMapper.rowCount()).isZero();
        assertThat(service.previewRoot().resolve(TPL)).doesNotExist();
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, atLeast(1)).removeVolume(VOLUME);
        assertThat(inFlightMap(service)).isEmpty();
        assertThat(executor.executeCalls()).isEqualTo(1);
    }

    // ==================================================================
    // Path safety / sanitization / removing guard
    // ==================================================================

    @Test
    void previewPathsAreConfinedToPreviewRootAndUnsafeIdsAreRejected() throws IOException {
        assertThat(service.previewRoot()).isEqualTo(workspaceRoot.resolve("_template_previews"));
        assertThat(service.previewOutput("tpl-1"))
                .isEqualTo(service.previewRoot().resolve("tpl-1").resolve("output"));
        assertThat(service.previewOutput("tpl-1").startsWith(service.previewRoot())).isTrue();

        for (String unsafe : List.of("../evil", "a/b", "..", ".", "", "   ", "tpl 1", "tpl\\1", "tpl-1/../../x",
                "x".repeat(65))) {
            assertThatThrownBy(() -> service.previewOutput(unsafe))
                    .as("unsafe template id [%s] must never be joined into a path", unsafe)
                    .isInstanceOf(ServiceException.class)
                    .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020005"));
        }

        // Even if an illegal id leaks out of the template table, the preview service rejects it
        // before touching rows, ports, containers or paths.
        templates.put("../evil", AppTemplateDO.builder()
                .id("../evil").userId(OWNER).name("evil").treeHash("h")
                .snapshotPath("_templates/user-1/x.tar.gz").build());
        templates.put("../evil2", AppTemplateDO.builder()
                .id("../evil2").userId(OWNER).name("evil2").treeHash("h")
                .snapshotPath("_templates/user-1/y.tar.gz").build());

        assertThatThrownBy(() -> service.ensureTemplatePreview("../evil"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020005"));
        assertThatThrownBy(() -> service.viewTemplatePreview("../evil2"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020005"));
        assertThatThrownBy(() -> service.removeTemplatePreview("../evil"))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020005"));

        assertThat(previewMapper.rowCount()).isZero();
        assertThat(removingSet(service)).isEmpty();
        verifyNoInteractions(runtime);
        assertThat(tempDir.resolve("evil")).doesNotExist();
        assertThat(workspaceRoot.resolve("evil")).doesNotExist();
    }

    @Test
    void reconcileSkipsIllegalRowsAndUnsafeDirectoryNames() throws IOException {
        AppTemplatePreviewDO illegalRow = AppTemplatePreviewDO.builder()
                .templateId("../evil").status(AppConstants.PREVIEW_STATUS_RUNNING).hostPort(FIRST_PORT)
                .containerName("hh-tpl-../evil").build();
        previewMapper.put(illegalRow);
        Path root = service.previewRoot();
        Path unsafeDir = root.resolve("bad name");
        Files.createDirectories(unsafeDir);
        Files.writeString(unsafeDir.resolve("file.txt"), "keep");
        Path orphanDir = root.resolve("legal-orphan");
        Files.createDirectories(orphanDir);
        Files.writeString(orphanDir.resolve("file.txt"), "delete");

        service.reconcileOnStartup();

        // The illegal row is skipped entirely (not deleted, no container/volume ops for it).
        AppTemplatePreviewDO row = previewMapper.get("../evil");
        assertThat(row).isNotNull();
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(unsafeDir).as("unsafe directory names are never resolved or deleted").isDirectory();
        assertThat(unsafeDir.resolve("file.txt")).exists();
        assertThat(orphanDir).doesNotExist();
        verify(runtime, never()).removeContainer(anyString());
        verify(runtime, never()).removeVolume(anyString());
        verify(runtime, never()).stopContainer(anyString());
    }

    @Test
    void lastErrorIsSanitizedAndLengthBoundedForUnexpectedRuntimeFailures() throws IOException {
        registerTemplate(TPL, OWNER);
        String raw = "boom D:\\orca\\hh_coder\\workspace\\secret token=abc123 " + "x".repeat(900);
        when(runtime.dockerAvailable()).thenThrow(new RuntimeException(raw));

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020005");
        String lastError = vo.getLastError();
        assertThat(lastError).isNotNull();
        assertThat(lastError.length()).isLessThanOrEqualTo(500);
        assertThat(lastError).startsWith("模板预览启动失败：");
        assertThat(lastError).contains("[workspace]");
        assertThat(lastError).contains("******");
        assertThat(lastError).doesNotContain("hh_coder").doesNotContain("token=abc123").doesNotContain("secret");
        assertThat(lastError).endsWith("…");
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020005");
        assertThat(row.getLastError()).isEqualTo(lastError);
        assertThat(row.getContainerId()).isNull();
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        // The unswapped staging directory is cleaned up in the task's finally block.
        assertThat(listNames(service.previewRoot().resolve(TPL))).noneMatch(name -> name.startsWith("output"));
        assertThat(inFlightMap(service)).isEmpty();
    }

    @Test
    void ensureRejectsATemplateThatIsBeingRemovedWithoutTouchingState() throws IOException {
        registerTemplate(TPL, OWNER);
        removingSet(service).add(TPL);

        assertThatThrownBy(() -> service.ensureTemplatePreview(TPL))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020011"));

        assertThat(previewMapper.rowCount()).isZero();
        verifyNoInteractions(runtime);
        assertThat(freePort()).isEqualTo(FIRST_PORT);
        removingSet(service).remove(TPL);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
    }

    // ==================================================================
    // Error-code contract: generic runtime/Docker failures normalize to B020001
    // ==================================================================

    @Test
    void startContainerFailureWithDefaultServiceExceptionIsPersistedAsRuntimeUnavailable() throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        previewMapper.mutate(TPL, row -> row.setStatus(AppConstants.PREVIEW_STATUS_STOPPED));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(false);
        // DockerCliRuntimeClient.startContainer throws `new ServiceException(msg)` whose default
        // code is BaseErrorCode.SERVICE_ERROR (B000001); persisted error_code must be B020001.
        ServiceException genericFailure = new ServiceException("docker start failed: daemon not responding");
        assertThat(genericFailure.getErrorCode()).isEqualTo("B000001");
        doThrow(genericFailure).when(runtime).startContainer(CONTAINER);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getErrorCode()).isNotEqualTo("B000001");
        assertThat(vo.getLastError()).contains("docker start failed: daemon not responding");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
        assertThat(row.getLastError()).contains("docker start failed");
        assertThat(row.getHostPort()).isEqualTo(FIRST_PORT);
        assertThat(row.getContainerId()).isNull();
        verify(runtime, times(1)).startContainer(CONTAINER);
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        // Only the initial start created a container; the failed start/restart does not.
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
    }

    @Test
    void restartContainerFailureWithDefaultServiceExceptionIsPersistedAsRuntimeUnavailable()
            throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        when(appPreviewService.isHealthy(FIRST_PORT)).thenReturn(false, false);
        ServiceException genericFailure = new ServiceException("docker restart failed: container hung");
        assertThat(genericFailure.getErrorCode()).isEqualTo("B000001");
        doThrow(genericFailure).when(runtime).restartContainer(CONTAINER);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).contains("docker restart failed: container hung");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
        assertThat(row.getContainerId()).isNull();
        verify(runtime, times(1)).restartContainer(CONTAINER);
        verify(runtime, atLeast(1)).removeContainer(CONTAINER);
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
    }

    @Test
    void rebuildRemoveContainerFailureWithDefaultServiceExceptionIsPersistedAsRuntimeUnavailable()
            throws IOException {
        registerTemplate(TPL, OWNER);
        assertThat(service.ensureTemplatePreview(TPL).getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        String v1Hash = templates.get(TPL).getTreeHash();
        String v1Marker = marker(TPL);
        registerTemplate(TPL, OWNER, "v2-tpl-1");
        ServiceException genericFailure = new ServiceException("docker rm failed: container busy");
        assertThat(genericFailure.getErrorCode()).isEqualTo("B000001");
        doThrow(genericFailure).when(runtime).removeContainer(CONTAINER);

        AppTemplatePreviewVO vo = service.ensureTemplatePreview(TPL);

        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(vo.getErrorCode()).isEqualTo("B020001");
        assertThat(vo.getLastError()).contains("docker rm failed: container busy");
        assertThat(vo.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO row = previewMapper.get(TPL);
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("B020001");
        // The old workspace/container stay untouched because the rebuild never got to the swap.
        verify(runtime, times(1)).createContainer(any(ContainerSpec.class));
        assertThat(service.previewOutput(TPL)).isDirectory();
        assertThat(marker(TPL)).isEqualTo(v1Marker).isEqualTo(v1Hash);
        assertThat(inFlightMap(service)).doesNotContainKey(TPL);
    }

    // ==================================================================
    // Reconciled RUNNING rows / blank tree_hash renewal heals
    // ==================================================================

    @Test
    void reconcileConvergesStartingRowToRunningWithTreeHashAndSubsequentRenewalsWork() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        prepareWorkspace(template, template.getTreeHash());
        // A STARTING row left by a crash before the row's tree_hash was written.
        seedRow(TPL, AppConstants.PREVIEW_STATUS_STARTING, FIRST_PORT, null);
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(old));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);
        when(runtime.containerId(CONTAINER)).thenReturn("cid-1");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of(CONTAINER));

        service.reconcileOnStartup();

        AppTemplatePreviewDO reconciled = previewMapper.get(TPL);
        assertThat(reconciled.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(reconciled.getTreeHash()).as("reconcile must record the template tree_hash on RUNNING")
                .isEqualTo(template.getTreeHash());
        assertThat(reconciled.getLastActiveTime()).isAfter(old);
        assertThat(reconciled.getLastError()).isNull();
        assertThat(reconciled.getErrorCode()).isNull();
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).stopContainer(anyString());
        assertThat(executor.executeCalls()).isZero();

        // refresh=false renews the reconciled row (tree_hash confirmation now passes).
        Date beforeView = reconciled.getLastActiveTime();
        int updatesBefore = previewMapper.updateCalls();
        AppTemplatePreviewVO viewed = service.viewTemplatePreview(TPL);
        assertThat(viewed.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(viewed.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getLastActiveTime()).isAfterOrEqualTo(beforeView);
        assertThat(previewMapper.updateCalls()).isEqualTo(updatesBefore + 1);

        // refresh=true also reuses and renews without starting/restarting anything.
        Date beforeEnsure = previewMapper.get(TPL).getLastActiveTime();
        AppTemplatePreviewVO ensured = service.ensureTemplatePreview(TPL);
        assertThat(ensured.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(ensured.getPort()).isEqualTo(FIRST_PORT);
        assertThat(previewMapper.get(TPL).getLastActiveTime()).isAfterOrEqualTo(beforeEnsure);
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void ensureAndViewHealAndRenewRunningRowWithBlankRecordedTreeHash() throws IOException {
        AppTemplateDO template = registerTemplate(TPL, OWNER);
        prepareWorkspace(template, template.getTreeHash());
        seedRow(TPL, AppConstants.PREVIEW_STATUS_RUNNING, FIRST_PORT, null);
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        previewMapper.mutate(TPL, row -> row.setLastActiveTime(old));
        when(runtime.containerExists(CONTAINER)).thenReturn(true);
        when(runtime.isRunning(CONTAINER)).thenReturn(true);

        // Defensive renewal: a blank recorded tree_hash is not a mismatch when the workspace has
        // been verified against the template; the renewal also backfills the hash.
        AppTemplatePreviewVO viewed = service.viewTemplatePreview(TPL);
        assertThat(viewed.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(viewed.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO afterView = previewMapper.get(TPL);
        assertThat(afterView.getLastActiveTime()).isAfter(old);
        assertThat(afterView.getTreeHash()).isEqualTo(template.getTreeHash());

        // Same for ensure: the fast path confirms (blank hash allowed), renews and heals.
        previewMapper.mutate(TPL, row -> {
            row.setLastActiveTime(old);
            row.setTreeHash(null);
        });
        AppTemplatePreviewVO ensured = service.ensureTemplatePreview(TPL);
        assertThat(ensured.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(ensured.getPort()).isEqualTo(FIRST_PORT);
        AppTemplatePreviewDO afterEnsure = previewMapper.get(TPL);
        assertThat(afterEnsure.getLastActiveTime()).isAfter(old);
        assertThat(afterEnsure.getTreeHash()).isEqualTo(template.getTreeHash());
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).startContainer(anyString());
        verify(runtime, never()).restartContainer(anyString());
        verify(runtime, never()).stopContainer(anyString());
        assertThat(executor.executeCalls()).isZero();
    }

    @Test
    void reconcileSnapshotMissingStillMarksUnavailableWhenContainerRemovalFails() throws IOException {
        AppTemplateDO template = registerTemplate("tpl-3", OWNER);
        prepareWorkspace(template, template.getTreeHash());
        seedRow("tpl-3", AppConstants.PREVIEW_STATUS_RUNNING, THIRD_PORT, template.getTreeHash());
        previewMapper.mutate("tpl-3", row -> row.setContainerId("cid-3"));
        Files.delete(snapshotFiles.get("tpl-3"));
        doThrow(new RuntimeException("docker rm failed: daemon busy"))
                .when(runtime).removeContainer("hh-tpl-tpl-3");
        when(runtime.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).thenReturn(List.of("hh-tpl-tpl-3"));

        service.reconcileOnStartup();

        // A failed best-effort container removal must not prevent the row from becoming ERROR/A020012.
        AppTemplatePreviewDO row = previewMapper.get("tpl-3");
        assertThat(row.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(row.getErrorCode()).isEqualTo("A020012");
        assertThat(row.getLastError()).isEqualTo(A020012);
        assertThat(row.getContainerId()).isNull();
        assertThat(row.getContainerName()).isEqualTo("hh-tpl-tpl-3");
        assertThat(row.getHostPort()).isEqualTo(THIRD_PORT);
        assertThat(service.previewOutput("tpl-3")).isDirectory();
        verify(runtime, atLeast(1)).removeContainer("hh-tpl-tpl-3");
        verify(runtime, never()).createContainer(any(ContainerSpec.class));
        verify(runtime, never()).stopContainer(anyString());
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    private AppTemplateDO registerTemplate(String id, String owner) throws IOException {
        return registerTemplate(id, owner, "v1-" + id);
    }

    /**
     * Creates a real snapshot archive (deterministic tar.gz with a known tree_hash) under
     * {@code {workspace}/_app_versions/_templates/{owner}/{id}.tar.gz} and registers the template
     * metadata in the stub. Calling it again with the same id replaces the snapshot (template
     * update) and therefore yields a new tree_hash when the content tag changes.
     */
    private AppTemplateDO registerTemplate(String id, String owner, String contentTag) throws IOException {
        Path source = tempDir.resolve("sources").resolve(id + "-" + contentTag);
        Files.createDirectories(source.resolve("src"));
        Files.writeString(source.resolve("index.html"), "<h1>" + contentTag + "</h1>");
        Files.writeString(source.resolve("package.json"), "{\"name\":\"" + id + "-" + contentTag + "\"}");
        Files.writeString(source.resolve("src/App.tsx"),
                "export default function App() { return \"" + contentTag + "\"; }");
        Path snapshotFile = workspaceRoot.resolve("_app_versions").resolve("_templates")
                .resolve(owner).resolve(id + ".tar.gz");
        SnapshotResult result = snapshotSupport.createSnapshot(source, snapshotFile);
        AppTemplateDO template = AppTemplateDO.builder()
                .id(id)
                .userId(owner)
                .name("模板 " + id)
                .sourceAppId("app-" + id)
                .sourceAppName("来源 " + id)
                .sourceVersionId("ver-" + id)
                .sourceVersionNo(1)
                .snapshotPath("_templates/" + owner + "/" + id + ".tar.gz")
                .treeHash(result.treeHash())
                .fileCount(result.fileCount())
                .sizeBytes(result.sizeBytes())
                .createTime(new Date(1_700_000_000_000L))
                .updateTime(new Date(1_700_000_000_000L))
                .build();
        templates.put(id, template);
        snapshotFiles.put(id, snapshotFile);
        return template;
    }

    private void seedRow(String templateId, String status, Integer port, String treeHash) {
        Date now = new Date();
        AppTemplatePreviewDO row = AppTemplatePreviewDO.builder()
                .templateId(templateId)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .containerName(service.containerNameFor(templateId))
                .hostPort(port)
                .previewUrl(port == null ? null : properties.previewUrl(port))
                .status(status)
                .treeHash(treeHash)
                .lastActiveTime(now)
                .createTime(now)
                .updateTime(now)
                .build();
        previewMapper.put(row);
    }

    /** A preview row for another template that already owns {@code port} (port-conflict scenario). */
    private AppTemplatePreviewDO otherRow(String templateId, int port) {
        Date now = new Date();
        return AppTemplatePreviewDO.builder()
                .templateId(templateId)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .containerName(service.containerNameFor(templateId))
                .hostPort(port)
                .previewUrl(properties.previewUrl(port))
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .lastActiveTime(now)
                .createTime(now)
                .updateTime(now)
                .build();
    }

    /** Prepares a cached preview workspace (output + marker) without running a start task. */
    private void prepareWorkspace(AppTemplateDO template, String markerContent) throws IOException {
        Path dir = service.previewRoot().resolve(template.getId());
        Path output = dir.resolve("output");
        Files.createDirectories(output);
        Files.writeString(output.resolve("index.html"), "<h1>cached " + template.getId() + "</h1>");
        Files.writeString(dir.resolve(".tree-hash"), markerContent);
    }

    private String marker(String templateId) throws IOException {
        return Files.readString(service.previewRoot().resolve(templateId).resolve(".tree-hash"),
                StandardCharsets.UTF_8).trim();
    }

    private List<String> listNames(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (var stream = Files.list(dir)) {
            return stream.map(path -> path.getFileName().toString()).toList();
        }
    }

    /** Next free template port (from the top), released again immediately. */
    private int freePort() {
        int port = portAllocator.allocateForTemplate();
        portAllocator.release(port);
        return port;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Long> inFlightMap(AppTemplatePreviewService target) {
        return (Map<String, Long>) readField(target, "inFlight");
    }

    @SuppressWarnings("unchecked")
    private static Set<String> removingSet(AppTemplatePreviewService target) {
        return (Set<String>) readField(target, "removing");
    }

    private static Object readField(AppTemplatePreviewService target, String fieldName) {
        try {
            Field field = AppTemplatePreviewService.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unable to read state field " + fieldName, ex);
        }
    }

    // ==================================================================
    // In-memory mapper fake
    // ==================================================================

    /**
     * In-memory {@code t_app_template_preview} mapper: synchronized {@link ConcurrentHashMap}
     * storage with deep-copied rows, so concurrent single-flight tests observe consistent
     * insert → immediate selectById / selectList / updateById / deleteById semantics. Hooks let
     * tests simulate duplicate-key races, port conflicts, read-back failures and concurrent
     * renewals.
     */
    static final class FakeTemplatePreviewMapper implements AppTemplatePreviewMapper {

        private final Map<String, AppTemplatePreviewDO> rows = new ConcurrentHashMap<>();
        private final Object mutex = new Object();
        private final AtomicInteger insertCalls = new AtomicInteger();
        private final AtomicInteger updateCalls = new AtomicInteger();
        private final AtomicInteger deleteCalls = new AtomicInteger();
        private final AtomicInteger selectListCalls = new AtomicInteger();
        private final AtomicInteger duplicateFailures = new AtomicInteger();
        private final AtomicReference<Runnable> duplicateKeyHook = new AtomicReference<>();
        private final AtomicInteger failSelectListAtCall = new AtomicInteger(-1);
        private final AtomicBoolean failNextSelectById = new AtomicBoolean(false);
        private final AtomicReference<Consumer<String>> onSelectById = new AtomicReference<>();

        static AppTemplatePreviewDO copy(AppTemplatePreviewDO source) {
            if (source == null) {
                return null;
            }
            return AppTemplatePreviewDO.builder()
                    .templateId(source.getTemplateId())
                    .provider(source.getProvider())
                    .containerName(source.getContainerName())
                    .containerId(source.getContainerId())
                    .hostPort(source.getHostPort())
                    .previewUrl(source.getPreviewUrl())
                    .status(source.getStatus())
                    .treeHash(source.getTreeHash())
                    .dependencyHash(source.getDependencyHash())
                    .lastError(source.getLastError())
                    .errorCode(source.getErrorCode())
                    .lastActiveTime(copyDate(source.getLastActiveTime()))
                    .createTime(copyDate(source.getCreateTime()))
                    .updateTime(copyDate(source.getUpdateTime()))
                    .build();
        }

        private static Date copyDate(Date date) {
            return date == null ? null : new Date(date.getTime());
        }

        void put(AppTemplatePreviewDO row) {
            synchronized (mutex) {
                rows.put(row.getTemplateId(), copy(row));
            }
        }

        void mutate(String templateId, Consumer<AppTemplatePreviewDO> mutation) {
            synchronized (mutex) {
                AppTemplatePreviewDO current = rows.get(templateId);
                if (current == null) {
                    return;
                }
                AppTemplatePreviewDO next = copy(current);
                mutation.accept(next);
                next.setTemplateId(templateId);
                rows.put(templateId, next);
            }
        }

        AppTemplatePreviewDO get(String templateId) {
            synchronized (mutex) {
                return copy(rows.get(templateId));
            }
        }

        int rowCount() {
            return rows.size();
        }

        int insertCalls() {
            return insertCalls.get();
        }

        int updateCalls() {
            return updateCalls.get();
        }

        int deleteCalls() {
            return deleteCalls.get();
        }

        int selectListCalls() {
            return selectListCalls.get();
        }

        void failNextInsertsWithDuplicateKey(int times) {
            failNextInsertsWithDuplicateKey(times, null);
        }

        /** Next {@code times} inserts throw DuplicateKeyException; the optional hook runs once. */
        void failNextInsertsWithDuplicateKey(int times, Runnable hook) {
            duplicateFailures.set(times);
            duplicateKeyHook.set(hook);
        }

        void failNextSelectList() {
            failSelectListAtCall.set(selectListCalls.get() + 1);
        }

        /** Fails the {@code callNumber}-th (1-based) selectList call (e.g. to target enforceCapacity). */
        void failSelectListAtCall(int callNumber) {
            failSelectListAtCall.set(callNumber);
        }

        void failNextSelectById() {
            failNextSelectById.set(true);
        }

        void onSelectById(Consumer<String> hook) {
            onSelectById.set(hook);
        }

        @Override
        public int insert(AppTemplatePreviewDO entity) {
            insertCalls.incrementAndGet();
            if (duplicateFailures.getAndUpdate(value -> value > 0 ? value - 1 : 0) > 0) {
                Runnable hook = duplicateKeyHook.get();
                if (hook != null) {
                    hook.run();
                }
                throw new DuplicateKeyException("simulated duplicate key");
            }
            synchronized (mutex) {
                if (rows.containsKey(entity.getTemplateId())) {
                    throw new DuplicateKeyException("duplicate template_id");
                }
                rows.put(entity.getTemplateId(), copy(entity));
            }
            return 1;
        }

        @Override
        public int deleteById(Serializable id) {
            deleteCalls.incrementAndGet();
            synchronized (mutex) {
                return rows.remove(String.valueOf(id)) == null ? 0 : 1;
            }
        }

        @Override
        public int deleteById(AppTemplatePreviewDO entity) {
            deleteCalls.incrementAndGet();
            synchronized (mutex) {
                return rows.remove(entity.getTemplateId()) == null ? 0 : 1;
            }
        }

        @Override
        public AppTemplatePreviewDO selectById(Serializable id) {
            if (failNextSelectById.compareAndSet(true, false)) {
                throw new RuntimeException("simulated selectById failure");
            }
            String key = String.valueOf(id);
            Consumer<String> hook = onSelectById.get();
            if (hook != null) {
                hook.accept(key);
            }
            synchronized (mutex) {
                return copy(rows.get(key));
            }
        }

        @Override
        public int updateById(AppTemplatePreviewDO entity) {
            updateCalls.incrementAndGet();
            synchronized (mutex) {
                if (!rows.containsKey(entity.getTemplateId())) {
                    return 0;
                }
                rows.put(entity.getTemplateId(), copy(entity));
                return 1;
            }
        }

        @Override
        public List<AppTemplatePreviewDO> selectList(Wrapper<AppTemplatePreviewDO> queryWrapper) {
            int call = selectListCalls.incrementAndGet();
            if (call == failSelectListAtCall.get()) {
                failSelectListAtCall.set(-1);
                throw new RuntimeException("simulated selectList failure");
            }
            synchronized (mutex) {
                List<AppTemplatePreviewDO> snapshot = new ArrayList<>();
                for (AppTemplatePreviewDO row : rows.values()) {
                    snapshot.add(copy(row));
                }
                return snapshot;
            }
        }

        // Unused BaseMapper surface: fail loudly if production code starts using it in tests.

        @Override
        public int delete(Wrapper<AppTemplatePreviewDO> queryWrapper) {
            throw unused();
        }

        @Override
        public int update(AppTemplatePreviewDO entity, Wrapper<AppTemplatePreviewDO> updateWrapper) {
            throw unused();
        }

        @Override
        public List<AppTemplatePreviewDO> selectByIds(Collection<? extends Serializable> idList) {
            throw unused();
        }

        @Override
        public void selectByIds(Collection<? extends Serializable> idList,
                                ResultHandler<AppTemplatePreviewDO> resultHandler) {
            throw unused();
        }

        @Override
        public Long selectCount(Wrapper<AppTemplatePreviewDO> queryWrapper) {
            throw unused();
        }

        @Override
        public void selectList(Wrapper<AppTemplatePreviewDO> queryWrapper,
                               ResultHandler<AppTemplatePreviewDO> resultHandler) {
            throw unused();
        }

        @Override
        public List<AppTemplatePreviewDO> selectList(IPage<AppTemplatePreviewDO> page,
                                                     Wrapper<AppTemplatePreviewDO> queryWrapper) {
            throw unused();
        }

        @Override
        public void selectList(IPage<AppTemplatePreviewDO> page, Wrapper<AppTemplatePreviewDO> queryWrapper,
                               ResultHandler<AppTemplatePreviewDO> resultHandler) {
            throw unused();
        }

        @Override
        public List<Map<String, Object>> selectMaps(Wrapper<AppTemplatePreviewDO> queryWrapper) {
            throw unused();
        }

        @Override
        public void selectMaps(Wrapper<AppTemplatePreviewDO> queryWrapper,
                               ResultHandler<Map<String, Object>> resultHandler) {
            throw unused();
        }

        @Override
        public List<Map<String, Object>> selectMaps(IPage<? extends Map<String, Object>> page,
                                                    Wrapper<AppTemplatePreviewDO> queryWrapper) {
            throw unused();
        }

        @Override
        public void selectMaps(IPage<? extends Map<String, Object>> page,
                               Wrapper<AppTemplatePreviewDO> queryWrapper,
                               ResultHandler<Map<String, Object>> resultHandler) {
            throw unused();
        }

        @Override
        public <E> List<E> selectObjs(Wrapper<AppTemplatePreviewDO> queryWrapper) {
            throw unused();
        }

        @Override
        public <E> void selectObjs(Wrapper<AppTemplatePreviewDO> queryWrapper, ResultHandler<E> resultHandler) {
            throw unused();
        }

        private static UnsupportedOperationException unused() {
            return new UnsupportedOperationException("unexpected fake mapper call");
        }
    }

    // ==================================================================
    // Controllable executor
    // ==================================================================

    /**
     * Controllable {@link Executor}: runs the start task inline (default), queues it for manual
     * execution, rejects the next submission (optionally with a hook that mutates state first),
     * or runs a hook right after an inline task completes (to simulate a failing read-back).
     */
    static final class TestExecutor implements Executor {

        enum Mode { INLINE, QUEUE }

        private volatile Mode mode = Mode.INLINE;
        private final List<Runnable> queued = Collections.synchronizedList(new ArrayList<>());
        private final AtomicInteger executeCalls = new AtomicInteger();
        private final AtomicInteger inlineTaskRuns = new AtomicInteger();
        private final AtomicReference<RuntimeException> rejectNext = new AtomicReference<>();
        private final AtomicReference<Runnable> rejectHook = new AtomicReference<>();
        private final AtomicReference<Runnable> afterTask = new AtomicReference<>();

        void queueMode() {
            mode = Mode.QUEUE;
        }

        void inlineMode() {
            mode = Mode.INLINE;
        }

        void rejectNext(RuntimeException ex) {
            rejectNext(ex, null);
        }

        void rejectNext(RuntimeException ex, Runnable hook) {
            rejectHook.set(hook);
            rejectNext.set(ex);
        }

        void afterTask(Runnable hook) {
            afterTask.set(hook);
        }

        int executeCalls() {
            return executeCalls.get();
        }

        int queuedCount() {
            return queued.size();
        }

        int inlineTaskRuns() {
            return inlineTaskRuns.get();
        }

        void runQueued() {
            List<Runnable> batch;
            synchronized (queued) {
                batch = new ArrayList<>(queued);
                queued.clear();
            }
            for (Runnable task : batch) {
                task.run();
            }
        }

        @Override
        public void execute(Runnable command) {
            executeCalls.incrementAndGet();
            RuntimeException rejected = rejectNext.getAndSet(null);
            if (rejected != null) {
                Runnable hook = rejectHook.getAndSet(null);
                if (hook != null) {
                    hook.run();
                }
                throw rejected;
            }
            if (mode == Mode.QUEUE) {
                queued.add(command);
                return;
            }
            inlineTaskRuns.incrementAndGet();
            command.run();
            Runnable hook = afterTask.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
        }
    }
}
