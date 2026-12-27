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
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.framework.exception.ServiceException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Shared preview port allocator: bidirectional scan (app low → high, template high → low), both
 * preview tables avoided, in-process reservations, OS-occupied ports skipped, concurrent
 * uniqueness, release and exhaustion.
 */
class AppPreviewPortAllocatorTest {

    private AppPreviewMapper appPreviewMapper;
    private AppTemplatePreviewMapper templatePreviewMapper;
    private AppRuntimeClient runtime;
    private AppProperties properties;
    private AppPreviewPortAllocator allocator;

    @BeforeEach
    void setUp() {
        appPreviewMapper = mock(AppPreviewMapper.class);
        templatePreviewMapper = mock(AppTemplatePreviewMapper.class);
        runtime = mock(AppRuntimeClient.class);
        properties = new AppProperties();
        properties.setPreviewPortMin(20000);
        properties.setPreviewPortMax(20999);
        when(appPreviewMapper.selectList(any())).thenReturn(List.of());
        when(templatePreviewMapper.selectList(any())).thenReturn(List.of());
        when(runtime.isPortFree(anyInt())).thenReturn(true);
        allocator = new AppPreviewPortAllocator(appPreviewMapper, templatePreviewMapper, runtime, properties);
    }

    @Test
    void appPreviewsScanFromTheBottomOfTheRangeUpwards() {
        when(appPreviewMapper.selectList(any())).thenReturn(List.of(
                appPreview("app-1", 20000), appPreview("app-2", 20001)));

        assertThat(allocator.allocateForApp()).isEqualTo(20002);
        assertThat(allocator.allocateForApp()).isEqualTo(20003);

        allocator.release(20002);
        assertThat(allocator.allocateForApp()).isEqualTo(20002);
    }

    @Test
    void templatePreviewsScanFromTheTopOfTheRangeDownwards() {
        when(templatePreviewMapper.selectList(any())).thenReturn(List.of(
                templatePreview("tpl-1", 20999)));

        assertThat(allocator.allocateForTemplate()).isEqualTo(20998);
        assertThat(allocator.allocateForTemplate()).isEqualTo(20997);

        allocator.release(20997);
        assertThat(allocator.allocateForTemplate()).isEqualTo(20997);
    }

    @Test
    void bothPreviewTablesAreAvoidedByBothDirections() {
        // An app row and a template row can sit anywhere in the shared range (e.g. a legacy
        // template row at a low port or an app row at a high port); both scans must skip both.
        when(appPreviewMapper.selectList(any())).thenReturn(List.of(
                appPreview("app-1", 20000), appPreview("app-2", 20999)));
        when(templatePreviewMapper.selectList(any())).thenReturn(List.of(
                templatePreview("tpl-1", 20001), templatePreview("tpl-2", 20998)));

        assertThat(allocator.allocateForApp()).isEqualTo(20002);
        assertThat(allocator.allocateForTemplate()).isEqualTo(20997);
    }

    @Test
    void reservationsAreSharedAcrossBothKindsAndReleasedExplicitly() {
        properties.setPreviewPortMin(20000);
        properties.setPreviewPortMax(20002);

        int appPort = allocator.allocateForApp();
        int templatePort = allocator.allocateForTemplate();
        int remaining = allocator.allocateForApp();
        assertThat(appPort).isEqualTo(20000);
        assertThat(templatePort).isEqualTo(20002);
        assertThat(remaining).isEqualTo(20001);

        // The whole tiny range is reserved: the next allocation of either kind is exhausted.
        assertThatThrownBy(() -> allocator.allocateForApp())
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code()));
        assertThatThrownBy(() -> allocator.allocateForTemplate())
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code()));

        allocator.release(templatePort);
        assertThat(allocator.allocateForTemplate()).isEqualTo(20002);
    }

    @Test
    void osOccupiedPortsAreSkipped() {
        when(runtime.isPortFree(20000)).thenReturn(false);
        when(runtime.isPortFree(20001)).thenReturn(false);
        when(runtime.isPortFree(20999)).thenReturn(false);

        assertThat(allocator.allocateForApp()).isEqualTo(20002);
        assertThat(allocator.allocateForTemplate()).isEqualTo(20998);
        verify(runtime, never()).isPortFree(20003);
    }

    @Test
    void concurrentAllocationsAreUniqueAcrossBothKinds() throws Exception {
        properties.setPreviewPortMin(20000);
        properties.setPreviewPortMax(20099);
        int threads = 40;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final boolean app = i % 2 == 0;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return app ? allocator.allocateForApp() : allocator.allocateForTemplate();
                }));
            }
            start.countDown();
            Set<Integer> ports = new HashSet<>();
            for (Future<Integer> future : futures) {
                int port = future.get(10, TimeUnit.SECONDS);
                assertThat(port).isBetween(20000, 20099);
                ports.add(port);
            }
            assertThat(ports).as("concurrent allocations must never hand out the same port twice")
                    .hasSize(threads);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void releaseMakesASinglePortReusable() {
        properties.setPreviewPortMin(20000);
        properties.setPreviewPortMax(20000);

        int port = allocator.allocateForApp();
        assertThat(port).isEqualTo(20000);
        assertThatThrownBy(() -> allocator.allocateForApp())
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("没有可用的预览端口（范围 20000-20000）")
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode()).isEqualTo("B020001"));

        allocator.release(20000);
        assertThat(allocator.allocateForApp()).isEqualTo(20000);
    }

    @Test
    void exhaustedRangeReportsRuntimeUnavailableWithTheConfiguredRange() {
        properties.setPreviewPortMin(20000);
        properties.setPreviewPortMax(20001);
        when(appPreviewMapper.selectList(any())).thenReturn(List.of(appPreview("app-1", 20000)));
        when(templatePreviewMapper.selectList(any())).thenReturn(List.of(templatePreview("tpl-1", 20001)));

        assertThatThrownBy(() -> allocator.allocateForApp())
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("没有可用的预览端口（范围 20000-20001）")
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code()));
        // Releasing a port that was never reserved is a harmless no-op.
        allocator.release(20005);
    }

    @Test
    void rangeIsClampedToValidPortNumbers() {
        properties.setPreviewPortMin(0);
        properties.setPreviewPortMax(2);

        assertThat(allocator.allocateForApp()).isEqualTo(1);
        assertThat(allocator.allocateForTemplate()).isEqualTo(2);
    }

    @Test
    void nullMapperResultsAreTolerated() {
        when(appPreviewMapper.selectList(any())).thenReturn(null);
        when(templatePreviewMapper.selectList(any())).thenReturn(null);

        assertThat(allocator.allocateForApp()).isEqualTo(20000);
        assertThat(allocator.allocateForTemplate()).isEqualTo(20999);
    }

    private static AppPreviewDO appPreview(String appId, int port) {
        return AppPreviewDO.builder().roomId(appId).hostPort(port).status("RUNNING").build();
    }

    private static AppTemplatePreviewDO templatePreview(String templateId, int port) {
        return AppTemplatePreviewDO.builder().templateId(templateId).hostPort(port).status("RUNNING").build();
    }
}
